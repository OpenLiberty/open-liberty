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
 * Tests the generic header validation which is shared by every header which has to match a value in the request body,
 * including the decoding of the Base64 sentinel format.
 */
public class HeaderValidationTest {

    private static final String HEADER = "Mcp-Test";
    private static final String MESSAGE_KEY = "header.mismatch.name";

    @Rule
    public BetaPropertyRule betaProperty = new BetaPropertyRule();

    /** Header validation is only done on a beta runtime, so the tests run as beta unless they say otherwise */
    @Before
    public void setUp() {
        betaProperty.set(true);
    }

    /** No header is validated on a non-beta runtime, even when it is missing or does not match */
    @Test
    public void testNoValidationOnNonBeta() {
        betaProperty.set(false);
        validate(V_2026_07_28, null, "echo");
        validate(V_2026_07_28, "other", "echo");
        validateEncoded(V_2026_07_28, "=?base64?not valid?=", "echo");
    }

    private static String encode(String value) {
        return "=?base64?" + Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)) + "?=";
    }

    private static String encodeBytes(int... bytes) {
        byte[] b = new byte[bytes.length];
        for (int i = 0; i < bytes.length; i++) {
            b[i] = (byte) bytes[i];
        }
        return "=?base64?" + Base64.getEncoder().encodeToString(b) + "?=";
    }

    /**
     * @param headerValue the raw value of the header, or {@code null} if the header is not sent
     */
    private static MockHttpServletRequest request(String headerValue) {
        MockHttpServletRequest req = new MockHttpServletRequest("");
        if (headerValue != null) {
            req.addHeader(HEADER, headerValue);
        }
        return req;
    }

    private static void validate(McpProtocolVersion version, String headerValue, String expected) {
        HeaderValidation.validateHeader(version, request(headerValue), HEADER, expected, MESSAGE_KEY);
    }

    private static void validateEncoded(McpProtocolVersion version, String headerValue, String expected) {
        HeaderValidation.validateEncodedHeader(version, request(headerValue), HEADER, expected, MESSAGE_KEY);
    }

    private static void assertValid(String headerValue, String expected) {
        validateEncoded(V_2026_07_28, headerValue, expected);
    }

    private static void assertHeaderMismatch(String headerValue, String expected) {
        assertThrows(() -> validateEncoded(V_2026_07_28, headerValue, expected),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH)))
                                .and(hasProperty("statusCode", equalTo(400))));
    }

    // ---------------
    // validateHeader (no encoding)
    // ---------------

    @Test
    public void testPlainMatchingHeaderAccepted() {
        validate(V_2026_07_28, "echo", "echo");
    }

    @Test
    public void testPlainDifferentHeaderRejected() {
        assertThrows(() -> validate(V_2026_07_28, "other", "echo"),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH)))
                                .and(hasProperty("statusCode", equalTo(400))));
    }

    @Test
    public void testPlainHeaderIsCaseSensitive() {
        assertThrows(() -> validate(V_2026_07_28, "Echo", "echo"),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH))));
    }

    /** The plain validation never decodes, so a sentinel value is compared as text */
    @Test
    public void testPlainHeaderIsNotDecoded() {
        validate(V_2026_07_28, "=?base64?ZWNobw==?=", "=?base64?ZWNobw==?=");
        assertThrows(() -> validate(V_2026_07_28, "=?base64?ZWNobw==?=", "echo"),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH))));
    }

    @Test
    public void testPlainMissingHeaderRejectedWhenRequired() {
        assertThrows(() -> validate(V_2026_07_28, null, "echo"),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH)))
                                .and(hasProperty("statusCode", equalTo(400))));
    }

    @Test
    public void testPlainMissingHeaderAcceptedWhenNotRequired() {
        for (McpProtocolVersion version : new McpProtocolVersion[] { V_2025_11_25, V_2025_06_18, V_2025_03_26, null }) {
            validate(version, null, "echo");
        }
    }

    /** The header is validated if it is present, even when it is not required */
    @Test
    public void testPlainPresentHeaderValidatedWhenNotRequired() {
        for (McpProtocolVersion version : new McpProtocolVersion[] { V_2025_11_25, V_2025_06_18, V_2025_03_26, null }) {
            validate(version, "echo", "echo");
            assertThrows(() -> validate(version, "other", "echo"),
                         exception().ofType(JSONRPCException.class)
                                    .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH))));
        }
    }

    /** A header can never match a value which the body does not have */
    @Test
    public void testPlainMissingBodyValueRejected() {
        assertThrows(() -> validate(V_2026_07_28, "echo", null),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH))));
    }

    // ---------------
    // validateEncodedHeader
    // ---------------

    @Test
    public void testMatchingNameAccepted() {
        assertValid("echo", "echo");
    }

    /** An empty header is valid, and only matches a body value which is the empty string */
    @Test
    public void testEmptyHeaderMatchesEmptyBodyValue() {
        assertValid("", "");
    }

    @Test
    public void testEmptyHeaderDoesNotMatchNonEmptyBodyValue() {
        assertHeaderMismatch("", "echo");
    }

    /** A body without the value is not the same as a body with an empty string */
    @Test
    public void testEmptyHeaderDoesNotMatchMissingBodyValue() {
        assertHeaderMismatch("", null);
    }

    @Test
    public void testNonEmptyHeaderDoesNotMatchEmptyBodyValue() {
        assertHeaderMismatch("echo", "");
    }

    @Test
    public void testBase64EncodedHeaderMatchingBodyAccepted() {
        assertValid(encode("echo"), "echo");
    }

    @Test
    public void testBase64EncodedNonAsciiNameAccepted() {
        assertValid(encode("héllo 世界"), "héllo 世界");
    }

    @Test
    public void testBase64EncodedNameWithOuterSpacesAccepted() {
        assertValid(encode(" padded "), " padded ");
    }

    @Test
    public void testBase64EncodedHeaderNotMatchingBodyRejected() {
        assertHeaderMismatch(encode("other"), "echo");
    }

    /** A name which looks like the sentinel is itself sent encoded, so it is compared after decoding */
    @Test
    public void testNameMatchingSentinelPatternAccepted() {
        assertValid(encode("=?base64?literal?="), "=?base64?literal?=");
    }

    /** The undecoded sentinel must not be compared as plain text with a body name which looks like the sentinel */
    @Test
    public void testPlainSentinelLookalikeHeaderNotTreatedAsLiteral() {
        assertHeaderMismatch("=?base64?ZWNobw==?=", "=?base64?ZWNobw==?=");
    }

    @Test
    public void testInvalidBase64Rejected() {
        assertHeaderMismatch("=?base64?!!!not base64!!!?=", "echo");
    }

    /** The Base64 payload must be padded, so its length is a multiple of 4, even though the decoder would accept it */
    @Test
    public void testUnpaddedBase64Rejected() {
        assertHeaderMismatch("=?base64?ZWNobw?=", "echo");
        assertHeaderMismatch("=?base64?ZWNobw=?=", "echo");
        assertHeaderMismatch("=?base64?ZWM?=", "ec");
    }

    /** The padded form of the same values is accepted */
    @Test
    public void testPaddedBase64Accepted() {
        assertValid("=?base64?ZWNobw==?=", "echo");
        assertValid("=?base64?ZWM=?=", "ec");
        assertValid("=?base64?ZWNo?=", "ech");
    }

    /** The sentinel markers are case-sensitive, so an uppercase marker is a plain value */
    @Test
    public void testUppercaseSentinelPrefixIsPlainValue() {
        assertHeaderMismatch("=?BASE64?ZWNobw==?=", "echo");
    }

    /** Overlapping prefix and suffix markers are below the minimum sentinel length and treated as a plain value */
    @Test
    public void testSentinelMarkersOverlappingAreTooShortToBeSentinel() {
        assertHeaderMismatch("=?base64?=", "echo");
    }

    /** The shortest value in the sentinel format is {@code =?base64??=}, an empty payload, which decodes to the empty string */
    @Test
    public void testMinimumLengthSentinelDecodesToEmptyString() {
        assertValid("=?base64??=", "");
    }

    /**
     * A value which starts with the prefix but does not end with the suffix is a plain value, not a sentinel.
     * <p>
     * If the last two characters were removed without checking them, the rest ({@code ZWNobw==}) would be valid
     * Base64 for "echo" and the header would wrongly match. This checks that the suffix is verified first.
     */
    @Test
    public void testPrefixWithoutSuffixIsPlainValue() {
        assertHeaderMismatch("=?base64?ZWNobw==!!", "echo");
    }

    /**
     * A value which ends like a sentinel but does not start with the prefix is a plain value. The value is long
     * enough to be a sentinel, and removing its first nine and last two characters would leave valid Base64 for "echo".
     */
    @Test
    public void testSuffixWithoutPrefixIsPlainValue() {
        assertHeaderMismatch("123456789ZWNobw==?=", "echo");
    }

    /** An invalid byte must not be accepted as the replacement character U+FFFD */
    @Test
    public void testInvalidUtf8HeaderNotAcceptedAsReplacementCharacter() {
        assertHeaderMismatch(encodeBytes(0xFF), "\uFFFD");
    }

    /** A truncated multi-byte UTF-8 sequence must be rejected as malformed */
    @Test
    public void testTruncatedUtf8SequenceRejected() {
        assertHeaderMismatch(encodeBytes(0xC3), "\uFFFD");
    }

    /** A 3-byte UTF-8 encoding of a lone surrogate code point must be rejected */
    @Test
    public void testEncodedSurrogateCodePointRejected() {
        assertHeaderMismatch(encodeBytes(0xED, 0xA0, 0x80), "\uFFFD");
    }

    /** An invalid byte sequence following valid UTF-8 text must be rejected */
    @Test
    public void testInvalidUtf8AfterValidTextRejected() {
        assertHeaderMismatch(encodeBytes('e', 'c', 'h', 'o', 0xFF), "echo\uFFFD");
    }

    // ---------------
    // Invalid characters in the raw header value
    // ---------------

    /** A non-ASCII character must be sent encoded, so the raw value is invalid even if it equals the body value */
    @Test
    public void testRawNonAsciiCharacterRejected() {
        assertHeaderMismatch("héllo", "héllo");
        assertHeaderMismatch("世界", "世界");
    }

    /** A control character must be sent encoded, so the raw value is invalid even if it equals the body value */
    @Test
    public void testRawControlCharacterRejected() {
        assertHeaderMismatch("a\u0001b", "a\u0001b");
        assertHeaderMismatch("a\nb", "a\nb");
        assertHeaderMismatch("a\rb", "a\rb");
        assertHeaderMismatch("a\u0000b", "a\u0000b");
    }

    /** DEL is not a visible ASCII character */
    @Test
    public void testRawDelCharacterRejected() {
        assertHeaderMismatch("a\u007Fb", "a\u007Fb");
    }

    /** A character which is invalid is rejected if it is in a value which has the sentinel markers but is not encoded */
    @Test
    public void testInvalidCharacterInSentinelFormatRejected() {
        assertHeaderMismatch("=?base64?ZWNobw==\u00e9?=", "echo");
        assertHeaderMismatch("=?base64?ZWNo\nbw==?=", "echo");
    }

    /** Space and horizontal tab are allowed inside a header value */
    @Test
    public void testRawSpaceAndTabInsideValueAccepted() {
        assertValid("a b", "a b");
        assertValid("a\tb", "a\tb");
    }

    /** A value with a space or horizontal tab at the start or the end has to be sent encoded, so the raw value is invalid */
    @Test
    public void testRawLeadingOrTrailingWhitespaceRejected() {
        assertHeaderMismatch(" padded", " padded");
        assertHeaderMismatch("padded ", "padded ");
        assertHeaderMismatch(" padded ", " padded ");
        assertHeaderMismatch("\tpadded", "\tpadded");
        assertHeaderMismatch("padded\t", "padded\t");
    }

    /** A value which is only whitespace also starts and ends with it */
    @Test
    public void testRawWhitespaceOnlyRejected() {
        assertHeaderMismatch(" ", " ");
        assertHeaderMismatch("\t", "\t");
    }

    /** The raw value is rejected even if it is the body value without the whitespace, as a trimming container would send it */
    @Test
    public void testRawLeadingOrTrailingWhitespaceNotTrimmedToMatch() {
        assertHeaderMismatch(" echo ", "echo");
    }

    /** The same values are valid when they are sent encoded */
    @Test
    public void testLeadingOrTrailingWhitespaceAcceptedWhenEncoded() {
        assertValid(encode(" padded"), " padded");
        assertValid(encode("padded\t"), "padded\t");
        assertValid(encode(" "), " ");
    }

    /** The same characters are valid when they are sent encoded */
    @Test
    public void testInvalidCharactersAcceptedWhenEncoded() {
        assertValid(encode("a\nb"), "a\nb");
        assertValid(encode("a\u007Fb"), "a\u007Fb");
    }

    /** The plain validation does not decode, so it is not restricted by the encoding rules */
    @Test
    public void testPlainHeaderNotCheckedForInvalidCharacters() {
        validate(V_2026_07_28, "héllo", "héllo");
    }

    /** The invalid character is rejected for versions before 2026-07-28 if the header is sent */
    @Test
    public void testInvalidCharacterRejectedWhenNotRequired() {
        assertThrows(() -> validateEncoded(V_2025_11_25, "héllo", "héllo"),
                     exception().ofType(JSONRPCException.class)
                                .and(hasProperty("errorCode", equalTo(JSONRPCErrorCode.HEADER_MISMATCH))));
    }

}