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
import java.io.InputStream;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

/** An exclusively owned, completed ordinary HTTP/2 body held in segments. */
public final class H2SealedBody implements AutoCloseable {
    private static final int MAX_READ_CHUNK_BYTES = 64 * 1024;

    private final int chunkBytes;
    private final long length;
    private final Executor cleanupExecutor;
    private final H2SpoolResources.Lease lease;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object readLock = new Object();
    private List<byte[]> chunks;
    private boolean opened;
    private CompletableFuture<Void> asynchronousClose;

    H2SealedBody(List<byte[]> chunks, int chunkBytes, long length, Executor cleanupExecutor,
                 H2SpoolResources.Lease lease) {
        if (chunks == null || chunkBytes <= 0 || length < 0 || cleanupExecutor == null || lease == null) {
            throw new IllegalArgumentException("Invalid completed HTTP/2 body");
        }
        this.chunks = chunks;
        this.chunkBytes = chunkBytes;
        this.length = length;
        this.cleanupExecutor = cleanupExecutor;
        this.lease = lease;
    }

    public long length() {
        return length;
    }

    boolean claimForApplication() {
        return lease.claimForApplication(this);
    }

    public ReadLifetime beginReadLifetime() throws IOException {
        ReadLifetime lifetime = new ReadLifetime();
        if (closed.get() || !lease.beginReadLifetime(this)) {
            throw new IOException("HTTP/2 body is closed");
        }
        return lifetime;
    }

    public final class ReadLifetime implements AutoCloseable {
        private final AtomicBoolean retired = new AtomicBoolean();

        private ReadLifetime() {}

        @Override
        public void close() {
            if (retired.compareAndSet(false, true)) {
                lease.retireReadLifetime();
            }
        }
    }

    /** Opens the only sequential reader; the caller closes it after a partial read. */
    public InputStream openInputStream() throws IOException {
        synchronized (readLock) {
            if (closed.get()) {
                throw new IOException("HTTP/2 body is closed");
            }
            if (opened) {
                throw new IOException("HTTP/2 body reader was already opened");
            }
            opened = true;
        }
        return new InputStream() {
            private final byte[] singleByte = new byte[1];
            private long position;
            private boolean readerClosed;

            @Override
            public int read() throws IOException {
                int count = read(singleByte, 0, 1);
                return count < 0 ? -1 : singleByte[0] & 0xff;
            }

            @Override
            public int read(byte[] bytes, int offset, int count) throws IOException {
                checkRange(bytes, offset, count);
                synchronized (readLock) {
                    if (readerClosed || closed.get()) {
                        throw new IOException("HTTP/2 body reader is closed");
                    }
                    if (count == 0) {
                        return 0;
                    }
                    if (position != length) {
                        int copied = copyAt(position, bytes, offset, count);
                        position += copied;
                        return copied;
                    }
                }
                close();
                return -1;
            }

            @Override
            public void close() throws IOException {
                boolean closeBody;
                synchronized (readLock) {
                    closeBody = !readerClosed;
                    readerClosed = true;
                }
                if (closeBody) {
                    H2SealedBody.this.close();
                }
            }
        };
    }

    /** A repeatable bounded read for uncompressed and decoded replay. */
    public int readAt(long position, byte[] bytes, int offset, int count) throws IOException {
        checkRange(bytes, offset, count);
        if (position < 0 || position > length) {
            throw new IndexOutOfBoundsException();
        }
        synchronized (readLock) {
            if (closed.get()) {
                throw new IOException("HTTP/2 body is closed");
            }
            if (opened) {
                throw new IOException("HTTP/2 one-shot body reader was already opened");
            }
            if (count == 0) {
                return 0;
            }
            if (position == length) {
                return -1;
            }
            return copyAt(position, bytes, offset, count);
        }
    }

    private int copyAt(long position, byte[] bytes, int offset, int count) throws IOException {
        List<byte[]> current = chunks;
        if (current == null) {
            throw new IOException("HTTP/2 body is closed");
        }
        int wanted = (int) Math.min(Math.min((long) count, MAX_READ_CHUNK_BYTES), length - position);
        int copied = 0;
        while (copied < wanted) {
            long absolute = position + copied;
            long chunkIndex = absolute / chunkBytes;
            if (chunkIndex >= current.size()) {
                throw new IOException("Incomplete HTTP/2 in-memory body");
            }
            int within = (int) (absolute % chunkBytes);
            int amount = Math.min(wanted - copied, chunkBytes - within);
            System.arraycopy(current.get((int) chunkIndex), within, bytes, offset + copied, amount);
            copied += amount;
        }
        return copied;
    }

    private static void checkRange(byte[] bytes, int offset, int count) {
        if (bytes == null) {
            throw new NullPointerException("bytes");
        }
        if (offset < 0 || count < 0 || offset > bytes.length - count) {
            throw new IndexOutOfBoundsException();
        }
    }

    /** Retires memory on a worker when invoked from the Netty event loop. */
    public synchronized CompletionStage<Void> closeAsync() {
        if (asynchronousClose == null) {
            CompletableFuture<Void> result = new CompletableFuture<>();
            asynchronousClose = result;
            lease.onCloseRequested();
            try {
                cleanupExecutor.execute(() -> {
                    try {
                        close();
                        result.complete(null);
                    } catch (IOException | RuntimeException | Error failure) {
                        result.completeExceptionally(failure);
                    }
                });
            } catch (RuntimeException rejected) {
                try {
                    close();
                    result.complete(null);
                } catch (IOException | RuntimeException | Error failure) {
                    failure.addSuppressed(rejected);
                    result.completeExceptionally(failure);
                }
            }
        }
        return asynchronousClose;
    }

    /** Drops segment ownership and releases the shared memory reservation. */
    @Override
    public void close() throws IOException {
        closed.set(true);
        synchronized (readLock) {
            chunks = null;
        }
        try {
            lease.releaseAfterRetire();
        } finally {
            lease.onCloseRequested();
        }
    }
}
