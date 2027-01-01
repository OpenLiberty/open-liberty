/*******************************************************************************
 * Copyright 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.netty.message;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.buffer.UnpooledByteBufAllocator;

public class BodyQueueH2OwnershipTest {

    @Test
    public void stalledStreamPurgeSettlesOnlyItsOwnCopiedChunk() {
        BodyQueue stalledA = BodyQueue.forHttp2(UnpooledByteBufAllocator.DEFAULT, 16384);
        BodyQueue activeB = BodyQueue.forHttp2(UnpooledByteBufAllocator.DEFAULT, 16384);
        Credit aFirst = new Credit(1);
        Credit aSecond = new Credit(1);
        Credit b = new Credit(1);
        ByteBuf first = Unpooled.wrappedBuffer(new byte[] { 1 });
        ByteBuf second = Unpooled.wrappedBuffer(new byte[] { 2 });
        ByteBuf other = Unpooled.wrappedBuffer(new byte[] { 3 });

        assertTrue(stalledA.enqueueRetained(first, aFirst));
        assertTrue(stalledA.enqueueRetained(second, aSecond));
        assertTrue(activeB.enqueueRetained(other, b));
        assertEquals(1, first.refCnt());
        assertEquals(1, second.refCnt());
        assertEquals(1, other.refCnt());
        first.release();
        second.release();
        other.release();
        assertEquals(2, stalledA.bufferedBytes());
        assertEquals(1, activeB.bufferedBytes());

        BodyQueue.Fragment consumed = activeB.pollFragment();
        assertEquals(3, consumed.buffer().getByte(consumed.buffer().readerIndex()));
        assertEquals(0, b.runs);
        assertEquals(1, activeB.bufferedBytes()); // In-flight copy still owns the byte.
        consumed.release();
        assertEquals(1, b.runs);
        assertEquals(1, b.bytes);
        assertEquals(0, activeB.bufferedBytes());
        assertEquals(2, stalledA.bufferedBytes());
        assertEquals(0, aFirst.runs);

        stalledA.drainAndRelease(); // A reset discards its queued chunk.
        stalledA.drainAndRelease(); // Terminal cleanup is idempotent.
        assertEquals(0, stalledA.bufferedBytes());
        assertEquals(1, aFirst.runs);
        assertEquals(2, aFirst.bytes);
        assertEquals(0, aSecond.runs); // One aggregate, not one callback per tiny DATA.
        assertEquals(1, b.runs);
    }

    @Test
    public void retainedFrameReleasesItsReferenceBeforeCredit() {
        BodyQueue queue = BodyQueue.forHttp2(UnpooledByteBufAllocator.DEFAULT, 16384);
        ByteBuf source = Unpooled.buffer(16384).writeZero(16384);
        Credit credit = new Credit(16384) {
            @Override
            public void run() {
                assertEquals(1, source.refCnt()); // Only the caller's reference remains.
                super.run();
            }
        };
        assertTrue(queue.enqueueRetained(source, credit));
        assertEquals(2, source.refCnt());
        assertEquals(16384, queue.bufferedBytes());
        queue.drainAndRelease();
        assertEquals(1, source.refCnt());
        assertEquals(1, credit.runs);
        assertEquals(16384, credit.bytes);
        assertEquals(0, queue.bufferedBytes());
        source.release();
        assertEquals(0, source.refCnt());
    }

    private static class Credit implements BodyQueue.AggregatingCompletion {
        int bytes;
        int runs;

        Credit(int bytes) {
            this.bytes = bytes;
        }

        @Override
        public void merge(BodyQueue.AggregatingCompletion next) {
            bytes += ((Credit) next).bytes;
        }

        @Override
        public void run() {
            runs++;
        }
    }
}
