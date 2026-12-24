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

import io.openliberty.mcp.internal.EnumAdapter;
import io.openliberty.mcp.internal.responses.CacheScope.CacheScopeAdapter;
import jakarta.json.bind.annotation.JsonbTypeAdapter;

/**
 * Who may cache a result which carries caching hints, as defined by MCP 2026-07-28.
 * Serialized as the lower case name, for example {@code "public"}.
 *
 * @see <a href="https://modelcontextprotocol.org/specification/2026-07-28/server/utilities/caching">Caching</a>
 */
@JsonbTypeAdapter(CacheScopeAdapter.class)
public enum CacheScope {
    /** The result does not contain user-specific data, so any client or shared cache may store and serve it to any user */
    PUBLIC,
    /** The result is not meant to be shared between callers, so it may only be reused for the same authorization context */
    PRIVATE;

    public static final class CacheScopeAdapter extends EnumAdapter<CacheScope> {

        @Override
        protected String stringify(CacheScope value) {
            return value.name().toLowerCase();
        }

        @Override
        protected Class<CacheScope> getEnumClass() {
            return CacheScope.class;
        }
    }
}
