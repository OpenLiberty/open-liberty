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

import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.assertUnsupportedProtocolVersionError;
import static io.openliberty.mcp.internal.fat.suite.McpMainServerSuite.serverLifecycle;
import static io.openliberty.mcp.internal.fat.utils.DiscoverResponseMatcher.discoverResponse;
import static io.openliberty.mcp.internal.fat.utils.JsonRpcErrorCode.INVALID_PARAMS;
import static io.openliberty.mcp.internal.fat.utils.JsonRpcErrorCode.METHOD_NOT_FOUND;
import static io.openliberty.mcp.internal.fat.utils.JsonRpcResponseMatcher.jsonRpcResponse;
import static io.openliberty.mcp.internal.fat.utils.ToolResponseMatcher.toolResponse;
import static org.junit.Assert.assertThat;

import java.util.Map;

import org.hamcrest.Matcher;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.json.JSONObject;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import componenttest.annotation.SkipForRepeat;
import componenttest.custom.junit.runner.FATRunner;
import io.openliberty.mcp.internal.fat.suite.BetaRepeatAction;
import io.openliberty.mcp.internal.fat.suite.McpMainServerSuite;
import io.openliberty.mcp.internal.fat.tool.basicToolApp.BasicTools;
import io.openliberty.mcp.internal.fat.utils.DiscoverResponse;
import io.openliberty.mcp.internal.fat.utils.JsonRpcResponse;
import io.openliberty.mcp.internal.fat.utils.McpClient;
import io.openliberty.mcp.internal.fat.utils.McpRequest;
import io.openliberty.mcp.internal.fat.utils.ToolResponse;

/**
 * Tests the MCP method {@code server/discover}, which was added in protocol version 2026-07-28 and tells a client
 * the protocol versions, capabilities and identity of the server.
 * <p>
 * Unlike {@code initialize} and {@code ping}, it is not a pre-init method: a request for it carries the protocol
 * version in its {@code _meta} like any other 2026-07-28 request, and a version the server does not accept is
 * rejected with an error which lists the versions it does accept.
 * <p>
 * The method is not beta itself, but 2026-07-28 is a beta protocol version and it is only accepted on a beta
 * runtime. {@link McpMainServerSuite} repeats its tests on a beta runtime (see {@link BetaRepeatAction}), so the
 * tests which need 2026-07-28 to be usable are skipped in the repeat which runs on a normal runtime.
 */
@RunWith(FATRunner.class)
public class ServerDiscoverTest {

    // Server is managed by McpMainServerSuite — do NOT add @Server or copy the field here.
    private static final String APP_NAME = "serverDiscoverTest";

    private static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";
    private static final String META_CLIENT_INFO = "io.modelcontextprotocol/clientInfo";
    private static final String META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";

    /** The JSON-RPC error code of a header which does not match the body, from the 2026-07-28 specification */
    private static final int HEADER_MISMATCH = -32020;

    /** The versions a beta runtime lists: the beta version followed by the GA versions */
    private static final String[] ALL_VERSIONS = { "2026-07-28", "2025-11-25", "2025-06-18", "2025-03-26" };

    @Rule
    public McpClient client = McpClient.builder(serverLifecycle.getServer(), "/" + APP_NAME).build();

    @BeforeClass
    public static void setup() throws Exception {
        serverLifecycle.getServer().setMarkToEndOfLog();
        WebArchive war = ShrinkWrap.create(WebArchive.class, APP_NAME + ".war").addPackage(BasicTools.class.getPackage());
        serverLifecycle.deployDropinApp(war);
    }

    @AfterClass
    public static void teardown() throws Exception {
        serverLifecycle.undeployDropinApp(APP_NAME);
    }

    /** A discover request as sent by a 2026-07-28 client, which carries the protocol version in its _meta */
    private McpRequest discoverRequest() {
        return client.request("server/discover", null)
                     .setMeta(Map.of(META_PROTOCOL_VERSION, "2026-07-28",
                                     META_CLIENT_INFO, Map.of("name", "test-client", "version", "0.1"),
                                     META_CLIENT_CAPABILITIES, Map.of()));
    }

    /** A discover request without a _meta, as a client before 2026-07-28 would send it */
    private McpRequest discoverRequestWithoutMeta() {
        return client.request("server/discover", null);
    }

    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testServerDiscover() throws Exception {
        DiscoverResponse response = client.callMCPRaw(discoverRequest())
                                          .protocolVersion("2026-07-28")
                                          .run(DiscoverResponse.class);

        assertThat(response, discoverResponse().withSupportedVersions(ALL_VERSIONS)
                                               .withCapabilities(new JSONObject("{\"tools\": {\"listChanged\": false}}"))
                                               .withServerInfo(new JSONObject("{\"name\": \"mcp-server\", \"version\": \"1.0.0\"}"))
                                               .withCaching(0, "public"));
    }

    /**
     * The versions in the discover result are the ones the server will accept, so a client which picks the
     * newest of them for its next request does not get it rejected.
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testAdvertisedVersionIsAccepted() throws Exception {
        DiscoverResponse discover = client.callMCPRaw(discoverRequest())
                                          .protocolVersion("2026-07-28")
                                          .run(DiscoverResponse.class);
        String advertised = discover.getSupportedVersions().get(0);

        McpRequest echo = client.toolCallRequest("echo", Map.of("input", "Hello"))
                                .setMeta(Map.of(META_PROTOCOL_VERSION, advertised,
                                                META_CLIENT_CAPABILITIES, Map.of()));

        ToolResponse response = client.callMCPRaw(echo)
                                      .protocolVersion(advertised)
                                      .run(ToolResponse.class);

        assertThat(response, toolResponse().withTextContent("Hello"));
    }

    /**
     * server/discover is not a pre-init method, so the protocol version must be known when it is called. When the
     * server does not accept the version, it responds with an error which lists the versions it does accept, so
     * the client can try again with one of them.
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testServerDiscoverWithUnsupportedVersionListsSupportedVersions() throws Exception {
        String response = client.callMCPRaw(discoverRequest())
                                .protocolVersion("2022-02-02")
                                .expectedStatus(400)
                                .run()
                                .body();

        assertUnsupportedProtocolVersionError("2022-02-02", response, String.join(", ", ALL_VERSIONS));
    }

    /**
     * From 2026-07-28 the protocol version must be in the request _meta, and must match the header
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testServerDiscoverWithoutMetaIsRejected() throws Exception {
        JsonRpcResponse response = client.callMCPRaw(discoverRequestWithoutMeta())
                                         .protocolVersion("2026-07-28")
                                         .expectedStatus(400)
                                         .run(JsonRpcResponse.class);

        assertThat(response, jsonRpcResponse().withErrorCode(HEADER_MISMATCH));
    }

    /**
     * The client capabilities are required in the _meta of every 2026-07-28 request, including discover
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testServerDiscoverWithoutClientCapabilitiesIsRejected() throws Exception {
        McpRequest request = client.request("server/discover", null)
                                   .setMeta(Map.of(META_PROTOCOL_VERSION, "2026-07-28"));

        JsonRpcResponse response = client.callMCPRaw(request)
                                         .protocolVersion("2026-07-28")
                                         .expectedStatus(400)
                                         .run(JsonRpcResponse.class);

        assertThat(response, jsonRpcResponse().withErrorCode(INVALID_PARAMS));
    }

    /**
     * server/discover does not exist before 2026-07-28, so it is not found when the request says it is using an
     * earlier version
     */
    @Test
    public void testServerDiscoverIsNotFoundInEarlierVersions() throws Exception {
        for (String version : new String[] { "2025-11-25", "2025-06-18", "2025-03-26" }) {
            JsonRpcResponse response = client.callMCPRaw(discoverRequestWithoutMeta())
                                             .protocolVersion(version)
                                             .run(JsonRpcResponse.class);

            assertThat("Unexpected response for MCP-Protocol-Version " + version, response, methodNotFound());
        }
    }

    /**
     * A request which does not state its protocol version is a 2025-03-26 request, so it cannot call
     * server/discover either
     */
    @Test
    public void testServerDiscoverIsNotFoundWithoutProtocolVersion() throws Exception {
        JsonRpcResponse response = client.callMCPRaw(discoverRequestWithoutMeta())
                                         .noProtocolVersion()
                                         .run(JsonRpcResponse.class);

        assertThat(response, methodNotFound());
    }

    private static Matcher<JsonRpcResponse> methodNotFound() {
        return jsonRpcResponse().withErrorCode(METHOD_NOT_FOUND)
                                .withErrorMessage("Method not found")
                                .withErrorDataItems("server/discover not found");
    }
}
