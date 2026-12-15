/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema.yangstore.impl;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.opendaylight.gnmi.southbound.timeout.TimeoutUtils;
import org.opendaylight.mdsal.binding.dom.adapter.test.AbstractConcurrentDataBrokerTest;

class YangDataStoreServiceImplTest extends AbstractConcurrentDataBrokerTest {
    YangDataStoreServiceImplTest() {
        super(true);
    }

    @BeforeEach
    void before() throws Exception {
        setup();
    }

    /**
     * The name lookup does not need the given executor, which may have all its threads blocked on the result. Here it
     * runs nothing, as it is shut down.
     */
    @Test
    void readByNameWithoutExecutorTest() throws Exception {
        final var executor = Executors.newSingleThreadExecutor();
        executor.shutdown();
        final var service = new YangDataStoreServiceImpl(getDataBroker(), executor);
        service.addYangModel("foo", "1.0.0", "module foo {}").get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS,
            TimeUnit.MILLISECONDS);

        assertEquals(Optional.of("1.0.0"), service.readYangModel("foo")
            .get(TimeoutUtils.DATASTORE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS)
            .map(model -> model.getVersion().getValue()));
    }
}
