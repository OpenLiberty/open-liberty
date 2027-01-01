/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.channel.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;

import java.util.ArrayDeque;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import com.ibm.ws.http.netty.NettyHttpConstants;
import com.ibm.ws.http.netty.NettyVirtualConnectionImpl;
import com.ibm.wsspi.channelfw.VirtualConnection;

import io.netty.channel.embedded.EmbeddedChannel;

/** One H2 request's ready and terminal callback must not replace its sibling's. */
public class H2RequestAsyncReadStateTests {
    @Test
    public void readyAndEndSignalsStayWithTheirRequestOnOneChannel() {
        EmbeddedChannel channel = new EmbeddedChannel();
        Queue<Runnable> work = new ArrayDeque<>();
        try {
            VirtualConnection firstVc = h2Request("1");
            VirtualConnection secondVc = h2Request("3");
            AsyncReadDispatchState first = AsyncReadDispatchState.forRequest(channel, firstVc, work::add);
            AsyncReadDispatchState second = AsyncReadDispatchState.forRequest(channel, secondVc, work::add);
            assertNotSame(first, second);
            assertSame(first, AsyncReadDispatchState.forRequest(channel, firstVc));

            AtomicInteger firstReady = new AtomicInteger();
            AtomicInteger secondReady = new AtomicInteger();
            AtomicInteger firstEnd = new AtomicInteger();
            AtomicInteger secondEnd = new AtomicInteger();
            first.submitReady(() -> {
                firstReady.incrementAndGet();
                first.arm(firstEnd::incrementAndGet, () -> {});
            }, null);
            second.submitReady(() -> {
                secondReady.incrementAndGet();
                second.arm(secondEnd::incrementAndGet, () -> {});
            }, null);
            drain(work);
            assertEquals(1, firstReady.get());
            assertEquals(1, secondReady.get());

            first.signal();
            drain(work);
            assertEquals(1, firstEnd.get());
            assertEquals(0, secondEnd.get());
            second.signal();
            drain(work);
            assertEquals(1, secondEnd.get());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void resetOnlyFailsTheOwningRequestAndLeavesChannelStateAlone() {
        EmbeddedChannel channel = new EmbeddedChannel();
        Queue<Runnable> work = new ArrayDeque<>();
        try {
            AsyncReadDispatchState first = AsyncReadDispatchState.forRequest(channel, h2Request("1"), work::add);
            AsyncReadDispatchState sibling = AsyncReadDispatchState.forRequest(channel, h2Request("3"), work::add);
            AsyncReadDispatchState h1 = AsyncReadDispatchState.forChannel(channel, work::add);
            AtomicInteger firstError = new AtomicInteger();
            AtomicInteger siblingReady = new AtomicInteger();
            AtomicInteger h1Ready = new AtomicInteger();
            first.arm(() -> {}, firstError::incrementAndGet);
            sibling.arm(siblingReady::incrementAndGet, () -> {});
            h1.arm(h1Ready::incrementAndGet, () -> {});

            first.fail();
            sibling.signal();
            h1.signal();
            drain(work);
            assertEquals(1, firstError.get());
            assertEquals(1, siblingReady.get());
            assertEquals(1, h1Ready.get());
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static VirtualConnection h2Request(String streamId) {
        VirtualConnection vc = NettyVirtualConnectionImpl.createVC();
        vc.getStateMap().put(NettyHttpConstants.VC_HTTP2_STREAM_ID, streamId);
        return vc;
    }

    private static void drain(Queue<Runnable> work) {
        Runnable next;
        while ((next = work.poll()) != null) {
            next.run();
        }
    }
}
