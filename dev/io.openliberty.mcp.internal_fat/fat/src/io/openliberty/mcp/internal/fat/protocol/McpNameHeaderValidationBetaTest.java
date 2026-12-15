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
import io.openliberty.mcp.internal.fat.utils.McpClient;
import io.openliberty.mcp.internal.fat.utils.McpClient.RawCall;
import io.openliberty.mcp.internal.fat.utils.McpRequest;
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
    private static final String[] GA_VERSIONS = { "2025-11-25", "2025-06-18", "2025-03-26" };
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

    /** A tools/call request for echo which is valid for 2026-07-28, so it carries the version in its _meta */
    private McpRequest echoRequest() {
        return client.toolCallRequest("echo", Map.of("input", "Hello"), META_2026_07_28);
    }

    /** A tools/call request for echo for the versions before 2026-07-28, which do not have to carry the version in the _meta */
    private McpRequest echoRequestWithoutMeta() {
        return client.toolCallRequest("echo", Map.of("input", "Hello"));
    }

    private static String base64Sentinel(String value) {
        return "=?base64?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    /**
     * Asserts that the call is rejected with HTTP 400 and a HeaderMismatch error, rather than the tool being run.
     */
    private void assertRejected(RawCall call) throws Exception {
        JsonRpcResponse response = call.expectedStatus(400).run(JsonRpcResponse.class);

        assertThat(response, jsonRpcResponse().withErrorCode(HEADER_MISMATCH)
                                              .withErrorMessage("Header mismatch")
                                              .withErrorDataItems("The Mcp-Name header must be present and must match the name field in the request params object."));
    }

    /**
     * Asserts that the call is accepted and runs the echo tool.
     */
    private void assertAccepted(RawCall call) throws Exception {
        ToolResponse response = call.run(ToolResponse.class);

        assertThat(response, toolResponse().withTextContent("Hello"));
    }

    /**
     * {@link McpClient} sets the header from the body when none is chosen, as a conforming client does.
     */
    @Test
    public void testClientSuppliedMcpNameIsAccepted() throws Exception {
        assertAccepted(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28));
    }

    @Test
    public void testMatchingMcpNameIsAccepted() throws Exception {
        assertAccepted(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName("echo"));
    }

    @Test
    public void testMissingMcpNameIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).noMcpName());
    }

    @Test
    public void testMcpNameNotMatchingBodyIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName("other"));
    }

    /**
     * The header must not decide which tool is called: a header naming another tool which does exist is rejected
     * rather than running either tool.
     */
    @Test
    public void testMcpNameOfAnotherExistingToolIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName("add"));
    }

    /** Header values are case-sensitive */
    @Test
    public void testMcpNameWithDifferentCaseIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName("Echo"));
    }

    @Test
    public void testMcpNameWithTrailingTextIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName("echo2"));
    }

    /**
     * A header in the Base64 sentinel format is decoded before it is compared, so the encoded form of the
     * tool name is accepted.
     */
    @Test
    public void testBase64EncodedMcpNameMatchingBodyIsAccepted() throws Exception {
        assertAccepted(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName(base64Sentinel("echo")));
    }

    @Test
    public void testBase64EncodedMcpNameNotMatchingBodyIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName(base64Sentinel("add")));
    }

    /** A value which uses the sentinel format but is not valid Base64 is a malformed header */
    @Test
    public void testInvalidBase64McpNameIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName("=?base64?!!!not-base64!!!?="));
    }

    /** The sentinel markers are case-sensitive, so a value with an uppercase marker is compared as it is */
    @Test
    public void testMcpNameWithUppercaseSentinelMarkerIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName("=?BASE64?ZWNobw==?="));
    }

    /**
     * A header in the sentinel format must be decoded rather than compared as text, so
     * {@code =?base64?ZWNobw==?=} is "echo" and is accepted.
     */
    @Test
    public void testSentinelFormatIsDecodedNotComparedAsText() throws Exception {
        assertAccepted(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpName("=?base64?ZWNobw==?="));
    }

    /**
     * Mcp-Name is only required for tools/call, so other requests do not need it.
     */
    @Test
    public void testMcpNameNotRequiredForToolsList() throws Exception {
        McpRequest request = client.request("tools/list", new JSONObject().put("_meta", new JSONObject(META_2026_07_28)));

        JsonRpcResponse response = client.callMCPRaw(request).protocolVersion(V_2026_07_28).run(JsonRpcResponse.class);

        assertNull("Expected tools/list to succeed but got: " + response, response.getError());
        assertNotNull("Expected a tools/list result but got: " + response, response.getResult().optJSONArray("tools"));
    }

    /**
     * The Mcp-Name header does not exist before 2026-07-28, so it is not required.
     */
    @Test
    public void testMcpNameNotRequiredForEarlierVersions() throws Exception {
        for (String version : GA_VERSIONS) {
            assertAccepted(client.callMCPRaw(echoRequestWithoutMeta()).protocolVersion(version));
        }
    }

    /**
     * The Mcp-Name header does not exist before 2026-07-28, so it is not checked if it is sent.
     */
    @Test
    public void testMcpNameNotCheckedForEarlierVersions() throws Exception {
        for (String version : GA_VERSIONS) {
            assertAccepted(client.callMCPRaw(echoRequestWithoutMeta()).protocolVersion(version).mcpName("not-the-tool"));
        }
    }
}