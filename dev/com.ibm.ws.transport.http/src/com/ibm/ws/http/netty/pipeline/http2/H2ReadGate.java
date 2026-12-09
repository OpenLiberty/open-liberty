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

import java.util.concurrent.atomic.AtomicBoolean;

import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;

/** Schedules ordinary spool retries without stopping reads on the shared H2 connection. */
final class H2ReadGate extends ChannelDuplexHandler {
    private volatile ChannelHandlerContext context;
    private volatile boolean closed;
    private LibertyInboundHttp2ToHttpAdapter admission;
    private final AtomicBoolean wakeScheduled = new AtomicBoolean();

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        context = ctx;
        // A pipeline arriving in manual-read mode needs one startup read after
        // the paired H2 handler has finished insertion.
        if (!ctx.channel().config().isAutoRead()) {
            ctx.executor().execute(() -> {
                if (!closed && ctx.channel().isActive() && !ctx.channel().config().isAutoRead()) {
                    ctx.read();
                }
            });
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        closed = true;
        if (admission != null) {
            admission.cancelWait();
            admission.closeDeferred();
        }
        context = null;
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        closed = true;
        if (admission != null) {
            admission.cancelWait();
            admission.closeDeferred();
        }
        super.channelInactive(ctx);
    }

    void setAdmission(LibertyInboundHttp2ToHttpAdapter admission) {
        this.admission = admission;
    }

    void onBudgetAvailable() {
        ChannelHandlerContext ctx = context;
        if (ctx == null || closed || !wakeScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            ctx.executor().execute(() -> {
                wakeScheduled.set(false);
                if (!closed && ctx.channel().isActive()) {
                    admission.drainDeferred();
                }
            });
        } catch (RuntimeException rejected) {
            wakeScheduled.set(false);
            // Channel shutdown retires its ordinary spool and pending frames.
        }
    }
}
