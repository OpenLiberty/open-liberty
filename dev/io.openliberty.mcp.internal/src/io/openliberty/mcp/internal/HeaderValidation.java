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

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.ffdc.annotation.FFDCIgnore;
import com.ibm.ws.kernel.productinfo.ProductInfo;

import io.openliberty.mcp.internal.exceptions.jsonrpc.HttpAwareJSONRPCException;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCErrorCode;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCException;
import io.openliberty.mcp.internal.requests.McpOperationPartialRequest;
import jakarta.json.JsonObject;
import jakarta.json.JsonString;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

public class HeaderValidation {

    private static final TraceComponent tc = Tr.register(HeaderValidation.class);

    /** The key in the request {@code _meta} which carries the protocol version from 2026-07-28 */
    static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";

    /** The key in the request params object which carries the meta object */
    private static final String PARAMS_META = "_meta";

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
     * Reads the protocol version carried in the request body's {@code params._meta}.
     *
     * @param request the parsed request
     * @return the protocol version, or {@code null} if the body does not carry one
     */
    public static String bodyProtocolVersion(McpOperationPartialRequest request) {
        JsonObject params = request.requestTo().params();
        if (params != null && params.get(PARAMS_META) instanceof JsonObject meta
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
     * Checks that a header matches a value which was read from the request body.
     * <p>
     * The header is always validated if it is present, whatever the protocol version. It is only required to be
     * present from protocol version 2026-07-28, see {@link McpProtocolVersion#requiresStandardHeaders()}. The
     * comparison is case-sensitive.
     * <p>
     * This must be called once the value has been read from the body, and not before. Use
     * {@link #validateEncodedHeader} for a header whose value may be Base64 encoded.
     *
     * @param version the protocol version of the request, may be {@code null} if it is not known, in which case the header is not required
     * @param req the HTTP request which carries the header
     * @param headerName the name of the header
     * @param expectedValue the value from the request body which the header must match, or {@code null} if the body has no such value
     * @param mismatchMessageKey the message key for the error message which is returned to the client if the validation fails
     * @throws JSONRPCException with {@link JSONRPCErrorCode#HEADER_MISMATCH} if the header does not match the expected
     *     value, or is missing when it is required
     */
    public static void validateHeader(McpProtocolVersion version, HttpServletRequest req, String headerName, String expectedValue,
                                      String mismatchMessageKey)
                    throws JSONRPCException {
        validate(version, req, headerName, expectedValue, mismatchMessageKey, false);
    }

    /**
     * Checks that a header which may be Base64 encoded matches a value which was read from the request body.
     * <p>
     * This has the same rules as {@link #validateHeader}, but the header is decoded before it is compared. A value which
     * is not safe to send as plain text is sent as {@code =?base64?<Base64 of the UTF-8 value>?=}.
     * <p>
     * The header is rejected if:
     * <ul>
     * <li>it is encoded but is not valid Base64 or valid UTF-8, or
     * <li>it is plain but has a character other than visible ASCII, space or tab, or starts or ends with a space or tab.
     * </ul>
     *
     * @param version the protocol version of the request, may be {@code null} if it is not known, in which case the header is not required
     * @param req the HTTP request which carries the header
     * @param headerName the name of the header
     * @param expectedValue the value from the request body which the decoded header must match, or {@code null} if the body has no such value
     * @param mismatchMessageKey the message key for the error message which is returned to the client if the validation fails
     * @throws JSONRPCException with {@link JSONRPCErrorCode#HEADER_MISMATCH} if the decoded header does not match the
     *     expected value, or is missing when it is required
     */
    public static void validateEncodedHeader(McpProtocolVersion version, HttpServletRequest req, String headerName, String expectedValue,
                                             String mismatchMessageKey)
                    throws JSONRPCException {
        validate(version, req, headerName, expectedValue, mismatchMessageKey, true);
    }

    private static void validate(McpProtocolVersion version, HttpServletRequest req, String headerName, String expectedValue,
                                 String mismatchMessageKey, boolean decode) {
        // Header validation is a beta feature, so no headers are validated on a non-beta runtime
        if (!ProductInfo.getBetaEdition()) {
            return;
        }

        String headerValue = req.getHeader(headerName);

        boolean mismatch;
        if (headerValue == null) {
            mismatch = version != null && version.requiresStandardHeaders();
        } else {
            String actualValue = decode ? decodeHeaderValue(headerValue) : headerValue;
            mismatch = actualValue == null || !actualValue.equals(expectedValue);
        }

        if (mismatch) {
            String message = Tr.formatMessage(tc, mismatchMessageKey);
            throw new HttpAwareJSONRPCException(JSONRPCErrorCode.HEADER_MISMATCH, List.of(message), HttpServletResponse.SC_BAD_REQUEST);
        }
    }

    /**
     * Decodes a header value which is in the Base64 sentinel format, and returns any other value as it is.
     * <p>
     * A plain value which has a character other than visible ASCII, space or tab, or starts or ends with a space or tab,
     * should have been sent encoded, so it is invalid.
     *
     * @param value the raw header value
     * @return the decoded or plain value, or {@code null} if the value is invalid: a plain value as described above, or an
     * encoded value which is not padded Base64 of valid UTF-8
     */
    @FFDCIgnore({ IllegalArgumentException.class, CharacterCodingException.class })
    private static String decodeHeaderValue(String value) {
        if (!value.chars().allMatch(HeaderValidation::isValidHeaderValueChar) || hasOuterWhitespace(value)) {
            return null;
        }
        if (value.length() < BASE64_SENTINEL_PREFIX.length() + BASE64_SENTINEL_SUFFIX.length()
            || !value.startsWith(BASE64_SENTINEL_PREFIX)
            || !value.endsWith(BASE64_SENTINEL_SUFFIX)) {
            return value;
        }

        String encoded = value.substring(BASE64_SENTINEL_PREFIX.length(), value.length() - BASE64_SENTINEL_SUFFIX.length());
        // The decoder accepts missing padding, but a padded value is always a multiple of 4 characters
        if (encoded.length() % 4 != 0) {
            return null;
        }
        try {
            // Strict decoding so malformed UTF-8 bytes are rejected rather than replaced with U+FFFD
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(BASE64_DECODER.decode(encoded))).toString();
        } catch (IllegalArgumentException e) {
            return null;
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    /**
     * Checks whether a value starts or ends with a space or horizontal tab. A plain header value cannot, as that
     * whitespace is not part of the value in HTTP, so such a value has to be sent Base64 encoded.
     *
     * @param value the raw header value
     * @return {@code true} if the first or the last character of the value is a space or horizontal tab
     */
    private static boolean hasOuterWhitespace(String value) {
        if (value.isEmpty()) {
            return false;
        }
        char first = value.charAt(0);
        char last = value.charAt(value.length() - 1);
        return first == ' ' || first == '\t' || last == ' ' || last == '\t';
    }

    /**
     * Checks whether a character is allowed in a header value.
     * <p>
     * The allowed characters are the ones in RFC 9110: visible ASCII (0x21 to 0x7E), space (0x20) and horizontal tab
     * (0x09). Anything else, such as a non-ASCII or control character, has to be sent Base64 encoded.
     *
     * @param ch a character of the header value, as returned by {@link String#chars()}
     * @return {@code true} if the character is allowed in a header value
     */
    private static boolean isValidHeaderValueChar(int ch) {
        return ch == '\t' || (ch >= 0x20 && ch <= 0x7E);
    }
}
