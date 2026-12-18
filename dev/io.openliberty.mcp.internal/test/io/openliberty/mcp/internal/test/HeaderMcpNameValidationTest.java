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

import static io.openliberty.mcp.internal.McpProtocolVersion.V_2025_03_26;
import static io.openliberty.mcp.internal.McpProtocolVersion.V_2025_06_18;
import static io.openliberty.mcp.internal.McpProtocolVersion.V_2025_11_25;
import static io.openliberty.mcp.internal.McpProtocolVersion.V_2026_07_28;
import static io.openliberty.mcp.internal.requests.parsing.McpOperationRequestParser.MCP_NAME_HEADER;
import static io.openliberty.mcp.internal.test.exception.ExceptionAssertions.assertThrows;
import static io.openliberty.mcp.internal.test.exception.ExceptionAssertions.exception;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasProperty;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import io.openliberty.mcp.internal.HeaderValidation;
import io.openliberty.mcp.internal.McpProtocolVersion;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCErrorCode;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCException;
import io.openliberty.mcp.internal.testutils.BetaPropertyRule;
import io.openliberty.mcp.internal.testutils.MockHttpServletRequest;

/**
 * Tests that the Mcp-Name header is validated against the tool name from the body of a {@code tools/call} request,
 * using the same call as {@code ToolCallRequestParser}.
 * <p>
 * The generic header validation is tested in {@link HeaderValidationTest}, so this checks how it is applied to Mcp-Name.
 * That the check is only made for {@code tools/call} is tested in the tool call parser tests.
 */
public class HeaderMcpNameValidationTest {

    private static final String MESSAGE_KEY = "header.mismatch.name";

    @Rule
    public BetaPropertyRule betaProperty = new BetaPropertyRule();

    /** Header validation is only done on a beta runtime */
    @Before
    public void setUp() {
        betaProperty.set(true);
    }

    /** The protocol versions before 2026-07-28, which do not require the Mcp-Name header */
    private static final McpProtocolVersion[] PRE_2026_07_28_VERSIONS = { V_2025_11_25, V_2025_06_18, V_2025_03_26 };

    private static String encode(String value) {
        return "=?base64?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    /**
     * @param version the protocol version of the request
     * @param toolName the tool name from the request body's {@code params.name}
     * @param mcpNameHeader the raw value of the Mcp-Name header, or {@code null} if the header is not sent
     */
    private static void validate(McpProtocolVersion version, String toolName, String mcpNameHeader) {
        MockHttpServletRequest req = new MockHttpServletRequest("");
        if (mcpNameHeader != null) {
            req.addHeader(MCP_NAME_HEADER, mcpNameHeader);
        }
        HeaderValidation.validateEncodedHeader(version, req, MCP_NAME_HEADER, toolName, MESSAGE_KEY);
    }

    private static void assertHeaderMismatch(McpProtocolVersion version, String toolName, String mcpNameHeader) {
        assertThrows(() -> validate(version, toolName, mcpNameHeader),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH)))
                                .and(hasProperty("statusCode", equalTo(400))));
    }

    @Test
    public void testMatchingNameAccepted() {
        validate(V_2026_07_28, "echo", "echo");
    }

    @Test
    public void testMismatchedNameRejected() {
        assertHeaderMismatch(V_2026_07_28, "echo", "other");
    }

    @Test
    public void testMissingNameHeaderRejectedFor20260728() {
        assertHeaderMismatch(V_2026_07_28, "echo", null);
    }

    /** The name is decoded before it is compared, so a name which is not plain ASCII can be sent */
    @Test
    public void testBase64EncodedNameAccepted() {
        validate(V_2026_07_28, "héllo 世界", encode("héllo 世界"));
    }

    /**
     * Versions before 2026-07-28 do not require the Mcp-Name header.
     */
    @Test
    public void testPre20260728VersionsWithoutNameHeaderAccepted() {
        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            validate(version, "echo", null);
        }
    }

    /**
     * If the Mcp-Name header is provided for versions before 2026-07-28 and matches, it must be accepted.
     */
    @Test
    public void testPre20260728VersionsMatchingNameAccepted() {
        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            validate(version, "echo", "echo");
        }
    }

    /**
     * If the Mcp-Name header is provided for versions before 2026-07-28 and does not match, it must be rejected.
     */
    @Test
    public void testPre20260728VersionsMismatchedNameRejected() {
        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            assertHeaderMismatch(version, "echo", "other");
        }
    }
}