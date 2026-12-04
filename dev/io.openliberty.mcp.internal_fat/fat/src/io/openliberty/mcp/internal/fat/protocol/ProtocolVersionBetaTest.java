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
import static io.openliberty.mcp.internal.fat.utils.JsonRpcResponseMatcher.jsonRpcResponse;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.ACCEPT;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.VALUE_ACCEPT_DEFAULT;
import static io.openliberty.mcp.internal.fat.utils.ToolResponseMatcher.toolResponse;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertTrue;

import java.util.Map;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.json.JSONObject;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.skyscreamer.jsonassert.JSONAssert;

import componenttest.annotation.SkipForRepeat;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.topology.utils.HttpRequest;
import io.openliberty.mcp.internal.fat.protocol.betaRequestApp.BetaRequestTools;
import io.openliberty.mcp.internal.fat.suite.BetaRepeatAction;
import io.openliberty.mcp.internal.fat.suite.McpMainServerSuite;
import io.openliberty.mcp.internal.fat.tool.basicToolApp.BasicTools;
import io.openliberty.mcp.internal.fat.utils.JsonRpcResponse;
import io.openliberty.mcp.internal.fat.utils.McpClient;
import io.openliberty.mcp.internal.fat.utils.McpRequest;
import io.openliberty.mcp.internal.fat.utils.ToolResponse;

/**
 * Tests that MCP protocol version 2026-07-28 is usable when the runtime is a beta runtime.
 * <p>
 * {@link McpMainServerSuite} repeats its tests on a beta runtime (see {@link BetaRepeatAction}), and this class
 * is skipped in the repeat which runs on a normal runtime. The equivalent non-beta behaviour is covered in
 * {@link ProtocolVersionTest}.
 */
@RunWith(FATRunner.class)
@SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
public class ProtocolVersionBetaTest {

    // Server is managed by McpMainServerSuite — do NOT add @Server or copy the field here.
    private static final String APP_NAME = "protocolVersionBetaTest";

    private static final String[] EARLIER_VERSIONS = { "2025-11-25", "2025-06-18", "2025-03-26" };
    private static final String[] INVALID_VERSIONS = { "2026-07-29", "2026-7-28", "not-a-version" };
    private static final Map<String, Object> META_2026_07_28 = Map.of("io.modelcontextprotocol/protocolVersion", "2026-07-28",
                                                                      "io.modelcontextprotocol/clientCapabilities", Map.of());
    /** The versions a beta runtime reports as supported: 2026-07-28 followed by the earlier versions */
    private static final String ALL_VERSIONS = "2026-07-28, 2025-11-25, 2025-06-18, 2025-03-26";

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
                        }
                      }
                    }
                    """;

    @Rule
    public McpClient client = McpClient.builder(serverLifecycle.getServer(), "/" + APP_NAME).build();

    @BeforeClass
    public static void setup() throws Exception {
        serverLifecycle.getServer().setMarkToEndOfLog();
        WebArchive war = ShrinkWrap.create(WebArchive.class, APP_NAME + ".war")
                                   .addPackage(BasicTools.class.getPackage())
                                   .addPackage(BetaRequestTools.class.getPackage());
        serverLifecycle.deployDropinApp(war);
    }

    @AfterClass
    public static void teardown() throws Exception {
        serverLifecycle.undeployDropinApp(APP_NAME);
    }

    @Test
    public void testAcceptsProtocolVersion2026_07_28HeaderOnBeta() throws Exception {
        McpRequest request = client.toolCallRequest("echo", Map.of("input", "Hello")).setMeta(META_2026_07_28);

        ToolResponse response = client.callMCPRaw(request)
                                      .protocolVersion("2026-07-28")
                                      .run(ToolResponse.class);

        assertThat(response, toolResponse().withTextContent("Hello"));
    }

    /**
     * {@code initialize} and {@code ping} do not exist in 2026-07-28, so they must fail as if they were unknown methods
     * when a request says it is using 2026-07-28.
     */
    @Test
    public void testRemovedRequestMethodsAreNotFoundInProtocolVersion2026_07_28() throws Exception {
        for (String method : new String[] { "initialize", "ping" }) {
            String request = """
                            {
                              "jsonrpc": "2.0",
                              "id": 1,
                              "method": "%s",
                              "params": {
                                "_meta": {
                                  "io.modelcontextprotocol/protocolVersion": "2026-07-28"
                                }
                              }
                            }
                            """.formatted(method);

            String response = client.callMCPRaw(request)
                                    .protocolVersion("2026-07-28")
                                    .run()
                                    .body();

            String expected = """
                            {
                              "jsonrpc": "2.0",
                              "id": 1,
                              "error": {
                                "code": -32601,
                                "message": "Method not found",
                                "data": ["%s not found"]
                              }
                            }
                            """.formatted(method);
            JSONAssert.assertEquals("Unexpected response for " + method, expected, response, true);
        }
    }

    /**
     * {@code notifications/initialized} does not exist in 2026-07-28, so it is treated as an unknown notification,
     * which gets no response body.
     */
    @Test
    public void testRemovedNotificationIsIgnoredInProtocolVersion2026_07_28() throws Exception {
        String notification = """
                        {
                          "jsonrpc": "2.0",
                          "method": "notifications/initialized",
                          "params": {
                            "_meta": {
                              "io.modelcontextprotocol/protocolVersion": "2026-07-28"
                            }
                          }
                        }
                        """;

        var response = client.callMCPRaw(notification)
                             .protocolVersion("2026-07-28")
                             .expectedStatus(202)
                             .run();

        assertTrue("Expected no response body but was: " + response.body(), response.body() == null || response.body().isBlank());
    }

    /**
     * This application is stateful, but the methods removed in 2026-07-28 must be rejected as unknown methods
     * before the missing-session check. Otherwise a request without a session would fail with HTTP 400 for the
     * missing session instead of being treated as an unknown method.
     */
    @Test
    public void testRemovedMethodsAreRejectedBeforeMissingSessionCheckInProtocolVersion2026_07_28() throws Exception {
        String ping = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "ping",
                          "params": {
                            "_meta": {
                              "io.modelcontextprotocol/protocolVersion": "2026-07-28"
                            }
                          }
                        }
                        """;
        String pingResponse = client.callMCPRaw(ping)
                                    .protocolVersion("2026-07-28")
                                    .run()
                                    .body();
        JSONAssert.assertEquals("""
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "error": {
                            "code": -32601,
                            "message": "Method not found",
                            "data": ["ping not found"]
                          }
                        }
                        """, pingResponse, true);

        String notification = """
                        {
                          "jsonrpc": "2.0",
                          "method": "notifications/initialized",
                          "params": {
                            "_meta": {
                              "io.modelcontextprotocol/protocolVersion": "2026-07-28"
                            }
                          }
                        }
                        """;
        var notificationResponse = client.callMCPRaw(notification)
                                         .protocolVersion("2026-07-28")
                                         .expectedStatus(202)
                                         .run();
        assertTrue("Expected no response body but was: " + notificationResponse.body(),
                   notificationResponse.body() == null || notificationResponse.body().isBlank());
    }

    /**
     * An invalid session id is reported before the method is checked, as for any other method,
     * so a removed method with an invalid session id returns HTTP 404.
     */
    @Test
    public void testRemovedMethodWithInvalidSessionReturns404InProtocolVersion2026_07_28() throws Exception {
        String ping = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "ping",
                          "params": {
                            "_meta": {
                              "io.modelcontextprotocol/protocolVersion": "2026-07-28"
                            }
                          }
                        }
                        """;
        client.callMCPRaw(ping)
              .sessionId("nonExistentSession")
              .protocolVersion("2026-07-28")
              .expectedStatus(404)
              .run();
    }

    /**
     * The methods removed in 2026-07-28 must still work in every earlier version on a beta runtime.
     */
    @Test
    public void testRemovedMethodsStillWorkInEarlierProtocolVersionsOnBeta() throws Exception {
        String ping = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "ping"
                        }
                        """;
        for (String version : EARLIER_VERSIONS) {
            String response = client.callMCPRaw(ping)
                                    .protocolVersion(version)
                                    .run()
                                    .body();

            JSONAssert.assertEquals("Unexpected ping response for MCP-Protocol-Version " + version,
                                    "{\"jsonrpc\": \"2.0\", \"id\": 1, \"result\": {}}", response, true);
        }
    }

    @Test
    public void testInitializeNegotiatesProtocolVersion2026_07_28OnBeta() throws Exception {
        String request = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "initialize",
                          "params": {
                            "protocolVersion": "2026-07-28",
                            "clientInfo": {
                              "name": "test-client",
                              "version": "0.1"
                            }
                          }
                        }
                        """;

        String response = new HttpRequest(serverLifecycle.getServer(), "/" + APP_NAME + "/mcp")
                                                                                               .requestProp(ACCEPT, VALUE_ACCEPT_DEFAULT)
                                                                                               .jsonBody(request)
                                                                                               .method("POST")
                                                                                               .expectCode(200)
                                                                                               .run(String.class);

        String negotiated = new JSONObject(response).getJSONObject("result").getString("protocolVersion");
        assertEquals("Expected 2026-07-28 to be negotiated on a beta runtime", "2026-07-28", negotiated);
    }

    @Test
    public void testSupportedValuesIncludeVersion2026_07_28OnBeta() throws Exception {
        String response = client.callMCPRaw(ECHO_REQUEST)
                                .protocolVersion("2022-02-02")
                                .expectedStatus(400)
                                .run()
                                .body();

        assertUnsupportedProtocolVersionError("2022-02-02", response, ALL_VERSIONS);
    }

    /**
     * Being a beta runtime must not make the server accept arbitrary versions: values which are not exactly a
     * known version are still rejected, and the supported values list is exactly 2026-07-28 plus the earlier versions.
     */
    @Test
    public void testRejectsInvalidProtocolVersionsOnBeta() throws Exception {
        for (String version : INVALID_VERSIONS) {
            String response = client.callMCPRaw(ECHO_REQUEST)
                                    .protocolVersion(version)
                                    .expectedStatus(400)
                                    .run()
                                    .body();

            assertUnsupportedProtocolVersionError(version, response, ALL_VERSIONS);
        }
    }

    /**
     * Every version earlier than 2026-07-28 must still be accepted as a header on a beta runtime.
     */
    @Test
    public void testAcceptsEachEarlierProtocolVersionHeaderOnBeta() throws Exception {
        for (String version : EARLIER_VERSIONS) {
            ToolResponse response = client.callMCPRaw(ECHO_REQUEST)
                                          .protocolVersion(version)
                                          .run(ToolResponse.class);

            assertThat("Unexpected response for MCP-Protocol-Version " + version, response, toolResponse().withTextContent("Hello"));
        }
    }

    /**
     * Each version earlier than 2026-07-28 requested in {@code initialize} must still be negotiated as itself on a beta runtime,
     * rather than being upgraded to 2026-07-28.
     */
    @Test
    public void testInitializeNegotiatesEachEarlierProtocolVersionOnBeta() throws Exception {
        for (String version : EARLIER_VERSIONS) {
            String request = INITIALIZE_REQUEST.formatted(version);

            String response = new HttpRequest(serverLifecycle.getServer(), "/" + APP_NAME + "/mcp")
                                                                                                   .requestProp(ACCEPT, VALUE_ACCEPT_DEFAULT)
                                                                                                   .jsonBody(request)
                                                                                                   .method("POST")
                                                                                                   .expectCode(200)
                                                                                                   .run(String.class);

            String negotiated = new JSONObject(response).getJSONObject("result").getString("protocolVersion");
            assertEquals("Expected " + version + " to be negotiated as itself", version, negotiated);
        }
    }

    @Test
    public void testMcpRequestExtractsClientInfoFromMetaOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientInfo": {
                          "name": "test-client",
                          "title": "Custom Client",
                          "version": "2.0.0"
                        },
                        "io.modelcontextprotocol/clientCapabilities": {}
                        """;

        assertDescribeClientTitleResponse(meta, "Custom Client");
    }

    /**
     * Only the title is omitted, the title defaults to the name
     */
    @Test
    public void testMcpRequestExtractsClientInfoWithoutTitleOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientInfo": {
                          "name": "no-title-client",
                          "version": "1.0.0"
                        },
                        "io.modelcontextprotocol/clientCapabilities": {}
                        """;

        assertDescribeClientTitleResponse(meta, "no-title-client");
    }

    /**
     * clientInfo is optional, so a request without it reports unknown client info
     */
    @Test
    public void testMcpRequestReturnsUnknownClientInfoWhenNoClientInfoOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientCapabilities": {}
                        """;

        assertDescribeClientTitleResponse(meta, "Unknown");
    }

    /**
     * Unprefixed keys are application-defined metadata, they must not be treated as the MCP client info
     */
    @Test
    public void testMcpRequestIgnoresUnprefixedClientInfoOnBeta() throws Exception {
        String meta = """
                        "clientInfo": {
                          "name": "app-defined",
                          "title": "App Defined",
                          "version": "1.0.0"
                        },
                        "io.modelcontextprotocol/clientCapabilities": {}
                        """;

        assertDescribeClientTitleResponse(meta, "Unknown");
    }

    @Test
    public void testMcpRequestWithInvalidClientInfoRejectsOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientInfo": "not-an-object",
                        "io.modelcontextprotocol/clientCapabilities": {}
                        """;

        assertToolCallInvalidParams(meta);
    }

    /**
     * clientInfo is optional, but if it is present then its name and version are required
     */
    @Test
    public void testMcpRequestWithClientInfoMissingRequiredFieldsRejectsOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientInfo": { "title": "Missing Name and Version" },
                        "io.modelcontextprotocol/clientCapabilities": {}
                        """;

        assertToolCallInvalidParams(meta);
    }

    /**
     * clientCapabilities is required in the request _meta, even if the _meta has other valid entries
     */
    @Test
    public void testMcpRequestWithoutClientCapabilitiesRejectsOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientInfo": {
                          "name": "test-client",
                          "version": "2.0.0"
                        }
                        """;

        assertToolCallInvalidParams(meta);
    }

    @Test
    public void testMcpRequestWithInvalidClientCapabilitiesRejectsOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientCapabilities": "not-an-object"
                        """;

        assertToolCallInvalidParams(meta);
    }

    /**
     * Unprefixed capabilities keys must not satisfy the requirement for the prefixed clientCapabilities
     */
    @Test
    public void testMcpRequestWithOnlyUnprefixedClientCapabilitiesRejectsOnBeta() throws Exception {
        String meta = """
                        "clientCapabilities": {}
                        """;

        assertToolCallInvalidParams(meta);
    }

    @Test
    public void testMcpRequestReturnsProtocolVersionCapabilitiesAndClientInfoOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientInfo": {
                          "name": "test-client",
                          "version": "2.0.0"
                        },
                        "io.modelcontextprotocol/clientCapabilities": {
                          "sampling": {},
                          "roots": { "listChanged": true }
                        }
                        """;

        assertDescribeMcpRequestResponse(meta, "version=2026-07-28;caps=[roots, sampling];client=test-client");
    }

    /**
     * clientCapabilities is required but may be an empty object
     */
    @Test
    public void testMcpRequestReturnsEmptyCapabilitiesOnBeta() throws Exception {
        String meta = """
                        "io.modelcontextprotocol/clientCapabilities": {}
                        """;

        assertDescribeMcpRequestResponse(meta, "version=2026-07-28;caps=[];client=Unknown");
    }

    /**
     * Unprefixed capabilities keys are application-defined metadata, they must not be treated as the client capabilities
     */
    @Test
    public void testMcpRequestIgnoresUnprefixedCapabilitiesOnBeta() throws Exception {
        String meta = """
                        "capabilities": { "appCap": true },
                        "clientCapabilities": { "appCap2": true },
                        "io.modelcontextprotocol/clientCapabilities": {}
                        """;

        assertDescribeMcpRequestResponse(meta, "version=2026-07-28;caps=[];client=Unknown");
    }

    private void assertDescribeClientTitleResponse(String metaEntries, String expectedText) throws Exception {
        assertToolCallResponse("describeClientTitle", metaEntries, expectedText);
    }

    private void assertDescribeMcpRequestResponse(String metaEntries, String expectedText) throws Exception {
        assertToolCallResponse("describeMcpRequest", metaEntries, expectedText);
    }

    /**
     * Calls a tool using protocol version 2026-07-28 with the given _meta entries and asserts that the request is
     * rejected with an invalid params JSON-RPC error and HTTP status 400, as the _meta is not valid for the
     * protocol version.
     *
     * @param metaEntries the entries to put inside the "_meta" object, in addition to the protocol version
     */
    private void assertToolCallInvalidParams(String metaEntries) throws Exception {
        String request = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "tools/call",
                          "params": {
                            "name": "describeClientTitle",
                            "_meta": {
                              "io.modelcontextprotocol/protocolVersion": "2026-07-28",
                              %s
                            }
                          }
                        }
                        """.formatted(metaEntries);

        JsonRpcResponse response = client.callMCPRaw(request)
                                         .protocolVersion("2026-07-28")
                                         .expectedStatus(400)
                                         .run(JsonRpcResponse.class);

        assertThat(response, jsonRpcResponse().withErrorCode(-32602));
    }

    /**
     * Calls a tool using protocol version 2026-07-28 and asserts that it returns the expected text
     *
     * @param toolName the tool to call
     * @param metaEntries the entries to put inside the "_meta" object
     * @param expectedText the text expected in the tool response
     */
    private void assertToolCallResponse(String toolName, String metaEntries, String expectedText) throws Exception {
        String request = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "tools/call",
                          "params": {
                            "name": "%s",
                            "_meta": {
                              "io.modelcontextprotocol/protocolVersion": "2026-07-28",
                              %s
                            }
                          }
                        }
                        """.formatted(toolName, metaEntries);

        ToolResponse response = client.callMCPRaw(request)
                                      .protocolVersion("2026-07-28")
                                      .run(ToolResponse.class);

        assertThat(response, toolResponse().withTextContent(expectedText));
    }

}
