/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.protocol;

import static io.openliberty.mcp.internal.fat.utils.TestConstants.ACCEPT;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.MCP_METHOD;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.MCP_NAME;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.MCP_PROTOCOL_VERSION;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.MCP_SESSION_ID;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.VALUE_ACCEPT_DEFAULT;
import static org.hamcrest.Matchers.containsString;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

import componenttest.topology.impl.LibertyServer;
import componenttest.topology.utils.HttpRequest;

/**
 * Helpers for tests which send requests using a chosen {@code MCP-Protocol-Version} header to an
 * MCP application.
 * <p>
 * {@link io.openliberty.mcp.internal.fat.utils.McpClient} can override the header on a POST with
 * {@code callMCPRaw(...).protocolVersion(...)}, but it cannot omit the header, send a DELETE with a chosen
 * version, read the {@code Mcp-Session-Id} response header, or initialize with a version other than 2025-11-25.
 * These helpers use {@link HttpRequest} directly to cover those cases.
 * <p>
 * Stateless applications need no session. For stateful applications use {@link #initialize} to obtain a session
 * and the {@code ...InSession} methods to send requests in it.
 */
public final class ProtocolVersionRequests {

    public static final String V_2025_03_26 = "2025-03-26";
    public static final String V_2025_06_18 = "2025-06-18";
    public static final String V_2025_11_25 = "2025-11-25";
    public static final String V_2026_07_28 = "2026-07-28";

    /** Start of the message sent to the client when the protocol version is not accepted */
    public static final String UNSUPPORTED_MESSAGE = "An unsupported MCP-Protocol-Version header was provided.";

    private static final String ECHO_REQUEST = """
                    {
                      "jsonrpc": "2.0",
                      "id": 1,
                      "method": "tools/call",
                      "params": {
                        "name": "echo",
                        "arguments": {
                          "input": "Hello"
                        }
                      }
                    }
                    """;

    /** The echo request with the _meta which carries the protocol version in the request body from 2026-07-28 */
    private static final String ECHO_REQUEST_WITH_META_2026_07_28 = """
                    {
                      "jsonrpc": "2.0",
                      "id": 1,
                      "method": "tools/call",
                      "params": {
                        "name": "echo",
                        "arguments": {
                          "input": "Hello"
                        },
                        "_meta": {
                          "io.modelcontextprotocol/protocolVersion": "2026-07-28",
                          "io.modelcontextprotocol/clientCapabilities": {}
                        }
                      }
                    }
                    """;

    private static final String PING_REQUEST = """
                    {
                      "jsonrpc": "2.0",
                      "id": 1,
                      "method": "ping"
                    }
                    """;

    private static final String NOTIFICATION = """
                    {
                      "jsonrpc": "2.0",
                      "method": "%s"
                    }
                    """;

    private static final String INITIALIZE_REQUEST = """
                    {
                      "jsonrpc": "2.0",
                      "id": 1,
                      "method": "initialize",
                      "params": {
                        "protocolVersion": "%s",
                        "clientInfo": {
                          "name": "test-client",
                          "version": "0.1"
                        },
                        "capabilities": {}
                      }
                    }
                    """;

    /**
     * The interesting parts of a successful initialize response.
     *
     * @param protocolVersion the protocolVersion in the result
     * @param sessionId the Mcp-Session-Id response header, or {@code null} if the application is stateless
     */
    public record InitializeResponse(String protocolVersion, String sessionId) {}

    /**
     * The kind of runtime the server is running as, which changes the form of the response to a request which is
     * rejected because of its protocol version.
     */
    public enum Kind {
        // Beta runtime responds JSON-RPC UnsupportedProtocolVersionError (-32022)
        BETA,
        GA
    }

    private ProtocolVersionRequests() {
        // utility class
    }

    /**
     * Sends a tools/call request for the echo tool and expects it to be accepted.
     *
     * @param protocolVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     */
    public static void assertEchoAccepted(LibertyServer server, String appName, String protocolVersion) throws Exception {
        assertEchoAcceptedInSession(server, appName, protocolVersion, null);
    }

    /**
     * Sends a tools/call request for the echo tool in a session and expects it to be accepted.
     *
     * @param protocolVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     * @param sessionId the value for the Mcp-Session-Id header, or {@code null} to omit the header
     */
    public static void assertEchoAcceptedInSession(LibertyServer server, String appName, String protocolVersion, String sessionId) throws Exception {
        String response = post(server, appName, protocolVersion, sessionId, echoRequest(protocolVersion), 200);
        assertThat("Expected the echo tool to run with protocol version " + protocolVersion,
                   response, containsString("Hello"));
    }

    /**
     * Sends a tools/call request for the echo tool and expects it to be rejected with HTTP 400.
     *
     * @param protocolVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     * @param expectedSupportedValues the exact list the server should report as supported, e.g. "2025-06-18"
     * @param runtime whether the server is running as a beta or a GA runtime, which changes the form of the error response
     */
    public static void assertEchoRejected(LibertyServer server, String appName, String protocolVersion, String expectedSupportedValues,
                                          Kind kind)
                    throws Exception {
        assertEchoRejectedInSession(server, appName, protocolVersion, null, expectedSupportedValues, kind);
    }

    /**
     * Sends a tools/call request for the echo tool in a session and expects it to be rejected with HTTP 400.
     *
     * @param protocolVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     * @param sessionId the value for the Mcp-Session-Id header, or {@code null} to omit the header
     * @param expectedSupportedValues the exact list the server should report as supported, e.g. "2025-06-18"
     * @param runtime whether the server is running as a beta or a GA runtime, which changes the form of the error response
     */
    public static void assertEchoRejectedInSession(LibertyServer server, String appName, String protocolVersion, String sessionId,
                                                   String expectedSupportedValues, Kind kind)
                    throws Exception {
        String response = post(server, appName, protocolVersion, sessionId, ECHO_REQUEST, 400);
        assertPostRejectedResponse(kind, protocolVersion, response, expectedSupportedValues);
    }

    /**
     * Sends an initialize request with no MCP-Protocol-Version header (as allowed for initialize) and returns the
     * protocol version the server selected.
     *
     * @param clientProtocolVersion the protocol version requested by the client in the initialize params
     * @return the protocolVersion in the result
     */
    public static String initializeAndGetProtocolVersion(LibertyServer server, String appName, String clientProtocolVersion) throws Exception {
        return initialize(server, appName, null, clientProtocolVersion).protocolVersion();
    }

    /**
     * Sends an initialize request and expects it to be accepted.
     *
     * @param headerVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     * @param clientProtocolVersion the protocol version requested by the client in the initialize params
     * @return the protocol version selected by the server and the session ID, if there is one
     */
    public static InitializeResponse initialize(LibertyServer server, String appName, String headerVersion, String clientProtocolVersion) throws Exception {
        HttpRequest request = newRequest(server, appName, headerVersion, null, String.format(INITIALIZE_REQUEST, clientProtocolVersion), 200);
        String response = request.run(String.class);
        String selectedVersion = new JSONObject(response).getJSONObject("result").getString("protocolVersion");
        return new InitializeResponse(selectedVersion, request.getResponseHeader(MCP_SESSION_ID));
    }

    /**
     * Sends an initialize request and expects it to be rejected with HTTP 400 because of its MCP-Protocol-Version header.
     *
     * @param headerVersion the value for the MCP-Protocol-Version header
     * @param clientProtocolVersion the protocol version requested by the client in the initialize params
     * @param expectedSupportedValues the exact list the server should report as supported, e.g. "2025-06-18"
     * @param runtime whether the server is running as a beta or a GA runtime, which changes the form of the error response
     */
    public static void assertInitializeRejected(LibertyServer server, String appName, String headerVersion, String clientProtocolVersion,
                                                String expectedSupportedValues, Kind kind)
                    throws Exception {
        String response = newRequest(server, appName, headerVersion, null, String.format(INITIALIZE_REQUEST, clientProtocolVersion), 400).run(String.class);
        assertPostRejectedResponse(kind, headerVersion, response, expectedSupportedValues);
    }

    /**
     * Sends a ping request and expects it to be rejected with HTTP 400 because of its MCP-Protocol-Version header.
     *
     * @param headerVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     * @param expectedSupportedValues the exact list the server should report as supported, e.g. "2025-06-18"
     * @param kind whether the server is running as a beta or a GA runtime, which changes the form of the error response
     */
    public static void assertPingRejected(LibertyServer server, String appName, String headerVersion, String expectedSupportedValues, Kind kind)
                    throws Exception {
        String response = newRequest(server, appName, headerVersion, null, PING_REQUEST, 400).run(String.class);
        assertPostRejectedResponse(kind, headerVersion, response, expectedSupportedValues);
    }

    /**
     * Sends a notification and expects it to be rejected with HTTP 400 because of its MCP-Protocol-Version header.
     *
     * @param headerVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     * @param method the notification method, e.g. "notifications/initialized"
     * @param expectedSupportedValues the exact list the server should report as supported, e.g. "2025-06-18"
     * @param kind whether the server is running as a beta or a GA runtime, which changes the form of the error response
     */
    public static void assertNotificationRejected(LibertyServer server, String appName, String headerVersion, String method,
                                                  String expectedSupportedValues, Kind kind)
                    throws Exception {
        String response = post(server, appName, headerVersion, null, NOTIFICATION.formatted(method), 400);
        assertPostRejectedResponse(kind, headerVersion, response, expectedSupportedValues);
    }

    /**
     * Sends a DELETE request for a session and expects the given HTTP status.
     *
     * @param protocolVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     * @param sessionId the value for the Mcp-Session-Id header, or {@code null} to omit the header
     * @return the response body
     */
    public static String delete(LibertyServer server, String appName, String protocolVersion, String sessionId, int expectedCode) throws Exception {
        HttpRequest request = new HttpRequest(server, "/" + appName + "/mcp")
                                                                             .requestProp(ACCEPT, VALUE_ACCEPT_DEFAULT)
                                                                             .method("DELETE")
                                                                             .expectCode(expectedCode);
        if (protocolVersion != null) {
            request = request.requestProp(MCP_PROTOCOL_VERSION, protocolVersion);
        }
        if (sessionId != null) {
            request = request.requestProp(MCP_SESSION_ID, sessionId);
        }
        return request.run(String.class);
    }

    /**
     * Sends a DELETE request for a session and expects it to be rejected with HTTP 400 because of its
     * MCP-Protocol-Version header.
     *
     * @param expectedSupportedValues the exact list the server should report as supported, e.g. "2025-06-18"
     */
    public static void assertDeleteRejected(LibertyServer server, String appName, String protocolVersion, String sessionId,
                                            String expectedSupportedValues)
                    throws Exception {
        assertRejectedResponse(protocolVersion, delete(server, appName, protocolVersion, sessionId, 400), expectedSupportedValues);
    }

    /**
     * Asserts that the response to a rejected POST is the right one for the runtime.
     * <p>
     * On a beta runtime it is the JSON-RPC UnsupportedProtocolVersionError (-32022) from the 2026-07-28 specification.
     * Otherwise it is the plain text message, so the response does not change until the feature is complete.
     */
    private static void assertPostRejectedResponse(Kind kind, String protocolVersion, String response, String expectedSupportedValues) throws Exception {
        if (kind == Kind.BETA) {
            assertUnsupportedProtocolVersionError(protocolVersion, response, expectedSupportedValues);
        } else {
            assertRejectedResponse(protocolVersion, response, expectedSupportedValues);
        }
    }

    /**
     * Asserts that a response body is the JSON-RPC UnsupportedProtocolVersionError (-32022).
     *
     * @param protocolVersion the MCP-Protocol-Version header which was sent, or {@code null} if it was omitted, in
     *     which case 2025-03-26 is expected as the requested version
     * @param response the response body
     * @param expectedSupportedValues the exact list the server should report as supported, e.g. "2025-11-25, 2025-06-18"
     */
    public static void assertUnsupportedProtocolVersionError(String protocolVersion, String response, String expectedSupportedValues) throws Exception {
        JSONObject error = new JSONObject(response).getJSONObject("error");
        assertEquals("Unexpected error code in " + response, -32022, error.getInt("code"));
        assertEquals("Unexpected error message in " + response, "Unsupported protocol version", error.getString("message"));

        JSONObject data = error.getJSONObject("data");
        assertEquals("Unexpected requested version in " + response, protocolVersion != null ? protocolVersion : V_2025_03_26, data.getString("requested"));

        JSONArray supported = data.getJSONArray("supported");
        List<String> actual = new ArrayList<>();
        for (int i = 0; i < supported.length(); i++) {
            actual.add(supported.getString(i));
        }
        assertEquals("Unexpected supported versions in " + response, List.of(expectedSupportedValues.split(", ")), actual);
    }

    /**
     * Asserts that a response is the error sent when the MCP-Protocol-Version header is not accepted.
     *
     * @param protocolVersion the value which was sent for the MCP-Protocol-Version header
     * @param response the response body
     * @param expectedSupportedValues the exact list the server should report as supported, e.g. "2025-06-18"
     */
    public static void assertRejectedResponse(String protocolVersion, String response, String expectedSupportedValues) {
        assertThat("Expected error message about unsupported protocol version " + protocolVersion,
                   response, containsString(UNSUPPORTED_MESSAGE));
        assertThat("Expected error message to list the supported versions",
                   response, containsString("Supported values: " + expectedSupportedValues));
    }

    /**
     * Builds the echo request. From 2026-07-28 the protocol version in the MCP-Protocol-Version header must match the
     * one in the body's _meta, so the _meta is only added when the header is for that version.
     */
    private static String echoRequest(String protocolVersion) {
        return V_2026_07_28.equals(protocolVersion) ? ECHO_REQUEST_WITH_META_2026_07_28 : ECHO_REQUEST;
    }

    /**
     * Sends a POST request with a JSON body and expects the given HTTP status.
     *
     * @param protocolVersion the value for the MCP-Protocol-Version header, or {@code null} to omit the header
     * @param sessionId the value for the Mcp-Session-Id header, or {@code null} to omit the header
     * @return the response body
     */
    private static String post(LibertyServer server, String appName, String protocolVersion, String sessionId, String body, int expectedCode) throws Exception {
        return newRequest(server, appName, protocolVersion, sessionId, body, expectedCode).run(String.class);
    }

    private static HttpRequest newRequest(LibertyServer server, String appName, String protocolVersion, String sessionId, String body,
                                          int expectedCode)
                    throws Exception {
        HttpRequest request = new HttpRequest(server, "/" + appName + "/mcp")
                                                                             .requestProp(ACCEPT, VALUE_ACCEPT_DEFAULT)
                                                                             .jsonBody(body)
                                                                             .method("POST")
                                                                             .expectCode(expectedCode);
        if (protocolVersion != null) {
            request = request.requestProp(MCP_PROTOCOL_VERSION, protocolVersion);
            if (V_2026_07_28.equals(protocolVersion)) {
                try {
                    String method = new JSONObject(body).optString("method", null);
                    if (method != null) {
                        request = request.requestProp(MCP_METHOD, method);
                    }
                } catch (Exception e) {
                    // If the body is malformed or not valid JSON (e.g., in negative tests),
                    // ignore so the raw request is sent to the server to test its error handling.
                }
            }
        }
        // From 2026-07-28 a tools/call request must carry the tool name in the Mcp-Name header
        if (V_2026_07_28.equals(protocolVersion) && body.contains("\"method\": \"tools/call\"")) {
            request = request.requestProp(MCP_NAME, "echo");
        }
        // From 2026-07-28 a tools/call request must carry the tool name in the Mcp-Name header
        if (V_2026_07_28.equals(protocolVersion) && body.contains("\"method\": \"tools/call\"")) {
            request = request.requestProp(MCP_NAME, "echo");
        }
        if (sessionId != null) {
            request = request.requestProp(MCP_SESSION_ID, sessionId);
        }
        return request;
    }
}