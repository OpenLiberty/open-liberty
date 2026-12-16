/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.utils;

import io.openliberty.mcp.internal.fat.suite.McpProtocolRepeatAction;

/**
 * The MCP protocol version which the tests should use in the current repeat.
 * <p>
 * Normally this is {@link TestConstants#VALUE_MCP_PROTOCOL_VERSION}, but in the {@link McpProtocolRepeatAction#v2026_07_28()} repeat it is
 * {@link #VERSION_2026_07_28}.
 */
public class McpTestVersion {

    /** The protocol version which is used in every repeat except {@link McpProtocolRepeatAction#v2026_07_28()} */
    public static final String VERSION_DEFAULT = TestConstants.VALUE_MCP_PROTOCOL_VERSION;

    /** The protocol version which is used in the {@link McpProtocolRepeatAction#v2026_07_28()} repeat */
    public static final String VERSION_2026_07_28 = "2026-07-28";

    /**
     * The {@code _meta} key which carries the protocol version in the body of a request.
     * From 2026-07-28 every request must include it.
     */
    public static final String META_PROTOCOL_VERSION = "io.modelcontextprotocol/protocolVersion";

    /**
     * The {@code _meta} key which carries the client capabilities in the body of a request.
     * From 2026-07-28 every request must include it, though it may be an empty object.
     */
    public static final String META_CLIENT_CAPABILITIES = "io.modelcontextprotocol/clientCapabilities";

    private McpTestVersion() {}

    /**
     * Returns the protocol version which the tests should use in the current repeat.
     */
    public static String current() {
        return McpProtocolRepeatAction.isProtocol2026Active() ? VERSION_2026_07_28 : VERSION_DEFAULT;
    }

    /**
     * Returns whether requests using the given protocol version must carry that version in {@code params._meta}.
     *
     * @param version a protocol version, e.g. from {@link #current()}
     */
    public static boolean isMetaVersion(String version) {
        return VERSION_2026_07_28.equals(version);
    }
}
