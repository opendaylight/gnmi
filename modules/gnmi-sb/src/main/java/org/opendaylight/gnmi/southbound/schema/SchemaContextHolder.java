/*
 * Copyright (c) 2021 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema;

import java.util.List;
import org.opendaylight.gnmi.southbound.capabilities.GnmiDeviceCapability;
import org.opendaylight.gnmi.southbound.schema.impl.SchemaException;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;


public interface SchemaContextHolder {

    EffectiveModelContext getSchemaContext(List<GnmiDeviceCapability> capabilities) throws SchemaException;

    /**
     * Discards the cached schema contexts, so that the next request builds them from the models stored then. Called
     * when the stored models change.
     */
    void invalidateCache();

}
