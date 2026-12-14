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

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;

import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;

/**
 * Posts one payload to the UMS event endpoint. The server certificate is verified, and the host
 * name is checked, against the certificate file when one is configured. Short timeouts and no
 * retries: the caller never waits long and tries again the next day.
 */
final class UmsClient {

    static final int CONNECT_TIMEOUT_MS = 5000;
    static final int READ_TIMEOUT_MS = 10000;
    private static final int MAX_BODY_CHARS = 500;

    /** What UMS answered. A 200 only means the request was received, not that the event was stored. */
    static final class Response {
        final int status;
        final String body;

        Response(int status, String body) {
            this.status = status;
            this.body = body;
        }

        boolean isSuccess() {
            return status >= 200 && status < 300;
        }
    }

    private UmsClient() {
    }

    static Response post(UmsConfig config, String json) throws IOException, GeneralSecurityException {
        HttpURLConnection conn = (HttpURLConnection) new URL(config.endpoint).openConnection();
        try {
            if (conn instanceof HttpsURLConnection && config.certificateFile != null) {
                ((HttpsURLConnection) conn).setSSLSocketFactory(sslContext(config.certificateFile).getSocketFactory());
            }
            conn.setConnectTimeout(CONNECT_TIMEOUT_MS);
            conn.setReadTimeout(READ_TIMEOUT_MS);
            conn.setInstanceFollowRedirects(false);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + config.token);
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            conn.setFixedLengthStreamingMode(bytes.length);
            try (OutputStream out = conn.getOutputStream()) {
                out.write(bytes);
            }
            int status = conn.getResponseCode();
            InputStream in = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            return new Response(status, readBounded(in));
        } finally {
            conn.disconnect();
        }
    }

    /** Trust only the certificates in the file (the UMS service certificate or its CA). */
    static SSLContext sslContext(String pemFile) throws IOException, GeneralSecurityException {
        KeyStore trust = KeyStore.getInstance(KeyStore.getDefaultType());
        trust.load(null, null);
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        int i = 0;
        try (InputStream in = Files.newInputStream(Paths.get(pemFile))) {
            for (Certificate c : factory.generateCertificates(in)) {
                trust.setCertificateEntry("ums-" + i++, c);
            }
        }
        if (i == 0) {
            throw new GeneralSecurityException("No certificate found in " + pemFile);
        }
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(trust);
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(null, tmf.getTrustManagers(), null);
        return ctx;
    }

    private static String readBounded(InputStream in) throws IOException {
        if (in == null) {
            return "";
        }
        try (InputStream is = in) {
            ByteArrayOutputStream buf = new ByteArrayOutputStream();
            byte[] chunk = new byte[512];
            int n;
            while ((n = is.read(chunk)) > 0 && buf.size() < MAX_BODY_CHARS) {
                buf.write(chunk, 0, n);
            }
            String s = new String(buf.toByteArray(), StandardCharsets.UTF_8);
            return s.length() > MAX_BODY_CHARS ? s.substring(0, MAX_BODY_CHARS) : s;
        }
    }
}
