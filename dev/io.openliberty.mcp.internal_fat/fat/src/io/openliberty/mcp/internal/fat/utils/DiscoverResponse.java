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

import static io.openliberty.mcp.internal.fat.utils.JsonUtil.get;
import static io.openliberty.mcp.internal.fat.utils.JsonUtil.toListOf;

import java.util.List;

import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The response to a {@code server/discover} request.
 *
 * <p>Adds the parts of a discover result that tests commonly assert on to the generic
 * {@link JsonRpcResponse}. Use {@link DiscoverResponseMatcher} to assert on a discover result and
 * {@link JsonRpcResponseMatcher} to assert on a JSON-RPC error.
 */
public class DiscoverResponse extends JsonRpcResponse {

    /** The key in the result {@code _meta} which carries the server info */
    static final String META_SERVER_INFO = "io.modelcontextprotocol/serverInfo";

    DiscoverResponse(JSONObject json, Object requestId, String protocolVersion) {
        super(json, requestId, protocolVersion);
    }

    /** Returns the {@code resultType} of the result, or {@code null} if there is none. */
    public String getResultType() {
        return get(getJson(), String.class, "result", "resultType");
    }

    /** Returns the {@code supportedVersions} of the result, or an empty list if there are none. */
    public List<String> getSupportedVersions() {
        JSONArray versions = get(getJson(), JSONArray.class, "result", "supportedVersions");
        return toListOf(versions, String.class);
    }

    /** Returns the {@code capabilities} object of the result, or {@code null} if there is none. */
    public JSONObject getCapabilities() {
        return get(getJson(), JSONObject.class, "result", "capabilities");
    }

    /** Returns the server info in the result {@code _meta}, or {@code null} if there is none. */
    public JSONObject getServerInfo() {
        return get(getJson(), JSONObject.class, "result", "_meta", META_SERVER_INFO);
    }

    /** Returns the {@code ttlMs} of the result, or {@code null} if there is none. */
    public Long getTtlMs() {
        Number ttlMs = get(getJson(), Number.class, "result", "ttlMs");
        return ttlMs == null ? null : ttlMs.longValue();
    }

    /** Returns the {@code cacheScope} of the result, or {@code null} if there is none. */
    public String getCacheScope() {
        return get(getJson(), String.class, "result", "cacheScope");
    }
}
