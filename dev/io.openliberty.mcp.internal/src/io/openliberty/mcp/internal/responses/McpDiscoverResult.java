/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.responses;

import java.util.List;
import java.util.Map;

import io.openliberty.mcp.internal.Capabilities.ServerCapabilities;
import io.openliberty.mcp.internal.EnumAdapter;
import io.openliberty.mcp.internal.McpProtocolVersion;
import io.openliberty.mcp.internal.responses.McpDiscoverResult.ResultType.ResultTypeAdapter;
import io.openliberty.mcp.internal.responses.McpInitializeResult.ServerInfo;
import jakarta.json.bind.annotation.JsonbProperty;
import jakarta.json.bind.annotation.JsonbTypeAdapter;

/**
 * The result of a {@code server/discover} request, as defined by MCP 2026-07-28.
 *
 * @param resultType always {@link ResultType#COMPLETE}, because discovery never needs further input from the client
 * @param supportedVersions the protocol versions the server supports, newest first
 * @param capabilities the capabilities of the server
 * @param meta the result {@code _meta}, which carries the server info under {@link #META_SERVER_INFO}
 * @param instructions optional guidance for LLMs on how to use the server, or {@code null}
 * @param ttlMs how long in milliseconds the client may consider this result fresh. Never negative.
 * @param cacheScope who may cache this result, {@link #CACHE_SCOPE_PUBLIC} or {@link #CACHE_SCOPE_PRIVATE}
 * @see <a href="https://modelcontextprotocol.org/specification/2026-07-28/server/discover">server/discover</a>
 * @see <a href="https://modelcontextprotocol.org/specification/2026-07-28/server/utilities/caching">Caching</a>
 */
public record McpDiscoverResult(ResultType resultType,
                                List<String> supportedVersions,
                                ServerCapabilities capabilities,
                                @JsonbProperty("_meta") Map<String, Object> meta,
                                String instructions,
                                long ttlMs,
                                String cacheScope) {

    /**
     * Whether a result is final, or the server needs further input from the client.
     * Serialized as the lower case name, for example {@code "complete"}.
     */
    @JsonbTypeAdapter(ResultTypeAdapter.class)
    public enum ResultType {
        COMPLETE;

        public static final class ResultTypeAdapter extends EnumAdapter<ResultType> {

            @Override
            protected String stringify(ResultType value) {
                return value.name().toLowerCase();
            }

            @Override
            protected Class<ResultType> getEnumClass() {
                return ResultType.class;
            }
        }
    }

    public static final String CACHE_SCOPE_PUBLIC = "public";
    public static final String CACHE_SCOPE_PRIVATE = "private";

    /** The key in the result {@code _meta} which carries the server info */
    public static final String META_SERVER_INFO = "io.modelcontextprotocol/serverInfo";

    /**
     * Creates the result of a discover request.
     * <p>
     * The result describes the server and does not depend on who is asking, so it is cacheable by anyone
     * ({@link #CACHE_SCOPE_PUBLIC}). It is marked as immediately stale ({@code ttlMs} of 0), because the supported
     * versions can change with a configuration update while the server is running.
     *
     * @param supportedVersions the protocol versions the server supports
     * @param capabilities the capabilities of the server
     * @param serverInfo the identity of the server
     * @return the discover result
     */
    public static McpDiscoverResult of(List<McpProtocolVersion> supportedVersions, ServerCapabilities capabilities, ServerInfo serverInfo) {
        List<String> versions = supportedVersions.stream().map(McpProtocolVersion::getVersion).toList();
        return new McpDiscoverResult(ResultType.COMPLETE,
                                     versions,
                                     capabilities,
                                     Map.of(META_SERVER_INFO, serverInfo),
                                     null,
                                     0L,
                                     CACHE_SCOPE_PUBLIC);
    }
}
