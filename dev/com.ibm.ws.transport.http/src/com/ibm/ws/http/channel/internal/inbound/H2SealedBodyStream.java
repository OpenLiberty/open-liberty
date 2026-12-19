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

import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Supplier;
import java.util.zip.DataFormatException;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.http.channel.inputstream.HttpInputStreamObserver;
import com.ibm.ws.http.channel.internal.AsyncReadDispatchState;
import com.ibm.ws.http.channel.internal.HttpChannelConfig;
import com.ibm.ws.http.channel.internal.HttpMessages;
import com.ibm.ws.http.channel.internal.h2spool.H2SealedBody;
import com.ibm.ws.http.dispatcher.internal.HttpDispatcher;
import com.ibm.wsspi.bytebuffer.WsByteBuffer;
import com.ibm.wsspi.channelfw.ChannelFrameworkFactory;
import com.ibm.wsspi.http.channel.HttpConstants;
import com.ibm.wsspi.http.channel.HttpRequestMessage;
import com.ibm.wsspi.http.channel.exception.IllegalHttpBodyException;
import com.ibm.wsspi.http.channel.values.HttpHeaderKeys;

import io.netty.channel.ChannelHandlerContext;
import io.openliberty.http.netty.compression.HttpContentDecompressor;

/** Segment, decoder, and read lifetime for a completed HTTP/2 request body. */
final class H2SealedBodyStream {
    private static final TraceComponent tc = Tr.register(H2SealedBodyStream.class,
                    HttpMessages.HTTP_TRACE_NAME, HttpMessages.HTTP_BUNDLE);
    private static final int SEALED_READ_CHUNK = 64 * 1024;

    private final HttpInputStreamImpl input;
    private final Supplier<H2SealedDecodedReader> decoderFactory;
    private final Object streamingReadLock = new Object();
    private final Object decoderLock = new Object();
    private final Object readResourcesLock = new Object();
    private final AtomicBoolean closeStarted = new AtomicBoolean();
    private final AtomicLong callbackPass = new AtomicLong();
    private final AtomicBoolean closeObserverInstalled = new AtomicBoolean();
    private final AtomicBoolean closeReported = new AtomicBoolean();
    private volatile boolean abandoned;
    private H2SealedBody body;
    private InputStream bodyInput;
    private H2SealedDecodedReader decoder;
    private H2SealedBody.ReadLifetime readLifetime;
    private int readUsers;
    private int liveDecoders;
    private boolean passClosePending;
    private byte[] chunk;
    private long remaining;
    private boolean decodedReplay;
    private boolean decodedComplete;
    private boolean decodedMetadataPublished;
    private boolean incompleteMetadataPublished;
    private long callbackPrefetchPass = -1;
    private volatile boolean replayPassClosed;
    private boolean multiRead;
    private int ratioLimit;
    private int ratioTolerance;
    private int headerSegmentSize;
    private int bodySegmentSize;
    private String contentEncoding;
    private HttpContentDecompressor decompressor;
    private long decodedBytesProduced;
    private volatile IOException error;
    private AsyncReadDispatchState callbackState;
    private Runnable bodyClosed;
    private HttpInputStreamObserver observer;

    H2SealedBodyStream(HttpInputStreamImpl input, Supplier<H2SealedDecodedReader> decoderFactory) {
        this.input = input;
        this.decoderFactory = decoderFactory;
    }

    void configure(H2SealedBody body, ChannelHandlerContext context, String contentEncoding, Runnable onClose) {
        this.body = Objects.requireNonNull(body);
        long length = body.length();
        if (length < 0) {
            throw new IllegalArgumentException("Sealed HTTP/2 body length must not be negative");
        }
        this.remaining = length;
        this.bodyClosed = onClose;
        input.context = context;
        input.autoRead = context != null && context.channel().config().isAutoRead();
        callbackState = AsyncReadDispatchState.forRequest(context.channel(),
                        ((HttpInboundServiceContextImpl) input.isc).getVC());
        this.contentEncoding = contentEncoding == null ? null : contentEncoding.toLowerCase(Locale.ROOT);
        this.decompressor = new HttpContentDecompressor();
        HttpChannelConfig config = ((HttpInboundServiceContextImpl) input.isc).getHttpConfig();
        decodedReplay = isCompressed(this.contentEncoding) && config.isAutoDecompressionEnabled();
        ratioLimit = config.getDecompressionRatioLimit();
        ratioTolerance = config.getDecompressionTolerance();
        headerSegmentSize = config.getIncomingHdrBufferSize();
        bodySegmentSize = config.getIncomingBodyBufferSize();
        input.bytesRead = 0L;
        decodedBytesProduced = 0L;
        input.readChannelComplete = length == 0;
        input.queue = null;
        input.streaming = true;
    }

    private static boolean isCompressed(String encoding) {
        return HttpConstants.GZIP.equalsIgnoreCase(encoding) || HttpConstants.X_GZIP.equalsIgnoreCase(encoding)
                        || HttpConstants.DEFLATE.equalsIgnoreCase(encoding);
    }

    private boolean isSealedDecodedBody() {
        // An empty encoded body historically reached raw EOF without a decoder.
        return decodedReplay && body.length() != 0;
    }

    void validate() throws IOException {
        if (error != null) {
            throw error;
        }
        if (abandoned) {
            throw new IOException("Sealed HTTP/2 request body was closed before it was read");
        }
    }

    void setObserver(HttpInputStreamObserver observer) {
        this.observer = observer;
    }

    void setReplayEnabled(boolean enabled) {
        multiRead = enabled;
        if (enabled) {
            input.readChannelComplete = false;
        }
    }

    int available() throws IOException {
        input.validate();
        boolean use = beginSealedReadUse();
        try {
            int buffered = input.buffer == null ? 0 : input.buffer.remaining();
            if (multiRead && !isSealedDecodedBody()) {
                return remaining >= Integer.MAX_VALUE - buffered ? Integer.MAX_VALUE : buffered + (int) remaining;
            }
            return buffered;
        } finally {
            endSealedReadUse(use);
        }
    }

    void close() throws IOException {
        if (input.isClosed()) {
            if (!multiRead && error != null) {
                throw error;
            }
            return;
        }
        if (multiRead) {
            // Invalidate an in-flight callback without waiting for the body read.
            replayPassClosed = true;
            callbackPass.incrementAndGet();
        }
        if (isSealedDecodedBody()) {
            synchronized (readResourcesLock) {
                passClosePending = true;
            }
        } else {
            synchronized (readResourcesLock) {
                if (input.buffer != null) {
                    input.buffer.release();
                    input.buffer = null;
                }
            }
        }
        input.closed = true;
        if (multiRead) {
            closeSealedDecoder();
            retireSealedReadResources();
            if (observer != null) {
                observer.alertISClose();
            }
        } else {
            closeSealedBodyAsync();
        }
        if (!multiRead && error != null) {
            throw error;
        }
    }

    boolean restart() {
        if (multiRead) {
            synchronized (streamingReadLock) {
                if (closeStarted.get()) {
                    return false;
                }
                callbackPass.incrementAndGet();
                closeSealedDecoder();
                synchronized (readResourcesLock) {
                    // The closed pass has no active fill while this lock is held.
                    // A queued old worker may still hold a read use, so retire
                    // its pending buffer before a new pass can install one.
                    if (passClosePending) {
                        if (input.buffer != null) {
                            input.buffer.release();
                            input.buffer = null;
                        }
                        passClosePending = false;
                    }
                }
                decodedComplete = false;
                remaining = body.length();
                input.readChannelComplete = remaining == 0;
                input.bytesRead = 0L;
                decodedBytesProduced = 0L;
                replayPassClosed = false;
            }
        }
        return true;
    }

    void cleanupforMultiRead() {
        if (multiRead || isSealedDecodedBody()) {
            closeSealedDecoder();
            closeSealedBodyAsync();
        }
        input.bytesRead = 0L;
        WsByteBuffer currentBuffer = input.buffer;
        if (isSealedDecodedBody()) {
            synchronized (readResourcesLock) {
                passClosePending = true;
            }
            retireSealedReadResources();
        } else if (currentBuffer != null) {
            currentBuffer.release();
            input.buffer = null;
        }
    }

    CompletionStage<Void> closeSealedBodyAsync() {
        return closeSealedBodyAfterReadAsync(true);
    }

    private CompletionStage<Void> closeSealedBodyAfterReadAsync() {
        return closeSealedBodyAfterReadAsync(false);
    }

    private CompletionStage<Void> closeSealedBodyAfterReadAsync(boolean abort) {
        synchronized (readResourcesLock) {
            if (abort) {
                abandoned = true;
            }
            closeStarted.set(true);
        }
        closeSealedDecoder();
        retireSealedReadResources();
        CompletionStage<Void> closed = body.closeAsync();
        if (closeObserverInstalled.compareAndSet(false, true)) {
            closed.whenComplete((unused, failure) -> {
                if (failure == null) {
                    if (bodyClosed != null && closeReported.compareAndSet(false, true)) {
                        bodyClosed.run();
                    }
                } else {
                    closeObserverInstalled.set(false);
                }
            });
        }
        return closed;
    }

    boolean fill() throws IOException {
        boolean use = beginSealedReadUse();
        try {
            synchronized (streamingReadLock) {
                return fillFromSealedBodyLocked();
            }
        } finally {
            endSealedReadUse(use);
        }
    }

    boolean endReadyForCallback() {
        synchronized (streamingReadLock) {
            return !abandoned && endReadyForCallbackLocked();
        }
    }

    private boolean endReadyForCallbackLocked() {
        return (isSealedDecodedBody() ? decodedComplete : remaining == 0)
                        && (input.buffer == null || !input.buffer.hasRemaining());
    }

    boolean readReadyForCallback() throws IOException {
        long pass;
        synchronized (streamingReadLock) {
            if (error != null) {
                throw error;
            }
            synchronized (readResourcesLock) {
                if ((multiRead && replayPassClosed) || input.isClosed()) {
                    throw new IOException("Sealed HTTP/2 request body was closed before it was read");
                }
                if (abandoned) {
                    throw new IOException("Sealed HTTP/2 request body was closed before it was read");
                }
                if (input.buffer != null && input.buffer.hasRemaining()) {
                    return true;
                }
                if (endReadyForCallbackLocked()) {
                    return true;
                }
                if (closeStarted.get()) {
                    throw new IOException("Sealed HTTP/2 request body was closed before it was read");
                }
                if (multiRead && !isSealedDecodedBody()) {
                    // Raw replay retains its existing ready-from-body behavior.
                    return true;
                }
                pass = callbackPass.get();
                if (callbackPrefetchPass == pass) {
                    return false;
                }
                callbackPrefetchPass = pass;
            }
        }
        try {
            // Stage body or decoded bytes on a worker before promising a nonblocking Servlet read.
            HttpDispatcher.getExecutorService().execute(() -> prefetchForCallback(pass));
        } catch (RuntimeException failure) {
            IOException io = new IOException("Unable to schedule HTTP/2 request body read", failure);
            boolean current;
            synchronized (streamingReadLock) {
                current = isCurrentCallbackPass(pass);
                if (current) {
                    error = io;
                }
                if (callbackPrefetchPass == pass) {
                    callbackPrefetchPass = -1;
                }
            }
            if (current && isCurrentCallbackPass(pass)) {
                callbackState.signal();
                throw io;
            }
        }
        return false;
    }

    private boolean isCurrentCallbackPass(long pass) {
        return pass == callbackPass.get() && (!multiRead || !replayPassClosed);
    }

    private void prefetchForCallback(long pass) {
        Throwable failure = null;
        boolean use = false;
        boolean fillAttempted = false;
        boolean signal = false;
        try {
            if (isCurrentCallbackPass(pass)) {
                use = beginSealedReadUse();
            }
        } catch (IOException | RuntimeException | Error caught) {
            failure = caught;
        }
        try {
            synchronized (streamingReadLock) {
                try {
                    if (failure == null && isCurrentCallbackPass(pass)) {
                        fillAttempted = true;
                        fillFromSealedBodyLocked();
                    }
                } catch (IOException | RuntimeException | Error caught) {
                    failure = caught;
                } finally {
                    boolean current = isCurrentCallbackPass(pass);
                    if (failure != null) {
                        if (current) {
                            error = failure instanceof IOException ? (IOException) failure
                                            : new IOException("Unable to read sealed HTTP/2 request body", failure);
                        } else if (failure instanceof IOException && error == failure) {
                            // Decoder close during replay pass retirement is not a body error.
                            error = null;
                        }
                    }
                    synchronized (readResourcesLock) {
                        // Close may have won after the body read but before buffer installation.
                        if (fillAttempted && (!current || abandoned) && input.buffer != null) {
                            input.buffer.release();
                            input.buffer = null;
                        }
                    }
                    if (callbackPrefetchPass == pass) {
                        callbackPrefetchPass = -1;
                    }
                    signal = current;
                }
            }
        } finally {
            endSealedReadUse(use);
        }
        if (signal && isCurrentCallbackPass(pass)) {
            callbackState.signal();
        }
        if (failure instanceof RuntimeException) {
            throw (RuntimeException) failure;
        }
        if (failure instanceof Error) {
            throw (Error) failure;
        }
    }

    boolean beginSealedReadUse() throws IOException {
        if (!isSealedDecodedBody()) {
            return false;
        }
        synchronized (readResourcesLock) {
            if (closeStarted.get()) {
                // Successful one-shot EOF retired the reader and body already.
                // A later EOF/available query needs no new read lifetime.
                if (!multiRead && decodedComplete) {
                    return false;
                }
                throw new IOException("Sealed HTTP/2 request body was closed before it was read");
            }
            if (readLifetime == null) {
                readLifetime = body.beginReadLifetime();
            }
            readUsers++;
        }
        return true;
    }

    void endSealedReadUse(boolean used) {
        if (used) {
            synchronized (readResourcesLock) {
                readUsers--;
            }
            retireSealedReadResources();
        }
    }

    private void onSealedDecoderRetired() {
        synchronized (readResourcesLock) {
            liveDecoders--;
        }
        // A concurrent read's outer finally or closeSealedBodyAsync performs
        // final staging/output release after the native decoder has retired.
    }

    private void retireSealedReadResources() {
        H2SealedBody.ReadLifetime lifetime = null;
        synchronized (readResourcesLock) {
            if (readLifetime == null && readUsers == 0 && liveDecoders == 0 && !passClosePending && !abandoned) {
                return;
            }
            if (readUsers != 0 || liveDecoders != 0) {
                return;
            }
            WsByteBuffer currentBuffer = input.buffer;
            if (passClosePending || closeStarted.get()) {
                if (currentBuffer != null) {
                    currentBuffer.release();
                    input.buffer = null;
                }
                passClosePending = false;
            }
            if (closeStarted.get() && readLifetime != null) {
                chunk = null;
                lifetime = readLifetime;
                readLifetime = null;
            }
        }
        if (lifetime != null) {
            lifetime.close();
        }
    }

    private boolean fillFromSealedBodyLocked() throws IOException {
        boolean replay = multiRead;
        if (input.buffer != null && input.buffer.hasRemaining()) {
            return true;
        }
        if (input.buffer != null) {
            input.buffer.release();
            input.buffer = null;
        }
        if (isSealedDecodedBody()) {
            return fillFromSealedDecodedBodyLocked();
        }
        if (remaining == 0) {
            input.readChannelComplete = true;
            if (!replay) {
                closeSealedBodyAfterReadAsync();
            }
            return false;
        }
        if (closeStarted.get()) {
            throw new IOException("Sealed HTTP/2 request body was closed before it was read");
        }
        if (input.context != null && input.context.executor().inEventLoop()) {
            throw new IllegalStateException("Completed HTTP/2 request read on event loop group thread");
        }
        if (!replay && bodyInput == null) {
            bodyInput = body.openInputStream();
        }
        if (chunk == null) {
            chunk = new byte[SEALED_READ_CHUNK];
        }
        while (remaining > 0) {
            int wanted = (int) Math.min(chunk.length, remaining);
            int len = replay ? body.readAt(body.length() - remaining, chunk, 0, wanted)
                            : bodyInput.read(chunk, 0, wanted);
            if (len <= 0) {
                throw new IOException("Sealed HTTP/2 request body ended before its recorded length");
            }
            if (closeStarted.get()) {
                // Close may start while the body read is in progress.
                throw new IOException("Sealed HTTP/2 request body was closed before it was read");
            }
            remaining -= len;
            input.bytesRead = body.length() - remaining;
            if (remaining == 0 && !replay) {
                // The wrapper returns EOF without reading the sealed stream again.
                // Release the segments after the final raw chunk has been copied.
                closeSealedBodyAfterReadAsync();
            }

            WsByteBuffer source = copySealedChunk(len);
            WsByteBuffer out = source;
            if (!replay && contentEncoding != null && isCompressed(contentEncoding)) {
                HttpChannelConfig config = ((HttpInboundServiceContextImpl) input.isc).getHttpConfig();
                try {
                    out = decompressor.decompress(source, config, contentEncoding);
                } catch (DataFormatException dfe) {
                    IllegalHttpBodyException exception = new IllegalHttpBodyException(dfe.getMessage());
                    exception.initCause(dfe);
                    throw exception;
                }
            }
            if (out != null && out.hasRemaining()) {
                input.buffer = out;
                decodedBytesProduced += out.remaining();
                return true;
            }
            if (out != null) {
                out.release();
            }
        }
        input.readChannelComplete = true;
        return false;
    }

    private void closeSealedDecoder() {
        H2SealedDecodedReader reader;
        synchronized (decoderLock) {
            reader = decoder;
            decoder = null;
        }
        if (reader != null) {
            reader.close(); // nonblocking when a worker is inside inflation or body read
        }
    }

    private H2SealedDecodedReader sealedDecoderForRead() throws IOException {
        H2SealedDecodedReader reader;
        synchronized (decoderLock) {
            if (closeStarted.get()) {
                throw new IOException("Sealed HTTP/2 request body was closed before it was read");
            }
            reader = decoder;
        }
        if (reader == null) {
            synchronized (readResourcesLock) {
                liveDecoders++;
            }
            H2SealedDecodedReader created;
            try {
                created = decoderFactory.get();
            } catch (RuntimeException | Error failure) {
                onSealedDecoderRetired();
                throw failure;
            }
            synchronized (decoderLock) {
                if (!closeStarted.get()) {
                    decoder = created;
                    reader = created;
                }
            }
            if (reader == null) {
                created.close();
                throw new IOException("Sealed HTTP/2 request body was closed before it was read");
            }
        }
        if (closeStarted.get()) {
            closeSealedDecoder();
            throw new IOException("Sealed HTTP/2 request body was closed before it was read");
        }
        return reader;
    }

    H2SealedDecodedReader createSealedDecoder() {
        if (multiRead) {
            return new H2SealedDecodedReader(body, contentEncoding,
                            ratioLimit, ratioTolerance, this::onSealedDecoderRetired, false);
        }
        return new H2SealedDecodedReader(body, contentEncoding,
                        ratioLimit, ratioTolerance, this::onSealedDecoderRetired, true,
                        headerSegmentSize, bodySegmentSize, headerSegmentSize,
                        Tr.formatMessage(tc, "decompression.tolerance.reached"));
    }

    private WsByteBuffer copySealedChunk(int count) {
        // The pool may round a small output to a much larger custom entry.
        // An exact backing array keeps the sealed read within its memory limit.
        return ChannelFrameworkFactory.getBufferManager().wrap(Arrays.copyOf(chunk, count));
    }

    private boolean fillFromSealedDecodedBodyLocked() throws IOException {
        if (decodedComplete) {
            return false;
        }
        if (closeStarted.get()) {
            throw new IOException("Sealed HTTP/2 request body was closed before it was read");
        }
        if (input.context != null && input.context.executor().inEventLoop()) {
            throw new IllegalStateException("Completed HTTP/2 request read on event loop group thread");
        }
        H2SealedDecodedReader reader = sealedDecoderForRead();
        if (chunk == null) {
            chunk = new byte[H2SealedDecodedReader.OUTPUT_CHUNK];
        }
        try {
            int count = reader.read(chunk, 0, H2SealedDecodedReader.OUTPUT_CHUNK);
            input.bytesRead = reader.rawBytesRead();
            remaining = body.length() - input.bytesRead;
            if (count < 0) {
                if (closeStarted.get()) {
                    throw new IOException("Sealed HTTP/2 request body was closed before it was read");
                }
                publishSealedDecodedMetadata(reader.validatedDecodedLength());
                decodedComplete = true;
                input.readChannelComplete = true;
                closeSealedDecoder();
                if (!multiRead) {
                    closeSealedBodyAfterReadAsync();
                }
                return false;
            }
            if (count == 0) {
                throw new IOException("Decoded HTTP/2 body made no progress");
            }
            long producedTotal = H2SealedDecodedReader.checkedDecodedLength(decodedBytesProduced, count);
            boolean completeReplay = multiRead && reader.hasValidatedDecodedLength()
                            && producedTotal == reader.validatedDecodedLength();
            WsByteBuffer producedBuffer = copySealedChunk(count);
            boolean installed = false;
            try {
                if (completeReplay) {
                    // The preflight length identifies the final output chunk. Confirm
                    // the actual decoder's EOF and ratio before exposing that chunk.
                    if (reader.read(chunk, 0, H2SealedDecodedReader.OUTPUT_CHUNK) != -1) {
                        throw new IOException("Decoded HTTP/2 body changed after validation");
                    }
                    input.bytesRead = reader.rawBytesRead();
                    remaining = body.length() - input.bytesRead;
                }
                if (closeStarted.get()) {
                    throw new IOException("Sealed HTTP/2 request body was closed before it was read");
                }
                if (reader.hasValidatedDecodedLength()) {
                    publishSealedDecodedMetadata(reader.validatedDecodedLength());
                } else if (reader.hasDeferredBodyFailure() && !multiRead) {
                    publishSealedIncompleteMetadata();
                }
                if (completeReplay) {
                    closeSealedDecoder();
                }
                input.buffer = producedBuffer;
                decodedBytesProduced = producedTotal;
                if (completeReplay) {
                    decodedComplete = true;
                    input.readChannelComplete = true;
                }
                installed = true;
                return true;
            } finally {
                if (!installed) {
                    producedBuffer.release();
                }
            }
        } catch (IOException | ArithmeticException e) {
            IOException failure = e instanceof IOException ? (IOException) e
                            : new IOException("Decoded HTTP/2 body count overflow", e);
            error = failure;
            if (incompleteMetadataPublished) {
                HttpRequestMessage request = ((HttpInboundServiceContextImpl) input.isc).getRequest();
                request.setContentLength(body.length());
                request.setHeader(HttpHeaderKeys.HDR_TRANSFER_ENCODING, "chunked");
            }
            closeSealedDecoder();
            if (!multiRead) {
                closeSealedBodyAsync();
            }
            throw failure;
        } catch (RuntimeException | Error e) {
            closeSealedDecoder();
            closeSealedBodyAsync();
            throw e;
        }
    }

    private void publishSealedDecodedMetadata(long decodedLength) throws IOException {
        synchronized (readResourcesLock) {
            if (closeStarted.get()) {
                throw new IOException("Sealed HTTP/2 request body was closed before it was read");
            }
            if (decodedMetadataPublished) {
                return;
            }
            HttpRequestMessage request = ((HttpInboundServiceContextImpl) input.isc).getRequest();
            if (!request.containsHeader(HttpHeaderKeys.HDR_$WSZIP)) {
                // Match the completed-body legacy transition at the first read,
                // before any decoded byte is returned to the application.
                request.removeHeader(HttpHeaderKeys.HDR_CONTENT_ENCODING);
                request.setHeader(HttpHeaderKeys.HDR_$WSZIP, contentEncoding);
                request.setHeader(HttpHeaderKeys.HDR_$WSORIGCL, Long.toString(body.length()));
                request.setContentLength(decodedLength); // updates Netty's cached numeric getter too
            }
            decodedMetadataPublished = true;
        }
    }

    private void publishSealedIncompleteMetadata() throws IOException {
        synchronized (readResourcesLock) {
            if (closeStarted.get()) {
                throw new IOException("Sealed HTTP/2 request body was closed before it was read");
            }
            if (incompleteMetadataPublished) {
                return;
            }
            HttpRequestMessage request = ((HttpInboundServiceContextImpl) input.isc).getRequest();
            if (!request.containsHeader(HttpHeaderKeys.HDR_$WSZIP)) {
                request.removeHeader(HttpHeaderKeys.HDR_CONTENT_ENCODING);
                request.setHeader(HttpHeaderKeys.HDR_$WSZIP, contentEncoding);
                request.setHeader(HttpHeaderKeys.HDR_$WSORIGCL, Long.toString(body.length()));
                request.removeHeader(HttpHeaderKeys.HDR_CONTENT_LENGTH);
                request.setHeader(HttpHeaderKeys.HDR_TRANSFER_ENCODING, "chunked");
            }
            incompleteMetadataPublished = true;
        }
    }
}
