/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.netty.pipeline.http2;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import com.ibm.ws.http.channel.internal.HttpChannelConfig;
import com.ibm.ws.http2.GrpcServletServices;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http2.DefaultHttp2Connection;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.handler.codec.http2.Http2Exception.StreamException;
import io.netty.handler.codec.http2.Http2Headers;

/** Registered gRPC delivery and terminal events stay with their owning HTTP/2 stream. */
public class H2GrpcStreamOwnerTests {
    private EmbeddedChannel channel;
    private DefaultHttp2Connection connection;
    private LibertyInboundHttp2ToHttpAdapter adapter;
    private ChannelHandlerContext context;

    @Before
    public void setUp() {
        GrpcServletServices.addServletGrpcService("codec.UnitStreaming", "/codec", getClass(), "h3-probe");
        channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        context = channel.pipeline().firstContext();
        connection = new DefaultHttp2Connection(true);
        adapter = new LibertyInboundHttp2ToHttpAdapter(connection, 1024, false, false,
                        channel, new HttpChannelConfig());
    }

    @After
    public void tearDown() {
        connection.close(channel.newPromise());
        channel.finishAndReleaseAll();
        GrpcServletServices.removeServletGrpcService("codec.UnitStreaming", "h3-probe");
    }

    private void headers(int streamId, boolean grpc) throws Exception {
        connection.remote().createStream(streamId, false);
        Http2Headers headers = new DefaultHttp2Headers()
                        .method("POST").scheme("http").authority("localhost")
                        .path(grpc ? "/codec.UnitStreaming/Exchange" : "/ordinary");
        if (grpc) {
            headers.add("content-type", "application/grpc");
        }
        adapter.onHeadersRead(context, streamId, headers, 0, false);
    }

    private int data(int streamId, int length, boolean endStream) throws Exception {
        ByteBuf bytes = Unpooled.buffer(length).writeZero(length);
        try {
            return adapter.onDataRead(context, streamId, bytes, 0, endStream);
        } finally {
            bytes.release();
        }
    }

    @Test
    public void registeredGrpcStreamsKeepDataAndEndOnTheirOwnIds() throws Exception {
        headers(3, true);
        headers(5, true);
        assertNull(channel.readInbound());

        assertEquals("raw DATA credit is deferred", 0, data(3, 3, false));
        H2InboundRequest first = channel.readInbound();
        H2InboundContent firstData = channel.readInbound();
        assertNotNull(first);
        assertNotNull(firstData);
        assertEquals(3, first.streamId());
        assertEquals(3, firstData.streamId());
        assertEquals(3, firstData.content().readableBytes());
        assertFalse(firstData.endStream());
        firstData.release();

        assertEquals("raw DATA credit is deferred", 0, data(5, 5, false));
        H2InboundRequest second = channel.readInbound();
        H2InboundContent secondData = channel.readInbound();
        assertNotNull(second);
        assertNotNull(secondData);
        assertEquals(5, second.streamId());
        assertEquals(5, secondData.streamId());
        assertEquals(5, secondData.content().readableBytes());
        secondData.release();

        adapter.onHeadersRead(context, 3, new DefaultHttp2Headers().add("grpc-status", "0"), 0, true);
        H2InboundContent firstEnd = channel.readInbound();
        assertEquals(3, firstEnd.streamId());
        assertTrue(firstEnd.endStream());
        assertEquals("0", firstEnd.trailers().get("grpc-status"));
        firstEnd.release();

        data(5, 0, true);
        H2InboundContent secondEnd = channel.readInbound();
        assertEquals(5, secondEnd.streamId());
        assertTrue(secondEnd.endStream());
        secondEnd.release();
        assertNull(channel.readInbound());
    }

    @Test
    public void overLimitFirstDataDoesNotPublishARegisteredRequest() throws Exception {
        headers(3, true);
        ByteBuf bytes = Unpooled.buffer(1025).writeZero(1025);
        try {
            adapter.onDataRead(context, 3, bytes, 0, false);
            fail("over-limit first DATA was accepted");
        } catch (StreamException expected) {
            assertEquals(3, expected.streamId());
            assertEquals(Http2Error.ENHANCE_YOUR_CALM, expected.error());
        } finally {
            bytes.release();
        }
        assertNull("a rejected first DATA must not publish a request", channel.readInbound());
    }

    @Test
    public void streamingTrailersRejectPseudoHeaders() throws Exception {
        headers(3, true);
        data(3, 1, false);
        channel.readInbound();
        ((H2InboundContent) channel.readInbound()).release();
        try {
            adapter.onHeadersRead(context, 3, new DefaultHttp2Headers().authority("other.example"), 0, true);
            fail("trailing pseudo-header was accepted");
        } catch (StreamException expected) {
            assertEquals(3, expected.streamId());
        }
    }
}
