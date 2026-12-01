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

import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelDuplexHandler;
import io.netty.channel.ChannelHandlerContext;
import java.util.concurrent.atomic.AtomicBoolean;

/** Stops socket reads while the paired frame reader waits for spool capacity. */
final class H2ReadGate extends ChannelDuplexHandler {
    private volatile ChannelHandlerContext context;
    private volatile boolean parked;
    private volatile boolean closed;
    private boolean resuming;
    private boolean restoreAutoRead;
    private LibertyInboundHttp2ToHttpAdapter admission;
    private final AtomicBoolean wakeScheduled = new AtomicBoolean();
    private final AtomicBoolean wakePending = new AtomicBoolean();

    @Override
    public void handlerAdded(ChannelHandlerContext ctx) {
        context = ctx;
        // Keep an existing automatic read active through ALPN and h2c setup.
        // A pipeline arriving in manual-read mode needs one startup read after
        // the paired H2 handler has finished insertion.
        if (!ctx.channel().config().isAutoRead()) {
            ctx.executor().execute(() -> {
                if (!closed && !parked && ctx.channel().isActive()
                                && !ctx.channel().config().isAutoRead()) {
                    ctx.read();
                }
            });
        }
    }

    @Override
    public void handlerRemoved(ChannelHandlerContext ctx) {
        closed = true;
        cancelWait();
        if (parked && restoreAutoRead && ctx.channel().isActive()) {
            ctx.channel().config().setAutoRead(true);
        }
        parked = true;
        context = null;
    }

    @Override
    public void channelInactive(ChannelHandlerContext ctx) throws Exception {
        closed = true;
        parked = true;
        cancelWait();
        super.channelInactive(ctx);
    }

    @Override
    public void read(ChannelHandlerContext ctx) throws Exception {
        if (!closed && !parked && !resuming) {
            ctx.read();
        }
    }

    void park() {
        // One read already in flight may still deliver bytes after AutoRead
        // is turned off. The frame reader retains the complete blocked frame.
        if (closed || parked) {
            return;
        }
        parked = true;
        ChannelHandlerContext ctx = context;
        if (ctx != null) {
            if (!resuming) {
                restoreAutoRead = ctx.channel().config().isAutoRead();
            }
            ctx.channel().config().setAutoRead(false);
        }
        // A writer can release capacity after waiter registration but before
        // this method runs. Preserve that wake even if its task ran inline.
        if (wakePending.get()) {
            scheduleWake();
        }
    }

    void setAdmission(LibertyInboundHttp2ToHttpAdapter admission) {
        this.admission = admission;
    }

    private void cancelWait() {
        if (admission != null) {
            admission.cancelWait();
        }
    }

    void onBudgetAvailable() {
        wakePending.set(true);
        scheduleWake();
    }

    private void scheduleWake() {
        ChannelHandlerContext ctx = context;
        if (ctx == null || closed || !wakeScheduled.compareAndSet(false, true)) {
            return;
        }
        try {
            ctx.executor().execute(() -> {
                wakeScheduled.set(false);
                if (closed || !ctx.channel().isActive()) {
                    return;
                }
                if (!parked) {
                    return; // park() will retry if registration raced this task.
                }
                wakePending.set(false);
                parked = false;
                resuming = true;
                try {
                    // ByteToMessageDecoder retries retained cumulation even for
                    // empty input. Suppress H2's readComplete read until retry ends.
                    ctx.fireChannelRead(Unpooled.EMPTY_BUFFER);
                    ctx.fireChannelReadComplete();
                } finally {
                    resuming = false;
                    if (!closed && !parked && ctx.channel().isActive()) {
                        if (restoreAutoRead) {
                            ctx.channel().config().setAutoRead(true);
                        } else {
                            ctx.read();
                        }
                    }
                    if (parked && wakePending.get()) {
                        scheduleWake();
                    }
                }
            });
        } catch (RuntimeException rejected) {
            wakeScheduled.set(false);
            // Channel shutdown retires the waiter and its cumulation.
        }
    }
}
