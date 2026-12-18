/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.channel.internal.inbound;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.GZIPOutputStream;

import org.junit.Test;

import com.ibm.ws.http.channel.internal.h2spool.H2BodySpool;
import com.ibm.ws.http.channel.internal.h2spool.H2SealedBody;
import com.ibm.ws.http.channel.internal.h2spool.H2SpoolResources;
import com.ibm.wsspi.http.channel.exception.IllegalHttpBodyException;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;

public class H2SealedDecodedReaderTest {
    @Test
    public void gzipAndDeflateReplayTheSealedBody() throws Exception {
        byte[] plain = new byte[48 * 1024];
        for (int i = 0; i < plain.length; i++) {
            plain[i] = (byte) (i * 37);
        }
        for (boolean singleRead : new boolean[] { false, true }) {
            try (Fixture fixture = new Fixture(gzip(plain), "gzip", 200, singleRead)) {
                assertArrayEquals(plain, fixture.readAll());
                fixture.reader.close();
                fixture.reader.close();
                assertEquals("one reader retirement", 1, fixture.retirements.get());
            }
            try (Fixture fixture = new Fixture(deflate(plain), "deflate", 200, singleRead)) {
                assertArrayEquals(plain, fixture.readAll());
            }
        }
    }

    @Test
    public void excessiveExpansionFailsBeforeDecodedBytesAreDelivered() throws Exception {
        byte[] plain = new byte[64 * 1024];
        try (Fixture fixture = new Fixture(gzip(plain), "gzip", 10, false)) {
            try {
                fixture.reader.read(new byte[8192], 0, 8192);
                fail("high-ratio gzip body was delivered");
            } catch (IllegalHttpBodyException expected) {
                assertEquals(0, fixture.retirements.get());
            }
        }
    }

    @Test
    public void corruptGzipTrailerDoesNotProduceACompletedBody() throws Exception {
        byte[] plain = new byte[32 * 1024];
        for (int i = 0; i < plain.length; i++) {
            plain[i] = (byte) i;
        }
        byte[] wire = gzip(plain);
        wire[wire.length - 8] ^= 1; // gzip CRC32
        try (Fixture fixture = new Fixture(wire, "gzip", 200, false)) {
            try {
                fixture.reader.read(new byte[8192], 0, 8192);
                fail("corrupt gzip trailer was accepted");
            } catch (IllegalHttpBodyException expected) {
                // Validation happens before this decoded pass is delivered.
            }
        }
    }

    private static byte[] gzip(byte[] plain) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (GZIPOutputStream encoded = new GZIPOutputStream(bytes)) {
            encoded.write(plain);
        }
        return bytes.toByteArray();
    }

    private static byte[] deflate(byte[] plain) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DeflaterOutputStream encoded = new DeflaterOutputStream(bytes)) {
            encoded.write(plain);
        }
        return bytes.toByteArray();
    }

    private static final class Fixture implements AutoCloseable {
        final H2SpoolResources resources;
        final H2SpoolResources.ConnectionScope scope;
        final H2SealedBody body;
        final H2SealedDecodedReader reader;
        final AtomicInteger retirements = new AtomicInteger();

        Fixture(byte[] wire, String encoding, int ratioLimit, boolean singleRead) throws Exception {
            Executor writer = task -> task.run();
            Executor cleanup = task -> task.run();
            resources = new H2SpoolResources(256 * 1024, 256 * 1024, 1, writer, cleanup);
            scope = resources.openConnection();
            H2BodySpool spool = scope.tryOpenStream(256 * 1024, 256 * 1024, 16 * 1024, (bytes, failure) -> {
                if (failure != null) {
                    throw new AssertionError(failure);
                }
            });
            for (int offset = 0; offset < wire.length; offset += 16 * 1024) {
                ByteBuf frame = Unpooled.wrappedBuffer(wire, offset, Math.min(16 * 1024, wire.length - offset));
                try {
                    spool.offer(frame);
                } finally {
                    frame.release();
                }
            }
            body = spool.seal().toCompletableFuture().get();
            reader = new H2SealedDecodedReader(body, encoding, ratioLimit, 0,
                            retirements::incrementAndGet, singleRead);
        }

        byte[] readAll() throws IOException {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int count;
            while ((count = reader.read(chunk, 0, chunk.length)) != -1) {
                bytes.write(chunk, 0, count);
            }
            return bytes.toByteArray();
        }

        @Override
        public void close() throws Exception {
            reader.close();
            body.close();
            scope.close().toCompletableFuture().get();
            resources.close().toCompletableFuture().get();
        }
    }
}
