/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.restfulWS30.client.fat.jvmproxy;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import jakarta.servlet.annotation.WebServlet;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.ws.rs.ProcessingException;
import jakarta.ws.rs.client.Client;
import jakarta.ws.rs.client.ClientBuilder;
import jakarta.ws.rs.core.Response;

@WebServlet("/probe")
public class ProxyProbeServlet extends HttpServlet {
    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
        String scheme = request.getParameter("scheme");
        if (scheme == null) {
            response.getWriter().println("ready");
            return;
        }

        String host = getProbeHost(request.getParameter("host"));
        if (!"http".equals(scheme) && !"https".equals(scheme)) {
            throw new IllegalArgumentException("Unexpected probe scheme");
        }
        Client client = ClientBuilder.newBuilder().connectTimeout(3, TimeUnit.SECONDS)
                        .readTimeout(3, TimeUnit.SECONDS).build();
        try (Response result = client.target(scheme + "://" + host + "/probe").request().get()) {
            response.getWriter().println("HTTP " + result.getStatus());
        } catch (ProcessingException e) {
            Throwable cause = e;
            while (cause.getCause() != null) {
                cause = cause.getCause();
            }
            response.getWriter().println(cause.getClass().getSimpleName() + ": " + cause.getMessage());
        } finally {
            client.close();
        }
    }

    private static String getProbeHost(String host) {
        switch (host) {
            case "outside":
                return "dummy.invalid";
            case "exact":
                return "exact.invalid";
            case "wildcard":
                return "example.bypass.invalid";
            case "explicit":
                return "explicit.invalid";
            default:
                throw new IllegalArgumentException("Unexpected probe host");
        }
    }
}
