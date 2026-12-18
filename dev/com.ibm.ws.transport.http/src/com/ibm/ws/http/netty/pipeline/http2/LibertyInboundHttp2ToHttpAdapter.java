/*******************************************************************************
 * Copyright (c) 2023, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.netty.pipeline.http2;

import com.ibm.ws.http.channel.internal.h2spool.H2BodySpool;
import com.ibm.ws.http.channel.internal.h2spool.H2CompletedSpoolRequest;
import com.ibm.ws.http.channel.internal.h2spool.H2SealedBody;
import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources;
import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources.IngressGrant;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;


import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.ffdc.annotation.FFDCIgnore;
import com.ibm.ws.http.channel.internal.HttpChannelConfig;
import com.ibm.ws.http.channel.internal.HttpMessages;
import com.ibm.ws.http.dispatcher.internal.HttpDispatcher;
import com.ibm.ws.http.netty.message.BodyQueue;
import com.ibm.ws.http2.GrpcServletServices;
import com.ibm.wsspi.http.channel.values.HttpHeaderKeys;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http.DefaultHttpHeaders;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.DefaultHttpResponse;
import io.netty.handler.codec.http.FullHttpMessage;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http2.Http2Connection;
import io.netty.handler.codec.http2.Http2ConnectionHandler;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2Headers;
import io.netty.handler.codec.http2.Http2LocalFlowController;
import io.netty.handler.codec.http2.Http2Stream;
import io.netty.handler.codec.http2.HttpConversionUtil;
import io.netty.handler.codec.http2.InboundHttp2ToHttpAdapter;

/**
 * An extension of {@link InboundHttp2ToHttpAdapter} for Liberty specific functionality.
 * Specifically the {@link processHeadersBegin()} for necessary header verification to
 * launch stream errors handled further in the pipeline to match the same behavior as
 * before.
 */
public class LibertyInboundHttp2ToHttpAdapter extends InboundHttp2ToHttpAdapter implements ResetFrameTracker {
    private static final TraceComponent tc = Tr.register(LibertyInboundHttp2ToHttpAdapter.class, HttpMessages.HTTP_TRACE_NAME, HttpMessages.HTTP_BUNDLE);
    // Only a small ordinary body may use Netty's FullHttpMessage when the spool owner is unavailable.
    private static final int DEGRADED_ORDINARY_MAX_BYTES = 64 * 1024;
    // Preserve stream WINDOW_UPDATE before END_STREAM without letting disk-backed bodies run ahead of the writer.
    private static final int ORDINARY_EARLY_CREDIT_MAX_BYTES = 64 * 1024;
    private static final int MIN_DEFERRED_STREAM_BYTES = 256 * 1024;
    private static final int MIN_DEFERRED_CONNECTION_BYTES = 4 * 1024 * 1024;
    private static final int MAX_DEFERRED_STREAM_FRAMES = 64;
    private static final int MAX_DEFERRED_CONNECTION_FRAMES = 1024;

    private final Channel channel;
    private final HttpChannelConfig httpConfig;
    private final int maxResetFrames;
    private final int resetFrameWindow;
    private final long maxRequestContentLength;
    private final long maxOrdinaryRequestLength;
    private final Http2Connection.PropertyKey streamingKey;
    private final Http2Connection.PropertyKey ordinaryKey;
    private final Http2Connection.PropertyKey closedSpoolBypassKey;
    private final H2SpoolResources.ConnectionScope ordinaryResources;
    private final int maxDataFrameBytes;
    private final int ordinaryPendingBytes;
    private final int maxDeferredStreamBytes;
    private final int maxDeferredConnectionBytes;
    private final ArrayDeque<OrdinaryState> deferredOrdinary = new ArrayDeque<>(); // event-loop only
    private int deferredConnectionBytes;
    private int deferredConnectionFrames;
    private IngressGrant activeFrameGrant; // event-loop only; one stock-reader call
    private Http2Exception activeFrameAdmissionFailure;
    private boolean activeFrameDeferred;
    private boolean replayingDeferred;
    private Runnable ingressWake;
    private boolean ingressAdmissionRequired;
    
    private volatile long startResetTime = System.nanoTime();
    private volatile int resetFrameCount = 0; //tracks both inbound and outbound resets

    private AtomicBoolean goAwayReceived = new AtomicBoolean(false);

    static final Http2Exception RST_FRAME_RATE_EXCEEDED = new Http2Exception(Http2Error.ENHANCE_YOUR_CALM,
            "too many reset frames processed");


    LibertyInboundHttp2ToHttpAdapter(Http2Connection connection, int maxContentLength, boolean validateHttpHeaders, boolean propagateSettings, Channel channel, HttpChannelConfig httpConfig) {
        this(connection, (long) maxContentLength, validateHttpHeaders, propagateSettings, channel, httpConfig, null);
    }

    LibertyInboundHttp2ToHttpAdapter(Http2Connection connection, int maxContentLength, boolean validateHttpHeaders,
                                               boolean propagateSettings, Channel channel, HttpChannelConfig httpConfig,
                                               H2SpoolResources.ConnectionScope ordinaryResources) {
        this(connection, (long) maxContentLength, validateHttpHeaders, propagateSettings, channel, httpConfig, ordinaryResources);
    }

    protected LibertyInboundHttp2ToHttpAdapter(Http2Connection connection, long maxContentLength, boolean validateHttpHeaders,
                                               boolean propagateSettings, Channel channel, HttpChannelConfig httpConfig) {
        this(connection, maxContentLength, validateHttpHeaders, propagateSettings, channel, httpConfig, null);
    }

    LibertyInboundHttp2ToHttpAdapter(Http2Connection connection, long maxContentLength, boolean validateHttpHeaders,
                                               boolean propagateSettings, Channel channel, HttpChannelConfig httpConfig,
                                               H2SpoolResources.ConnectionScope ordinaryResources) {
        super(connection, nettyFullMessageLimit(maxContentLength), validateHttpHeaders, propagateSettings);
        this.channel = channel;
        this.httpConfig = httpConfig;
        this.maxResetFrames = httpConfig.getH2MaxResetFrames();
        this.resetFrameWindow = httpConfig.getH2ResetFramesWindow();
        this.maxRequestContentLength = maxContentLength;
        this.maxOrdinaryRequestLength = maxContentLength < 0 ? httpConfig.getH2MaxOrdinaryRequestBytes()
                        : Math.min(maxContentLength, httpConfig.getH2MaxOrdinaryRequestBytes());
        this.streamingKey = connection.newKey();
        this.ordinaryKey = connection.newKey();
        this.closedSpoolBypassKey = connection.newKey();
        this.ordinaryResources = ordinaryResources;
        this.maxDataFrameBytes = httpConfig.getH2MaxFrameSize();
        // The spool reserves complete 16 KiB arrays. A maximum-sized DATA
        // frame must fit even when its final array is only partly used.
        this.ordinaryPendingBytes = Math.max(256 * 1024,
                        ((maxDataFrameBytes + 16 * 1024 - 1) / (16 * 1024)) * (16 * 1024));
        this.maxDeferredStreamBytes = Math.max(MIN_DEFERRED_STREAM_BYTES, maxDataFrameBytes);
        this.maxDeferredConnectionBytes = Math.max(MIN_DEFERRED_CONNECTION_BYTES, maxDataFrameBytes);
    }

    /**
     * Netty's inherited FullHttpMessage aggregator accepts only an {@code int}.
     * A negative (unlimited) limit or one above {@link Integer#MAX_VALUE} maps
     * to that maximum only for the in-memory path. Ordinary spooled bodies and
     * registered gRPC retain the configured request limit and use {@code long}
     * byte counts. This is separate from the shared spool storage budget.
     */
    private static int nettyFullMessageLimit(long limit) {
        return limit < 0 || limit > Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) limit;
    }

    void requireIngressAdmission() {
        ingressAdmissionRequired = true;
    }

    boolean isOrdinary(int streamId) {
        Http2Stream stream = connection.stream(streamId);
        OrdinaryState ordinary = stream == null ? null : stream.getProperty(ordinaryKey);
        return ordinary != null && !ordinary.endReceived;
    }

    boolean hasDeferred(int streamId) {
        Http2Stream stream = connection.stream(streamId);
        OrdinaryState ordinary = stream == null ? null : stream.getProperty(ordinaryKey);
        return ordinary != null && !ordinary.deferred.isEmpty();
    }

    IngressGrant acquireOrQueue(int streamId, int payloadLength, Runnable wake) throws Http2Exception {
        Http2Stream stream = connection.stream(streamId);
        OrdinaryState ordinary = stream == null ? null : stream.getProperty(ordinaryKey);
        if (ordinary == null) {
            throw new IllegalStateException("HTTP/2 ordinary ingress ownership changed");
        }
        ingressWake = wake;
        try {
            return ordinary.spool.tryIngressGrant(payloadLength, wake);
        } catch (IllegalStateException failure) {
            throw Http2Exception.streamError(streamId, Http2Error.INTERNAL_ERROR, failure,
                            "HTTP/2 body spool failed for stream id %d", streamId);
        }
    }

    void enterFrame(IngressGrant grant, Http2Exception admissionFailure, boolean deferred) {
        if (activeFrameGrant != null || activeFrameAdmissionFailure != null || activeFrameDeferred) {
            throw new IllegalStateException("Nested HTTP/2 ingress grant");
        }
        activeFrameGrant = grant;
        activeFrameAdmissionFailure = admissionFailure;
        activeFrameDeferred = deferred;
    }

    void exitFrame(IngressGrant grant, Http2Exception admissionFailure, boolean deferred) {
        if (activeFrameGrant != grant || activeFrameAdmissionFailure != admissionFailure || activeFrameDeferred != deferred) {
            throw new IllegalStateException("HTTP/2 ingress grant changed during frame decode");
        }
        activeFrameGrant = null;
        activeFrameAdmissionFailure = null;
        activeFrameDeferred = false;
    }

    void cancelWait() {
        Runnable wake = ingressWake;
        ingressWake = null;
        if (ordinaryResources != null && wake != null) {
            ordinaryResources.removeIngressWaiter(wake);
        }
    }

    void cancelWaitIfIdle() {
        if (deferredOrdinary.isEmpty()) {
            cancelWait();
        }
    }

    /** Retry one DATA frame per waiting stream, leaving other streams eligible on this connection. */
    void drainDeferred() {
        boolean progressed;
        do {
            progressed = false;
            int waiting = deferredOrdinary.size();
            for (int i = 0; i < waiting; i++) {
                OrdinaryState ordinary = deferredOrdinary.removeFirst();
                if (ordinary.aborted || ordinary.deferred.isEmpty()) {
                    clearDeferred(ordinary);
                    continue;
                }
                DeferredData pending = ordinary.deferred.peekFirst();
                IngressGrant grant = null;
                boolean removed = false;
                try {
                    if (pending.length > 0) {
                        grant = acquireOrQueue(ordinary.stream.id(), pending.length, ingressWake);
                        if (grant == null) {
                            deferredOrdinary.addLast(ordinary);
                            continue;
                        }
                    }
                    ordinary.deferred.removeFirst();
                    ordinary.deferredBytes -= pending.length;
                    deferredConnectionBytes -= pending.length;
                    deferredConnectionFrames--;
                    removed = true;
                    ordinaryResources.releaseDeferred(pending.length);

                    replayingDeferred = true;
                    enterFrame(grant, null, false);
                    try {
                        int credit = onOrdinaryData(pending.ctx, ordinary.stream, ordinary,
                                        pending.data == null ? Unpooled.EMPTY_BUFFER : pending.data, 0, pending.endOfStream);
                        if (credit > 0 && connection.local().flowController().consumeBytes(ordinary.stream, credit)) {
                            pending.ctx.flush();
                        }
                    } finally {
                        exitFrame(grant, null, false);
                        replayingDeferred = false;
                    }
                    progressed = true;
                    if (!ordinary.deferred.isEmpty()) {
                        deferredOrdinary.addLast(ordinary);
                    } else if (ordinary.deferredTrailerEnd) {
                        ordinary.deferredTrailerEnd = false;
                        finishOrdinary(pending.ctx, ordinary.stream, ordinary);
                    }
                } catch (Http2Exception failure) {
                    resetDeferredStream(pending.ctx, ordinary, failure.error().code(), failure);
                } catch (RuntimeException failure) {
                    resetDeferredStream(pending.ctx, ordinary, Http2Error.INTERNAL_ERROR.code(), failure);
                } finally {
                    if (removed && pending.data != null) {
                        pending.data.release();
                    }
                    if (grant != null) {
                        grant.close();
                    }
                }
            }
        } while (progressed && !deferredOrdinary.isEmpty());
        cancelWaitIfIdle();
    }

    void closeDeferred() {
        while (!deferredOrdinary.isEmpty()) {
            OrdinaryState ordinary = deferredOrdinary.peekFirst();
            abortOrdinary(ordinary.stream, ordinary, new IllegalStateException("HTTP/2 connection closed"));
        }
    }

    private void resetDeferredStream(ChannelHandlerContext ctx, OrdinaryState ordinary,
                                     long errorCode, Throwable failure) {
        abortOrdinary(ordinary.stream, ordinary, failure);
        Http2ConnectionHandler handler = ctx.pipeline().get(Http2ConnectionHandler.class);
        if (handler != null && ctx.channel().isActive()) {
            handler.resetStream(ctx, ordinary.stream.id(), errorCode, ctx.newPromise())
                            .addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
            ctx.flush();
        }
    }

    private void clearDeferred(OrdinaryState ordinary) {
        deferredOrdinary.remove(ordinary);
        DeferredData pending;
        while ((pending = ordinary.deferred.pollFirst()) != null) {
            deferredConnectionBytes -= pending.length;
            deferredConnectionFrames--;
            ordinaryResources.releaseDeferred(pending.length);
            if (pending.data != null) {
                pending.data.release();
            }
        }
        ordinary.deferredBytes = 0;
        ordinary.deferredTrailerEnd = false;
        cancelWaitIfIdle();
    }

    @Override
    public int onDataRead(ChannelHandlerContext ctx, int streamId, ByteBuf data, int padding, boolean endOfStream) throws Http2Exception {
        Http2Stream stream = connection.stream(streamId);
        OrdinaryState ordinary = stream == null ? null : stream.getProperty(ordinaryKey);
        if (ordinary != null) {
            return onOrdinaryData(ctx, stream, ordinary, data, padding, endOfStream);
        }
        StreamingState state = stream == null ? null : stream.getProperty(streamingKey);
        FullHttpMessage message = null;
        if (state == null) {
            message = stream == null ? null : getMessage(stream);
            if (message == null) {
                return super.onDataRead(ctx, streamId, data, padding, endOfStream);
            }
            if (!isRegisteredGrpc((HttpRequest) message)) {
                int length = data.readableBytes();
                if (message.content().readableBytes() > maxOrdinaryRequestLength - length) {
                    rejectOrdinaryLimit(streamId, maxOrdinaryRequestLength);
                }
                boolean closedSpoolBypass = stream.getProperty(closedSpoolBypassKey) != null;
                if ((ordinaryResources == null || closedSpoolBypass)
                                && (maxRequestContentLength < 0 || maxRequestContentLength > Integer.MAX_VALUE)) {
                    checkDegradedBodyLimit(message, data, streamId);
                }
                if (closedSpoolBypass) {
                    return super.onDataRead(ctx, streamId, data, padding, endOfStream);
                }
                if (ordinaryResources == null || (maxRequestContentLength >= 0 && maxRequestContentLength <= Integer.MAX_VALUE)) {
                    return super.onDataRead(ctx, streamId, data, padding, endOfStream);
                }
                ordinary = beginOrdinaryStream(ctx, stream, message);
                if (ordinary == null) {
                    // The closed owner did not take the inherited message or this DATA frame.
                    checkDegradedBodyLimit(message, data, streamId);
                    return super.onDataRead(ctx, streamId, data, padding, endOfStream);
                }
                return onOrdinaryData(ctx, stream, ordinary, data, padding, endOfStream);
            }
        }

        int length = data.readableBytes();
        long bytes = state == null ? 0 : state.bytes;
        if (bytes > Long.MAX_VALUE - length
                        || (maxRequestContentLength >= 0 && bytes > maxRequestContentLength - length)) {
            throw Http2Exception.streamError(streamId, Http2Error.ENHANCE_YOUR_CALM,
                            "Content length exceeded max of %d for stream id %d",
                            maxRequestContentLength >= 0 ? maxRequestContentLength : Long.MAX_VALUE, streamId);
        }

        if (state == null) {
            state = new StreamingState(ctx, stream);
            stream.setProperty(streamingKey, state);
            removeMessage(stream, false);
            try {
                ctx.fireChannelRead(new H2InboundRequest(streamId, (HttpRequest) message));
            } finally {
                message.release();
            }
        }

        state.bytes += length;
        StreamingDataCredit credit = length == 0 ? null : new StreamingDataCredit(state, length);
        try {
            ctx.fireChannelRead(new H2InboundContent(streamId, data.retainedDuplicate(), endOfStream, null,
                            credit));
        } catch (RuntimeException | Error failure) {
            // The decoder consumes outstanding frame credit when onDataRead throws.
            if (credit != null) {
                credit.cancel();
            }
            throw failure;
        }
        return padding;
    }

    private static void checkDegradedBodyLimit(FullHttpMessage message, ByteBuf data, int streamId) throws Http2Exception {
        if (data.readableBytes() > DEGRADED_ORDINARY_MAX_BYTES
                        || message.content().readableBytes() > DEGRADED_ORDINARY_MAX_BYTES - data.readableBytes()) {
            throw Http2Exception.streamError(streamId, Http2Error.ENHANCE_YOUR_CALM,
                            "HTTP/2 long-body spool unavailable for stream id %d", streamId);
        }
    }

    private OrdinaryState beginOrdinaryStream(ChannelHandlerContext ctx, Http2Stream stream,
                                              FullHttpMessage message) throws Http2Exception {
        int streamId = stream.id();
        boolean storedMessage = getMessage(stream) == message;
        boolean preserveStoredMessage = false;
        H2BodySpool spool = null;
        try {
            long declaredLength = declaredContentLength(message.headers(), streamId);
            if (declaredLength > maxOrdinaryRequestLength) {
                rejectOrdinaryLimit(streamId, maxOrdinaryRequestLength);
            }
            HttpRequest headers = new DefaultHttpRequest(message.protocolVersion(), ((HttpRequest) message).method(),
                            ((HttpRequest) message).uri(), message.headers().copy());
            OrdinaryState ordinary = new OrdinaryState(stream, headers, declaredLength);
            spool = ordinaryResources.tryOpenStream(maxOrdinaryRequestLength,
                            ordinaryPendingBytes, maxDataFrameBytes,
                            (settledBytes, failure) -> onOrdinaryChunkSettled(ctx, stream, ordinary, settledBytes, failure));
            if (spool == null) {
                if (declaredLength > DEGRADED_ORDINARY_MAX_BYTES) {
                    throw Http2Exception.streamError(streamId, Http2Error.ENHANCE_YOUR_CALM,
                                    "HTTP/2 long-body spool unavailable for stream id %d", streamId);
                }
                stream.setProperty(closedSpoolBypassKey, Boolean.TRUE);
                preserveStoredMessage = storedMessage;
                return null;
            }
            ordinary.spool = spool;
            if (ordinary.aborted) {
                throw Http2Exception.streamError(streamId, Http2Error.INTERNAL_ERROR,
                                "HTTP/2 body spool closed before stream admission for stream id %d", streamId);
            }
            stream.setProperty(ordinaryKey, ordinary);
            return ordinary;
        } catch (H2SpoolResources.CapacityException failure) {
            throw Http2Exception.streamError(streamId, Http2Error.ENHANCE_YOUR_CALM,
                            "HTTP/2 body spool capacity exceeded for stream id %d", streamId);
        } catch (Http2Exception | RuntimeException | Error failure) {
            if (spool != null) {
                spool.abort(failure);
            }
            throw failure;
        } finally {
            if (storedMessage && !preserveStoredMessage) {
                removeMessage(stream, false);
            }
            if (!preserveStoredMessage) {
                message.release();
            }
        }
    }

    @FFDCIgnore(H2BodySpool.CapacityException.class)
    private int onOrdinaryData(ChannelHandlerContext ctx, Http2Stream stream, OrdinaryState ordinary,
                               ByteBuf data, int padding, boolean endOfStream) throws Http2Exception {
        int streamId = stream.id();
        if (activeFrameAdmissionFailure != null) {
            abortOrdinary(stream, ordinary, activeFrameAdmissionFailure);
            throw activeFrameAdmissionFailure;
        }
        if (ordinary.endReceived) {
            throw Http2Exception.streamError(streamId, Http2Error.PROTOCOL_ERROR,
                            "DATA received after HTTP/2 request END_STREAM");
        }
        int length = data.readableBytes();
        long accepted = ordinary.spool.acceptedBytes();
        long bytes = accepted + ordinary.deferredBytes;
        if (accepted > Long.MAX_VALUE - ordinary.deferredBytes
                        || bytes > Long.MAX_VALUE - length
                        || bytes > maxOrdinaryRequestLength - length) {
            abortOrdinary(stream, ordinary, new IllegalStateException("HTTP/2 body limit exceeded"));
            rejectOrdinaryLimit(streamId, maxOrdinaryRequestLength);
        }

        if (!replayingDeferred && (activeFrameDeferred || !ordinary.deferred.isEmpty())) {
            return deferOrdinaryData(ctx, stream, ordinary, data, padding, endOfStream);
        }

        int earlyCredit = endOfStream ? 0 : Math.min(length, ORDINARY_EARLY_CREDIT_MAX_BYTES - ordinary.earlyCreditGranted);
        try {
            // The settlement worker may release credit as soon as offer schedules it. Publish
            // its early credit before the callback can account for that chunk.
            synchronized (ordinary) {
                if (ingressAdmissionRequired && length != 0 && activeFrameGrant == null) {
                    throw new IllegalStateException("Missing HTTP/2 ordinary DATA ingress grant");
                }
                ordinary.spool.offer(data, activeFrameGrant);
                ordinary.earlyCreditGranted += earlyCredit;
                ordinary.earlyCreditUnsettled += earlyCredit;
            }
        } catch (H2BodySpool.CapacityException failure) {
            abortOrdinary(stream, ordinary, failure);
            throw Http2Exception.streamError(streamId, Http2Error.ENHANCE_YOUR_CALM,
                            "HTTP/2 body memory capacity exceeded for stream id %d", streamId);
        } catch (RuntimeException failure) {
            abortOrdinary(stream, ordinary, failure);
            throw Http2Exception.streamError(streamId, Http2Error.INTERNAL_ERROR, failure,
                            "HTTP/2 body spool failed for stream id %d", streamId);
        } catch (Error failure) {
            abortOrdinary(stream, ordinary, failure);
            throw failure;
        }
        if (endOfStream) {
            try {
                finishOrdinary(ctx, stream, ordinary);
            } catch (Http2Exception failure) {
                abortOrdinary(stream, ordinary, failure);
                throw failure;
            }
        }
        return padding + earlyCredit;
    }

    private int deferOrdinaryData(ChannelHandlerContext ctx, Http2Stream stream, OrdinaryState ordinary,
                                  ByteBuf data, int padding, boolean endOfStream) throws Http2Exception {
        int length = data.readableBytes();
        if (length == 0 && !endOfStream) {
            return padding;
        }
        if (length > maxDeferredStreamBytes - ordinary.deferredBytes
                        || length > maxDeferredConnectionBytes - deferredConnectionBytes
                        || ordinary.deferred.size() >= MAX_DEFERRED_STREAM_FRAMES
                        || deferredConnectionFrames >= MAX_DEFERRED_CONNECTION_FRAMES
                        || !ordinaryResources.tryReserveDeferred(length)) {
            abortOrdinary(stream, ordinary, new IllegalStateException("HTTP/2 deferred DATA capacity exceeded"));
            throw Http2Exception.streamError(stream.id(), Http2Error.ENHANCE_YOUR_CALM,
                            "HTTP/2 deferred DATA capacity exceeded for stream id %d", stream.id());
        }
        ByteBuf copy = null;
        boolean queued = false;
        try {
            if (length > 0) {
                copy = Unpooled.buffer(length, length);
                copy.writeBytes(data, data.readerIndex(), length);
            }
            if (ordinary.deferred.isEmpty()) {
                deferredOrdinary.addLast(ordinary);
            }
            ordinary.deferred.addLast(new DeferredData(ctx, copy, length, endOfStream));
            queued = true;
            ordinary.deferredBytes += length;
            deferredConnectionBytes += length;
            deferredConnectionFrames++;
            return padding; // Netty retains stream DATA credit until the body owner accepts it.
        } catch (RuntimeException failure) {
            if (!queued) {
                if (copy != null) {
                    copy.release();
                }
                ordinaryResources.releaseDeferred(length);
            }
            abortOrdinary(stream, ordinary, failure);
            throw Http2Exception.streamError(stream.id(), Http2Error.INTERNAL_ERROR, failure,
                            "HTTP/2 deferred DATA failed for stream id %d", stream.id());
        } catch (Error failure) {
            if (!queued) {
                if (copy != null) {
                    copy.release();
                }
                ordinaryResources.releaseDeferred(length);
            }
            abortOrdinary(stream, ordinary, failure);
            throw failure;
        }
    }

    private void onOrdinaryChunkSettled(ChannelHandlerContext ctx, Http2Stream stream,
                                        OrdinaryState ordinary, int bytes, Throwable failure) {
        boolean schedule;
        synchronized (ordinary) {
            if (ordinary.aborted) {
                return;
            }
            if (failure != null) {
                ordinary.chunkFailure = failure;
            } else if (ordinary.chunkFailure == null && bytes > 0) {
                int covered = Math.min(bytes, ordinary.earlyCreditUnsettled);
                ordinary.earlyCreditUnsettled -= covered;
                int deferred = bytes - covered;
                if (ordinary.pendingCredit > Long.MAX_VALUE - deferred) {
                    ordinary.chunkFailure = new IllegalStateException("HTTP/2 body credit overflow");
                } else {
                    ordinary.pendingCredit += deferred;
                }
            }
            schedule = !ordinary.creditDrainScheduled
                            && (ordinary.chunkFailure != null || ordinary.pendingCredit > 0);
            if (schedule) {
                ordinary.creditDrainScheduled = true;
            }
        }
        if (!schedule) {
            return;
        }
        try {
            ctx.executor().execute(() -> drainOrdinaryCredit(ctx, stream, ordinary));
        } catch (RuntimeException | Error rejected) {
            // The event loop has stopped; the connection can no longer send WINDOW_UPDATE.
            ordinary.aborted = true;
            try {
                H2BodySpool spool = ordinary.spool;
                if (spool != null) {
                    spool.abort(rejected);
                }
            } catch (RuntimeException | Error ignored) {
                // The connection scope retains the lease for off-loop cleanup retry.
            }
        }
    }

    private void drainOrdinaryCredit(ChannelHandlerContext ctx, Http2Stream stream, OrdinaryState ordinary) {
        // A callback can add credit while this task consumes the current batch.
        boolean hadWork;
        do {
            long bytes;
            Throwable failure;
            synchronized (ordinary) {
                failure = ordinary.chunkFailure;
                bytes = ordinary.pendingCredit;
                ordinary.pendingCredit = 0;
                hadWork = failure != null || bytes != 0;
                if (ordinary.aborted || !hadWork) {
                    ordinary.creditDrainScheduled = false;
                }
            }
            if (ordinary.aborted) {
                return;
            }
            if (failure != null) {
                reportOrdinaryFailureOnLoop(ctx, stream, ordinary, failure);
                return;
            }
            if (bytes > 0) {
                try {
                    Http2LocalFlowController flow = connection.local().flowController();
                    boolean flush = false;
                    while (bytes > 0 && !ordinary.aborted) {
                        int portion = (int) Math.min(bytes, Integer.MAX_VALUE);
                        flush |= flow.consumeBytes(stream, portion);
                        bytes -= portion;
                    }
                    if (flush) {
                        ctx.flush();
                    }
                } catch (Http2Exception creditFailure) {
                    reportOrdinaryFailureOnLoop(ctx, stream, ordinary, creditFailure);
                    ordinary.aborted = true;
                    ctx.fireExceptionCaught(creditFailure);
                    return;
                }
            }
        } while (hadWork);
    }

    private boolean captureOrdinaryTrailers(ChannelHandlerContext ctx, int streamId, Http2Headers headers,
                                            boolean endOfStream) throws Http2Exception {
        Http2Stream stream = connection.stream(streamId);
        OrdinaryState ordinary = stream == null ? null : stream.getProperty(ordinaryKey);
        if (ordinary == null) {
            return false;
        }
        for (Map.Entry<CharSequence, CharSequence> header : headers) {
            if (header.getKey().length() > 0 && header.getKey().charAt(0) == ':') {
                abortOrdinary(stream, ordinary, new IllegalArgumentException("Invalid trailing pseudo-header"));
                throw Http2Exception.streamError(streamId, Http2Error.PROTOCOL_ERROR, "Invalid trailing pseudo-header");
            }
        }
        if (ordinary.trailers == null) {
            ordinary.trailers = new DefaultHttpHeaders(false);
        }
        try {
            HttpConversionUtil.addHttp2ToHttpHeaders(streamId, headers, ordinary.trailers,
                            HttpVersion.HTTP_1_1, true, true);
        } catch (Http2Exception | RuntimeException | Error failure) {
            abortOrdinary(stream, ordinary, failure);
            throw failure;
        }
        if (endOfStream && !ordinary.deferred.isEmpty()) {
            ordinary.deferredTrailerEnd = true;
        } else if (endOfStream) {
            try {
                finishOrdinary(ctx, stream, ordinary);
            } catch (Http2Exception failure) {
                abortOrdinary(stream, ordinary, failure);
                throw failure;
            }
        }
        return true;
    }

    private void finishOrdinary(ChannelHandlerContext ctx, Http2Stream stream, OrdinaryState ordinary) throws Http2Exception {
        if (ordinary.endReceived) {
            throw Http2Exception.streamError(stream.id(), Http2Error.PROTOCOL_ERROR,
                            "Duplicate HTTP/2 request END_STREAM");
        }
        long actualLength = ordinary.spool.acceptedBytes();
        if (ordinary.declaredLength >= 0 && ordinary.declaredLength != actualLength) {
            throw Http2Exception.streamError(stream.id(), Http2Error.PROTOCOL_ERROR,
                            "HTTP/2 Content-Length %d does not match DATA length %d",
                            ordinary.declaredLength, actualLength);
        }
        ordinary.endReceived = true;
        ordinary.spool.seal().whenComplete((body, failure) -> {
            try {
                ctx.executor().execute(() -> {
                    if (failure != null) {
                        reportOrdinaryFailureOnLoop(ctx, stream, ordinary, failure);
                    } else {
                        publishOrdinary(ctx, stream, ordinary, body);
                    }
                });
            } catch (RejectedExecutionException rejected) {
                if (body != null) {
                    body.closeAsync();
                } else {
                    ordinary.aborted = true;
                    ordinary.spool.abort(rejected);
                }
            }
        });
    }

    private void publishOrdinary(ChannelHandlerContext ctx, Http2Stream stream, OrdinaryState ordinary,
                                 H2SealedBody body) {
        if (ordinary.aborted || !ctx.channel().isActive() || stream.getProperty(ordinaryKey) != ordinary) {
            body.closeAsync();
            return;
        }
        ChannelFuture continueWrite = ordinary.continueWrite;
        if (continueWrite != null) {
            if (!continueWrite.isDone()) {
                continueWrite.addListener(future -> {
                    try {
                        ctx.executor().execute(() -> publishOrdinary(ctx, stream, ordinary, body));
                    } catch (RejectedExecutionException rejected) {
                        ordinary.aborted = true;
                        body.closeAsync();
                    }
                });
                return;
            }
            if (!continueWrite.isSuccess()) {
                body.closeAsync();
                return;
            }
        }
        H2CompletedSpoolRequest request;
        try {
            if (body.length() != ordinary.spool.acceptedBytes()) {
                throw new IllegalStateException("HTTP/2 sealed body length does not match DATA length");
            }
            request = new H2CompletedSpoolRequest(stream.id(), ordinary.headers, body, ordinary.trailers);
        } catch (RuntimeException | Error failure) {
            body.closeAsync();
            reportOrdinaryFailureOnLoop(ctx, stream, ordinary, failure);
            return;
        }
        stream.removeProperty(ordinaryKey);
        ordinary.published = true;
        try {
            ctx.fireChannelRead(request);
        } catch (RuntimeException | Error failure) {
            request.closeAsync();
            ctx.fireExceptionCaught(failure);
        }
    }

    private void reportOrdinaryFailureOnLoop(ChannelHandlerContext ctx, Http2Stream stream,
                                             OrdinaryState ordinary, Throwable failure) {
        if (ordinary.aborted || ordinary.published) {
            return;
        }
        abortOrdinary(stream, ordinary, failure);
        Http2ConnectionHandler handler = ctx.pipeline().get(Http2ConnectionHandler.class);
        if (handler != null && ctx.channel().isActive()) {
            handler.resetStream(ctx, stream.id(), Http2Error.INTERNAL_ERROR.code(), ctx.newPromise())
                            .addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
            ctx.flush();
        }
    }

    private void abortOrdinary(Http2Stream stream, OrdinaryState ordinary, Throwable cause) {
        clearDeferred(ordinary);
        if (!ordinary.aborted && !ordinary.published) {
            ordinary.aborted = true;
            if (stream.getProperty(ordinaryKey) == ordinary) {
                stream.removeProperty(ordinaryKey);
            }
            ordinary.spool.abort(cause);
        }
    }

    private static long declaredContentLength(HttpHeaders headers, int streamId) throws Http2Exception {
        return declaredContentLength(headers.getAll(HttpHeaderNames.CONTENT_LENGTH), streamId);
    }

    private static long declaredContentLength(List<? extends CharSequence> values, int streamId) throws Http2Exception {
        if (values.isEmpty()) {
            return -1;
        }
        if (values.size() != 1) {
            throw Http2Exception.streamError(streamId, Http2Error.PROTOCOL_ERROR,
                            "Multiple HTTP/2 Content-Length values");
        }
        CharSequence text = values.get(0);
        if (text.length() == 0) {
            throw Http2Exception.streamError(streamId, Http2Error.PROTOCOL_ERROR,
                            "Invalid HTTP/2 Content-Length");
        }
        long value = 0;
        for (int i = 0; i < text.length(); i++) {
            char digit = text.charAt(i);
            if (digit < '0' || digit > '9' || value > (Long.MAX_VALUE - (digit - '0')) / 10) {
                throw Http2Exception.streamError(streamId, Http2Error.PROTOCOL_ERROR,
                                "Invalid HTTP/2 Content-Length");
            }
            value = value * 10 + digit - '0';
        }
        return value;
    }

    @Override
    public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int padding,
                              boolean endOfStream) throws Http2Exception {
        if (!captureOrdinaryTrailers(ctx, streamId, headers, endOfStream)
                        && !publishStreamingTrailers(ctx, streamId, headers, endOfStream)) {
            checkEmptyOrdinaryEnd(streamId, headers, endOfStream);
            super.onHeadersRead(ctx, streamId, headers, padding, endOfStream);
        }
    }

    @Override
    public void onHeadersRead(ChannelHandlerContext ctx, int streamId, Http2Headers headers, int streamDependency,
                              short weight, boolean exclusive, int padding, boolean endOfStream) throws Http2Exception {
        if (!captureOrdinaryTrailers(ctx, streamId, headers, endOfStream)
                        && !publishStreamingTrailers(ctx, streamId, headers, endOfStream)) {
            checkEmptyOrdinaryEnd(streamId, headers, endOfStream);
            super.onHeadersRead(ctx, streamId, headers, streamDependency, weight, exclusive, padding, endOfStream);
            Http2Stream stream = connection.stream(streamId);
            OrdinaryState ordinary = stream == null ? null : stream.getProperty(ordinaryKey);
            if (ordinary != null) {
                if (streamDependency > 0) {
                    ordinary.headers.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_DEPENDENCY_ID.text(),
                                    streamDependency);
                }
                ordinary.headers.headers().setShort(HttpConversionUtil.ExtensionHeaderNames.STREAM_WEIGHT.text(), weight);
            }
        }
    }

    private void checkEmptyOrdinaryEnd(int streamId, Http2Headers headers, boolean endOfStream) throws Http2Exception {
        if (!endOfStream || (maxRequestContentLength >= 0 && maxRequestContentLength <= Integer.MAX_VALUE
                        && maxOrdinaryRequestLength >= maxRequestContentLength)) {
            return;
        }
        Http2Stream stream = connection.stream(streamId);
        if (stream == null || stream.getProperty(streamingKey) != null) {
            return;
        }
        FullHttpMessage message = getMessage(stream);
        long declaredLength = message == null
                        ? declaredContentLength(headers.getAll(HttpHeaderNames.CONTENT_LENGTH), streamId)
                        : declaredContentLength(message.headers(), streamId);
        boolean registered = message == null ? isRegisteredGrpcHeaders(headers) : isRegisteredGrpc((HttpRequest) message);
        if (!registered && declaredLength > maxOrdinaryRequestLength) {
            rejectOrdinaryLimit(streamId, maxOrdinaryRequestLength);
        }
        if (maxRequestContentLength >= 0 && maxRequestContentLength <= Integer.MAX_VALUE) {
            return;
        }
        if (declaredLength > 0) {
            throw Http2Exception.streamError(streamId, Http2Error.PROTOCOL_ERROR,
                            "HTTP/2 Content-Length %d does not match DATA length 0", declaredLength);
        }
    }

    private boolean publishStreamingTrailers(ChannelHandlerContext ctx, int streamId, Http2Headers headers,
                                             boolean endOfStream) throws Http2Exception {
        Http2Stream stream = connection.stream(streamId);
        if (stream == null || stream.getProperty(streamingKey) == null) {
            return false;
        }
        for (Map.Entry<CharSequence, CharSequence> header : headers) {
            if (header.getKey().length() > 0 && header.getKey().charAt(0) == ':') {
                throw Http2Exception.streamError(streamId, Http2Error.PROTOCOL_ERROR, "Invalid trailing pseudo-header");
            }
        }
        HttpHeaders trailers = new DefaultHttpHeaders(false);
        HttpConversionUtil.addHttp2ToHttpHeaders(streamId, headers, trailers,
                        HttpVersion.HTTP_1_1, true, true);
        ctx.fireChannelRead(new H2InboundContent(streamId, Unpooled.EMPTY_BUFFER, endOfStream, trailers));
        return true;
    }

    private static boolean isRegisteredGrpc(HttpRequest request) {
        CharSequence mimeType = HttpUtil.getMimeType(request);
        if (mimeType == null || !"application/grpc".equalsIgnoreCase(mimeType.toString())) {
            return false;
        }
        String path = request.uri();
        int lastSlash = path.lastIndexOf('/');
        if (!path.startsWith("/") || lastSlash <= 1) {
            return false;
        }
        synchronized (GrpcServletServices.class) {
            Map<String, GrpcServletServices.ServiceInformation> services = GrpcServletServices.getServletGrpcServices();
            return services != null && services.containsKey(path.substring(1, lastSlash));
        }
    }

    private static boolean isRegisteredGrpcHeaders(Http2Headers headers) {
        if (headers.path() == null) {
            return false;
        }
        HttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, headers.path().toString());
        CharSequence contentType = headers.get(HttpHeaderNames.CONTENT_TYPE);
        if (contentType != null) {
            request.headers().set(HttpHeaderNames.CONTENT_TYPE, contentType);
        }
        return isRegisteredGrpc(request);
    }

    private final class StreamingState {
        long bytes;

        private final ChannelHandlerContext ctx;
        private final Http2Stream stream;
        private final AtomicLong pendingCredit = new AtomicLong();
        private final AtomicBoolean drainScheduled = new AtomicBoolean();

        StreamingState(ChannelHandlerContext ctx, Http2Stream stream) {
            this.ctx = ctx;
            this.stream = stream;
        }

        void scheduleCreditDrain() {
            if (pendingCredit.get() <= 0 || !drainScheduled.compareAndSet(false, true)) {
                return;
            }
            // One event-loop task drains credit from any number of released chunks.
            try {
                ctx.executor().execute(() -> {
                    try {
                        long ready = pendingCredit.getAndSet(0);
                        boolean flush = false;
                        Http2LocalFlowController flow = connection.local().flowController();
                        while (ready > 0) {
                            int part = (int) Math.min(ready, Integer.MAX_VALUE);
                            flush |= flow.consumeBytes(stream, part);
                            ready -= part;
                        }
                        if (flush) {
                            ctx.flush();
                        }
                    } catch (Http2Exception failure) {
                        ctx.fireExceptionCaught(failure);
                    } finally {
                        drainScheduled.set(false);
                        if (pendingCredit.get() > 0) {
                            scheduleCreditDrain();
                        }
                    }
                });
            } catch (RejectedExecutionException ignored) {
                drainScheduled.set(false);
                // The connection's event loop has stopped; no WINDOW_UPDATE can be sent.
            }
        }
    }

    private static final class OrdinaryState {
        final Http2Stream stream;
        final HttpRequest headers;
        final long declaredLength;
        final ArrayDeque<DeferredData> deferred = new ArrayDeque<>();
        int deferredBytes;
        boolean deferredTrailerEnd;
        volatile H2BodySpool spool;
        HttpHeaders trailers;
        ChannelFuture continueWrite;
        boolean endReceived;
        boolean published;
        volatile boolean aborted;
        int earlyCreditGranted;
        int earlyCreditUnsettled;
        long pendingCredit;
        Throwable chunkFailure;
        boolean creditDrainScheduled;

        OrdinaryState(Http2Stream stream, HttpRequest headers, long declaredLength) {
            this.stream = stream;
            this.headers = headers;
            this.declaredLength = declaredLength;
        }
    }

    private static final class DeferredData {
        final ChannelHandlerContext ctx;
        final ByteBuf data;
        final int length;
        final boolean endOfStream;

        DeferredData(ChannelHandlerContext ctx, ByteBuf data, int length, boolean endOfStream) {
            this.ctx = ctx;
            this.data = data;
            this.length = length;
            this.endOfStream = endOfStream;
        }
    }

    private final class StreamingDataCredit implements BodyQueue.AggregatingCompletion {
        private final StreamingState state;
        private final int length;
        private StreamingDataCredit root = this;
        private int aggregateLength;
        private boolean released;
        private boolean cancelled;

        StreamingDataCredit(StreamingState state, int length) {
            this.state = state;
            this.length = length;
            this.aggregateLength = length;
        }

        @Override
        public void merge(BodyQueue.AggregatingCompletion next) {
            if (!(next instanceof StreamingDataCredit)) {
                throw new IllegalArgumentException("HTTP/2 DATA credit has a different owner");
            }
            StreamingDataCredit credit = (StreamingDataCredit) next;
            synchronized (this) {
                if (root != this || released || credit.root != credit || credit.state != state) {
                    throw new IllegalArgumentException("HTTP/2 DATA credit crossed stream or chunk ownership");
                }
                if (aggregateLength > Integer.MAX_VALUE - credit.length) {
                    throw new IllegalArgumentException("HTTP/2 chunk credit overflow");
                }
                aggregateLength += credit.length;
                credit.root = this;
            }
        }

        @Override
        public void run() {
            StreamingDataCredit owner = root;
            int ready;
            synchronized (owner) {
                if (owner.released) {
                    return;
                }
                owner.released = true;
                ready = owner.aggregateLength;
                if (ready > 0) {
                    owner.state.pendingCredit.addAndGet(ready);
                }
            }
            if (ready > 0) {
                owner.state.scheduleCreditDrain();
            }
        }

        void cancel() {
            StreamingDataCredit owner = root;
            synchronized (owner) {
                if (cancelled) {
                    return;
                }
                cancelled = true;
                owner.aggregateLength -= length;
                if (owner.released) {
                    // Decoder failure is synchronous; its event loop has not run
                    // the deferred drain task for this frame yet.
                    owner.state.pendingCredit.addAndGet(-length);
                }
            }
        }
    }

    private final class DataCredit {
        private final ChannelHandlerContext ctx;
        private final Http2Stream stream;
        private final int length;
        private final OrdinaryState ordinary;
        private final AtomicBoolean completed = new AtomicBoolean();
        private volatile boolean cancelled;

        DataCredit(ChannelHandlerContext ctx, Http2Stream stream, int length) {
            this(ctx, stream, length, null);
        }

        DataCredit(ChannelHandlerContext ctx, Http2Stream stream, int length, OrdinaryState ordinary) {
            this.ctx = ctx;
            this.stream = stream;
            this.length = length;
            this.ordinary = ordinary;
        }

        void complete() {
            if (!completed.compareAndSet(false, true)) {
                return;
            }
            // Always defer: the decoder must finish the current frame first.
            try {
                ctx.executor().execute(() -> {
                    if (cancelled || (ordinary != null && ordinary.aborted)) {
                        return;
                    }
                    try {
                        Http2LocalFlowController flow = connection.local().flowController();
                        if (flow.consumeBytes(stream, length)) {
                            ctx.flush();
                        }
                    } catch (Http2Exception failure) {
                        ctx.fireExceptionCaught(failure);
                    }
                });
            } catch (RejectedExecutionException ignored) {
                // The connection's event loop has stopped; no WINDOW_UPDATE can be sent.
            }
        }

        void cancel() {
            cancelled = true;
        }
    }

    @Override
    @FFDCIgnore(NullPointerException.class)
    // Extended to properly get stream errors when working with header parsing with missing pesudo-headers
    protected io.netty.handler.codec.http.FullHttpMessage processHeadersBegin(ChannelHandlerContext ctx, io.netty.handler.codec.http2.Http2Stream stream,
                                                                              io.netty.handler.codec.http2.Http2Headers headers, boolean endOfStream, boolean allowAppend,
                                                                              boolean appendToTrailer) throws io.netty.handler.codec.http2.Http2Exception {
        if (getMessage(stream) != null) {
            for (Map.Entry<CharSequence, CharSequence> header : headers) {
                if (header.getKey().length() > 0 && header.getKey().charAt(0) == ':') {
                    throw Http2Exception.streamError(stream.id(), Http2Error.PROTOCOL_ERROR, "Invalid trailing pseudo-header");
                }
            }
            return super.processHeadersBegin(ctx, stream, headers, endOfStream, allowAppend, appendToTrailer);
        }
        try {
            boolean containsPath = Objects.nonNull(headers.path()) && !headers.path().toString().isEmpty();
            boolean containsScheme = Objects.nonNull(headers.scheme()) && !headers.scheme().toString().isEmpty();
            if (headers.method().toString().equalsIgnoreCase(HttpMethod.CONNECT.asciiName().toString())) {
                if (containsPath || containsScheme || Objects.isNull(headers.authority()))
                    throw new NullPointerException("Connect method request must omit path and scheme values!");
            } else {
                if (!containsPath)
                    throw new NullPointerException("Request path must have a value!");
                if (!containsScheme)
                    throw new NullPointerException("Request scheme must have a value!");
            }
            if (!endOfStream && allowAppend && connection.isServer()
                            && (maxRequestContentLength < 0 || maxRequestContentLength > Integer.MAX_VALUE
                                            || maxOrdinaryRequestLength < maxRequestContentLength)) {
                FullHttpMessage candidate = newMessage(stream, headers, validateHttpHeaders, ctx.alloc());
                boolean registered;
                long declaredLength;
                try {
                    registered = isRegisteredGrpc((HttpRequest) candidate);
                    declaredLength = registered ? -1 : declaredContentLength(candidate.headers(), stream.id());
                } catch (Http2Exception | RuntimeException | Error failure) {
                    candidate.release();
                    throw failure;
                }
                if (registered) {
                    candidate.release();
                } else if (declaredLength > maxOrdinaryRequestLength) {
                    candidate.release();
                    rejectOrdinaryLimit(stream.id(), maxOrdinaryRequestLength);
                } else if (ordinaryResources == null && (maxRequestContentLength < 0 || maxRequestContentLength > Integer.MAX_VALUE)) {
                    try {
                        if (declaredLength > DEGRADED_ORDINARY_MAX_BYTES) {
                            throw Http2Exception.streamError(stream.id(), Http2Error.ENHANCE_YOUR_CALM,
                                            "HTTP/2 long-body spool unavailable for stream id %d", stream.id());
                        }
                    } finally {
                        candidate.release();
                    }
                } else if (ordinaryResources != null && (maxRequestContentLength < 0 || maxRequestContentLength > Integer.MAX_VALUE)) {
                    boolean continueExpected = candidate.headers().contains(HttpHeaderNames.EXPECT)
                                    && hasSingle100Continue((HttpRequest) candidate);
                    OrdinaryState ordinary = beginOrdinaryStream(ctx, stream, candidate);
                    if (ordinary != null) {
                        if (continueExpected) {
                            sendOrdinaryContinue(ctx, stream, ordinary);
                        }
                        return null;
                    }
                } else {
                    candidate.release();
                }
            }
            return super.processHeadersBegin(ctx, stream, headers, endOfStream, allowAppend, appendToTrailer);
        } catch (NullPointerException e) {
            throw Http2Exception.streamError(stream.id(), Http2Error.PROTOCOL_ERROR, e.getMessage());
        } catch (Exception e2) {
            throw e2;
        }
    }

    private static void rejectOrdinaryLimit(int streamId, long limit) throws Http2Exception {
        throw Http2Exception.streamError(streamId, Http2Error.ENHANCE_YOUR_CALM,
                        "Content length exceeded max of %d for stream id %d", limit, streamId);
    }

    private static boolean hasSingle100Continue(HttpRequest request) {
        return request.headers().getAll(HttpHeaderNames.EXPECT).size() == 1
                        && HttpUtil.is100ContinueExpected(request);
    }

    private void sendOrdinaryContinue(ChannelHandlerContext ctx, Http2Stream stream,
                                      OrdinaryState ordinary) throws Http2Exception {
        try {
            // A FullHttpResponse would end the HTTP/2 response stream at 100.
            DefaultHttpResponse response = new DefaultHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE);
            HttpUtil.setContentLength(response, 0);
            byte[] date = HttpDispatcher.getDateFormatter().getRFC1123TimeAsBytes(httpConfig.getDateHeaderRange());
            response.headers().set(HttpHeaderKeys.HDR_DATE.getName(), new String(date, StandardCharsets.UTF_8));
            response.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), stream.id());
            ChannelFuture write = ctx.channel().writeAndFlush(response);
            ordinary.continueWrite = write;
            write.addListener(future -> {
                if (!future.isSuccess()) {
                    Throwable failure = future.cause();
                    onOrdinaryChunkSettled(ctx, stream, ordinary, 0,
                                    failure != null ? failure : new IllegalStateException("HTTP/2 100 Continue write failed"));
                }
            });
        } catch (RuntimeException failure) {
            abortOrdinary(stream, ordinary, failure);
            throw Http2Exception.streamError(stream.id(), Http2Error.INTERNAL_ERROR, failure,
                            "HTTP/2 100 Continue write failed for stream id %d", stream.id());
        } catch (Error failure) {
            abortOrdinary(stream, ordinary, failure);
            throw failure;
        }
    }

    @Override
    public void onGoAwayRead(ChannelHandlerContext ctx, int lastStreamId, long errorCode, ByteBuf debugData) throws Http2Exception {
        goAwayReceived.getAndSet(true);
        super.onGoAwayRead(ctx, lastStreamId, errorCode, debugData);
        sendGoAwayIfClosing();
    }

    @Override
    public void onRstStreamRead(ChannelHandlerContext ctx, int streamId, long errorCode) throws Http2Exception {
        if (isResetTrackingEnabled())
            incrementResetCount();
        Http2Stream stream = connection.stream(streamId);
        if (stream != null) {
            OrdinaryState ordinary = stream.getProperty(ordinaryKey);
            if (ordinary != null) {
                abortOrdinary(stream, ordinary, new IllegalStateException("HTTP/2 stream reset"));
            }
            stream.removeProperty(streamingKey);
            stream.removeProperty(closedSpoolBypassKey);
        }
        FullHttpMessage msg = getMessage(stream);
        if (msg != null) {
            onRstStreamRead(stream, msg);
        }
        Http2Error code = Http2Error.valueOf(errorCode);
        if (Objects.isNull(code)) {
            code = Http2Error.INTERNAL_ERROR;
        }
        if (isResetsInTimeExceeded()) {
            throw RST_FRAME_RATE_EXCEEDED;
        }
        ctx.fireExceptionCaught(Http2Exception.streamError(streamId, code,
                                                           "HTTP/2 to HTTP layer caught stream reset"));
    }

    public void incrementResetCount() {
        resetFrameCount++;
    }

    public boolean isResetTrackingEnabled() {
        return maxResetFrames > 0;
    }

    public boolean isResetsInTimeExceeded() {
        // Are we checking the reset frames/time ?
        if (isResetTrackingEnabled()) {
            // Is the window limited?
            if (resetFrameWindow > 0) {
                long curResetTime = System.nanoTime();
                if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                    Tr.debug(tc, "setting curResetTime: " + curResetTime);
                }

                if (curResetTime - startResetTime < TimeUnit.MILLISECONDS.toNanos(resetFrameWindow)) {
                    if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                        Tr.debug(tc, "number of resets in time is " + resetFrameCount);
                    }
                    if (resetFrameCount >= maxResetFrames) {
                        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                            Tr.debug(tc, "too many resets within time");
                        }
                        return true;
                    }

                } else {
                    // Start over with a new window
                    if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                        Tr.debug(tc, "restarting reset frame time window " + curResetTime);
                    }
                    startResetTime = curResetTime;
                    resetFrameCount = 0;
                }
            } else {
                // Unlimited time window
                if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                    Tr.debug(tc, "number of resets in unlimited time is " + resetFrameCount);
                }
                if (resetFrameCount >= maxResetFrames) {
                    if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                        Tr.debug(tc, "reset frames in unlimited window exceeded: " + resetFrameCount);
                    }
                    return true;
                }
            }
        }
        return false;
    }

    @Override
    public void onStreamClosed(Http2Stream stream) {
        OrdinaryState ordinary = stream.getProperty(ordinaryKey);
        if (ordinary != null) {
            abortOrdinary(stream, ordinary, new IllegalStateException("HTTP/2 stream closed"));
        }
        super.onStreamClosed(stream);
        // After stream was closed, check if we need to send a go away frame
        sendGoAwayIfClosing();
    }

    @Override
    public void onStreamRemoved(Http2Stream stream) {
        OrdinaryState ordinary = stream.getProperty(ordinaryKey);
        if (ordinary != null) {
            abortOrdinary(stream, ordinary, new IllegalStateException("HTTP/2 stream removed"));
        }
        stream.removeProperty(streamingKey);
        stream.removeProperty(closedSpoolBypassKey);
        super.onStreamRemoved(stream);
    }

    private void sendGoAwayIfClosing() {
        // We received a go away and need to check if we have finished the streams to close
        // the connection and send a go away back if we haven't sent one already.
        // I was considering using the API goAwayReceived() from the H2Connection but that
        // unfortunately is called/set after this listener is called so keeping goAwayReceived to track it.
        if(goAwayReceived.get() && connection.numActiveStreams() == 0 && !connection.goAwaySent()) {
            channel.close();
        }
    }

}
