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

import com.ibm.ws.http.channel.internal.h2spool.H2SpoolProvider;
import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources;
import com.ibm.ws.http.channel.internal.h2spool.H2SpoolChannelState;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.http.dispatcher.internal.HttpDispatcher;
import com.ibm.ws.http.netty.NettyHttpChannelConfig;
import com.ibm.ws.http.netty.NettyHttpConstants.ProtocolName;
import com.ibm.ws.http.netty.ProtocolState;
import com.ibm.ws.http.netty.ProtocolState.ProtocolSource;
import com.ibm.ws.http.netty.pipeline.CRLFValidationHandler;
import com.ibm.ws.http.netty.pipeline.HttpPipelineInitializer;
import com.ibm.ws.http.netty.pipeline.inbound.HttpDispatcherHandler;
import com.ibm.ws.http.netty.pipeline.inbound.read.ReadFlowHandler;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOption;
import io.netty.handler.codec.http.HttpServerKeepAliveHandler;
import io.netty.handler.codec.http2.HttpToHttp2ConnectionHandler;
import io.netty.handler.flow.FlowControlHandler;
import io.netty.handler.ssl.ApplicationProtocolNames;
import io.netty.handler.ssl.ApplicationProtocolNegotiationHandler;
import io.openliberty.http.netty.quiesce.QuiesceStrategy;
import io.openliberty.http.netty.timeout.TimeoutHandler;
import io.openliberty.netty.internal.impl.QuiesceHandler;

/**
 * ALPN Handler for negotiating what protocol to use for SSL negotiation
 */
public class LibertyNettyALPNHandler extends ApplicationProtocolNegotiationHandler {

    private static final TraceComponent tc = Tr.register(LibertyNettyALPNHandler.class);

    public static final String NAME = "libertyALPNHandler";

    private final NettyHttpChannelConfig httpConfig;

    /**
     * Default to HTTP 1.1
     */
    public LibertyNettyALPNHandler(NettyHttpChannelConfig httpConfig) {
        super(ApplicationProtocolNames.HTTP_1_1);
        this.httpConfig = httpConfig;
    }

    @Override
    protected void configurePipeline(ChannelHandlerContext ctx, String protocol) throws Exception {
        if (ApplicationProtocolNames.HTTP_2.equals(protocol)) {
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(this, tc, "Configuring pipeline with HTTP 2 for incoming connection " + ctx.channel());
            }
            H2SpoolProvider provider = Boolean.TRUE.equals(ctx.channel().attr(H2SpoolChannelState.ORDINARY_ENABLED).get())
                            ? HttpDispatcher.currentH2SpoolProvider() : null;
            H2SpoolResources.ConnectionScope ordinaryScope;
            try {
                ordinaryScope = provider == null ? null : provider.openConnection();
            } catch (IllegalStateException closed) {
                ordinaryScope = null;
            }
            // Release the connection scope if H2 handler setup fails.
            try {
                LibertyUpgradeCodec codec = new LibertyUpgradeCodec(httpConfig, ctx.channel(), ordinaryScope);
                LibertyUpgradeCodec.H2Stack stack = codec.buildHttp2Stack(httpConfig, ctx.channel());
                ctx.pipeline().addAfter(LibertyNettyALPNHandler.NAME, null, stack.gate);
                ctx.pipeline().addAfter(ctx.pipeline().context(stack.gate).name(), null, stack.handler);
            } catch (Exception | Error failure) {
                if (ordinaryScope != null) {
                    ordinaryScope.close();
                }
                throw failure;
            }

            if (ctx.pipeline().get(TimeoutHandler.class) == null) {
                TimeoutHandler h = new TimeoutHandler(httpConfig);

                ctx.pipeline().addBefore(HttpDispatcherHandler.NAME, TimeoutHandler.NAME, h);
            }
            // The H2 topology is installed before the protocol state is published.
            ProtocolState.establish(ctx.channel(), ProtocolName.HTTP2, ProtocolSource.ALPN_HTTP2);

            QuiesceHandler quiesceHandler = ctx.pipeline().get(QuiesceHandler.class);
            if (quiesceHandler != null) {
                quiesceHandler.setQuiesceTask(QuiesceStrategy.HTTP2_GOAWAY.getTask());
            }

            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(this, tc, "Configured pipeline with " + ctx.pipeline().names());
            }
            return;
        }
        if (ApplicationProtocolNames.HTTP_1_1.equals(protocol)) {
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(this, tc, "Configuring pipeline with HTTP 1.1 for incoming connection " + ctx.channel());
            }
            ctx.pipeline().addAfter(LibertyNettyALPNHandler.NAME, HttpPipelineInitializer.NETTY_HTTP_SERVER_CODEC,
                                    HttpPipelineInitializer.newHttpServerCodec(httpConfig));

            if(ctx.pipeline().get(ReadFlowHandler.class) == null) {
                ctx.pipeline().addAfter(HttpPipelineInitializer.NETTY_HTTP_SERVER_CODEC, ReadFlowHandler.NAME, ReadFlowHandler.INSTANCE);
            }

            if(ctx.pipeline().get(TimeoutHandler.class)==null){
                TimeoutHandler h = new TimeoutHandler(httpConfig);
                ctx.pipeline().addAfter(HttpPipelineInitializer.NETTY_HTTP_SERVER_CODEC, TimeoutHandler.NAME, h);
            }
            ctx.pipeline().addBefore(HttpPipelineInitializer.NETTY_HTTP_SERVER_CODEC, HttpPipelineInitializer.CRLF_VALIDATION_HANDLER, CRLFValidationHandler.INSTANCE);
            ctx.pipeline().addAfter(HttpPipelineInitializer.NETTY_HTTP_SERVER_CODEC, HttpPipelineInitializer.HTTP_KEEP_ALIVE_HANDLER_NAME, new HttpServerKeepAliveHandler());
            if(ctx.pipeline().get(FlowControlHandler.class) == null){
                ctx.pipeline().addAfter(HttpPipelineInitializer.NETTY_HTTP_SERVER_CODEC, HttpPipelineInitializer.FLOW_CONTROL_HANDLER_NAME, new FlowControlHandler());
            }
            // Turn on half closure for H1
            ctx.channel().config().setOption(ChannelOption.ALLOW_HALF_CLOSURE, true);
            ctx.channel().config().setAutoRead(false);
            ProtocolState.establish(ctx.channel(), ProtocolName.HTTP1, ProtocolSource.ALPN_HTTP1);
            if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
                Tr.debug(this, tc, "Configured pipeline with " + ctx.pipeline().names());
            }
            return;
        }
        if (TraceComponent.isAnyTracingEnabled() && tc.isDebugEnabled()) {
            Tr.debug(this, tc, "Pipeline unconfigured for protocol " + protocol);
        }
        throw new IllegalStateException("unknown protocol: " + protocol);
    }

}
