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
                                              .withErrorDataItems("The Mcp-Name header must match the name field in the request params object."));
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
    public void testMissingMcpNameIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).noMcpNameHeader());
    }

    /**
     * The header must not decide which tool is called: a header naming another tool which does exist is rejected
     * rather than running either tool.
     */
    @Test
    public void testMcpNameOfAnotherExistingToolIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpNameHeader("add"));
    }

    /**
     * A header in the Base64 sentinel format is decoded before it is compared, so the encoded form of the
     * tool name is accepted.
     */
    @Test
    public void testBase64EncodedMcpNameMatchingBodyIsAccepted() throws Exception {
        assertAccepted(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpNameHeader(base64Sentinel("echo")));
    }

    /** A value which uses the sentinel format but is not valid Base64 is a malformed header */
    @Test
    public void testInvalidBase64McpNameIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(echoRequest()).protocolVersion(V_2026_07_28).mcpNameHeader("=?base64?!!!not-base64!!!?="));
    }

    /**
     * Asserts that the call passed the header check but no tool has the given name, so the server answers with an
     * invalid params error which echoes the name. No tool can have a non-ASCII name, so this is what a request with a
     * non-ASCII name gets once the header check has passed. The name in the response is only equal to the name sent
     * if the server decoded the request body, and encoded the response, as UTF-8.
     */
    private void assertToolNotFound(RawCall call, String name) throws Exception {
        JsonRpcResponse response = call.run(JsonRpcResponse.class);

        assertThat(response, jsonRpcResponse().withErrorCode(INVALID_PARAMS)
                                              .withErrorDataItems("Method " + name + " not found"));
    }

    /**
     * A non-ASCII tool name in the body is compared with the decoded Base64 header as UTF-8, so a correct client is not
     * rejected with a header mismatch. The request gets as far as the tool lookup, which fails as no tool has this name.
     * The name is echoed back unchanged, so the body was decoded as UTF-8 and the response was encoded as UTF-8.
     */
    @Test
    public void testNonAsciiToolNameWithMatchingEncodedHeaderPassesHeaderCheck() throws Exception {
        String name = "héllo 世界";

        assertToolNotFound(client.callMCPRaw(client.toolCallRequest(name, Map.of(), META_2026_07_28))
                                 .protocolVersion(V_2026_07_28)
                                 .mcpNameHeader(base64Sentinel(name)),
                           name);
    }

    /** A header which decodes to a different name than the non-ASCII name in the body is rejected */
    @Test
    public void testNonAsciiToolNameWithDifferentEncodedHeaderIsRejected() throws Exception {
        assertRejected(client.callMCPRaw(client.toolCallRequest("héllo", Map.of(), META_2026_07_28))
                             .protocolVersion(V_2026_07_28)
                             .mcpNameHeader(base64Sentinel("hello")));
    }

    /**
     * A header which decodes to the name as it would be if the UTF-8 bytes were wrongly read as ISO-8859-1 is rejected,
     * so the server does not accept a name which was decoded with the wrong character set.
     */
    @Test
    public void testNonAsciiToolNameWithMojibakeHeaderIsRejected() throws Exception {
        String mojibake = new String("héllo".getBytes(StandardCharsets.UTF_8), StandardCharsets.ISO_8859_1);

        assertRejected(client.callMCPRaw(client.toolCallRequest("héllo", Map.of(), META_2026_07_28))
                             .protocolVersion(V_2026_07_28)
                             .mcpNameHeader(base64Sentinel(mojibake)));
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
     * The Mcp-Name header is only required from 2026-07-28, so it may be missing for earlier versions.
     */
    @Test
    public void testMcpNameNotRequiredForEarlierVersions() throws Exception {
        for (String version : GA_VERSIONS) {
            assertAccepted(client.callMCPRaw(echoRequestWithoutMeta()).protocolVersion(version).noMcpNameHeader());
        }
    }

    /**
     * A header which is sent is always validated, even for versions which do not require it, so a matching header is accepted.
     */
    @Test
    public void testMatchingMcpNameAcceptedForEarlierVersions() throws Exception {
        for (String version : GA_VERSIONS) {
            assertAccepted(client.callMCPRaw(echoRequestWithoutMeta()).protocolVersion(version).mcpNameHeader("echo"));
        }
    }

    /**
     * A header which is sent is always validated, even for versions which do not require it, so a mismatch is rejected.
     */
    @Test
    public void testMcpNameNotMatchingBodyIsRejectedForEarlierVersions() throws Exception {
        for (String version : GA_VERSIONS) {
            assertRejected(client.callMCPRaw(echoRequestWithoutMeta()).protocolVersion(version).mcpNameHeader("not-the-tool"));
        }
    }
}