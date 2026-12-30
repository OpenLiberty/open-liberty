/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.webcontainer.servlet31.fat.tests;

import static com.ibm.websphere.simplicity.ShrinkHelper.DeployOptions.DISABLE_VALIDATION;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.logging.Logger;

import javax.servlet.ServletException;
import javax.servlet.annotation.HttpConstraint;
import javax.servlet.annotation.ServletSecurity;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.asset.StringAsset;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.ibm.websphere.simplicity.ShrinkHelper;

import componenttest.annotation.Server;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.topology.impl.LibertyServer;

/**
 * Feature Acceptance Tests for Servlet 3.1 default pattern ("/") and context root ("")
 * security constraint evaluation per Jakarta/Java Servlet Specification Section 12.2 and 13.8.
 */
@RunWith(FATRunner.class)
public class WCDefaultPatternSecurityTest {

    private static final Logger LOG = Logger.getLogger(WCDefaultPatternSecurityTest.class.getName());

    private static final String APP_WEBXML = "webxmlApp";
    private static final String APP_ANNOTATION = "annotationApp";
    private static final String APP_CONTEXT_ROOT = "contextRootApp";
    private static final String APP_DENY = "denyApp";
    private static final String APP_PRECEDENCE = "precedenceApp";

    @Server("servlet31_defaultPatternSecurityServer")
    public static LibertyServer server;

    public static class EchoServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");
            String user = req.getRemoteUser();
            resp.getWriter().write("OK:user=" + (user != null ? user : "null") + ":path=" + req.getRequestURI());
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            doGet(req, resp);
        }
    }

    @WebServlet("/")
    @ServletSecurity(@HttpConstraint(rolesAllowed = { "staff" }))
    public static class AnnotatedDefaultServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");
            String user = req.getRemoteUser();
            resp.getWriter().write("OK:user=" + (user != null ? user : "null") + ":path=" + req.getRequestURI());
        }

        @Override
        protected void doPost(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            doGet(req, resp);
        }
    }

    @WebServlet("")
    @ServletSecurity(@HttpConstraint(rolesAllowed = { "staff" }))
    public static class AnnotatedContextRootServlet extends HttpServlet {
        private static final long serialVersionUID = 1L;

        @Override
        protected void doGet(HttpServletRequest req, HttpServletResponse resp) throws ServletException, IOException {
            resp.setContentType("text/plain");
            String user = req.getRemoteUser();
            resp.getWriter().write("OK:user=" + (user != null ? user : "null") + ":path=" + req.getRequestURI());
        }
    }

    @BeforeClass
    public static void setUp() throws Exception {
        // 1. webxmlApp: security-constraint on "/" requiring role "staff"
        String webXml1 = "<web-app xmlns=\"http://xmlns.jcp.org/xml/ns/javaee\" version=\"3.1\">\n"
                         + "  <servlet>\n"
                         + "    <servlet-name>EchoServlet</servlet-name>\n"
                         + "    <servlet-class>" + EchoServlet.class.getName() + "</servlet-class>\n"
                         + "  </servlet>\n"
                         + "  <servlet-mapping>\n"
                         + "    <servlet-name>EchoServlet</servlet-name>\n"
                         + "    <url-pattern>/</url-pattern>\n"
                         + "  </servlet-mapping>\n"
                         + "  <security-constraint>\n"
                         + "    <web-resource-collection>\n"
                         + "      <web-resource-name>DefaultFallbackArea</web-resource-name>\n"
                         + "      <url-pattern>/</url-pattern>\n"
                         + "    </web-resource-collection>\n"
                         + "    <auth-constraint>\n"
                         + "      <role-name>staff</role-name>\n"
                         + "    </auth-constraint>\n"
                         + "  </security-constraint>\n"
                         + "  <security-role><role-name>staff</role-name></security-role>\n"
                         + "  <security-role><role-name>users</role-name></security-role>\n"
                         + "</web-app>";
        WebArchive webxmlApp = ShrinkWrap.create(WebArchive.class, APP_WEBXML + ".war")
                                         .addClass(EchoServlet.class)
                                         .addAsWebInfResource(new StringAsset(webXml1), "web.xml")
                                         .addAsWebResource(new StringAsset("Static file content for testing"), "static.txt");

        // 2. annotationApp: @WebServlet("/") with @ServletSecurity(rolesAllowed="staff")
        WebArchive annotationApp = ShrinkWrap.create(WebArchive.class, APP_ANNOTATION + ".war")
                                             .addClass(AnnotatedDefaultServlet.class);

        // 3. contextRootApp: @WebServlet("") with @ServletSecurity(rolesAllowed="staff")
        WebArchive contextRootApp = ShrinkWrap.create(WebArchive.class, APP_CONTEXT_ROOT + ".war")
                                               .addClass(AnnotatedContextRootServlet.class);

        // 4. denyApp: security-constraint on "/" with empty <auth-constraint/> (deny all)
        String webXmlDeny = "<web-app xmlns=\"http://xmlns.jcp.org/xml/ns/javaee\" version=\"3.1\">\n"
                            + "  <servlet>\n"
                            + "    <servlet-name>EchoServlet</servlet-name>\n"
                            + "    <servlet-class>" + EchoServlet.class.getName() + "</servlet-class>\n"
                            + "  </servlet>\n"
                            + "  <servlet-mapping>\n"
                            + "    <servlet-name>EchoServlet</servlet-name>\n"
                            + "    <url-pattern>/echo</url-pattern>\n"
                            + "  </servlet-mapping>\n"
                            + "  <security-constraint>\n"
                            + "    <web-resource-collection>\n"
                            + "      <web-resource-name>DenyAllDefaultArea</web-resource-name>\n"
                            + "      <url-pattern>/</url-pattern>\n"
                            + "    </web-resource-collection>\n"
                            + "    <auth-constraint/>\n"
                            + "  </security-constraint>\n"
                            + "</web-app>";
        WebArchive denyApp = ShrinkWrap.create(WebArchive.class, APP_DENY + ".war")
                                       .addClass(EchoServlet.class)
                                       .addAsWebInfResource(new StringAsset(webXmlDeny), "web.xml");

        // 5. precedenceApp: /public/* unconstrained vs / requiring role "staff"
        String webXmlPrecedence = "<web-app xmlns=\"http://xmlns.jcp.org/xml/ns/javaee\" version=\"3.1\">\n"
                                  + "  <servlet>\n"
                                  + "    <servlet-name>EchoServlet</servlet-name>\n"
                                  + "    <servlet-class>" + EchoServlet.class.getName() + "</servlet-class>\n"
                                  + "  </servlet>\n"
                                  + "  <servlet-mapping>\n"
                                  + "    <servlet-name>EchoServlet</servlet-name>\n"
                                  + "    <url-pattern>/public/echo</url-pattern>\n"
                                  + "  </servlet-mapping>\n"
                                  + "  <servlet-mapping>\n"
                                  + "    <servlet-name>EchoServlet</servlet-name>\n"
                                  + "    <url-pattern>/private/echo</url-pattern>\n"
                                  + "  </servlet-mapping>\n"
                                  + "  <security-constraint>\n"
                                  + "    <web-resource-collection>\n"
                                  + "      <web-resource-name>PublicPrefixArea</web-resource-name>\n"
                                  + "      <url-pattern>/public/*</url-pattern>\n"
                                  + "    </web-resource-collection>\n"
                                  + "  </security-constraint>\n"
                                  + "  <security-constraint>\n"
                                  + "    <web-resource-collection>\n"
                                  + "      <web-resource-name>DefaultArea</web-resource-name>\n"
                                  + "      <url-pattern>/</url-pattern>\n"
                                  + "    </web-resource-collection>\n"
                                  + "    <auth-constraint>\n"
                                  + "      <role-name>staff</role-name>\n"
                                  + "    </auth-constraint>\n"
                                  + "  </security-constraint>\n"
                                  + "  <security-role><role-name>staff</role-name></security-role>\n"
                                  + "</web-app>";
        WebArchive precedenceApp = ShrinkWrap.create(WebArchive.class, APP_PRECEDENCE + ".war")
                                             .addClass(EchoServlet.class)
                                             .addAsWebInfResource(new StringAsset(webXmlPrecedence), "web.xml")
                                             .addAsWebResource(new StringAsset("Public info"), "public/info.txt");

        ShrinkHelper.exportDropinAppToServer(server, webxmlApp);
        ShrinkHelper.exportDropinAppToServer(server, annotationApp);
        ShrinkHelper.exportDropinAppToServer(server, contextRootApp);
        ShrinkHelper.exportDropinAppToServer(server, denyApp);
        ShrinkHelper.exportDropinAppToServer(server, precedenceApp);

        server.startServer(WCDefaultPatternSecurityTest.class.getSimpleName() + ".log");

        server.waitForStringInLog("CWWKZ0001I: Application " + APP_WEBXML + " started");
        server.waitForStringInLog("CWWKZ0001I: Application " + APP_ANNOTATION + " started");
        server.waitForStringInLog("CWWKZ0001I: Application " + APP_CONTEXT_ROOT + " started");
        server.waitForStringInLog("CWWKZ0001I: Application " + APP_DENY + " started");
        server.waitForStringInLog("CWWKZ0001I: Application " + APP_PRECEDENCE + " started");
    }

    @AfterClass
    public static void tearDown() throws Exception {
        if (server != null && server.isStarted()) {
            server.stopServer("SRVE0190E:.*");
        }
    }

    private HttpResponse executeRequest(String appName, String path, String user, String password) throws IOException {
        int port = server.getHttpDefaultPort();
        URL url = new URL("http://" + server.getHostname() + ":" + port + "/" + appName + path);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setConnectTimeout(15000);
        conn.setReadTimeout(15000);
        conn.setInstanceFollowRedirects(false);

        if (user != null && password != null) {
            String credentials = user + ":" + password;
            String encoded = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
            conn.setRequestProperty("Authorization", "Basic " + encoded);
        }

        int statusCode = conn.getResponseCode();
        String body = "";
        InputStream is = (statusCode >= 200 && statusCode < 400) ? conn.getInputStream() : conn.getErrorStream();
        if (is != null) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = reader.readLine()) != null) {
                    sb.append(line).append("\n");
                }
                body = sb.toString();
            }
        }
        return new HttpResponse(statusCode, body);
    }

    private static class HttpResponse {
        final int statusCode;
        final String body;

        HttpResponse(int statusCode, String body) {
            this.statusCode = statusCode;
            this.body = body;
        }
    }

    /* -------------------------------------------------------------------------
     * 1. web.xml Default Pattern ("/") Constraint Tests
     * ------------------------------------------------------------------------- */

    @Test
    public void testWebXmlDefaultConstraint_RootPath_RequiresAuth() throws Exception {
        HttpResponse respUnauth = executeRequest(APP_WEBXML, "/", null, null);
        assertEquals("Unauthenticated request to root '/' must return 401", 401, respUnauth.statusCode);

        HttpResponse respAuth = executeRequest(APP_WEBXML, "/", "staffUser", "password");
        assertEquals("Authorized staff user must return 200 on root '/'", 200, respAuth.statusCode);

        HttpResponse respForbidden = executeRequest(APP_WEBXML, "/", "normalUser", "password");
        assertEquals("User with wrong role must return 403 on root '/'", 403, respForbidden.statusCode);
    }

    @Test
    public void testWebXmlDefaultConstraint_UnmappedSubpath_RequiresAuth() throws Exception {
        HttpResponse respUnauth = executeRequest(APP_WEBXML, "/other/unmapped", null, null);
        assertEquals("Unauthenticated request to unmapped subpath must return 401", 401, respUnauth.statusCode);

        HttpResponse respAuth = executeRequest(APP_WEBXML, "/other/unmapped", "staffUser", "password");
        assertEquals("Authorized staff user must return 200 on unmapped subpath", 200, respAuth.statusCode);

        HttpResponse respForbidden = executeRequest(APP_WEBXML, "/other/unmapped", "normalUser", "password");
        assertEquals("User with wrong role must return 403 on unmapped subpath", 403, respForbidden.statusCode);
    }

    @Test
    public void testWebXmlDefaultConstraint_StaticFile_RequiresAuth() throws Exception {
        HttpResponse respUnauth = executeRequest(APP_WEBXML, "/static.txt", null, null);
        assertEquals("Unauthenticated request to static file must return 401", 401, respUnauth.statusCode);

        HttpResponse respAuth = executeRequest(APP_WEBXML, "/static.txt", "staffUser", "password");
        assertEquals("Authorized staff user must return 200 on static file", 200, respAuth.statusCode);
        assertTrue("Response body must contain authorized response", respAuth.body.contains("user=staffUser") || respAuth.body.contains("Static file content"));
    }

    /* -------------------------------------------------------------------------
     * 2. Annotated Default Servlet ("/") Security Tests
     * ------------------------------------------------------------------------- */

    @Test
    public void testAnnotatedDefaultServlet_RootPath_RequiresAuth() throws Exception {
        HttpResponse respUnauth = executeRequest(APP_ANNOTATION, "/", null, null);
        assertEquals("Unauthenticated request to annotated default servlet root must return 401", 401, respUnauth.statusCode);

        HttpResponse respAuth = executeRequest(APP_ANNOTATION, "/", "staffUser", "password");
        assertEquals("Authorized staff user must return 200 on annotated default servlet root", 200, respAuth.statusCode);
        assertTrue("Body must indicate authenticated staff user", respAuth.body.contains("user=staffUser"));
    }

    @Test
    public void testAnnotatedDefaultServlet_UnmappedSubpath_RequiresAuth() throws Exception {
        HttpResponse respUnauth = executeRequest(APP_ANNOTATION, "/salaries/2026", null, null);
        assertEquals("Unauthenticated request to unmapped path under default servlet must return 401", 401, respUnauth.statusCode);

        HttpResponse respAuth = executeRequest(APP_ANNOTATION, "/salaries/2026", "staffUser", "password");
        assertEquals("Authorized staff user must return 200 on unmapped subpath", 200, respAuth.statusCode);
        assertTrue("Body must indicate authenticated staff user", respAuth.body.contains("user=staffUser"));

        HttpResponse respForbidden = executeRequest(APP_ANNOTATION, "/salaries/2026", "normalUser", "password");
        assertEquals("User without staff role must return 403 on subpath", 403, respForbidden.statusCode);
    }

    /* -------------------------------------------------------------------------
     * 3. Annotated Context Root Servlet ("") Security Tests
     * ------------------------------------------------------------------------- */

    @Test
    public void testAnnotatedContextRootServlet_ContextRoot_RequiresAuth() throws Exception {
        HttpResponse respUnauth = executeRequest(APP_CONTEXT_ROOT, "/", null, null);
        assertEquals("Unauthenticated request to context root servlet must return 401", 401, respUnauth.statusCode);

        HttpResponse respAuth = executeRequest(APP_CONTEXT_ROOT, "/", "staffUser", "password");
        assertEquals("Authorized staff user must return 200 on context root", 200, respAuth.statusCode);

        HttpResponse respForbidden = executeRequest(APP_CONTEXT_ROOT, "/", "normalUser", "password");
        assertEquals("User without staff role must return 403 on context root", 403, respForbidden.statusCode);
    }

    /* -------------------------------------------------------------------------
     * 4. Deny-All Security Constraint on Default Pattern ("/")
     * ------------------------------------------------------------------------- */

    @Test
    public void testDefaultDenyConstraint_RootAndSubpath_Returns403() throws Exception {
        HttpResponse respRootUnauth = executeRequest(APP_DENY, "/", null, null);
        assertEquals("Default-deny constraint on root must return 403", 403, respRootUnauth.statusCode);

        HttpResponse respRootAuth = executeRequest(APP_DENY, "/", "staffUser", "password");
        assertEquals("Default-deny constraint on root must return 403 even for authenticated staff", 403, respRootAuth.statusCode);

        HttpResponse respSubUnauth = executeRequest(APP_DENY, "/subpath", null, null);
        assertEquals("Default-deny constraint on subpath must return 403", 403, respSubUnauth.statusCode);

        HttpResponse respSubAuth = executeRequest(APP_DENY, "/subpath", "staffUser", "password");
        assertEquals("Default-deny constraint on subpath must return 403 even for authenticated staff", 403, respSubAuth.statusCode);
    }

    /* -------------------------------------------------------------------------
     * 5. Precedence: Explicit Prefix Match (/public/*) Over Default Match (/)
     * ------------------------------------------------------------------------- */

    @Test
    public void testPrecedence_PublicPrefixAllowed_DefaultPathRequiresAuth() throws Exception {
        // Explicit prefix /public/* is unconstrained -> must allow unauthenticated access (200)
        HttpResponse respPublicEcho = executeRequest(APP_PRECEDENCE, "/public/echo", null, null);
        assertEquals("Public prefix mapped servlet must return 200 for unauthenticated request", 200, respPublicEcho.statusCode);

        HttpResponse respPublicStatic = executeRequest(APP_PRECEDENCE, "/public/info.txt", null, null);
        assertEquals("Public prefix static resource must return 200 for unauthenticated request", 200, respPublicStatic.statusCode);

        // Fallback default paths match "/" constraint -> must require authentication (401 unauthenticated, 200 authorized)
        HttpResponse respPrivateEchoUnauth = executeRequest(APP_PRECEDENCE, "/private/echo", null, null);
        assertEquals("Unmapped or non-public path must require authentication (401)", 401, respPrivateEchoUnauth.statusCode);

        HttpResponse respPrivateEchoAuth = executeRequest(APP_PRECEDENCE, "/private/echo", "staffUser", "password");
        assertEquals("Authorized staff user must return 200 on protected default path", 200, respPrivateEchoAuth.statusCode);
    }
}
