/*
 * Copyright (c) 2021 PANTHEON.tech, s.r.o. and others.  All rights reserved.
 *
 * This program and the accompanying materials are made available under the
 * terms of the Eclipse Public License v1.0 which accompanies this distribution,
 * and is available at http://www.eclipse.org/legal/epl-v10.html
 */
package org.opendaylight.gnmi.test.utils;

import static java.util.Objects.requireNonNull;

import com.google.common.io.CharStreams;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.StringReader;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.cert.CertificateException;
import org.apache.commons.io.IOUtils;
import org.opendaylight.gnmi.connector.configuration.SecurityFactory;
import org.opendaylight.gnmi.connector.gnmi.session.impl.GnmiSessionFactoryImpl;
import org.opendaylight.gnmi.connector.security.Security;
import org.opendaylight.gnmi.connector.session.SessionManagerFactory;
import org.opendaylight.gnmi.connector.session.SessionManagerFactoryImpl;
import org.opendaylight.gnmi.connector.session.api.SessionManager;
import org.opendaylight.gnmi.southbound.device.session.security.KeystoreGnmiSecurityProvider;
import org.opendaylight.gnmi.southbound.device.session.security.SessionSecurityException;

public final class TestUtils {

    private TestUtils() {
        //Utility class
    }

    private static final String CLIENT_KEY = "/certs/client.key";
    private static final String CLIENT_CERTS = "/certs/client.crt";
    private static final String CA_CERTS = "/certs/ca.crt";
    private static final String PASSPHRASE = "";
    private static final SessionManagerFactory SESSION_MANAGER_FACTORY
            = new SessionManagerFactoryImpl(new GnmiSessionFactoryImpl());

    public static SessionManager createSessionManagerWithCerts() throws IOException, SessionSecurityException,
            CertificateException {
        final KeyPair keyPair = getKeyPair(readResource(CLIENT_KEY));
        final Security gnmiSecurity = SecurityFactory.createGnmiSecurity(readResource(CA_CERTS),
                readResource(CLIENT_CERTS), keyPair.getPrivate());

        return SESSION_MANAGER_FACTORY.createSessionManager(gnmiSecurity);
    }

    private static KeyPair getKeyPair(final String clientKey) throws SessionSecurityException {
        try {
            return KeystoreGnmiSecurityProvider.decodePrivateKey(new StringReader(clientKey), PASSPHRASE);
        } catch (IOException e) {
            throw new SessionSecurityException("Error while creating KeyPair from private key and passphrase", e);
        }
    }

    private static String readResource(final String classPath) throws IOException {
        String result;
        try (InputStream inputStream = TestUtils.class.getResourceAsStream(classPath)) {
            result = CharStreams.toString(new InputStreamReader(
                    inputStream, StandardCharsets.UTF_8));
        }
        return result;
    }

    public static String readFile(final String filePath) throws IOException {
        return IOUtils.toString(Path.of(filePath).toUri(), StandardCharsets.UTF_8);
    }

    /**
     * Returns the file system path of a test resource.
     *
     * @param resource absolute resource name, starting with {@code /}, e.g. {@code /json/initData}
     * @return file system path of the resource
     * @throws NullPointerException if the resource does not exist
     * @throws IllegalArgumentException if the resource URL is not a valid URI
     */
    public static Path resourcePath(final String resource) {
        final var url = requireNonNull(TestUtils.class.getResource(resource),
            () -> "Test resource not found: " + resource);
        try {
            return Path.of(url.toURI());
        } catch (URISyntaxException e) {
            throw new IllegalArgumentException("Invalid test resource URL: " + url, e);
        }
    }
}
