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
import static io.openliberty.mcp.internal.fat.utils.JsonRpcErrorCode.HEADER_MISMATCH;
import static io.openliberty.mcp.internal.fat.utils.JsonRpcErrorCode.INVALID_PARAMS;
import static io.openliberty.mcp.internal.fat.utils.JsonRpcResponseMatcher.jsonRpcResponse;
import static io.openliberty.mcp.internal.fat.utils.ToolResponseMatcher.toolResponse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Map;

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
import io.openliberty.mcp.internal.fat.utils.JsonRpcResponse;
import io.openliberty.mcp.internal.fat.utils.JsonRpcResponseMatcher;
import io.openliberty.mcp.internal.fat.utils.McpClient;
import io.openliberty.mcp.internal.fat.utils.ToolResponse;

/**
 * Tests that, for protocol version 2026-07-28, a {@code tools/call} request must carry an {@code Mcp-Name} header
 * which matches the tool name in the request body's {@code params.name}, and that the header is decoded
 * if it uses the Base64 sentinel format before being compared.
 * <p>
 * 2026-07-28 is only available on a beta runtime. {@link McpMainServerSuite} repeats its tests on a beta runtime
 * (see {@link BetaRepeatAction}), and this class is skipped in the repeat which runs on a normal runtime.
 */
@RunWith(FATRunner.class)
@SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
public class McpNameHeaderValidationBetaTest {

    // Server is managed by McpMainServerSuite — do NOT add @Server or copy the field here.
    private static final String APP_NAME = "mcpNameHeaderValidationBetaTest";

    private static final String V_2026_07_28 = "2026-07-28";
    private static final String[] PRE_2026_07_28_VERSIONS = { "2025-11-25", "2025-06-18", "2025-03-26" };

    /** The _meta which a tools/call request must carry for 2026-07-28 */
    private static final Map<String, Object> META_2026_07_28 = Map.of("io.modelcontextprotocol/protocolVersion", V_2026_07_28,
                                                                      "io.modelcontextprotocol/clientCapabilities", Map.of());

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

    private static String base64Sentinel(String value) {
        return "=?base64?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    /** Matches the error returned when the Mcp-Name header does not match the name in the request body */
    private static JsonRpcResponseMatcher mcpNameHeaderMismatchError() {
        return jsonRpcResponse().withErrorCode(HEADER_MISMATCH)
                                .withErrorMessage("Header mismatch")
                                .withErrorDataItems("The Mcp-Name header must match the name field in the request params object.");
    }

    /**
     * {@link McpClient} sets the header from the body when none is chosen, as a conforming client does.
     */
    @Test
    public void testClientSuppliedMcpNameIsAccepted() throws Exception {
        ToolResponse response = client.callMCPRaw(client.toolCallRequest("echo", Map.of("input", "Hello"), META_2026_07_28))
                                      .protocolVersion(V_2026_07_28)
                                      .run(ToolResponse.class);

        assertThat(response, toolResponse().withTextContent("Hello"));
    }

    @Test
    public void testMissingMcpNameIsRejected() throws Exception {
        ToolResponse response = client.callMCPRaw(client.toolCallRequest("echo", Map.of("input", "Hello"), META_2026_07_28))
                                      .protocolVersion(V_2026_07_28)
                                      .noMcpNameHeader()
                                      .expectedStatus(400)
                                      .run(ToolResponse.class);

        assertThat(response, mcpNameHeaderMismatchError());
    }

    /**
     * The header must not decide which tool is called: a header naming another tool which does exist is rejected
     * rather than running either tool.
     */
    @Test
    public void testMcpNameOfAnotherExistingToolIsRejected() throws Exception {
        ToolResponse response = client.callMCPRaw(client.toolCallRequest("echo", Map.of("input", "Hello"), META_2026_07_28))
                                      .protocolVersion(V_2026_07_28)
                                      .mcpNameHeader("add")
                                      .expectedStatus(400)
                                      .run(ToolResponse.class);

        assertThat(response, mcpNameHeaderMismatchError());
    }

    /**
     * A header in the Base64 sentinel format is decoded before it is compared, so the encoded form of the
     * tool name is accepted.
     */
    @Test
    public void testBase64EncodedMcpNameMatchingBodyIsAccepted() throws Exception {
        ToolResponse response = client.callMCPRaw(client.toolCallRequest("echo", Map.of("input", "Hello"), META_2026_07_28))
                                      .protocolVersion(V_2026_07_28)
                                      .mcpNameHeader(base64Sentinel("echo"))
                                      .run(ToolResponse.class);

        assertThat(response, toolResponse().withTextContent("Hello"));
    }

    /** A value which uses the sentinel format but is not valid Base64 is a malformed header */
    @Test
    public void testInvalidBase64McpNameIsRejected() throws Exception {
        ToolResponse response = client.callMCPRaw(client.toolCallRequest("echo", Map.of("input", "Hello"), META_2026_07_28))
                                      .protocolVersion(V_2026_07_28)
                                      .mcpNameHeader("=?base64?!!!not-base64!!!?=")
                                      .expectedStatus(400)
                                      .run(ToolResponse.class);

        assertThat(response, mcpNameHeaderMismatchError());
    }

    /**
     * A non-ASCII tool name in the body is compared with the decoded Base64 header as UTF-8, so a correct client is not
     * rejected with a header mismatch. The request gets as far as the tool lookup, which fails as no tool can have a
     * non-ASCII name. The name is echoed back unchanged, so the body was decoded as UTF-8 and the response was encoded
     * as UTF-8.
     */
    @Test
    public void testNonAsciiToolNameWithMatchingEncodedHeaderPassesHeaderCheck() throws Exception {
        String name = "héllo 世界";

        ToolResponse response = client.callMCPRaw(client.toolCallRequest(name, Map.of(), META_2026_07_28))
                                      .protocolVersion(V_2026_07_28)
                                      .mcpNameHeader(base64Sentinel(name))
                                      .run(ToolResponse.class);

        assertThat(response, jsonRpcResponse().withErrorCode(INVALID_PARAMS)
                                              .withErrorDataItems("Method " + name + " not found"));
    }

    /** A header which decodes to a different name than the non-ASCII name in the body is rejected */
    @Test
    public void testNonAsciiToolNameWithDifferentEncodedHeaderIsRejected() throws Exception {
        ToolResponse response = client.callMCPRaw(client.toolCallRequest("héllo", Map.of(), META_2026_07_28))
                                      .protocolVersion(V_2026_07_28)
                                      .mcpNameHeader(base64Sentinel("hello"))
                                      .expectedStatus(400)
                                      .run(ToolResponse.class);

        assertThat(response, mcpNameHeaderMismatchError());
    }

    /**
     * A header which decodes to the name as it would be if the UTF-8 bytes were wrongly read as ISO-8859-1 is rejected,
     * so the server does not accept a name which was decoded with the wrong character set.
     */
    @Test
    public void testNonAsciiToolNameWithMojibakeHeaderIsRejected() throws Exception {
        String mojibake = new String("héllo".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);

        ToolResponse response = client.callMCPRaw(client.toolCallRequest("héllo", Map.of(), META_2026_07_28))
                                      .protocolVersion(V_2026_07_28)
                                      .mcpNameHeader(base64Sentinel(mojibake))
                                      .expectedStatus(400)
                                      .run(ToolResponse.class);

        assertThat(response, mcpNameHeaderMismatchError());
    }

    /**
     * Mcp-Name is only required for tools/call, so other requests do not need it.
     */
    @Test
    public void testMcpNameNotRequiredForToolsList() throws Exception {
        JsonRpcResponse response = client.callMCPRaw(client.request("tools/list", new JSONObject().put("_meta", new JSONObject(META_2026_07_28))))
                                         .protocolVersion(V_2026_07_28)
                                         .run(JsonRpcResponse.class);

        assertNull("Expected tools/list to succeed but got: " + response, response.getError());
        assertNotNull("Expected a tools/list result but got: " + response, response.getResult().optJSONArray("tools"));
    }

    /**
     * The Mcp-Name header is only required from 2026-07-28, so it may be missing for earlier versions.
     */
    @Test
    public void testMcpNameNotRequiredForEarlierVersions() throws Exception {
        for (String version : PRE_2026_07_28_VERSIONS) {
            ToolResponse response = client.callMCPRaw(client.toolCallRequest("echo", Map.of("input", "Hello")))
                                          .protocolVersion(version)
                                          .noMcpNameHeader()
                                          .run(ToolResponse.class);

            assertThat(response, toolResponse().withTextContent("Hello"));
        }
    }

    /**
     * A header which is sent is always validated, even for versions which do not require it, so a matching header is accepted.
     */
    @Test
    public void testMatchingMcpNameAcceptedForEarlierVersions() throws Exception {
        for (String version : PRE_2026_07_28_VERSIONS) {
            ToolResponse response = client.callMCPRaw(client.toolCallRequest("echo", Map.of("input", "Hello")))
                                          .protocolVersion(version)
                                          .mcpNameHeader("echo")
                                          .run(ToolResponse.class);

            assertThat(response, toolResponse().withTextContent("Hello"));
        }
    }

    /**
     * A header which is sent is always validated, even for versions which do not require it, so a mismatch is rejected.
     */
    @Test
    public void testMcpNameNotMatchingBodyIsRejectedForEarlierVersions() throws Exception {
        for (String version : PRE_2026_07_28_VERSIONS) {
            ToolResponse response = client.callMCPRaw(client.toolCallRequest("echo", Map.of("input", "Hello")))
                                          .protocolVersion(version)
                                          .mcpNameHeader("not-the-tool")
                                          .expectedStatus(400)
                                          .run(ToolResponse.class);

            assertThat(response, mcpNameHeaderMismatchError());
        }
    }
}