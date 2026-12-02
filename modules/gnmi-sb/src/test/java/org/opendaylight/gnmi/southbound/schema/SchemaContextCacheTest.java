/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import com.google.common.util.concurrent.ListenableFuture;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opendaylight.gnmi.southbound.capabilities.GnmiDeviceCapability;
import org.opendaylight.gnmi.southbound.schema.impl.SchemaContextHolderImpl;
import org.opendaylight.gnmi.southbound.schema.impl.SchemaException;
import org.opendaylight.gnmi.southbound.schema.loader.api.YangLoadException;
import org.opendaylight.gnmi.southbound.schema.loader.impl.ByClassPathYangLoaderService;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.ModuleVersionType;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModel;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModelKey;
import org.opendaylight.yang.svc.v1.http.openconfig.net.yang.openconfig.ext.rev200616.YangModuleInfoImpl;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;
import org.opendaylight.yangtools.yang.parser.ri.DefaultYangParserFactory;
import org.opendaylight.yangtools.yang.source.ir.DefaultYangTextToIRSourceTransformer;

/**
 * Tests that the cached schema contexts built from a stored model are discarded when the model changes, so that a model
 * uploaded later is used instead of a backwards compatible fallback model, and that the others are kept.
 */
class SchemaContextCacheTest {
    private static final String MODEL = "oc-foo";
    // The device requests 1.2.0, only 1.5.0 is stored at first, so it is used as a backwards compatible fallback
    private static final List<GnmiDeviceCapability> CAPABILITIES =
        List.of(new GnmiDeviceCapability(MODEL, "1.2.0", null));

    private TestYangDataStoreService store;

    @BeforeEach
    void setup() throws YangLoadException {
        store = new TestYangDataStoreService();
        loadExtensions(store);
        storeModel(store, "1.5.0");
    }

    /**
     * The fallback 1.5.0 is cached and kept after 1.2.0 is uploaded, until the cache is invalidated for the model, then
     * the uploaded 1.2.0 is used.
     */
    @Test
    void invalidateCacheTest() throws SchemaException {
        final var holder = newSchemaContextHolder(store);
        assertEquals("1.5.0", usedVersion(holder.getSchemaContext(CAPABILITIES)));

        storeModel(store, "1.2.0");
        assertEquals("1.5.0", usedVersion(holder.getSchemaContext(CAPABILITIES)));

        holder.invalidateCache(Set.of(key(MODEL, "1.2.0")));
        assertEquals("1.2.0", usedVersion(holder.getSchemaContext(CAPABILITIES)));
    }

    /**
     * The schema context is kept when the cache is invalidated for a model it was not built from.
     */
    @Test
    void invalidateCacheOtherModelTest() throws SchemaException {
        final var holder = newSchemaContextHolder(store);
        final var context = holder.getSchemaContext(CAPABILITIES);

        storeModel(store, "1.2.0");
        holder.invalidateCache(Set.of(key("oc-other", "1.0.0")));
        assertSame(context, holder.getSchemaContext(CAPABILITIES));
    }

    /**
     * The highest stored version of a model reported without a version imports a model that is not stored, so the
     * lower version is used. The schema context is invalidated when the imported model is stored, although it does
     * not contain it, and the highest version is used then.
     */
    @Test
    void invalidateCacheMissingImportTest() throws SchemaException {
        storeModel(store, "oc-bar", "1.0.0", "");
        storeModel(store, "oc-bar", "2.0.0", "import oc-dep { prefix d; }");
        final var holder = newSchemaContextHolder(store);
        final var capabilities = List.of(new GnmiDeviceCapability("oc-bar"));
        assertEquals("1.0.0", usedVersion(holder.getSchemaContext(capabilities), "oc-bar"));

        storeModel(store, "oc-dep", "1.0.0", "");
        holder.invalidateCache(Set.of(key("oc-dep", "1.0.0")));
        assertEquals("2.0.0", usedVersion(holder.getSchemaContext(capabilities), "oc-bar"));
    }

    /**
     * The device reports a stored version. The schema context is invalidated when that version is stored again with
     * another body, and the new body is used then.
     */
    @Test
    void invalidateCacheExactVersionTest() throws SchemaException {
        storeModel(store, "1.2.0");
        final var holder = newSchemaContextHolder(store);
        assertEquals(Optional.empty(), descriptionOf(holder.getSchemaContext(CAPABILITIES), MODEL));

        storeModel(store, MODEL, "1.2.0", "description \"fixed\";");
        holder.invalidateCache(Set.of(key(MODEL, "1.2.0")));
        assertEquals(Optional.of("fixed"), descriptionOf(holder.getSchemaContext(CAPABILITIES), MODEL));
    }

    /**
     * The device reports a stored version. The schema context is kept when another version of the model is stored, as
     * it does not change the version used.
     */
    @Test
    void invalidateCacheOtherVersionTest() throws SchemaException {
        storeModel(store, "1.2.0");
        final var holder = newSchemaContextHolder(store);
        final var context = holder.getSchemaContext(CAPABILITIES);
        assertEquals("1.2.0", usedVersion(context));

        storeModel(store, "1.6.0");
        holder.invalidateCache(Set.of(key(MODEL, "1.6.0")));
        assertSame(context, holder.getSchemaContext(CAPABILITIES));
    }

    /**
     * A model imports a revision of another model. The schema context is invalidated when that revision is stored
     * again with another body, and the new body is used then.
     */
    @Test
    void invalidateCacheRevisionDateImportTest() throws SchemaException {
        storeRevision(store, "2020-01-01", "");
        storeModel(store, "oc-bar", "1.0.0", "import oc-dep { prefix d; revision-date 2020-01-01; }");
        final var holder = newSchemaContextHolder(store);
        final var capabilities = List.of(new GnmiDeviceCapability("oc-bar", "1.0.0", null));
        assertEquals(Optional.empty(), descriptionOf(holder.getSchemaContext(capabilities), "oc-dep"));

        storeRevision(store, "2020-01-01", "description \"fixed\";");
        holder.invalidateCache(Set.of(key("oc-dep", "2020-01-01")));
        assertEquals(Optional.of("fixed"), descriptionOf(holder.getSchemaContext(capabilities), "oc-dep"));
    }

    /**
     * A model imports a revision of another model. The schema context is kept when another revision of that model is
     * stored, as it does not change the revision used.
     */
    @Test
    void invalidateCacheOtherRevisionTest() throws SchemaException {
        storeRevision(store, "2020-01-01", "");
        storeModel(store, "oc-bar", "1.0.0", "import oc-dep { prefix d; revision-date 2020-01-01; }");
        final var holder = newSchemaContextHolder(store);
        final var context = holder.getSchemaContext(List.of(new GnmiDeviceCapability("oc-bar", "1.0.0", null)));

        storeRevision(store, "2021-01-01", "");
        holder.invalidateCache(Set.of(key("oc-dep", "2021-01-01")));
        assertSame(context, holder.getSchemaContext(List.of(new GnmiDeviceCapability("oc-bar", "1.0.0", null))));
    }

    /**
     * 1.2.0 is uploaded and the cache invalidated after the schema context with the fallback 1.5.0 read the stored
     * versions, but before it is cached. It was built from the models stored before the change, so it is not cached and
     * the next request uses the uploaded 1.2.0.
     */
    @Test
    void invalidateCacheWhileBuildingTest() throws YangLoadException, SchemaException {
        final var invalidatingStore = new InvalidatingStore();
        loadExtensions(invalidatingStore);
        storeModel(invalidatingStore, "1.5.0");
        final var holder = newSchemaContextHolder(invalidatingStore);
        invalidatingStore.holder = holder;

        assertEquals("1.5.0", usedVersion(holder.getSchemaContext(CAPABILITIES)));
        assertEquals("1.2.0", usedVersion(holder.getSchemaContext(CAPABILITIES)));
    }

    private static void loadExtensions(final TestYangDataStoreService target) throws YangLoadException {
        new ByClassPathYangLoaderService(Set.of(YangModuleInfoImpl.INSTANCE), new DefaultYangParserFactory(),
            new DefaultYangTextToIRSourceTransformer()).load(target);
    }

    private static void storeModel(final TestYangDataStoreService target, final String version) {
        storeModel(target, MODEL, version, "");
    }

    /**
     * Stores an OpenConfig-style module, whose single leaf describes the version.
     */
    private static void storeModel(final TestYangDataStoreService target, final String name, final String version,
            final String statements) {
        target.addYangModel(name, version, """
            module %1$s {
              yang-version 1;
              namespace "urn:test:%1$s";
              prefix t;
              import openconfig-extensions { prefix oc-ext; }
              %3$s
              oc-ext:openconfig-version "%2$s";
              leaf v { type string; description "%2$s"; }
            }
            """.formatted(name, version, statements));
    }

    /**
     * Stores the module oc-dep under its revision.
     */
    private static void storeRevision(final TestYangDataStoreService target, final String revision,
            final String statements) {
        target.addYangModel("oc-dep", revision, """
            module oc-dep {
              yang-version 1;
              namespace "urn:test:oc-dep";
              prefix d;
              %2$s
              revision %1$s;
              leaf v { type string; }
            }
            """.formatted(revision, statements));
    }

    private static GnmiYangModelKey key(final String name, final String version) {
        return new GnmiYangModelKey(name, new ModuleVersionType(version));
    }

    private static String usedVersion(final EffectiveModelContext context) {
        return usedVersion(context, MODEL);
    }

    private static String usedVersion(final EffectiveModelContext context, final String name) {
        return context.findModules(name).iterator().next().getChildNodes().iterator().next().getDescription()
            .orElseThrow();
    }

    private static Optional<String> descriptionOf(final EffectiveModelContext context, final String name) {
        return context.findModules(name).iterator().next().getDescription();
    }

    private static SchemaContextHolderImpl newSchemaContextHolder(final TestYangDataStoreService target) {
        return new SchemaContextHolderImpl(target, new DefaultYangParserFactory(),
            new DefaultYangTextToIRSourceTransformer());
    }

    /**
     * On the first read of all versions of the model, returns the versions stored so far, then stores 1.2.0 and
     * invalidates the cache of the holder, as the upload-yang-model RPC and the listener do while the schema context is
     * being built.
     */
    private static final class InvalidatingStore extends TestYangDataStoreService {
        private SchemaContextHolderImpl holder;
        private boolean invalidated;

        @Override
        public ListenableFuture<List<GnmiYangModel>> readYangModel(final String modelName) {
            final var stored = super.readYangModel(modelName);
            if (holder != null && !invalidated && MODEL.equals(modelName)) {
                invalidated = true;
                storeModel(this, "1.2.0");
                holder.invalidateCache(Set.of(key(MODEL, "1.2.0")));
            }
            return stored;
        }
    }
}
