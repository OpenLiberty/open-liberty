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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ibm.ws.http.channel.internal.HttpChannelConfig;
import com.ibm.ws.http.channel.internal.HttpConfigConstants;
import com.ibm.ws.http.channel.internal.h2spool.H2CompletedSpoolRequest;
import com.ibm.ws.http.channel.internal.h2spool.H2SealedBody;
import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http2.DefaultHttp2FrameReader;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.Http2FrameAdapter;
import io.netty.handler.codec.http2.Http2LocalFlowController;
import io.netty.handler.codec.http2.Http2Stream;
import io.netty.handler.codec.http2.HttpToHttp2ConnectionHandler;

public class H2IngressFrameReaderTest {
    @Test
    public void deferredOrdinaryDataDoesNotBlockPingAndReplaysAfterSettlement() throws Exception {
        ManualExecutor writer = new ManualExecutor();
        H2SpoolResources resources = new H2SpoolResources(32 * 1024, 16 * 1024, 1,
                        writer, Runnable::run);
        H2SpoolResources.ConnectionScope scope = resources.openConnection();
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            HttpChannelConfig config = new HttpChannelConfig(Collections.<String, Object>singletonMap(
                            HttpConfigConstants.PROPNAME_H2_MAX_FRAME_SIZE, 16 * 1024));
            LibertyUpgradeCodec.H2Stack stack = new LibertyUpgradeCodec(config, channel, scope)
                            .buildHttp2Stack(config, channel);
            channel.pipeline().addLast(stack.gate, stack.handler);
            ChannelHandlerContext context = channel.pipeline().context(stack.handler);
            HttpToHttp2ConnectionHandler handler = stack.handler;
            LibertyInboundHttp2ToHttpAdapter adapter =
                            (LibertyInboundHttp2ToHttpAdapter) handler.decoder().frameListener();
            Http2LocalFlowController flow = handler.decoder().flowController();
            Http2Stream stream = handler.connection().remote().createStream(3, false);
            adapter.onHeadersRead(context, 3, new DefaultHttp2Headers().method("POST")
                            .scheme("http").authority("localhost").path("/ordinary"), 0, false);
            assertTrue(adapter.isOrdinary(3));

            H2IngressFrameReader reader = new H2IngressFrameReader(new DefaultHttp2FrameReader(), adapter, stack.gate);
            try {
                data(reader, adapter, flow, context, stream, (byte) 1);
                assertFalse(adapter.hasDeferred(3));
                data(reader, adapter, flow, context, stream, (byte) 2);
                assertTrue("second DATA waits for the first segment to settle", adapter.hasDeferred(3));
                assertEquals(1, flow.unconsumedBytes(stream));

                AtomicInteger pings = new AtomicInteger();
                ByteBuf ping = frame(6, 0, 0, new byte[8]);
                try {
                    reader.readFrame(context, ping, new Http2FrameAdapter() {
                        @Override
                        public void onPingRead(ChannelHandlerContext ctx, long data) {
                            pings.incrementAndGet();
                        }
                    });
                } finally {
                    ping.release();
                }
                assertEquals("connection control must progress while ordinary DATA waits", 1, pings.get());

                writer.runAll();
                channel.runPendingTasks();
                assertFalse(adapter.hasDeferred(3));
                assertEquals(0, flow.unconsumedBytes(stream));

                ByteBuf end = frame(0, 1, 3, new byte[0]);
                try {
                    reader.readFrame(context, end, adapter);
                } finally {
                    end.release();
                }
                writer.runAll();
                channel.runPendingTasks();
                H2CompletedSpoolRequest request = channel.readInbound();
                H2SealedBody body = request.takeBody();
                try (InputStream input = body.openInputStream()) {
                    byte[] actual = new byte[2];
                    assertEquals(2, input.read(actual));
                    assertArrayEquals(new byte[] { 1, 2 }, actual);
                    assertEquals(-1, input.read());
                }
            } finally {
                reader.close();
            }
        } finally {
            channel.finishAndReleaseAll();
            scope.close();
            writer.runAll();
            resources.close().toCompletableFuture().join();
        }
    }

    private static void data(H2IngressFrameReader reader, LibertyInboundHttp2ToHttpAdapter adapter,
                             Http2LocalFlowController flow, ChannelHandlerContext context,
                             Http2Stream stream, byte value) throws Exception {
        ByteBuf payload = Unpooled.wrappedBuffer(new byte[] { value });
        ByteBuf frame = frame(0, 0, stream.id(), new byte[] { value });
        try {
            flow.receiveFlowControlledFrame(stream, payload, 0, false);
            reader.readFrame(context, frame, new Http2FrameAdapter() {
                @Override
                public int onDataRead(ChannelHandlerContext ctx, int streamId, ByteBuf data,
                                      int padding, boolean endOfStream) throws io.netty.handler.codec.http2.Http2Exception {
                    int credit = adapter.onDataRead(ctx, streamId, data, padding, endOfStream);
                    if (credit > 0) {
                        flow.consumeBytes(stream, credit);
                    }
                    return credit;
                }
            });
        } finally {
            frame.release();
            payload.release();
        }
    }

    private static ByteBuf frame(int type, int flags, int streamId, byte[] payload) {
        return Unpooled.buffer(9 + payload.length).writeMedium(payload.length)
                        .writeByte(type).writeByte(flags).writeInt(streamId).writeBytes(payload);
    }

    private static final class ManualExecutor implements Executor {
        private final ArrayDeque<Runnable> tasks = new ArrayDeque<>();

        @Override
        public void execute(Runnable task) {
            tasks.add(task);
        }

        void runAll() {
            while (!tasks.isEmpty()) {
                tasks.remove().run();
            }
        }
    }
}
