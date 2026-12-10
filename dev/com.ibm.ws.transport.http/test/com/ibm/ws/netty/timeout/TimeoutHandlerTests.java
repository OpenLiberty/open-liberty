/*******************************************************************************
 * Copyright (c) 2025, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 * 
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.netty.timeout;

import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.concurrent.TimeUnit;

import org.junit.Test;

import com.ibm.ws.http.internal.netty.protocol.ProtocolChangedEvent;
import com.ibm.ws.http.netty.NettyHttpChannelConfig;
import com.ibm.ws.http.netty.NettyHttpConstants.ProtocolName;
import com.ibm.ws.http.netty.ProtocolState;
import com.ibm.ws.http.netty.ProtocolState.ProtocolSource;
import com.ibm.ws.http.netty.pipeline.inbound.read.RequestConsumedEvent;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpHeaderNames;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http.LastHttpContent;
import io.openliberty.http.netty.timeout.TimeoutHandler;
import io.openliberty.http.netty.timeout.exception.H2IdleTimeoutException;
import io.openliberty.http.netty.timeout.exception.PersistTimeoutException;
import io.openliberty.http.netty.timeout.exception.ReadTimeoutException;
import io.openliberty.http.options.TcpOption;

public class TimeoutHandlerTests {

    /**
     * Verifies that ReadTimeoutException formats its message with the duration
     * and a readable unit ("5 seconds"). Does not involve TimeoutHandler.
     */
    @Test
    public void readTimeoutExceptionMessageTest() {
        ReadTimeoutException exception = new ReadTimeoutException(5, TimeUnit.SECONDS);
        assertTrue(exception.getMessage().contains("5 seconds"));
    }

    /**
     * Verifies that a TimeoutHandler built from a mocked config can be added to a
     * channel and is retrievable from the pipeline by type.
     */
    @Test
    public void handlerIsInstalledInPipeline() {
        EmbeddedChannel channel = new EmbeddedChannel(new TimeoutHandler(config(0, 1000, 1000, 0)));
        assertNotNull("TimeoutHandler is missing from the pipeline.", channel.pipeline().get(TimeoutHandler.class));
        channel.close();
    }

    /**
     * Verifies the read timeout (1000 ms) for a request whose body has not fully
     * arrived. The first request on a connection gets one retry window, so nothing
     * is raised at the first expiry; ReadTimeoutException is fired into the
     * pipeline at the second expiry.
     */
    @Test
    public void readTimeoutFiresAfterRetryWindow() {
        EmbeddedChannel channel = new EmbeddedChannel(new TimeoutHandler(config(0, 1000, 1000, 0)));

        channel.writeInbound(requestWithBody());

        advance(channel, 1000);
        assertNull("First expiry should be retried, not raised", extractException(channel));

        advance(channel, 1000);
        Throwable t = extractException(channel);
        assertNotNull("Read timeout should be raised after the retry window", t);
        assertTrue("Unexpected exception: " + t, t instanceof ReadTimeoutException);
        channel.close();
    }

    /**
     * Verifies the fallback when the read timeout is 0: the TCP inactivity timeout
     * (1000 ms) is used instead. The timer is armed when the handler is added, with
     * the same one-retry behavior, so ReadTimeoutException fires at the second expiry.
     */
    @Test
    public void inactivityTimeoutUsedWhenReadTimeoutNotConfigured() {
        EmbeddedChannel channel = new EmbeddedChannel(new TimeoutHandler(config(1000, 0, 0, 0)));

        advance(channel, 1000);
        assertNull("First expiry should be retried, not raised", extractException(channel));

        advance(channel, 1000);
        Throwable t = extractException(channel);
        assertTrue("Unexpected exception: " + t, t instanceof ReadTimeoutException);
        channel.close();
    }

    /**
     * Verifies that once the request has been fully read (LastHttpContent), the read
     * timer is cancelled. No exception is raised even after 10 seconds, which is far
     * past the 1000 ms read timeout.
     */
    @Test
    public void completedRequestCancelsReadTimeout() {
        EmbeddedChannel channel = new EmbeddedChannel(new TimeoutHandler(config(0, 1000, 1000, 0)));

        channel.writeInbound(requestWithBody());
        channel.writeInbound(LastHttpContent.EMPTY_LAST_CONTENT);

        advance(channel, 10000);
        assertNull("No timeout expected once the request has been fully read", extractException(channel));
        channel.close();
    }

    /**
     * Verifies the persist (keep-alive idle) timeout. RequestConsumedEvent, normally
     * fired by ReadFlowHandler, arms the persist timer (1000 ms). Nothing fires at
     * 999 ms; PersistTimeoutException fires at 1000 ms.
     */
    @Test
    public void persistTimeoutFiresAfterRequestConsumed() {
        EmbeddedChannel channel = new EmbeddedChannel(new TimeoutHandler(config(0, 2000, 1000, 0)));

        channel.pipeline().fireUserEventTriggered(RequestConsumedEvent.INSTANCE);

        advance(channel, 999);
        assertNull("Persist timeout should not fire early", extractException(channel));

        advance(channel, 1);
        Throwable t = extractException(channel);
        assertTrue("Unexpected exception: " + t, t instanceof PersistTimeoutException);
        channel.close();
    }

    /**
     * Verifies the HTTP/2 connection idle timeout when the channel is already HTTP/2
     * (prior knowledge) before the handler is added. handlerAdded reads the protocol
     * and arms the H2 idle timer (5000 ms), so H2IdleTimeoutException fires at 5000 ms.
     */
    @Test
    public void h2IdleTimeoutFiresWhenProtocolAlreadyHttp2() {
        EmbeddedChannel channel = new EmbeddedChannel();
        ProtocolState.establish(channel, ProtocolName.HTTP2, ProtocolSource.H2C_PRIOR_KNOWLEDGE);

        // handlerAdded reads the protocol, so it must be set before the handler is added
        channel.pipeline().addLast(new TimeoutHandler(config(0, 2000, 1000, 5000)));

        advance(channel, 5000);
        Throwable t = extractException(channel);
        assertTrue("Unexpected exception: " + t, t instanceof H2IdleTimeoutException);
        channel.close();
    }

    /**
     * Verifies the HTTP/1 to HTTP/2 upgrade path (h2c). With HTTP/1 and no inactivity
     * timeout nothing is armed. ProtocolState.establish(HTTP2) fires a
     * ProtocolChangedEvent, which makes the handler arm the H2 idle timer, so
     * H2IdleTimeoutException fires 5000 ms after the upgrade.
     */
    @Test
    public void h2IdleTimeoutFiresAfterProtocolChangedEvent() {
        EmbeddedChannel channel = new EmbeddedChannel();
        ProtocolState.establish(channel, ProtocolName.HTTP1, ProtocolSource.CLEARTEXT_HTTP1);
        channel.pipeline().addLast(new TimeoutHandler(config(0, 2000, 1000, 5000)));

        // HTTP/1 with no inactivity timeout: nothing is armed yet
        advance(channel, 10000);
        assertNull(extractException(channel));

        ProtocolState.establish(channel, ProtocolName.HTTP2, ProtocolSource.H2C_UPGRADE);

        advance(channel, 5000);
        Throwable t = extractException(channel);
        assertTrue("Unexpected exception: " + t, t instanceof H2IdleTimeoutException);
        channel.close();
    }

    /**
     * Verifies that a ProtocolChangedEvent is ignored when it does not match the
     * channel's actual protocol. The event claims HTTP/2 while the channel is still
     * UNKNOWN, so no H2 idle timer is armed and no exception is raised.
     */
    @Test
    public void protocolChangedEventForStaleProtocolIsIgnored() {
        EmbeddedChannel channel = new EmbeddedChannel(new TimeoutHandler(config(0, 2000, 1000, 5000)));

        // Event says HTTP2, but the channel protocol is still UNKNOWN, so the handler must ignore it
        channel.pipeline().fireUserEventTriggered(new ProtocolChangedEvent(ProtocolName.UNKNOWN, ProtocolName.HTTP2, ProtocolSource.H2C_UPGRADE));

        advance(channel, 10000);
        assertNull(extractException(channel));
        channel.close();
    }

    /**
     * Verifies that with inactivity, read, persist and H2 idle timeouts all set to 0,
     * the handler never arms a timer, even across a request and a RequestConsumedEvent.
     */
    @Test
    public void noTimeoutWhenAllTimeoutsDisabled() {
        EmbeddedChannel channel = new EmbeddedChannel(new TimeoutHandler(config(0, 0, 0, 0)));

        channel.writeInbound(requestWithBody());
        channel.pipeline().fireUserEventTriggered(RequestConsumedEvent.INSTANCE);

        advance(channel, 60000);
        assertNull(extractException(channel));
        channel.close();
    }

    /** Builds a mocked config with the given timeouts in milliseconds (0 disables a timeout). */
    private static NettyHttpChannelConfig config(int inactivity, int read, int persist, int h2Idle) {
        NettyHttpChannelConfig config = mock(NettyHttpChannelConfig.class);
        when(config.get(TcpOption.INACTIVITY_TIMEOUT)).thenReturn(inactivity);
        when(config.getReadTimeout()).thenReturn(read);
        when(config.getPersistTimeout()).thenReturn(persist);
        when(config.getH2ConnectionIdleTimeout()).thenReturn(h2Idle);
        return config;
    }

    /** A request that has not finished arriving, so the read timer is armed. */
    private static HttpRequest requestWithBody() {
        HttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/");
        request.headers().set(HttpHeaderNames.CONTENT_LENGTH, 10);
        return request;
    }

    /** Moves the EmbeddedChannel's virtual clock forward and runs any timers that are now due. */
    private static void advance(EmbeddedChannel channel, long millis) {
        channel.advanceTimeBy(millis, TimeUnit.MILLISECONDS);
        channel.runScheduledPendingTasks();
    }

    /** Returns the exception that reached the end of the pipeline, or null if there was none. */
    private static Throwable extractException(EmbeddedChannel channel) {
        try {
            channel.checkException();
            return null;
        } catch (Throwable t) {
            return t;
        }
    }

}
