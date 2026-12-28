/*******************************************************************************
 * Copyright (c) 2025, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.requests;

import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

import org.mcpjava.server.Cancellation;

/**
 * Implementation of {@link Cancellation}. Code which has access to the implementation can call {@link #cancel(String)}
 * to indicate the request is cancelled.
 * <p>
 * For protocol versions where a client cancels a request by closing the response stream, a {@link Probe} is supplied.
 * HTTP gives the server no notification that the client has stopped listening, so {@link #check()} uses the probe to
 * find out, no more often than the configured interval.
 */
public class CancellationImpl implements Cancellation {

    /**
     * Something which can find out whether the client is still listening for the response to the request.
     */
    @FunctionalInterface
    public interface Probe {
        /**
         * Checks whether the client is still connected, for example by sending a keep-alive on the response stream.
         *
         * @return {@code false} if the client has closed the response stream, otherwise {@code true}
         */
        boolean clientStillConnected();
    }

    private static final Result NOT_CANCELLED = new ResultImpl(false, null);
    private static final String DISCONNECTED_REASON = "Client closed the response stream";

    private volatile Result result = NOT_CANCELLED;

    private final Probe probe;
    private final LongSupplier lastWriteNanos;
    private final long probeIntervalNanos;
    private final AtomicLong lastProbeNanos;

    /**
     * Creates a cancellation which can only be cancelled by calling {@link #cancel(String)}
     */
    public CancellationImpl() {
        this(null, null, 0);
    }

    /**
     * Creates a cancellation which also checks whether the client is still connected when {@link #check()} is called.
     *
     * @param probe used to check whether the client is still connected, or {@code null} to never check
     * @param lastWriteNanos gives the {@link System#nanoTime()} at which anything was last written to the client.
     *     A probe is not sent within the interval after a write, because that write has already shown whether the
     *     client is still listening.
     * @param probeIntervalMs the minimum time between a probe and the previous probe or write, so a tool which calls
     *     {@link #check()} in a tight loop does not flood the client with keep-alives
     */
    public CancellationImpl(Probe probe, LongSupplier lastWriteNanos, long probeIntervalMs) {
        this.probe = probe;
        this.lastWriteNanos = lastWriteNanos;
        this.probeIntervalNanos = TimeUnit.MILLISECONDS.toNanos(probeIntervalMs);
        this.lastProbeNanos = new AtomicLong(System.nanoTime());
    }

    /**
     * Check if the Request has been cancelled
     */
    @Override
    public Result check() {
        if (probe != null && !result.isRequested()) {
            probeIfDue();
        }
        return result;
    }

    /**
     * Cancels the request with a provided reason.
     *
     * @param reason the reason for cancellation, may be {@code null} to not provide a reason
     */
    public void cancel(String reason) {
        this.result = new ResultImpl(true, reason);
    }

    private void probeIfDue() {
        long last = lastProbeNanos.get();
        long now = System.nanoTime();
        // nanoTime values are only comparable by their difference, so compare the ages rather than the values
        long sinceLastProbe = now - last;
        long sinceLastWrite = now - lastWriteNanos.getAsLong();
        if (Math.min(sinceLastProbe, sinceLastWrite) < probeIntervalNanos) {
            return;
        }
        // Callers which read the same timer value race to move it forward and only the winner probes, so several
        // threads calling check() in the same interval don't each probe. The probe itself must still be safe to call
        // from several threads, because a later interval can overlap a probe which is still running.
        if (!lastProbeNanos.compareAndSet(last, now)) {
            return;
        }
        if (!probe.clientStillConnected()) {
            cancel(DISCONNECTED_REASON);
        }
    }

    public static record ResultImpl(boolean isRequested, String reasonValue) implements Cancellation.Result {
        @Override
        public Optional<String> reason() {
            return Optional.ofNullable(reasonValue);
        }
    };

}
