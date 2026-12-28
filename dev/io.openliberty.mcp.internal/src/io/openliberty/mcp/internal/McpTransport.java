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

import java.io.IOException;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.List;
import java.util.concurrent.CompletionStage;

import org.mcpjava.server.tools.ToolResponse;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.websphere.ras.annotation.Sensitive;
import com.ibm.websphere.ras.annotation.Trivial;
import com.ibm.ws.runtime.metadata.ComponentMetaData;
import com.ibm.ws.threadContext.ComponentMetaDataAccessorImpl;

import io.openliberty.mcp.internal.exceptions.jsonrpc.HttpAwareJSONRPCException;
import io.openliberty.mcp.internal.exceptions.jsonrpc.HttpResponseException;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCErrorCode;
import io.openliberty.mcp.internal.exceptions.jsonrpc.JSONRPCException;
import io.openliberty.mcp.internal.requests.McpOperationRequest;
import io.openliberty.mcp.internal.requests.RequestId;
import io.openliberty.mcp.internal.responses.McpErrorResponse;
import io.openliberty.mcp.internal.responses.McpResponse;
import io.openliberty.mcp.internal.responses.McpResultResponse;
import io.openliberty.mcp.internal.sessions.McpSession;
import io.openliberty.mcp.internal.sessions.McpSessionId;
import jakarta.json.bind.Jsonb;
import jakarta.servlet.AsyncContext;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Represents the current request and allows the response to be sent
 */
public class McpTransport {
    public static final String MCP_SESSION_ID_HEADER = "Mcp-Session-Id";
    private static final TraceComponent tc = Tr.register(McpTransport.class);
    private HttpServletRequest req;
    private HttpServletResponse res;
    private Jsonb jsonb;
    private McpOperationRequest mcpRequest;
    private PrintWriter writer;
    private final long asyncTimeoutMs;
    private String appName;
    private RequestId requestId;
    private McpProtocolVersion protocolVersion;
    private final Object streamLock = new Object();
    private boolean eventStreamOpen = false;
    private volatile boolean clientDisconnected = false;
    private volatile long lastWriteNanos = System.nanoTime();

    public McpTransport(HttpServletRequest req, HttpServletResponse res, Jsonb jsonb, long asyncTimeoutMs) throws IOException {
        this.req = req;
        this.res = res;
        this.jsonb = jsonb;
        this.asyncTimeoutMs = asyncTimeoutMs;
        req.setCharacterEncoding(StandardCharsets.UTF_8.name());
        res.setCharacterEncoding(StandardCharsets.UTF_8.name());
        writer = res.getWriter(); // Writer must be acquired after setting response character encoding
        appName = extractAppName();
    }

    public McpOperationRequest getMcpOperationRequest() {
        return this.mcpRequest;
    }

    public void setMcpOperationRequest(McpOperationRequest request) {
        this.mcpRequest = request;
    }

    /*
     * Sets an HTTP header in the response.
     * <p>
     * Intended only for sending the Session ID header with initialize response
     */
    void setResponseHeader(String name, @Sensitive String value) {
        res.setHeader(name, value);
    }

    /**
     * Returns the current session associated with this transport, or null if no valid session was provided.
     *
     * @return the {@link McpSession} for this transport, or null if not available
     */
    public McpSession getSession() {
        if (mcpRequest != null) {
            return mcpRequest.session();
        } else {
            return null;
        }
    }

    /*
     * Returns whether the current request has been successfully authenticated.
     */
    public boolean isAuthenticated() {
        return req.getUserPrincipal() != null;
    }

    /**
     * Returns the session ID associated with this transport.
     * This is the raw ID value provided by the client in the {@code Mcp-Session-Id} header,
     * or assigned by the server during initialization.
     *
     * @return the session ID string, or {@code null} if none is available
     */
    @Trivial
    public McpSessionId getSessionId() {
        if (mcpRequest != null && mcpRequest.session() != null) {
            return mcpRequest.session().getSessionId();
        } else {
            return null;
        }
    }

    /**
     * Sends the MCP Server's response with the results for the client's request
     *
     * @param result the result field to include in the MCP Server response
     * @throws IOException
     */
    public void sendResponse(Object result) {
        McpResponse mcpResponse = new McpResultResponse(mcpRequest.id(), result);
        writeResponse(mcpResponse);
    }

    /**
     * Writes a JSON-RPC response. If the response is being sent as an event stream it is written as one event,
     * otherwise it is written as the plain JSON body of the response.
     * <p>
     * Nothing is written if the client has closed the response stream, because the specification requires that
     * no further messages are sent for a request which has been cancelled in this way.
     */
    private void writeResponse(McpResponse mcpResponse) {
        synchronized (streamLock) {
            if (clientDisconnected) {
                return;
            }
            if (eventStreamOpen) {
                writeEvent(jsonb.toJson(mcpResponse));
            } else {
                res.setContentType("application/json");
                jsonb.toJson(mcpResponse, writer);
            }
        }
    }

    /**
     * Writes one Server-Sent Event with the given data, and flushes it so the client receives it immediately.
     * The caller must hold {@code streamLock}.
     */
    private void writeEvent(String data) {
        writer.write("data: " + data + "\n\n");
        writer.flush();
        lastWriteNanos = System.nanoTime();
    }

    /**
     * Returns the {@link System#nanoTime()} at which something was last written to the client on the event stream,
     * either an event or a probe. Used to avoid sending a probe when the client has just been sent something, which
     * has already shown whether the client is still listening.
     */
    public long lastWriteNanos() {
        return lastWriteNanos;
    }

    /**
     * Returns whether the client has been found to have closed the response stream, in which case the request is
     * cancelled and nothing more will be sent.
     */
    public boolean isClientDisconnected() {
        return clientDisconnected;
    }

    /**
     * Switches the response to a Server-Sent Events stream, if it is not one already. After this, responses are sent
     * as events instead of as the plain JSON body. The HTTP status and headers are committed by this call, so it must
     * only be called when the status is already known to be 200.
     */
    public void openEventStream() {
        synchronized (streamLock) {
            if (eventStreamOpen || clientDisconnected) {
                return;
            }
            res.setContentType("text/event-stream");
            res.setHeader("Cache-Control", "no-cache");
            // Stops reverse proxies such as nginx from buffering events, as recommended by the specification
            res.setHeader("X-Accel-Buffering", "no");
            // Flushing the writer commits the status and headers, so the client sees the stream open immediately
            writer.flush();
            eventStreamOpen = true;
        }
    }

    /**
     * Finds out whether the client is still listening for the response, by sending an SSE comment and checking
     * whether the write succeeded. The stream is opened first if it is not already open.
     * <p>
     * HTTP does not tell the server when a client stops listening, so a write which fails is the only signal. A
     * write shortly after the client closes the stream may still appear to succeed, so a closed stream may only be
     * found by a later call.
     *
     * @return {@code false} if the client has closed the response stream, otherwise {@code true}
     */
    public boolean probeClient() {
        synchronized (streamLock) {
            if (clientDisconnected) {
                return false;
            }
            openEventStream();
            // PrintWriter swallows IOExceptions, so checkError() is how a failed write is detected. It also flushes.
            writer.write(":\n\n");
            lastWriteNanos = System.nanoTime();
            if (writer.checkError()) {
                clientDisconnected = true;
                if (TraceComponent.isAnyTracingEnabled() && tc.isEventEnabled()) {
                    Tr.event(tc, "Client closed the response stream, the request will be cancelled");
                }
                return false;
            }
            return true;
        }
    }

    /**
     * Sends a 202 response for requests that don't expect anything to be sent back
     *
     * E.g. when a MCP client sends a notification, it'a not expecting anything back in the response
     */
    public void sendEmptyResponse() {
        res.setStatus(HttpServletResponse.SC_ACCEPTED);
    }

    /**
     * sends custom error message response back to client depending on the error with 500 HTTPS error code
     *
     * @param e the exception that was caught
     * @throws IOException
     */
    public void sendError(Throwable e) throws IOException {
        String exceptionMessage = Tr.formatMessage(tc, "unexpected.server.error", new Object[] { req.getMethod(), req.getRequestURI(), req.getQueryString() });
        Tr.error(tc, "CWMCM0015E.unexpected.server.error.exception", req.getMethod(), req.getRequestURI(), req.getQueryString(), e.getMessage());
        synchronized (streamLock) {
            if (eventStreamOpen) {
                // The HTTP status has already been sent, so the error can only be reported inside the stream
                writeResponse(new McpErrorResponse(requestId, new McpErrorResponse.Error(JSONRPCErrorCode.INTERNAL_ERROR.getCode(), exceptionMessage, null)));
                return;
            }
        }
        res.sendError(HttpServletResponse.SC_INTERNAL_SERVER_ERROR, exceptionMessage);
    }

    /**
     * sends custom error message response back to client depending on the error with 403 HTTPS error code
     *
     * @param e the exception that was caught
     * @throws IOException
     */
    public void sendAuthError(Throwable e) throws IOException {
        Tr.audit(tc, "CWMCM0033A.forbidden.error", req.getMethod(), req.getRequestURI(), req.getQueryString(), e.getMessage());
        res.sendError(HttpServletResponse.SC_FORBIDDEN, e.getMessage());
    }

    /**
     * This method is responsible for sending a JSON-RPC error response.
     * It takes a JSONRPCException as an argument and constructs an McpErrorResponse object.
     * This error response is then serialised to JSON and written to the provided writer.
     * <p>
     * Per the JSON-RPC 2.0 specification, notifications (requests with no id) must not be
     * responded to, including with error responses. If the current request is a notification,
     * no JSON-RPC error body is sent and the response is an empty 202 Accepted.
     * <p>
     * If the exception is an {@link HttpAwareJSONRPCException}, the message is being rejected at the HTTP level
     * and the response is sent with the exception's status and the JSON-RPC error body. For example a header
     * mismatch means the server cannot accept the message, so the MCP Streamable HTTP specification requires it
     * to be rejected with HTTP 400. When that message is a notification, the specification allows the body to be
     * a JSON-RPC error response which has no id.
     *
     * @param e The JSONRPCException to be included in the error response.
     */
    public void sendJsonRpcException(JSONRPCException e) {
        if (e instanceof HttpAwareJSONRPCException h) {
            res.setStatus(h.getStatusCode());
            writeJsonRpcErrorResponse(e);
        } else if (requestId != null) {
            writeJsonRpcErrorResponse(e);
        } else {
            // JSON-RPC notifications must not receive a response
            if (TraceComponent.isAnyTracingEnabled() && tc.isEventEnabled()) {
                Tr.event(tc, "Ignoring JSONRPCException for notification (no id): " + e.getMessage(), e);
            }
            sendEmptyResponse();
        }
    }

    private void writeJsonRpcErrorResponse(JSONRPCException e) {
        writeResponse(new McpErrorResponse(requestId, e));
    }

    /**
     * Sends a response back to client when an HTTP exception occurs
     *
     * @param e The HttpResponseException to be included in the error response.
     * @throws IOException
     */
    public void sendHttpException(HttpResponseException e) throws IOException {
        synchronized (streamLock) {
            if (eventStreamOpen) {
                // The HTTP status has already been sent, so the error can only be reported inside the stream
                writeResponse(new McpErrorResponse(requestId, new McpErrorResponse.Error(JSONRPCErrorCode.INTERNAL_ERROR.getCode(), e.getMessage(), null)));
                return;
            }
        }
        res.setStatus(e.getStatusCode());
        if (e.getHeaders() != null)
            e.getHeaders().forEach((key, val) -> res.setHeader(key, val));
        if (e.getMessage() != null) {
            res.setContentType("text/plain");
            writer.write(e.getMessage());
        }
    }

    public String getRequestIpAddress() {
        String ipAddress = req.getRemoteAddr();
        String proxyAddress = req.getHeader("X-Forwarded-For");
        if (proxyAddress != null && !proxyAddress.equals(ipAddress)) {
            Tr.error(tc, "CWMCM0021E.unknown.proxy.address");
            throw new HttpResponseException(HttpServletResponse.SC_FORBIDDEN, "");
        }
        return ipAddress;
    }

    public McpProtocolVersion getProtocolVersion() {
        return protocolVersion;
    }

    public void setProtocolVersion(McpProtocolVersion protocolVersion) {
        this.protocolVersion = protocolVersion;
    }

    public void setRequestId(RequestId requestId) {
        this.requestId = requestId;
    }

    public <T> CompletionStage<T> sendResultAsync(CompletionStage<T> stage) {
        AsyncContext asyncContext = req.startAsync();
        asyncContext.setTimeout(asyncTimeoutMs);
        return stage.handle((result, throwable) -> {
            try {
                if (throwable == null) {
                    sendResponse(result);

                } else {
                    Throwable cause = throwable instanceof java.util.concurrent.CompletionException ? throwable.getCause() : throwable;
                    if (cause instanceof JSONRPCException jsonRpcEx) {
                        sendJsonRpcException(jsonRpcEx);
                    } else if (cause instanceof HttpResponseException httpEx) {
                        sendHttpException(httpEx);
                    } else {
                        sendError(throwable);
                    }
                }
            } catch (Exception e) {
                Tr.error(tc, "CWMCM0016E.error.sending.response.exception", e);
                sendResponse(ToolResponse.ofError(Tr.formatMessage(tc, "internal.server.error")));
            } finally {
                asyncContext.complete();
            }
            return result;
        });
    }

    /**
     * Check if user is in role
     */
    public boolean isUserInRole(String role) {
        return req.isUserInRole(role);
    }

    /**
     * Check if user has any of the roles in the List
     */
    public boolean isUserInRole(List<String> roleList) {
        for (String role : roleList) {
            if (isUserInRole(role)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Extracts the application name from the component metadata.
     * This is used to track which application's MBeans should be cleaned up on unload.
     *
     * @return the application name, or "unknown-app" if it cannot be determined
     */
    private String extractAppName() {
        ComponentMetaData componentMetaData = ComponentMetaDataAccessorImpl.getComponentMetaDataAccessor().getComponentMetaData();
        if (componentMetaData != null) {
            String appName = componentMetaData.getJ2EEName().getApplication();
            if (appName != null && !appName.isEmpty()) {
                return appName;
            }
        }
        return "unknown-app";
    }

    /**
     * Returns the application name associated with this transport.
     *
     * @return the application name
     */
    public String getAppName() {
        return appName;
    }

    /**
     *
     * @return the user principle injected after authorisation (can be null if authorisation failed)
     */
    public Principal getUser() {
        return req.getUserPrincipal();
    }

    /**
     * @return the req
     */
    public HttpServletRequest getReq() {
        return req;
    }

    /** {@inheritDoc} */
    @Override
    public String toString() {
        return "McpTransport@" + Integer.toHexString(System.identityHashCode(this))
               + "[requestId=" + requestId
               + ", sessionId=" + getSessionId()
               + ", appName=" + appName + "]";
    }

}
