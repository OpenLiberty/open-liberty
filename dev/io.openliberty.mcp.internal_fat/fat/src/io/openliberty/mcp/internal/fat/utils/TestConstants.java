/*******************************************************************************
 * Copyright (c) 2025 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.utils;

import java.time.Duration;
import java.util.Base64;

public class TestConstants {

    public static final int POSITIVE_TIMEOUT_MS = 10_000;
    public static final int NEGATIVE_TIMEOUT_MS = 500;
    public static final Duration POSITIVE_TIMEOUT = Duration.ofMillis(POSITIVE_TIMEOUT_MS);
    public static final Duration NEGATIVE_TIMEOUT = Duration.ofMillis(NEGATIVE_TIMEOUT_MS);

    // HTTP header names
    public static final String ACCEPT = "Accept";
    public static final String MCP_PROTOCOL_VERSION = "MCP-Protocol-Version";
    public static final String MCP_SESSION_ID = "Mcp-Session-Id";
    public static final String MCP_METHOD = "Mcp-Method";
    public static final String MCP_NAME = "Mcp-Name";

    // Header values
    public static final String VALUE_ACCEPT_DEFAULT = "application/json, text/event-stream";
    public static final String VALUE_APPLICATION_JSON = "application/json";
    public static final String VALUE_MCP_PROTOCOL_VERSION = "2025-11-25";

    // Test example data

    /** 1x1 red png */
    public static final String TEST_IMAGE_DATA_64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFBQIAX8jx0gAAAABJRU5ErkJggg==";
    /** 1x1 red png */
    public static final byte[] TEST_IMAGE_DATA = Base64.getDecoder().decode(TEST_IMAGE_DATA_64);
    /** Minimal wav header */
    public static final String TEST_AUDIO_DATA_64 = "UklGRiQAAABXQVZFZm10IBAAAAABAAEAQB8AAAB9AAACABAAZGF0YQAAAAA=";
    /** Minimal wav header */
    public static final byte[] TEST_AUDIO_DATA = Base64.getDecoder().decode(TEST_AUDIO_DATA_64);

}
