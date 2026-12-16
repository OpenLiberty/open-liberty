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
import static io.openliberty.mcp.internal.test.exception.ExceptionAssertions.assertThrows;
import static io.openliberty.mcp.internal.test.exception.ExceptionAssertions.exception;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.hasProperty;
import static org.junit.Assert.assertEquals;

import java.io.StringReader;

import org.junit.Test;

import io.openliberty.mcp.internal.HeaderValidation;
import io.openliberty.mcp.internal.test.exception.ExceptionAssertions.ExceptionMatcher;
import io.openliberty.mcp.internal.McpProtocolVersion;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCErrorCode;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCException;
import io.openliberty.mcp.internal.requests.McpOperationPartialRequest;
import io.openliberty.mcp.internal.requests.parsing.JsonRpcRequestTO;
import jakarta.json.Json;
import jakarta.json.JsonObject;
import jakarta.json.JsonReader;

/**
 * Tests that the Mcp-Method header is validated against the method named in the request body
 * for protocol version 2026-07-28 and earlier versions.
 */
public class HeaderMethodValidationTest {

    private static McpOperationPartialRequest toolCallRequestWithMethodHeader(String methodHeader) {
        return request(methodHeader, "tools/call", "1", "{\"name\": \"echo\"}");
    }

    private static McpOperationPartialRequest notificationRequestWithMethodHeader(String methodHeader) {
        return request(methodHeader, "notifications/initialized", null, null);
    }

    private static McpOperationPartialRequest initializeRequestWithMethodHeader(String methodHeader) {
        return request(methodHeader, "initialize", "1", "{}");
    }

    private static McpOperationPartialRequest request(String mcpMethodHeader, String method, String idJson, String paramsJson) {
        String id = idJson == null ? "" : "\"id\": " + idJson + ",";
        String params = paramsJson == null ? "" : ",\"params\": " + paramsJson;

        return partialRequest(mcpMethodHeader, """
                        {
                          "jsonrpc": "2.0",
                          %s
                          "method": "%s"
                          %s
                        }
                        """.formatted(id, method, params));
    }

    private static McpOperationPartialRequest partialRequest(String mcpMethodHeader, String json) {
        try (JsonReader reader = Json.createReader(new StringReader(json))) {
            JsonObject body = reader.readObject();

            JsonRpcRequestTO requestTo = new JsonRpcRequestTO(
                                                              body.getString("jsonrpc"),
                                                              body.getString("method"),
                                                              body.get("id"),
                                                              body.getJsonObject("params"));

            return new McpOperationPartialRequest(
                                                  null,
                                                  V_2026_07_28.getVersion(),
                                                  V_2026_07_28,
                                                  null,
                                                  mcpMethodHeader,
                                                  requestTo,
                                                  null,
                                                  null,
                                                  null);
        }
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
        McpOperationPartialRequest request = toolCallRequestWithMethodHeader("tools/call");
        HeaderValidation.validateMethodMatchesBody(V_2026_07_28, request);
    }

    @Test
    public void testMismatchedMethodRejected() {
        McpOperationPartialRequest request = toolCallRequestWithMethodHeader("resources/read");
        assertThrows(() -> HeaderValidation.validateMethodMatchesBody(V_2026_07_28, request),
                     headerMismatchException());
    }

    @Test
    public void testMissingMethodHeaderRejectedFor20260728() {
        McpOperationPartialRequest request = toolCallRequestWithMethodHeader(null);
        assertThrows(() -> HeaderValidation.validateMethodMatchesBody(V_2026_07_28, request),
                     headerMismatchException());
    }

    @Test
    public void testNotificationMatchingMethodAccepted() {
        McpOperationPartialRequest notification = notificationRequestWithMethodHeader("notifications/initialized");
        HeaderValidation.validateMethodMatchesBody(V_2026_07_28, notification);
    }

    @Test
    public void testNotificationMismatchedMethodRejected() {
        McpOperationPartialRequest notification = notificationRequestWithMethodHeader("tools/call");
        assertThrows(() -> HeaderValidation.validateMethodMatchesBody(V_2026_07_28, notification),
                     headerMismatchException());
    }

    @Test
    public void testNotificationMissingMethodHeaderRejectedFor20260728() {
        McpOperationPartialRequest notification = notificationRequestWithMethodHeader(null);
        assertThrows(() -> HeaderValidation.validateMethodMatchesBody(V_2026_07_28, notification),
                     headerMismatchException());
    }

    /** The protocol versions before 2026-07-28, which do not require the Mcp-Method header */
    private static final McpProtocolVersion[] PRE_2026_07_28_VERSIONS = {
                                                                          V_2025_11_25,
                                                                          V_2025_06_18,
                                                                          V_2025_03_26
    };

    /**
     * Versions before 2026-07-28 do not require the Mcp-Method header.
     */
    @Test
    public void testPre20260728VersionsWithoutMethodHeaderAccepted() {
        McpOperationPartialRequest request = toolCallRequestWithMethodHeader(null);
        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            HeaderValidation.validateMethodMatchesBody(version, request);
        }
    }

    /**
     * If Mcp-Method header is provided for versions before 2026-07-28 and matches, it must be accepted.
     */
    @Test
    public void testPre20260728VersionsMatchingMethodAccepted() {
        McpOperationPartialRequest request = toolCallRequestWithMethodHeader("tools/call");
        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            HeaderValidation.validateMethodMatchesBody(version, request);
        }
    }

    /**
     * If Mcp-Method header is provided for versions before 2026-07-28 and does not match, it must be rejected.
     */
    @Test
    public void testPre20260728VersionsMismatchedMethodRejected() {
        McpOperationPartialRequest request = toolCallRequestWithMethodHeader("resources/read");
        for (McpProtocolVersion version : PRE_2026_07_28_VERSIONS) {
            assertThrows(() -> HeaderValidation.validateMethodMatchesBody(version, request),
                         headerMismatchException());
        }
    }

    @Test
    public void testNullVersionWithoutMethodHeaderAccepted() {
        McpOperationPartialRequest request = initializeRequestWithMethodHeader(null);
        HeaderValidation.validateMethodMatchesBody(null, request);
    }

    @Test
    public void testNullVersionMatchingMethodAccepted() {
        McpOperationPartialRequest request = initializeRequestWithMethodHeader("initialize");
        HeaderValidation.validateMethodMatchesBody(null, request);
    }

    @Test
    public void testNullVersionMismatchedMethodRejected() {
        McpOperationPartialRequest request = initializeRequestWithMethodHeader("resources/read");
        assertThrows(() -> HeaderValidation.validateMethodMatchesBody(null, request),
                     headerMismatchException());
    }
}
