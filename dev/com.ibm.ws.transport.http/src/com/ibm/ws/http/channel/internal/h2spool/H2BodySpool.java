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

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;

import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources.IngressGrant;

import io.netty.buffer.ByteBuf;

/**
 * Per-stream memory for an ordinary HTTP/2 request before END_STREAM.
 * The lease reserves actual segment allocation against the endpoint budget.
 */
public final class H2BodySpool {
    private static final int CHUNK_BYTES = 16 * 1024;
    private static final int MAX_DRAIN_CREDITS = 64;

    private final long maxStoredBytes;
    private final int maxPendingBytes;
    private final int maxDataFrameBytes;
    private final Executor settlementExecutor;
    private final Executor cleanupExecutor;
    private final H2SpoolResources.Lease lease;
    private final BiConsumer<Integer, Throwable> onChunkSettled;
    private final Object lock = new Object();
    private final Object drainLock = new Object();
    private ArrayDeque<PendingCredit> pending = new ArrayDeque<>();
    private ArrayList<byte[]> stored = new ArrayList<>();
    private final CompletableFuture<H2SealedBody> sealed = new CompletableFuture<>();
    private CompletableFuture<Void> cleaned = new CompletableFuture<>();

    private int tailUsed;
    private long acceptedBytes;
    private long settledBytes;
    private int pendingBytes;
    private int pendingAllocationBytes;
    private boolean workerScheduled;
    private boolean cleanupScheduled;
    private boolean endRequested;
    private boolean aborted;
    private boolean transferred;
    private Throwable abortCause;

    H2BodySpool(long maxStoredBytes, int maxPendingBytes, int maxDataFrameBytes,
                Executor settlementExecutor, Executor cleanupExecutor, H2SpoolResources.Lease lease,
                BiConsumer<Integer, Throwable> onChunkSettled) {
        if (settlementExecutor == null || cleanupExecutor == null || lease == null || onChunkSettled == null
                        || maxStoredBytes < 0 || maxDataFrameBytes <= 0 || maxPendingBytes < maxDataFrameBytes) {
            throw new IllegalArgumentException("Invalid HTTP/2 body memory capacity");
        }
        this.maxStoredBytes = maxStoredBytes;
        this.maxPendingBytes = maxPendingBytes;
        this.maxDataFrameBytes = maxDataFrameBytes;
        this.settlementExecutor = settlementExecutor;
        this.cleanupExecutor = cleanupExecutor;
        this.lease = lease;
        this.onChunkSettled = onChunkSettled;
    }

    /**
     * Reserve worst-case allocation before decoding a complete DATA frame.
     * Pending credit is still settled asynchronously so the adapter's early
     * credit accounting is published before its settlement callback runs.
     */
    public IngressGrant tryIngressGrant(int maxPayloadBytes, Runnable wake) {
        if (wake == null || maxPayloadBytes < 0 || maxPayloadBytes > maxDataFrameBytes) {
            throw new IllegalArgumentException("Invalid HTTP/2 ingress grant request");
        }
        synchronized (lock) {
            if (aborted || endRequested || transferred) {
                throw new IllegalStateException("HTTP/2 body store is terminal");
            }
            long worstAllocation = ((long) maxPayloadBytes + CHUNK_BYTES - 1L) / CHUNK_BYTES * CHUNK_BYTES;
            if (worstAllocation > maxPendingBytes) {
                throw new IllegalArgumentException("One DATA frame cannot fit HTTP/2 stream pending budget");
            }
            if (maxPayloadBytes > maxPendingBytes - pendingBytes
                            || worstAllocation > maxPendingBytes - pendingAllocationBytes) {
                lease.registerIngressWaiter(wake);
                return null;
            }
            return lease.tryIngressGrantOrWait((int) worstAllocation, wake);
        }
    }

    public void offer(ByteBuf data) throws CapacityException {
        offer(data, null);
    }

    /** Copies DATA into owned fixed-size segments without retaining a ByteBuf. */
    public void offer(ByteBuf data, IngressGrant grant) throws CapacityException {
        if (data == null) {
            throw new NullPointerException("data");
        }
        int length = data.readableBytes();
        if (length > maxDataFrameBytes) {
            throw new IllegalArgumentException("DATA exceeds configured HTTP/2 frame bound");
        }
        boolean schedule = false;
        synchronized (lock) {
            if (aborted || endRequested || transferred) {
                throw new IllegalStateException("HTTP/2 body store is terminal");
            }
            if (length == 0) {
                return;
            }
            int availableInTail = stored.isEmpty() ? 0 : CHUNK_BYTES - tailUsed;
            long remaining = Math.max(0L, (long) length - availableInTail);
            long newChunks = (remaining + CHUNK_BYTES - 1L) / CHUNK_BYTES;
            long newAllocationLong = newChunks * CHUNK_BYTES;
            if (length > maxStoredBytes - acceptedBytes) {
                throw new CapacityException("HTTP/2 request size limit exceeded");
            }
            if (length > maxPendingBytes - pendingBytes
                            || newAllocationLong > maxPendingBytes - pendingAllocationBytes) {
                throw new CapacityException("HTTP/2 pending-credit capacity exceeded");
            }
            int newAllocation = (int) newAllocationLong;
            if (!lease.reserve(newAllocation, newAllocation, grant)) {
                throw new CapacityException("HTTP/2 body memory budget exceeded");
            }

            int originalChunkCount = stored.size();
            int originalTailUsed = tailUsed;
            try {
                int sourceIndex = data.readerIndex();
                int left = length;
                while (left > 0) {
                    if (stored.isEmpty() || tailUsed == CHUNK_BYTES) {
                        stored.add(new byte[CHUNK_BYTES]);
                        tailUsed = 0;
                    }
                    int copied = Math.min(left, CHUNK_BYTES - tailUsed);
                    data.getBytes(sourceIndex, stored.get(stored.size() - 1), tailUsed, copied);
                    tailUsed += copied;
                    sourceIndex += copied;
                    left -= copied;
                }
                pending.addLast(new PendingCredit(length, newAllocation));
            } catch (RuntimeException | Error failure) {
                if (originalChunkCount > 0) {
                    byte[] oldTail = stored.get(originalChunkCount - 1);
                    Arrays.fill(oldTail, originalTailUsed, oldTail.length, (byte) 0);
                }
                while (stored.size() > originalChunkCount) {
                    stored.remove(stored.size() - 1);
                }
                tailUsed = originalTailUsed;
                lease.releaseOffer(newAllocation, newAllocation);
                throw failure;
            }
            pendingBytes += length;
            pendingAllocationBytes += newAllocation;
            acceptedBytes += length;
            if (!workerScheduled) {
                workerScheduled = true;
                schedule = true;
            }
        }
        if (schedule) {
            try {
                settlementExecutor.execute(this::drain);
            } catch (RuntimeException rejected) {
                fail(rejected);
                requestCleanup();
                throw rejected;
            }
        }
    }

    /** Publishes only after all accepted DATA has settled and END_STREAM arrived. */
    public CompletionStage<H2SealedBody> seal() {
        boolean schedule = false;
        synchronized (lock) {
            if (!endRequested && !aborted && !transferred) {
                endRequested = true;
                if (!workerScheduled) {
                    workerScheduled = true;
                    schedule = true;
                }
            }
        }
        if (schedule) {
            try {
                settlementExecutor.execute(this::drain);
            } catch (RuntimeException rejected) {
                fail(rejected);
                requestCleanup();
            }
        }
        return sealed;
    }

    /** An untransferred body remains owned by this stream on abort. */
    public CompletionStage<Void> abort(Throwable cause) {
        Throwable terminal = cause == null ? new IOException("HTTP/2 body aborted") : cause;
        CompletableFuture<Void> attempt;
        synchronized (lock) {
            if (transferred) {
                return CompletableFuture.completedFuture(null);
            }
            if (!aborted) {
                aborted = true;
                abortCause = terminal;
            }
            if (cleaned.isCompletedExceptionally()) {
                cleaned = new CompletableFuture<>();
                cleanupScheduled = false;
            }
            attempt = cleaned;
        }
        requestCleanup();
        return attempt;
    }

    public long acceptedBytes() {
        synchronized (lock) {
            return acceptedBytes;
        }
    }

    private void requestCleanup() {
        synchronized (lock) {
            if (transferred || cleanupScheduled) {
                return;
            }
            cleanupScheduled = true;
        }
        try {
            cleanupExecutor.execute(this::drain);
        } catch (RuntimeException rejected) {
            // Dropping references and retiring the lease do not perform I/O.
            synchronized (drainLock) {
                cleanupAborted();
            }
        }
    }

    private void drain() {
        synchronized (drainLock) {
            int drained = 0;
            while (true) {
                PendingCredit next;
                boolean terminal;
                boolean finish;
                synchronized (lock) {
                    if (transferred) {
                        return;
                    }
                    terminal = aborted;
                    next = terminal ? null : pending.pollFirst();
                    finish = !terminal && next == null && endRequested;
                    if (!terminal && next == null && !finish) {
                        workerScheduled = false;
                        return;
                    }
                }
                if (terminal) {
                    cleanupAborted();
                    return;
                }
                if (finish) {
                    finish();
                    return;
                }
                settle(next);
                if (++drained == MAX_DRAIN_CREDITS) {
                    boolean more;
                    synchronized (lock) {
                        more = !aborted && !pending.isEmpty();
                    }
                    if (more) {
                        try {
                            settlementExecutor.execute(this::drain);
                        } catch (RuntimeException rejected) {
                            fail(rejected);
                            cleanupAborted();
                        }
                        return;
                    }
                    drained = 0;
                }
            }
        }
    }

    private void settle(PendingCredit next) {
        Throwable failure;
        synchronized (lock) {
            failure = aborted ? abortCause : null;
            pendingBytes -= next.length;
            pendingAllocationBytes -= next.allocation;
            if (failure == null) {
                settledBytes += next.length;
            }
        }
        lease.releasePending(next.allocation);
        onChunkSettled(next.length, failure);
    }

    private void finish() {
        try {
            H2SealedBody body;
            boolean cancelled;
            synchronized (lock) {
                cancelled = aborted;
                if (!cancelled) {
                    if (settledBytes != acceptedBytes || pendingBytes != 0 || pendingAllocationBytes != 0) {
                        throw new IOException("Incomplete HTTP/2 in-memory body");
                    }
                    List<byte[]> chunks = stored;
                    body = new H2SealedBody(chunks, CHUNK_BYTES, settledBytes, cleanupExecutor, lease);
                    stored = null;
                    transferred = true;
                    workerScheduled = false;
                } else {
                    body = null;
                }
            }
            if (cancelled) {
                cleanupAborted();
                return;
            }
            if (!lease.onSealed(body)) {
                IOException closedConnection = new IOException("HTTP/2 connection closed before body delivery");
                sealed.completeExceptionally(closedConnection);
                body.closeAsync().whenComplete((ignored, error) -> {
                    if (error == null) {
                        cleaned.complete(null);
                    } else {
                        cleaned.completeExceptionally(error);
                    }
                });
                return;
            }
            sealed.complete(body);
            cleaned.complete(null);
        } catch (Throwable failure) {
            fail(failure);
            cleanupAborted();
        }
    }

    private void fail(Throwable cause) {
        synchronized (lock) {
            if (!aborted) {
                aborted = true;
                abortCause = cause;
            }
        }
    }

    private void cleanupAborted() {
        Throwable cause;
        int releasedPending;
        synchronized (lock) {
            if (transferred || cleaned.isDone()) {
                return;
            }
            cause = abortCause == null ? new IOException("HTTP/2 body aborted") : abortCause;
            pending = new ArrayDeque<>();
            stored = null;
            tailUsed = 0;
            releasedPending = pendingAllocationBytes;
            pendingBytes = 0;
            pendingAllocationBytes = 0;
            workerScheduled = false;
        }
        lease.releasePending(releasedPending);
        onChunkSettled(0, cause);
        sealed.completeExceptionally(cause);
        lease.releaseAfterRetire();
        cleaned.complete(null);
    }

    private void onChunkSettled(int bytes, Throwable failure) {
        try {
            onChunkSettled.accept(bytes, failure);
        } catch (RuntimeException | Error callbackFailure) {
            fail(callbackFailure);
        }
    }

    public static final class CapacityException extends Exception {
        private static final long serialVersionUID = 1L;

        CapacityException(String message) {
            super(message);
        }
    }

    private static final class PendingCredit {
        final int length;
        final int allocation;

        PendingCredit(int length, int allocation) {
            this.length = length;
            this.allocation = allocation;
        }
    }
}
