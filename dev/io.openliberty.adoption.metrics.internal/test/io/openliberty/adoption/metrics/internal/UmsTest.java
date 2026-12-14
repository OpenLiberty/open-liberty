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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.Test;

import com.ibm.json.java.JSONArray;
import com.ibm.json.java.JSONObject;

public class UmsTest {

    private static final long DAY = 1794355200000L; // 2026-11-11T00:00:00Z

    private static Map<String, Object> none() {
        return new HashMap<String, Object>();
    }

    private static Map<String, String> env(String... kv) {
        Map<String, String> m = new HashMap<String, String>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(kv[i], kv[i + 1]);
        }
        return m;
    }

    // ---- UmsConfig ----

    @Test
    public void notConfiguredWithoutUrl() {
        assertNull(UmsConfig.resolve(none(), env("UMS_TOKEN", "t")));
    }

    @Test
    public void notConfiguredWithoutToken() {
        assertNull(UmsConfig.resolve(none(), env("UMS_URL", "ums.example.com")));
    }

    @Test
    public void tokenAndUrlFromEnvironment() {
        UmsConfig c = UmsConfig.resolve(none(), env("UMS_URL", "ums.example.com", "UMS_TOKEN", "abc"));
        assertNotNull(c);
        assertEquals("https://ums.example.com/api/v1/event", c.endpoint);
        assertEquals("abc", c.token);
        assertNull(c.certificateFile);
        assertEquals(UmsConfig.FORMAT_MAPPING, c.payloadFormat);
    }

    @Test
    public void serverXmlWinsOverEnvironment() {
        Map<String, Object> p = new HashMap<String, Object>();
        p.put("umsUrl", "https://from-xml:8080");
        p.put("umsCertificateFile", "/etc/ums/tls.crt");
        p.put("umsPayloadFormat", "standalone");
        UmsConfig c = UmsConfig.resolve(p, env("UMS_URL", "from-env", "UMS_TOKEN", "abc"));
        assertEquals("https://from-xml:8080/api/v1/event", c.endpoint);
        assertEquals("/etc/ums/tls.crt", c.certificateFile);
        assertEquals(UmsConfig.FORMAT_STANDALONE, c.payloadFormat);
    }

    @Test
    public void unknownFormatFallsBackToMapping() {
        UmsConfig c = UmsConfig.resolve(none(), env("UMS_URL", "h", "UMS_TOKEN", "t", "UMS_PAYLOAD_FORMAT", "flat"));
        assertEquals(UmsConfig.FORMAT_MAPPING, c.payloadFormat);
    }

    @Test
    public void tokenReadFromMountedSecretFile() throws IOException {
        Path f = Files.createTempFile("ums-token", "");
        try {
            Files.write(f, "file-token\n".getBytes(StandardCharsets.UTF_8));
            UmsConfig c = UmsConfig.resolve(none(), env("UMS_URL", "h", "UMS_TOKEN_FILE", f.toString()));
            assertEquals("file-token", c.token);
        } finally {
            Files.deleteIfExists(f);
        }
    }

    @Test
    public void missingTokenFileMeansNotConfigured() {
        assertNull(UmsConfig.resolve(none(), env("UMS_URL", "h", "UMS_TOKEN_FILE", "/does/not/exist")));
    }

    @Test
    public void endpointNormalisation() {
        assertEquals("https://h/api/v1/event", UmsConfig.endpoint("h"));
        assertEquals("https://h:8080/api/v1/event", UmsConfig.endpoint(" h:8080/ "));
        assertEquals("http://h/api/v1/event", UmsConfig.endpoint("http://h"));
        assertEquals("https://h/api/v1/event", UmsConfig.endpoint("https://h/api/v1/event"));
    }

    // ---- UmsPayload ----

    @Test
    public void timestampIsUtcWholeSeconds() {
        assertEquals("2026-11-11T00:00:00Z", UmsPayload.timestamp(DAY));
    }

    @Test
    public void mappedPayloadCarriesMappingIdAndAttributes() throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<String, Object>();
        attrs.put("version", "26.0.0.9");
        attrs.put("is_containerized", 1);
        JSONObject metric = firstMetric(UmsPayload.mapped("liberty_adoption", attrs, DAY));
        assertEquals("2026-11-11T00:00:00Z", metric.get("measurementTimestamp"));
        assertEquals(1L, ((Number) metric.get("metricQuantity")).longValue());
        assertEquals("26.0.0.9", metric.get("version"));
        assertEquals(1L, ((Number) metric.get("is_containerized")).longValue());
        JSONObject top = (JSONObject) ((JSONArray) JSONArray.parse(UmsPayload.mapped("liberty_adoption", attrs, DAY))).get(0);
        assertEquals("liberty_adoption", top.get("mappingId"));
    }

    @Test
    public void mappedPayloadEscapesValues() throws Exception {
        Map<String, Object> attrs = new LinkedHashMap<String, Object>();
        attrs.put("features", "a\"b\\c");
        assertEquals("a\"b\\c", firstMetric(UmsPayload.mapped("m", attrs, DAY)).get("features"));
    }

    @Test
    public void standalonePayloadIsAdoptionWithReadyToolProductId() throws Exception {
        String json = UmsPayload.standalone(UmsPayload.PRODUCT_ID_OPEN_LIBERTY, "Open Liberty", "inst-1", DAY);
        JSONObject instance = (JSONObject) ((JSONArray) ((JSONObject) ((JSONArray) JSONArray.parse(json)).get(0)).get("instances")).get(0);
        assertEquals("inst-1", instance.get("instanceId"));
        JSONObject metric = (JSONObject) ((JSONArray) instance.get("metrics")).get(0);
        assertEquals("faee6552d7104cc49c4cc1222ff6ea32", metric.get("productId"));
        assertEquals("Open Liberty", metric.get("productName"));
        assertEquals("INSTANCE_COUNT", metric.get("metricName"));
        assertEquals("ADOPTION", metric.get("metricType"));
        assertEquals("2026-11-11T00:00:00Z", metric.get("measurementTimestamp"));
        assertFalse(json.contains("mappingId"));
    }

    private static JSONObject firstMetric(String json) throws Exception {
        JSONObject top = (JSONObject) ((JSONArray) JSONArray.parse(json)).get(0);
        JSONObject instance = (JSONObject) ((JSONArray) top.get("instances")).get(0);
        return (JSONObject) ((JSONArray) instance.get("metrics")).get(0);
    }

    // ---- UmsClient ----

    @Test
    public void postSendsBearerTokenAndJsonBodyAndReportsStatus() throws Exception {
        final java.util.concurrent.atomic.AtomicReference<String> auth = new java.util.concurrent.atomic.AtomicReference<String>();
        final java.util.concurrent.atomic.AtomicReference<String> type = new java.util.concurrent.atomic.AtomicReference<String>();
        final java.util.concurrent.atomic.AtomicReference<String> method = new java.util.concurrent.atomic.AtomicReference<String>();
        final java.util.concurrent.atomic.AtomicReference<String> body = new java.util.concurrent.atomic.AtomicReference<String>();
        final int[] status = { 200 };
        com.sun.net.httpserver.HttpServer server = com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/api/v1/event", new com.sun.net.httpserver.HttpHandler() {
            @Override
            public void handle(com.sun.net.httpserver.HttpExchange ex) throws IOException {
                auth.set(ex.getRequestHeaders().getFirst("Authorization"));
                type.set(ex.getRequestHeaders().getFirst("Content-Type"));
                method.set(ex.getRequestMethod());
                java.io.ByteArrayOutputStream in = new java.io.ByteArrayOutputStream();
                byte[] buf = new byte[256];
                int n;
                while ((n = ex.getRequestBody().read(buf)) > 0) {
                    in.write(buf, 0, n);
                }
                body.set(new String(in.toByteArray(), StandardCharsets.UTF_8));
                byte[] reply = "reply".getBytes(StandardCharsets.UTF_8);
                ex.sendResponseHeaders(status[0], reply.length);
                ex.getResponseBody().write(reply);
                ex.close();
            }
        });
        server.start();
        try {
            String url = "http://127.0.0.1:" + server.getAddress().getPort();
            UmsConfig c = UmsConfig.resolve(none(), env("UMS_URL", url, "UMS_TOKEN", "secret-token"));
            String json = UmsPayload.standalone(UmsPayload.PRODUCT_ID_OPEN_LIBERTY, "Open Liberty", "i", DAY);

            UmsClient.Response ok = UmsClient.post(c, json);
            assertTrue(ok.isSuccess());
            assertEquals("POST", method.get());
            assertEquals("Bearer secret-token", auth.get());
            assertEquals("application/json", type.get());
            assertEquals(json, body.get());

            status[0] = 500;
            UmsClient.Response failed = UmsClient.post(c, json);
            assertFalse(failed.isSuccess());
            assertEquals(500, failed.status);
            assertEquals("reply", failed.body);
        } finally {
            server.stop(0);
        }
    }

    @Test
    public void certificateFileWithoutCertificateIsRejected() throws IOException {
        Path f = Files.createTempFile("ums-cert", ".crt");
        try {
            Files.write(f, "not a certificate".getBytes(StandardCharsets.UTF_8));
            try {
                UmsClient.sslContext(f.toString());
                assertTrue("expected an exception", false);
            } catch (java.security.GeneralSecurityException expected) {
                // fine: no certificate in the file
            }
        } finally {
            Files.deleteIfExists(f);
        }
    }
}
