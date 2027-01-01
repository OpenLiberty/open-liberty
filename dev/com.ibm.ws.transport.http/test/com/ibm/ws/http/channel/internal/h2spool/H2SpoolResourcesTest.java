/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.channel.internal.h2spool;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayDeque;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

public class H2SpoolResourcesTest {

    @Test
    public void testLongLimitCopiesDataAndRetainsSlotUntilReaderCloses() throws Exception {
        ManualExecutor writer = new ManualExecutor();
        ManualExecutor cleanup = new ManualExecutor();
        H2SpoolResources resources = new H2SpoolResources(16 * 1024, 16 * 1024, 1, writer, cleanup);
        H2SpoolResources.ConnectionScope firstConnection = resources.openConnection();
        H2SpoolResources.ConnectionScope secondConnection = resources.openConnection();
        H2BodySpool spool = firstConnection.tryOpenStream(2147483648L, 16 * 1024, 16 * 1024, (bytes, failure) -> {});

        ByteBuf source = Unpooled.wrappedBuffer(new byte[] { 1, 2, 3, 4 });
        try {
            spool.offer(source);
            assertEquals(1, source.refCnt());
            source.setByte(0, 9);
        } finally {
            source.release();
        }
        writer.runAll();
        CompletionStage<H2SealedBody> sealed = spool.seal();
        writer.runAll();
        H2SealedBody body = sealed.toCompletableFuture().get();

        try {
            secondConnection.tryOpenStream(4, 16 * 1024, 16 * 1024, (bytes, failure) -> {});
            fail("A body slot was released before the reader closed");
        } catch (H2SpoolResources.CapacityException expected) {
            // The first body still owns the endpoint-wide slot.
        }

        try (InputStream reader = body.openInputStream()) {
            byte[] actual = new byte[4];
            assertEquals(4, reader.read(actual));
            assertArrayEquals(new byte[] { 1, 2, 3, 4 }, actual);
            assertEquals(-1, reader.read());
        }
        H2BodySpool next = secondConnection.tryOpenStream(4, 16 * 1024, 16 * 1024, (bytes, failure) -> {});
        assertNotNull(next);
        next.abort(new IOException("test cleanup"));
        cleanup.runAll();
        resources.close().toCompletableFuture().get();
    }

    @Test
    public void testPendingBudgetWakesAnotherStreamAfterSettlement() throws Exception {
        ManualExecutor writer = new ManualExecutor();
        ManualExecutor cleanup = new ManualExecutor();
        H2SpoolResources resources = new H2SpoolResources(32 * 1024, 16 * 1024, 2, writer, cleanup);
        H2SpoolResources.ConnectionScope connection = resources.openConnection();
        AtomicInteger firstCredit = new AtomicInteger();
        AtomicInteger secondCredit = new AtomicInteger();
        AtomicInteger wakeups = new AtomicInteger();
        H2BodySpool first = connection.tryOpenStream(32 * 1024, 16 * 1024, 16 * 1024, (bytes, failure) -> firstCredit.addAndGet(bytes));
        H2BodySpool second = connection.tryOpenStream(32 * 1024, 16 * 1024, 16 * 1024, (bytes, failure) -> secondCredit.addAndGet(bytes));

        ByteBuf firstFrame = Unpooled.wrappedBuffer(new byte[] { 1, 2, 3 });
        try {
            first.offer(firstFrame);
        } finally {
            firstFrame.release();
        }
        assertNull(second.tryIngressGrant(3, wakeups::incrementAndGet));
        assertEquals(0, wakeups.get());

        writer.runAll();
        assertEquals(3, firstCredit.get());
        assertEquals(1, wakeups.get());
        H2SpoolResources.IngressGrant grant = second.tryIngressGrant(3, wakeups::incrementAndGet);
        assertNotNull(grant);
        ByteBuf secondFrame = Unpooled.wrappedBuffer(new byte[] { 4, 5, 6 });
        try {
            second.offer(secondFrame, grant);
        } finally {
            grant.close();
            secondFrame.release();
        }
        writer.runAll();
        assertEquals(3, secondCredit.get());

        CompletionStage<H2SealedBody> firstSealed = first.seal();
        CompletionStage<H2SealedBody> secondSealed = second.seal();
        writer.runAll();
        firstSealed.toCompletableFuture().get().close();
        secondSealed.toCompletableFuture().get().close();
        resources.close().toCompletableFuture().get();
    }

    @Test
    public void testAbortReleasesSlotAndFailsSealedBody() throws Exception {
        ManualExecutor writer = new ManualExecutor();
        ManualExecutor cleanup = new ManualExecutor();
        H2SpoolResources resources = new H2SpoolResources(16 * 1024, 16 * 1024, 1, writer, cleanup);
        H2SpoolResources.ConnectionScope connection = resources.openConnection();
        AtomicInteger failureCallbacks = new AtomicInteger();
        H2BodySpool first = connection.tryOpenStream(16 * 1024, 16 * 1024, 16 * 1024, (bytes, failure) -> {
            if (failure != null) {
                failureCallbacks.incrementAndGet();
            }
        });
        ByteBuf frame = Unpooled.wrappedBuffer(new byte[] { 1 });
        try {
            first.offer(frame);
        } finally {
            frame.release();
        }
        first.abort(new IOException("stream reset"));
        cleanup.runAll();
        writer.runAll();
        assertEquals(1, failureCallbacks.get());
        assertEquals(1, first.acceptedBytes());
        assertTrue(first.seal().toCompletableFuture().isCompletedExceptionally());

        H2BodySpool next = connection.tryOpenStream(16 * 1024, 16 * 1024, 16 * 1024, (bytes, failure) -> {});
        assertNotNull(next);
        next.abort(new IOException("test cleanup"));
        cleanup.runAll();
        resources.close().toCompletableFuture().get();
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
