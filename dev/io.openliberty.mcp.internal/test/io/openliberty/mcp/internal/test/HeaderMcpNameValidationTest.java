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

import static io.openliberty.mcp.internal.test.exception.ExceptionAssertions.assertThrows;
import static io.openliberty.mcp.internal.test.exception.ExceptionAssertions.exception;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasProperty;

import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.Test;

import io.openliberty.mcp.internal.HeaderValidation;
import io.openliberty.mcp.internal.McpProtocolVersion;
import io.openliberty.mcp.internal.RequestMethod;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCErrorCode;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCException;
import io.openliberty.mcp.internal.requests.McpOperationPartialRequest;
import io.openliberty.mcp.internal.requests.parsing.JsonRpcRequestTO;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;

/**
 * Tests that the Mcp-Name header is validated against {@code params.name} of a {@code tools/call} request
 * for protocol version 2026-07-28.
 */
public class HeaderMcpNameValidationTest {

    private static String encode(String value) {
        return "=?base64?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    /**
     * @param method the JSON-RPC method
     * @param paramsJson the JSON of the params object
     * @param mcpNameHeader the raw value of the Mcp-Name header, or {@code null} if the header is not sent
     */
    private static McpOperationPartialRequest request(String method, String paramsJson, String mcpNameHeader) {
        String json = """
                        {
                          "jsonrpc": "2.0",
                          "id": 1,
                          "method": "%s",
                          "params": %s
                        }
                        """.formatted(method, paramsJson);

        try (JsonReader reader = Json.createReader(new StringReader(json))) {
            JsonObject body = reader.readObject();
            JsonRpcRequestTO requestTo = new JsonRpcRequestTO(body.getString("jsonrpc"), method, body.get("id"),
                                                              body.get("params") instanceof JsonObject params ? params : null);
            return new McpOperationPartialRequest(null,
                                                  McpProtocolVersion.V_2026_07_28.getVersion(),
                                                  McpProtocolVersion.V_2026_07_28,
                                                  null,
                                                  requestTo,
                                                  null,
                                                  null,
                                                  RequestMethod.getForMethodName(method),
                                                  mcpNameHeader);
        }
    }

    private static McpOperationPartialRequest toolCall(String toolName, String mcpNameHeader) {
        return request("tools/call", "{\"name\": \"" + toolName + "\"}", mcpNameHeader);
    }

    private static void assertValid(McpOperationPartialRequest request) {
        HeaderValidation.validateMcpNameMatchesBody(McpProtocolVersion.V_2026_07_28, request);
    }

    private static void assertHeaderMismatch(McpOperationPartialRequest request) {
        assertThrows(() -> HeaderValidation.validateMcpNameMatchesBody(McpProtocolVersion.V_2026_07_28, request),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH)))
                                .and(hasProperty("statusCode", equalTo(400))));
    }

    @Test
    public void testMatchingNameAccepted() {
        assertValid(toolCall("echo", "echo"));
    }

    @Test
    public void testDifferentNameRejected() {
        assertHeaderMismatch(toolCall("echo", "other"));
    }

    /** Header values are case-sensitive */
    @Test
    public void testNameWithDifferentCaseRejected() {
        assertHeaderMismatch(toolCall("echo", "Echo"));
    }

    @Test
    public void testMissingHeaderRejected() {
        assertHeaderMismatch(toolCall("echo", null));
    }

    @Test
    public void testEmptyHeaderRejected() {
        assertHeaderMismatch(toolCall("echo", ""));
    }

    @Test
    public void testMissingBodyNameRejected() {
        assertHeaderMismatch(request("tools/call", "{}", "echo"));
    }

    @Test
    public void testMissingParamsRejected() {
        assertHeaderMismatch(request("tools/call", "null", "echo"));
    }

    @Test
    public void testNonStringBodyNameRejected() {
        assertHeaderMismatch(request("tools/call", "{\"name\": 5}", "5"));
    }

    @Test
    public void testBase64EncodedHeaderMatchingBodyAccepted() {
        assertValid(toolCall("echo", encode("echo")));
    }

    @Test
    public void testBase64EncodedNonAsciiNameAccepted() {
        assertValid(toolCall("héllo 世界", encode("héllo 世界")));
    }

    @Test
    public void testBase64EncodedNameWithOuterSpacesAccepted() {
        assertValid(toolCall(" padded ", encode(" padded ")));
    }

    @Test
    public void testBase64EncodedHeaderNotMatchingBodyRejected() {
        assertHeaderMismatch(toolCall("echo", encode("other")));
    }

    /** A name which looks like the sentinel is itself sent encoded, so it is compared after decoding */
    @Test
    public void testNameMatchingSentinelPatternAccepted() {
        assertValid(toolCall("=?base64?literal?=", encode("=?base64?literal?=")));
    }

    /** The undecoded sentinel must not be compared as plain text with a body name which looks like the sentinel */
    @Test
    public void testPlainSentinelLookalikeHeaderNotTreatedAsLiteral() {
        assertHeaderMismatch(toolCall("=?base64?ZWNobw==?=", "=?base64?ZWNobw==?="));
    }

    @Test
    public void testInvalidBase64Rejected() {
        assertHeaderMismatch(toolCall("echo", "=?base64?!!!not base64!!!?="));
    }

    /** The sentinel markers are case-sensitive, so an uppercase marker is a plain value */
    @Test
    public void testUppercaseSentinelPrefixIsPlainValue() {
        assertHeaderMismatch(toolCall("echo", "=?BASE64?ZWNobw==?="));
    }

    @Test
    public void testNotCheckedForOtherMethods() {
        assertValid(request("tools/list", "{}", null));
        assertValid(request("tools/list", "{}", "unrelated"));
    }

    @Test
    public void testNotCheckedBeforeV20260728() {
        for (McpProtocolVersion version : new McpProtocolVersion[] { McpProtocolVersion.V_2025_03_26, McpProtocolVersion.V_2025_06_18,
                                                                     McpProtocolVersion.V_2025_11_25 }) {
            HeaderValidation.validateMcpNameMatchesBody(version, toolCall("echo", null));
            HeaderValidation.validateMcpNameMatchesBody(version, toolCall("echo", "other"));
        }
    }
}
