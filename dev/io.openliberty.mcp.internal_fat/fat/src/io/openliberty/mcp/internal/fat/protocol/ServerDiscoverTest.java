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

import static io.openliberty.mcp.internal.fat.suite.McpMainServerSuite.serverLifecycle;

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
import io.openliberty.mcp.internal.fat.suite.BetaRepeatAction;
import io.openliberty.mcp.internal.fat.suite.McpMainServerSuite;
import io.openliberty.mcp.internal.fat.tool.basicToolApp.BasicTools;
import io.openliberty.mcp.internal.fat.utils.McpClient;

/**
 * Tests the MCP method {@code server/discover}, which was added in protocol version 2026-07-28 and tells a client
 * the protocol versions, capabilities and identity of the server.
 * <p>
 * The method is not beta itself, but 2026-07-28 is a beta protocol version and it is only accepted on a beta
 * runtime. {@link McpMainServerSuite} repeats its tests on a beta runtime (see {@link BetaRepeatAction}), so the
 * tests which need 2026-07-28 to be usable are skipped in the repeat which runs on a normal runtime.
 */
@RunWith(FATRunner.class)
public class ServerDiscoverTest {

    // Server is managed by McpMainServerSuite — do NOT add @Server or copy the field here.
    private static final String APP_NAME = "serverDiscoverTest";

    /** A discover request as sent by a 2026-07-28 client, which carries the protocol version in its _meta */
    private static final String DISCOVER_REQUEST = """
                    {
                      "jsonrpc": "2.0",
                      "id": "discover-1",
                      "method": "server/discover",
                      "params": {
                        "_meta": {
                          "io.modelcontextprotocol/protocolVersion": "2026-07-28",
                          "io.modelcontextprotocol/clientInfo": {
                            "name": "test-client",
                            "version": "0.1"
                          },
                          "io.modelcontextprotocol/clientCapabilities": {}
                        }
                      }
                    }
                    """;

    /** A discover request without a protocol version in its _meta, as a client before 2026-07-28 would send it */
    private static final String DISCOVER_REQUEST_WITHOUT_META = """
                    {
                      "jsonrpc": "2.0",
                      "id": "discover-1",
                      "method": "server/discover"
                    }
                    """;

    /** The versions a beta runtime lists: the beta version followed by the GA versions */
    private static final String DISCOVER_RESPONSE = """
                    {
                      "jsonrpc": "2.0",
                      "id": "discover-1",
                      "result": {
                        "resultType": "complete",
                        "supportedVersions": ["2026-07-28", "2025-11-25", "2025-06-18", "2025-03-26"],
                        "capabilities": {
                          "tools": {
                            "listChanged": false
                          }
                        },
                        "_meta": {
                          "io.modelcontextprotocol/serverInfo": {
                            "name": "mcp-server",
                            "version": "1.0.0"
                          }
                        },
                        "ttlMs": 0,
                        "cacheScope": "public"
                      }
                    }
                    """;

    private static final String METHOD_NOT_FOUND_RESPONSE = """
                    {
                      "jsonrpc": "2.0",
                      "id": "discover-1",
                      "error": {
                        "code": -32601,
                        "message": "Method not found",
                        "data": ["server/discover not found"]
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
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testServerDiscover() throws Exception {
        String response = client.callMCPRaw(DISCOVER_REQUEST)
                                .protocolVersion("2026-07-28")
                                .run()
                                .body();

        JSONAssert.assertEquals(DISCOVER_RESPONSE, response, true);
    }

    /**
     * The versions in the discover result are the ones the server will accept, so a client which picks the
     * newest of them for its next request does not get it rejected.
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testAdvertisedVersionIsAccepted() throws Exception {
        String discoverResponse = client.callMCPRaw(DISCOVER_REQUEST)
                                        .protocolVersion("2026-07-28")
                                        .run()
                                        .body();
        String advertised = new JSONObject(discoverResponse).getJSONObject("result").getJSONArray("supportedVersions").getString(0);

        String echoRequest = """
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
                              "io.modelcontextprotocol/protocolVersion": "%s",
                              "io.modelcontextprotocol/clientCapabilities": {}
                            }
                          }
                        }
                        """.formatted(advertised);

        String response = client.callMCPRaw(echoRequest)
                                .protocolVersion(advertised)
                                .run()
                                .body();

        JSONAssert.assertEquals("""
                        {
                          "id": 1,
                          "jsonrpc": "2.0",
                          "result": {
                            "content": [{ "type": "text", "text": "Hello" }],
                            "isError": false
                          }
                        }""", response, true);
    }

    /**
     * server/discover does not exist before 2026-07-28, so it is not found when the request says it is using an
     * earlier version
     */
    @Test
    public void testServerDiscoverIsNotFoundInEarlierVersions() throws Exception {
        for (String version : new String[] { "2025-11-25", "2025-06-18", "2025-03-26", null }) {
            String response = client.callMCPRaw(DISCOVER_REQUEST_WITHOUT_META)
                                    .protocolVersion(version)
                                    .run()
                                    .body();

            JSONAssert.assertEquals("Unexpected response for MCP-Protocol-Version " + version,
                                    METHOD_NOT_FOUND_RESPONSE, response, true);
        }
    }
}
