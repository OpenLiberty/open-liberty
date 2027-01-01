/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.dispatcher.internal;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

import java.lang.reflect.Field;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.util.Collections;
import java.util.concurrent.ExecutorService;

import org.junit.Test;

import com.ibm.ws.http.channel.internal.inbound.HttpInputStreamImpl;
import com.ibm.ws.http.netty.NettyHttpChannelConfig;
import com.ibm.ws.http.netty.NettyHttpConstants;
import com.ibm.ws.http.netty.ProtocolState;
import com.ibm.ws.http.netty.pipeline.inbound.HttpDispatcherHandler;

import io.netty.channel.ChannelHandler;
import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpVersion;

public class Http11LongContentLengthTest {
    @Test
    public void dispatcherAdmitsHttp11ContentLengthAboveIntMaximum() throws Exception {
        HttpDispatcher owner = new HttpDispatcher();
        owner.setExecutorService(mock(ExecutorService.class));
        owner.activate(Collections.emptyMap());
        NettyHttpChannelConfig config = new NettyHttpChannelConfig.NettyConfigBuilder().build();
        EmbeddedChannel channel = new AddressedEmbeddedChannel(new HttpDispatcherHandler(config));
        try {
            ProtocolState.establish(channel, NettyHttpConstants.ProtocolName.HTTP1,
                            ProtocolState.ProtocolSource.CLEARTEXT_HTTP1);
            DefaultHttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/long");
            long declaredLength = (long) Integer.MAX_VALUE + 32769;
            request.headers().set("Content-Length", declaredLength);
            channel.writeInbound(request);
            channel.checkException();

            assertTrue(channel.isOpen());
            assertEquals(Integer.valueOf(1), channel.attr(NettyHttpConstants.NUMBER_OF_HTTP_REQUESTS).get());
            HttpInputStreamImpl body = channel.attr(NettyHttpConstants.HTTP_INPUT_STREAM).get();
            assertNotNull("request body is bound to the connection", body);
            Field remainingLength = HttpInputStreamImpl.class.getDeclaredField("remainingContentLength");
            remainingLength.setAccessible(true);
            assertEquals("the reader must see the full declared length", declaredLength, remainingLength.getLong(body));
        } finally {
            channel.finishAndReleaseAll();
            owner.deactivate(Collections.emptyMap(), 0);
        }
    }

    private static final class AddressedEmbeddedChannel extends EmbeddedChannel {
        AddressedEmbeddedChannel(ChannelHandler... handlers) {
            super(handlers);
        }

        @Override
        protected SocketAddress localAddress0() {
            return new InetSocketAddress("127.0.0.1", 8080);
        }

        @Override
        protected SocketAddress remoteAddress0() {
            return new InetSocketAddress("127.0.0.1", 12345);
        }
    }
}
