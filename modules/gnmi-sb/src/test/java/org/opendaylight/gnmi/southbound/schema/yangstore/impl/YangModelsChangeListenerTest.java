/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema.yangstore.impl;

import static org.mockito.Mockito.after;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opendaylight.gnmi.southbound.identifier.IdentifierUtils;
import org.opendaylight.gnmi.southbound.schema.SchemaContextHolder;
import org.opendaylight.gnmi.southbound.timeout.TimeoutUtils;
import org.opendaylight.mdsal.binding.dom.adapter.test.AbstractConcurrentDataBrokerTest;
import org.opendaylight.mdsal.common.api.LogicalDatastoreType;

class YangModelsChangeListenerTest extends AbstractConcurrentDataBrokerTest {
    // How long to wait for a notification that should not come
    private static final long NOTHING_HAPPENS_MILLIS = 500;

    private final SchemaContextHolder schemaContextHolder = mock(SchemaContextHolder.class);

    YangModelsChangeListenerTest() {
        super(true);
    }

    @BeforeEach
    void before() throws Exception {
        setup();
    }

    /**
     * Nothing is invalidated until a model is stored as by the upload-yang-model RPC, then the cached schema contexts
     * are invalidated.
     */
    @Test
    void storedModelInvalidatesCacheTest() throws Exception {
        final var registration = getDataBroker().registerTreeChangeListener(LogicalDatastoreType.OPERATIONAL,
            IdentifierUtils.GNMI_YANG_MODELS_PATH, new YangModelsChangeListener(schemaContextHolder));
        try {
            verify(schemaContextHolder, after(NOTHING_HAPPENS_MILLIS).never()).invalidateCache();

            new YangDataStoreServiceImpl(getDataBroker()).addYangModel("foo", "1.0.0", "module foo {}")
                .get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);

            verify(schemaContextHolder, timeout(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS)).invalidateCache();
        } finally {
            registration.close();
        }
    }
}
