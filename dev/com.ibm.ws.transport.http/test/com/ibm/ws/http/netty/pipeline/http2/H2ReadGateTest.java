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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;

import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelOutboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;

public class H2ReadGateTest {

    @Test
    public void testBudgetWakeSchedulesOneRetryAndStopsAfterInactive() {
        H2ReadGate gate = new H2ReadGate();
        LibertyInboundHttp2ToHttpAdapter admission = mock(LibertyInboundHttp2ToHttpAdapter.class);
        EmbeddedChannel channel = new EmbeddedChannel(gate);
        try {
            gate.setAdmission(admission);
            gate.onBudgetAvailable();
            gate.onBudgetAvailable();
            channel.runPendingTasks();
            verify(admission, times(1)).drainDeferred();

            channel.pipeline().fireChannelInactive();
            gate.onBudgetAvailable();
            channel.runPendingTasks();
            verify(admission, times(1)).drainDeferred();
            verify(admission).cancelWait();
            verify(admission).closeDeferred();
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void testManualReadModeIssuesStartupRead() {
        EmbeddedChannel channel = new EmbeddedChannel();
        AtomicInteger reads = new AtomicInteger();
        channel.config().setAutoRead(false);
        channel.pipeline().addLast(new ChannelOutboundHandlerAdapter() {
            @Override
            public void read(ChannelHandlerContext ctx) throws Exception {
                reads.incrementAndGet();
                ctx.read();
            }
        });
        try {
            channel.pipeline().addLast(new H2ReadGate());
            channel.runPendingTasks();
            assertEquals(1, reads.get());
        } finally {
            channel.finishAndReleaseAll();
        }
    }
}
