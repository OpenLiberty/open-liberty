/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.tool;

import static io.openliberty.mcp.internal.fat.suite.McpMainServerSuite.serverLifecycle;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.startsWith;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import componenttest.annotation.SkipForRepeat;
import componenttest.custom.junit.runner.FATRunner;
import io.openliberty.mcp.internal.fat.suite.BetaRepeatAction;
import io.openliberty.mcp.internal.fat.suite.McpMainServerSuite;
import io.openliberty.mcp.internal.fat.suite.McpProtocolRepeatAction;
import io.openliberty.mcp.internal.fat.tool.streamCloseCancellationApp.StreamCloseCancellationTools;
import io.openliberty.mcp.internal.fat.utils.McpClient;
import io.openliberty.mcp.internal.fat.utils.McpClient.McpDetailedAuthResponse;
import io.openliberty.mcp.internal.fat.utils.McpRequest;
import io.openliberty.mcp.internal.fat.utils.McpTestVersion;
import io.openliberty.mcp.internal.fat.utils.ToolStatus;
import io.openliberty.mcp.internal.fat.utils.ToolStatusClient;

/**
 * Tests that in protocol version 2026-07-28 a request is cancelled by the client closing its response stream,
 * rather than by sending {@code notifications/cancelled}.
 * <p>
 * The server cannot tell that a client has stopped listening unless it writes to the response, so it switches the
 * response to a Server-Sent Events stream the first time a tool asks whether it was cancelled, and then sends
 * comment lines (keep-alives) to find out whether the client is still there. These tests cover that behaviour:
 * <ul>
 * <li>the response stays plain JSON when no stream is needed</li>
 * <li>closing the stream cancels both synchronous and asynchronous tools</li>
 * <li>keep-alives are rate limited when a tool checks for cancellation in a tight loop</li>
 * <li>results and errors are sent as events once the stream is open</li>
 * <li>earlier protocol versions are not affected</li>
 * </ul>
 * <p>
 * 2026-07-28 is only available on a beta runtime (see {@link BetaRepeatAction}), so this class is skipped on a
 * normal runtime. The tests choose their protocol version themselves, so it is also skipped in the
 * {@link McpProtocolRepeatAction#v2025_11_25()} repeat on a beta runtime, because that would run them twice.
 * See {@link McpMainServerSuite} for the repeats.
 * Cancellation with {@code notifications/cancelled} for earlier versions is covered by {@link CancellationTest}.
 */
@RunWith(FATRunner.class)
@SkipForRepeat({ SkipForRepeat.NO_MODIFICATION, McpProtocolRepeatAction.ID_2025_11_25 })
public class CancellationStreamCloseBetaTest {

    // Server is managed by McpMainServerSuite — do NOT add @Server or copy the field here.
    private static final String APP_NAME = "cancellationStreamCloseBetaTest";
    private static final String V_2026_07_28 = McpTestVersion.VERSION_2026_07_28;
    private static final Map<String, Object> META_2026_07_28 = Map.of(McpTestVersion.META_PROTOCOL_VERSION, V_2026_07_28,
                                                                      McpTestVersion.META_CLIENT_CAPABILITIES, Map.of());
    private static final String EVENT_STREAM = "text/event-stream";
    private static final String JSON = "application/json";

    @Rule
    public McpClient client = McpClient.builder(serverLifecycle.getServer(), "/" + APP_NAME).build();

    @Rule
    public ToolStatusClient toolStatus = new ToolStatusClient(serverLifecycle.getServer(), "/" + APP_NAME);

    @BeforeClass
    public static void setup() throws Exception {
        serverLifecycle.getServer().setMarkToEndOfLog();
        // The tools throw OperationCancelledException when they are cancelled, which is expected
        serverLifecycle.getServer().addIgnoredErrors(List.of("OperationCancelledException"));
        WebArchive war = ShrinkWrap.create(WebArchive.class, APP_NAME + ".war")
                                   .addPackage(StreamCloseCancellationTools.class.getPackage())
                                   .addPackage(ToolStatus.class.getPackage());
        serverLifecycle.deployDropinApp(war);
    }

    @AfterClass
    public static void teardown() throws Exception {
        serverLifecycle.undeployDropinApp(APP_NAME);
    }

    /************************************************************
     * Cancellation by closing the stream
     ************************************************************/

    /**
     * The server cannot tell the client has gone until it writes to the stream, so the tool is only cancelled
     * after the server's next keep-alive fails. The tool reports that it saw the cancellation by releasing a latch.
     */
    @Test
    public void testClosingTheResponseStreamCancelsTheTool() throws Exception {
        assertClosingTheStreamCancels("streamCloseCancellationTool", "streamClose");
    }

    /**
     * An async tool sends its response from another thread, and the server must still notice the stream was closed.
     */
    @Test
    public void testClosingTheResponseStreamCancelsAnAsyncTool() throws Exception {
        assertClosingTheStreamCancels("asyncStreamCloseCancellationTool", "asyncStreamClose");
    }

    private void assertClosingTheStreamCancels(String toolName, String latchName) throws Exception {
        HttpResponse<InputStream> response = openToolStream(toolName, Map.of("latchName", latchName));

        assertEquals(200, response.statusCode());
        assertThat(contentType(response), startsWith(EVENT_STREAM));

        toolStatus.awaitStarted(latchName);
        response.body().close();

        toolStatus.awaitShouldEnd(latchName + StreamCloseCancellationTools.CANCELLED_SUFFIX);
    }

    /**
     * The tool is not cancelled just because the server switched to streaming.
     */
    @Test
    public void testResultIsSentAsAnEventWhenNotCancelled() throws Exception {
        assertResultIsSentAsAnEvent("streamCloseCancellationTool", "streamResult");
    }

    @Test
    public void testAsyncToolResultIsSentAsAnEventWhenNotCancelled() throws Exception {
        assertResultIsSentAsAnEvent("asyncStreamCloseCancellationTool", "asyncStreamResult");
    }

    private void assertResultIsSentAsAnEvent(String toolName, String latchName) throws Exception {
        HttpResponse<InputStream> response = openToolStream(toolName, Map.of("latchName", latchName));

        assertEquals(200, response.statusCode());
        assertThat(contentType(response), startsWith(EVENT_STREAM));
        assertEquals("no-cache", response.headers().firstValue("Cache-Control").orElse(null));
        assertEquals("no", response.headers().firstValue("X-Accel-Buffering").orElse(null));

        toolStatus.awaitStarted(latchName);
        toolStatus.signalShouldEnd(latchName);

        String data = readFirstDataEvent(response.body());
        assertNotNull("No data event received", data);
        assertThat(data, containsString("finished"));
    }

    /************************************************************
     * The response is only streamed when it needs to be
     ************************************************************/

    /**
     * A tool which never asks whether it was cancelled has no need of a stream, so the response is plain JSON,
     * as it is for earlier protocol versions.
     */
    @Test
    public void testResponseIsPlainJsonWhenToolNeverChecksForCancellation() throws Exception {
        McpDetailedAuthResponse response = client.callMCPRaw(request("neverChecksTool", Map.of()))
                                                 .protocolVersion(V_2026_07_28)
                                                 .run();

        assertEquals(200, response.statusCode());
        assertThat(response.contentType(), startsWith(JSON));
        assertThat(response.body(), containsString("done"));
        assertThat(response.body(), not(startsWith("data:")));
    }

    /**
     * Checking whether a tool was cancelled does not send a keep-alive if the tool finishes before one is due.
     */
    @Test
    public void testResponseIsPlainJsonWhenToolFinishesBeforeFirstProbeIsDue() throws Exception {
        final String latchName = "finishesQuickly";
        toolStatus.signalShouldEnd(latchName);

        McpDetailedAuthResponse response = client.callMCPRaw(request("streamCloseCancellationTool", Map.of("latchName", latchName)))
                                                 .protocolVersion(V_2026_07_28)
                                                 .run();

        assertEquals(200, response.statusCode());
        assertThat(response.contentType(), startsWith(JSON));
        assertThat(response.body(), containsString("finished"));
    }

    /************************************************************
     * Rate limiting
     ************************************************************/

    /**
     * A tool which calls {@code Cancellation.check()} in a tight loop must not flood the client with keep-alives.
     * The loop runs for 3.5 seconds and the interval between keep-alives is 1 second, so about 3 are expected.
     * Without rate limiting there would be a keep-alive for every call, which is many thousands.
     */
    @Test
    public void testKeepAlivesAreRateLimitedWhenToolChecksInATightLoop() throws Exception {
        HttpResponse<InputStream> response = openToolStream("tightLoopCheckTool", Map.of("durationMs", 3500));

        assertThat(contentType(response), startsWith(EVENT_STREAM));

        int keepAlives = 0;
        String data = null;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(response.body(), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.equals(":")) {
                    keepAlives++;
                } else if (line.startsWith("data:")) {
                    data = line;
                    break;
                }
            }
        }

        assertNotNull("No data event received", data);
        Matcher checks = Pattern.compile("checks=(\\d+)").matcher(data);
        assertTrue("Unexpected result: " + data, checks.find());
        assertTrue("The tool should have called check() many times, but called it " + checks.group(1) + " times",
                   Long.parseLong(checks.group(1)) > 1000);
        assertTrue("Expected at least 1 keep-alive but there were " + keepAlives, keepAlives >= 1);
        assertTrue("Expected at most 5 keep-alives but there were " + keepAlives, keepAlives <= 5);
    }

    /************************************************************
     * Errors once the stream is open
     ************************************************************/

    /**
     * Once the stream is open the HTTP status is already sent, so a tool error is sent as an event like any
     * other result.
     */
    @Test
    public void testToolErrorAfterStreamOpenIsSentAsAnEvent() throws Exception {
        HttpResponse<InputStream> response = openToolStream("errorAfterStreamOpenTool", Map.of("mode", "business"));

        assertEquals(200, response.statusCode());
        assertThat(contentType(response), startsWith(EVENT_STREAM));

        String data = readFirstDataEvent(response.body());
        assertNotNull("No data event received", data);
        assertThat(data, containsString("business failure after stream open"));
        assertThat(data, containsString("\"isError\":true"));
    }

    /**
     * A tool which is not authorised would normally get an HTTP 403, but once the stream is open that is no longer
     * possible, so it is reported as a JSON-RPC error inside the stream.
     */
    @Test
    public void testUnauthorizedAfterStreamOpenIsSentAsAnErrorEvent() throws Exception {
        HttpResponse<InputStream> response = openToolStream("errorAfterStreamOpenTool", Map.of("mode", "unauthorized"));

        assertEquals(200, response.statusCode());
        assertThat(contentType(response), startsWith(EVENT_STREAM));

        String data = readFirstDataEvent(response.body());
        assertNotNull("No data event received", data);
        assertThat(data, containsString("\"error\""));
        assertThat(data, containsString("not allowed after stream open"));
    }

    /************************************************************
     * Earlier protocol versions
     ************************************************************/

    /**
     * Earlier versions cancel with {@code notifications/cancelled}, so the response is never streamed, even for a
     * tool which asks whether it was cancelled.
     */
    @Test
    public void testEarlierProtocolVersionsAreNotStreamed() throws Exception {
        final String latchName = "earlierVersion";
        // Let the tool finish on its first check, so that this does not depend on how long it takes
        toolStatus.signalShouldEnd(latchName);

        McpRequest request = client.toolCallRequest("streamCloseCancellationTool", Map.of("latchName", latchName));
        // Say which version explicitly, because the client's default is the version of the current repeat
        McpDetailedAuthResponse response = client.callMCPRaw(request)
                                                 .protocolVersion(McpTestVersion.VERSION_DEFAULT)
                                                 .run();

        assertEquals(200, response.statusCode());
        assertThat(response.contentType(), startsWith(JSON));
        assertThat(response.body(), containsString("finished"));
        assertThat(response.body(), not(startsWith("data:")));
    }

    /************************************************************
     * Helpers
     ************************************************************/

    private McpRequest request(String toolName, Map<String, Object> args) {
        return client.toolCallRequest(toolName, args).setMeta(META_2026_07_28);
    }

    /**
     * Calls the tool and returns once the server has sent the response headers. The server only starts streaming
     * when the tool first checks whether it has been cancelled and a keep-alive is due, so this returns some time
     * after the tool starts.
     */
    private HttpResponse<InputStream> openToolStream(String toolName, Map<String, Object> args) throws Exception {
        return client.callMCPRaw(request(toolName, args))
                     .protocolVersion(V_2026_07_28)
                     .openStream();
    }

    private static String contentType(HttpResponse<?> response) {
        return response.headers().firstValue("Content-Type").orElse(null);
    }

    /**
     * Reads the stream until the first event with data, ignoring comment lines such as the server's keep-alives.
     *
     * @return the data of the event, or {@code null} if the stream ended without one
     */
    private String readFirstDataEvent(InputStream stream) throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("data:")) {
                    return line.substring("data:".length()).trim();
                }
            }
        }
        return null;
    }
}
