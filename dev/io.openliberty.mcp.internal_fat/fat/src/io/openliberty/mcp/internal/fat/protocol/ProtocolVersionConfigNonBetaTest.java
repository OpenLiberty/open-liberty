/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.protocol;

import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.V_2025_03_26;
import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.V_2025_06_18;
import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.V_2025_11_25;
import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.V_2026_07_28;
import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.assertDeleteRejected;
import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.assertEchoAccepted;
import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.assertEchoRejected;
import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.initializeAndGetProtocolVersion;
import static io.openliberty.mcp.internal.fat.protocol.ProtocolVersionRequests.Kind.GA;
import static io.openliberty.mcp.internal.fat.suite.McpMainServerSuite.serverLifecycle;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.ibm.websphere.simplicity.config.Mcp;

import componenttest.annotation.SkipForRepeat;
import componenttest.custom.junit.runner.FATRunner;
import io.openliberty.mcp.internal.fat.suite.BetaRepeatAction;
import io.openliberty.mcp.internal.fat.suite.McpProtocolRepeatAction;
import io.openliberty.mcp.internal.fat.tool.basicToolApp.BasicTools;

/**
 * Tests that the beta {@code minProtocolVersion} and {@code maxProtocolVersion} attributes are ignored
 * when the runtime is not beta. The server behaves as if the minimum is 2025-03-26 and the maximum is 2025-11-25,
 * so the beta version 2026-07-28 is never accepted. Valid, invalid and {@code latest} values are all ignored,
 * and no configuration error is reported for them.
 * <p>
 * The beta behaviour is tested by {@link ProtocolVersionConfigBetaTest}.
 * <p>
 * This class is skipped in the repeat of {@code McpMainServerSuite} which runs on a beta runtime, where the
 * attributes are honoured.
 */
@RunWith(FATRunner.class)
@SkipForRepeat({ BetaRepeatAction.ID, McpProtocolRepeatAction.ID_2026_07_28 })
public class ProtocolVersionConfigNonBetaTest {

    // Server is managed by McpMainServerSuite — do NOT add @Server or copy the field here.

    /** Configured with a range which would only allow 2025-11-25 if it was not ignored */
    private static final String RESTRICTED_APP = "protocolVersionNonBetaRestricted";
    /** Configured with values which are not valid versions, which would be reported if they were not ignored */
    private static final String INVALID_APP = "protocolVersionNonBetaInvalid";
    /** Configured with latest for both attributes, which would restrict the range to 2025-11-25 (the newest available version) if it was not ignored */
    private static final String LATEST_APP = "protocolVersionNonBetaLatest";

    /** The versions accepted on a non-beta runtime, which are also listed in the rejection message */
    private static final String ALL_VERSIONS = "2025-11-25, 2025-06-18, 2025-03-26";

    @BeforeClass
    public static void setup() throws Exception {
        serverLifecycle.getServer().setMarkToEndOfLog();

        WebArchive restrictedWar = ShrinkWrap.create(WebArchive.class, RESTRICTED_APP + ".war").addPackage(BasicTools.class.getPackage());
        serverLifecycle.deployWithConfiguration(restrictedWar, app -> {
            Mcp mcp = new Mcp();
            mcp.setStateless("true");
            mcp.setMinProtocolVersion("2025-11-25");
            mcp.setMaxProtocolVersion("2025-11-25");
            app.getMcps().add(mcp);
        });

        WebArchive invalidWar = ShrinkWrap.create(WebArchive.class, INVALID_APP + ".war").addPackage(BasicTools.class.getPackage());
        serverLifecycle.deployWithConfiguration(invalidWar, app -> {
            Mcp mcp = new Mcp();
            mcp.setStateless("true");
            mcp.setMinProtocolVersion("not-a-version");
            mcp.setMaxProtocolVersion("2022-02-02");
            app.getMcps().add(mcp);
        });

        WebArchive latestWar = ShrinkWrap.create(WebArchive.class, LATEST_APP + ".war").addPackage(BasicTools.class.getPackage());
        serverLifecycle.deployWithConfiguration(latestWar, app -> {
            Mcp mcp = new Mcp();
            mcp.setStateless("true");
            mcp.setMinProtocolVersion("latest");
            mcp.setMaxProtocolVersion("latest");
            app.getMcps().add(mcp);
        });
    }

    @AfterClass
    public static void teardown() throws Exception {
        serverLifecycle.undeployWithConfiguration(LATEST_APP);
        serverLifecycle.undeployWithConfiguration(INVALID_APP);
        serverLifecycle.undeployWithConfiguration(RESTRICTED_APP);
    }

    @Test
    public void testConfiguredRangeIsIgnored() throws Exception {
        assertEchoAccepted(serverLifecycle.getServer(), RESTRICTED_APP, V_2025_03_26);
        assertEchoAccepted(serverLifecycle.getServer(), RESTRICTED_APP, V_2025_06_18);
        assertEchoAccepted(serverLifecycle.getServer(), RESTRICTED_APP, V_2025_11_25);
        assertEchoAccepted(serverLifecycle.getServer(), RESTRICTED_APP, null);
    }

    @Test
    public void testUnknownVersionStillRejected() throws Exception {
        assertEchoRejected(serverLifecycle.getServer(), RESTRICTED_APP, "2022-02-02", ALL_VERSIONS, GA);
    }

    @Test
    public void testVersionNewerThanDefaultMaximumIsRejected() throws Exception {
        // 2026-07-28 is a beta version, so it is not available when the runtime is not beta.
        // It is also above 2025-11-25, the maximum used when the runtime is not beta.
        assertEchoRejected(serverLifecycle.getServer(), RESTRICTED_APP, V_2026_07_28, ALL_VERSIONS, GA);
    }

    @Test
    public void testDeleteRejectsVersionsOutsideDefaultRange() throws Exception {
        // A DELETE has no body but its MCP-Protocol-Version header is still validated. A version outside the
        // default range is rejected with a 400, and the supported values in the message are the default range
        // rather than the configured 2025-11-25-only range.
        assertDeleteRejected(serverLifecycle.getServer(), RESTRICTED_APP, V_2026_07_28, null, ALL_VERSIONS);
        assertDeleteRejected(serverLifecycle.getServer(), RESTRICTED_APP, "2022-02-02", null, ALL_VERSIONS);
    }

    @Test
    public void testInitializeUsesDefaultMaximum() throws Exception {
        assertEquals(V_2025_11_25, initializeAndGetProtocolVersion(serverLifecycle.getServer(), RESTRICTED_APP, V_2025_11_25));
        assertEquals(V_2025_06_18, initializeAndGetProtocolVersion(serverLifecycle.getServer(), RESTRICTED_APP, V_2025_06_18));
        assertEquals(V_2025_11_25, initializeAndGetProtocolVersion(serverLifecycle.getServer(), RESTRICTED_APP, "2022-02-02"));
        assertEquals(V_2025_11_25, initializeAndGetProtocolVersion(serverLifecycle.getServer(), RESTRICTED_APP, V_2026_07_28));
    }

    @Test
    public void testInvalidValuesAreIgnoredWithoutError() throws Exception {
        assertEchoAccepted(serverLifecycle.getServer(), INVALID_APP, V_2025_03_26);
        assertEchoAccepted(serverLifecycle.getServer(), INVALID_APP, V_2025_11_25);
        assertTrue("Invalid protocol version values should be ignored without an error when the runtime is not beta",
                   serverLifecycle.getServer().findStringsInLogsUsingMark("CWMCM0045E|CWMCM0046E",
                                                                          serverLifecycle.getServer().getDefaultLogFile())
                                  .isEmpty());
    }

    @Test
    public void testLatestIsIgnored() throws Exception {
        // latest is the newest version available, which is 2025-11-25 when the runtime is not beta. If it was honoured
        // the range would be 2025-11-25 only, so 2025-03-26 would be rejected.
        assertEchoAccepted(serverLifecycle.getServer(), LATEST_APP, V_2025_03_26);
        assertEchoAccepted(serverLifecycle.getServer(), LATEST_APP, V_2025_11_25);
        assertEchoAccepted(serverLifecycle.getServer(), LATEST_APP, null);
        assertEchoRejected(serverLifecycle.getServer(), LATEST_APP, V_2026_07_28, ALL_VERSIONS, GA);
        assertEquals(V_2025_11_25, initializeAndGetProtocolVersion(serverLifecycle.getServer(), LATEST_APP, V_2026_07_28));
    }
}
