/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema.yangstore.impl;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opendaylight.gnmi.southbound.identifier.IdentifierUtils;
import org.opendaylight.gnmi.southbound.schema.SchemaContextHolder;
import org.opendaylight.gnmi.southbound.timeout.TimeoutUtils;
import org.opendaylight.mdsal.binding.dom.adapter.test.AbstractConcurrentDataBrokerTest;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.ModuleVersionType;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModel;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModelKey;

class YangModelsChangeListenerTest extends AbstractConcurrentDataBrokerTest {
    private static final GnmiYangModelKey FOO = new GnmiYangModelKey("foo", new ModuleVersionType("1.0.0"));

    private final SchemaContextHolder schemaContextHolder = mock(SchemaContextHolder.class);

    YangModelsChangeListenerTest() {
        super(true);
    }

    @BeforeEach
    void before() throws Exception {
        setup();
    }

    /**
     * Storing a model as by the upload-yang-model RPC invalidates the cached schema contexts built from that model.
     * Storing it again with the same body does not, removing it does.
     */
    @Test
    void storedModelInvalidatesCacheTest() throws Exception {
        final var registration = getDataBroker().registerTreeChangeListener(LogicalDatastoreType.OPERATIONAL,
            IdentifierUtils.GNMI_YANG_MODELS_PATH, new YangModelsChangeListener(schemaContextHolder));
        try {
            final var yangDataStoreService = new YangDataStoreServiceImpl(getDataBroker());
            yangDataStoreService.addYangModel("foo", "1.0.0", "module foo {}")
                .get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            verify(schemaContextHolder, timeout(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS)).invalidateCache(Set.of(FOO));

            yangDataStoreService.addYangModel("foo", "1.0.0", "module foo {}")
                .get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            // Changes are notified in order, so once bar is notified, foo stored again was notified before it
            yangDataStoreService.addYangModel("bar", "1.0.0", "module bar {}")
                .get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            verify(schemaContextHolder, timeout(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS)).invalidateCache(
                Set.of(new GnmiYangModelKey("bar", new ModuleVersionType("1.0.0"))));
            verify(schemaContextHolder).invalidateCache(Set.of(FOO));

            final var deleteTx = getDataBroker().newWriteOnlyTransaction();
            deleteTx.delete(LogicalDatastoreType.OPERATIONAL, IdentifierUtils.GNMI_YANG_MODELS_PATH.toBuilder()
                .child(GnmiYangModel.class, FOO)
                .build());
            deleteTx.commit().get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
            verify(schemaContextHolder, timeout(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS).times(2))
                .invalidateCache(Set.of(FOO));
            verifyNoMoreInteractions(schemaContextHolder);
        } finally {
            registration.close();
        }
    }
}
