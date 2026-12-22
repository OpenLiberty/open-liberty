/*******************************************************************************
 * Copyright (c) 2022, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 * 
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     IBM Corporation - initial API and implementation
 *******************************************************************************/
package io.openliberty.jcache.internal.fat.docker;

import java.io.File;
import java.io.FileOutputStream;
import java.io.PrintWriter;
import java.nio.file.Files;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import org.apache.http.HttpStatus;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.testcontainers.DockerClientFactory;
import org.testcontainers.Testcontainers;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.Transferable;

import com.ibm.websphere.simplicity.log.Log;

import componenttest.containers.SimpleLogConsumer;
import componenttest.topology.impl.LibertyServer;
import io.openliberty.jcache.internal.fat.HttpUtils;

/**
 * A {@link Testcontainers} implementation for the Keycloak IDP.
 */
public class KeycloakContainer extends GenericContainer<KeycloakContainer> {
    private Class<?> CLASS = KeycloakContainer.class;

    private static final String IMAGE_NAME = "quay.io/keycloak/keycloak";
    private static final String IMAGE_VERSION = "26.8.4";

    private static final int HTTP_PORT = 8080;
    private static final int HTTPS_PORT = 8443;

    /*
     * Defined realms for the Keycloak IDP. The default realm is a restricted word,
     * so we rename the admin realm via KC_SPI_ADMIN_REALM and create a separate test
     * realm to use for tests. This prevents the restricted word from needing to be
     * used anywhere else.
     */
    static final String DEFAULT_REALM = "primary";
    public static final String TEST_REALM = "TestRealm";

    public static final String ADMIN_USER = "admin";
    public static final String ADMIN_PASS = "password";

    private static final String KEYSTORE_PATH_IN_CONTAINER = "/keystore.p12";
    private static final String KEYSTORE_PASSWORD = "password";

    private KeycloakAdmin keycloakAdmin;

    /**
     * Construct a new {@link KeycloakContainer}.
     */
    public KeycloakContainer() {
        this(IMAGE_NAME + ":" + IMAGE_VERSION);
    }

    /**
     * Construct a new {@link InfinispanContainer}.
     *
     * @param imageName The name of the image.
     */
    public KeycloakContainer(final String imageName) {
        super(imageName);

        /*
         * Configure the bootstrap administrative user. The embedded H2 database is the
         * default for start-dev, so no database configuration is needed. The admin realm
         * is renamed because the default realm name is a restricted word.
         */
        withEnv("KC_BOOTSTRAP_ADMIN_USERNAME", ADMIN_USER);
        withEnv("KC_BOOTSTRAP_ADMIN_PASSWORD", ADMIN_PASS);
        withEnv("KC_SPI_ADMIN_REALM", DEFAULT_REALM);

        /*
         * start-dev does not generate a TLS certificate, so supply a self-signed
         * keystore generated with the host JDK's keytool. Tests retrieve the certificate from
         * the running server (see createTrustFromKeycloak) or use an insecure client.
         */
        withCopyToContainer(Transferable.of(generateKeystore()), KEYSTORE_PATH_IN_CONTAINER);
        withCommand("start-dev",
                    "--https-key-store-file=" + KEYSTORE_PATH_IN_CONTAINER,
                    "--https-key-store-password=" + KEYSTORE_PASSWORD,
                    "--hostname-strict=false");

        /*
         * Consume logs from the container and expose the HTTP ports.
         */
        withLogConsumer(new SimpleLogConsumer(CLASS, "KEYCLOAK"));
        withExposedPorts(HTTPS_PORT, HTTP_PORT);
        withStartupAttempts(3);
        waitingFor(Wait.forLogMessage(".*Listening on:.*", 1)
                       .withStartupTimeout(Duration.ofMinutes(5)));

        /*
         * Finally, create the administrative API instance.
         */
        keycloakAdmin = new KeycloakAdmin(this);
    }

    /**
     * Generate a self-signed PKCS12 keystore for the Keycloak HTTPS port
     *
     * @return The bytes of the keystore.
     */
    private byte[] generateKeystore() {
        final String methodName = "generateKeystore";

        File keystoreFile = null;
        try {
            File dir = Files.createTempDirectory("keycloak-keystore").toFile();
            keystoreFile = new File(dir, "keystore.p12");

            String host = DockerClientFactory.instance().dockerHostIpAddress();
            List<String> sans = new ArrayList<>(Arrays.asList("DNS:localhost", "IP:127.0.0.1"));
            sans.add((host.matches("\\d+\\.\\d+\\.\\d+\\.\\d+") ? "IP:" : "DNS:") + host);

            String keytool = System.getProperty("java.home") + File.separator + "bin" + File.separator + "keytool";
            List<String> cmd = Arrays.asList(keytool,
                                             "-genkeypair",
                                             "-alias", "keycloak",
                                             "-keystore", keystoreFile.getAbsolutePath(),
                                             "-storetype", "PKCS12",
                                             "-storepass", KEYSTORE_PASSWORD,
                                             "-keypass", KEYSTORE_PASSWORD,
                                             "-keyalg", "RSA",
                                             "-keysize", "2048",
                                             "-sigalg", "SHA256withRSA",
                                             "-validity", "30",
                                             "-dname", "CN=localhost",
                                             "-ext", "SAN=" + String.join(",", sans));
            Log.info(CLASS, methodName, "Generating Keycloak keystore: " + cmd);

            Runtime.getRuntime().exec(cmd.toArray(new String[0])).waitFor();

            return Files.readAllBytes(keystoreFile.toPath());
        } catch (Exception e) {
            throw new RuntimeException("Failed to generate the Keycloak keystore.", e);
        } finally {
            if (keystoreFile != null) {
                keystoreFile.delete();
                keystoreFile.getParentFile().delete();
            }
        }
    }

    @Override
    public void start() {
        Log.info(CLASS, "start", "Starting " + CLASS.getName() + " testcontainer...");
        try {
            super.start();
            Log.info(CLASS, "start", CLASS.getName() + " testcontainer started.");
        } catch (RuntimeException e) {
            Log.error(CLASS, "start", e, CLASS.getName() + " testcontainer failed to start.");
            throw e;
        }

        /*
         * Create the test realm.
         *
         * The default realm the Keycloak docker image ships configured with is a restricted word,
         * so to avoid it proliferating across our source and configuration, create a new realm here.
         *
         * We can still use the same admin user from the default realm.
         */
        long end = System.currentTimeMillis() + 60000; // Retry for 1 minute.
        while (true) {
            try {
                keycloakAdmin.createRealm(TEST_REALM);
                break;
            } catch (Exception e) {
                if (System.currentTimeMillis() > end) {
                    Log.error(CLASS, "start", e, CLASS.getName() + " failed to create realm " + TEST_REALM + " .");
                    throw new RuntimeException("Failed to create realm " + TEST_REALM, e);
                } else {
                    Log.error(CLASS, "start", e, CLASS.getName() + " failed to create realm " + TEST_REALM + " . Retrying in 5 seconds...");
                    try {
                        Thread.sleep(5000);
                    } catch (InterruptedException ie) {
                        // Ignore.
                    }
                }
            }
        }
    }

    /**
     * Get the remote HTTPS port on the container.
     *
     * @return the remote HTTPS port.
     */
    public Integer getRemoteHttpPort() {
        return getMappedPort(HTTP_PORT);
    }

    /**
     * Get the remote HTTPS port on the container.
     *
     * @return the remote HTTPS port.
     */
    public Integer getRemoteHttpsPort() {
        return getMappedPort(HTTPS_PORT);
    }

    /**
     * Get the {@link KeycloakAdmin} instance to make admin API request to the Keycloak server.
     *
     * @return The {@link KeycloakAdmin} instance.
     */
    public KeycloakAdmin getKeycloakAdmin() {
        return keycloakAdmin;
    }

    /**
     * Get the root REST HTTP endpoint.
     *
     * @return The root REST HTTP endpoint.
     */
    public String getRootHttpEndpoint() {
        return "http://" + getHost() + ":" + getRemoteHttpPort();
    }

    /**
     * Get the root REST HTTPS endpoint.
     *
     * @return The root REST HTTPS endpoint.
     */
    public String getRootHttpsEndpoint() {
        return "https://" + getHost() + ":" + getRemoteHttpsPort();
    }

    /**
     * Download and install the Keycloak OpenId configuration into the server's resources/security directory.
     *
     * @param realm  The keycloak realm.
     * @param server The Liberty server to copy the file to.
     * @throws Exception If there was an issue downloading or installing the configuration file from Keycloak.
     */
    public void downloadOpenidConfiguration(String realm, LibertyServer server) throws Exception {
        /*
         * Create the request.
         */
        HttpGet request = new HttpGet(getRootHttpEndpoint() + "/realms/" + realm + "/.well-known/openid-configuration");

        /*
         * Create an HTTP client and execute the request.
         */
        try (CloseableHttpClient httpClient = HttpClients.createDefault()) {
            try (CloseableHttpResponse response = httpClient.execute(request)) {
                if (HttpStatus.SC_OK != response.getStatusLine().getStatusCode()) {
                    throw new Exception("Unable to retrieve the Openid configuration for the realm. HTTP status code: " + response.getStatusLine().getStatusCode());
                }

                /*
                 * Write the response to the OpenId configuration file.
                 */
                String file = server.getServerRoot() + "/resources/security/" + realm + "-openIdConfiguration.json";
                try (PrintWriter out = new PrintWriter(file)) {
                    out.println(KeycloakUtils.getStringResponse(response));
                }
            }
        }
    }

    /**
     * Download and install the Keycloak SAML IDP metadata descriptor into the server's resources/security directory.
     *
     * @param realm   The keycloak realm.
     * @param servers The Liberty servers to copy the file to.
     * @throws Exception If there was an issue downloading or installing the metadata file from Keycloak.
     */
    public void downloadSamlDescriptor(String realm, LibertyServer... servers) throws Exception {
        final String methodName = "downloadSamlDescriptor";

        /*
         * Create the request.
         */
        HttpGet request = new HttpGet(getRootHttpsEndpoint() + "/realms/" + realm + "/protocol/saml/descriptor");

        /*
         * Create an HTTP client and execute the request.
         */
        try (CloseableHttpClient httpClient = KeycloakUtils.getInsecureHttpClient()) {
            try (CloseableHttpResponse response = httpClient.execute(request)) {
                if (HttpStatus.SC_OK != response.getStatusLine().getStatusCode()) {
                    throw new Exception("Unable to retrieve the SAML descriptor for the realm. HTTP status code: " + response.getStatusLine().getStatusCode());
                }

                /*
                 * Write the response to the metadata file in the server.
                 */
                String content = KeycloakUtils.getStringResponse(response);
                Log.info(CLASS, methodName, "SAML descriptor file content: \n\n" + content);
                for (LibertyServer server : servers) {
                    String file = server.getServerRoot() + "/resources/security/" + realm + "-samlIdpMetadata.xml";
                    Log.info(CLASS, methodName, "Writing SAML descriptor file to " + file);
                    try (PrintWriter out = new PrintWriter(file)) {
                        out.println(content);
                    }
                }
            }
        }
    }

    /**
     * Create a trust store from the Keycloak certificate and copy it to <code>/resources/security/truststore.p12</code>
     * for each of the servers.
     *
     * @param password The password for the trust store.
     * @param servers  The servers to copy to.
     * @throws Exception If there was an error creating the keystore(s).
     */
    public void createTrustFromKeycloak(String password, LibertyServer... servers) throws Exception {
        /*
         * Get the TLS certificate for the Keycloak server and copy to the Liberty servers.
         */
        try {
            Certificate[] certs = HttpUtils.getServerCertificates(getRootHttpsEndpoint());

            KeyStore ks = KeyStore.getInstance("PKCS12");
            ks.load(null, null);
            ks.setEntry("keycloak", new KeyStore.TrustedCertificateEntry(certs[0]), null);

            for (LibertyServer server : servers) {
                ks.store(new FileOutputStream(server.getServerRoot() + "/resources/security/truststore.p12"), password.toCharArray());
            }

        } catch (Exception e) {
            throw new Exception("Failed to generate truststore with Keycloak certificate.", e);
        }
    }
}
