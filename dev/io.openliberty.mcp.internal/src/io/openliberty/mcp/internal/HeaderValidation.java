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

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.ffdc.annotation.FFDCIgnore;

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

    /** The key in the request params object which carries the meta object */
    private static final String PARAMS_META = "_meta";

    /** The key in the request params object which carries the tool name */
    private static final String PARAMS_NAME = "name";

    /** The start of a header value which is Base64 encoded, e.g. {@code =?base64?ZWNobw==?=} */
    private static final String BASE64_SENTINEL_PREFIX = "=?base64?";

    /** The end of a header value which is Base64 encoded */
    private static final String BASE64_SENTINEL_SUFFIX = "?=";

    private static final Base64.Decoder BASE64_DECODER = Base64.getDecoder();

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
        String bodyVersion = null;
        JsonObject params = request.requestTo().params();
        if (params != null && params.get(PARAMS_META) instanceof JsonObject meta
            && meta.get(META_PROTOCOL_VERSION) instanceof JsonString str) {
            // A value which is not a string is not a valid protocol version, so it is treated as not provided
            bodyVersion = str.getString();
        }

        boolean mismatch = bodyVersion == null ? headerVersion.connectionInfoInMeta() : !headerVersion.getVersion().equals(bodyVersion);

        if (mismatch) {
            String message = Tr.formatMessage(tc, "header.mismatch.protocol.version");
            throw new HttpAwareJSONRPCException(JSONRPCErrorCode.HEADER_MISMATCH, List.of(message), HttpServletResponse.SC_BAD_REQUEST);
        }
    }

    /**
     * Checks that the Mcp-Name header matches the tool name carried in the request body.
     * <p>
     * From protocol version 2026-07-28 a {@code tools/call} request must carry the name of the tool in the
     * Mcp-Name header, so that intermediaries can route on it without parsing the body. The header must match
     * {@code params.name}, otherwise a component which routes on the header and the server which runs the tool named
     * in the body could disagree about which tool is called. Earlier protocol versions do not have the header, so
     * it is not checked. The header value is case-sensitive.
     * <p>
     * A name which cannot be sent as a plain header value is sent as {@code =?base64?<Base64 of the UTF-8 name>?=}, so
     * the header is decoded before it is compared with the body.
     *
     * @param version the protocol version of the request
     * @param request the parsed request
     * @throws JSONRPCException with {@link JSONRPCErrorCode#HEADER_MISMATCH} if the header is missing, is malformed,
     *     or does not match the name in the body
     */
    public static void validateMcpNameMatchesBody(McpProtocolVersion version, McpOperationPartialRequest request) throws JSONRPCException {
        if (!version.isAtLeast(McpProtocolVersion.V_2026_07_28) || request.method() != RequestMethod.TOOLS_CALL) {
            return;
        }

        String bodyName = null;
        JsonObject params = request.requestTo().params();
        if (params != null && params.get(PARAMS_NAME) instanceof JsonString str) {
            bodyName = str.getString();
        }

        String headerName = request.mcpNameHeader() == null ? null : decodeHeaderValue(request.mcpNameHeader());

        if (headerName == null || bodyName == null || !headerName.equals(bodyName)) {
            String message = Tr.formatMessage(tc, "header.mismatch.mcp.name");
            throw new HttpAwareJSONRPCException(JSONRPCErrorCode.HEADER_MISMATCH, List.of(message), HttpServletResponse.SC_BAD_REQUEST);
        }
    }

    /**
     * Decodes a header value which may be in the Base64 sentinel format.
     *
     * @param value the raw header value
     * @return the value to compare with the request body, or {@code null} if the value uses the sentinel format
     * but is not valid Base64
     */
    @FFDCIgnore(IllegalArgumentException.class)
    private static String decodeHeaderValue(String value) {
        if (value.length() < BASE64_SENTINEL_PREFIX.length() + BASE64_SENTINEL_SUFFIX.length()
            || !value.startsWith(BASE64_SENTINEL_PREFIX)
            || !value.endsWith(BASE64_SENTINEL_SUFFIX)) {
            return value;
        }

        String encoded = value.substring(BASE64_SENTINEL_PREFIX.length(), value.length() - BASE64_SENTINEL_SUFFIX.length());
        try {
            return new String(BASE64_DECODER.decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

}
