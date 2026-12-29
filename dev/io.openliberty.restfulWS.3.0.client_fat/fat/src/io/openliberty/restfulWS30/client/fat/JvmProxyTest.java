/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.restfulWS30.client.fat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.Proxy;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.ibm.websphere.simplicity.ShrinkHelper;
import com.ibm.websphere.simplicity.ShrinkHelper.DeployOptions;

import componenttest.annotation.Server;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.topology.impl.LibertyServer;
import io.openliberty.restfulWS30.client.fat.jvmproxy.ProxyProbeServlet;

@RunWith(FATRunner.class)
public class JvmProxyTest {
    private static final String APP_NAME = "jvmproxy";
    private static ServerSocket proxy;
    private static ExecutorService proxyExecutor;

    @Server(APP_NAME)
    public static LibertyServer server;

    @BeforeClass
    public static void setUp() throws Exception {
        proxy = new ServerSocket(0, 0, InetAddress.getByName("127.0.0.1"));
        proxy.setSoTimeout(15000);
        proxyExecutor = Executors.newSingleThreadExecutor();
        server.setJvmOptions(Arrays.asList("-Dio.openliberty.restfulWS.client.useJvmProxySettings=true",
                               "-Dhttp.proxyHost=127.0.0.1",
                               "-Dhttp.proxyPort=" + proxy.getLocalPort(),
                               "-Dhttps.proxyHost=127.0.0.1",
                               "-Dhttps.proxyPort=" + proxy.getLocalPort(),
                               "-Dhttp.nonProxyHosts=localhost|exact.invalid|*.bypass.invalid"));

        WebArchive war = ShrinkWrap.create(WebArchive.class, APP_NAME + ".war").addClass(ProxyProbeServlet.class);
        ShrinkHelper.exportDropinAppToServer(server, war, DeployOptions.SERVER_ONLY);
        server.startServer();
    }

    @AfterClass
    public static void tearDown() throws Exception {
        try {
            if (server.isStarted()) {
                server.stopServer();
            }
        } finally {
            if (proxy != null) {
                proxy.close();
            }
            if (proxyExecutor != null) {
                proxyExecutor.shutdownNow();
            }
        }
    }

    @Test
    public void testHttpAndHttpsUseJvmProxy() throws Exception {
        assertProxyRequest("http", "GET http://dummy.invalid/probe HTTP/1.1", "200 OK");
        assertProxyRequest("https", "CONNECT dummy.invalid:443 HTTP/1.1", "502 Bad Gateway");
    }

    @Test
    public void testHttpAndHttpsHonorNonProxyHosts() throws IOException {
        for (String scheme : Arrays.asList("http", "https")) {
            for (String host : Arrays.asList("exact", "wildcard")) {
                String result = probe(scheme, host);
                assertTrue(result, result.startsWith("UnknownHostException:"));
            }
        }
    }

    private static void assertProxyRequest(String scheme, String expectedRequest, String status) throws Exception {
        Future<String> request = proxyExecutor.submit(() -> recordRequest(status));
        try {
            assertEquals("HTTP " + status.substring(0, 3), probe(scheme, "outside"));
            assertEquals(expectedRequest, request.get(15, TimeUnit.SECONDS));
        } finally {
            request.cancel(true);
        }
    }

    private static String recordRequest(String status) throws IOException {
        try (Socket connection = proxy.accept()) {
            connection.setSoTimeout(5000);
            BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.US_ASCII));
            String requestLine = reader.readLine();
            String header;
            while ((header = reader.readLine()) != null && !header.isEmpty()) {
                // Consume request headers before sending the probe response.
            }
            connection.getOutputStream().write(("HTTP/1.1 " + status
                            + "\r\nContent-Length: 0\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
            return requestLine;
        }
    }

    private static String probe(String scheme, String host) throws IOException {
        URI endpoint = URI.create("http://" + server.getHostname() + ":" + server.getHttpDefaultPort()
                                  + "/" + APP_NAME + "/probe?scheme=" + scheme + "&host=" + host);
        HttpURLConnection connection = (HttpURLConnection) endpoint.toURL().openConnection(Proxy.NO_PROXY);
        connection.setConnectTimeout(5000);
        connection.setReadTimeout(10000);
        try {
            assertEquals(200, connection.getResponseCode());
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8))) {
                return reader.readLine();
            }
        } finally {
            connection.disconnect();
        }
    }
}
