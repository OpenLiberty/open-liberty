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

import io.openliberty.mcp.internal.responses.CacheScope;
import io.openliberty.mcp.internal.responses.McpDiscoverResult.ResultType;

/**
 * The result of a {@code tools/list} request.
 *
 * @param tools the tools on this page
 * @param nextCursor the cursor for the next page, or {@code null} if this is the last page
 * @param resultType always {@link ResultType#COMPLETE} for protocol versions which have result types, because a list never needs
 *     further input from the client, or {@code null} if the protocol version of the request does not have them
 * @param ttlMs how long in milliseconds the client may consider this result fresh, or {@code null} if the
 *     protocol version of the request does not have caching hints
 * @param cacheScope who may cache this result, or {@code null} if the protocol version of the request does
 *     not have caching hints
 * @see <a href="https://modelcontextprotocol.org/specification/2026-07-28/server/utilities/caching">Caching</a>
 */
public record ToolResult(List<ToolDescription> tools, String nextCursor, ResultType resultType, Long ttlMs, CacheScope cacheScope) {

    /** A result without a result type or caching hints, for protocol versions which do not have them */
    public ToolResult(List<ToolDescription> tools, String nextCursor) {
        this(tools, nextCursor, null, null, null);
    }

    /**
     * A complete result with caching hints, for protocol versions which have them
     *
     * @param ttlMs how long in milliseconds the client may consider the result fresh, never negative
     * @param cacheScope who may cache the result
     */
    public ToolResult(List<ToolDescription> tools, String nextCursor, long ttlMs, CacheScope cacheScope) {
        this(tools, nextCursor, ResultType.COMPLETE, Long.valueOf(ttlMs), cacheScope);
    }
}