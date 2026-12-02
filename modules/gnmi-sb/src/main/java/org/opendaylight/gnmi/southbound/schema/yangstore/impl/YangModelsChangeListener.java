/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound.schema.yangstore.impl;

import static java.util.Objects.requireNonNull;

import java.util.HashSet;
import java.util.List;
import org.eclipse.jdt.annotation.NonNull;
import org.opendaylight.gnmi.southbound.schema.SchemaContextHolder;
import org.opendaylight.mdsal.binding.api.DataObjectDeleted;
import org.opendaylight.mdsal.binding.api.DataObjectModification.WithDataAfter;
import org.opendaylight.mdsal.binding.api.DataTreeChangeListener;
import org.opendaylight.mdsal.binding.api.DataTreeModification;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.GnmiYangModels;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModel;
import org.opendaylight.yang.gen.v1.urn.opendaylight.gnmi.yang.storage.rev210331.gnmi.yang.models.GnmiYangModelKey;

/**
 * Invalidates the cached schema contexts built from a stored YANG model that changed, e.g. when a model is uploaded, so
 * that devices connecting afterwards use the models stored then. Devices already connected keep their schema context.
 */
public final class YangModelsChangeListener implements DataTreeChangeListener<GnmiYangModels> {
    private final SchemaContextHolder schemaContextHolder;

    public YangModelsChangeListener(final SchemaContextHolder schemaContextHolder) {
        this.schemaContextHolder = requireNonNull(schemaContextHolder);
    }

    @Override
    public void onDataTreeChanged(final @NonNull List<DataTreeModification<GnmiYangModels>> changes) {
        final var models = new HashSet<GnmiYangModelKey>();
        for (var change : changes) {
            for (var model : change.getRootNode().getModifiedChildren(GnmiYangModel.class)) {
                // a model stored again with the same body changes nothing
                final boolean changed = switch (model) {
                    case DataObjectDeleted<GnmiYangModel> deleted -> true;
                    case WithDataAfter<GnmiYangModel> withDataAfter ->
                        !withDataAfter.dataAfter().equals(withDataAfter.dataBefore());
                };
                if (changed) {
                    models.add(model.coerceKeyStep(GnmiYangModel.class).key());
                }
            }
        }
        if (!models.isEmpty()) {
            schemaContextHolder.invalidateCache(models);
        }
    }
}
