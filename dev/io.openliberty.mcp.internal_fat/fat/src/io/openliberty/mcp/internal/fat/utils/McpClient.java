/*******************************************************************************
 * Copyright (c) 2025, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.utils;

import static io.openliberty.mcp.internal.fat.utils.TestConstants.ACCEPT;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.MCP_METHOD;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.MCP_NAME;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.MCP_PROTOCOL_VERSION;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.MCP_SESSION_ID;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.VALUE_ACCEPT_DEFAULT;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.VALUE_APPLICATION_JSON;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.VALUE_MCP_PROTOCOL_VERSION;
import static org.hamcrest.Matchers.containsString;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThat;

import java.io.InputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import javax.net.ssl.SSLContext;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.rules.ExternalResource;
import org.skyscreamer.jsonassert.JSONAssert;
import org.skyscreamer.jsonassert.JSONCompareMode;

import componenttest.topology.impl.LibertyServer;

/**
 * A client for testing the MCP server. Handles session setup, standard header
 * propagation, and session teardown.
 *
 * <h2>Creating a client</h2>
 * Use the {@link Builder} to construct an instance:
 *
 * <pre>{@code
 * // As a JUnit @Rule (session opened before each test, closed after):
 * @Rule
 * public McpClient client = McpClient.builder(server, "/myApp").build();
 *
 * // Manually managed (e.g. when you need multiple sessions):
 * try (McpClient client = McpClient.builder(server, "/myApp").build()) {
 *     client.initialize();
 *     client.callMCP(jsonRequest);
 * }
 * }</pre>
 *
 * <h2>Making requests</h2>
 * <ul>
 * <li>{@link #callMCP(String)} — standard call; applies all client-level auth and session
 * headers, expects HTTP 200 with a response body.</li>
 * <li>{@link #callMCPRaw(String)} — full control over expected status code,
 * per-call auth override, and custom endpoint path. Use for negative/exceptional test
 * cases.</li>
 * <li>{@link #callTool(String)} / {@link #callTool(String, Map)} — calls a tool and returns a
 * {@link ToolResponse} to assert on with {@link ToolResponseMatcher}.</li>
 * <li>{@link #request(String, JSONObject)} / {@link #toolCallRequest(String, Map)} /
 * {@link #callTool(McpRequest)} — build a request separately from sending it, e.g. to
 * know its id before the response arrives. {@code request} is the one place that fills
 * in the JSON-RPC envelope and allocates request ids, for every method.</li>
 * <li>{@link #initializeParams()} — build the {@code params} of an
 * {@code initialize} request, for {@code client.request("initialize", initializeParams())}.</li>
 * <li>{@link #call(McpRequest)} / {@link #call(String)} — send any request and return a
 * {@link JsonRpcResponse} to assert on with {@link JsonRpcResponseMatcher}.
 * {@code call(String)} accepts a malformed body.</li>
 * <li>{@link #call(McpRequest, Class)} — like {@link #call(McpRequest)}, but returns the given
 * kind of response, e.g. {@link ToolResponse}. {@code callTool} uses it.</li>
 * <li>{@link #callMCPNotification(String)} — sends a notification, expects HTTP 202 with
 * no response body.</li>
 * <li>{@link #listAllTools()} — convenience method that follows pagination to return all tools.</li>
 * </ul>
 *
 * <h2>HTTPS</h2>
 * Pass an {@link SSLContext} via {@link Builder#sslContext(SSLContext)} to make all requests
 * over TLS. When set, the client uses the secure port and the supplied context to trust
 * self-signed certificates.
 */
public class McpClient extends ExternalResource implements AutoCloseable {

    private static final Class<?> c = McpClient.class;

    /** The protocol version the server assumes when a request has no {@code MCP-Protocol-Version} header. */
    private static final String DEFAULT_PROTOCOL_VERSION = "2025-03-26";

    private final LibertyServer server;
    private final String contextRoot;
    private final StateMode mode;
    private final String username;
    private final String password;
    private final String bearerToken;

    /** The protocol version this client speaks, sent in the {@code MCP-Protocol-Version} header. */
    private final String protocolVersion;

    /** Non-null when this client speaks HTTPS. */
    private final SSLContext sslContext;
    private final HttpClient httpClient;

    /**
     * Optional fallback HTTP client used for {@link #getDiscoveryHttpClient()} when this
     * client has no {@link SSLContext}. Allows plain-HTTP MCP clients to follow discovery
     * URLs that point to HTTPS endpoints (e.g. Keycloak) without switching the MCP
     * transport to HTTPS.
     */
    private HttpClient discoveryHttpClient;

    private static final String DEFAULT_MCP_PATH = "/mcp";
    private final String path;
    private boolean sessionDeleted = false;
    private String sessionId;
    /** Source of the id of every request built by {@link #request(String, JSONObject)}; the first request, normally {@code initialize}, gets id 1. */
    private final AtomicInteger nextRequestId = new AtomicInteger(1);

    public static enum StateMode {
        /** Uses sessions and session IDs to maintain state across requests. */
        STATEFUL,
        /** Each request is independent with no session information. */
        STATELESS
    }

    // -------------------------------------------------------------------------
    // Builder
    // -------------------------------------------------------------------------

    /**
     * Returns a new {@link Builder} for the given server and context root.
     *
     * @param server the Liberty server to target
     * @param contextRoot the context root of the MCP application (leading {@code /} optional)
     */
    public static Builder builder(LibertyServer server, String contextRoot) {
        return new Builder(server, contextRoot);
    }

    /**
     * Fluent builder for {@link McpClient}.
     *
     * <p>Only {@code server} and {@code contextRoot} are required. All other options have
     * sensible defaults: stateful mode, no authentication, plain HTTP, default MCP path, and the
     * protocol version of the current repeat (see {@link McpTestVersion#current()}).
     */
    public static final class Builder {
        private final LibertyServer server;
        private final String contextRoot;
        private String path = DEFAULT_MCP_PATH;
        private StateMode mode = StateMode.STATEFUL;
        private String username;
        private String password;
        private String bearerToken;
        private SSLContext sslContext;
        private String protocolVersion = McpTestVersion.current();

        private Builder(LibertyServer server, String contextRoot) {
            this.server = server;
            this.contextRoot = contextRoot;
        }

        /** Sets the MCP endpoint path (default: {@code /mcp}). */
        public Builder path(String path) {
            this.path = path;
            return this;
        }

        /** Sets whether the server is in stateful or stateless mode (default: {@link StateMode#STATEFUL}). */
        public Builder mode(StateMode mode) {
            this.mode = mode;
            return this;
        }

        /** Configures Basic Authentication credentials applied to every request. */
        public Builder basicAuth(String username, String password) {
            this.username = username;
            this.password = password;
            return this;
        }

        /** Configures a Bearer token applied to every request. */
        public Builder bearerToken(String token) {
            this.bearerToken = token;
            return this;
        }

        /**
         * Configures TLS. When set, all MCP requests and discovery requests are made over HTTPS
         * using the supplied context to trust self-signed certificates.
         */
        public Builder sslContext(SSLContext sslContext) {
            this.sslContext = sslContext;
            return this;
        }

        /**
         * Sets the protocol version this client speaks (default: {@link McpTestVersion#current()}).
         * From 2026-07-28, every request body this client sends also carries the version in {@code params._meta}.
         */
        public Builder protocolVersion(String protocolVersion) {
            this.protocolVersion = protocolVersion;
            return this;
        }

        /** Builds and returns a new {@link McpClient}. */
        public McpClient build() {
            if (bearerToken != null && username != null) {
                throw new IllegalStateException("McpClient.Builder: basicAuth and bearerToken are mutually exclusive — set one or the other, not both.");
            }
            return new McpClient(this);
        }
    }

    private McpClient(Builder b) {
        super();
        this.server = b.server;
        this.contextRoot = b.contextRoot.startsWith("/") ? b.contextRoot : "/" + b.contextRoot;
        this.path = b.path.startsWith("/") ? b.path : "/" + b.path;
        this.mode = b.mode;
        this.username = b.username;
        this.password = b.password;
        this.bearerToken = b.bearerToken;
        this.protocolVersion = b.protocolVersion;
        this.sslContext = b.sslContext;
        this.httpClient = sslContext == null ? HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build() : HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                                                                                                                                .sslContext(sslContext).build();
    }

    // -------------------------------------------------------------------------
    // URL helpers
    // -------------------------------------------------------------------------

    private String getMcpPath() {
        return contextRoot + path;
    }

    private String getMcpUrl() {
        if (sslContext != null) {
            return "https://" + server.getHostname() + ":" + server.getHttpDefaultSecurePort() + getMcpPath();
        }
        return "http://" + server.getHostname() + ":" + server.getHttpDefaultPort() + getMcpPath();
    }

    /** Returns the protocol version this client speaks. */
    public String getProtocolVersion() {
        return protocolVersion;
    }

    /** Returns the {@link LibertyServer} this client targets. */
    public LibertyServer getServer() {
        return server;
    }

    /** Returns the context root of the MCP application (always starts with {@code /}). */
    public String getContextRoot() {
        return contextRoot;
    }

    /** Returns {@code true} when this client makes MCP requests over HTTPS. */
    public boolean isSecure() {
        return sslContext != null;
    }

    /**
     * Returns the {@link SSLContext} used by this client, or {@code null} if plain HTTP.
     * Useful when creating a new authenticated client that should share the same TLS config.
     */
    public SSLContext getSslContext() {
        return sslContext;
    }

    /**
     * Sets a fallback {@link HttpClient} used for discovery requests when this
     * client is plain HTTP but the discovery chain includes HTTPS endpoints (e.g. Keycloak).
     *
     * @param client the HTTP client to use for discovery requests
     * @return {@code this} for fluent chaining
     */
    public McpClient withDiscoveryClient(HttpClient client) {
        this.discoveryHttpClient = client;
        return this;
    }

    /**
     * Returns the appropriate {@link HttpClient} for discovery requests.
     * Priority: discovery client > this client's HTTP client.
     */
    public HttpClient getDiscoveryHttpClient() {
        return discoveryHttpClient != null ? discoveryHttpClient : httpClient;
    }

    // -------------------------------------------------------------------------
    // Lifecycle (ExternalResource / AutoCloseable)
    // -------------------------------------------------------------------------

    /**
     * Sends the MCP {@code initialize} request and stores the resulting session ID.
     * Called automatically when used as a JUnit {@code @Rule}; call manually when
     * managing the lifecycle yourself.
     *
     * <p>Protocol version 2026-07-28 has no {@code initialize} handshake: the server rejects {@code initialize} and
     * {@code notifications/initialized} for it. A stateful application still needs a session though, so a client using
     * 2026-07-28 does the handshake with {@link McpTestVersion#VERSION_DEFAULT}, and every later request uses 2026-07-28.
     *
     * @throws Exception if initialization fails
     */
    public void initialize() throws Exception {
        // Clear any stale session ID so it is not sent on the initialize request.
        sessionId = null;

        String handshakeVersion = McpTestVersion.isMetaVersion(protocolVersion) ? McpTestVersion.VERSION_DEFAULT : protocolVersion;

        McpRequest request = request("initialize", initializeParams().put("protocolVersion", handshakeVersion));

        HttpResponse<String> response = post(getMcpUrl(), request.toString(), handshakeVersion);

        if (response.statusCode() != 200) {
            throw new Exception("initialize failed with HTTP " + response.statusCode() + ": " + response.body());
        }

        // Validate the JSON-RPC envelope and required initialize result fields
        String expectedResponse = """
                        {
                          "jsonrpc": "2.0",
                          "id": "%s",
                          "result": {
                            "protocolVersion": "%s"
                          }
                        }
                        """.formatted(request.getId(), handshakeVersion);
        JSONAssert.assertEquals(expectedResponse, response.body(), JSONCompareMode.LENIENT);

        JSONObject json = new JSONObject(response.body());
        assertNull("initialize response must not contain a JSON-RPC error field", json.opt("error"));

        JSONObject result = json.getJSONObject("result");
        assertNotNull("initialize result must contain 'serverInfo'", result.opt("serverInfo"));
        assertNotNull("initialize result must contain 'capabilities'", result.opt("capabilities"));

        sessionId = response.headers().firstValue(MCP_SESSION_ID).orElse(null);
        switch (mode) {
            case STATEFUL -> assertNotNull("Mcp-Session-Id header must be present in stateful mode", sessionId);
            case STATELESS -> assertNull("Mcp-Session-Id header must be absent in stateless mode", sessionId);
        }

        String contentType = response.headers().firstValue("Content-Type").orElse(null);
        assertThat("Content-Type must be application/json", contentType, containsString(VALUE_APPLICATION_JSON));

        // Notify the server that initialization was successful
        callMCPNotification(envelope(null, "notifications/initialized", null).toString(), handshakeVersion);
    }

    /**
     * {@inheritDoc} — delegates to {@link #initialize()}.
     * <p>
     * TODO: when using protocol version 2026-07-28 this client should not automatically {@code initialize} here, or
     * {@link #deleteSession()} in {@link #close()}, because that version has no session. They are still done for every
     * version, using an older version for the handshake, because the server requires a session for a stateful application.
     */
    @Override
    protected void before() throws Throwable {
        initialize();
    }

    /**
     * Implements {@link AutoCloseable}: deletes the MCP session if stateful and not already
     * deleted. Call manually when managing the lifecycle outside of a JUnit {@code @Rule}.
     */
    @Override
    public void close() {
        if (mode.equals(StateMode.STATEFUL) && !sessionDeleted && sessionId != null) {
            try {
                deleteSession();
            } catch (Exception e) {
                throw new RuntimeException(e);
            }
        }
    }

    /** {@inheritDoc} — delegates to {@link #close()}. */
    @Override
    protected void after() {
        close();
    }

    /** Returns the {@code Mcp-Session-Id} of this client's session, or {@code null} if it has none (not initialized, or stateless mode). */
    public String getSessionId() {
        return this.sessionId;
    }

    /**
     * Marks the session as already deleted so that the automatic teardown does not attempt
     * to delete it again. Use this when the session has been invalidated externally (e.g.
     * by a server config change or explicit {@link #deleteSession()} call).
     */
    public void markSessionDeleted() {
        this.sessionDeleted = true;
    }

    /** Sends a DELETE request for the current session and marks it as deleted. */
    public void deleteSession() throws Exception {
        if (mode.equals(StateMode.STATEFUL)) {
            HttpRequest deleteRequest = HttpRequest.newBuilder()
                                                   .uri(URI.create(getMcpUrl()))
                                                   .header(MCP_SESSION_ID, sessionId)
                                                   .DELETE()
                                                   .build();
            HttpResponse<String> response = httpClient.send(deleteRequest, BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new Exception("deleteSession failed with HTTP " + response.statusCode() + ": " + response.body());
            }
            this.sessionDeleted = true;
        }
    }

    /**
     * Sends a DELETE request for the given session ID. Does not mark this client's session
     * as deleted — use this only when deleting a session belonging to another client (e.g.
     * to test cross-session deletion behaviour).
     */
    public void deleteSession(String mcpSessionId) throws Exception {
        if (mode.equals(StateMode.STATEFUL)) {
            HttpRequest deleteRequest = HttpRequest.newBuilder()
                                                   .uri(URI.create(getMcpUrl()))
                                                   .header(MCP_SESSION_ID, mcpSessionId)
                                                   .DELETE()
                                                   .build();
            HttpResponse<String> response = httpClient.send(deleteRequest, BodyHandlers.ofString());
            if (response.statusCode() != 200) {
                throw new Exception("deleteSession(" + mcpSessionId + ") failed with HTTP " + response.statusCode() + ": " + response.body());
            }
        }
    }

    // -------------------------------------------------------------------------
    // Core HTTP plumbing
    // -------------------------------------------------------------------------

    /**
     * Sends a POST to {@code url} with the standard MCP headers, the client's session ID,
     * and client-level auth credentials (Basic or Bearer). Does not validate the status code.
     *
     * <p>If this client speaks a protocol version which requires it (2026-07-28), the version is also
     * added to the {@code params._meta} of the body, see {@link #addProtocolVersionToMeta(String, String)}.
     */
    private HttpResponse<String> post(String url, String jsonBody) throws Exception {
        return post(url, jsonBody, protocolVersion);
    }

    /** As {@link #post(String, String)}, but sends the request with {@code version} rather than this client's protocol version. */
    private HttpResponse<String> post(String url, String jsonBody, String version) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                                                 .uri(URI.create(url))
                                                 .header(ACCEPT, VALUE_ACCEPT_DEFAULT)
                                                 .header(MCP_PROTOCOL_VERSION, version)
                                                 .header("Content-Type", VALUE_APPLICATION_JSON)
                                                 .POST(HttpRequest.BodyPublishers.ofString(addProtocolVersionToMeta(jsonBody, version)));

        // From protocol version 2026-07-28 every request must carry an Mcp-Method header which matches the body,
        // and tools/call requests must carry an Mcp-Name header which matches the tool name
        if (McpTestVersion.isMetaVersion(version)) {
            String method = extractMethod(jsonBody);
            if (method != null) {
                builder.header(MCP_METHOD, method);
            }
            String toolName = extractToolName(jsonBody);
            if (toolName != null) {
                builder.header(MCP_NAME, encodeHeaderValue(toolName));
            }
        }

        if (mode == StateMode.STATEFUL && sessionId != null) {
            builder.header(MCP_SESSION_ID, sessionId);
        }

        if (bearerToken != null) {
            builder.header("Authorization", "Bearer " + bearerToken);
        } else if (username != null && password != null) {
            String encoded = Base64.getEncoder().encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
            builder.header("Authorization", "Basic " + encoded);
        }

        return httpClient.send(builder.build(), BodyHandlers.ofString());
    }

    /**
     * From protocol version 2026-07-28, every request and notification must carry the protocol version and the
     * client capabilities in {@code params._meta}. This adds them to a body which lacks them (the capabilities
     * are empty), so that tests written without them, including those which pass a hand-written JSON string to
     * {@link #callMCP(String)}, can run with every protocol version.
     *
     * <p>The body is returned unchanged if this client's protocol version does not need them, if the body already
     * has the version in its {@code _meta} (so tests which set the {@code _meta} deliberately are not overridden),
     * or if the body is not a JSON object whose {@code params} and {@code _meta} are objects (so malformed
     * requests reach the server as written).
     *
     * <p>Requests sent with {@link #callMCPRaw(String)} get the same treatment, unless the call sets its own
     * protocol version with {@link RawCall#protocolVersion(String)} or {@link RawCall#noProtocolVersion()}, in
     * which case the test is controlling the protocol version and the body is sent as written.
     */
    private String addProtocolVersionToMeta(String jsonBody, String version) {
        if (!McpTestVersion.isMetaVersion(version)) {
            return jsonBody;
        }
        try {
            JSONObject json = new JSONObject(jsonBody);

            Object paramsValue = json.opt("params");
            if (paramsValue != null && !(paramsValue instanceof JSONObject)) {
                return jsonBody;
            }
            JSONObject params = paramsValue == null ? new JSONObject() : (JSONObject) paramsValue;

            Object metaValue = params.opt("_meta");
            if (metaValue != null && !(metaValue instanceof JSONObject)) {
                return jsonBody;
            }
            JSONObject meta = metaValue == null ? new JSONObject() : (JSONObject) metaValue;

            if (meta.has(McpTestVersion.META_PROTOCOL_VERSION)) {
                return jsonBody;
            }

            meta.put(McpTestVersion.META_PROTOCOL_VERSION, version);
            if (!meta.has(McpTestVersion.META_CLIENT_CAPABILITIES)) {
                meta.put(McpTestVersion.META_CLIENT_CAPABILITIES, new JSONObject());
            }
            params.put("_meta", meta);
            json.put("params", params);
            return json.toString();
        } catch (JSONException e) {
            // Not a JSON object: leave it for the server to reject
            return jsonBody;
        }
    }

    // -------------------------------------------------------------------------
    // Public call methods
    // -------------------------------------------------------------------------

    /**
     * Sends a standard MCP POST request. Applies all client-level auth and session headers.
     * Expects HTTP 200 with a response body.
     *
     * @param jsonRequestBody the JSON-RPC request body
     * @return the response body as a string
     * @throws Exception if the request fails or the response status is not 200
     */
    public String callMCP(String jsonRequestBody) throws Exception {
        if (mode == StateMode.STATEFUL && sessionId == null) {
            throw new IllegalStateException("In stateful mode but don't have a sessionId, did you forget to use @Rule or call initialize()?");
        }
        HttpResponse<String> response = post(getMcpUrl(), jsonRequestBody);
        if (response.statusCode() != 200) {
            throw new Exception("Unexpected HTTP status expected:<200> but was:<" + response.statusCode() + ">\nBody: " + response.body());
        }
        return response.body();
    }

    /**
     * Calls a tool that takes no arguments. See {@link #callTool(String, Map)}.
     *
     * @param toolName the name of the tool to call
     * @return the parsed response
     * @throws Exception if the request fails or the response status is not 200
     */
    public ToolResponse callTool(String toolName) throws Exception {
        return callTool(toolName, null);
    }

    /**
     * Sends a {@code tools/call} request, filling in the JSON-RPC envelope, and parses the
     * response. Use {@link ToolResponseMatcher} to assert on a tool result and
     * {@link JsonRpcResponseMatcher} to assert on a JSON-RPC error; both also validate the
     * JSON-RPC envelope of the response.
     *
     * @param toolName the name of the tool to call
     * @param arguments the tool arguments, or {@code null} to send no {@code arguments} field
     * @return the parsed response
     * @throws Exception if the request fails or the response status is not 200
     */
    public ToolResponse callTool(String toolName, Map<String, Object> arguments) throws Exception {
        return callTool(toolCallRequest(toolName, arguments));
    }

    /**
     * Like {@link #callTool(String, Map)}, but also sends a request {@code _meta} object.
     *
     * @param toolName the name of the tool to call
     * @param arguments the tool arguments, or {@code null} to send no {@code arguments} field
     * @param meta the entries of the request {@code _meta} object, or {@code null} to send none
     * @return the parsed response
     * @throws Exception if the request fails or the response status is not 200
     */
    public ToolResponse callTool(String toolName, Map<String, Object> arguments, Map<String, Object> meta) throws Exception {
        return callTool(toolCallRequest(toolName, arguments, meta));
    }

    /**
     * Sends a {@code tools/call} request built by {@link #toolCallRequest(String, Map)} and parses
     * the response. Use this instead of {@link #callTool(String, Map)} when the test needs the
     * request id before the response arrives, e.g. to cancel the request.
     *
     * @param request the request to send
     * @return the parsed response
     * @throws Exception if the request fails or the response status is not 200
     */
    public ToolResponse callTool(McpRequest request) throws Exception {
        return call(request, ToolResponse.class);
    }

    /**
     * Builds, without sending it, a {@code tools/call} request for a tool that takes no arguments.
     * See {@link #toolCallRequest(String, Map)}.
     */
    public McpRequest toolCallRequest(String toolName) {
        return toolCallRequest(toolName, null);
    }

    /**
     * Builds, without sending it, a {@code tools/call} request, filling in the JSON-RPC envelope
     * with a fresh request id. Send it with {@link #call(McpRequest)}, or with
     * {@link #callMCPRaw(String)} when the test needs control over the HTTP exchange (e.g. to
     * expect a 403).
     *
     * @param toolName the name of the tool to call
     * @param arguments the tool arguments, or {@code null} to send no {@code arguments} field
     * @return the request
     */
    public McpRequest toolCallRequest(String toolName, Map<String, Object> arguments) {
        return toolCallRequest(toolName, arguments, null);
    }

    /**
     * Like {@link #toolCallRequest(String, Map)}, but also sets the request {@code _meta} object.
     *
     * @param toolName the name of the tool to call
     * @param arguments the tool arguments, or {@code null} to send no {@code arguments} field
     * @param meta the entries of the request {@code _meta} object, or {@code null} to send none
     * @return the request
     */
    public McpRequest toolCallRequest(String toolName, Map<String, Object> arguments, Map<String, Object> meta) {
        try {
            JSONObject params = new JSONObject().put("name", toolName);
            if (arguments != null) {
                params.put("arguments", new JSONObject(arguments));
            }
            if (meta != null) {
                params.put("_meta", new JSONObject(meta));
            }
            return request("tools/call", params);
        } catch (JSONException e) {
            throw new IllegalArgumentException("Could not build a tools/call request for " + toolName, e);
        }
    }

    /**
     * Builds the default {@code params} of an {@code initialize} request for the latest GA protocol
     * version, with the default client capabilities and client info. Individual tests can update or
     * remove keys before sending the request. Pass the result to {@link #request(String, JSONObject)}.
     */
    public static JSONObject initializeParams() {
        try {
            return new JSONObject()
                                   .put("protocolVersion", VALUE_MCP_PROTOCOL_VERSION)
                                   .put("capabilities", new JSONObject("""
                                                   {
                                                     "roots": {
                                                       "listChanged": true
                                                     },
                                                     "sampling": {},
                                                     "elicitation": {}
                                                   }
                                                   """))
                                   .put("clientInfo", new JSONObject()
                                                                      .put("name", "fat-test-client")
                                                                      .put("title", "FAT Test Client")
                                                                      .put("version", "1.0.0"));
        } catch (JSONException e) {
            throw new IllegalArgumentException("Could not build the default initialize params", e);
        }
    }

    /**
     * Builds, without sending it, a JSON-RPC request for any method. This is the single place
     * where the JSON-RPC envelope ({@code jsonrpc}, {@code id}, {@code method}, {@code params})
     * is filled in for requests built by this client, and where request ids are allocated: each
     * call takes the next id from a per-client counter, as a string ({@code "1"}, {@code "2"}, ...),
     * so ids never repeat within one client. Send the request with {@link #call(McpRequest)}.
     *
     * @param method the JSON-RPC method, e.g. {@code ping} or {@code tools/list}
     * @param params the request params, or {@code null} to send no {@code params} field
     * @return the request
     */
    public McpRequest request(String method, JSONObject params) {
        String requestId = String.valueOf(nextRequestId.getAndIncrement());
        return new McpRequest(envelope(requestId, method, params));
    }

    /**
     * Builds the JSON-RPC envelope shared by requests and notifications, which differ only in
     * that a notification has no {@code id}.
     *
     * @param id the request id, or {@code null} for a notification
     * @param method the JSON-RPC method
     * @param params the params, or {@code null} to send no {@code params} field
     */
    private static JSONObject envelope(String id, String method, JSONObject params) {
        try {
            JSONObject json = new JSONObject().put("jsonrpc", "2.0");
            if (id != null) {
                json.put("id", id);
            }
            json.put("method", method);
            if (params != null) {
                json.put("params", params);
            }
            return json;
        } catch (JSONException e) {
            throw new IllegalArgumentException("Could not build a JSON-RPC message for " + method, e);
        }
    }

    /**
     * Sends a request built by this client and parses the response. Expects HTTP 200. Use
     * {@link JsonRpcResponseMatcher} to assert on the response.
     *
     * @param request the request to send
     * @return the parsed response
     * @throws Exception if the request fails or the response status is not 200
     */
    public JsonRpcResponse call(McpRequest request) throws Exception {
        return call(request, JsonRpcResponse.class);
    }

    /**
     * Sends a request built by this client and parses the response as the given type, e.g.
     * {@link ToolResponse} for a {@code tools/call} request. Expects HTTP 200.
     *
     * @param request the request to send
     * @param responseType the type of response to create
     * @return the parsed response
     * @throws Exception if the request fails or the response status is not 200
     */
    public <T extends JsonRpcResponse> T call(McpRequest request, Class<T> responseType) throws Exception {
        return createResponse(callMCP(request.toString()), request.getId(), protocolVersion, responseType);
    }

    /**
     * Sends an arbitrary request body, which need not be a valid JSON-RPC request, and parses the
     * response. Expects HTTP 200. Use this for tests of malformed requests.
     *
     * <p>The response is expected to have the {@code id} of the request if the body is a JSON
     * object with a string or integer {@code id}, and a {@code null} id otherwise. A parse error
     * or an invalid request error may also have a {@code null} id, as the server may not be able
     * to read the id of such a request.
     *
     * @param jsonRequestBody the request body
     * @return the parsed response
     * @throws Exception if the request fails or the response status is not 200
     */
    public JsonRpcResponse call(String jsonRequestBody) throws Exception {
        return createResponse(callMCP(jsonRequestBody), extractRequestId(jsonRequestBody), protocolVersion, JsonRpcResponse.class);
    }

    /**
     * Extracts the {@code id} from a raw JSON-RPC request body, or {@link JSONObject#NULL} if
     * the request is malformed or does not contain a string or integer {@code id}.
     */
    private static Object extractRequestId(String jsonRequestBody) {
        try {
            Object id = new JSONObject(jsonRequestBody).opt("id");
            if (id instanceof String || id instanceof Integer) {
                return id;
            }
        } catch (JSONException e) {
            // malformed body: the server can't know an id, so none is expected
        }
        return JSONObject.NULL;
    }

    /**
     * Extracts the {@code method} from a raw JSON-RPC request body, or {@code null} if
     * the request is malformed or does not contain a method.
     */
    private static String extractMethod(String jsonRequestBody) {
        try {
            return new JSONObject(jsonRequestBody).optString("method", null);
        } catch (JSONException e) {
            return null;
        }
    }

    /**
     * Extracts the tool name from a raw {@code tools/call} JSON-RPC request body, or {@code null}
     * if the request is not {@code tools/call} or does not contain a tool name in {@code params.name}.
     */
    private static String extractToolName(String jsonRequestBody) {
        try {
            JSONObject body = new JSONObject(jsonRequestBody);
            String method = JsonUtil.get(body, String.class, "method");
            String name = JsonUtil.get(body, String.class, "params", "name");
            if (!"tools/call".equals(method) || name == null) {
                return null;
            }
            return name;
        } catch (JSONException e) {
            // malformed body: there is no name to mirror
            return null;
        }
    }

    /**
     * The one place where the JSON of a response is turned into a response object, for every
     * kind of response. The response types share the constructor
     * {@code (JSONObject json, Object requestId, String protocolVersion)}.
     */
    private static <T extends JsonRpcResponse> T createResponse(String json, Object requestId, String protocolVersion, Class<T> responseType) throws Exception {
        return responseType.getDeclaredConstructor(JSONObject.class, Object.class, String.class)
                           .newInstance(new JSONObject(json), requestId, protocolVersion);
    }

    /**
     * Sends an MCP notification. Expects HTTP 202 with no response body.
     *
     * @param jsonRequestBody the JSON-RPC notification body (no {@code id} field)
     * @throws Exception if the request fails or the response is not 202
     */
    public void callMCPNotification(String jsonRequestBody) throws Exception {
        callMCPNotification(jsonRequestBody, protocolVersion);
    }

    private void callMCPNotification(String jsonRequestBody, String version) throws Exception {
        HttpResponse<String> response = post(getMcpUrl(), jsonRequestBody, version);
        if (response.statusCode() != 202) {
            throw new Exception("Unexpected HTTP status for notification expected:<202> but was:<" + response.statusCode() + ">\nBody: " + response.body());
        }
        String body = response.body();
        if (body != null && !body.isEmpty()) {
            throw new Exception("Notification request received a response body: " + body);
        }
    }

    /**
     * Sends {@code tools/list} requests, following {@code nextCursor} until there are no more
     * pages, and merges the pages.
     *
     * @return a synthesized JSON-RPC response string whose {@code result.tools} array holds the
     * tools from all pages and whose {@code id} is always 1
     * @throws Exception if a request fails or the response status is not 200
     */
    public String listAllTools() throws Exception {
        JSONArray allTools = new JSONArray();
        String cursor = null;
        String lastResponse = null;

        do {
            JSONObject params = cursor == null ? null : new JSONObject().put("cursor", cursor);
            lastResponse = callMCP(request("tools/list", params).toString());

            JSONObject jsonResponse = new JSONObject(lastResponse);
            JSONObject result = jsonResponse.getJSONObject("result");

            JSONArray tools = result.getJSONArray("tools");
            for (int i = 0; i < tools.length(); i++) {
                allTools.put(tools.get(i));
            }

            cursor = result.optString("nextCursor", null);
            if (cursor != null) {
                org.junit.Assert.assertTrue(!cursor.isEmpty());
            }
        } while (cursor != null);

        JSONObject combinedResult = new JSONObject();
        combinedResult.put("tools", allTools);

        JSONObject combinedResponse = new JSONObject();
        combinedResponse.put("jsonrpc", "2.0");
        combinedResponse.put("id", 1);
        combinedResponse.put("result", combinedResult);

        return combinedResponse.toString();
    }

    // -------------------------------------------------------------------------
    // Raw / low-level call method
    // -------------------------------------------------------------------------

    /**
     * Returns a {@link RawCall} builder for sending a low-level MCP POST request with full
     * caller control over the expected HTTP status code, per-call authentication, and endpoint
     * path. Chain options then call {@link RawCall#run()} to execute.
     *
     * <p>Use this for negative tests and other cases that do not fit the standard happy path.
     *
     * <p>Example — expect a 401 with no credentials:
     *
     * <pre>{@code
     * McpDetailedAuthResponse r = client.callMCPRaw(body).expectedStatus(401).run();
     * }</pre>
     *
     * <p>Example — per-call credentials on an existing session:
     *
     * <pre>{@code
     * client.callMCPRaw(body).basicAuth("testuser", "password").expectedStatus(403).run();
     * }</pre>
     *
     * @param jsonRequestBody the JSON-RPC request body
     * @return a {@link RawCall} builder ready to be configured and executed
     */
    public RawCall callMCPRaw(String jsonRequestBody) {
        return new RawCall(jsonRequestBody);
    }

    /**
     * Like {@link #callMCPRaw(String)}, for a request built by this client, e.g. with
     * {@link McpRequest#setMeta(Map)}.
     *
     * @param request the request to send
     * @return a {@link RawCall} builder ready to be configured and executed
     */
    public RawCall callMCPRaw(McpRequest request) {
        return new RawCall(request.toString());
    }

    // -------------------------------------------------------------------------
    // RawCall
    // -------------------------------------------------------------------------

    /**
     * Fluent builder for a single low-level MCP request. Obtain via
     * {@link McpClient#callMCPRaw(String)}; configure options; call {@link #run()} to execute.
     */
    public final class RawCall {
        private final String jsonRequestBody;
        private int expectedStatus = 200;
        private boolean anyStatus = false;
        private String mcpPath;
        private String sessionIdOverride;
        private String protocolVersionOverride;
        private boolean omitProtocolVersion = false;
        private String mcpMethodOverride;
        private boolean omitMcpMethod = false;
        private String mcpNameOverride;
        private boolean omitMcpName = false;
        private String basicAuthUsername;
        private String basicAuthPassword;

        private RawCall(String jsonRequestBody) {
            this.jsonRequestBody = jsonRequestBody;
        }

        /** Expected HTTP status code (default: 200). */
        public RawCall expectedStatus(int code) {
            this.expectedStatus = code;
            return this;
        }

        /** Accept any HTTP status code — disables the status assertion entirely. */
        public RawCall anyStatus() {
            this.anyStatus = true;
            return this;
        }

        /**
         * Overrides the MCP path for this single call, replacing the client's configured
         * path. Useful for testing a different endpoint within the same application.
         */
        public RawCall mcpPath(String path) {
            this.mcpPath = path;
            return this;
        }

        /** Override the session ID header for this single call only. */
        public RawCall sessionId(String sessionId) {
            this.sessionIdOverride = sessionId;
            return this;
        }

        /**
         * Override the {@code MCP-Protocol-Version} header for this single call only.
         * Useful for testing how the server handles unsupported or beta protocol versions.
         */
        public RawCall protocolVersion(String protocolVersion) {
            this.protocolVersionOverride = protocolVersion;
            return this;
        }

        /**
         * Omits the {@code MCP-Protocol-Version} header for this single call. When the header is
         * missing the server assumes protocol version {@code 2025-03-26}, which is the protocol
         * version of a response parsed by {@link #run(Class)}.
         */
        public RawCall noProtocolVersion() {
            this.omitProtocolVersion = true;
            return this;
        }

        /**
         * Override the {@code Mcp-Method} header for this single call only.
         */
        public RawCall mcpMethodHeader(String mcpMethodHeader) {
            this.mcpMethodOverride = mcpMethodHeader;
            return this;
        }

        /**
         * Omits the {@code Mcp-Method} header for this single call.
         */
        public RawCall noMcpMethodHeader() {
            this.omitMcpMethod = true;
            return this;
        }

        /**
         * Override the {@code Mcp-Name} header for this single call only.
         */
        public RawCall mcpNameHeader(String mcpNameHeader) {
            this.mcpNameOverride = mcpNameHeader;
            return this;
        }

        /**
         * Omits the {@code Mcp-Name} header for this single call.
         */
        public RawCall noMcpNameHeader() {
            this.omitMcpName = true;
            return this;
        }

        /**
         * Override the Basic Auth credentials for this single call only.
         * Use when the call must be made on an existing session but with different credentials,
         * e.g. testing that a cross-user request is rejected.
         */
        public RawCall basicAuth(String username, String password) {
            this.basicAuthUsername = username;
            this.basicAuthPassword = password;
            return this;
        }

        /**
         * Executes the request and parses the response body as the given type, e.g.
         * {@link ToolResponse} for a {@code tools/call} request. The response is expected to have the
         * id of the request, and its protocol version is the one set with {@link #protocolVersion(String)}.
         * Like {@link #run()}, expects HTTP 200 unless another status is set.
         *
         * @param responseType the type of response to create
         * @return the parsed response
         * @throws Exception if the HTTP call fails, the status does not match the expectation, or the body is not JSON
         */
        public <T extends JsonRpcResponse> T run(Class<T> responseType) throws Exception {
            return run().body(responseType);
        }

        /**
         * Executes the request and returns the detailed response.
         *
         * @return a {@link McpDetailedAuthResponse} with status code, headers, and body
         * @throws Exception if the HTTP call fails or the status does not match the expectation
         */
        public McpDetailedAuthResponse run() throws Exception {
            HttpRequest httpRequest = buildRequest();
            String url = httpRequest.uri().toString();

            HttpResponse<String> response = httpClient.send(httpRequest, BodyHandlers.ofString());

            if (!anyStatus && response.statusCode() != expectedStatus) {
                throw new Exception("[McpClient] callMCPRaw(" + url + ") -> HTTP "
                                    + response.statusCode() + " (expected " + expectedStatus + ")\nBody: " + response.body());
            }

            String version = omitProtocolVersion ? DEFAULT_PROTOCOL_VERSION : protocolVersionOverride != null ? protocolVersionOverride : protocolVersion;

            return new McpDetailedAuthResponse(
                                               response.statusCode(),
                                               response.body(),
                                               extractRequestId(jsonRequestBody),
                                               version,
                                               response.headers());
        }

        /**
         * Sends the request and returns as soon as the response headers arrive, without reading the body.
         * <p>
         * The caller reads the body from the returned stream, for example to read server-sent events as they arrive.
         * Closing the stream closes the connection, which is how a client cancels a request in protocol version
         * 2026-07-28.
         *
         * @return the response, whose body is the stream the server is writing to
         * @throws Exception if the HTTP call fails
         */
        public HttpResponse<InputStream> openStream() throws Exception {
            return httpClient.send(buildRequest(), BodyHandlers.ofInputStream());
        }

        private HttpRequest buildRequest() {
            String url = mcpPath != null ? (sslContext != null ? "https://" + server.getHostname() + ":" + server.getHttpDefaultSecurePort() : "http://" + server.getHostname()
                                                                                                                                               + ":" + server.getHttpDefaultPort())
                                           + contextRoot + mcpPath : getMcpUrl();

            // A test which sets its own protocol version (or omits it) is controlling the version, so send its body as written
            String body = protocolVersionOverride == null && !omitProtocolVersion ? addProtocolVersionToMeta(jsonRequestBody, protocolVersion) : jsonRequestBody;

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                                                     .uri(URI.create(url))
                                                     .header(ACCEPT, VALUE_ACCEPT_DEFAULT)
                                                     .header("Content-Type", VALUE_APPLICATION_JSON)
                                                     .POST(HttpRequest.BodyPublishers.ofString(body));
            String effectiveVersion = DEFAULT_PROTOCOL_VERSION;
            if (!omitProtocolVersion) {
                effectiveVersion = protocolVersionOverride != null ? protocolVersionOverride : protocolVersion;
                builder.header(MCP_PROTOCOL_VERSION, effectiveVersion);
            }

            if (!omitMcpMethod) {
                if (mcpMethodOverride != null) {
                    builder.header(MCP_METHOD, mcpMethodOverride);
                } else if (McpTestVersion.isMetaVersion(effectiveVersion)) {
                    String method = extractMethod(jsonRequestBody);
                    if (method != null) {
                        builder.header(MCP_METHOD, method);
                    } else {
                        throw new IllegalArgumentException("Cannot extract 'method' from request body for protocol version 2026-07-28. "
                                                           + "Specify .mcpMethodHeader(\"...\") or .noMcpMethodHeader() explicitly on callMCPRaw(). Body: "
                                                           + jsonRequestBody);
                    }
                }
            }

            String mcpNameHeader = resolveMcpName(effectiveVersion);
            if (mcpNameHeader != null) {
                builder.header(MCP_NAME, mcpNameHeader);
            }

            // sessionIdOverride takes precedence over the client's session ID
            if (sessionIdOverride != null) {
                builder.header(MCP_SESSION_ID, sessionIdOverride);
            } else if (mode == StateMode.STATEFUL && sessionId != null) {
                builder.header(MCP_SESSION_ID, sessionId);
            }

            // Per-call basicAuth override takes precedence over client-level credentials.
            if (basicAuthUsername != null && basicAuthPassword != null) {
                String encoded = Base64.getEncoder()
                                       .encodeToString((basicAuthUsername + ":" + basicAuthPassword).getBytes(StandardCharsets.UTF_8));
                builder.header("Authorization", "Basic " + encoded);
            } else if (bearerToken != null) {
                builder.header("Authorization", "Bearer " + bearerToken);
            } else if (username != null && password != null) {
                String encoded = Base64.getEncoder()
                                       .encodeToString((username + ":" + password).getBytes(StandardCharsets.UTF_8));
                builder.header("Authorization", "Basic " + encoded);
            }

            return builder.build();
        }

        /**
         * Works out the value of the {@code Mcp-Name} header, or {@code null} if the header is not to be sent.
         */
        private String resolveMcpName(String effectiveVersion) {
            if (omitMcpName) {
                return null;
            }
            if (mcpNameOverride != null) {
                return mcpNameOverride;
            }
            if (!McpTestVersion.isMetaVersion(effectiveVersion)) {
                return null;
            }
            String name = extractToolName(jsonRequestBody);
            if (name == null) {
                return null;
            }

            return encodeHeaderValue(name);
        }
    }

    /**
     * Encodes a value for an {@code Mcp-Name} header as a conforming client does: as-is if it is plain
     * ASCII which is safe in a header, otherwise as {@code =?base64?<Base64 of the UTF-8 value>?=}.
     */
    private static String encodeHeaderValue(String value) {
        boolean safe = !value.isEmpty() && value.charAt(0) > ' ' && value.charAt(value.length() - 1) > ' '
                       && value.chars().allMatch(ch -> ch == ' ' || (ch >= 0x21 && ch <= 0x7E));
        boolean looksEncoded = value.startsWith("=?base64?") && value.endsWith("?=");
        if (safe && !looksEncoded) {
            return value;
        }
        return "=?base64?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    // -------------------------------------------------------------------------
    // Response record
    // -------------------------------------------------------------------------

    /**
     * Detailed response data returned by {@link RawCall#run()}.
     */
    public record McpDetailedAuthResponse(
                                          int statusCode,
                                          String body,
                                          Object requestId,
                                          String protocolVersion,
                                          HttpHeaders headers) {

        /** Value of the {@code WWW-Authenticate} response header, or {@code null} if absent. */
        public String wwwAuthenticate() {
            return headers != null ? headers.firstValue("WWW-Authenticate").orElse(null) : null;
        }

        /** Value of the {@code Content-Type} response header, or {@code null} if absent. */
        public String contentType() {
            return headers != null ? headers.firstValue("Content-Type").orElse(null) : null;
        }

        /** Value of the {@code Mcp-Session-Id} response header, or {@code null} if absent. */
        public String sessionId() {
            return headers != null ? headers.firstValue(MCP_SESSION_ID).orElse(null) : null;
        }

        /**
         * Parses the response body as the given {@link JsonRpcResponse} type (e.g. {@link ToolResponse}).
         *
         * @param responseType the type of response to create
         * @return the parsed response
         * @throws Exception if the body is not JSON
         */
        public <T extends JsonRpcResponse> T body(Class<T> responseType) throws Exception {
            return createResponse(body, requestId, protocolVersion, responseType);
        }
    }

    // -------------------------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------------------------

    private static String urlEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }
}