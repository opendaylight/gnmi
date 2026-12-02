/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.google.common.util.concurrent.ListenableFuture;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opendaylight.gnmi.southbound.capabilities.GnmiDeviceCapability;
import org.opendaylight.gnmi.southbound.schema.impl.SchemaContextHolderImpl;
import org.opendaylight.gnmi.southbound.schema.impl.SchemaException;
import org.opendaylight.gnmi.southbound.schema.loader.api.YangLoadException;
import org.opendaylight.gnmi.southbound.schema.loader.impl.ByClassPathYangLoaderService;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModel;
import org.opendaylight.yang.svc.v1.http.openconfig.net.yang.openconfig.ext.rev200616.YangModuleInfoImpl;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;
import org.opendaylight.yangtools.yang.parser.ri.DefaultYangParserFactory;
import org.opendaylight.yangtools.yang.source.ir.DefaultYangTextToIRSourceTransformer;

/**
 * Tests that the cached schema contexts are discarded when the stored models change, so that a model uploaded later
 * is used instead of a backwards compatible fallback model.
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
     * The fallback 1.5.0 is cached and kept after 1.2.0 is uploaded, until the cache is invalidated, then the uploaded
     * 1.2.0 is used.
     */
    @Test
    void invalidateCacheTest() throws SchemaException {
        final var holder = newSchemaContextHolder(store);
        assertEquals("1.5.0", usedVersion(holder.getSchemaContext(CAPABILITIES)));

        storeModel(store, "1.2.0");
        assertEquals("1.5.0", usedVersion(holder.getSchemaContext(CAPABILITIES)));

        holder.invalidateCache();
        assertEquals("1.2.0", usedVersion(holder.getSchemaContext(CAPABILITIES)));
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

    /**
     * Stores an OpenConfig-style module, whose single leaf describes the version.
     */
    private static void storeModel(final TestYangDataStoreService target, final String version) {
        target.addYangModel(MODEL, version, """
            module %1$s {
              yang-version 1;
              namespace "urn:test:%1$s";
              prefix t;
              import openconfig-extensions { prefix oc-ext; }
              oc-ext:openconfig-version "%2$s";
              leaf v { type string; description "%2$s"; }
            }
            """.formatted(MODEL, version));
    }

    private static String usedVersion(final EffectiveModelContext context) {
        return context.findModules(MODEL).iterator().next().getChildNodes().iterator().next().getDescription()
            .orElseThrow();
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
                holder.invalidateCache();
            }
            return stored;
        }
    }
}
