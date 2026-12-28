/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.test.requests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Test;
import org.mcpjava.server.Cancellation;

import io.openliberty.mcp.internal.requests.CancellationImpl;

/**
 * Tests how {@link CancellationImpl} probes for the client closing its response stream.
 * <p>
 * The probe interval is 0 where a test needs a probe on every call, and large where a test needs the opposite.
 */
public class CancellationImplTest {

    private static final long LONG_INTERVAL_MS = 60_000;

    /** Reports that the last write to the client was an hour ago, so it never limits a probe */
    private static final java.util.function.LongSupplier LONG_AGO = () -> System.nanoTime() - 3_600_000_000_000L;

    /** A probe which counts its calls and reports whether the client is connected according to {@code connected}. */
    private static class CountingProbe implements CancellationImpl.Probe {
        final AtomicInteger calls = new AtomicInteger();
        final AtomicBoolean connected = new AtomicBoolean(true);

        @Override
        public boolean clientStillConnected() {
            calls.incrementAndGet();
            return connected.get();
        }
    }

    @Test
    public void testNoProbeMeansNeverCancelled() {
        CancellationImpl cancellation = new CancellationImpl();
        assertFalse(cancellation.check().isRequested());
    }

    @Test
    public void testCancelledByExplicitCancel() {
        CancellationImpl cancellation = new CancellationImpl();
        cancellation.cancel("because");
        assertTrue(cancellation.check().isRequested());
        assertEquals("because", cancellation.check().reason().orElse(null));
    }

    @Test
    public void testNotCancelledWhileProbeSaysClientConnected() {
        CountingProbe probe = new CountingProbe();
        CancellationImpl cancellation = new CancellationImpl(probe, LONG_AGO, 0);

        assertFalse(cancellation.check().isRequested());
        assertEquals(1, probe.calls.get());
    }

    @Test
    public void testCancelledWhenProbeSaysClientDisconnected() {
        CountingProbe probe = new CountingProbe();
        probe.connected.set(false);
        CancellationImpl cancellation = new CancellationImpl(probe, LONG_AGO, 0);

        Cancellation.Result result = cancellation.check();

        assertTrue(result.isRequested());
        assertEquals("Client closed the response stream", result.reason().orElse(null));
    }

    /**
     * The first probe after a close may still succeed (the failure only appears on a later write), so a cancellation
     * is found by a later probe rather than the first one.
     */
    @Test
    public void testCancelledByLaterProbeAfterEarlierProbeSucceeded() {
        CountingProbe probe = new CountingProbe();
        CancellationImpl cancellation = new CancellationImpl(probe, LONG_AGO, 0);

        assertFalse(cancellation.check().isRequested());
        probe.connected.set(false);
        assertTrue(cancellation.check().isRequested());
    }

    /**
     * A tool which calls check() in a tight loop must not send a probe each time.
     */
    @Test
    public void testProbeIsRateLimitedWhenCheckedInATightLoop() {
        CountingProbe probe = new CountingProbe();
        // The last write was long ago, so only the time since the last probe limits things
        CancellationImpl cancellation = new CancellationImpl(probe, () -> System.nanoTime() - 10 * LONG_INTERVAL_MS * 1_000_000, LONG_INTERVAL_MS);

        for (int i = 0; i < 1000; i++) {
            cancellation.check();
        }

        assertEquals("No probe is due within the interval of the cancellation being created", 0, probe.calls.get());
    }

    /**
     * The interval after a probe limits the next probe, even when the interval after the last write has passed.
     */
    @Test
    public void testProbeIsSentAtMostOncePerIntervalInATightLoop() throws InterruptedException {
        CountingProbe probe = new CountingProbe();
        long intervalMs = 100;
        CancellationImpl cancellation = new CancellationImpl(probe, LONG_AGO, intervalMs);

        long start = System.nanoTime();
        while (System.nanoTime() - start < 450_000_000L) {
            cancellation.check();
        }

        // About 4 intervals have passed. Without rate limiting there would be a very large number of probes.
        assertTrue("Expected at most 5 probes but there were " + probe.calls.get(), probe.calls.get() <= 5);
        assertTrue("Expected at least 1 probe but there were " + probe.calls.get(), probe.calls.get() >= 1);
    }

    /**
     * Anything written to the client recently has already shown whether it is still listening, so no probe is sent.
     */
    @Test
    public void testNoProbeWhenSomethingWasWrittenRecently() throws InterruptedException {
        CountingProbe probe = new CountingProbe();
        long intervalMs = 50;
        CancellationImpl cancellation = new CancellationImpl(probe, System::nanoTime, intervalMs);

        Thread.sleep(2 * intervalMs);
        for (int i = 0; i < 100; i++) {
            cancellation.check();
        }

        assertEquals("A write just happened on every check, so no probe should be sent", 0, probe.calls.get());
    }

    @Test
    public void testNoFurtherProbesOnceCancelled() {
        CountingProbe probe = new CountingProbe();
        probe.connected.set(false);
        CancellationImpl cancellation = new CancellationImpl(probe, LONG_AGO, 0);

        assertTrue(cancellation.check().isRequested());
        int callsWhenCancelled = probe.calls.get();
        cancellation.check();
        cancellation.check();

        assertEquals(callsWhenCancelled, probe.calls.get());
    }
}
