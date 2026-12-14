/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.adoption.metrics.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Map;

/**
 * Where to send adoption data in a container: the IBM Usage Metering Service (UMS)
 * endpoint, bearer token and server certificate.
 *
 * <p>
 * Each value is read from the <code>&lt;adoptionMetrics&gt;</code> server.xml element first and
 * then from an environment variable, so the values can come straight from the ConfigMap
 * <code>ibm-usage-metering-upload-config</code> (<code>url</code>, <code>tls.crt</code>) and the
 * Secret <code>ibm-usage-metering-upload-token</code> (<code>token</code>) mounted into the pod.
 * Nothing has a default: when no URL or no token is configured, {@link #resolve} returns
 * <code>null</code> and nothing is sent.
 * </p>
 */
final class UmsConfig {

    static final String EVENT_PATH = "/api/v1/event";

    /** CR + mappingId payload carrying all the adoption attributes. Needs the CR from the deployment. */
    static final String FORMAT_MAPPING = "mapping";
    /** Self-contained payload with no CR. Carries no breakdown attributes. */
    static final String FORMAT_STANDALONE = "standalone";

    /** Full URL of the UMS event endpoint. */
    final String endpoint;
    /** Bearer token. Never log it. */
    final String token;
    /** PEM file with the UMS server certificate, or null to use the JVM's trust store. */
    final String certificateFile;
    final String payloadFormat;

    private UmsConfig(String endpoint, String token, String certificateFile, String payloadFormat) {
        this.endpoint = endpoint;
        this.token = token;
        this.certificateFile = certificateFile;
        this.payloadFormat = payloadFormat;
    }

    /** @return the configuration, or null when UMS is not configured. Never throws. */
    static UmsConfig resolve(Map<String, Object> props, Map<String, String> env) {
        String url = first(props, "umsUrl", env, "UMS_URL");
        if (url == null) {
            return null;
        }
        String token = first(props, null, env, "UMS_TOKEN");
        if (token == null) {
            String tokenFile = first(props, "umsTokenFile", env, "UMS_TOKEN_FILE");
            token = tokenFile == null ? null : readFile(tokenFile);
        }
        if (token == null) {
            return null;
        }
        String format = first(props, "umsPayloadFormat", env, "UMS_PAYLOAD_FORMAT");
        if (!FORMAT_STANDALONE.equals(format)) {
            format = FORMAT_MAPPING;
        }
        return new UmsConfig(endpoint(url), token, first(props, "umsCertificateFile", env, "UMS_CERT_FILE"), format);
    }

    /** The ConfigMap may hold a bare host, a host:port, or a full URL. */
    static String endpoint(String url) {
        String u = url.trim();
        if (!u.contains("://")) {
            u = "https://" + u;
        }
        while (u.endsWith("/")) {
            u = u.substring(0, u.length() - 1);
        }
        return u.endsWith(EVENT_PATH) ? u : u + EVENT_PATH;
    }

    private static String first(Map<String, Object> props, String propKey, Map<String, String> env, String envKey) {
        Object p = propKey == null ? null : props.get(propKey);
        String v = p == null ? null : p.toString().trim();
        if (v == null || v.isEmpty()) {
            v = env.get(envKey);
            v = v == null ? null : v.trim();
        }
        return v == null || v.isEmpty() ? null : v;
    }

    private static String readFile(String path) {
        try {
            String s = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8).trim();
            return s.isEmpty() ? null : s;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
