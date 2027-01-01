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

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Shared ordinary HTTP/2 in-memory body budget. The budget is a resource
 * allowance, separate from the configured MessageSizeLimit.
 */
public final class H2SpoolProvider {
    // Leave the rest of the heap for the application and Liberty. A smaller
    // heap may reject an otherwise permitted large request before END_STREAM.
    public static final long DEFAULT_MAX_STORED_BYTES = Math.max(1L, Runtime.getRuntime().maxMemory() / 2L);
    public static final long MAX_PENDING_BYTES = 64L * 1024 * 1024;
    public static final int MAX_OPEN_BODIES = Integer.MAX_VALUE;

    private final ExecutorService settlement;
    private final ExecutorService cleanup;
    private final H2SpoolResources resources;
    private CompletableFuture<Void> closing;

    public H2SpoolProvider(long maxStoredBytes) {
        if (maxStoredBytes <= 0) {
            throw new IllegalArgumentException("HTTP/2 body memory limit must be positive");
        }
        settlement = Executors.newFixedThreadPool(4, namedThreads("liberty-h2-body-settlement-"));
        cleanup = Executors.newSingleThreadExecutor(namedThreads("liberty-h2-body-cleanup-"));
        resources = new H2SpoolResources(maxStoredBytes, MAX_PENDING_BYTES, MAX_OPEN_BODIES, settlement, cleanup);
    }

    private static ThreadFactory namedThreads(String prefix) {
        AtomicInteger next = new AtomicInteger();
        return task -> {
            Thread thread = new Thread(task, prefix + next.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        };
    }

    public H2SpoolResources.ConnectionScope openConnection() {
        return resources.openConnection();
    }

    /** Close admissions, then retire workers after every body owner has closed. */
    public synchronized CompletionStage<Void> closeAsync() {
        if (closing != null && !closing.isCompletedExceptionally()) {
            return closing;
        }
        CompletableFuture<Void> result = new CompletableFuture<>();
        closing = result;
        try {
            resources.close().whenComplete((ignored, failure) -> {
                if (failure != null) {
                    result.completeExceptionally(failure);
                } else {
                    settlement.shutdown();
                    cleanup.shutdown();
                    result.complete(null);
                }
            });
        } catch (RuntimeException | Error failure) {
            result.completeExceptionally(failure);
        }
        return result;
    }
}
