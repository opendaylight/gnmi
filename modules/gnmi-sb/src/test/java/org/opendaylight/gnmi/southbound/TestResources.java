/*
 * Copyright (c) 2026 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.southbound;

import static java.util.Objects.requireNonNull;

import java.net.URISyntaxException;
import java.nio.file.Path;

/**
 * Resolves test resources to file system paths, for code under test that reads files or walks directories.
 */
public final class TestResources {

    private TestResources() {
        // Utility class
    }

    /**
     * Returns the file system path of a test resource.
     *
     * @param resource absolute resource name, starting with {@code /}, e.g. {@code /additional/test/schema}
     * @return file system path of the resource
     * @throws NullPointerException if the resource does not exist
     * @throws IllegalArgumentException if the resource URL is not a valid URI
     */
    public static Path resourcePath(final String resource) {
        final var url = requireNonNull(TestResources.class.getResource(resource),
            () -> "Test resource not found: " + resource);
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid test resource URL: " + url, e);
        }
    }
}
