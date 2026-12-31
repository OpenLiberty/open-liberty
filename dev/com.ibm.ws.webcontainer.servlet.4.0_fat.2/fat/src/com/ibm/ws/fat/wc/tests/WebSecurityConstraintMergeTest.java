/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package com.ibm.ws.fat.wc.tests;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.logging.Logger;

import org.apache.hc.client5.http.classic.methods.HttpGet;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.CloseableHttpResponse;
import org.apache.hc.client5.http.impl.classic.HttpClientBuilder;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.io.entity.EntityUtils;
import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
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
 * Tests that security-constraints are enforced correctly when:
 * <ul>
 * <li>case 1: the auth-constraint role-name is "*" with and without a declared security-role</li>
 * <li>case 2: security-constraints share a web-resource-name, either with different url-patterns
 * (web.xml) or with the same url-pattern (web.xml and web-fragment.xml)</li>
 * </ul>
 */
@RunWith(FATRunner.class)
public class WebSecurityConstraintMergeTest {

    private static final Logger LOG = Logger.getLogger(WebSecurityConstraintMergeTest.class.getName());

    private static final String NO_ROLE_APP = "AllRolesNoSecurityRole";
    private static final String WITH_ROLE_APP = "AllRolesWithSecurityRole";
    private static final String SAME_APP = "SecConstraintCollisionSame";
    private static final String COPY_APP = "SecConstraintCollisionCopy";
    private static final String FRAGMENT_JAR = "SecConstraintFragment.jar";

    private static final String STAFF_USER = "user1";
    private static final String STAFF_PASSWORD = "user1Login";
    private static final String ADMIN_USER = "adminUser";
    private static final String ADMIN_PASSWORD = "adminUserLogin";
    private static final String GUEST_USER = "guestUser";
    private static final String GUEST_PASSWORD = "guestUserLogin";

    @Server("servlet40_secConstraintMerge")
    public static LibertyServer server;

    @BeforeClass
    public static void setUp() throws Exception {
        WebArchive noRoleWar = ShrinkWrap.create(WebArchive.class, NO_ROLE_APP + ".war");
        noRoleWar.addClass("com.ibm.ws.fat.wc.secmerge.AllRolesNoRoleServlet");
        ShrinkHelper.addDirectory(noRoleWar, "test-applications/" + NO_ROLE_APP + ".war/resources");

        WebArchive withRoleWar = ShrinkWrap.create(WebArchive.class, WITH_ROLE_APP + ".war");
        withRoleWar.addClass("com.ibm.ws.fat.wc.secmerge.AllRolesWithRoleServlet");
        ShrinkHelper.addDirectory(withRoleWar, "test-applications/" + WITH_ROLE_APP + ".war/resources");

        WebArchive sameWar = ShrinkWrap.create(WebArchive.class, SAME_APP + ".war");
        sameWar.addClass("com.ibm.ws.fat.wc.secmerge.collision.SameStaffServlet");
        ShrinkHelper.addDirectory(sameWar, "test-applications/" + SAME_APP + ".war/resources");

        JavaArchive fragmentJar = ShrinkWrap.create(JavaArchive.class, FRAGMENT_JAR);
        fragmentJar.addClass("com.ibm.ws.fat.wc.secmerge.fragment.FragmentAdminServlet");
        ShrinkHelper.addDirectory(fragmentJar, "test-applications/" + FRAGMENT_JAR + "/resources");

        WebArchive copyWar = ShrinkWrap.create(WebArchive.class, COPY_APP + ".war");
        copyWar.addClass("com.ibm.ws.fat.wc.secmerge.collision.CopyAdminServlet");
        copyWar.addAsLibrary(fragmentJar);
        ShrinkHelper.addDirectory(copyWar, "test-applications/" + COPY_APP + ".war/resources");

        ShrinkHelper.exportToServer(server, "apps", noRoleWar);
        ShrinkHelper.exportToServer(server, "apps", withRoleWar);
        ShrinkHelper.exportToServer(server, "apps", sameWar);
        ShrinkHelper.exportToServer(server, "apps", copyWar);

        server.startServer(WebSecurityConstraintMergeTest.class.getSimpleName() + ".log");
    }

    @AfterClass
    public static void tearDown() throws Exception {
        if (server != null && server.isStarted()) {
            server.stopServer();
        }
    }

    /**
     * A security-constraint with auth-constraint role-name "*" in an application that declares
     * no security-role: "*" matches no roles, so access is precluded for everyone.
     * Expect 403 both without credentials and with valid credentials.
     */
    @Test
    public void testCase1_AllRolesWithNoDeclaredSecurityRole_PrecludesAccess_403() throws Exception {
        String path = "/" + NO_ROLE_APP + "/AllRolesNoRole";

        sendRequest(path, null, null, 403);
        sendRequest(path, STAFF_USER, STAFF_PASSWORD, 403);
        sendRequest(path, ADMIN_USER, ADMIN_PASSWORD, 403);
    }

    /**
     * A security-constraint with auth-constraint role-name "*" in an application that declares
     * security roles: authentication is required, and any user mapped to a declared role is allowed.
     * Expect 401 without credentials, 200 for users in a declared role, and 403 for an
     * authenticated user that is not mapped to any declared role.
     */
    @Test
    public void testCase1_AllRolesWithDeclaredSecurityRole_EnforcesAuth_401And200() throws Exception {
        String path = "/" + WITH_ROLE_APP + "/AllRolesWithRole";

        sendRequest(path, null, null, 401);

        String staffBody = sendRequest(path, STAFF_USER, STAFF_PASSWORD, 200);
        assertTrue("Unexpected response: " + staffBody, staffBody.contains("AllRolesWithRoleServlet reached, user=" + STAFF_USER));

        String adminBody = sendRequest(path, ADMIN_USER, ADMIN_PASSWORD, 200);
        assertTrue("Unexpected response: " + adminBody, adminBody.contains("AllRolesWithRoleServlet reached, user=" + ADMIN_USER));

        sendRequest(path, GUEST_USER, GUEST_PASSWORD, 403);
    }

    /**
     * Two security-constraints use the same web-resource-name with different url-patterns and roles.
     * Both must be enforced: /staff/* requires staff and /admin/* requires admin.
     */
    @Test
    public void testCase2_SameWebResourceNameDifferentUrls_BothEnforced() throws Exception {
        String staffPath = "/" + SAME_APP + "/staff/resource";
        String adminPath = "/" + SAME_APP + "/admin/resource";

        sendRequest(staffPath, null, null, 401);
        String staffBody = sendRequest(staffPath, STAFF_USER, STAFF_PASSWORD, 200);
        assertTrue("Unexpected response: " + staffBody, staffBody.contains("SameStaffServlet reached"));
        sendRequest(staffPath, ADMIN_USER, ADMIN_PASSWORD, 403);
        sendRequest(staffPath, GUEST_USER, GUEST_PASSWORD, 403);

        sendRequest(adminPath, null, null, 401);
        String adminBody = sendRequest(adminPath, ADMIN_USER, ADMIN_PASSWORD, 200);
        assertTrue("Unexpected response: " + adminBody, adminBody.contains("SameStaffServlet reached"));
        sendRequest(adminPath, STAFF_USER, STAFF_PASSWORD, 403);
        sendRequest(adminPath, GUEST_USER, GUEST_PASSWORD, 403);
    }

    /**
     * The web.xml and the web-fragment.xml of SecConstraintFragment.jar declare a security-constraint
     * with the same web-resource-name and the same url-pattern. The merged constraint must be enforced
     * for the servlet in the WAR and for the servlet in the fragment JAR.
     */
    @Test
    public void testCase2_CopyWebResourceNameSameUrl_Enforced() throws Exception {
        String warServletPath = "/" + COPY_APP + "/admin/copy";
        String fragmentServletPath = "/" + COPY_APP + "/admin/fragment";

        sendRequest(warServletPath, null, null, 401);
        String warBody = sendRequest(warServletPath, ADMIN_USER, ADMIN_PASSWORD, 200);
        assertTrue("Unexpected response: " + warBody, warBody.contains("CopyAdminServlet reached"));
        sendRequest(warServletPath, STAFF_USER, STAFF_PASSWORD, 403);

        sendRequest(fragmentServletPath, null, null, 401);
        String fragmentBody = sendRequest(fragmentServletPath, ADMIN_USER, ADMIN_PASSWORD, 200);
        assertTrue("Unexpected response: " + fragmentBody, fragmentBody.contains("FragmentAdminServlet reached"));
        sendRequest(fragmentServletPath, STAFF_USER, STAFF_PASSWORD, 403);
    }

    /**
     * Sends a GET request using a new HttpClient, with basic authentication when a user is given.
     *
     * @return the response body
     */
    private String sendRequest(String path, String user, String password, int expectedStatus) throws Exception {
        String url = "http://" + server.getHostname() + ":" + server.getHttpDefaultPort() + path;
        HttpGet getMethod = new HttpGet(url);
        if (user != null) {
            getMethod.setHeader(HttpHeaders.AUTHORIZATION, basicAuthHeader(user, password));
        }

        LOG.info("Sending request: url=" + url + ", user=" + user + ", expected status=" + expectedStatus);
        try (final CloseableHttpClient client = HttpClientBuilder.create().build()) {
            try (final CloseableHttpResponse response = client.execute(getMethod)) {
                String body = EntityUtils.toString(response.getEntity());
                LOG.info("Response: status=" + response.getCode() + ", body=" + body);
                assertEquals("Unexpected status code for " + url + " with user " + user, expectedStatus, response.getCode());
                return body;
            }
        }
    }

    private static String basicAuthHeader(String user, String password) {
        String credentials = user + ":" + password;
        return "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
    }
}
