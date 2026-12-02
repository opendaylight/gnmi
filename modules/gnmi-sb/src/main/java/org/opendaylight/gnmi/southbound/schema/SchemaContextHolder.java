/*
 * Copyright (c) 2021 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema;

import java.util.List;
import java.util.Set;
import org.opendaylight.gnmi.southbound.capabilities.GnmiDeviceCapability;
import org.opendaylight.gnmi.southbound.schema.impl.SchemaException;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModelKey;
import org.opendaylight.yangtools.yang.model.api.EffectiveModelContext;


public interface SchemaContextHolder {

    EffectiveModelContext getSchemaContext(List<GnmiDeviceCapability> capabilities) throws SchemaException;

    /**
     * Discards the cached schema contexts built from the given stored models, or that compared the stored versions of
     * a model with the same name, so that the next request builds them from the models stored then. A schema context
     * that used another version of the model, which it requested exactly, is kept. A schema context being built
     * meanwhile is not cached. Called when the stored models change.
     *
     * @param models the changed stored models
     */
    void invalidateCache(Set<GnmiYangModelKey> models);

}
