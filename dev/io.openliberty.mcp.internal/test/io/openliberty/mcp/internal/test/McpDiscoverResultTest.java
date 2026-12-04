/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.test;

import static org.skyscreamer.jsonassert.JSONCompareMode.STRICT;

import java.util.List;

import org.junit.Test;
import org.skyscreamer.jsonassert.JSONAssert;

import io.openliberty.mcp.internal.Capabilities;
import io.openliberty.mcp.internal.Capabilities.ServerCapabilities;
import io.openliberty.mcp.internal.McpProtocolVersion;
import io.openliberty.mcp.internal.responses.McpDiscoverResult;
import io.openliberty.mcp.internal.responses.McpInitializeResult.ServerInfo;
import io.openliberty.mcp.internal.testutils.TestUtils;
import jakarta.json.bind.Jsonb;

/**
 * Tests the result of {@code server/discover}, which was added in MCP 2026-07-28
 */
public class McpDiscoverResultTest {

    private static final Jsonb jsonb = TestUtils.createJsonb();
    private static final ServerCapabilities CAPS = ServerCapabilities.of(new Capabilities.Tools(false));

    /**
     * Only the required server info fields are set, so the optional ones are left out of the result
     */
    @Test
    public void testSerializedResult() throws Exception {
        var result = McpDiscoverResult.of(List.of(McpProtocolVersion.V_2026_07_28, McpProtocolVersion.V_2025_11_25),
                                          CAPS,
                                          new ServerInfo("ExampleServer", null, "1.0.0", null));

        String expected = """
                        {
                          "resultType": "complete",
                          "supportedVersions": ["2026-07-28", "2025-11-25"],
                          "capabilities": {
                            "tools": {
                              "listChanged": false
                            }
                          },
                          "_meta": {
                            "io.modelcontextprotocol/serverInfo": {
                              "name": "ExampleServer",
                              "version": "1.0.0"
                            }
                          },
                          "ttlMs": 0,
                          "cacheScope": "public"
                        }
                        """;
        JSONAssert.assertEquals(expected, jsonb.toJson(result), STRICT);
    }

    /**
     * All of the optional server info fields are carried through when they are configured
     */
    @Test
    public void testSerializedServerInfoWithAllFields() throws Exception {
        var result = McpDiscoverResult.of(List.of(McpProtocolVersion.V_2026_07_28),
                                          CAPS,
                                          new ServerInfo("ExampleServer", "Example Server", "1.0.0", "An example"));

        String expected = """
                        {
                          "resultType": "complete",
                          "supportedVersions": ["2026-07-28"],
                          "capabilities": {
                            "tools": {
                              "listChanged": false
                            }
                          },
                          "_meta": {
                            "io.modelcontextprotocol/serverInfo": {
                              "name": "ExampleServer",
                              "title": "Example Server",
                              "version": "1.0.0",
                              "description": "An example"
                            }
                          },
                          "ttlMs": 0,
                          "cacheScope": "public"
                        }
                        """;
        JSONAssert.assertEquals(expected, jsonb.toJson(result), STRICT);
    }
}