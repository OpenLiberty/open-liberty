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

import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources;
import com.ibm.ws.http.channel.internal.h2spool.H2SpoolChannelState;

import java.util.Collection;
import java.util.Collections;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.ffdc.FFDCFilter;
import com.ibm.ws.http.channel.h2internal.Constants;
import com.ibm.ws.http.channel.internal.HttpChannelConfig;
import com.ibm.ws.http.channel.internal.HttpMessages;
import com.ibm.ws.http.netty.NettyHttpConstants;
import com.ibm.ws.http.netty.NettyHttpConstants.ProtocolName;
import com.ibm.ws.http.netty.ProtocolState;
import com.ibm.ws.http.netty.ProtocolState.ProtocolSource;
import com.ibm.ws.http.netty.pipeline.HttpPipelineInitializer;

import io.netty.channel.Channel;
import io.netty.channel.ChannelFuture;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPromise;
import io.netty.handler.codec.http.FullHttpRequest;
import io.netty.handler.codec.http.HttpHeaders;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpServerCodec;
import io.netty.handler.codec.http.HttpServerUpgradeHandler;
import io.netty.handler.codec.http.HttpServerUpgradeHandler.UpgradeCodec;
import io.netty.handler.codec.http.HttpServerUpgradeHandler.UpgradeCodecFactory;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http2.CleartextHttp2ServerUpgradeHandler;
import io.netty.handler.codec.http2.DecoratingHttp2ConnectionEncoder;
import io.netty.handler.codec.http2.DefaultHttp2Connection;
import io.netty.handler.codec.http2.DefaultHttp2ConnectionDecoder;
import io.netty.handler.codec.http2.DefaultHttp2ConnectionEncoder;
import io.netty.handler.codec.http2.DefaultHttp2FrameReader;
import io.netty.handler.codec.http2.DefaultHttp2FrameWriter;
import io.netty.handler.codec.http2.DefaultHttp2LocalFlowController;
import io.netty.handler.codec.http2.Http2CodecUtil;
import io.netty.handler.codec.http2.Http2ConnectionEncoder;
import io.netty.handler.codec.http2.Http2ControlFrameLimitEncoder;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2FrameReader;
import io.netty.handler.codec.http2.Http2HeadersEncoder;
import io.netty.handler.codec.http2.Http2LifecycleManager;
import io.netty.handler.codec.http2.Http2ServerUpgradeCodec;
import io.netty.handler.codec.http2.Http2Settings;
import io.netty.handler.codec.http2.HttpConversionUtil;
import io.netty.handler.codec.http2.HttpToHttp2ConnectionHandler;
import io.netty.handler.codec.http2.HttpToHttp2ConnectionHandlerBuilder;
import io.netty.handler.codec.http2.LibertyDefaultHttp2HeadersDecoder;
import io.netty.util.AsciiString;
import io.netty.util.ReferenceCountUtil;
import io.openliberty.http.netty.quiesce.QuiesceStrategy;
import io.openliberty.netty.internal.impl.QuiesceHandler;

/**
 * Implementation of {@link UpgradeCodecFactory} for Liberty specific functionality
 * when upgrading from HTTP 1.1 to HTTP 2.0 on a clear text connection.
 */
public class LibertyUpgradeCodec implements UpgradeCodecFactory {

    private static final TraceComponent tc = Tr.register(LibertyUpgradeCodec.class, HttpMessages.HTTP_TRACE_NAME, HttpMessages.HTTP_BUNDLE);

    private final HttpChannelConfig httpConfig;
    private final Channel channel;
    private final H2SpoolResources.ConnectionScope ordinaryResources;
    private boolean scopeCloseListenerRegistered;

    /**
     * Helper method for creating H2C Upgrade handler
     */
    public static CleartextHttp2ServerUpgradeHandler createCleartextUpgradeHandler(HttpChannelConfig httpConfig, Channel channel) {
        return createCleartextUpgradeHandler(httpConfig, channel,
                        channel.attr(H2SpoolChannelState.ORDINARY_SCOPE).getAndSet(null));
    }

    static CleartextHttp2ServerUpgradeHandler createCleartextUpgradeHandler(HttpChannelConfig httpConfig, Channel channel,
                                                                                   H2SpoolResources.ConnectionScope ordinaryResources) {
        HttpServerCodec sourceCodec = HttpPipelineInitializer.newHttpServerCodec(httpConfig);
        LibertyUpgradeCodec codec = new LibertyUpgradeCodec(httpConfig, channel, ordinaryResources);
        H2Stack prior = codec.buildHttp2Stack(httpConfig, channel);
        int maxContentlength = (httpConfig.getMessageSizeLimit() >= Integer.MAX_VALUE || httpConfig.getMessageSizeLimit() < 0) ? Integer.MAX_VALUE : (int) httpConfig.getMessageSizeLimit();
        final HttpServerUpgradeHandler upgradeHandler = new Http11OnlyUpgradeHandler(sourceCodec, codec, maxContentlength);
        return new CleartextHttp2ServerUpgradeHandler(sourceCodec, upgradeHandler, new PriorKnowledgeInstaller(prior));
    }

    /** Netty's final Cleartext handler installs its supplied handler inline. */
    private static final class PriorKnowledgeInstaller extends ChannelInboundHandlerAdapter {
        private final H2Stack stack;

        PriorKnowledgeInstaller(H2Stack stack) {
            this.stack = stack;
        }

        @Override
        public void handlerAdded(ChannelHandlerContext ctx) {
            ctx.pipeline().addBefore(ctx.name(), null, stack.gate);
            ctx.pipeline().replace(this, null, stack.handler);
        }
    }

    static final class H2Stack {
        final HttpToHttp2ConnectionHandler handler;
        final H2ReadGate gate;

        H2Stack(HttpToHttp2ConnectionHandler handler, H2ReadGate gate) {
            this.handler = handler;
            this.gate = gate;
        }
    }

    public LibertyUpgradeCodec(HttpChannelConfig httpConfig, Channel channel) {
        this(httpConfig, channel, null);
    }

    LibertyUpgradeCodec(HttpChannelConfig httpConfig, Channel channel, H2SpoolResources.ConnectionScope ordinaryResources) {
        super();
        this.httpConfig = httpConfig;
        this.channel = channel;
        // Only this connection's scope closes with the channel; the aggregate owner spans channels.
        this.ordinaryResources = ordinaryResources;
    }

    @Override
    public UpgradeCodec newUpgradeCodec(CharSequence protocol) {
        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
            Tr.debug(this, tc, "New upgrade codec called for protocol " + protocol);
        }
        if (AsciiString.contentEquals(Http2CodecUtil.HTTP_UPGRADE_PROTOCOL_NAME, protocol)) {
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(this, tc, "Valid h2c protocol, setting up http2 clear text " + protocol);
            }
            H2Stack stack = buildHttp2Stack(httpConfig, channel);
            HttpToHttp2ConnectionHandler handler = stack.handler;
            return new Http2ServerUpgradeCodec(handler) {
                @Override
                public void upgradeTo(ChannelHandlerContext ctx, FullHttpRequest request) {
                    // Call upgrade
                    super.upgradeTo(ctx, request);
                    ctx.pipeline().addBefore(ctx.pipeline().context(handler).name(), null, stack.gate);
                    // Successful topology installation is the trusted h2c transition boundary.
                    ProtocolState.establish(ctx.channel(), ProtocolName.HTTP2,
                                            ProtocolSource.H2C_UPGRADE);
                    // Set as stream 1 as defined in RFC
                    request.headers().set(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), 1);
                    if (Constants.SPEC_INITIAL_WINDOW_SIZE != httpConfig.getH2ConnectionWindowSize()) {
                        // window update sets the difference between what the client has (default) and the new value.
                        int updateSize = httpConfig.getH2ConnectionWindowSize() - Constants.SPEC_INITIAL_WINDOW_SIZE;
                        try {
                             ((DefaultHttp2LocalFlowController) handler.decoder().flowController()).incrementWindowSize(handler.decoder().connection().connectionStream(),
                                                                                                                       updateSize);
                        } catch (Http2Exception e) {
                            ctx.fireExceptionCaught(e);
                        }
                    }
                    // Send settings frame in advance
                    ctx.flush();
                    // Forward request to dispatcher
                    ctx.fireChannelRead(ReferenceCountUtil.retain(request));
                };
            };

        } else if (AsciiString.contentEqualsIgnoreCase("websocket", protocol)) {
            // WebSocket upgrade detected
            return new UpgradeCodec() {
                @Override
                public void upgradeTo(ChannelHandlerContext ctx, FullHttpRequest request) {
                    ctx.fireChannelRead(ReferenceCountUtil.retain(request));
                    QuiesceHandler quiesceHandler = ctx.pipeline().get(QuiesceHandler.class);
                    if (quiesceHandler != null) {
                        quiesceHandler.setQuiesceTask(QuiesceStrategy.WEBSOCKET_CLOSE.getTask());
                    }
                }

                @Override
                public boolean prepareUpgradeResponse(ChannelHandlerContext ctx, FullHttpRequest upgradeRequest, HttpHeaders upgradeHeaders) {
                    ctx.channel().attr(NettyHttpConstants.WEBSOCKET_UPGRADE_REQUEST).set(Boolean.TRUE);
                    //Abort upgrade, pass through inbound pipeline like no upgrade was performed.
                    return false;
                }

                @Override
                public Collection<CharSequence> requiredUpgradeHeaders() {
                    //Delegated to HTTPDispatcher
                    return Collections.emptyList();
                };
            }; 
            
        }else {
                
            
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(this, tc, "Returning null since no valid protocol was found: " + protocol);
            }
            return null;
        }
    }

    HttpToHttp2ConnectionHandler buildHttp2ConnectionHandler(HttpChannelConfig httpConfig, Channel channel) {
        return buildHttp2ConnectionHandler(httpConfig, channel, null);
    }

    H2Stack buildHttp2Stack(HttpChannelConfig httpConfig, Channel channel) {
        H2ReadGate gate = new H2ReadGate();
        return new H2Stack(buildHttp2ConnectionHandler(httpConfig, channel, gate), gate);
    }

    private HttpToHttp2ConnectionHandler buildHttp2ConnectionHandler(HttpChannelConfig httpConfig, Channel channel,
                                                                     H2ReadGate ingressGate) {
        DefaultHttp2Connection connection = new DefaultHttp2Connection(true);
        // Netty's inherited FullHttpMessage path remains int-bounded. An injected
        // resource owner enables the ordinary long-body spool in the listener.
        long maxContentLength = httpConfig.getMessageSizeLimit();
        Http2Settings initialSettings = new Http2Settings().maxConcurrentStreams(httpConfig.getH2MaxConcurrentStreams()).maxFrameSize(httpConfig.getH2MaxFrameSize());
        if (httpConfig.getH2SettingsInitialWindowSize() != Constants.SPEC_INITIAL_WINDOW_SIZE)
            initialSettings.initialWindowSize(httpConfig.getH2SettingsInitialWindowSize());
        LibertyInboundHttp2ToHttpAdapter listener = new LibertyInboundHttp2ToHttpAdapter(connection, maxContentLength,
                        false, false, channel, httpConfig, ordinaryResources);
        if (ingressGate != null) {
            listener.requireIngressAdmission();
        }
        // h2c can build one handler for prior knowledge and another on Upgrade.
        if (ordinaryResources != null && !scopeCloseListenerRegistered) {
            scopeCloseListenerRegistered = true;
            channel.closeFuture().addListener(future -> ordinaryResources.close().whenComplete((ignored, failure) -> {
                if (failure != null) {
                    FFDCFilter.processException(failure, LibertyUpgradeCodec.class.getName() + ".closeH2SpoolConnection", "1");
                }
            }));
        }

        // A stalled request must not use up the shared connection window. Netty
        // refills connection credit on receipt while each stream retains its own
        // consumption accounting until its body owner settles the DATA bytes.
        connection.local().flowController(new DefaultHttp2LocalFlowController(connection,
                        DefaultHttp2LocalFlowController.DEFAULT_WINDOW_UPDATE_RATIO, true));

        // Create encoder with same configuration as builder would
        DefaultHttp2FrameWriter frameWriter = new DefaultHttp2FrameWriter(Http2HeadersEncoder.NEVER_SENSITIVE, true);
        DefaultHttp2ConnectionEncoder defaultEncoder = new DefaultHttp2ConnectionEncoder(
            connection, 
            frameWriter
        );
        Http2ConnectionEncoder wrappedEncoder = new Http2ControlFrameLimitEncoder(defaultEncoder, Http2CodecUtil.DEFAULT_MAX_QUEUED_CONTROL_FRAMES);

        // Wrap with millisecond tracking for Liberty logic reusing the listener as the tracker
        wrappedEncoder = new LibertyResetEncoderWrapper(
            wrappedEncoder,
            listener
        );

        // Create default decoder with reader using Liberty HTTP options
        Http2FrameReader frameReader = new DefaultHttp2FrameReader(
                new LibertyDefaultHttp2HeadersDecoder(
                    true,
                    Long.MAX_VALUE,
                    httpConfig.getH2MaxHeaderBlockSize(),
                    httpConfig.getLimitOfFieldSize(),
                    httpConfig.getLimitOnNumberOfHeaders()
                    )
                );
        if (ingressGate != null) {
            frameReader = new H2IngressFrameReader(frameReader, listener, ingressGate);
        }
        DefaultHttp2ConnectionDecoder defaultDecoder = new DefaultHttp2ConnectionDecoder(
            connection,
            wrappedEncoder,
            frameReader
            );

        // Build with custom encoder
        HttpToHttp2ConnectionHandler handler = new HttpToHttp2ConnectionHandlerBuilder()
            .frameListener(listener)
            .initialSettings(initialSettings)
            .decoderEnforceMaxRstFramesPerWindow(0, 0) // Force disable since logic is already done in custom listener
            .codec(defaultDecoder, wrappedEncoder)
            .build();

        if (!httpConfig.getH2LimitWindowUpdateFrames()) {
            // Execute this in event loop due to assertions
            channel.eventLoop().execute(() -> {
                ((DefaultHttp2LocalFlowController) handler.decoder().flowController()).windowUpdateRatio(0.99999f);
                try {
                    ((DefaultHttp2LocalFlowController) handler.decoder().flowController()).windowUpdateRatio(connection.connectionStream(), 0.9999f);
                } catch (Http2Exception e) {
                    Tr.warning(tc, "netty.h2.window.ratio.error", e.getMessage());
                }
            });
        }
        return handler;
    }

    private class LibertyResetEncoderWrapper extends DecoratingHttp2ConnectionEncoder {
        private final ResetFrameTracker tracker;
        private Http2LifecycleManager lifecycleManager;
        
        public LibertyResetEncoderWrapper(Http2ConnectionEncoder delegate, ResetFrameTracker libertyAdapter) {
            super(delegate);
            this.tracker = libertyAdapter;
        }

        @Override
        public void lifecycleManager(Http2LifecycleManager lifecycleManager) {
            this.lifecycleManager = lifecycleManager;
            super.lifecycleManager(lifecycleManager);
        }
        
        @Override
        public ChannelFuture writeRstStream(ChannelHandlerContext ctx, int streamId, 
                                            long errorCode, ChannelPromise promise) {
            ChannelFuture future = super.writeRstStream(ctx, streamId, errorCode, promise);
            if (tracker.isResetTrackingEnabled()) {
                tracker.incrementResetCount();
                if (tracker.isResetsInTimeExceeded() && !connection().goAwaySent()) {
                    lifecycleManager.onError(ctx, true, LibertyInboundHttp2ToHttpAdapter.RST_FRAME_RATE_EXCEEDED);
                }
            }
            return future;
        }
    }

    /**
     * Restricts HTTP Upgrade processing to HTTP/1.1 requests. Requests with another
     * decoded HTTP version fall through to HTTP/1 handling, where the dispatcher
     * applies the supported-version policy.
     */
    private static final class Http11OnlyUpgradeHandler extends HttpServerUpgradeHandler {

        Http11OnlyUpgradeHandler(SourceCodec sourceCodec, UpgradeCodecFactory factory, int maxContentLength) {
            super(sourceCodec, factory, maxContentLength);
        }

        @Override
        protected boolean shouldHandleUpgradeRequest(HttpRequest request) {
            return HttpVersion.HTTP_1_1.equals(request.protocolVersion());
        }
    }

}
