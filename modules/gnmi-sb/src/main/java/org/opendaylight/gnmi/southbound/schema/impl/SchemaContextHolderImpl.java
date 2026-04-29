/*
 * Copyright (c) 2021 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema.impl;

import static org.opendaylight.gnmi.southbound.schema.impl.ModelVersions.VERSION_ORDER;
import static org.opendaylight.gnmi.southbound.schema.impl.ModelVersions.isBackwardsCompatible;
import static org.opendaylight.gnmi.southbound.schema.impl.ModelVersions.isRevisionDate;
import static org.opendaylight.gnmi.southbound.schema.impl.ModelVersions.parseRevision;
import static org.opendaylight.gnmi.southbound.schema.impl.ModelVersions.parseSemVer;
import static org.opendaylight.gnmi.southbound.schema.impl.ModelVersions.schemeOf;

import com.google.common.base.Strings;
import com.google.common.collect.Sets;
import java.io.IOException;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.eclipse.jdt.annotation.Nullable;
import org.opendaylight.gnmi.southbound.capabilities.GnmiDeviceCapability;
import org.opendaylight.gnmi.southbound.schema.SchemaContextHolder;
import org.opendaylight.gnmi.southbound.schema.impl.ModelVersions.VersionScheme;
import org.opendaylight.gnmi.southbound.schema.yangstore.service.YangDataStoreService;
import org.opendaylight.gnmi.southbound.timeout.TimeoutUtils;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModel;
import org.opendaylight.yangtools.concepts.SemVer;
import org.opendaylight.yangtools.yang.common.Revision;
import org.opendaylight.yangtools.yang.ir.IRArgument;
import org.opendaylight.yangtools.yang.ir.IRStatement;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;
import org.opendaylight.yangtools.yang.model.api.source.SourceIdentifier;
import org.opendaylight.yangtools.yang.model.api.source.SourceSyntaxException;
import org.opendaylight.yangtools.yang.model.api.source.YangTextSource;
import org.opendaylight.yangtools.yang.model.spi.source.StringYangTextSource;
import org.opendaylight.yangtools.yang.model.spi.source.YangTextToIRSourceTransformer;
import org.opendaylight.yangtools.yang.parser.api.YangParserException;
import org.opendaylight.yangtools.yang.parser.api.YangParserFactory;
import org.opendaylight.yangtools.yang.parser.api.YangSyntaxErrorException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class SchemaContextHolderImpl implements SchemaContextHolder {

    private static final Logger LOG = LoggerFactory.getLogger(SchemaContextHolderImpl.class);
    private static final Comparator<GnmiYangModel> HIGHEST_VERSION_FIRST =
        Comparator.comparing(SchemaContextHolderImpl::versionOf, VERSION_ORDER).reversed();
    // dependencies with a revision-date first, then those pinned to a semantic version, then by name
    private static final Comparator<Dependency> DEPENDENCY_ORDER = Comparator
        .comparing((Dependency dependency) -> dependency.capability().getRevision().isEmpty())
        .thenComparing(dependency -> dependency.capability().getSemVer().isEmpty())
        .thenComparing(dependency -> dependency.capability().getName())
        .thenComparing(dependency -> dependency.capability().toString());

    private final YangDataStoreService yangDataStoreService;
    private final Map<CapabilitiesKey, EffectiveModelContext> contextCache;
    private final YangParserFactory yangParserFactory;
    private final YangTextToIRSourceTransformer textToIrTransformer;

    public SchemaContextHolderImpl(final YangDataStoreService yangDataStoreService,
            final @Nullable YangParserFactory yangParserFactory,
            final YangTextToIRSourceTransformer textToIrTransformer) {
        this.yangDataStoreService = yangDataStoreService;
        this.yangParserFactory = yangParserFactory;
        this.contextCache = new ConcurrentHashMap<>();
        this.textToIrTransformer = textToIrTransformer;
    }

    /**
     * Based on imports/includes statements of yang models reported by gNMI CapabilityResponse, tries to deduce and
     * read all necessary models so that EffectiveModelContext creation does not fail on missing module dependencies.
     * This step is necessary for cases when device reports non complete set of models, for example, module
     * in Capability response imports/includes another module which is not present in Capability response.
     * When an import requires a revision of a model the device does not report and that was already read in another
     * version, the models are read again with that revision required.
     *
     * @param baseCaps capabilities on which to perform the resolution
     * @return set containing all models for building EffectiveModelContext
     * @throws SchemaException if a model is missing or a stored model cannot be parsed
     * @throws InterruptedException if interrupted while reading the stored models
     * @throws ExecutionException if reading the stored models fails
     * @throws TimeoutException if reading the stored models times out
     */
    private Set<GnmiYangModel> prepareModelsForSchema(final List<GnmiDeviceCapability> baseCaps)
            throws SchemaException, InterruptedException, ExecutionException, TimeoutException {
        // revisions required by revision-date imports, kept when the models are read again
        final var requiredRevisions = new HashMap<String, Revision>();
        while (true) {
            final var resolution = new Resolution(requiredRevisions);
            final var models = resolveModels(baseCaps, resolution);
            if (!resolution.restart) {
                final var schemaException = resolution.schemaException;
                if (schemaException.getMissingModels().isEmpty() && schemaException.getErrorMessages().isEmpty()) {
                    return models;
                }
                throw schemaException;
            }
            LOG.debug("Reading the models again with the revisions required by imports {}", requiredRevisions);
        }
    }

    private Set<GnmiYangModel> resolveModels(final List<GnmiDeviceCapability> baseCaps,
            final Resolution resolution)
            throws InterruptedException, ExecutionException, TimeoutException {
        final var fullModelSet = new HashSet<GnmiYangModel>();
        // read models reported in capabilities
        fullModelSet.addAll(readCapabilities(baseCaps, resolution));
        // read dependencies of the newly read models, until no new model is found
        var newModels = Set.copyOf(fullModelSet);
        while (!newModels.isEmpty() && !resolution.restart) {
            final var dependencies = getDependenciesOfModels(newModels, resolution.schemaException);
            final var dependencyModels = readDependencyModels(dependencies, resolution);
            newModels = Sets.difference(dependencyModels, fullModelSet).immutableCopy();
            fullModelSet.addAll(newModels);
        }
        return fullModelSet;
    }

    private Set<GnmiYangModel> readCapabilities(final List<GnmiDeviceCapability> baseCaps,
            final Resolution resolution)
            throws InterruptedException, ExecutionException, TimeoutException {
        final var readModels = new HashSet<GnmiYangModel>();
        for (final var capability : baseCaps) {
            final var name = capability.getName();
            if (!resolution.processedModules.containsKey(name)) {
                final var readModel = tryToReadModel(capability);
                if (readModel.isPresent()) {
                    readModels.add(readModel.orElseThrow());
                    resolution.readModels.put(name, readModel.orElseThrow());
                } else {
                    resolution.schemaException.addMissingModel(capability);
                }
                resolution.processedModules.put(name, capability);
                resolution.capabilityNames.add(name);
            }
        }
        return readModels;
    }

    private Optional<GnmiYangModel> tryToReadModel(final GnmiDeviceCapability capability)
            throws InterruptedException, ExecutionException, TimeoutException {
        final var name = capability.getName();
        final var requestedVersion = capability.getVersionString().orElse(null);
        if (requestedVersion == null) {
            LOG.debug("Capability {} has no version, using the highest stored version.", name);
            return getHighestVersion(readAllVersions(name));
        }
        return readVersion(name, requestedVersion);
    }

    /**
     * Reads the model stored with the requested version, otherwise the closest stored version backwards compatible
     * with it, otherwise a model stored only without a usable version.
     */
    private Optional<GnmiYangModel> readVersion(final String name, final String requestedVersion)
            throws InterruptedException, ExecutionException, TimeoutException {
        final var exactModel = yangDataStoreService.readYangModel(name, requestedVersion)
            .get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        if (exactModel.isPresent()) {
            return exactModel;
        }
        LOG.debug("Requested gNMI (capability/dependency of capability) {} was not found with requested version {}.",
            name, requestedVersion);

        final var models = readAllVersions(name);
        if (models.isEmpty()) {
            return Optional.empty();
        }
        final var compatibleModel = findCompatibleModel(models, requestedVersion);
        if (compatibleModel.isPresent()) {
            LOG.debug("Model {} was found with version {}, which is backwards compatible with requested version {},"
                + " using it for schema.", name, versionOf(compatibleModel.orElseThrow()), requestedVersion);
            return compatibleModel;
        }
        final var storedVersions = models.stream()
            .map(model -> versionOf(model).isEmpty() ? "(none)" : versionOf(model))
            .toList();
        // nothing to compare with, use it as before, the model may have been stored without a version
        if (models.stream().allMatch(model -> schemeOf(versionOf(model)) == VersionScheme.UNKNOWN)) {
            LOG.warn("Model {} is stored only without a usable version {}, using it for requested version {}. Store "
                + "it with its version to have the version checked.", name, storedVersions, requestedVersion);
            return getHighestVersion(models);
        }
        LOG.warn("None of the stored versions {} of model {} is backwards compatible with requested version {}. "
            + "Upload the model in the requested version, or force the capabilities of the node to a stored "
            + "version.", storedVersions, name, requestedVersion);
        return Optional.empty();
    }

    private List<GnmiYangModel> readAllVersions(final String name)
            throws InterruptedException, ExecutionException, TimeoutException {
        return yangDataStoreService.readYangModel(name)
            .get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
    }

    /**
     * Selects the model with the highest version. {@link ModelVersions#VERSION_ORDER} ranks an empty or unparseable
     * version lowest, so a model stored without a version is selected only when no versioned model is stored.
     *
     * @param models candidate models
     * @return the highest-versioned model, or empty if there are no candidates
     */
    private static Optional<GnmiYangModel> getHighestVersion(final List<GnmiYangModel> models) {
        return models.stream().min(HIGHEST_VERSION_FIRST);
    }

    /**
     * Selects, among the models backwards compatible with {@code requestedVersion}, the one closest to it.
     *
     * <p>Versions are compared in the scheme of the requested version. When a revision is requested and a stored
     * model's revision history references the semantic version introduced by that revision (as OpenConfig models
     * do), the semantic version is requested instead, so that a newer revision with a different major version is
     * not accepted. Otherwise, only models stored under a revision are compared, by date. Likewise, when a semantic
     * version is requested and no model stored under a semantic version is compatible, a model stored under
     * a revision is compared by the semantic version that revision references.
     *
     * @param models candidate models
     * @param requestedVersion version requested by the device
     * @return the closest compatible model, or empty if no candidate is compatible
     */
    private Optional<GnmiYangModel> findCompatibleModel(final List<GnmiYangModel> models,
            final String requestedVersion) {
        final var requested = requestedVersion.trim();
        if (!isRevisionDate(requested)) {
            final var compatibleModel = findClosestCompatible(models, requested, SchemaContextHolderImpl::versionOf);
            if (compatibleModel.isPresent()) {
                return compatibleModel;
            }
            return findClosestCompatible(models, requested, this::referencedSemVerOf);
        }
        // a referenced semantic version can only be matched against models stored under a semantic version
        final var referencedSemVer = models.stream()
            .filter(model -> schemeOf(versionOf(model)) == VersionScheme.SEMVER)
            .map(model -> semVerOfRevision(model, requested))
            .flatMap(Optional::stream)
            .min(VERSION_ORDER);
        if (referencedSemVer.isPresent()) {
            LOG.debug("Requested revision {} of model {} corresponds to semantic version {}", requested,
                models.getFirst().getName(), referencedSemVer.orElseThrow());
            // same as the equivalent semantic version request, including models stored under a revision
            return findCompatibleModel(models, referencedSemVer.orElseThrow());
        }
        // a copy stored under its semantic version whose latest revision is the requested one is that revision
        final var requestedRevision = parseRevision(requested);
        final var exactRevision = requestedRevision == null ? Optional.<GnmiYangModel>empty()
            : findByLatestRevision(models, requestedRevision);
        return exactRevision
            .or(() -> findClosestCompatible(models, requested, SchemaContextHolderImpl::storedRevisionOf));
    }

    private static Optional<GnmiYangModel> findClosestCompatible(final List<GnmiYangModel> models,
            final String requestedVersion, final Function<GnmiYangModel, String> versionFunction) {
        return models.stream()
            .map(model -> new Candidate(model, versionFunction.apply(model)))
            .filter(candidate -> isBackwardsCompatible(candidate.version(), requestedVersion))
            // ties (same revision under different stored versions) are broken by the stored version
            .min(Comparator.comparing(Candidate::version, VERSION_ORDER)
                .thenComparing(candidate -> versionOf(candidate.model()), VERSION_ORDER))
            .map(Candidate::model);
    }

    /**
     * Returns the revision a model is stored under, or {@code null} for a model stored under anything else. A model
     * stored under a semantic version is not compared by revision date, because a newer OpenConfig revision may change
     * the major version.
     */
    private static @Nullable String storedRevisionOf(final GnmiYangModel model) {
        final var version = versionOf(model);
        return schemeOf(version) == VersionScheme.REVISION ? version : null;
    }

    /**
     * Returns the semantic version referenced by the revision a model is stored under, e.g. "0.5.0" for
     * openconfig-extensions, which has no openconfig-version and is stored under its latest revision 2020-06-16.
     * Returns {@code null} for a model not stored under a revision or without such a reference.
     */
    private @Nullable String referencedSemVerOf(final GnmiYangModel model) {
        final var version = versionOf(model);
        return schemeOf(version) == VersionScheme.REVISION ? semVerOfRevision(model, version).orElse(null) : null;
    }

    /**
     * Returns the semantic version referenced by the given revision statement of the model, e.g. "2.4.3" for
     * {@code revision "2019-11-19" { reference "2.4.3"; }}.
     */
    private Optional<String> semVerOfRevision(final GnmiYangModel model, final String revision) {
        final var rootStmt = parseModel(model);
        if (rootStmt == null) {
            return Optional.empty();
        }
        for (final var stmt : rootStmt.statements()) {
            if ("revision".equals(stmt.keyword().identifier())
                    && revision.equals(extractArgumentString(stmt.argument()))) {
                for (final var subStmt : stmt.statements()) {
                    final var reference = "reference".equals(subStmt.keyword().identifier())
                        ? extractArgumentString(subStmt.argument()) : null;
                    if (reference != null && schemeOf(reference) == VersionScheme.SEMVER) {
                        return Optional.of(reference);
                    }
                }
            }
        }
        return Optional.empty();
    }

    /**
     * Returns the latest revision of the model, which is its revision (RFC 7950, section 7.1.9), e.g. "2021-04-06"
     * for a model stored under its openconfig-version.
     */
    private @Nullable Revision latestRevisionOf(final GnmiYangModel model) {
        final var rootStmt = parseModel(model);
        if (rootStmt == null) {
            return null;
        }
        return rootStmt.statements().stream()
            .filter(stmt -> "revision".equals(stmt.keyword().identifier()))
            .map(stmt -> extractArgumentString(stmt.argument()))
            .filter(Objects::nonNull)
            .map(ModelVersions::parseRevision)
            .filter(Objects::nonNull)
            .max(Revision::compareTo)
            .orElse(null);
    }

    private @Nullable IRStatement parseModel(final GnmiYangModel model) {
        if (Strings.isNullOrEmpty(model.getBody())) {
            return null;
        }
        try {
            return textToIrTransformer.transformSource(makeTextSchemaSource(model)).statement();
        } catch (SourceSyntaxException | IOException e) {
            LOG.debug("Failed to parse model {} with version {}", model.getName(), versionOf(model), e);
            return null;
        }
    }

    private static String versionOf(final GnmiYangModel model) {
        return model.getVersion().getValue().trim();
    }

    private static @Nullable SemVer storedSemVerOf(final GnmiYangModel model) {
        return parseSemVer(versionOf(model));
    }

    private Set<Dependency> getDependenciesOfModels(final Set<GnmiYangModel> toCheck,
            final SchemaException schemaException) {
        final var dependencies = new HashSet<Dependency>();
        for (final var model : toCheck) {
            try {
                dependencies.addAll(extractDependenciesFromYang(model));
            } catch (SourceSyntaxException | IOException e) {
                schemaException.addErrorMessage(e.getMessage());
            }
        }
        return dependencies;
    }

    private Set<Dependency> extractDependenciesFromYang(final GnmiYangModel model)
            throws SourceSyntaxException, IOException {
        final var deps = new HashSet<Dependency>();
        if (Strings.isNullOrEmpty(model.getBody())) {
            return deps;
        }

        final var irSource = textToIrTransformer.transformSource(makeTextSchemaSource(model));
        final var sourceInfo = irSource.extractSourceInfo();
        final var importVersions = importVersionsOf(irSource.statement());
        for (final var dependency : sourceInfo.imports()) {
            final var name = dependency.name().getLocalName();
            deps.add(new Dependency(new GnmiDeviceCapability(name, importVersions.get(name), dependency.revision()),
                false));
        }
        for (final var include : sourceInfo.includes()) {
            final var name = include.name().getLocalName();
            // a submodule without a revision-date is looked up by the semantic version of its parent
            final var parentVersion = include.revision() == null ? storedSemVerOf(model) : null;
            deps.add(new Dependency(new GnmiDeviceCapability(name, parentVersion, include.revision()), true));
        }
        return deps;
    }

    /**
     * Reads a submodule included without a revision-date by a parent stored under a semantic version. OpenConfig
     * submodules share the semantic version of their parent, so the copy closest compatible with the parent's version
     * is used, otherwise the highest copy of the parent's major version, so that a submodule lagging behind its parent
     * is still used, otherwise a copy stored under a revision that references a compatible version. Another major
     * version is never used, so if copies are stored under semantic versions, but none fits, the submodule is missing.
     * Submodules stored under other versions are not constrained, the highest one is used.
     */
    private Optional<GnmiYangModel> readSubmodule(final String name, final SemVer parentVersion)
            throws InterruptedException, ExecutionException, TimeoutException {
        final var submodules = readAllVersions(name);
        if (submodules.isEmpty()) {
            return Optional.empty();
        }
        if (submodules.stream().noneMatch(copy -> storedSemVerOf(copy) != null)) {
            return getHighestVersion(submodules);
        }
        final var submodule = findClosestCompatible(submodules, parentVersion.toString(),
                SchemaContextHolderImpl::versionOf)
            .or(() -> submodules.stream()
                .filter(copy -> {
                    final var version = storedSemVerOf(copy);
                    return version != null && version.major() == parentVersion.major();
                })
                .max(Comparator.comparing(SchemaContextHolderImpl::storedSemVerOf)
                    .thenComparing(SchemaContextHolderImpl::versionOf)))
            .or(() -> findClosestCompatible(submodules, parentVersion.toString(), this::referencedSemVerOf));
        if (submodule.isEmpty()) {
            LOG.warn("None of the stored versions {} of submodule {} fits the version {} of its parent.",
                submodules.stream().map(SchemaContextHolderImpl::versionOf).toList(), name, parentVersion);
        }
        return submodule;
    }

    /**
     * Returns the semantic versions imports are pinned to, e.g. 1.0.0 for
     * {@code import dep { oc-ext:openconfig-version "1.0.0"; }}. The source info does not carry them.
     */
    private static Map<String, SemVer> importVersionsOf(final IRStatement rootStmt) {
        final var importVersions = new HashMap<String, SemVer>();
        for (final var stmt : rootStmt.statements()) {
            if (!"import".equals(stmt.keyword().identifier())) {
                continue;
            }
            final var name = extractArgumentString(stmt.argument());
            if (name == null) {
                continue;
            }
            for (final var subStmt : stmt.statements()) {
                final var keyword = subStmt.keyword().identifier();
                if ("openconfig-version".equals(keyword) || "semantic-version".equals(keyword)) {
                    final var version = extractArgumentString(subStmt.argument());
                    final var semVer = version == null ? null : parseSemVer(version);
                    if (semVer != null) {
                        importVersions.put(name, semVer);
                    } else {
                        LOG.warn("Failed to parse the semantic version {} of import {}", version, name);
                    }
                }
            }
        }
        return importVersions;
    }

    /**
     * Helper to safely extract the raw string from an IRArgument.
     */
    private static @Nullable String extractArgumentString(final IRArgument argument) {
        return argument instanceof IRArgument.Single single ? single.string() : null;
    }

    /**
     * Reads the dependencies, each model once. If models require the same dependency differently, the requirement with
     * a revision-date is used first, then one pinned to a semantic version, so the result does not depend on the order
     * the models were read in. A revision-date import found deeper in the dependency walk than another requirement of
     * the same dependency, which is not a model reported by the device, starts the reading again with that revision
     * required, if the model already read is another revision.
     */
    private Set<GnmiYangModel> readDependencyModels(final Set<Dependency> dependencies,
            final Resolution resolution)
            throws InterruptedException, ExecutionException, TimeoutException {
        final var models = new HashSet<GnmiYangModel>();
        for (final var dependency : dependencies.stream().sorted(DEPENDENCY_ORDER).toList()) {
            final var capability = dependency.capability();
            final var name = capability.getName();
            final var used = resolution.processedModules.get(name);
            if (used == null) {
                // a revision required by an import elsewhere in the dependency walk replaces the requirement
                final var requiredRevision = capability.getRevision().isEmpty()
                    ? resolution.requiredRevisions.get(name) : null;
                final var required = requiredRevision == null ? dependency
                    : new Dependency(new GnmiDeviceCapability(name, (SemVer) null, requiredRevision),
                        dependency.submodule());
                final var gnmiYangModel = readDependencyModel(required);
                if (gnmiYangModel.isPresent()) {
                    models.add(gnmiYangModel.orElseThrow());
                    resolution.readModels.put(name, gnmiYangModel.orElseThrow());
                } else {
                    resolution.schemaException.addMissingModel(required.capability());
                }
                resolution.processedModules.put(name, required.capability());
            } else if (!used.equals(capability)) {
                final var revision = capability.getRevision().orElse(null);
                if (revision != null && used.getRevision().isEmpty() && !resolution.capabilityNames.contains(name)
                        && !resolution.requiredRevisions.containsKey(name)
                        && !isRevision(resolution.readModels.get(name), revision)) {
                    // the parser would not find the imported revision
                    LOG.debug("Model {} read for {} is not revision {} imported by another model, reading again",
                        name, used, revision);
                    resolution.requiredRevisions.put(name, revision);
                    resolution.restart = true;
                    return models;
                }
                LOG.debug("Requirement {} is skipped, model {} is already read for {}", capability, name, used);
            }
        }
        return models;
    }

    /**
     * Returns whether the model is the given revision, stored under it or having it as its latest revision.
     */
    private boolean isRevision(final @Nullable GnmiYangModel model, final Revision revision) {
        return model != null
            && (revision.toString().equals(versionOf(model)) || revision.equals(latestRevisionOf(model)));
    }

    /**
     * Reads an imported or included model. A revision-date requires exactly that revision (RFC 7950, sections 7.1.5.1
     * and 7.1.6), so such a dependency is matched exactly and reported as missing otherwise, instead of failing later
     * in the parser. An import pinned to a semantic version is read like a model reported with that version.
     */
    private Optional<GnmiYangModel> readDependencyModel(final Dependency dependency)
            throws InterruptedException, ExecutionException, TimeoutException {
        final var capability = dependency.capability();
        final var revision = capability.getRevision();
        if (revision.isPresent()) {
            return readRevision(capability.getName(), revision.orElseThrow());
        }
        final var parentVersion = capability.getSemVer();
        if (dependency.submodule() && parentVersion.isPresent()) {
            return readSubmodule(capability.getName(), parentVersion.orElseThrow());
        }
        return tryToReadModel(capability);
    }

    /**
     * Reads the model with exactly the given revision. A model with an openconfig-version is stored under it, so if
     * the model is not stored under the revision, the copy whose latest revision is the requested one is used.
     */
    private Optional<GnmiYangModel> readRevision(final String name, final Revision revision)
            throws InterruptedException, ExecutionException, TimeoutException {
        final var exactModel = yangDataStoreService.readYangModel(name, revision.toString())
            .get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
        if (exactModel.isPresent()) {
            return exactModel;
        }
        return findByLatestRevision(readAllVersions(name), revision);
    }

    /**
     * Returns the highest stored copy whose latest revision is the given one.
     */
    private Optional<GnmiYangModel> findByLatestRevision(final List<GnmiYangModel> models, final Revision revision) {
        return models.stream()
            .filter(model -> revision.equals(latestRevisionOf(model)))
            .min(HIGHEST_VERSION_FIRST);
    }

    @Override
    public EffectiveModelContext getSchemaContext(final List<GnmiDeviceCapability> capabilities)
            throws SchemaException {
        final CapabilitiesKey key = new CapabilitiesKey(capabilities);
        if (contextCache.containsKey(key)) {
            LOG.info("Schema context for capabilities {} is already cached, reusing", capabilities);
            return contextCache.get(key);
        }
        // Compute schema and add to cache
        try {
            final var context = buildSchema(prepareModelsForSchema(capabilities));
            LOG.debug("Schema context created {}", context.getModules());
            contextCache.put(key, context);
            return context;
        } catch (ExecutionException | TimeoutException e) {
            LOG.error("Error reading yang model from datastore", e);
            throw schemaError(e);
        } catch (InterruptedException e) {
            LOG.error("Interrupted while reading model from datastore", e);
            Thread.currentThread().interrupt();
            throw schemaError(e);
        }
    }

    private static SchemaException schemaError(final Exception cause) {
        final var schemaException = new SchemaException();
        schemaException.addErrorMessage(cause.getMessage());
        return schemaException;
    }

    private EffectiveModelContext buildSchema(final Set<GnmiYangModel> models) throws SchemaException {
        final var parser = yangParserFactory.createParser();
        final var schemaException = new SchemaException();
        for (final var model : models) {
            try {
                parser.addSource(makeTextSchemaSource(model));
            } catch (IOException | YangSyntaxErrorException e) {
                LOG.error("Adding YANG {} to parser failed", model.getName(), e);
                schemaException.addErrorMessage(e.getMessage());
                if (schemaException.getCause() == null) {
                    schemaException.initCause(e);
                }
            }
        }
        if (schemaException.getErrorMessages().isEmpty()) {
            try {
                return parser.buildEffectiveModel();
            } catch (YangParserException e) {
                LOG.error("Parser failed processing schema context", e);
                schemaException.addErrorMessage(e.getMessage());
                schemaException.initCause(e);
            }
        }
        throw schemaException;
    }

    private static YangTextSource makeTextSchemaSource(final GnmiYangModel model) {
        return new StringYangTextSource(
            new SourceIdentifier(model.getName()), model.getBody());
    }

    /**
     * State of one pass reading the models of a schema.
     */
    private static final class Resolution {
        // revisions required by revision-date imports, shared by all passes
        private final Map<String, Revision> requiredRevisions;
        private final Map<String, GnmiDeviceCapability> processedModules = new HashMap<>();
        private final Map<String, GnmiYangModel> readModels = new HashMap<>();
        private final Set<String> capabilityNames = new HashSet<>();
        private final SchemaException schemaException = new SchemaException();
        // whether a revision was added to the required revisions and the models have to be read again
        private boolean restart;

        Resolution(final Map<String, Revision> requiredRevisions) {
            this.requiredRevisions = requiredRevisions;
        }
    }

    /**
     * An imported module or an included submodule.
     */
    private record Dependency(GnmiDeviceCapability capability, boolean submodule) {
    }

    /**
     * A candidate model together with the version it is compared by.
     */
    private record Candidate(GnmiYangModel model, @Nullable String version) {
    }
}
