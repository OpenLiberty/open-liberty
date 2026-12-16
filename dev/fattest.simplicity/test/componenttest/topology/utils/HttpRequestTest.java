/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package componenttest.topology.utils;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.MockedStatic;
import org.mockito.Mockito;

import com.ibm.websphere.simplicity.log.Log;
import com.sun.net.httpserver.HttpServer;

/**
 * Unit tests for HttpRequest logging behaviour.
 */
public class HttpRequestTest {

    private static final String BODY = "secret-response-body";

    private HttpServer server;
    private String url;

    @Before
    public void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = BODY.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        url = "http://" + InetAddress.getLoopbackAddress().getHostAddress() + ":" + server.getAddress().getPort() + "/";
    }

    @After
    public void stopServer() {
        server.stop(0);
    }

    /**
     * A silent request must still return the response body, but must not write it to the log.
     */
    @Test
    public void testSilentRequestDoesNotLogResponseBody() throws Exception {
        try (MockedStatic<Log> log = Mockito.mockStatic(Log.class)) {
            String result = new HttpRequest(url).silent().run(String.class);

            assertEquals(BODY, result);
            log.verify(() -> Log.info(Mockito.<Class<?>> any(), anyString(), Mockito.contains(BODY)), never());
        }
    }

    /**
     * A non-silent request logs the response body.
     */
    @Test
    public void testNonSilentRequestLogsResponseBody() throws Exception {
        try (MockedStatic<Log> log = Mockito.mockStatic(Log.class)) {
            String result = new HttpRequest(url).run(String.class);

            assertEquals(BODY, result);

            ArgumentCaptor<String> messages = ArgumentCaptor.forClass(String.class);
            log.verify(() -> Log.info(Mockito.<Class<?>> any(), eq("run"), messages.capture()), Mockito.atLeastOnce());
            List<String> logged = new ArrayList<>(messages.getAllValues());
            assertTrue("Expected the response body to be logged, but got: " + logged,
                       logged.stream().anyMatch(m -> m.contains(BODY)));
            assertFalse(logged.isEmpty());
        }
    }
}
