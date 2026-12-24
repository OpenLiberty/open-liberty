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
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.Test;

import com.ibm.ws.http.channel.internal.HttpChannelConfig;
import com.ibm.ws.http.channel.internal.HttpConfigConstants;
import com.ibm.ws.http.channel.internal.h2spool.H2CompletedSpoolRequest;
import com.ibm.ws.http.channel.internal.h2spool.H2SealedBody;
import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources;
import com.ibm.ws.http.netty.NettyHttpChannelConfig;
import com.ibm.ws.http.netty.NettyHttpChannelConfig.ConfigElement;
import com.ibm.ws.http2.GrpcServletServices;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http2.DefaultHttp2Connection;
import io.netty.handler.codec.http2.DefaultHttp2Headers;
import io.netty.handler.codec.http2.Http2Error;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.util.ReferenceCountUtil;

public class H2OrdinaryRequestLimitTest {
    private static final String PROPERTY = HttpConfigConstants.PROPNAME_H2_MAX_ORDINARY_REQUEST_BYTES;

    @Test
    public void defaultAndConfiguredValuesReachBothHttpConfigs() {
        assertEquals(Integer.MAX_VALUE, new HttpChannelConfig().getH2MaxOrdinaryRequestBytes());
        assertEquals(Integer.MAX_VALUE, new NettyHttpChannelConfig.NettyConfigBuilder().build().getH2MaxOrdinaryRequestBytes());

        long larger = (long) Integer.MAX_VALUE + 1;
        Map<String, Object> options = Collections.<String, Object>singletonMap(PROPERTY, Long.toString(larger));
        assertEquals(larger, new HttpChannelConfig(options).getH2MaxOrdinaryRequestBytes());
        assertEquals(larger, new NettyHttpChannelConfig.NettyConfigBuilder()
                        .with(ConfigElement.HTTP_OPTIONS, options).build().getH2MaxOrdinaryRequestBytes());
    }

    @Test
    public void defaultRejectsOversizedOrdinaryBodyWithoutDispatch() throws Exception {
        try (Fixture fixture = new Fixture(Collections.emptyMap(), -1)) {
            fixture.open(3);
            fixture.expectHeaderLimit(3, Long.toString((long) Integer.MAX_VALUE + 1));
            assertNull(fixture.channel.readInbound());
        }
    }

    @Test
    public void largerConfiguredLimitAdmitsLongDeclarationAndKeepsEndGate() throws Exception {
        long larger = (long) Integer.MAX_VALUE + 1;
        try (Fixture fixture = new Fixture(Collections.<String, Object>singletonMap(PROPERTY, larger), -1)) {
            fixture.open(3);
            fixture.headers(3, Long.toString(larger), false);
            fixture.data(3, new byte[] { 1 }, false);
            assertTrue(fixture.adapter.isOrdinary(3));
            assertNull("ordinary request must remain hidden before END_STREAM", fixture.channel.readInbound());
        }
    }

    @Test
    public void configuredLimitRejectsExcessDataAndAllowsExactBodyAtEnd() throws Exception {
        try (Fixture fixture = new Fixture(Collections.<String, Object>singletonMap(PROPERTY, 3L), -1)) {
            fixture.open(3);
            fixture.headers(3, null, false);
            fixture.expectLimit(3, new byte[] { 1, 2, 3, 4 });
            assertNull(fixture.channel.readInbound());

            fixture.open(5);
            fixture.headers(5, "3", false);
            fixture.data(5, new byte[] { 5, 6, 7 }, false);
            assertNull("ordinary body must not dispatch before END_STREAM", fixture.channel.readInbound());
            fixture.data(5, new byte[0], true);
            fixture.writer.runAll();
            fixture.channel.runPendingTasks();

            Object event = fixture.channel.readInbound();
            assertTrue("completed ordinary request", event instanceof H2CompletedSpoolRequest);
            H2CompletedSpoolRequest request = (H2CompletedSpoolRequest) event;
            assertEquals(5, request.streamId());
            assertEquals("3", request.headers().get("content-length"));
            H2SealedBody body = request.takeBody();
            try (InputStream reader = body.openInputStream()) {
                byte[] actual = new byte[3];
                assertEquals(3, reader.read(actual));
                assertArrayEquals(new byte[] { 5, 6, 7 }, actual);
                assertEquals(-1, reader.read());
            }
            assertNull(fixture.channel.readInbound());
        }
    }

    @Test
    public void messageSizeLimitStillBoundsOrdinaryRequests() throws Exception {
        try (Fixture fixture = new Fixture(Collections.<String, Object>singletonMap(PROPERTY, 4L), 2)) {
            fixture.open(3);
            fixture.headers(3, null, false);
            fixture.expectLimit(3, new byte[] { 1, 2, 3 });
            assertNull(fixture.channel.readInbound());
        }
    }

    @Test
    public void mismatchedContentLengthCannotPublishASealedRequest() throws Exception {
        try (Fixture fixture = new Fixture(Collections.<String, Object>singletonMap(PROPERTY, 3L), -1)) {
            fixture.open(3);
            fixture.headers(3, "2", false);
            try {
                fixture.data(3, new byte[] { 1 }, true);
                fail("Content-Length mismatch was accepted");
            } catch (Http2Exception.StreamException expected) {
                assertEquals(3, expected.streamId());
                assertEquals(Http2Error.PROTOCOL_ERROR, expected.error());
            }
            fixture.writer.runAll();
            fixture.channel.runPendingTasks();
            assertNull("a mismatched body must not reach the application", fixture.channel.readInbound());
        }
    }

    @Test
    public void ordinaryTrailersPublishOnlyWithTheCompletedBody() throws Exception {
        try (Fixture fixture = new Fixture(Collections.emptyMap(), -1)) {
            fixture.open(3);
            fixture.headers(3, null, false);
            fixture.data(3, new byte[] { 9 }, false);
            assertNull(fixture.channel.readInbound());
            fixture.adapter.onHeadersRead(fixture.context, 3,
                            new DefaultHttp2Headers().add("x-last", "yes"), 0, true);
            fixture.writer.runAll();
            fixture.channel.runPendingTasks();
            Object event = fixture.channel.readInbound();
            assertTrue(event instanceof H2CompletedSpoolRequest);
            H2CompletedSpoolRequest request = (H2CompletedSpoolRequest) event;
            try {
                assertEquals("yes", request.trailers().get("x-last"));
                assertEquals(3, request.streamId());
            } finally {
                request.close();
            }
            assertNull(fixture.channel.readInbound());
        }
    }

    @Test
    public void resetBeforeEndDiscardsBodyAndReleasesItsSlot() throws Exception {
        try (Fixture fixture = new Fixture(Collections.emptyMap(), -1)) {
            fixture.open(3);
            fixture.headers(3, null, false);
            fixture.data(3, new byte[] { 1 }, false);
            fixture.open(5);
            fixture.headers(5, null, false);
            AtomicReference<Throwable> reset = captureReset(fixture.channel);

            fixture.adapter.onRstStreamRead(fixture.context, 3, Http2Error.CANCEL.code());
            fixture.writer.runAll();
            fixture.channel.runPendingTasks();

            assertTrue(reset.get() instanceof Http2Exception.StreamException);
            assertEquals(3, ((Http2Exception.StreamException) reset.get()).streamId());
            assertFalse(fixture.adapter.isOrdinary(3));
            fixture.open(7);
            fixture.headers(7, null, false);
            assertTrue("the aborted body must release its endpoint slot", fixture.adapter.isOrdinary(7));
            assertNull(fixture.channel.readInbound());
        }
    }

    @Test
    public void resetAfterHandoffLeavesClaimedReaderAliveUntilItCloses() throws Exception {
        try (Fixture fixture = new Fixture(Collections.emptyMap(), -1)) {
            fixture.open(3);
            fixture.headers(3, null, false);
            fixture.data(3, new byte[] { 11, 12 }, false);
            fixture.data(3, new byte[0], true);
            fixture.writer.runAll();
            fixture.channel.runPendingTasks();
            H2CompletedSpoolRequest request = (H2CompletedSpoolRequest) fixture.channel.readInbound();
            H2SealedBody body = request.takeBody();
            try (InputStream reader = body.openInputStream()) {
                fixture.open(5);
                fixture.headers(5, null, false);
                AtomicReference<Throwable> reset = captureReset(fixture.channel);
                fixture.adapter.onRstStreamRead(fixture.context, 3, Http2Error.CANCEL.code());
                assertTrue(reset.get() instanceof Http2Exception.StreamException);

                fixture.open(7);
                try {
                    fixture.headers(7, null, false);
                    fail("claimed body released its slot before the reader closed");
                } catch (Http2Exception.StreamException expected) {
                    assertEquals(Http2Error.ENHANCE_YOUR_CALM, expected.error());
                }
                assertEquals(11, reader.read());
                assertEquals(12, reader.read());
                assertEquals(-1, reader.read());
            }
            fixture.open(9);
            fixture.headers(9, null, false);
            assertTrue("reader close must release the endpoint slot", fixture.adapter.isOrdinary(9));
        }
    }

    @Test
    public void registeredGrpcDoesNotUseOrdinaryCap() throws Exception {
        String service = "codec.UnitLimitService";
        String owner = "ordinary-cap-unit";
        GrpcServletServices.addServletGrpcService(service, "/codec", getClass(), owner);
        try (Fixture fixture = new Fixture(Collections.<String, Object>singletonMap(PROPERTY, 1L), -1)) {
            fixture.open(3);
            fixture.headers(3, "3", "/codec.UnitLimitService/Exchange", "application/grpc", false);
            fixture.data(3, new byte[] { 1, 2, 3 }, false);
            Object request = fixture.channel.readInbound();
            assertTrue(request instanceof H2InboundRequest);
            assertEquals(3, ((H2InboundRequest) request).streamId());
            Object data = fixture.channel.readInbound();
            try {
                assertTrue(data instanceof H2InboundContent);
                assertEquals(3, ((H2InboundContent) data).content().readableBytes());
                assertFalse(((H2InboundContent) data).endStream());
            } finally {
                ReferenceCountUtil.release(data);
            }
            assertNull(fixture.channel.readInbound());
        } finally {
            GrpcServletServices.removeServletGrpcService(service, owner);
        }
    }

    private static AtomicReference<Throwable> captureReset(EmbeddedChannel channel) {
        AtomicReference<Throwable> reset = new AtomicReference<>();
        channel.pipeline().addLast(new ChannelInboundHandlerAdapter() {
            @Override
            public void exceptionCaught(ChannelHandlerContext ctx, Throwable cause) {
                reset.set(cause);
            }
        });
        return reset;
    }

    private static final class Fixture implements AutoCloseable {
        final HttpChannelConfig config;
        final EmbeddedChannel channel = new EmbeddedChannel(new ChannelInboundHandlerAdapter());
        final ChannelHandlerContext context = channel.pipeline().firstContext();
        final DefaultHttp2Connection connection = new DefaultHttp2Connection(true);
        final ManualExecutor writer = new ManualExecutor();
        final H2SpoolResources resources;
        final H2SpoolResources.ConnectionScope scope;
        final LibertyInboundHttp2ToHttpAdapter adapter;

        Fixture(Map<String, Object> options, long messageSizeLimit) {
            config = new HttpChannelConfig(options);
            Executor cleanup = task -> task.run();
            resources = new H2SpoolResources(64 * 1024, 128 * 1024, 2, writer, cleanup);
            scope = resources.openConnection();
            adapter = new LibertyInboundHttp2ToHttpAdapter(connection, messageSizeLimit, false, false,
                            channel, config, scope);
        }

        void open(int streamId) throws Http2Exception {
            connection.remote().createStream(streamId, false);
        }

        void headers(int streamId, String length, boolean endStream) throws Http2Exception {
            headers(streamId, length, "/ordinary", null, endStream);
        }

        void headers(int streamId, String length, String path, String contentType, boolean endStream) throws Http2Exception {
            DefaultHttp2Headers headers = new DefaultHttp2Headers();
            headers.method("POST").scheme("http").authority("localhost").path(path);
            if (length != null) {
                headers.add("content-length", length);
            }
            if (contentType != null) {
                headers.add("content-type", contentType);
            }
            adapter.onHeadersRead(context, streamId, headers, 0, endStream);
        }

        void data(int streamId, byte[] bytes, boolean endStream) throws Http2Exception {
            ByteBuf data = Unpooled.wrappedBuffer(bytes);
            try {
                adapter.onDataRead(context, streamId, data, 0, endStream);
            } finally {
                data.release();
            }
        }

        void expectLimit(int streamId, byte[] bytes) throws Http2Exception {
            try {
                data(streamId, bytes, false);
                fail("ordinary DATA above its effective limit was accepted");
            } catch (Http2Exception.StreamException expected) {
                assertEquals(streamId, expected.streamId());
                assertEquals(Http2Error.ENHANCE_YOUR_CALM, expected.error());
            }
        }

        void expectHeaderLimit(int streamId, String length) throws Http2Exception {
            try {
                headers(streamId, length, false);
                fail("ordinary Content-Length above its effective limit was accepted");
            } catch (Http2Exception.StreamException expected) {
                assertEquals(streamId, expected.streamId());
                assertEquals(Http2Error.ENHANCE_YOUR_CALM, expected.error());
            }
        }

        @Override
        public void close() {
            connection.close(channel.newPromise());
            scope.close();
            writer.runAll();
            channel.runPendingTasks();
            channel.finishAndReleaseAll();
            resources.close().toCompletableFuture().join();
        }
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
