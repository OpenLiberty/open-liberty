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

import static io.openliberty.mcp.internal.fat.suite.McpMainServerSuite.serverLifecycle;
import static io.openliberty.mcp.internal.fat.utils.ToolsListResponseMatcher.toolsList;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;

import java.util.Map;

import org.jboss.shrinkwrap.api.ShrinkWrap;
import org.jboss.shrinkwrap.api.spec.WebArchive;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;

import com.ibm.websphere.simplicity.config.Mcp;

import componenttest.annotation.SkipForRepeat;
import componenttest.custom.junit.runner.FATRunner;
import io.openliberty.mcp.internal.fat.suite.BetaRepeatAction;
import io.openliberty.mcp.internal.fat.suite.McpMainServerSuite;
import io.openliberty.mcp.internal.fat.tool.basicToolApp.BasicTools;
import io.openliberty.mcp.internal.fat.tool.enableEndpointNoToolsApp.NoToolsBean;
import io.openliberty.mcp.internal.fat.tool.securityApps.AdminsRoleTools;
import io.openliberty.mcp.internal.fat.utils.JsonRpcResponse;
import io.openliberty.mcp.internal.fat.utils.McpClient;
import io.openliberty.mcp.internal.fat.utils.McpRequest;
import io.openliberty.mcp.internal.fat.utils.McpTestVersion;

/**
 * Tests the {@code resultType} and the caching hints {@code ttlMs} and {@code cacheScope} of a {@code tools/list}
 * result, which were added in protocol version 2026-07-28. The result type is {@code complete}.
 * <ul>
 * <li>{@code cacheScope} is {@code public} when no tool needs authentication, so every client sees the same
 * tools, and {@code private} when any tool has {@code @RolesAllowed}</li>
 * <li>{@code ttlMs} is the {@code toolListTtl} attribute of {@code <mcp>}, 0 by default</li>
 * <li>earlier protocol versions do not get any of them</li>
 * </ul>
 * <p>
 * 2026-07-28 is a beta protocol version, so the tests which use it are skipped in the repeat of
 * {@link McpMainServerSuite} which runs on a normal runtime (see {@link BetaRepeatAction}).
 */
@RunWith(FATRunner.class)
public class ToolListCachingTest {

    // Server is managed by McpMainServerSuite — do NOT add @Server or copy the field here.

    /** Tools which need no authentication, with the default time to live. More than a page of them. */
    private static final String PUBLIC_APP = "toolListCachingPublic";
    /** Tools of which some have {@code @RolesAllowed}, with the default time to live */
    private static final String PRIVATE_APP = "toolListCachingPrivate";
    /** Tools which need no authentication, with {@code toolListTtl="90s"} */
    private static final String TTL_APP = "toolListCachingTtl";
    /** No tools, with {@code toolListTtl="5s"} */
    private static final String EMPTY_APP = "toolListCachingEmpty";

    private static final Map<String, Object> META_2026_07_28 = Map.of("io.modelcontextprotocol/protocolVersion", "2026-07-28",
                                                                      "io.modelcontextprotocol/clientCapabilities", Map.of());

    @Rule
    public McpClient publicClient = McpClient.builder(serverLifecycle.getServer(), "/" + PUBLIC_APP).build();

    @Rule
    public McpClient privateClient = McpClient.builder(serverLifecycle.getServer(), "/" + PRIVATE_APP).build();

    @Rule
    public McpClient ttlClient = McpClient.builder(serverLifecycle.getServer(), "/" + TTL_APP).build();

    @Rule
    public McpClient emptyClient = McpClient.builder(serverLifecycle.getServer(), "/" + EMPTY_APP).build();

    @BeforeClass
    public static void setup() throws Exception {
        serverLifecycle.getServer().setMarkToEndOfLog();

        serverLifecycle.deployDropinApp(basicToolsWar(PUBLIC_APP));
        serverLifecycle.deployDropinApp(ShrinkWrap.create(WebArchive.class, PRIVATE_APP + ".war").addClass(AdminsRoleTools.class));

        serverLifecycle.deployWithConfiguration(basicToolsWar(TTL_APP), app -> app.getMcps().add(mcp("90s", null)));

        // With no tools the endpoint is only opened if it is enabled explicitly
        WebArchive emptyWar = ShrinkWrap.create(WebArchive.class, EMPTY_APP + ".war").addPackage(NoToolsBean.class.getPackage());
        serverLifecycle.deployWithConfiguration(emptyWar, app -> app.getMcps().add(mcp("5s", "true")));
    }

    @AfterClass
    public static void teardown() throws Exception {
        serverLifecycle.undeployWithConfiguration(EMPTY_APP);
        serverLifecycle.undeployWithConfiguration(TTL_APP);
        serverLifecycle.undeployDropinApp(PRIVATE_APP);
        serverLifecycle.undeployDropinApp(PUBLIC_APP);
    }

    private static WebArchive basicToolsWar(String name) {
        return ShrinkWrap.create(WebArchive.class, name + ".war").addPackage(BasicTools.class.getPackage());
    }

    private static Mcp mcp(String toolListTtl, String enableEndpoint) {
        Mcp mcp = new Mcp();
        mcp.setToolListTtl(toolListTtl);
        mcp.setEnableEndpoint(enableEndpoint);
        return mcp;
    }

    /** Sends a {@code tools/list} request as a 2026-07-28 client does, with the protocol version in the {@code _meta} */
    private static JsonRpcResponse listToolsV20260728(McpClient client, JSONObject params) throws Exception {
        McpRequest request = client.request("tools/list", params).setMeta(META_2026_07_28);
        return client.callMCPRaw(request).protocolVersion("2026-07-28").run(JsonRpcResponse.class);
    }

    private static JsonRpcResponse listToolsV20251125(McpClient client) throws Exception {
        return client.callMCPRaw(client.request("tools/list", null))
                     .protocolVersion(McpTestVersion.VERSION_DEFAULT)
                     .run(JsonRpcResponse.class);
    }

    /** Asserts that the result has no result type or caching hints, which is what every version before 2026-07-28 gets */
    private static void assertNoCachingHints(JsonRpcResponse response) {
        assertThat(response, toolsList());
        assertFalse("resultType must not be sent before 2026-07-28: " + response, response.getResult().has("resultType"));
        assertFalse("ttlMs must not be sent before 2026-07-28: " + response, response.getResult().has("ttlMs"));
        assertFalse("cacheScope must not be sent before 2026-07-28: " + response, response.getResult().has("cacheScope"));
    }

    /**
     * No tool needs authentication, so every client sees the same tools and the result is public. The time to
     * live is 0 because it is not configured.
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testPublicScopeAndDefaultTtl() throws Exception {
        assertThat(listToolsV20260728(publicClient, null), toolsList().withCaching(0, "public"));
    }

    /**
     * A tool with {@code @RolesAllowed} is listed only to callers who have its role, so the list depends on who
     * is asking and the result is private.
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testPrivateScopeWhenAnyToolRequiresRole() throws Exception {
        assertThat(listToolsV20260728(privateClient, null), toolsList().withCaching(0, "private"));
    }

    /**
     * {@code toolListTtl} is returned in milliseconds as {@code ttlMs}.
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testConfiguredTtl() throws Exception {
        assertThat(listToolsV20260728(ttlClient, null), toolsList().withCaching(90_000, "public"));
    }

    /**
     * A server with no tools has nothing which could differ between clients, so its empty list is public, and it
     * still has the configured time to live.
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testEmptyListIsPublicWithConfiguredTtl() throws Exception {
        JsonRpcResponse response = listToolsV20260728(emptyClient, null);
        assertThat(response, toolsList().withTools(new JSONArray()).withCaching(5_000, "public"));
    }

    /**
     * Every page of a list carries the hints, and they are the same on each page. The application has more tools
     * than fit on one page.
     */
    @Test
    @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)
    public void testEveryPageHasTheSameHints() throws Exception {
        JsonRpcResponse firstPage = listToolsV20260728(ttlClient, null);
        assertThat(firstPage, toolsList().withCaching(90_000, "public"));

        String cursor = firstPage.getResult().optString("nextCursor", null);
        assertNotNull("Expected more than one page of tools: " + firstPage, cursor);

        JsonRpcResponse secondPage = listToolsV20260728(ttlClient, new JSONObject().put("cursor", cursor));
        assertThat(secondPage, toolsList().withCaching(90_000, "public"));
    }

    /**
     * The caching hints do not exist before 2026-07-28, so a client using an earlier version gets neither, however
     * the tools and the time to live are configured. This also checks the existing behaviour on a normal runtime.
     */
    @Test
    public void testNoCachingHintsBefore20260728() throws Exception {
        assertNoCachingHints(listToolsV20251125(publicClient));
        assertNoCachingHints(listToolsV20251125(privateClient));
        assertNoCachingHints(listToolsV20251125(ttlClient));
        assertNoCachingHints(listToolsV20251125(emptyClient));
    }
}