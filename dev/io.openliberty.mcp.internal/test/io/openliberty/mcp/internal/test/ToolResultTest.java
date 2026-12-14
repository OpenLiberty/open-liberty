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

import static org.skyscreamer.jsonassert.JSONCompareMode.STRICT;

import java.util.List;

import org.junit.Test;
import org.skyscreamer.jsonassert.JSONAssert;

import io.openliberty.mcp.internal.ToolResult;
import io.openliberty.mcp.internal.responses.CacheScope;
import io.openliberty.mcp.internal.testutils.TestUtils;
import jakarta.json.bind.Jsonb;

/**
 * Tests the serialized form of the result of {@code tools/list}, in particular the {@code resultType} and
 * the caching hints {@code ttlMs} and {@code cacheScope} which were added in MCP 2026-07-28
 */
public class ToolResultTest {

    private static final Jsonb jsonb = TestUtils.createJsonb();

    /**
     * Protocol versions before 2026-07-28 do not have a result type or caching hints, so the result must not have them
     */
    @Test
    public void testSerializedResultWithoutCachingHints() throws Exception {
        JSONAssert.assertEquals("""
                        {"tools": [], "nextCursor": "echo"}
                        """, jsonb.toJson(new ToolResult(List.of(), "echo")), STRICT);
    }

    /**
     * A result which every client sees in the same way is public. The time to live is sent in milliseconds,
     * a result on the last page has no cursor, and the result is complete.
     */
    @Test
    public void testSerializedPublicResult() throws Exception {
        JSONAssert.assertEquals("""
                        {"tools": [], "resultType": "complete", "ttlMs": 90000, "cacheScope": "public"}
                        """, jsonb.toJson(new ToolResult(List.of(), null, 90_000, CacheScope.PUBLIC)), STRICT);
    }

    /**
     * A result which differs between clients is private. A time to live of 0 is still sent, and a page which
     * is not the last has its cursor next to the caching hints.
     */
    @Test
    public void testSerializedPrivateResult() throws Exception {
        JSONAssert.assertEquals("""
                        {"tools": [], "nextCursor": "echo", "resultType": "complete", "ttlMs": 0, "cacheScope": "private"}
                        """, jsonb.toJson(new ToolResult(List.of(), "echo", 0, CacheScope.PRIVATE)), STRICT);
    }
}