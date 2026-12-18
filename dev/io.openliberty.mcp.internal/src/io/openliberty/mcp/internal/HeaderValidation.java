/*******************************************************************************
 * Copyright (c) 2025, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal;

import java.util.List;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;

import io.openliberty.mcp.internal.exceptions.jsonrpc.HttpAwareJSONRPCException;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCErrorCode;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCException;
import io.openliberty.mcp.internal.requests.McpOperationPartialRequest;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.servlet.http.HttpServletResponse;

public class HeaderValidation {

    private static final TraceComponent tc = Tr.register(HeaderValidation.class);

    /** The key in the request {@code _meta} which carries the protocol version from 2026-07-28 */
    static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";

    public static boolean acceptContains(String acceptHeader, String mime) {
        if (acceptHeader == null || mime == null) {
            return false;
        }
        if (acceptHeader.equals("*/*")) {
            return true;
        }
        String target = mime.toLowerCase(java.util.Locale.ROOT);
        for (String part : acceptHeader.split(",")) {
            String value = part.trim().toLowerCase(java.util.Locale.ROOT);
            value = value.split(";")[0];
            if (value.equals("*/*"))
                return true;

            if (value.startsWith(target))
                return true;

            // Match type/* e.g., text/*
            if (value.endsWith("/*")) {
                String type = value.substring(0, value.indexOf("/"));
                if (target.startsWith(type + "/"))
                    return true;
            }
        }
        return false;
    }

    /**
     * Reads the protocol version carried in the request body's {@code params._meta}.
     *
     * @param request the parsed request
     * @return the protocol version, or {@code null} if the body does not carry one
     */
    public static String bodyProtocolVersion(McpOperationPartialRequest request) {
        JsonObject params = request.requestTo().params();
        if (params != null && params.get("_meta") instanceof JsonObject meta
            && meta.get(META_PROTOCOL_VERSION) instanceof JsonString str) {
            // A value which is not a string is not a valid protocol version, so it is treated as not provided
            return str.getString();
        }
        return null;
    }

    /**
     * Checks that the MCP-Protocol-Version header matches the protocol version carried in the request body.
     * <p>
     * The body is the canonical source of the protocol version, so if the request's {@code params._meta} contains an
     * {@code io.modelcontextprotocol/protocolVersion} field it must match the header, whatever the header version.
     * For protocol versions before 2026-07-28 the body is not required to carry the version, but from 2026-07-28
     * it must.
     *
     * @param headerVersion the protocol version read from the MCP-Protocol-Version header
     * @param request the parsed request
     * @throws JSONRPCException with {@link JSONRPCErrorCode#HEADER_MISMATCH} if the body carries a protocol version
     *     which does not match the header, or the body does not carry a protocol version when it is required
     */
    public static void validateProtocolVersionMatchesBody(McpProtocolVersion headerVersion, McpOperationPartialRequest request) throws JSONRPCException {
        String bodyVersion = bodyProtocolVersion(request);

        boolean mismatch = bodyVersion == null ? headerVersion.connectionInfoInMeta() : !headerVersion.getVersion().equals(bodyVersion);

        if (mismatch) {
            String message = Tr.formatMessage(tc, "header.mismatch.protocol.version");
            throw new HttpAwareJSONRPCException(JSONRPCErrorCode.HEADER_MISMATCH, List.of(message), HttpServletResponse.SC_BAD_REQUEST);
        }
    }

    /**
     * Checks that the Mcp-Method header matches the method named in the request body.
     * <p>
     * Every request for protocol version 2026-07-28 and later must carry an {@code Mcp-Method} header
     * which matches the method in the request body. For earlier protocol versions, if an {@code Mcp-Method}
     * header is present, it must match the method in the request body.
     *
     * @param headerVersion the protocol version read from the MCP-Protocol-Version header
     * @param request the parsed request
     * @throws JSONRPCException with {@link JSONRPCErrorCode#HEADER_MISMATCH} if the Mcp-Method header does
     *     not match the method in the request body, or if the header is missing when required
     */
    public static void validateMethodMatchesBody(McpProtocolVersion headerVersion, McpOperationPartialRequest request) throws JSONRPCException {
        String headerMethod = request.mcpMethodHeader();
        String bodyMethod = request.requestTo() != null ? request.requestTo().method() : null;

        boolean requiresHeaders = headerVersion != null && headerVersion.requiresStandardHeaders();
        boolean mismatch = headerMethod == null ? requiresHeaders : !headerMethod.equals(bodyMethod);

        if (mismatch) {
            String message = Tr.formatMessage(tc, "header.mismatch.method");
            throw new HttpAwareJSONRPCException(JSONRPCErrorCode.HEADER_MISMATCH, List.of(message), HttpServletResponse.SC_BAD_REQUEST);
        }
    }

}
