/*******************************************************************************
 * Copyright (c) 2011, 2026 IBM Corporation and others.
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

package com.ibm.ws.security.quickstart.fat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.util.List;

import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestName;
import org.junit.rules.TestRule;

import com.ibm.websphere.simplicity.log.Log;
import com.ibm.ws.security.registry.test.UserRegistryServletConnection;

import componenttest.annotation.CheckForLeakedPasswords;
import componenttest.topology.impl.LibertyServer;
import componenttest.topology.impl.LibertyServerFactory;
import componenttest.vulnerability.LeakedPasswordChecker;

@org.junit.runner.RunWith(componenttest.custom.junit.runner.FATRunner.class)
public class FATTest {
    private static final Class<?> c = FATTest.class;
    private static final String QUICK_START_SECURITY_CONFIG = "quickStartSecurityServer.xml";
    private static final String QUICK_START_SECURITY_CONFIG_ENC_PWD = "quickStartSecurityServerEncodedPwd.xml";
    private static final String QUICK_START_SECURITY_CONFIG_HASH_PWD = "quickStartSecurityServerHashPwd.xml";
    private static final String QUICK_START_SECURITY_UPDATED_CONFIG = "quickStartSecurityUpdatedServer.xml";
    private static final String BASIC_REGISTRY_CONFIG = "basicRegistryServer.xml";
    private static final String BASIC_REGISTRY_WITH_QUICK_START_SECURITY_CONFIG = "basicRegistryWithQuickStartSecurityServer.xml";
    private static final String BAD_QUICK_START_SECURITY_CONFIG = "badConfigQuickStartSecurityServer.xml";
    private static final String EMPTY_CONFIG = "emptyServer.xml";

    private static final String ADMIN_USER = "adminUser";
    private static final String ADMIN_PASSWORD = "adminUserPwd";
    // This is encoded as the string 'encodedpwd'
    private static final String ADMIN_PASSWORD_ENCODED = "\\{xor\\}OjE8MDs6Oy8oOw==";
    private static final String ADMIN_PASSWORD_HASHED = "\\{hash\\}ARAAAAAUUEJLREYyV2l0aEhtYWNTSEE1MTIwAAAAIK++ab/VAXS98nJDqHFYX4eTGuunQNNRJIaQm5Dug6MsQAAAACD87pHeRFWFKB9yGvnYFzz2dmd0Cbs4PqGclV9CWvBbAQ==";
    private static final String ADMIN_PASSWORD_DECODED = "encodedpwd";
    private static final String BASIC_USER = "basicUser";
    private static final String BASIC_USER_PASSWORD = "basicUserPwd";

    private final LibertyServer server = LibertyServerFactory.getLibertyServer("com.ibm.ws.security.quickstart.fat");
    private UserRegistryServletConnection servlet;

    @Rule
    public TestName name = new TestName();

    @Rule
    public TestRule passwordChecker = new LeakedPasswordChecker(server);

    @Before
    public void setUp() throws Exception {
        Log.info(c, "setUp", "Setting userRegistry as application");
        server.addInstalledAppForValidation("userRegistry");

        // Copy the internal feature across
        server.copyFileToLibertyInstallRoot("lib/features", "internalFeature/quickstartsecurityfatlibertyinternals-1.0.mf");

        Log.info(c, "setUp", "Creating servlet connection the server");
        servlet = new UserRegistryServletConnection(server.getHostname(), server.getHttpDefaultPort());
    }

    @After
    public void tearDown() throws Exception {
        server.stopServer("CWWKS0900E", "CWWKS0901E", "CWWKS3005E");
    }

    /**
     * Checks to see if there are any error messages logged.
     *
     * @throws Exception
     */
    private void checkForErrorsInLogs() throws Exception {
        checkForErrorsInLogs(null);
    }

    /**
     * Checks to see if there are any error messages logged.
     *
     * @throws Exception
     */
    private void checkForErrorsInLogs(String[] errorsToIgnore) throws Exception {
        List<String> errors = server.findStringsInLogs("CWWKS.*E:");
        boolean errorFound = false;
        for (String error : errors) {
            // CWWKS0901E is currently dependent on the order that the modify and
            // unsetRegistryConfiguration methods are called. But that order is not guaranteed
            // so this message can indicate a brief transient state, and may not be an error
            // for some dynamic tests.
            boolean isError = true;
            if (errorsToIgnore != null && errorsToIgnore.length != 0) {
                for (String msg : errorsToIgnore) {
                    if (error.indexOf(msg) != -1) {
                        isError = false;
                        break;
                    }
                }
            }
            if (isError) {
                errorFound = true;
                Log.info(c, name.getMethodName(), "Error found! " + error);
            }
        }

        assertTrue("Should not find any error messages in the logs, see test log for details",
                   !errorFound);
    }

    /**
     * Authenticate against the quick start security registry.
     */
    @CheckForLeakedPasswords(ADMIN_PASSWORD)
    @Test
    public void quickStartSecurityConfig() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(QUICK_START_SECURITY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertEquals("checkPassword failed for admin user",
                     ADMIN_USER, servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));

        checkForErrorsInLogs();

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Authenticate against the quick start security registry where the password has been encoded.
     */
    @CheckForLeakedPasswords({ ADMIN_PASSWORD, ADMIN_PASSWORD_ENCODED })
    @Test
    public void quickStartSecurityEncodedPwdConfig() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(QUICK_START_SECURITY_CONFIG_ENC_PWD);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertEquals("checkPassword failed for admin user",
                     ADMIN_USER, servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD_DECODED));

        checkForErrorsInLogs();

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Authenticate against the quick start security registry where the password has been encoded.
     */
    @CheckForLeakedPasswords({ ADMIN_PASSWORD, ADMIN_PASSWORD_HASHED })
    @Test
    public void quickStartSecurityHashPwdConfig() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(QUICK_START_SECURITY_CONFIG_HASH_PWD);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertEquals("checkPassword failed for admin user",
                     ADMIN_USER, servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD_DECODED));

        checkForErrorsInLogs();

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Authenticate against the basic registry.
     */
    @CheckForLeakedPasswords(BASIC_USER_PASSWORD)
    @Test
    public void basicRegistryConfig() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(BASIC_REGISTRY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        checkForErrorsInLogs();

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Authenticate against the basic registry while quick start security
     * is configured as well.
     */
    @CheckForLeakedPasswords({ ADMIN_PASSWORD, BASIC_USER_PASSWORD })
    @Test
    public void basicRegistryWithQuickStartSecurityConfig() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(BASIC_REGISTRY_WITH_QUICK_START_SECURITY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        assertEquals("We should find an error message for another registry",
                     1, server.findStringsInLogs("CWWKS0901E").size());

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Authenticate against the basic registry while quick start security
     * is configured as well (but incomplete).
     */
    @CheckForLeakedPasswords({ ADMIN_PASSWORD, BASIC_USER_PASSWORD })
    @Test
    public void badQuickStartSecurityConfig() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(BAD_QUICK_START_SECURITY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));
//need to look for the internal error, not the one from config
        assertEquals("We should find an error message for missing attribute",
                     1, server.findStringsInLogs("CWWKS0900E").size());

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Update the quick start security registry configuration dynamically.
     */
    @Test
    public void dynamicConfigurationUpdate() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(QUICK_START_SECURITY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertEquals("checkPassword failed for admin user",
                     ADMIN_USER, servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertNull("checkPassword should have failed for basic user",
                   servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        server.setMarkToEndOfLog();
        server.setServerConfigurationFile(QUICK_START_SECURITY_UPDATED_CONFIG);
        assertNotNull("Feature manager update message not recieved",
                      server.waitForStringInLog("CWWKG0017I:.*"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        checkForErrorsInLogs();

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Simulate a user configuring quick start security, then changing
     * their environment to use basic.
     */
    @Test
    public void dynamicConfigurationQuickStartToBasic() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(QUICK_START_SECURITY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertEquals("checkPassword failed for admin user",
                     ADMIN_USER, servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertNull("checkPassword should have failed for basic user",
                   servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        server.setMarkToEndOfLog();
        server.setServerConfigurationFile(BASIC_REGISTRY_CONFIG);
        assertNotNull("Feature manager update message not recieved",
                      server.waitForStringInLog("CWWKG0017I:.*"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        checkForErrorsInLogs();

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Simulate a user configuring quick start security, then changing
     * their environment to use basic without removing quick start.
     */
    @Test
    public void dynamicConfigurationQuickStartToBasicWithoutRemovingQuickStart() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(QUICK_START_SECURITY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertEquals("checkPassword failed for admin user",
                     ADMIN_USER, servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertNull("checkPassword should have failed for basic user",
                   servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        server.setMarkToEndOfLog();
        server.setServerConfigurationFile(BASIC_REGISTRY_WITH_QUICK_START_SECURITY_CONFIG);
        assertNotNull("Feature manager update message not recieved",
                      server.waitForStringInLog("CWWKG0017I:.*"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        assertEquals("We should find an error message for another registry",
                     1, server.findStringsInLogs("CWWKS0901E").size());

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Simulate a user configuring basic registry, then configuring quick start security.
     * <p>
     * In this scenario
     */
    @Test
    public void dynamicConfigurationBasicToQuickStart() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(BASIC_REGISTRY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        server.setMarkToEndOfLog();
        server.setServerConfigurationFile(QUICK_START_SECURITY_CONFIG);
        assertNotNull("Feature manager update message not recieved",
                      server.waitForStringInLog("CWWKG0017I:.*"));

        assertEquals("checkPassword failed for admin user",
                     ADMIN_USER, servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertNull("checkPassword should have failed for basic user",
                   servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        checkForErrorsInLogs(new String[] { "CWWKS0901E" });

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Simulate a user configuring basic registry, then configuring quick start security.
     * <p>
     * In this scenario
     */
    @Test
    public void dynamicConfigurationBasicToQuickStartWithoutRemovingBasic() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(BASIC_REGISTRY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        server.setMarkToEndOfLog();
        server.setServerConfigurationFile(BASIC_REGISTRY_WITH_QUICK_START_SECURITY_CONFIG);
        assertNotNull("Feature manager update message not recieved",
                      server.waitForStringInLog("CWWKG0017I:.*"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        assertEquals("We should find an error message for another registry",
                     1, server.findStringsInLogs("CWWKS0901E").size());

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

    /**
     * Simulate a complicated configure, unconfigure environment:
     * 1. Configure quick start security
     * 2. Go empty
     * 3. Configure basic registry
     */
    @Test
    public void dynamicConfigurationComplex() throws Exception {
        Log.info(c, name.getMethodName(), "Entering " + name.getMethodName());

        server.setServerConfigurationFile(QUICK_START_SECURITY_CONFIG);
        server.startServer(name.getMethodName() + ".log");
        assertNotNull("Security service did not report it was ready",
                      server.waitForStringInLog("CWWKS0008I"));

        assertEquals("checkPassword failed for admin user",
                     ADMIN_USER, servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertNull("checkPassword should have failed for basic user",
                   servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        server.setMarkToEndOfLog();
        server.setServerConfigurationFile(EMPTY_CONFIG);
        assertNotNull("First feature manager update message not recieved",
                      server.waitForStringInLog("CWWKG0017I:.*"));
        assertTrue("Should get RegistryException message back as we have no registry",
                   servlet.getRealm().matches(".*com.ibm.ws.security.registry.RegistryException.*CWWKS3005E.*"));

        server.setMarkToEndOfLog();
        server.setServerConfigurationFile(BASIC_REGISTRY_CONFIG);
        assertNotNull("Second feature manager update message not recieved",
                      server.waitForStringInLog("CWWKG0017I:.*"));

        assertNull("checkPassword should have failed for admin user",
                   servlet.checkPassword(ADMIN_USER, ADMIN_PASSWORD));
        assertEquals("checkPassword failed for basic user",
                     BASIC_USER, servlet.checkPassword(BASIC_USER, BASIC_USER_PASSWORD));

        Log.info(c, name.getMethodName(), "Exiting " + name.getMethodName());
    }

}
