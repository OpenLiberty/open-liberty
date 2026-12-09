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

import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources.IngressGrant;
import io.netty.buffer.ByteBuf;
import io.netty.channel.ChannelHandlerContext;
import io.netty.handler.codec.http2.Http2Exception;
import io.netty.handler.codec.http2.Http2FrameListener;
import io.netty.handler.codec.http2.Http2FrameReader;

/**
 * Places ordinary spool admission immediately before the stock HTTP/2 frame reader.
 * Netty's Http2ConnectionHandler still owns ByteToMessageDecoder cumulation and
 * protocol validation. If the ordinary spool cannot admit DATA, its listener
 * keeps a bounded copy while the stock decoder continues with later streams
 * and connection control frames.
 */
final class H2IngressFrameReader implements Http2FrameReader {
    private static final int FRAME_HEADER_BYTES = 9;
    private static final int DATA_TYPE = 0;

    private final Http2FrameReader delegate;
    private final LibertyInboundHttp2ToHttpAdapter admission;
    private final Runnable wake;

    H2IngressFrameReader(Http2FrameReader delegate, LibertyInboundHttp2ToHttpAdapter admission, H2ReadGate readGate) {
        this.delegate = delegate;
        this.admission = admission;
        this.wake = readGate::onBudgetAvailable;
        readGate.setAdmission(admission);
    }

    @Override
    public void readFrame(ChannelHandlerContext ctx, ByteBuf input, Http2FrameListener listener)
                    throws Http2Exception {
        if (input.readableBytes() < FRAME_HEADER_BYTES) {
            return; // Netty retains a partial header and issues another read.
        }

        int at = input.readerIndex();
        int payloadLength = input.getUnsignedMedium(at);
        int type = input.getUnsignedByte(at + 3);
        int streamId = input.getInt(at + 5) & 0x7fffffff;

        // The stock reader checks maxFrameSize as soon as it sees nine bytes.
        // Do not wait for an invalid declared payload that may never arrive.
        if (payloadLength > configuration().frameSizePolicy().maxFrameSize()) {
            delegate.readFrame(ctx, input.readSlice(FRAME_HEADER_BYTES), listener);
            return;
        }

        int frameBytes = FRAME_HEADER_BYTES + payloadLength;
        if (input.readableBytes() < frameBytes) {
            return; // Hold no spool grant while a slow peer sends the payload.
        }

        IngressGrant frameGrant = null;
        Http2Exception admissionFailure = null;
        boolean deferFrame = false;
        if (type == DATA_TYPE && payloadLength > 0 && admission.isOrdinary(streamId)) {
            if (admission.hasDeferred(streamId)) {
                deferFrame = true; // DATA on one stream must reach its body owner in order.
            } else {
                // The failed capacity check and waiter registration share one lock.
                try {
                    frameGrant = admission.acquireOrQueue(streamId, payloadLength, wake);
                } catch (Http2Exception failure) {
                    // Let the stock decoder account for this DATA before the adapter
                    // resets the failed stream. Skipping it here loses connection credit.
                    admissionFailure = failure;
                }
                deferFrame = frameGrant == null && admissionFailure == null;
            }
        }

        try {
            ByteBuf oneFrame = input.readSlice(frameBytes);
            admission.enterFrame(frameGrant, admissionFailure, deferFrame);
            try {
                // The stock reader sees exactly one complete frame and keeps all
                // SETTINGS, HPACK, padding, continuation and error semantics.
                delegate.readFrame(ctx, oneFrame, listener);
            } finally {
                admission.exitFrame(frameGrant, admissionFailure, deferFrame);
            }
        } finally {
            if (frameGrant != null) {
                frameGrant.close(); // releases only the untransferred remainder
            }
            admission.cancelWaitIfIdle();
        }
    }

    @Override
    public Configuration configuration() {
        return delegate.configuration();
    }

    @Override
    public void close() {
        admission.cancelWait();
        admission.closeDeferred();
        delegate.close();
    }
}
