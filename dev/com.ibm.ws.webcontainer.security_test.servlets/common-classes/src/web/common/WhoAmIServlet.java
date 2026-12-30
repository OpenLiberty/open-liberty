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
import java.security.Principal;

import javax.servlet.ServletException;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

public class WhoAmIServlet extends BaseServlet {
    private static final long serialVersionUID = 1L;

    public WhoAmIServlet() {
        super("WhoAmIServlet");
    }

    @Override
    protected void service(HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        response.setContentType("text/plain");
        PrintWriter out = response.getWriter();
        Principal principal = request.getUserPrincipal();
        String remoteUser = request.getRemoteUser();
        String authType = request.getAuthType();
        boolean isStaff = request.isUserInRole("staff");
        boolean isUsers = request.isUserInRole("users");

        out.print("user=" + (remoteUser != null ? remoteUser : "null")
                  + ",principal=" + (principal != null ? principal.getName() : "null")
                  + ",authType=" + (authType != null ? authType : "null")
                  + ",isStaff=" + isStaff
                  + ",isUsers=" + isUsers
                  + ",path=" + request.getRequestURI());
    }
}
