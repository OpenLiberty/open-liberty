/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.exceptions.jsonrpc;

import java.io.Serial;

/**
 * Signals that a JSON-RPC error response should be returned for this request, and that it must be sent with a
 * specific HTTP status code.
 * <p>
 * Most JSON-RPC errors are sent with the default HTTP status and use {@link JSONRPCException}. Some places in the
 * MCP specification require a particular JSON-RPC error together with a particular HTTP status, and the two do not
 * map one to one, so the code which raises the error says which status goes with it.
 */
public final class HttpAwareJSONRPCException extends JSONRPCException {
    @Serial
    private static final long serialVersionUID = 1L;

    private final int statusCode;

    /**
     * @param errorCode the JSON-RPC error code
     * @param data the error data
     * @param statusCode the HTTP status code the response should be sent with
     */
    public HttpAwareJSONRPCException(JSONRPCErrorCode errorCode, Object data, int statusCode) {
        super(errorCode, data);
        this.statusCode = statusCode;
    }

    /**
     * @return the HTTP status code the response should be sent with
     */
    public int getStatusCode() {
        return statusCode;
    }
}
