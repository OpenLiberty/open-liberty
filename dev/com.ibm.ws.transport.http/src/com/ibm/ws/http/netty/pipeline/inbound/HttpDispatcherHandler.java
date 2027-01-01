/*******************************************************************************
 * Copyright (c) 2023, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.netty.pipeline.inbound;

import java.io.EOFException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.ffdc.FFDCFilter;
import com.ibm.ws.http.channel.internal.AsyncReadDispatchState;
import com.ibm.ws.http.channel.internal.HttpConfigConstants;
import com.ibm.ws.http.channel.internal.HttpMessages;
import com.ibm.ws.http.channel.internal.inbound.HttpInputStreamImpl;
import com.ibm.ws.http.channel.internal.inbound.H2SealedBodyInput;
import com.ibm.ws.http.dispatcher.internal.HttpDispatcher;
import com.ibm.ws.http.dispatcher.internal.channel.HttpDispatcherLink;
import com.ibm.ws.http.dispatcher.internal.channel.HttpRequestImpl;
import com.ibm.ws.http.internal.netty.RequestMetadata;
import com.ibm.ws.http.internal.netty.exception.InvalidRequestMetadataException;
import com.ibm.ws.http.netty.NettyHttpChannelConfig;
import com.ibm.ws.http.netty.NettyHttpConstants;
import com.ibm.ws.http.netty.NettyHttpConstants.ProtocolName;
import com.ibm.ws.http.netty.ProtocolState;
import com.ibm.ws.http.netty.message.BodyQueue;
import com.ibm.ws.http.channel.internal.h2spool.H2CompletedSpoolRequest;
import com.ibm.ws.http.netty.pipeline.http2.H2InboundContent;
import com.ibm.ws.http.netty.pipeline.http2.H2InboundRequest;
import com.ibm.ws.http.channel.internal.h2spool.H2SealedBody;
import com.ibm.ws.http.netty.pipeline.CRLFValidationHandler;
import com.ibm.ws.http.netty.pipeline.inbound.read.FlowState;
import com.ibm.ws.http.netty.pipeline.inbound.read.ReadFlowHandler;
import com.ibm.ws.netty.upgrade.NettyServletUpgradeHandler;
import com.ibm.ws.transport.access.TransportConstants;
import com.ibm.wsspi.bytebuffer.WsByteBuffer;
import com.ibm.wsspi.bytebuffer.WsByteBufferUtils;
import com.ibm.wsspi.channelfw.VirtualConnection;
import com.ibm.wsspi.genericbnf.exception.UnsupportedProtocolVersionException;
import com.ibm.wsspi.http.HttpInputStream;
import com.ibm.wsspi.http.channel.error.HttpError;
import com.ibm.wsspi.http.channel.error.HttpErrorPageProvider;
import com.ibm.wsspi.http.channel.error.HttpErrorPageService;
import com.ibm.wsspi.http.channel.exception.IllegalHttpBodyException;
import com.ibm.wsspi.http.channel.values.HttpHeaderKeys;
import com.ibm.wsspi.http.channel.values.StatusCodes;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelPipeline;
import io.netty.channel.SimpleChannelInboundHandler;
import io.netty.channel.socket.ChannelInputShutdownEvent;
import io.netty.handler.codec.TooLongFrameException;
import io.netty.handler.codec.http.ContentLengthNotAllowedException;
import io.netty.handler.codec.http.DefaultFullHttpResponse;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpContent;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpObject;
import io.netty.handler.codec.http.HttpObjectAggregator;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpRequestValidationException;
import io.netty.handler.codec.http.HttpResponseStatus;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpServerKeepAliveHandler;
import io.netty.handler.codec.http.HttpUtil;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.netty.handler.codec.http.TooLongHttpLineException;
import io.netty.handler.codec.http2.Http2Connection;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2Exception.StreamException;
import io.netty.handler.codec.http2.Http2Stream;
import io.netty.handler.codec.http2.HttpConversionUtil;
import io.netty.handler.codec.http2.HttpToHttp2ConnectionHandler;
import io.netty.handler.flow.FlowControlHandler;
import io.netty.handler.timeout.WriteTimeoutHandler;
import io.netty.util.AsciiString;
import io.netty.util.ReferenceCountUtil;
import io.openliberty.http.netty.timeout.TimeoutHandler;
import io.openliberty.http.netty.timeout.exception.ReadTimeoutException;
import io.openliberty.http.netty.timeout.exception.TimeoutException;
import io.openliberty.netty.internal.impl.QuiesceHandler;
import io.openliberty.netty.internal.impl.QuiesceState;

/**
 * Dispatcher: wires upgrade and hands off body streaming to BodyQueue (HTTP) or UpgradeHandler (post-101).
 */
public class HttpDispatcherHandler extends SimpleChannelInboundHandler<HttpObject> {
    private static final TraceComponent tc = Tr.register(HttpDispatcherHandler.class, HttpMessages.HTTP_TRACE_NAME, HttpMessages.HTTP_BUNDLE);

    public static final String NAME = "httpDispatcherHandler";

    NettyHttpChannelConfig config;
    private ChannelHandlerContext context;

    private final DefaultFullHttpResponse errorResponse;

    private BodyQueue queue;
    private HttpDispatcherLink link;

    private final ArrayDeque<HttpContent> earlyContents = new ArrayDeque<>();
    private final ArrayDeque<ByteBuf> earlyUpgradeBytes = new ArrayDeque<>();

    private final AtomicBoolean commitScheduled = new AtomicBoolean(false);
    private final AtomicBoolean upgradeCommitted = new AtomicBoolean(false);
    private final AtomicBoolean postFlipDrainerInstalled = new AtomicBoolean(false);

    private volatile boolean upgradingNow;
    private volatile boolean streamingInitialized;
    private volatile boolean shutdownReceived = false;

    // NEW: per-request marker to avoid double-enqueue when FullHttpRequest is used
    private boolean aggregatedBodyEnqueued;

    private final Map<String, HttpInputStream> streamMap = new ConcurrentHashMap<>();
    private final Map<Integer, H2InboundStream> h2Streams = new HashMap<>();
    private final Map<Integer, H2SealedBodyInput> h2SealedBodies = new ConcurrentHashMap<>();

    public HttpDispatcherHandler(NettyHttpChannelConfig config) {
        super(false);
        this.config = Objects.requireNonNull(config);
        this.errorResponse = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.BAD_REQUEST);
    }

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        context = ctx;
        ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).set(0);
        ctx.channel().attr(NettyHttpConstants.STREAMS_REFUSED).set(0);
        ctx.channel().attr(NettyHttpConstants.HTTP_CONFIG).set(config);
    }

    @Override
    public void userEventTriggered(ChannelHandlerContext ctx, Object evt) throws Exception {

        if (evt instanceof Upgrade101CommittedEvent) {
            upgradingNow = true;
            onUpgradeCommitted(ctx);
            return;
        }

        Throwable lifecycleFailure = null;
        if (evt instanceof ChannelInputShutdownEvent){
            try {
                FlowState state = ReadFlowHandler.state(ctx.channel());
                if(queue!=null && !queue.isEosSignaled() && !state.isRequestConsumed()){
                    try {
                        ctx.channel().attr(NettyHttpConstants.INPUT_SHUTDOWN_PENDING).set(Boolean.TRUE);
                    } catch (Throwable t) {
                        lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
                    }
                    try {
                        queue.wakeReaders();
                    } catch (Throwable t) {
                        lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
                    }
                    try {
                        firePendingAsyncReadError(ctx);
                    } catch (Throwable t) {
                        lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
                    }
                }
            } catch (Throwable t) {
                lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
            }
        }

        if (evt == QuiesceHandler.QUIESCE_EVENT) {
            try {
                ctx.channel().attr(NettyHttpConstants.QUIESCING).set(Boolean.TRUE);
            } catch (Throwable t) {
                lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
            }
        }
        try {
            super.userEventTriggered(ctx, evt);
        } catch (Throwable t) {
            lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
        }
        rethrowLifecycleFailure(lifecycleFailure);
    }

    @Override
    public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
        if (upgradingNow && msg instanceof ByteBuf) {
            final ByteBuf buf = (ByteBuf) msg;

            try {
                if (upgradeCommitted.get()) {
                    deliverToUpgradeOrPark(ctx, buf);
                    return;
                }
                final ByteBuf snapshot = buf.retainedSlice(buf.readerIndex(), buf.readableBytes());
                earlyUpgradeBytes.add(snapshot);

                if (commitScheduled.compareAndSet(false, true)) {
                    ctx.executor().execute(() -> {
                        if (upgradingNow && !upgradeCommitted.get())
                            onUpgradeCommitted(ctx);
                    });
                } 
                return;
            } finally {
                ReferenceCountUtil.release(buf);
            }
        }

        super.channelRead(ctx, msg);
    }

    @Override
    protected void channelRead0(ChannelHandlerContext ctx, HttpObject msg) throws Exception {
        if (!(msg.decoderResult().isFinished() && msg.decoderResult().isSuccess())) {
            if(context.channel().isActive()) {
                if (msg.decoderResult().cause() != null) {
                    Throwable failure = msg.decoderResult().cause();
                    // The legacy parser rejects this protocol condition without FFDC.
                    if (!(failure instanceof ContentLengthNotAllowedException)
                                    && !isExpectedRequestValidationFailure(failure)
                                    && !failure.getMessage().contains("possibly HTTP/0.9")) {
                        FFDCFilter.processException(failure, HttpDispatcherHandler.class.getName() + ".channelRead0(ChannelHandlerContext, HttpObject)", "1", context);
                    }
                    sendErrorMessage(failure);
                } else {
                    sendErrorMessage(new Exception("HTTP request decoding failure!"));
                }
            } else {
                if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                    Tr.debug(tc, "Failed decode request on closed channel: " + context.channel());
                }
            }
            return;
        }
        if (msg instanceof H2CompletedSpoolRequest) {
            beginH2SpoolRequest(ctx, (H2CompletedSpoolRequest) msg);
            return;
        }
        if (msg instanceof H2InboundRequest) {
            beginH2Stream(ctx, (H2InboundRequest) msg);
            return;
        }
        if (msg instanceof H2InboundContent) {
            acceptH2Content(ctx, (H2InboundContent) msg);
            return;
        }
        if (msg instanceof HttpRequest) {
            HttpRequest req = (HttpRequest) msg;

            ProtocolName connectionProtocol = ProtocolState.current(ctx.channel());
            if ((connectionProtocol == ProtocolName.HTTP1 || connectionProtocol == ProtocolName.HTTP10)
                            && !HttpVersion.HTTP_1_0.equals(req.protocolVersion())
                            && !HttpVersion.HTTP_1_1.equals(req.protocolVersion())) {
                UnsupportedProtocolVersionException cause = new UnsupportedProtocolVersionException(
                                "Unsupported: " + req.protocolVersion().text());
                sendErrorMessage(StatusCodes.UNSUPPORTED_VERSION, cause);
                ReferenceCountUtil.release(req);
                return;
            }

            upgradingNow = false;
            streamingInitialized = false;
            aggregatedBodyEnqueued = false;

            // Metadata capture precedes queue, link, VC, and application publication.
            RequestMetadata requestMetadata = RequestMetadata.capture(ctx.channel(), req);

            queue = new BodyQueue(ctx.alloc());
            earlyContents.clear();
            earlyUpgradeBytes.clear();
            link = null;

            boolean isUpgrade = isUpgrade(req);

            if (isUpgrade) {
                setUpgradeReadyPromise(ctx);

                if (req instanceof FullHttpRequest) {
                    final ByteBuf content = ((FullHttpRequest) req).content();
                    if (content.isReadable()) {
                        content.retain();
                        earlyUpgradeBytes.add(content);
                        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                            Tr.debug(tc, "HTTP: parked aggregated upgrade body bytes=" + content.readableBytes());
                        }
                    }
                }

            }

            beginStreamingRequest(ctx, req, requestMetadata);

            if (!upgradingNow && !(req instanceof FullHttpRequest)) {
                drainEarlyHttpContentToBodyQueue(ctx);
            } else {
                HttpContent c;
                while ((c = earlyContents.poll()) != null) {
                    c.release();
                }
            }

            return;
        }

        if (msg instanceof HttpContent) {
            HttpContent content = (HttpContent) msg;

            int sizeOfCurrentChunk = content.content().readableBytes();
            if (HttpConfigConstants.UNLIMITED != config.getMessageSizeLimit() && (sizeOfCurrentChunk > config.getMessageSizeLimit() ||
                (queue.bytesRead() + sizeOfCurrentChunk) > config.getMessageSizeLimit())) {
                throw new TooLongFrameException("Content length exceeded max of " + config.getMessageSizeLimit() + " bytes.");
            }

            if (upgradingNow) {
                content.retain();
                earlyContents.add(content);
                ReferenceCountUtil.release(content);
                return;
            }

            if (aggregatedBodyEnqueued) {
                ReferenceCountUtil.release(content);
                return;
            }

            if (!streamingInitialized && queue == null) {
                content.retain();
                earlyContents.add(content);
                ReferenceCountUtil.release(msg);
                return;
            }

            boolean notifyAsync = false;
            try {
                ByteBuf data = content.content();
                if (data.isReadable()){
                    queue.enqueueRetained(data);

                    notifyAsync = true;
                }
                if (content instanceof LastHttpContent) {
                    HttpHeaders trailers = ((LastHttpContent) content).trailingHeaders();
                    if (!trailers.isEmpty()) {
                        HttpRequestImpl req = (HttpRequestImpl) link.getRequest();
                        req.setTrailers(trailers);
                    }
                    queue.signalEos();
                    if (this.link != null)
                        this.link.setBodyComplete();
                    notifyAsync = true;
                }
            } finally {
                ReferenceCountUtil.release(content);
            }

            if(notifyAsync){
                firePendingAsyncRead(ctx);
            }
            return;
        }
    }

    private void beginH2Stream(ChannelHandlerContext ctx, H2InboundRequest request) {
        RequestMetadata metadata = RequestMetadata.capture(ctx.channel(), request);
        HttpToHttp2ConnectionHandler handler = ctx.pipeline().get(HttpToHttp2ConnectionHandler.class);
        if (!metadata.isHttp2() || metadata.streamId() != request.streamId() || handler == null
                        || handler.connection().stream(request.streamId()) == null
                        || h2Streams.containsKey(request.streamId())) {
            throw new InvalidRequestMetadataException("HTTP/2 decoder stream ID does not match the request owner");
        }
        if (QuiesceState.isQuiesceInProgress()
                        || Boolean.TRUE.equals(ctx.channel().attr(NettyHttpConstants.QUIESCING).get())) {
            DefaultFullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.SERVICE_UNAVAILABLE);
            response.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), request.streamId());
            HttpUtil.setContentLength(response, 0);
            ctx.writeAndFlush(response);
            return;
        }

        BodyQueue bodyQueue = BodyQueue.forHttp2(ctx.alloc(), config.getH2MaxFrameSize(),
                        config.getH2SettingsInitialWindowSize());
        HttpDispatcherLink requestLink = new HttpDispatcherLink();
        requestLink.initStreaming(ctx, request, config, false, metadata);
        HttpRequestImpl appRequest = (HttpRequestImpl) requestLink.getRequest();
        HttpInputStreamImpl body = appRequest.getBody();
        VirtualConnection vc = requestLink.getVirtualConnection();
        vc.getStateMap().put(NettyHttpConstants.VC_HTTP_INPUT_STREAM, body);
        vc.getStateMap().put(NettyHttpConstants.VC_HTTP2_STREAM_ID, Integer.toString(request.streamId()));
        AsyncReadDispatchState asyncReadState = AsyncReadDispatchState.forRequest(ctx.channel(), vc);

        long contentLength = HttpUtil.getContentLength(request, -1L);
        body.nettyConfigureStreaming(bodyQueue, ctx, request.headers().get(HttpHeaderNames.CONTENT_ENCODING),
                        contentLength, HttpUtil.isTransferEncodingChunked(request));
        h2Streams.put(request.streamId(), new H2InboundStream(bodyQueue, requestLink, appRequest, asyncReadState));
        int count = ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).get();
        ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).set(count + 1);
        HttpDispatcher.getExecutorService().execute(requestLink::ready);
    }

    private void beginH2SpoolRequest(ChannelHandlerContext ctx, H2CompletedSpoolRequest request) {
        H2SealedBody transferred = null;
        HttpInputStreamImpl body = null;
        boolean configured = false;
        boolean published = false;
        try {
            RequestMetadata metadata = RequestMetadata.capture(ctx.channel(), request);
            HttpToHttp2ConnectionHandler handler = ctx.pipeline().get(HttpToHttp2ConnectionHandler.class);
            // END_STREAM may already have removed the decoder's stream object.
            if (!metadata.isHttp2() || metadata.streamId() != request.streamId() || handler == null
                            || h2Streams.containsKey(request.streamId()) || h2SealedBodies.containsKey(request.streamId())) {
                throw new InvalidRequestMetadataException("HTTP/2 completed body does not match the request owner");
            }
            if (QuiesceState.isQuiesceInProgress()
                            || Boolean.TRUE.equals(ctx.channel().attr(NettyHttpConstants.QUIESCING).get())) {
                DefaultFullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.SERVICE_UNAVAILABLE);
                response.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), request.streamId());
                HttpUtil.setContentLength(response, 0);
                ctx.writeAndFlush(response);
                return;
            }

            HttpDispatcherLink requestLink = new HttpDispatcherLink();
            requestLink.initStreaming(ctx, request, config, false, metadata);
            HttpRequestImpl appRequest = (HttpRequestImpl) requestLink.getRequest();
            body = appRequest.getBody();
            VirtualConnection vc = requestLink.getVirtualConnection();
            vc.getStateMap().put(NettyHttpConstants.VC_HTTP_INPUT_STREAM, body);
            vc.getStateMap().put(NettyHttpConstants.VC_HTTP2_STREAM_ID, Integer.toString(request.streamId()));
            AsyncReadDispatchState.forRequest(ctx.channel(), vc);

            transferred = request.takeBody();
            final H2SealedBodyInput sealedInput = (H2SealedBodyInput) body;
            sealedInput.nettyConfigureSealedBody(transferred, ctx, request.headers().get(HttpHeaderNames.CONTENT_ENCODING),
                            () -> h2SealedBodies.remove(request.streamId(), sealedInput));
            configured = true;
            if (request.trailers() != null && !request.trailers().isEmpty()) {
                appRequest.setTrailers(request.trailers());
            }
            h2SealedBodies.put(request.streamId(), sealedInput);
            requestLink.setBodyComplete();
            int count = ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).get();
            ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).set(count + 1);
            HttpDispatcher.getExecutorService().execute(requestLink::ready);
            published = true;
        } finally {
            if (!published && transferred != null) {
                if (configured) {
                    ((H2SealedBodyInput) body).closeSealedBodyAsync();
                } else {
                    transferred.closeAsync();
                }
            }
            request.closeAsync();
        }
    }

    private void acceptH2Content(ChannelHandlerContext ctx, H2InboundContent content) throws Http2Exception {
        H2InboundStream stream = h2Streams.get(content.streamId());
        Runnable completion = content.takeCompletion();
        try {
            if (stream == null) {
                throw Http2Exception.streamError(content.streamId(), Http2Error.PROTOCOL_ERROR,
                                "DATA received without an HTTP/2 request owner");
            }
            if (content.content().isReadable()) {
                if (!stream.queue.enqueueRetained(content.content(), completion)) {
                    completion = null; // the queue settled the rejected fragment
                    throw Http2Exception.streamError(content.streamId(), Http2Error.ENHANCE_YOUR_CALM,
                                    "HTTP/2 request body queue capacity exceeded");
                }
                completion = null; // the queue now owns settlement after copy or discard
            }
            if (content.trailers() != null && !content.trailers().isEmpty()) {
                stream.request.setTrailers(content.trailers());
            }
            if (content.endStream()) {
                stream.queue.signalEos();
                stream.link.setBodyComplete();
                h2Streams.remove(content.streamId());
            }
        } finally {
            try {
                content.release();
            } finally {
                if (completion != null) {
                    completion.run();
                }
            }
        }
        stream.asyncReadState.signal();
    }

    private void failH2Stream(int streamId, Throwable cause) {
        H2InboundStream stream = h2Streams.remove(streamId);
        if (stream != null && !stream.queue.isEosSignaled()) {
            stream.queue.drainAndRelease();
            stream.queue.signalError(cause);
            stream.asyncReadState.fail();
        }
    }

    private static final class H2InboundStream {
        final BodyQueue queue;
        final HttpDispatcherLink link;
        final HttpRequestImpl request;
        final AsyncReadDispatchState asyncReadState;

        H2InboundStream(BodyQueue queue, HttpDispatcherLink link, HttpRequestImpl request,
                        AsyncReadDispatchState asyncReadState) {
            this.queue = queue;
            this.link = link;
            this.request = request;
            this.asyncReadState = asyncReadState;
        }
    }

    private static boolean isExpectedRequestValidationFailure(Throwable failure) {
        return failure instanceof HttpRequestValidationException
                        || (failure instanceof IllegalArgumentException
                                        && failure.getCause() instanceof HttpRequestValidationException);
    }

    private static boolean isUpgrade(HttpRequest req) {
        final CharSequence conn = req.headers().get(HttpHeaderNames.CONNECTION);
        final CharSequence upg = req.headers().get(HttpHeaderNames.UPGRADE);
        if (upg == null || conn == null)
            return false;
        return AsciiString.containsIgnoreCase(conn, "upgrade");
    }

    private void beginStreamingRequest(ChannelHandlerContext ctx, HttpRequest request,
                                       RequestMetadata requestMetadata) {
        // Mirror Channel Framework's HttpInboundLink.handleNewInformation() isStopped() guard:
        // if the server is quiescing, reject new requests immediately with a 503
        if (QuiesceState.isQuiesceInProgress()
                || Boolean.TRUE.equals(ctx.channel().attr(NettyHttpConstants.QUIESCING).get())) {
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(tc, "beginStreamingRequest: server quiescing, rejecting request with 503");
            }
            if (requestMetadata.isHttp2()) {
                DefaultFullHttpResponse response = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.SERVICE_UNAVAILABLE);
                response.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), requestMetadata.streamId());
                HttpUtil.setContentLength(response, 0);
                ctx.writeAndFlush(response);
            } else {
                sendErrorMessage(StatusCodes.UNAVAILABLE, null);
            }
            return;
        }

        ctx.channel().attr(NettyHttpConstants.INPUT_SHUTDOWN_PENDING).set(Boolean.FALSE);

        final CharSequence ae = request.headers().get(HttpHeaderNames.ACCEPT_ENCODING);
        if (ae != null)
            ctx.channel().attr(NettyHttpConstants.ACCEPT_ENCODING).set(ae.toString());

        if (ctx.channel().hasAttr(NettyHttpConstants.CONTENT_LENGTH)) {
            ctx.channel().attr(NettyHttpConstants.CONTENT_LENGTH).set(null);
        }
        int num = ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).get();
        ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).set(num + 1);

        this.link = new HttpDispatcherLink();

        final boolean chunked = HttpUtil.isTransferEncodingChunked(request);
        final long cl = HttpUtil.getContentLength(request, -1L);
        final boolean expect100 = HttpUtil.is100ContinueExpected(request);
        final boolean hasBody = chunked || cl > 0;
        final boolean upg = isUpgrade(request);
        final boolean isFullRequest = (request instanceof FullHttpRequest);

        commitScheduled.set(false);
        upgradeCommitted.set(false);

        // Verify if the request expects 100 continue
        // At this point, the validation of the message size is already done by the aggregator
        if (expect100) {
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(tc, "Request contains [Expect: 100-continue]");
            }
            DefaultFullHttpResponse continueResponse = new DefaultFullHttpResponse(HttpVersion.HTTP_1_1, HttpResponseStatus.CONTINUE);
            HttpUtil.setContentLength(continueResponse, 0);
            byte[] date = HttpDispatcher.getDateFormatter().getRFC1123TimeAsBytes(config.getDateHeaderRange());
            continueResponse.headers().set(HttpHeaderKeys.HDR_DATE.getName(),
                            new String(date, StandardCharsets.UTF_8));
            context.writeAndFlush(continueResponse);
        }

        link.initStreaming(ctx, request, config, isFullRequest, requestMetadata);
        final HttpDispatcherLink requestLink = link;

        final HttpRequestImpl req = (HttpRequestImpl) link.getRequest();
        final HttpInputStreamImpl body = req.getBody();
        String streamId = requestMetadata.isHttp2() ? Integer.toString(requestMetadata.streamId()) : null;
        try {
            if (this.link.getVirtualConnection() != null) {
                VirtualConnection v = this.link.getVirtualConnection();
                if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                    Tr.debug(tc, "beginStreamingRequest: vc=" + v
                                 + " stateMap=" + (v != null ? v.getStateMap() : "null")
                                 + " streamId=" + streamId
                                 + " channel=" + ctx.channel().id());
                }
                v.getStateMap().put(NettyHttpConstants.VC_HTTP_INPUT_STREAM, body);

                // If this is HTTP/2, also remember the stream id on the VC

                if (streamId != null) {
                    v.getStateMap().put(NettyHttpConstants.VC_HTTP2_STREAM_ID, streamId);
                }
            }
        } catch (Throwable t) {
            // be defensive; don't let VC issues kill the request setup
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(tc, "Failed to attach HttpInputStream to VC state", t);
            }
        }
        //if H2

        if (streamId != null) {
            putStream(streamId, body);
        } else {
            ctx.channel().attr(NettyHttpConstants.HTTP_INPUT_STREAM).set(body);
        }

        if (upg && !requestMetadata.isHttp2()) {
            if(commitScheduled.compareAndSet(false, true)){
               HttpDispatcher.getExecutorService().execute(() -> requestLink.ready()); 
            }
            return;
        }

        final String contentEncoding = request.headers().get(HttpHeaderNames.CONTENT_ENCODING);
        body.nettyConfigureStreaming(queue, ctx, contentEncoding, cl, chunked);

        if (isFullRequest) {
            final FullHttpRequest full = (FullHttpRequest) request;

            final ByteBuf b = full.content();
            if (b.isReadable()) {
                queue.enqueueRetained(b);
                aggregatedBodyEnqueued = true; 
            }

            if (request instanceof LastHttpContent) {
                HttpHeaders trailers = ((LastHttpContent) request).trailingHeaders();
                if (!trailers.isEmpty()) {
                    req.setTrailers(trailers);
                }
            }
        }

        if (!hasBody && !expect100 || isFullRequest) {
            queue.signalEos();
            if (this.link != null)
                this.link.setBodyComplete();
        }

        streamingInitialized = true;

        HttpDispatcher.getExecutorService().execute(() -> requestLink.ready());
    }

    private void drainEarlyHttpContentToBodyQueue(ChannelHandlerContext ctx) {
        HttpContent early;
        while ((early = earlyContents.poll()) != null) {
            try {
                final ByteBuf data = early.content();
                if (data.isReadable())
                    queue.enqueueRetained(data);
                if (early instanceof LastHttpContent) {
                    queue.signalEos();
                    if (this.link != null)
                        this.link.setBodyComplete();
                }
            } finally {
                early.release();
            }
        }
    }

    private void onUpgradeCommitted(ChannelHandlerContext ctx) {
        if (!ctx.executor().inEventLoop()) {
            ctx.executor().execute(() -> onUpgradeCommitted(ctx));
            return;
        }
        if (!upgradeCommitted.compareAndSet(false, true)) {
            return;
        }

        final ChannelPipeline p = ctx.pipeline();
        CompletableFuture<Void> promise = ctx.channel().attr(NettyHttpConstants.UPGRADE_READY_PROMISE).get();
        if (promise == null) {
            promise = new CompletableFuture<>();
            ctx.channel().attr(NettyHttpConstants.UPGRADE_READY_PROMISE).set(promise);
        }
        try{
            if (promise.isCompletedExceptionally()) {
                return;
            }
            // Remove HTTP handlers that must not see post-101 bytes
            removeIfPresent(p, HttpServerCodec.class);
            removeIfPresent(p, HttpObjectAggregator.class);
            removeIfPresent(p, CRLFValidationHandler.class);
            ProtocolName protocol = ProtocolState.current(ctx.channel());
            if (protocol == ProtocolName.HTTP2
                            || Boolean.TRUE.equals(ctx.channel().attr(NettyHttpConstants.WEBSOCKET_UPGRADE_REQUEST).get())) {
                removeIfPresent(p, TimeoutHandler.class);
            } else {
                // Generic Servlet upgrades may still need the HTTP persistence deadline.
                TimeoutHandler timeoutHandler = p.get(TimeoutHandler.class);
                if (timeoutHandler != null) {
                    timeoutHandler.suspendForUpgrade();
                }
            }
            removeIfPresent(p, WriteTimeoutHandler.class);
            removeIfPresent(p, ReadFlowHandler.class);
            removeIfPresent(p, FlowControlHandler.class);
            removeIfPresent(p, HttpServerKeepAliveHandler.class);

            // Ensure the upgrade handler is present directly before HTTP_DISPATCHER
            NettyServletUpgradeHandler upgrade = p.get(NettyServletUpgradeHandler.class);
            if (upgrade == null) {
                if (p.get("HTTP_DISPATCHER") != null) {
                    p.addBefore("HTTP_DISPATCHER", NettyServletUpgradeHandler.NAME,
                                new NettyServletUpgradeHandler(ctx.channel()));
                } else {
                    p.addLast(NettyServletUpgradeHandler.NAME, new NettyServletUpgradeHandler(ctx.channel()));
                }
                upgrade = p.get(NettyServletUpgradeHandler.class);
            }

            VirtualConnection upgradeConnection = this.link == null ? null : this.link.getVirtualConnection();
            if (upgrade != null && upgradeConnection != null){
                upgrade.setVC(upgradeConnection);
            }

            final ChannelHandlerContext upgCtx = p.context(NettyServletUpgradeHandler.class);
            if (upgCtx != null && upgrade != null) {

                HttpContent early;
                while ((early = this.earlyContents.poll()) != null) {
                    try {
                        final ByteBuf d = early.content();
                        if (d.isReadable()) {
                            upgrade.channelRead(upgCtx, d.retain());
                        }
                    } catch (Exception e) {
                        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                            Tr.debug(tc, "deliver early HttpContent failed: " + e);
                        }
                    } finally {
                        early.release();
                    }
                }

                ByteBuf raw;
                while ((raw = this.earlyUpgradeBytes.poll()) != null) {
                    try {
                        if (raw.isReadable()) {
                            upgrade.channelRead(upgCtx, raw.retain());
                        }
                    } catch (Exception e) {
                        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                            Tr.debug(tc, "deliver early raw bytes failed: " + e);
                        }
                    } finally {
                        raw.release();
                    }
                }

                try {
                    upgrade.channelReadComplete(upgCtx);
                } catch (Exception ignore) {}
            } else {
                throw new IllegalStateException("101 upgrade handler was not installed");
            }

            ctx.channel().attr(NettyHttpConstants.UPGRADED).set(Boolean.TRUE);
            ctx.channel().attr(NettyHttpConstants.HTTP_INPUT_STREAM).set(null);
            if (Boolean.TRUE.equals(ctx.channel().attr(NettyHttpConstants.WEBSOCKET_UPGRADE_REQUEST).getAndSet(null))) {
                ProtocolState.establish(ctx.channel(), NettyHttpConstants.ProtocolName.WEBSOCKET,
                                        ProtocolState.ProtocolSource.WEBSOCKET_UPGRADE);
            }
            try {
                if (upgradeConnection != null) {
                    upgradeConnection.getStateMap().put(TransportConstants.UPGRADED_CONNECTION, "true");
                }
            } catch (Throwable ignore) {
            }

            firePendingAsyncRead(ctx);

            if (ProtocolState.current(ctx.channel()) == NettyHttpConstants.ProtocolName.WEBSOCKET) {
                if (!ctx.channel().config().isAutoRead()) {
                    ctx.channel().config().setAutoRead(true);
                }
            } else {
                if (ctx.channel().config().isAutoRead()) {
                    ctx.channel().config().setAutoRead(false);
                }
            }

            promise.complete(null);
        } catch (RuntimeException | Error failure) {
            promise.completeExceptionally(failure);
            throw failure;
        } finally{
            upgradingNow = false;
        }
    }

    @Override
    public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) throws Exception {
        ByteBuf raw;
        while ((raw = earlyUpgradeBytes.poll()) != null) {
            raw.release();
        }

        if (cause instanceof StreamException) {
            StreamException c = (StreamException) cause;
            failH2Stream(c.streamId(), new EOFException("HTTP/2 stream closed before request body completed."));
            // A completed body belongs to the application reader after handoff.
            // Peer RST cancels the response stream, not its accepted request bytes.
            HttpToHttp2ConnectionHandler handler = ctx.pipeline().get(HttpToHttp2ConnectionHandler.class);
            Http2Connection connection = handler.connection();

            if (cause.getMessage() != null && cause.getMessage().startsWith("Maximum active streams violated for this endpoint")) {
                int maxRefused = config.getH2MaxStreamsRefused();
                if (maxRefused == 0)
                    return;
                int streamsRefused = ctx.channel().attr(NettyHttpConstants.STREAMS_REFUSED).get();
                if (++streamsRefused >= maxRefused) {
                    handler.goAway(ctx, connection.remote().lastStreamCreated(), Http2Error.ENHANCE_YOUR_CALM.code(),
                                   Unpooled.wrappedBuffer("too many client-initiated streams have been refused; closing the connection".getBytes()),
                                   ctx.channel().newPromise());
                } else {
                    ctx.channel().attr(NettyHttpConstants.STREAMS_REFUSED).set(streamsRefused);
                    return;
                }
            } else {
                Http2Stream s = connection.stream(c.streamId());
                if (s != null)
                    s.close();
                return;
            }
        } else if (cause instanceof InvalidRequestMetadataException) {
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(tc, "Closing channel after invalid request metadata: " + cause);
            }
            clearHalfInitializedRequestState();
            HttpToHttp2ConnectionHandler handler = ctx.pipeline().get(HttpToHttp2ConnectionHandler.class);
            if (handler != null) {
                try {
                    handler.goAway(ctx, 0, Http2Error.PROTOCOL_ERROR.code(), Unpooled.EMPTY_BUFFER, ctx.newPromise());
                } catch (Throwable t) {
                    if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                        Tr.debug(tc, "GOAWAY failed after invalid request metadata; closing channel", t);
                    }
                }
            }
            ctx.close();
            return;
        } else if (cause instanceof IllegalArgumentException) {
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(tc, "Ignoring exceptionCaught while decoding request of IllegalArgumentException: " + cause);
            }
            // We assume the IllegalArgumentException comes from the Netty codec. From here we assume that the codecs
            // will still send an http request but with a decoding exception. And we will use that to handle with an 
            // appropriate response. Return for now
            return;
        } else if (cause instanceof ParseException) {
            //Legacy doesnt throw ffdc on processNewInformation
            if (context.channel().attr(NettyHttpConstants.THROW_FFDC).get() != null) {
                context.channel().attr(NettyHttpConstants.THROW_FFDC).set(null);
            } else {
                FFDCFilter.processException(cause, HttpDispatcherHandler.class.getName() + ".exceptionCaught(ChannelHandlerContext, Throwable)", "1", context);
            }
            sendErrorMessage(cause);
            return;
        } else if(cause instanceof TimeoutException){
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(tc, "The connection closed due to idle timeout");
            }
            if (cause instanceof ReadTimeoutException
                && ProtocolState.current(ctx.channel()) != NettyHttpConstants.ProtocolName.HTTP2
                && !ReadFlowHandler.state(ctx.channel()).isResponseInFlight()) {
                sendErrorMessage(StatusCodes.REQ_TIMEOUT, cause).addListener(ChannelFutureListener.CLOSE_ON_FAILURE);
                return;
            }
        } else if(cause instanceof TooLongFrameException || cause instanceof IllegalHttpBodyException) {
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(tc, "exceptionCaught encountered an TooLongFrameException/IllegalHttpBodyException : " + cause);
            }
            sendErrorMessage(StatusCodes.ENTITY_TOO_LARGE, cause);
            return;
        }

        ctx.close();
    }

    private void clearHalfInitializedRequestState() {
        streamingInitialized = false;
        link = null;
        if (queue != null) {
            ByteBuf buf;
            while ((buf = queue.poll()) != null) {
                buf.release();
            }
            queue = null;
        }
        HttpContent early;
        while ((early = earlyContents.poll()) != null) {
            early.release();
        }
        ByteBuf raw;
        while ((raw = earlyUpgradeBytes.poll()) != null) {
            raw.release();
        }
    }

    private ChannelFuture sendErrorMessage(StatusCodes code, Throwable cause) {
        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
            Tr.debug(tc, "Sending a " + code +  " for throwable [" + cause + "]");
        }
        loadErrorPage(code.getHttpError());
        HttpUtil.setKeepAlive(errorResponse, false);
        return this.context.writeAndFlush(errorResponse);
    }

    private void sendErrorMessage(Throwable cause) {
        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
            Tr.debug(tc, "Sending a 400 for throwable [" + cause + "]");
        }
        if (cause instanceof TooLongHttpLineException)
            loadErrorPage(StatusCodes.ENTITY_TOO_LARGE.getHttpError());
        else
            loadErrorPage(StatusCodes.BAD_REQUEST.getHttpError());
        HttpUtil.setKeepAlive(errorResponse, false);
        this.context.writeAndFlush(errorResponse);
    }

    private void loadErrorPage(HttpError error) {
        errorResponse.setStatus(HttpResponseStatus.valueOf(error.getErrorCode()));
        WsByteBuffer[] body = error.getErrorBody();
        if (body != null) {
            errorResponse.replace(Unpooled.wrappedBuffer(WsByteBufferUtils.asByteArray(body)));
            if (HttpUtil.isTransferEncodingChunked(errorResponse))
                HttpUtil.setTransferEncodingChunked(errorResponse, false);
            long bytes = 0;
            for (WsByteBuffer b : body) {
                bytes += b.remaining();
            }
            HttpUtil.setContentLength(errorResponse, bytes);
            return;
        }
        if (HttpUtil.isTransferEncodingChunked(errorResponse))
            HttpUtil.setTransferEncodingChunked(errorResponse, false);
        HttpUtil.setContentLength(errorResponse, 0);

        HttpErrorPageService eps = (HttpErrorPageService) HttpDispatcher.getFramework().lookupService(HttpErrorPageService.class);
        if (eps == null)
            return;

        InetSocketAddress local = (InetSocketAddress) context.channel().localAddress();
        HttpErrorPageProvider provider = eps.access(local.getPort());
        if (provider != null) {
            String host = local.getAddress().getHostName();
            try {
                body = provider.accessPage(host, local.getPort(), null, null);
            } catch (Throwable t) {
                if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                    Tr.debug(tc, "Exception while calling into provider, t=" + t);
                }
            }
            if (body != null) {
                errorResponse.replace(Unpooled.wrappedBuffer(WsByteBufferUtils.asByteArray(body)));
                if (HttpUtil.isTransferEncodingChunked(errorResponse))
                    HttpUtil.setTransferEncodingChunked(errorResponse, false);
                long bytes = 0;
                for (WsByteBuffer b : body) {
                    bytes += b.remaining();
                }
                HttpUtil.setContentLength(errorResponse, body.length);
            }
        }
    }

    public void newRequest(ChannelHandlerContext ctx, FullHttpRequest request) {
        RequestMetadata requestMetadata = RequestMetadata.capture(ctx.channel(), request);

        HttpDispatcherLink link = new HttpDispatcherLink();
        if (ctx.channel().hasAttr(NettyHttpConstants.CONTENT_LENGTH)) {
            ctx.channel().attr(NettyHttpConstants.CONTENT_LENGTH).set(null);
        }
        int num = ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).get();
        ctx.channel().attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).set(num + 1);
        link.init(ctx, request, config, requestMetadata);
        link.ready();
    }

    private static void clearPerRequestAttrs(ChannelHandlerContext ctx) {
        boolean asyncStreamRead =
            Boolean.TRUE.equals(ctx.channel().attr(NettyHttpConstants.ASYNC_STREAM_READ).get());
        if (!asyncStreamRead && AsyncReadDispatchState.forChannel(ctx.channel()).clearIfIdle()) {
            ctx.channel().attr(NettyHttpConstants.INPUT_SHUTDOWN_PENDING).set(Boolean.FALSE);
            ctx.channel().attr(NettyHttpConstants.ASYNC_STREAM_READ).set(Boolean.FALSE);
        }
        ctx.channel().attr(NettyHttpConstants.HTTP_INPUT_STREAM).set(null);
        if (ctx.channel().hasAttr(NettyHttpConstants.CONTENT_LENGTH)) {
            ctx.channel().attr(NettyHttpConstants.CONTENT_LENGTH).set(null);
        }
    }

    @Override
    public void channelInactive(ChannelHandlerContext context) throws Exception {

        upgradingNow = false;
        for (Integer streamId : new java.util.ArrayList<>(h2Streams.keySet())) {
            failH2Stream(streamId, new EOFException("Channel closed before HTTP/2 request body completed."));
        }
        // A completed body already transferred to an application reader remains
        // readable after connection loss. The application closes its file at EOF
        // or on partial-read close; the shared owner retains its quota meanwhile.
        h2SealedBodies.clear();

        //If there was an upgrade promise, we need to fail it.
        CompletableFuture<Void> promise = context.channel().attr(NettyHttpConstants.UPGRADE_READY_PROMISE).getAndSet(null);
        if (promise != null && !promise.isDone()) {
            promise.completeExceptionally(new IllegalStateException("Upgrade promise failed due to channel being closed."));
        }
        
        postFlipDrainerInstalled.set(false);
        // Rease any buffered upgraded bytes on close
        ByteBuf upgradeBytes;
        while((upgradeBytes = earlyUpgradeBytes.poll()) != null) {
            upgradeBytes.release();
        }
        // Release any buffered content
        HttpContent content;
        while((content = earlyContents.poll()) != null) {
            content.release();
        }

        AsyncReadDispatchState asyncReadState = AsyncReadDispatchState.forChannel(context.channel());
        Throwable lifecycleFailure = null;
        try {
            if (queue != null && queue.isEosSignaled()) {
                asyncReadState.signal();
            } else {
                asyncReadState.fail();
            }
        } catch (Throwable t) {
            lifecycleFailure = t;
        }

        // Channel closed while request body was still in flight: signal an error so
        // any thread blocked in BodyQueue.awaitChange() unblocks immediately. The
        // forced-close path that used to signal EOS here has been removed; a genuine
        // premature close is always an error from the body reader's perspective.
        try {
            if (queue != null && !queue.isEosSignaled()) {
                context.channel().attr(NettyHttpConstants.INPUT_SHUTDOWN_PENDING).set(Boolean.TRUE);
                queue.signalError(new EOFException("Channel closed before request body completed."));
            }
        } catch (Throwable t) {
            lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
        }
        try {
            clearPerRequestAttrs(context);
        } catch (Throwable t) {
            lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
        }
        try {
            super.channelInactive(context);
        } catch (Throwable t) {
            lifecycleFailure = mergeLifecycleFailure(lifecycleFailure, t);
        }
        rethrowLifecycleFailure(lifecycleFailure);
    }

    private static Throwable mergeLifecycleFailure(Throwable primary, Throwable next) {
        if (primary == null)
            return next;
        if (primary != next)
            primary.addSuppressed(next);
        return primary;
    }

    private static void rethrowLifecycleFailure(Throwable failure) throws Exception {
        if (failure == null)
            return;
        if (failure instanceof Exception)
            throw (Exception) failure;
        if (failure instanceof Error)
            throw (Error) failure;
        throw new RuntimeException(failure);
    }

    private static void removeIfPresent(ChannelPipeline pipeline, Class<? extends ChannelHandler> handlerType) {
        try {
            ChannelHandler h = pipeline.get(handlerType);
            if (h != null)
                pipeline.remove(handlerType);
        } catch (Throwable ignore) {
        }
    }

    private static void removeIfPresent(ChannelPipeline pipeline, String name) {
        try {
            if (pipeline.context(name) != null)
                pipeline.remove(name);
        } catch (Throwable ignore) {
        }
    }

    public static final class Upgrade101CommittedEvent {
        @Override
        public String toString() {
            return "UPGRADE_101_COMMITTED";
        }
    }

    public static final Upgrade101CommittedEvent UPGRADE_101_COMMITTED_EVENT = new Upgrade101CommittedEvent();

    private void flushParkedToUpgrade(ChannelHandlerContext upgCtx) throws Exception {
        if (upgCtx == null)
            return;
        final NettyServletUpgradeHandler upgrade = (NettyServletUpgradeHandler) upgCtx.handler();

        int ec = 0, eu = 0;

        HttpContent early;
        while ((early = this.earlyContents.poll()) != null) {
            try {
                ByteBuf d = early.content();
                if (d.isReadable()) {
                    upgrade.channelRead(upgCtx, d.retain());
                    ec++;
                }
            } finally {
                early.release();
            }
        }
        ByteBuf raw;
        while ((raw = this.earlyUpgradeBytes.poll()) != null) {
            try {
                if (raw.isReadable()) {
                    upgrade.channelRead(upgCtx, raw.retain());
                    eu++;
                }
            } finally {
                raw.release();
            }
        }
        try {
            upgrade.channelReadComplete(upgCtx);
        } catch (Exception ignore) {
        }
    }

    private void deliverToUpgradeOrPark(ChannelHandlerContext ctx, ByteBuf buf) {

        ChannelHandlerContext upgCtx = ctx.pipeline().context(NettyServletUpgradeHandler.class);
        if (upgCtx != null) {
            final NettyServletUpgradeHandler upgrade = (NettyServletUpgradeHandler) upgCtx.handler();
            try {
                upgrade.channelRead(upgCtx, buf.retain());
            } catch (Exception ignore) {
            }
            try {
                upgrade.channelReadComplete(upgCtx);
            } catch (Exception ignore) {
            }
            return;
        }

        earlyUpgradeBytes.add(buf.retainedSlice(buf.readerIndex(), buf.readableBytes()));

        if (postFlipDrainerInstalled.compareAndSet(false, true)) {
            CompletableFuture<Void> pr = ctx.channel().attr(NettyHttpConstants.UPGRADE_READY_PROMISE).get();
            if (pr == null) {
                pr = new CompletableFuture<>();
                ctx.channel().attr(NettyHttpConstants.UPGRADE_READY_PROMISE).set(pr);
            }
            final CompletableFuture<Void> waiter = pr;
            waiter.whenComplete((v, t) -> {
                ctx.executor().execute(() -> {
                    try {
                        if(!ctx.channel().isActive()){
                            return; //Channel inactive will release the buffers
                        }
                        ChannelHandlerContext u = ctx.pipeline().context(NettyServletUpgradeHandler.class);
                        if (u != null)
                            flushParkedToUpgrade(u);
                    } catch (Exception ignore) {
                        // Preserve best-effort delivery of bytes parked before the pipeline switch.
                    } finally {
                        postFlipDrainerInstalled.set(false);
                    }
                });
            });
        }
    }

    public void putStream(String streamId, HttpInputStream stream){
        streamMap.put(streamId, stream);
    }

    public HttpInputStream getStream(String streamId){
        return streamMap.get(streamId);
    }

    public HttpInputStream removeStream(String streamId){
        return streamMap.remove(streamId);
    }

    private void setUpgradeReadyPromise(ChannelHandlerContext context){
        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
            Tr.debug(tc,"setUpgradeReadyPromise");
        }
        CompletableFuture<Void> promise = context.attr(NettyHttpConstants.UPGRADE_READY_PROMISE).get();
        if(promise == null){
            context.attr(NettyHttpConstants.UPGRADE_READY_PROMISE).set(new CompletableFuture<>());
        }
    }

    private void firePendingAsyncRead(ChannelHandlerContext ctx) {
        AsyncReadDispatchState.forChannel(ctx.channel()).signal();
    }

    private void firePendingAsyncReadError(ChannelHandlerContext ctx) {
        AsyncReadDispatchState.forChannel(ctx.channel()).fail();
    }
}
