/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.dispatcher.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Collections;
import java.util.concurrent.ExecutorService;

import org.junit.Test;

import com.ibm.ws.http.netty.NettyHttpChannelConfig;
import com.ibm.ws.http.netty.NettyHttpConstants;
import com.ibm.ws.http.netty.ProtocolState;
import com.ibm.ws.http.netty.pipeline.http2.LibertyInboundHttp2ToHttpAdapter;
import com.ibm.ws.http.netty.pipeline.inbound.HttpDispatcherHandler;
import com.ibm.ws.http2.GrpcServletServices;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http2.DefaultHttp2Connection;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.HttpToHttp2ConnectionHandler;

/** A completed H3 owner must not remain in the parent connection lookup. */
public class H2GrpcParentLookupRetentionTests {
    @Test
    public void completedGrpcStreamDoesNotRemainInParentLookup() throws Exception {
        HttpDispatcher owner = new HttpDispatcher();
        owner.setExecutorService(mock(ExecutorService.class));
        owner.activate(Collections.emptyMap());
        GrpcServletServices.addServletGrpcService("codec.OwnerStreaming", "/codec", getClass(), "h3-map-probe");

        DefaultHttp2Connection connection = new DefaultHttp2Connection(true);
        HttpToHttp2ConnectionHandler encoder = mock(HttpToHttp2ConnectionHandler.class);
        when(encoder.connection()).thenReturn(connection);
        NettyHttpChannelConfig config = new NettyHttpChannelConfig.NettyConfigBuilder().build();
        HttpDispatcherHandler dispatcher = new HttpDispatcherHandler(config);
        EmbeddedChannel channel = new AddressedEmbeddedChannel(new ChannelInboundHandlerAdapter(), dispatcher, encoder);
        try {
            ProtocolState.establish(channel, NettyHttpConstants.ProtocolName.HTTP2,
                            ProtocolState.ProtocolSource.H2C_PRIOR_KNOWLEDGE);
            ChannelHandlerContext context = channel.pipeline().firstContext();
            LibertyInboundHttp2ToHttpAdapter adapter = new TestAdapter(connection, channel, config);
            connection.remote().createStream(3, false);
            adapter.onHeadersRead(context, 3, new DefaultHttp2Headers()
                            .method("POST").scheme("http").authority("localhost")
                            .path("/codec.OwnerStreaming/Exchange").add("content-type", "application/grpc"),
                            0, false);
            ByteBuf data = Unpooled.wrappedBuffer(new byte[] { 1 });
            try {
                adapter.onDataRead(context, 3, data, 0, false);
            } finally {
                data.release();
            }
            channel.checkException();
            assertTrue(channel.isOpen());
            assertEquals(Integer.valueOf(1), channel.attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).get());
            ByteBuf end = Unpooled.buffer(0);
            try {
                adapter.onDataRead(context, 3, end, 0, true);
            } finally {
                end.release();
            }
            assertTrue(channel.isOpen());
            assertNull("completed H3 body remained in connection lookup", dispatcher.getStream("3"));
        } finally {
            connection.close(channel.newPromise());
            channel.finishAndReleaseAll();
            GrpcServletServices.removeServletGrpcService("codec.OwnerStreaming", "h3-map-probe");
            owner.deactivate(Collections.emptyMap(), 0);
        }
    }

    private static final class TestAdapter extends LibertyInboundHttp2ToHttpAdapter {
        TestAdapter(DefaultHttp2Connection connection, EmbeddedChannel channel, NettyHttpChannelConfig config) {
            super(connection, 1024, false, false, channel, config);
        }
    }

    private static final class AddressedEmbeddedChannel extends EmbeddedChannel {
        AddressedEmbeddedChannel(ChannelHandler... handlers) {
            super(handlers);
        }

        @Override
        protected SocketAddress localAddress0() {
            return new InetSocketAddress("127.0.0.1", 8080);
        }

        @Override
        protected SocketAddress remoteAddress0() {
            return new InetSocketAddress("127.0.0.1", 12345);
        }
    }
}
