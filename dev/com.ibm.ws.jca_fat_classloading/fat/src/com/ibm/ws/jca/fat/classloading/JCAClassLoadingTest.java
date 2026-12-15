/*******************************************************************************
 * Copyright (c) 2014, 2023 IBM Corporation and others.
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
package com.ibm.ws.jca.fat.classloading;

import static componenttest.custom.junit.runner.Mode.TestMode.FULL;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.EnterpriseArchive;
import org.jboss.shrinkwrap.api.spec.JavaArchive;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.ibm.websphere.simplicity.ShrinkHelper;

import componenttest.annotation.ExpectedFFDC;
import componenttest.annotation.Server;
import componenttest.custom.junit.runner.FATRunner;
import componenttest.custom.junit.runner.Mode;
import componenttest.custom.junit.runner.RepeatTestFilter;
import componenttest.topology.impl.LibertyServer;
import componenttest.topology.utils.FATServletClient;

@RunWith(FATRunner.class)
public class JCAClassLoadingTest extends FATServletClient {

    @Server("com.ibm.ws.jca.fat.classloading")
    public static LibertyServer server;

    private static final String WAR_NAME = "fvtweb";
    private static final String APP_NAME = "ClassLoadingApp";
    private static final String RAR_NAME = "fvtra";

    private void runTest() throws Exception {
        String test = testName.getMethodName();
        if (test.endsWith(RepeatTestFilter.getRepeatActionsAsString())) {
            test = test.replace(RepeatTestFilter.getRepeatActionsAsString(), "");
        }
        runTest(server, WAR_NAME, test);
    }

    private void restartWithNewConfig(boolean validateAppStarted) throws Exception {
        if (server.isStarted())
            server.stopServer();

        server.setServerConfigurationFile(getTestMethodSimpleName() + "_server.xml");
        if (validateAppStarted) {
            server.addInstalledAppForValidation(APP_NAME);
        } else {
            server.removeInstalledAppForValidation(APP_NAME);
        }
        server.startServer(testName.getMethodName() + ".log");
    }

    @BeforeClass
    public static void setUp() throws Exception {
        JavaArchive testlib = ShrinkWrap //
                        .create(JavaArchive.class, "testlib.jar") //
                        .addPackage("com.ibm.ws.jca.fat.classloading.sharedlib");

        ShrinkHelper.exportToServer(server, "libraries", testlib);

        WebArchive war = ShrinkHelper.buildDefaultApp(WAR_NAME, "web");
        EnterpriseArchive ear = ShrinkWrap.create(EnterpriseArchive.class, APP_NAME + ".ear")
                        .addAsModule(war);
        ShrinkHelper.addDirectory(ear, "test-applications/ClassLoadingApp/resources/");
        ShrinkHelper.exportAppToServer(server, ear);

        ShrinkHelper.defaultRar(server, RAR_NAME, "ra");
    }

    @After
    public void tearDownPerTest() throws Exception {
        if (server.isStarted())
            server.stopServer();
    }

    @AfterClass
    public static void tearDown() throws Exception {
        if (server.isStarted())
            server.stopServer();
    }

    @Test
    public void testLoadResourceAdapterClassFromSingleApp() throws Exception {
        restartWithNewConfig(true);
        runTest();
    }

    @Test
    public void testResourceAdapterClassesAccessibleToSharedLibrary() throws Exception {
        restartWithNewConfig(true);
        runTest(server, WAR_NAME, "testSharedLibraryClassesAccessibleToApplication");
        runTest(server, WAR_NAME, "testResourceAdapterClassesAccessibleToSharedLibrary");
    }

    @Test
    @Mode(FULL)
    public void testApiTypeVisibilityNone() throws Exception {
        restartWithNewConfig(true);
        runTest();
    }

    @Test
    @Mode(FULL)
    public void testApiTypeVisibilityAll() throws Exception {
        restartWithNewConfig(true);
        runTest();
    }

    // This test passes because the resource adapter's class loader gateway is set to an invalid
    // apiTypeVisibility value, which the class loading service accepts and causes the loader to
    // lacks access to "spec" classes.  There is no error message for an invalid apiTypeVisbility
    // value.
    @ExpectedFFDC({ "java.lang.NoClassDefFoundError" })
    @Test
    @Mode(FULL)
    public void testApiTypeVisibilityInvalid() throws Exception {
        restartWithNewConfig(false);

        String msg = server
                        .waitForStringInLogUsingMark("J2CA7002E: An exception occurred while installing the resource adapter ATVInvalid_RA. The exception message is: java.lang.NoClassDefFoundError: jakarta.resource.spi.ResourceAdapter");
        assertNotNull("Resource adapter lacks [spec] class loading api type visibility", msg);

        // put the app back on the server when we are done
        server.stopServer("J2CA7002E");
        ShrinkHelper.defaultApp(server, APP_NAME, "web");
    }

    @Test
    @Mode(FULL)
    public void testApiTypeVisibilityMatch() throws Exception {
        restartWithNewConfig(true);
        runTest();
    }

    @Test
    @Mode(FULL)
    public void testInvalidClassProviderRef() throws Exception {
        restartWithNewConfig(true);

        String msg = server
                        .waitForStringInLogUsingMark("CWWKG0033W: The value \\[invalidRef\\] specified for the reference attribute \\[classProviderRef\\] was not found in the configuration");
        assertNotNull("Expected to see message 'CWWKG0033W' in logs but did not find it when using an invalid classProviderRef.", msg);

        // Manually do the stop here so we don't ignore this exception for all tests in the @After stop
        server.stopServer("CWWKG0033W");
    }

    /**
     * A classProviderRef to a resource adapter cannot be resolved when no connector feature is enabled, because the
     * resource adapter metatype is not registered. The application class loader must warn about the ignored class
     * provider (CWWKL0034W), not report a missing shared library (CWWKL0005E).
     */
    @Test
    @Mode(FULL)
    public void testClassProviderRefWithoutConnectorFeature() throws Exception {
        restartWithNewConfig(false);

        String msg = server.waitForStringInLogUsingMark("CWWKL0034W: .*DummyRA");
        assertNotNull("Expected to see message 'CWWKL0034W' in logs but did not find it when the classProviderRef cannot be resolved because no connector feature is enabled.", msg);
        assertTrue("CWWKL0005E is about shared libraries and must not be reported for a class provider.",
                   server.findStringsInLogs("CWWKL0005E").isEmpty());

        // Manually do the stop here so we don't ignore this warning for all tests in the @After stop
        server.stopServer("CWWKL0034W");
    }

    @Test
    @Mode(FULL)
    public void testApiTypeVisibilityMismatch() throws Exception {
        restartWithNewConfig(false);

        String msg = server.waitForStringInLogUsingMark("CWWKL0033W");
        assertNotNull("Expected to see error message 'CWWKL0033W' when applicaiton and resource adapter apiTypeVisibility do not match.", msg);

        // put the app back on the server when we are done
        server.stopServer("CWWKL0033W");
        ShrinkHelper.defaultApp(server, APP_NAME, "web");
    }

    @Test
    @Mode(FULL)
    public void testClassSpaceRestriction() throws Exception {
        restartWithNewConfig(true);
        runTest();
    }
}
