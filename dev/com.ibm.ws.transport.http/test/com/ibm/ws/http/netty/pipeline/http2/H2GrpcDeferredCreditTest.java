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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import com.ibm.ws.http.channel.internal.HttpChannelConfig;
import com.ibm.ws.http2.GrpcServletServices;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.Http2Connection;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2FrameListener;
import io.netty.handler.codec.http2.Http2LocalFlowController;
import io.netty.handler.codec.http2.Http2Stream;
import io.netty.handler.codec.http2.HttpToHttp2ConnectionHandler;

public class H2GrpcDeferredCreditTest {
    @Test
    public void releasingOneRegisteredStreamDoesNotConsumeSiblingCredit() throws Exception {
        String service = "codec.CreditStreaming";
        String owner = "h2-credit-unit";
        GrpcServletServices.addServletGrpcService(service, "/codec", getClass(), owner);
        EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        try {
            HttpChannelConfig config = new HttpChannelConfig();
            HttpToHttp2ConnectionHandler handler = new LibertyUpgradeCodec(config, channel)
                            .buildHttp2ConnectionHandler(config, channel);
            channel.pipeline().addFirst(handler);
            ChannelHandlerContext context = channel.pipeline().context(handler);
            Http2Connection connection = handler.connection();
            Http2FrameListener listener = handler.decoder().frameListener();
            Http2LocalFlowController flow = handler.decoder().flowController();

            Http2Stream first = open(connection, listener, context, 3);
            Http2Stream second = open(connection, listener, context, 5);
            assertNull(channel.readInbound());

            data(listener, flow, context, first, 3);
            data(listener, flow, context, second, 5);
            H2InboundRequest firstRequest = channel.readInbound();
            H2InboundContent firstData = channel.readInbound();
            H2InboundRequest secondRequest = channel.readInbound();
            H2InboundContent secondData = channel.readInbound();
            assertEquals(3, firstRequest.streamId());
            assertEquals(3, firstData.streamId());
            assertEquals(5, secondRequest.streamId());
            assertEquals(5, secondData.streamId());
            assertNull(channel.readInbound());

            Runnable firstCompletion = firstData.takeCompletion();
            Runnable secondCompletion = secondData.takeCompletion();
            assertNotNull(firstCompletion);
            assertNotNull(secondCompletion);
            firstData.release();
            secondData.release();
            assertEquals(3, flow.unconsumedBytes(first));
            assertEquals(5, flow.unconsumedBytes(second));

            firstCompletion.run();
            channel.runPendingTasks();
            assertEquals(0, flow.unconsumedBytes(first));
            assertEquals("sibling DATA still owns its credit", 5, flow.unconsumedBytes(second));

            secondCompletion.run();
            channel.runPendingTasks();
            assertEquals(0, flow.unconsumedBytes(second));
        } finally {
            channel.finishAndReleaseAll();
            GrpcServletServices.removeServletGrpcService(service, owner);
        }
    }

    private static Http2Stream open(Http2Connection connection, Http2FrameListener listener,
                                    ChannelHandlerContext context, int streamId) throws Http2Exception {
        Http2Stream stream = connection.remote().createStream(streamId, false);
        listener.onHeadersRead(context, streamId, new DefaultHttp2Headers()
                        .method("POST").scheme("http").authority("localhost")
                        .path("/codec.CreditStreaming/Exchange").add("content-type", "application/grpc"), 0, false);
        return stream;
    }

    private static void data(Http2FrameListener listener, Http2LocalFlowController flow,
                             ChannelHandlerContext context, Http2Stream stream, int length) throws Http2Exception {
        ByteBuf source = Unpooled.buffer(length).writeZero(length);
        try {
            flow.receiveFlowControlledFrame(stream, source, 0, false);
            assertEquals("the decoder cannot return raw DATA credit before transfer", 0,
                            listener.onDataRead(context, stream.id(), source, 0, false));
        } finally {
            source.release();
        }
    }
}
