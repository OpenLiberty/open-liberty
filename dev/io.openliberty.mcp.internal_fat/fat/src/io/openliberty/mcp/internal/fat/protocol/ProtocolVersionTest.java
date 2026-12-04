/*******************************************************************************
 * Copyright (c) 2025, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.protocol;

import static io.openliberty.mcp.internal.fat.suite.McpMainServerSuite.serverLifecycle;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.ACCEPT;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.VALUE_ACCEPT_DEFAULT;
import static io.openliberty.mcp.internal.fat.utils.TestConstants.VALUE_APPLICATION_JSON;
import static io.openliberty.mcp.internal.fat.utils.ToolResponseMatcher.toolResponse;
import static org.hamcrest.Matchers.containsString;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThat;
import static org.junit.Assert.assertTrue;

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
import componenttest.topology.utils.HttpRequest;
import io.openliberty.mcp.internal.fat.suite.BetaRepeatAction;
import io.openliberty.mcp.internal.fat.tool.basicToolApp.BasicTools;
import io.openliberty.mcp.internal.fat.utils.McpClient;
import io.openliberty.mcp.internal.fat.utils.McpClient.McpDetailedAuthResponse;
import io.openliberty.mcp.internal.fat.utils.TestConstants;
import io.openliberty.mcp.internal.fat.utils.ToolResponse;

/**
 * Tests the protocol version handling on a normal (non-beta) runtime. This class is skipped in the
 * repeat which runs on a beta runtime, where the equivalent tests are in {@link ProtocolVersionBetaTest}.
 */
@RunWith(FATRunner.class)
@SkipForRepeat(BetaRepeatAction.ID)
public class ProtocolVersionTest {

    // Server is managed by McpMainServerSuite — do NOT add @Server or copy the field here.
    private static final String APP_NAME = "protocolVersionTest";

    private static final String[] EARLIER_VERSIONS = { "2025-11-25", "2025-06-18", "2025-03-26" };
    private static final String[] NEAR_MISS_VERSIONS = { "2026-07-29", "2026-7-28", "not-a-version" };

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

    @Test
    public void testMissingMcpProtocolVersionHeader() throws Exception {
        String request = """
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

        McpDetailedAuthResponse response = client.callMCPRaw(request).noProtocolVersion().run();

        ToolResponse toolResponse = response.body(ToolResponse.class);
        assertThat(toolResponse, toolResponse().withTextContent("Hello"));

        assertThat(response.contentType(), containsString(VALUE_APPLICATION_JSON));
    }

    @Test
    public void testInitializeDoesNotNeedMcpProtocolVersionHeader() throws Exception {
        String request = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "initialize",
                         "params": {
                            "protocolVersion": "2025-11-25",
                            "clientInfo": {
                              "name": "test-client",
                              "version": "0.1"
                            },
                            "rootUri": "file:/test/root"
                          }
                        }
                        """;

        HttpRequest httpRequest = new HttpRequest(serverLifecycle.getServer(), "/" + APP_NAME + "/mcp")
                                                                                                       .requestProp(ACCEPT, VALUE_ACCEPT_DEFAULT)
                                                                                                       .jsonBody(request)
                                                                                                       .method("POST")
                                                                                                       .expectCode(200);
        String response = httpRequest.run(String.class);

        assertTrue("Expected response to contain result", response.contains("\"result\""));
        assertTrue("Expected protocolVersion field in response", response.contains("\"protocolVersion\""));
        assertTrue("Expected serverInfo field in response", response.contains("\"serverInfo\""));

        String contentType = httpRequest.getResponseHeader("Content-Type");
        assertThat(contentType, containsString(TestConstants.VALUE_APPLICATION_JSON));
    }

    @Test
    public void testRejectsUnsupportedProtocolVersion() throws Exception {
        String response = client.callMCPRaw(ECHO_REQUEST)
                                .protocolVersion("2022-02-02")
                                .expectedStatus(400)
                                .run()
                                .body();

        assertThat("Expected error message about invalid protocol version",
                   response, containsString("An unsupported MCP-Protocol-Version header was provided."));
        assertSupportedValuesExclude2026_07_28(response);
    }

    /**
     * 2026-07-28 is only available on a beta runtime. This server is not beta, so the header must be
     * rejected and the version must not be advertised in the supported values.
     */
    @Test
    public void testRejectsProtocolVersion2026_07_28OnNonBeta() throws Exception {
        String response = client.callMCPRaw(ECHO_REQUEST)
                                .protocolVersion("2026-07-28")
                                .expectedStatus(400)
                                .run()
                                .body();

        assertThat("Expected error message about invalid protocol version",
                   response, containsString("An unsupported MCP-Protocol-Version header was provided."));
        assertSupportedValuesExclude2026_07_28(response);
    }

    /**
     * A client requesting 2026-07-28 in {@code initialize} on a non-beta server is treated like
     * any other unsupported version: the server responds with its preferred version.
     */
    @Test
    public void testInitializeWithProtocolVersion2026_07_28FallsBackOnNonBeta() throws Exception {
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
        assertEquals("Expected server to respond with its preferred version, not 2026-07-28", "2025-11-25", negotiated);
    }

    /**
     * Every version earlier than 2026-07-28 must still be accepted as a header on a non-beta runtime, and the response must not
     * be affected by 2026-07-28 existing in the enum.
     */
    @Test
    public void testAcceptsEachEarlierProtocolVersionHeaderOnNonBeta() throws Exception {
        for (String version : EARLIER_VERSIONS) {
            ToolResponse response = client.callMCPRaw(ECHO_REQUEST)
                                          .protocolVersion(version)
                                          .run(ToolResponse.class);

            assertThat("Unexpected response for MCP-Protocol-Version " + version, response, toolResponse().withTextContent("Hello"));
        }
    }

    /**
     * Each version earlier than 2026-07-28 requested in {@code initialize} must be negotiated as itself on a non-beta runtime.
     */
    @Test
    public void testInitializeNegotiatesEachEarlierProtocolVersionOnNonBeta() throws Exception {
        for (String version : EARLIER_VERSIONS) {
            String response = initialize(version);
            String negotiated = new JSONObject(response).getJSONObject("result").getString("protocolVersion");
            assertEquals("Expected " + version + " to be negotiated as itself", version, negotiated);
        }
    }

    /**
     * Deleting a session must still work on a non-beta runtime with each version earlier than 2026-07-28 in the
     * {@code MCP-Protocol-Version} header, and with no header. A repeated delete must then find no session.
     */
    @Test
    public void testSessionDeleteAcceptsEachEarlierProtocolVersionHeaderOnNonBeta() throws Exception {
        String[] headerVersions = { EARLIER_VERSIONS[0], EARLIER_VERSIONS[1], EARLIER_VERSIONS[2], null };
        for (String version : headerVersions) {
            String sessionId = ProtocolVersionRequests.initialize(serverLifecycle.getServer(), APP_NAME, null, EARLIER_VERSIONS[0]).sessionId();
            assertNotNull("Expected a session to be created for the delete with header " + version, sessionId);

            ProtocolVersionRequests.delete(serverLifecycle.getServer(), APP_NAME, version, sessionId, 200);
            ProtocolVersionRequests.delete(serverLifecycle.getServer(), APP_NAME, version, sessionId, 404);
        }
    }

    /**
     * Versions which look like, but are not exactly, 2026-07-28 must be rejected the same way as any
     * other unsupported version, with only the earlier versions listed.
     */
    @Test
    public void testRejectsNearMissesOfProtocolVersion2026_07_28OnNonBeta() throws Exception {
        for (String version : NEAR_MISS_VERSIONS) {
            String response = client.callMCPRaw(ECHO_REQUEST)
                                    .protocolVersion(version)
                                    .expectedStatus(400)
                                    .run()
                                    .body();

            assertThat("Expected error message about invalid protocol version for " + version,
                       response, containsString("An unsupported MCP-Protocol-Version header was provided."));
            assertSupportedValuesExclude2026_07_28(response);
        }
    }

    @Test
    public void testMcpRequestUsesSessionClientInfoOnNonBeta() throws Exception {
        String request = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "tools/call",
                          "params": {
                            "name": "unannotatedArgTool",
                            "arguments": {
                              "name": "World",
                              "count": 1
                            },
                            "_meta": {
                              "io.modelcontextprotocol/clientInfo": {
                                "name": "ignored-client",
                                "title": "Ignored Client Title",
                                "version": "9.9.9"
                              }
                            }
                          }
                        }
                        """;

        ToolResponse response = client.callMCPRaw(request).run(ToolResponse.class);
        assertThat(response, toolResponse().withTextContent("hello World of FAT Test Client"));
    }

    @Test
    public void testMcpRequestUsesSessionDataAndIgnoresMetaOnNonBeta() throws Exception {
        String request = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "tools/call",
                          "params": {
                            "name": "checkMcpRequest",
                            "_meta": {
                              "io.modelcontextprotocol/clientInfo": {
                                "name": "ignored-client",
                                "title": "Ignored Client Title",
                                "version": "9.9.9",
                                "description": "Ignored Description",
                                "websiteUrl": "https://ignored.org"
                              },
                              "io.modelcontextprotocol/clientCapabilities": {
                                "ignoredCap": true
                              }
                            }
                          }
                        }
                        """;

        ToolResponse response = client.callMCPRaw(request).run(ToolResponse.class);
        assertThat(response, toolResponse().withTextContent("OK"));
    }

    private String initialize(String protocolVersion) throws Exception {
        String request = """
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
                        """.formatted(protocolVersion);

        return new HttpRequest(serverLifecycle.getServer(), "/" + APP_NAME + "/mcp")
                                                                                    .requestProp(ACCEPT, VALUE_ACCEPT_DEFAULT)
                                                                                    .jsonBody(request)
                                                                                    .method("POST")
                                                                                    .expectCode(200)
                                                                                    .run(String.class);
    }

    /**
     * Asserts that the supported values listed in an unsupported-version error response are exactly the earlier
     * versions, in order, and that 2026-07-28 is not mentioned anywhere in the response.
     * <p>
     * Comparing the whole list, rather than checking that the response contains the expected text, means this
     * also fails if a version is added to the end of the list.
     */
    private static void assertSupportedValuesExclude2026_07_28(String response) {
        String marker = "Supported values: ";
        int start = response.indexOf(marker);
        assertTrue("Expected the response to list the supported values but was: " + response, start >= 0);

        String supportedValues = response.substring(start + marker.length()).trim();
        assertEquals("Expected the supported values to be exactly the earlier versions",
                     "2025-11-25, 2025-06-18, 2025-03-26", supportedValues);
        assertFalse("Expected 2026-07-28 not to be mentioned on a non-beta runtime but was: " + response,
                    response.contains("2026-07-28"));
    }

}
