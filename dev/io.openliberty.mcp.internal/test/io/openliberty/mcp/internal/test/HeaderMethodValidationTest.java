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
import static io.openliberty.mcp.internal.requests.parsing.McpOperationRequestParser.MCP_METHOD_HEADER;
import static io.openliberty.mcp.internal.test.exception.ExceptionAssertions.assertThrows;
import static io.openliberty.mcp.internal.test.exception.ExceptionAssertions.exception;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasProperty;
import static org.junit.Assert.assertEquals;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import io.openliberty.mcp.internal.HeaderValidation;
import io.openliberty.mcp.internal.McpProtocolVersion;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCErrorCode;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCException;
import io.openliberty.mcp.internal.test.exception.ExceptionAssertions.ExceptionMatcher;
import io.openliberty.mcp.internal.testutils.BetaPropertyRule;
import io.openliberty.mcp.internal.testutils.MockHttpServletRequest;

/**
 * Tests that the Mcp-Method header is validated against the method named in the request body
 * for protocol version 2026-07-28 and earlier versions.
 * <p>
 * The generic header validation is tested in {@link HeaderValidationTest}, so this checks how it is applied to Mcp-Method.
 */
public class HeaderMethodValidationTest {

    private static final String MISMATCH_MESSAGE_KEY = "header.mismatch.method";

    @Rule
    public BetaPropertyRule betaProperty = new BetaPropertyRule();

    /** Header validation is only done on a beta runtime */
    @Before
    public void setUp() {
        betaProperty.set(true);
    }

    /** The protocol versions before 2026-07-28, which do not require the Mcp-Method header */
    private static final McpProtocolVersion[] PRE_2026_07_28_VERSIONS = { V_2025_11_25, V_2025_06_18, V_2025_03_26 };

    /**
     * @param mcpMethodHeader the value of the Mcp-Method header, or {@code null} if the header is not sent
     */
    private static MockHttpServletRequest requestWithMethodHeader(String mcpMethodHeader) {
        MockHttpServletRequest req = new MockHttpServletRequest("");
        if (mcpMethodHeader != null) {
            req.addHeader(MCP_METHOD_HEADER, mcpMethodHeader);
        }
        return req;
    }

    private static ExceptionMatcher headerMismatchException() {
        return exception().ofType(JSONRPCException.class)
                          .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH)))
                          .and(hasProperty("statusCode", equalTo(400)));
    }

    @Test
    public void testHeaderMismatchErrorCode() {
        assertEquals(-32020, JSONRPCErrorCode.HEADER_MISMATCH.getCode());
    }

    @Test
    public void testMatchingMethodAccepted() {
        var req = requestWithMethodHeader("tools/call");

        HeaderValidation.validateHeader(V_2026_07_28, req, MCP_METHOD_HEADER, "tools/call", MISMATCH_MESSAGE_KEY);
    }

    @Test
    public void testMismatchedMethodRejected() {
        var req = requestWithMethodHeader("resources/read");

        assertThrows(() -> HeaderValidation.validateHeader(V_2026_07_28, req, MCP_METHOD_HEADER, "tools/call", MISMATCH_MESSAGE_KEY),
                     headerMismatchException());
    }

    @Test
    public void testMissingMethodHeaderRejectedFor20260728() {
        var req = requestWithMethodHeader(null);

        assertThrows(() -> HeaderValidation.validateHeader(V_2026_07_28, req, MCP_METHOD_HEADER, "tools/call", MISMATCH_MESSAGE_KEY),
                     headerMismatchException());
    }

    @Test
    public void testNotificationMatchingMethodAccepted() {
        var req = requestWithMethodHeader("notifications/initialized");

        HeaderValidation.validateHeader(V_2026_07_28, req, MCP_METHOD_HEADER, "notifications/initialized", MISMATCH_MESSAGE_KEY);
    }

    @Test
    public void testNotificationMismatchedMethodRejected() {
        var req = requestWithMethodHeader("tools/call");

        assertThrows(() -> HeaderValidation.validateHeader(V_2026_07_28, req, MCP_METHOD_HEADER, "notifications/initialized", MISMATCH_MESSAGE_KEY),
                     headerMismatchException());
    }

    @Test
    public void testNotificationMissingMethodHeaderRejectedFor20260728() {
        var req = requestWithMethodHeader(null);

        assertThrows(() -> HeaderValidation.validateHeader(V_2026_07_28, req, MCP_METHOD_HEADER, "notifications/initialized", MISMATCH_MESSAGE_KEY),
                     headerMismatchException());
    }

    /**
     * Versions before 2026-07-28 do not require the Mcp-Method header.
     */
    @Test
    public void testPre20260728VersionsWithoutMethodHeaderAccepted() {
        var req = requestWithMethodHeader(null);

        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            HeaderValidation.validateHeader(version, req, MCP_METHOD_HEADER, "tools/call", MISMATCH_MESSAGE_KEY);
        }
    }

    /**
     * If Mcp-Method header is provided for versions before 2026-07-28 and matches, it must be accepted.
     */
    @Test
    public void testPre20260728VersionsMatchingMethodAccepted() {
        var req = requestWithMethodHeader("tools/call");

        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            HeaderValidation.validateHeader(version, req, MCP_METHOD_HEADER, "tools/call", MISMATCH_MESSAGE_KEY);
        }
    }

    /**
     * If Mcp-Method header is provided for versions before 2026-07-28 and does not match, it must be rejected.
     */
    @Test
    public void testPre20260728VersionsMismatchedMethodRejected() {
        var req = requestWithMethodHeader("resources/read");

        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            assertThrows(() -> HeaderValidation.validateHeader(version, req, MCP_METHOD_HEADER, "tools/call", MISMATCH_MESSAGE_KEY),
                         headerMismatchException());
        }
    }

    @Test
    public void testNullVersionWithoutMethodHeaderAccepted() {
        var req = requestWithMethodHeader(null);

        HeaderValidation.validateHeader(null, req, MCP_METHOD_HEADER, "initialize", MISMATCH_MESSAGE_KEY);
    }

    @Test
    public void testNullVersionMatchingMethodAccepted() {
        var req = requestWithMethodHeader("initialize");

        HeaderValidation.validateHeader(null, req, MCP_METHOD_HEADER, "initialize", MISMATCH_MESSAGE_KEY);
    }

    @Test
    public void testNullVersionMismatchedMethodRejected() {
        var req = requestWithMethodHeader("resources/read");

        assertThrows(() -> HeaderValidation.validateHeader(null, req, MCP_METHOD_HEADER, "initialize", MISMATCH_MESSAGE_KEY),
                     headerMismatchException());
    }
}