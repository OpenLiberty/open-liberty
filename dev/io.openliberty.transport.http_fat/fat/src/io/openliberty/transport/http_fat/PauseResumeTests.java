/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.transport.http_fat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.logging.Logger;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.ibm.websphere.simplicity.ProgramOutput;
import com.ibm.websphere.simplicity.ShrinkHelper;

import componenttest.annotation.Server;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.custom.junit.runner.Mode;
import componenttest.custom.junit.runner.Mode.TestMode;
import componenttest.topology.impl.LibertyServer;

/**
 * Pause and resume of the default HTTP endpoint. The tests do not depend on the transport, so they run
 * against whichever one the server uses (the Channel Framework, or Netty when it is enabled).
 *
 * The endpoint is paused and resumed with the "server pause" and "server resume" commands. The tests check
 * that a paused endpoint refuses new connections, that a request already in flight is allowed to finish
 * (the endpoint drains instead of resetting it), and that the endpoint comes back after a resume, including
 * when it is resumed straight after being paused.
 */
@RunWith(FATRunner.class)
@Mode(TestMode.FULL)
public class PauseResumeTests {

    private static final Logger LOG = Logger.getLogger(PauseResumeTests.class.getName());

    private static final String APP_NAME = "pauseResumeApp";
    private static final String SERVLET_PATH = "/" + APP_NAME + "/PauseResumeServlet";
    /** Written by the servlet when a delayed request has reached it. */
    private static final String STARTED_MARKER = "PauseResumeServlet: delayed request started";

    private static final String PAUSE_COMPLETED = "CWWKE0938I";
    private static final String RESUME_COMPLETED = "CWWKE0939I";

    /** Must match chainQuiesceTimeout in the PauseResume server.xml. */
    private static final long QUIESCE_TIMEOUT_MS = 15 * 1000;

    private static final int COMMAND_TIMEOUT_MS = 30 * 1000;
    private static final int SOCKET_TIMEOUT_MS = 30 * 1000;

    @Server("PauseResume")
    public static LibertyServer server;

    @BeforeClass
    public static void setUp() throws Exception {
        ShrinkHelper.defaultApp(server, APP_NAME, "io.openliberty.transport.http.pauseresume.servlet");
        server.addInstalledAppForValidation(APP_NAME);
        server.startServer(PauseResumeTests.class.getSimpleName() + ".log");
    }

    @AfterClass
    public static void tearDown() throws Exception {
        if (server != null && server.isStarted()) {
            server.stopServer();
        }
    }

    /** A failed test must not leave the endpoint paused for the next one. */
    @After
    public void ensureResumed() throws Exception {
        if (server != null && server.isStarted()) {
            server.executeServerScript("resume", null);
        }
    }

    // -------------------------------------------------------------------------
    // Tests
    // -------------------------------------------------------------------------

    /**
     * A paused endpoint stops listening, so a new connection is refused. After a resume it listens again and
     * serves requests.
     */
    @Test
    public void testPauseRefusesNewConnectionsAndResumeRestoresService() throws Exception {
        assertEquals("The endpoint should serve requests before the pause", "OK", getBody(SERVLET_PATH));

        pause();
        assertPortRefusesConnections();

        resume();
        assertEquals("The endpoint should serve requests after the resume", "OK", getBody(SERVLET_PATH));
    }

    /**
     * A request that is already being processed when the endpoint is paused must still complete. The endpoint
     * stops accepting new connections, but the connection of the in-flight request is left open so the
     * response can be written, instead of being reset.
     */
    @Test
    public void testInFlightRequestCompletesWhenEndpointPaused() throws Exception {
        server.setMarkToEndOfLog();
        CompletableFuture<String> inFlight = CompletableFuture.supplyAsync(() -> {
            try {
                return sendGet(SERVLET_PATH + "?delayMs=8000");
            } catch (IOException e) {
                throw new IllegalStateException("The in-flight request failed", e);
            }
        });
        assertNotNull("The delayed request never reached the servlet",
                      server.waitForStringInLogUsingMark(STARTED_MARKER, COMMAND_TIMEOUT_MS));

        pause();
        // The listener is closed while the request is still running.
        assertPortRefusesConnections();

        String response = inFlight.get(COMMAND_TIMEOUT_MS, TimeUnit.MILLISECONDS);
        LOG.info("In-flight response:\n" + response);
        assertTrue("The in-flight request should have succeeded: " + response, response.startsWith("HTTP/1.1 200"));
        assertTrue("The in-flight request should have run to completion: " + response, response.endsWith("DONE"));

        resume();
        assertEquals("The endpoint should serve requests after the resume", "OK", getBody(SERVLET_PATH));
    }

    /**
     * A request that is still running when the quiesce timeout expires must not hold the pause forever. The
     * connection is left open for the timeout, so the request gets that long to finish, and is then closed
     * and the client does not receive the response.
     */
    @Test
    public void testInFlightRequestIsClosedWhenQuiesceTimeoutExpires() throws Exception {
        // Long enough that the request is still running after the quiesce timeout, but not by much.
        final long delayMs = QUIESCE_TIMEOUT_MS + 10 * 1000;
        final AtomicLong finishedNanos = new AtomicLong();

        server.setMarkToEndOfLog();
        CompletableFuture<String> inFlight = CompletableFuture.supplyAsync(() -> {
            try {
                return sendGet(SERVLET_PATH + "?delayMs=" + delayMs);
            } catch (IOException e) {
                // A connection that is closed on the client mid-request is the expected outcome.
                return "IOException: " + e;
            } finally {
                finishedNanos.set(System.nanoTime());
            }
        });
        assertNotNull("The delayed request never reached the servlet",
                      server.waitForStringInLogUsingMark(STARTED_MARKER, COMMAND_TIMEOUT_MS));

        long pauseStartNanos = System.nanoTime();
        pause();

        String response = inFlight.get(delayMs, TimeUnit.MILLISECONDS);
        long closedAfterMs = TimeUnit.NANOSECONDS.toMillis(finishedNanos.get() - pauseStartNanos);
        LOG.info("In-flight request ended " + closedAfterMs + "ms after the pause started:\n" + response);

        assertFalse("The request should have been cut off by the quiesce timeout, not completed: " + response,
                    response.endsWith("DONE"));
        // Allow some slack for the scheduling of the close, but the request must have had the full timeout.
        assertTrue("The connection was closed before the quiesce timeout: " + closedAfterMs + "ms",
                   closedAfterMs >= QUIESCE_TIMEOUT_MS - 3000);
        assertTrue("The connection was not closed by the quiesce timeout: " + closedAfterMs + "ms",
                   closedAfterMs < QUIESCE_TIMEOUT_MS + 7000);

        resume();
        assertEquals("The endpoint should serve requests after the resume", "OK", getBody(SERVLET_PATH));
    }

    /**
     * Resuming straight after a pause must not find the endpoint half stopped. Each cycle has to end with
     * the endpoint listening and serving requests, and the pause and resume must not report a failure.
     */
    @Test
    public void testRepeatedPauseResumeCycles() throws Exception {
        for (int cycle = 1; cycle <= 5; cycle++) {
            LOG.info("Pause/resume cycle " + cycle);
            pause();
            resume();
            assertEquals("The endpoint should serve requests after cycle " + cycle, "OK", getBody(SERVLET_PATH));
        }
        // CWWKE0929E and CWWKE0930E report components that failed to pause or resume.
        assertTrue("A pause or resume reported a failed component",
                   server.findStringsInLogs("CWWKE0929E|CWWKE0930E").isEmpty());
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static void pause() throws Exception {
        server.setMarkToEndOfLog();
        ProgramOutput output = server.executeServerScript("pause", null);
        LOG.info("server pause output: " + output.getStdout());
        assertFalse("The pause command failed: " + output.getStdout(), output.getStdout().contains("failed"));
        assertNotNull("The pause did not complete", server.waitForStringInLogUsingMark(PAUSE_COMPLETED, COMMAND_TIMEOUT_MS));
    }

    private static void resume() throws Exception {
        server.setMarkToEndOfLog();
        ProgramOutput output = server.executeServerScript("resume", null);
        LOG.info("server resume output: " + output.getStdout());
        assertFalse("The resume command failed: " + output.getStdout(), output.getStdout().contains("failed"));
        assertNotNull("The resume did not complete", server.waitForStringInLogUsingMark(RESUME_COMPLETED, COMMAND_TIMEOUT_MS));
    }

    /**
     * The port must refuse a new connection. The listener is closed asynchronously, so poll briefly.
     */
    private static void assertPortRefusesConnections() throws Exception {
        long deadline = System.currentTimeMillis() + 10 * 1000;
        while (true) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress("localhost", server.getHttpDefaultPort()), 2000);
            } catch (IOException refused) {
                return;
            }
            if (System.currentTimeMillis() > deadline) {
                fail("The paused endpoint still accepts connections on port " + server.getHttpDefaultPort());
            }
            Thread.sleep(200);
        }
    }

    /** Sends a GET and returns the response body. */
    private static String getBody(String path) throws IOException {
        String response = sendGet(path);
        assertTrue("Unexpected response: " + response, response.startsWith("HTTP/1.1 200"));
        return response.substring(response.indexOf("\r\n\r\n") + 4);
    }

    /**
     * Sends a GET over a new connection with "Connection: close" and returns the whole response (status line,
     * headers and body) once the server closes the connection.
     */
    private static String sendGet(String path) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("localhost", server.getHttpDefaultPort()), SOCKET_TIMEOUT_MS);
            socket.setSoTimeout(SOCKET_TIMEOUT_MS);

            String request = "GET " + path + " HTTP/1.1\r\n"
                             + "Host: localhost:" + server.getHttpDefaultPort() + "\r\n"
                             + "Connection: close\r\n"
                             + "\r\n";
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.US_ASCII));
            out.flush();

            InputStream in = socket.getInputStream();
            ByteArrayOutputStream response = new ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = in.read(buffer)) != -1) {
                response.write(buffer, 0, read);
            }
            return response.toString(StandardCharsets.ISO_8859_1.name());
        }
    }
}
