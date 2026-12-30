/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 *     IBM Corporation - initial API and implementation
 *******************************************************************************/

package com.ibm.ws.security.javaeesec.fat;

import static com.ibm.ws.security.javaeesec.fat_helper.Constants.getRemoteUserFound;
import static com.ibm.ws.security.javaeesec.fat_helper.Constants.getUserPrincipalFound;
import static javax.servlet.http.HttpServletResponse.SC_OK;
import static javax.servlet.http.HttpServletResponse.SC_UNAUTHORIZED;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.apache.http.impl.client.DefaultHttpClient;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;
import org.junit.runner.RunWith;

import com.ibm.websphere.simplicity.log.Log;
import com.ibm.ws.com.unboundid.InMemoryLDAPServer;
import com.ibm.ws.security.javaeesec.fat_helper.FATHelper;
import com.ibm.ws.security.javaeesec.fat_helper.JavaEESecTestBase;
import com.ibm.ws.security.javaeesec.fat_helper.WCApplicationHelper;
import com.ibm.ws.security.javaeesec.identitystore.LdapIdentityStore;
import com.unboundid.ldap.sdk.Entry;

import componenttest.annotation.ExpectedFFDC;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.custom.junit.runner.Mode;
import componenttest.custom.junit.runner.Mode.TestMode;
import componenttest.topology.impl.LibertyServer;
import componenttest.topology.impl.LibertyServerFactory;

/**
 * Verifies that {@link LdapIdentityStore} treats the caller name from an HTTP Basic request as a literal
 * value and not as part of the LDAP search filter (RFC 4515 escaping), and that a blank password is
 * rejected with 401 before any directory search.
 *
 * <p>
 * The application is {@code JavaEESecAnnotatedBasicAuthServlet.war} (HTTP Basic plus an
 * {@code @LdapIdentityStoreDefinition} with {@code callerSearchFilter = (&(objectclass=person)(uid=%s))}).
 * The server maps the {@code javaeesec_basic} role to {@code ALL_AUTHENTICATED_USERS}, so an authenticated
 * caller is always authorized and a 403 can only come from an exception thrown by the identity store.
 *
 * <p>
 * Every request uses a new HTTP client, so an LTPA cookie from one request cannot authenticate another.
 *
 * <p>
 * Expected status codes below are for the fixed build. The tests that fail on an unfixed build are marked
 * "Unfixed build" in their Javadoc.
 */
@RunWith(FATRunner.class)
@Mode(TestMode.LITE)
public class LdapIdentityStoreSpecialCharsTest extends JavaEESecTestBase {

    private static final LibertyServer myServer = LibertyServerFactory.getLibertyServer("com.ibm.ws.security.javaeesec.ldapidstore.specialchars.fat");
    private static final Class<?> logClass = LdapIdentityStoreSpecialCharsTest.class;
    private static final String JAR_NAME = "JavaEESecBase.jar";
    private static final String APP_PATH = "/JavaEESecAnnotatedBasicAuthServlet/JavaEESecAnnotatedBasic";

    private static String urlBase;
    private static InMemoryLDAPServer ldapServer = null;

    /*
     * The base DN, bind DN and bind password are fixed by the annotations in JavaEESecAnnotatedBasicAuthServlet.
     */
    private static final String LDAP_BASE_DN = "o=ibm,c=us";
    private static final String BIND_UID = "jaspildapuser1";
    private static final String BIND_PASSWORD = "s3cur1ty";

    private static final String ALICE = "alice";
    private static final String ALICE_PASSWORD = "alice-pw";
    private static final String ROOT = "root";
    private static final String ROOT_PASSWORD = "root-pw";
    private static final String SPECIAL_UID = "spec(ial)*user";
    private static final String SPECIAL_PASSWORD = "special-pw";

    private static final String WRONG_PASSWORD = "wrong-pw";
    private static final String BLANK_PASSWORD = " ";

    // employeeNumber of root is 7742-K9, so "7*" matches root and "8*" does not.
    private static final String SPECIAL_ROOT_EMPLOYEE_NUMBER_MATCH = "root)(employeeNumber=7*";
    private static final String SPECIAL_ROOT_EMPLOYEE_NUMBER_NO_MATCH = "root)(employeeNumber=8*";
    private static final String SPECIAL_ROOT_EMPLOYEE_TYPE_MATCH = "root)(employeeType=active";
    // Filter becomes (&(objectclass=person)(uid=*)(|(uid=alice)(&(uid=root)(employeeNumber=N*)))) on an unfixed build.
    private static final String SPECIAL_OR_ALICE_ROOT_MATCH = "*)(|(uid=alice)(&(uid=root)(employeeNumber=7*))";
    private static final String SPECIAL_OR_ALICE_ROOT_NO_MATCH = "*)(|(uid=alice)(&(uid=root)(employeeNumber=8*))";

    public LdapIdentityStoreSpecialCharsTest() {
        super(myServer, logClass);
    }

    @Rule
    public TestName name = new TestName();

    @Override
    protected String getCurrentTestName() {
        return name.getMethodName();
    }

    @BeforeClass
    public static void setUp() throws Exception {
        setupLdapServer();

        WCApplicationHelper.addWarToServerApps(myServer, "JavaEESecAnnotatedBasicAuthServlet.war", true, JAR_NAME, false, "web.jar.base", "web.war.annotatedbasic",
                                               "web.war.identitystores.ldap");

        myServer.startServer(true);
        urlBase = "http://" + myServer.getHostname() + ":" + myServer.getHttpDefaultPort() + APP_PATH;
    }

    @AfterClass
    public static void tearDown() throws Exception {
        try {
            myServer.stopServer();
        } finally {
            if (ldapServer != null) {
                try {
                    ldapServer.shutDown();
                } catch (Exception e) {
                    Log.error(logClass, "tearDown", e, "LDAP server threw error while stopping. " + e.getMessage());
                }
            }
        }
    }

    /**
     * Start the in-memory LDAP server with the bind user, alice, root and a user whose uid contains
     * the filter special characters "(", ")" and "*".
     */
    private static void setupLdapServer() throws Exception {
        ldapServer = new InMemoryLDAPServer(false, Integer.getInteger("ldap.1.port", 10389), 0, LDAP_BASE_DN);

        Entry entry = new Entry(LDAP_BASE_DN);
        entry.addAttribute("objectclass", "organization");
        entry.addAttribute("o", "ibm");
        ldapServer.add(entry);

        ldapServer.add(createPerson(BIND_UID, BIND_PASSWORD));
        ldapServer.add(createPerson(ALICE, ALICE_PASSWORD));

        entry = createPerson(ROOT, ROOT_PASSWORD);
        entry.addAttribute("employeeNumber", "7742-K9");
        entry.addAttribute("mail", "root@example.com");
        entry.addAttribute("employeeType", "active");
        ldapServer.add(entry);

        ldapServer.add(createPerson(SPECIAL_UID, SPECIAL_PASSWORD));
    }

    private static Entry createPerson(String uid, String password) {
        Entry entry = new Entry("uid=" + uid + "," + LDAP_BASE_DN);
        entry.addAttribute("objectclass", "inetorgperson");
        entry.addAttribute("objectclass", "person");
        entry.addAttribute("uid", uid);
        entry.addAttribute("sn", uid + "sn");
        entry.addAttribute("cn", uid + "cn");
        entry.addAttribute("userPassword", password);
        return entry;
    }

    /**
     * Send one HTTP Basic request with a new HTTP client, so no cookie is shared with any other request.
     *
     * @return The response body.
     */
    private String request(String user, String password, int expectedStatusCode) throws Exception {
        DefaultHttpClient httpclient = new DefaultHttpClient();
        try {
            return executeGetRequestBasicAuthCredsPreemptive(httpclient, urlBase, user, password, expectedStatusCode);
        } finally {
            httpclient.getConnectionManager().shutdown();
        }
    }

    private void verifyAuthenticatedAs(String response, String user) {
        verifyUserResponse(response, getUserPrincipalFound + user, getRemoteUserFound + user);
    }

    /**
     * A valid user and password logs in. Same result on fixed and unfixed builds.
     */
    @Test
    public void testValidUser_200() throws Exception {
        String response = request(ALICE, ALICE_PASSWORD, SC_OK);
        verifyAuthenticatedAs(response, ALICE);
    }

    /**
     * An existing user with a wrong, non-blank password is rejected with 401. The user bind fails with an
     * {@code AuthenticationException}, which is caught in the identity store. Same result on fixed and unfixed builds.
     *
     * <p>
     * TODO: confirm on the first run that this path produces the FFDC. If it does not, remove the annotation.
     */
    @Test
    @ExpectedFFDC("javax.naming.AuthenticationException")
    public void testWrongPassword_401() throws Exception {
        request(ALICE, WRONG_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * An unknown user is rejected with 401. Same result on fixed and unfixed builds.
     */
    @Test
    public void testUnknownUser_401() throws Exception {
        request("nosuch", WRONG_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * Special-character filter text that matches exactly one entry (root), with a blank password.
     * Unfixed build: 403, because the search finds one entry and the blank-password bind throws.
     */
    @Test
    public void testSpecialEmployeeNumberMatch_blankPassword_401() throws Exception {
        request(SPECIAL_ROOT_EMPLOYEE_NUMBER_MATCH, BLANK_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * Special-character filter text that matches no entry, with a blank password. Same result on fixed and unfixed builds.
     */
    @Test
    public void testSpecialEmployeeNumberNoMatch_blankPassword_401() throws Exception {
        request(SPECIAL_ROOT_EMPLOYEE_NUMBER_NO_MATCH, BLANK_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * Special-character employeeType filter text that matches exactly one entry (root), with a blank password.
     * Unfixed build: 403.
     */
    @Test
    public void testSpecialEmployeeTypeMatch_blankPassword_401() throws Exception {
        request(SPECIAL_ROOT_EMPLOYEE_TYPE_MATCH, BLANK_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * A wildcard in the user name must not match "alice", even with alice's correct password.
     * Unfixed build: 200 as alice.
     */
    @Test
    public void testWildcardUserName_validPassword_401() throws Exception {
        request("ali*", ALICE_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * Special-character OR clause that matches two entries (alice and root), with alice's password.
     * Same result on fixed and unfixed builds (unfixed: 2 matches, so no user).
     */
    @Test
    public void testSpecialOrFilterTwoMatches_validPassword_401() throws Exception {
        request(SPECIAL_OR_ALICE_ROOT_MATCH, ALICE_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * Special-character OR clause that matches one entry (alice), with alice's password.
     * Unfixed build: 200 as alice.
     */
    @Test
    public void testSpecialOrFilterOneMatch_validPassword_401() throws Exception {
        request(SPECIAL_OR_ALICE_ROOT_NO_MATCH, ALICE_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * An existing user with a blank password is rejected with 401 before any search.
     * Unfixed build: 403.
     */
    @Test
    public void testExistingUser_blankPassword_401() throws Exception {
        request(ALICE, BLANK_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * An unknown user with a blank password is rejected with 401. Same result on fixed and unfixed builds.
     */
    @Test
    public void testUnknownUser_blankPassword_401() throws Exception {
        request("nosuch", BLANK_PASSWORD, SC_UNAUTHORIZED);
    }

    /**
     * A directory entry whose uid contains "(", ")" and "*" can log in, because the name is escaped
     * and matched literally. Unfixed build: the name is parsed as filter syntax, so the login fails.
     */
    @Test
    public void testUidWithFilterSpecialCharacters_200() throws Exception {
        String response = request(SPECIAL_UID, SPECIAL_PASSWORD, SC_OK);
        verifyAuthenticatedAs(response, SPECIAL_UID);
    }

    /**
     * The filter sent to the directory has the special characters of the user name escaped.
     * A wrong, non-blank password is used so the blank-password check does not skip the search.
     * Unfixed build: the search filter line contains the raw "uid=root)(employeeNumber=7*".
     *
     * The 'JNDI_CALL search' trace entry spans several lines and the filter is on its own line, so the
     * filter line is matched directly. Method entry traces also print the raw user name as an argument,
     * so only lines that look like the complete caller search filter are examined.
     */
    @Test
    public void testEscapedFilterInTrace() throws Exception {
        FATHelper.resetMarksInLogs(myServer);

        request(SPECIAL_ROOT_EMPLOYEE_NUMBER_MATCH, WRONG_PASSWORD, SC_UNAUTHORIZED);

        List<String> filterLines = findCallerSearchFilterLines();
        assertFalse("No caller search filter line was found in the trace after the request.", filterLines.isEmpty());
        String filters = String.join("\n", filterLines);
        Log.info(logClass, getCurrentTestName(), "Caller search filter lines: " + filters);

        assertTrue("Escaped special-character name not found in the search filter: " + filters,
                   filters.contains("(uid=root\\29\\28employeeNumber=7\\2a)"));
        assertFalse("Raw special-character name found in the search filter: " + filters, filters.contains("uid=root)(employeeNumber=7*"));
    }

    /**
     * Find the trace lines holding the complete caller search filter, "(&(objectclass=person)(uid=...))",
     * written since the mark. Trace can be written a little after the response, so look again for up to
     * 10 seconds if none is found yet.
     */
    private List<String> findCallerSearchFilterLines() throws Exception {
        String regexp = "^\\s*\\(&\\(objectclass=person\\)\\(uid=.*\\)\\)\\s*$";
        List<String> lines = myServer.findStringsInLogsAndTraceUsingMark(regexp);
        for (int i = 0; lines.isEmpty() && i < 20; i++) {
            Thread.sleep(500);
            lines = myServer.findStringsInLogsAndTraceUsingMark(regexp);
        }
        return lines;
    }
}
