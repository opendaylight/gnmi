/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema.yangstore.impl;

import static java.util.Objects.requireNonNull;

import java.util.List;
import org.eclipse.jdt.annotation.NonNull;
import org.opendaylight.gnmi.southbound.schema.SchemaContextHolder;
import org.opendaylight.mdsal.binding.api.DataTreeChangeListener;
import org.opendaylight.mdsal.binding.api.DataTreeModification;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.GnmiYangModels;

/**
 * Invalidates the cached schema contexts when the stored YANG models change, e.g. when a model is uploaded, so that
 * devices connecting afterwards use the models stored then. Devices already connected keep their schema context.
 */
public final class YangModelsChangeListener implements DataTreeChangeListener<GnmiYangModels> {
    private final SchemaContextHolder schemaContextHolder;

    public YangModelsChangeListener(final SchemaContextHolder schemaContextHolder) {
        this.schemaContextHolder = requireNonNull(schemaContextHolder);
    }

    @Override
    public void onDataTreeChanged(final @NonNull List<DataTreeModification<GnmiYangModels>> changes) {
        schemaContextHolder.invalidateCache();
    }
}
