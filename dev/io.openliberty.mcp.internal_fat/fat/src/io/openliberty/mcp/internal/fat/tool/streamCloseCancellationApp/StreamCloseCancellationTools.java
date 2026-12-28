/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.tool.streamCloseCancellationApp;

import static io.openliberty.mcp.internal.fat.utils.TestConstants.POSITIVE_TIMEOUT;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import org.mcpjava.server.Cancellation;
import org.mcpjava.server.tools.Tool;
import org.mcpjava.server.tools.ToolArg;

import io.openliberty.mcp.internal.fat.utils.ToolStatus;
import io.openliberty.mcp.tools.ToolCallException;
import io.openliberty.mcp.tools.ToolCallUnauthorizedException;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Tools for CancellationStreamCloseBetaTest, where the client cancels a request by closing the response stream.
 */
@ApplicationScoped
public class StreamCloseCancellationTools {

    /** Added to the latch name to make the name of the latch which is released when the tool sees it was cancelled */
    public static final String CANCELLED_SUFFIX = "Cancelled";

    @Inject
    private ToolStatus toolStatus;

    // Not the common ForkJoinPool: with Java 2 security its threads can't set a context class loader, so completing
    // the request from one of them can fail inside the web container.
    // Never shut down, because Java 2 security doesn't allow the app to do that. Idle threads expire after 60 seconds.
    private final ExecutorService executor = Executors.newCachedThreadPool();

    /**
     * Polls for cancellation until it is cancelled, or the test says it should end.
     * <p>
     * If the tool is cancelled, it releases the latch named {@code latchName + CANCELLED_SUFFIX} so that the test
     * can tell, because the client has gone and there is no response to look at.
     */
    @Tool(name = "streamCloseCancellationTool", title = "Tool cancelled by closing the stream", description = "A tool that waits to be cancelled by the client closing the response stream")
    public String streamCloseCancellationTool(Cancellation cancellation,
                                              @ToolArg(name = "latchName", description = "name of countdown latch to use for test") String latchName)
                    throws InterruptedException {
        toolStatus.signalStarted(latchName);
        return waitToBeCancelled(cancellation, latchName);
    }

    /**
     * The same as {@link #streamCloseCancellationTool} but returns a CompletionStage, so the response is sent
     * from the thread which completes the stage rather than the thread which called the tool.
     */
    @Tool(name = "asyncStreamCloseCancellationTool", title = "Async tool cancelled by closing the stream", description = "An async tool that waits to be cancelled by the client closing the response stream")
    public CompletionStage<String> asyncStreamCloseCancellationTool(Cancellation cancellation,
                                                                    @ToolArg(name = "latchName", description = "name of countdown latch to use for test") String latchName) {
        toolStatus.signalStarted(latchName);
        return CompletableFuture.supplyAsync(() -> {
            try {
                return waitToBeCancelled(cancellation, latchName);
            } catch (InterruptedException e) {
                throw new RuntimeException(e);
            }
        }, executor);
    }

    private String waitToBeCancelled(Cancellation cancellation, String latchName) throws InterruptedException {
        long startTime = System.nanoTime();
        while ((System.nanoTime() - startTime) < POSITIVE_TIMEOUT.toNanos()) {
            TimeUnit.MILLISECONDS.sleep(100);
            if (cancellation.check().isRequested()) {
                toolStatus.signalShouldEnd(latchName + CANCELLED_SUFFIX);
                throw new Cancellation.OperationCancelledException();
            }
            if (toolStatus.shouldEnd(latchName)) {
                return "finished";
            }
        }
        return "timed out without being cancelled";
    }

    /** Never checks for cancellation, so the server should never need to stream its response. */
    @Tool(name = "neverChecksTool", title = "Tool which never checks for cancellation", description = "Returns without checking whether it was cancelled")
    public String neverChecksTool() {
        return "done";
    }

    /**
     * Calls {@code check()} as fast as it can for the given time. The number of calls is returned so that the test
     * can tell the loop really was tight.
     */
    @Tool(name = "tightLoopCheckTool", title = "Tool which checks for cancellation in a tight loop", description = "Calls Cancellation.check() in a tight loop")
    public String tightLoopCheckTool(Cancellation cancellation,
                                     @ToolArg(name = "durationMs", description = "how long to keep checking for") int durationMs) {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(durationMs);
        long checks = 0;
        while (System.nanoTime() < end) {
            if (cancellation.check().isRequested()) {
                throw new Cancellation.OperationCancelledException();
            }
            checks++;
        }
        return "checks=" + checks;
    }

    /**
     * Runs for long enough that the server has started streaming the response, and then fails.
     */
    @Tool(name = "errorAfterStreamOpenTool", title = "Tool which fails after the stream is open", description = "Checks for cancellation for a while, then throws")
    public String errorAfterStreamOpenTool(Cancellation cancellation,
                                           @ToolArg(name = "mode", description = "business or unauthorized") String mode)
                    throws InterruptedException {
        long end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(1500);
        while (System.nanoTime() < end) {
            TimeUnit.MILLISECONDS.sleep(50);
            cancellation.check();
        }
        return switch (mode) {
            case "business" -> throw new ToolCallException("business failure after stream open");
            case "unauthorized" -> throw new ToolCallUnauthorizedException("not allowed after stream open");
            default -> "no error";
        };
    }
}
