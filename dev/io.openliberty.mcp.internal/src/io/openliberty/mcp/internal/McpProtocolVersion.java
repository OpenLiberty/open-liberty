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

import java.util.Arrays;
import java.util.NoSuchElementException;

import com.ibm.ws.kernel.productinfo.ProductInfo;

import io.openliberty.mcp.internal.McpProtocolVersion.McpProtocolVersionAdapter;
import jakarta.json.bind.adapter.JsonbAdapter;
import jakarta.json.bind.annotation.JsonbTypeAdapter;

/**
 *
 */
@JsonbTypeAdapter(McpProtocolVersionAdapter.class)
public enum McpProtocolVersion {
    V_2026_07_28("2026-07-28", true),
    V_2025_11_25("2025-11-25"),
    V_2025_06_18("2025-06-18"),
    V_2025_03_26("2025-03-26");

    private final String version;
    private final boolean beta;

    private McpProtocolVersion(String version) {
        this(version, false);
    }

    private McpProtocolVersion(String version, boolean beta) {
        this.version = version;
        this.beta = beta;
    }

    public String getVersion() {
        return version;
    }

    /**
     * Returns true if this protocol version can be used on the current runtime.
     * <p>
     * Beta protocol versions are only available when running a beta runtime.
     *
     * @return true if this version is available
     */
    public boolean isAvailable() {
        return !beta || ProductInfo.getBetaEdition();
    }

    /**
     * Returns the protocol versions which are available on the current runtime, in declaration order.
     * <p>
     * Use this in preference to {@link #values()}, which also includes beta versions that may not be available.
     *
     * @return the available protocol versions
     */
    public static McpProtocolVersion[] availableValues() {
        return Arrays.stream(values())
                     .filter(McpProtocolVersion::isAvailable)
                     .toArray(McpProtocolVersion[]::new);
    }

    /**
     * Parses a protocol version string.
     *
     * @param versionString the protocol version string
     * @return the matching protocol version
     * @throws NoSuchElementException if the version is unknown or is not available on the current runtime
     */
    public static McpProtocolVersion parse(String versionString) {
        for (McpProtocolVersion version : availableValues()) {
            if (version.version.equals(versionString)) {
                return version;
            }
        }
        throw new NoSuchElementException();
    }

    /**
     * Returns the newest protocol version which is available on the current runtime.
     * <p>
     * On a beta runtime this is {@link #V_2026_07_28}, otherwise it is {@link #V_2025_11_25}.
     *
     * @return the newest available protocol version
     */
    public static McpProtocolVersion latest() {
        return V_2026_07_28.isAvailable() ? V_2026_07_28 : V_2025_11_25;
    }

    /**
     * Checks whether this protocol version is within the given range.
     *
     * @param min the minimum version (inclusive)
     * @param max the maximum version (inclusive)
     * @return true if this version is between min and max, inclusive
     */
    public boolean isBetween(McpProtocolVersion min, McpProtocolVersion max) {
        // Versions are declared newest first, so a newer version has a lower ordinal
        return ordinal() <= min.ordinal() && ordinal() >= max.ordinal();
    }

    /**
     * Checks whether this protocol version is the same as or newer than the given version.
     *
     * @param other the version to compare against
     * @return true if this version is {@code other} or a newer version
     */
    public boolean isAtLeast(McpProtocolVersion other) {
        // Versions are declared newest first, so a newer version has a lower ordinal
        return ordinal() <= other.ordinal();
    }

    /**
     * Checks whether this protocol version is the same as or older than the given version.
     *
     * @param other the version to compare against
     * @return true if this version is {@code other} or an older version
     */
    public boolean isAtMost(McpProtocolVersion other) {
        // Versions are declared newest first, so an older version has a higher ordinal
        return ordinal() >= other.ordinal();
    }

    /**
     * Returns whether this protocol version is older than the given cutoff version.
     *
     * @param cutOff the cutoff version to compare with
     * @return true if this version is older than {@code cutOff}
     */
    public boolean isOlderThan(McpProtocolVersion cutOff) {
        // Versions are declared newest first, so an older version has a higher ordinal
        return ordinal() > cutOff.ordinal();
    }

    /**
     * Return true if this protocol version supports structured content in tool responses and outputSchema
     * in tool descriptions. Structured content and outputSchema are only supported in protocol version
     * 2025-06-18 and later
     *
     * @return true if structured content and output schema are supported
     */
    public boolean supportsStructuredContent() {
        return this != V_2025_03_26;
    }

    /**
     * Returns true if requests using this protocol version carry connection information, such as the protocol
     * version, in the {@code _meta} field of the request params.
     * <p>
     * When true, the MCP-Protocol-Version header must be checked against the value in the request body.
     * <p>
     * This is deliberately an exhaustive switch with no default, so that adding a new protocol version
     * forces a decision on what it returns here.
     *
     * @return true if connection information is carried in the request {@code _meta}
     */
    public boolean connectionInfoInMeta() {
        return switch (this) {
            case V_2026_07_28 -> true;
            case V_2025_11_25, V_2025_06_18, V_2025_03_26 -> false;
        };
    }

    /**
     * Returns true if requests using this protocol version require standard request headers (such as
     * {@code Mcp-Method}) on all requests.
     * <p>
     * Supported in protocol version 2026-07-28 and later.
     *
     * @return true if standard request headers are required
     */
    public boolean requiresStandardHeaders() {
        return switch (this) {
            case V_2026_07_28 -> true;
            case V_2025_11_25, V_2025_06_18, V_2025_03_26 -> false;
        };
    }

    /**
     * Returns true if, for this protocol version, a client cancels a request over Streamable HTTP by closing the
     * response stream of that request, rather than by sending a {@code notifications/cancelled} notification.
     * <p>
     * Supported in protocol version 2026-07-28 and later.
     * <p>
     * This is deliberately an exhaustive switch with no default, so that adding a new protocol version
     * forces a decision on what it returns here.
     *
     * @return true if closing the response stream cancels the request
     */
    public boolean cancelledByStreamClose() {
        return switch (this) {
            case V_2026_07_28 -> true;
            case V_2025_11_25, V_2025_06_18, V_2025_03_26 -> false;
        };
    }

    /**
     * Return true if this protocol version sends client information (clientInfo and capabilities) in
     * request _meta rather than establishing it exclusively during session initialization.
     * Supported in protocol version 2026-07-28 and later.
     *
     * @return true if request-level client info is supported
     */
    public boolean supportsRequestLevelClientInfo() {
        return isAtLeast(V_2026_07_28);
    }

    public static class McpProtocolVersionAdapter implements JsonbAdapter<McpProtocolVersion, String> {

        @Override
        public McpProtocolVersion adaptFromJson(String string) throws Exception {
            return McpProtocolVersion.parse(string);
        }

        @Override
        public String adaptToJson(McpProtocolVersion version) throws Exception {
            return version.getVersion();
        }

    }
}
