/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.transport.http.pauseresume.servlet;

import java.io.IOException;
import java.io.PrintWriter;

import javax.servlet.ServletException;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

/**
 * Servlet used by PauseResumeTests.
 *
 * Without a delayMs parameter it answers immediately with "OK". With delayMs=N it logs a marker line,
 * holds the request for N milliseconds, and then answers "DONE". The marker lets the test know the
 * request is in flight before it pauses the endpoint.
 */
@WebServlet("/PauseResumeServlet")
public class PauseResumeServlet extends HttpServlet {

    private static final long serialVersionUID = 1L;

    /** Logged when a delayed request has reached the servlet. */
    public static final String STARTED_MARKER = "PauseResumeServlet: delayed request started";

    @Override
    protected void doGet(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        long delayMs = 0;
        String delay = request.getParameter("delayMs");
        if (delay != null) {
            delayMs = Long.parseLong(delay);
        }

        String body = "OK";
        if (delayMs > 0) {
            System.out.println(STARTED_MARKER + ", delayMs=" + delayMs);
            try {
                Thread.sleep(delayMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            body = "DONE";
        }

        // Send a Content-Length and do not flush, so the body is not chunked and the test can read it as plain text.
        response.setContentType("text/plain");
        response.setContentLength(body.length());
        PrintWriter writer = response.getWriter();
        writer.print(body);
    }
}
