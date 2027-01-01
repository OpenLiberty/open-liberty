/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.http.internal.netty;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import com.ibm.ws.http.channel.internal.HttpChannelConfig;
import com.ibm.ws.http.internal.netty.exception.InvalidRequestMetadataException;
import com.ibm.ws.http.netty.NettyHttpConstants;
import com.ibm.ws.http.netty.ProtocolState;
import com.ibm.ws.http.netty.pipeline.RemoteIpHandler;

import io.netty.channel.embedded.EmbeddedChannel;
import io.netty.handler.codec.http.DefaultHttpRequest;
import io.netty.handler.codec.http.HttpMethod;
import io.netty.handler.codec.http.HttpRequest;
import io.netty.handler.codec.http.HttpVersion;
import io.netty.handler.codec.http2.HttpConversionUtil;

public class H2RequestMetadataTest {
    @Test
    public void forwardedHeadersAreCapturedWithTheirOwnStream() {
        EmbeddedChannel channel = new EmbeddedChannel(new RemoteIpHandler(new HttpChannelConfig()));
        try {
            ProtocolState.establish(channel, NettyHttpConstants.ProtocolName.HTTP2,
                            ProtocolState.ProtocolSource.H2C_PRIOR_KNOWLEDGE);
            channel.writeInbound(request(3, "192.0.2.3", "first.example", "https", "443"));
            HttpRequest firstEvent = channel.readInbound();
            RequestMetadata first = RequestMetadata.capture(channel, firstEvent);

            channel.writeInbound(request(5, "192.0.2.5", "second.example", "http", "8080"));
            HttpRequest secondEvent = channel.readInbound();
            RequestMetadata second = RequestMetadata.capture(channel, secondEvent);

            assertEquals(3, first.streamId());
            assertEquals("192.0.2.3", first.forwardedFor()[0]);
            assertEquals("first.example", first.forwardedHost());
            assertEquals("https", first.forwardedProto());
            assertEquals("443", first.forwardedPort());
            assertEquals(5, second.streamId());
            assertEquals("192.0.2.5", second.forwardedFor()[0]);
            assertEquals("second.example", second.forwardedHost());
            assertEquals("http", second.forwardedProto());
            assertEquals("8080", second.forwardedPort());

            String[] returned = first.forwardedFor();
            returned[0] = "changed";
            assertEquals("192.0.2.3", first.forwardedFor()[0]);
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    @Test
    public void duplicateStreamIdsCannotBeCaptured() {
        EmbeddedChannel channel = new EmbeddedChannel();
        try {
            ProtocolState.establish(channel, NettyHttpConstants.ProtocolName.HTTP2,
                            ProtocolState.ProtocolSource.H2C_PRIOR_KNOWLEDGE);
            DefaultHttpRequest request = request(3, null, null, null, null);
            request.headers().add(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), 5);
            try {
                RequestMetadata.capture(channel, request);
                fail("two stream IDs were accepted as one request owner");
            } catch (InvalidRequestMetadataException expected) {
                // The request cannot be assigned to either stream.
            }
        } finally {
            channel.finishAndReleaseAll();
        }
    }

    private static DefaultHttpRequest request(int streamId, String forwardedFor,
                                              String forwardedHost, String forwardedProto, String forwardedPort) {
        DefaultHttpRequest request = new DefaultHttpRequest(HttpVersion.HTTP_1_1, HttpMethod.POST, "/request");
        request.headers().setInt(HttpConversionUtil.ExtensionHeaderNames.STREAM_ID.text(), streamId);
        if (forwardedFor != null) {
            request.headers().set("X-Forwarded-For", forwardedFor);
            request.headers().set("X-Forwarded-Host", forwardedHost);
            request.headers().set("X-Forwarded-Proto", forwardedProto);
            request.headers().set("X-Forwarded-Port", forwardedPort);
        }
        return request;
    }
}
