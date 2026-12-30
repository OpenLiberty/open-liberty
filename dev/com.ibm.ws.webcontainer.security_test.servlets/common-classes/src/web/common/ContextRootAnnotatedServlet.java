/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package web.common;

import java.io.IOException;
import java.io.PrintWriter;

import javax.servlet.ServletException;
import javax.servlet.annotation.HttpConstraint;
import javax.servlet.annotation.ServletSecurity;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

@WebServlet(name = "ContextRootAnnotatedServlet", urlPatterns = { "" })
@ServletSecurity(@HttpConstraint(rolesAllowed = { "staff" }))
public class ContextRootAnnotatedServlet extends BaseServlet {
    private static final long serialVersionUID = 1L;

    public ContextRootAnnotatedServlet() {
        super("ContextRootAnnotatedServlet");
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        response.setContentType("text/plain");
        PrintWriter out = response.getWriter();
        out.print("ContextRootAnnotatedServlet:user=" + request.getRemoteUser() + ",path=" + request.getRequestURI());
    }
}
