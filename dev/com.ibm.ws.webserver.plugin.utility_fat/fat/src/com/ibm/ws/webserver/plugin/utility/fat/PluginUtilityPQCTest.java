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
package com.ibm.ws.webserver.plugin.utility.fat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import java.io.File;
import java.util.List;

import javax.xml.parsers.DocumentBuilderFactory;

import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.w3c.dom.Element;

import com.ibm.websphere.simplicity.ProgramOutput;
import com.ibm.websphere.simplicity.log.Log;

import componenttest.custom.junit.runner.FATRunner;
import componenttest.custom.junit.runner.Mode;
import componenttest.custom.junit.runner.Mode.TestMode;
import componenttest.topology.impl.LibertyServer;
import componenttest.topology.impl.LibertyServerFactory;

/**
 * DT509529: Tests the useTLS13, pqcEnable, fipsEnable and fipsPreferred attributes of the pluginConfiguration element.
 *
 * Each test switches to its own server configuration from publish/files/pqc, generates plugin-cfg.xml
 * with the pluginUtility command, and checks the Config element and the messages log.
 */
@RunWith(FATRunner.class)
public class PluginUtilityPQCTest {

    private static final Class<?> c = PluginUtilityPQCTest.class;

    static LibertyServer pqcServer = LibertyServerFactory.getLibertyServer("pqcServer");

    private static final String TARGET_FILE_NAME = "pqc-plugin-cfg.xml";

    /* Warnings that these tests produce on purpose */
    private static final String TLS13_WARNING = "SRVE9105W";
    private static final String FIPS_WARNING = "SRVE9106W";

    @BeforeClass
    public static void setUp() throws Exception {
        pqcServer.startServer();

        /* Pause for the smarter planet message */
        assertNotNull("The smarter planet message did not get printed",
                      pqcServer.waitForStringInLog("CWWKF0011I"));
    }

    @AfterClass
    public static void tearDown() throws Exception {
        if (pqcServer.isStarted()) {
            pqcServer.stopServer(TLS13_WARNING, FIPS_WARNING);
        }
    }

    /*
     * Test that all three attributes are written to the Config element when they are set
     */
    @Mode(TestMode.LITE)
    @Test
    public void testPQCAttributesWritten() throws Exception {
        final String methodName = "testPQCAttributesWritten";
        Log.entering(c, methodName);

        Element config = generateWithConfiguration("pqc/server-pqc-set.xml", methodName);

        assertEquals("true", config.getAttribute("UseTLS13"));
        assertEquals("false", config.getAttribute("PQCEnable"));
        assertEquals("true", config.getAttribute("FIPSPreferred"));
        assertTrue("SRVE9105W should not be logged", findInLogUsingMark(TLS13_WARNING).isEmpty());
        assertTrue("SRVE9106W should not be logged", findInLogUsingMark(FIPS_WARNING).isEmpty());

        Log.exiting(c, methodName);
    }

    /*
     * Test that no attribute is written when none is set, so the web server plug-in default applies
     */
    @Mode(TestMode.FULL)
    @Test
    public void testPQCAttributesNotSet() throws Exception {
        final String methodName = "testPQCAttributesNotSet";
        Log.entering(c, methodName);

        Element config = generateWithConfiguration("pqc/server-pqc-not-set.xml", methodName);

        assertFalse("UseTLS13 should not be written when not set", config.hasAttribute("UseTLS13"));
        assertFalse("PQCEnable should not be written when not set", config.hasAttribute("PQCEnable"));
        assertFalse("FIPSPreferred should not be written when not set", config.hasAttribute("FIPSPreferred"));

        Log.exiting(c, methodName);
    }

    /*
     * Test that SRVE9105W is logged when TLS 1.3 is turned off and pqcEnable is not set
     */
    @Mode(TestMode.FULL)
    @Test
    public void testWarningPQCRequiresTLS13() throws Exception {
        final String methodName = "testWarningPQCRequiresTLS13";
        Log.entering(c, methodName);

        Element config = generateWithConfiguration("pqc/server-pqc-tls13-off.xml", methodName);

        assertEquals("false", config.getAttribute("UseTLS13"));
        assertFalse("PQCEnable should not be written when not set", config.hasAttribute("PQCEnable"));
        assertFalse("SRVE9105W should be logged", findInLogUsingMark(TLS13_WARNING).isEmpty());

        Log.exiting(c, methodName);
    }

    /*
     * Test that SRVE9106W is logged when FIPSEnable and pqcEnable are true and fipsPreferred is not set
     */
    @Mode(TestMode.FULL)
    @Test
    public void testWarningFIPSWithoutFIPSPreferred() throws Exception {
        final String methodName = "testWarningFIPSWithoutFIPSPreferred";
        Log.entering(c, methodName);

        Element config = generateWithConfiguration("pqc/server-pqc-fips.xml", methodName);

        assertEquals("true", config.getAttribute("FIPSEnable"));
        assertEquals("true", config.getAttribute("PQCEnable"));
        assertFalse("FIPSPreferred should not be written when not set", config.hasAttribute("FIPSPreferred"));
        assertFalse("SRVE9106W should be logged", findInLogUsingMark(FIPS_WARNING).isEmpty());

        Log.exiting(c, methodName);
    }

    /*
     * Test that the fipsEnable attribute overrides FIPSEnable from extraConfigProperties, and that
     * no SRVE9106W is logged when fipsPreferred is true
     */
    @Mode(TestMode.FULL)
    @Test
    public void testFIPSEnableAttribute() throws Exception {
        final String methodName = "testFIPSEnableAttribute";
        Log.entering(c, methodName);

        Element config = generateWithConfiguration("pqc/server-pqc-fips-attribute.xml", methodName);

        assertEquals("true", config.getAttribute("FIPSEnable"));
        assertEquals("true", config.getAttribute("PQCEnable"));
        assertEquals("true", config.getAttribute("FIPSPreferred"));
        assertTrue("SRVE9106W should not be logged", findInLogUsingMark(FIPS_WARNING).isEmpty());

        Log.exiting(c, methodName);
    }

    /*
     * Switches the server to the given configuration, generates plugin-cfg.xml with the pluginUtility
     * command, and returns its Config element. The log mark is set before the configuration change, so
     * findInLogUsingMark sees the messages from this test only.
     */
    private Element generateWithConfiguration(String configFile, String methodName) throws Exception {
        pqcServer.setMarkToEndOfLog();
        pqcServer.setServerConfigurationFile(configFile);
        /* CWWKG0017I: configuration updated, CWWKG0018I: configuration not changed */
        assertNotNull("The server configuration was not processed for " + configFile,
                      pqcServer.waitForStringInLogUsingMark("CWWKG0017I|CWWKG0018I"));

        File targetFile = new File(pqcServer.getServerRoot() + "/" + TARGET_FILE_NAME);
        if (targetFile.exists()) {
            targetFile.delete();
        }

        String pluginUtilityCommand = pqcServer.getInstallRoot() + "/bin/pluginUtility";
        String[] args = { "generate", "--server=" + pqcServer.getServerName(), "--targetPath=" + targetFile.getAbsolutePath() };
        ProgramOutput po = pqcServer.getMachine().execute(pluginUtilityCommand, args);
        Log.info(c, methodName, "pluginUtility output : \n" + po.getStdout());

        assertTrue("plugin-cfg.xml not created : " + targetFile.getAbsolutePath(), targetFile.exists());
        assertTrue("plugin-cfg.xml is empty : " + targetFile.getAbsolutePath(), targetFile.length() > 0);
        return DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(targetFile).getDocumentElement();
    }

    /*
     * Returns the lines of messages.log after the last mark that match the given message ID
     */
    private List<String> findInLogUsingMark(String messageId) throws Exception {
        return pqcServer.findStringsInLogsUsingMark(messageId, pqcServer.getDefaultLogFile());
    }
}
