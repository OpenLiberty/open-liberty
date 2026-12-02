/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.fat.suite;

import org.junit.ClassRule;
import org.junit.rules.RuleChain;
import org.junit.runner.RunWith;
import org.junit.runners.Suite;
import org.junit.runners.Suite.SuiteClasses;

import componenttest.rules.repeater.RepeatTests;
import io.openliberty.mcp.internal.fat.introspector.IntrospectorMultiAppTest;
import io.openliberty.mcp.internal.fat.isolation.MultiAppIsolationTest;
import io.openliberty.mcp.internal.fat.lifecycle.tests.BeanLifecycleTest;
import io.openliberty.mcp.internal.fat.lifecycle.tests.LifecycleTest;
import io.openliberty.mcp.internal.fat.protocol.HttpTest;
import io.openliberty.mcp.internal.fat.protocol.ProtocolVersionBetaTest;
import io.openliberty.mcp.internal.fat.protocol.ProtocolVersionConfigNonBetaTest;
import io.openliberty.mcp.internal.fat.protocol.ProtocolVersionHeaderValidationBetaTest;
import io.openliberty.mcp.internal.fat.protocol.ProtocolVersionSchemaTest;
import io.openliberty.mcp.internal.fat.protocol.ProtocolVersionTest;
import io.openliberty.mcp.internal.fat.statelessMode.StatefulModeTest;
import io.openliberty.mcp.internal.fat.tool.CancellationTest;
import io.openliberty.mcp.internal.fat.tool.DefaultValueTest;
import io.openliberty.mcp.internal.fat.tool.EnableEndpointConfigTest;
import io.openliberty.mcp.internal.fat.tool.EncoderTest;
import io.openliberty.mcp.internal.fat.tool.ExceptionLoggingTest;
import io.openliberty.mcp.internal.fat.tool.GenericToolTest;
import io.openliberty.mcp.internal.fat.tool.InactiveCdiTest;
import io.openliberty.mcp.internal.fat.tool.McpUrlPathTest;
import io.openliberty.mcp.internal.fat.tool.MultiModuleToolTestToolManager;
import io.openliberty.mcp.internal.fat.tool.NonRequiredArgsToolsTest;
import io.openliberty.mcp.internal.fat.tool.ToolCallEventTraceTest;
import io.openliberty.mcp.internal.fat.tool.ToolErrorHandlingTest;
import io.openliberty.mcp.internal.fat.tool.ToolManagerTest;
import io.openliberty.mcp.internal.fat.tool.UnsupportedAnnotationWarningTest;

/**
 * Suite that owns the lifecycle of the {@code mcp-server} Liberty server.
 * The server is started once before all tests in this suite and stopped once
 * after all tests complete.
 *
 * <p>Test classes in this suite must NOT use {@code @Server} injection — doing
 * so would cause FATRunner to stop the shared server after each test class via
 * {@code tidyAllKnownServers}. Instead, each test class references
 * {@link McpMainServerSuite#serverLifecycle} directly.
 *
 * <p>Each test class deploys its WAR in {@code @BeforeClass} via
 * {@link ServerLifecycleRule#deployDropinApp} and undeploys it in
 * {@code @AfterClass} via {@link ServerLifecycleRule#undeployDropinApp}.
 * The suite does NOT pre-deploy any applications.
 *
 * <p>Note: {@link io.openliberty.mcp.internal.fat.tool.ToolTest} is intentionally
 * excluded because its LITE-mode {@code @ClassRule} repeat requires a server restart
 * between repeat runs. It runs as a standalone flat entry in {@code FATSuite} after
 * this suite completes.
 *
 * <p>The whole suite is run three times:
 * <ol>
 * <li>on a normal runtime, with protocol version 2025-11-25,</li>
 * <li>on a beta runtime ({@code -Dcom.ibm.ws.beta.edition=true}, see {@link BetaRepeatAction}), with protocol
 * version 2025-11-25, and</li>
 * <li>on a beta runtime, with protocol version 2026-07-28 (see {@link Mcp2026RepeatAction}).</li>
 * </ol>
 * The server is started once per repeat, so test classes still must not restart it. A test class which only
 * makes sense in some of the repeats can be annotated with {@code @SkipForRepeat}:
 * <ul>
 * <li>{@link BetaRepeatAction#ID} and {@link Mcp2026RepeatAction#ID}: run only on a normal runtime</li>
 * <li>{@code SkipForRepeat.NO_MODIFICATION}: run only on a beta runtime</li>
 * <li>{@link Mcp2026RepeatAction#ID}: do not run with protocol version 2026-07-28</li>
 * <li>{@code SkipForRepeat.NO_MODIFICATION} and {@link BetaRepeatAction#ID}: run only with protocol version
 * 2026-07-28</li>
 * </ul>
 * {@code @SkipForRepeat} matches whole ids, so skipping {@link BetaRepeatAction#ID} does not skip
 * {@link Mcp2026RepeatAction#ID}.
 *
 * <p>{@link io.openliberty.mcp.internal.fat.utils.McpClient} uses the protocol version of the current repeat
 * automatically, so tests which use it run unchanged with every version.
 *
 * <p>{@link io.openliberty.mcp.internal.fat.tool.DeploymentProblemTest} and
 * {@link io.openliberty.mcp.internal.fat.tool.NoParamNameTest} are also excluded.
 * They deploy apps that are meant to fail and need many error codes to be allowed,
 * and {@code addIgnoredErrors} would apply those to every other test on the shared
 * server. Their log assertions also do not use a log mark, so on a shared server they
 * could match entries from earlier tests. They run as standalone flat entries in
 * {@code FATSuite} on their own server start.
 */
@RunWith(Suite.class)
@SuiteClasses({
                BeanLifecycleTest.class,
                CancellationTest.class,
                DefaultValueTest.class,
                EnableEndpointConfigTest.class,
                EncoderTest.class,
                ExceptionLoggingTest.class,
                GenericToolTest.class,
                HttpTest.class,
                InactiveCdiTest.class,
                IntrospectorMultiAppTest.class,
                LifecycleTest.class,
                McpUrlPathTest.class,
                MultiAppIsolationTest.class,
                MultiModuleToolTestToolManager.class,
                NonRequiredArgsToolsTest.class,
                ProtocolVersionBetaTest.class,
                ProtocolVersionConfigNonBetaTest.class,
                ProtocolVersionHeaderValidationBetaTest.class,
                ProtocolVersionTest.class,
                ProtocolVersionSchemaTest.class,
                StatefulModeTest.class,
                ToolCallEventTraceTest.class,
                ToolErrorHandlingTest.class,
                ToolManagerTest.class,
                UnsupportedAnnotationWarningTest.class
})
public class McpMainServerSuite {

    private static final String SERVER_NAME = "mcp-server";

    /**
     * Suite that owns the lifecycle of the {@code mcp-server} Liberty server.
     * The server is started and stopped once per repeat iteration.
     *
     * Tests run on both non-beta and beta runtimes.
     */
    public static ServerLifecycleRule serverLifecycle = new ServerLifecycleRule(SERVER_NAME);

    /**
     * The repeat must be the outer rule so that it is active when {@link #serverLifecycle} starts the server.
     */
    @ClassRule
    public static RuleChain rules = RuleChain.outerRule(RepeatTests.withoutModification()
                                                                   .andWith(new BetaRepeatAction())
                                                                   .andWith(new Mcp2026RepeatAction()))
                                             .around(serverLifecycle);

}
