/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 *
 * SPDX-License-Identifier: EPL-2.0
 *******************************************************************************/
package io.openliberty.mcp.internal.test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.Arrays;
import java.util.NoSuchElementException;

import org.junit.Rule;
import org.junit.Test;

import io.openliberty.mcp.internal.McpProtocolVersion;
import io.openliberty.mcp.internal.testutils.BetaPropertyRule;

public class McpProtocolVersionTest {

    @Rule
    public BetaPropertyRule betaProperty = new BetaPropertyRule();

    @Test(expected = NoSuchElementException.class)
    public void testParseV2026_07_28RejectedOnNonBeta() {
        betaProperty.set(false);
        McpProtocolVersion.parse("2026-07-28");
    }

    @Test
    public void testParseV20260728AcceptedOnBeta() {
        betaProperty.set(true);
        assertEquals(McpProtocolVersion.V_2026_07_28, McpProtocolVersion.parse("2026-07-28"));
    }

    /**
     * Every declared version can be parsed from its version string on a beta runtime. This covers versions
     * which are added later without a change to the FAT.
     */
    @Test
    public void testParseRoundTripsEveryVersionOnBeta() {
        betaProperty.set(true);
        for (McpProtocolVersion version : McpProtocolVersion.values()) {
            assertEquals(version, McpProtocolVersion.parse(version.getVersion()));
        }
    }

    /**
     * A value which is not a known protocol version is not valid.
     */
    @Test(expected = NoSuchElementException.class)
    public void testParseUnknownVersionRejected() {
        betaProperty.set(true);
        McpProtocolVersion.parse("1999-01-01");
    }

    /**
     * Only 2026-07-28 cancels a request by the client closing its response stream. Earlier versions use
     * {@code notifications/cancelled}.
     */
    @Test
    public void testCancelledByStreamCloseOnlyFromV20260728() {
        assertTrue(McpProtocolVersion.V_2026_07_28.cancelledByStreamClose());
        assertFalse(McpProtocolVersion.V_2025_11_25.cancelledByStreamClose());
        assertFalse(McpProtocolVersion.V_2025_06_18.cancelledByStreamClose());
        assertFalse(McpProtocolVersion.V_2025_03_26.cancelledByStreamClose());
    }

    @Test
    public void testParseVersionsEarlierThanV2026_07_28OnNonBeta() {
        betaProperty.set(false);
        assertEquals(McpProtocolVersion.V_2025_11_25, McpProtocolVersion.parse("2025-11-25"));
        assertEquals(McpProtocolVersion.V_2025_06_18, McpProtocolVersion.parse("2025-06-18"));
        assertEquals(McpProtocolVersion.V_2025_03_26, McpProtocolVersion.parse("2025-03-26"));
    }

    @Test
    public void testAvailableValuesExcludesV2026_07_28OnNonBeta() {
        betaProperty.set(false);
        assertFalse(Arrays.asList(McpProtocolVersion.availableValues()).contains(McpProtocolVersion.V_2026_07_28));
        assertEquals(3, McpProtocolVersion.availableValues().length);
    }

    @Test
    public void testAvailableValuesIncludesV2026_07_28OnBeta() {
        betaProperty.set(true);
        assertTrue(Arrays.asList(McpProtocolVersion.availableValues()).contains(McpProtocolVersion.V_2026_07_28));
        assertEquals(McpProtocolVersion.values().length, McpProtocolVersion.availableValues().length);
    }

    @Test
    public void testIsAvailable() {
        betaProperty.set(false);
        assertFalse(McpProtocolVersion.V_2026_07_28.isAvailable());
        assertTrue(McpProtocolVersion.V_2025_11_25.isAvailable());

        betaProperty.set(true);
        assertTrue(McpProtocolVersion.V_2026_07_28.isAvailable());
        assertTrue(McpProtocolVersion.V_2025_11_25.isAvailable());
    }

    @Test(expected = NoSuchElementException.class)
    public void testAdapterRejectsV2026_07_28OnNonBeta() throws Exception {
        betaProperty.set(false);
        new McpProtocolVersion.McpProtocolVersionAdapter().adaptFromJson("2026-07-28");
    }

    @Test
    public void testAdapterRoundTripsV2026_07_28OnBeta() throws Exception {
        betaProperty.set(true);
        McpProtocolVersion.McpProtocolVersionAdapter adapter = new McpProtocolVersion.McpProtocolVersionAdapter();
        assertEquals(McpProtocolVersion.V_2026_07_28, adapter.adaptFromJson("2026-07-28"));
        assertEquals("2026-07-28", adapter.adaptToJson(McpProtocolVersion.V_2026_07_28));
    }

    /**
     * The versions must be declared newest first, because callers use the declaration order to compare
     * versions (by ordinal) and to pick the newest available version (the first entry of
     * {@link McpProtocolVersion#availableValues()}). This checks the declaration order against the release
     * dates, so a version added in the wrong place fails here.
     */
    @Test
    public void testVersionsAreDeclaredNewestFirst() {
        McpProtocolVersion[] all = McpProtocolVersion.values();
        for (int i = 0; i < all.length - 1; i++) {
            assertTrue(all[i].getVersion() + " should be newer than " + all[i + 1].getVersion(),
                       all[i].getVersion().compareTo(all[i + 1].getVersion()) > 0);
        }
    }

    /**
     * On a beta runtime every version is available, so {@link McpProtocolVersion#latest()} is the newest
     * declared version.
     */
    @Test
    public void testLatestOnBeta() {
        betaProperty.set(true);
        assertEquals(McpProtocolVersion.values()[0], McpProtocolVersion.latest());
    }

    /**
     * On a non-beta runtime {@link McpProtocolVersion#latest()} is the newest version which is available,
     * so it is never 2026-07-28.
     */
    @Test
    public void testLatestOnNonBeta() {
        betaProperty.set(false);
        assertEquals(McpProtocolVersion.V_2025_11_25, McpProtocolVersion.latest());
        assertTrue(McpProtocolVersion.latest().isAvailable());
    }

    @Test
    public void testIsAtLeast() {
        assertTrue(McpProtocolVersion.V_2026_07_28.isAtLeast(McpProtocolVersion.V_2026_07_28));
        assertTrue(McpProtocolVersion.V_2026_07_28.isAtLeast(McpProtocolVersion.V_2025_03_26));
        assertTrue(McpProtocolVersion.V_2025_11_25.isAtLeast(McpProtocolVersion.V_2025_11_25));
        assertTrue(McpProtocolVersion.V_2025_11_25.isAtLeast(McpProtocolVersion.V_2025_06_18));
        assertFalse(McpProtocolVersion.V_2025_11_25.isAtLeast(McpProtocolVersion.V_2026_07_28));
        assertFalse(McpProtocolVersion.V_2025_03_26.isAtLeast(McpProtocolVersion.V_2025_06_18));
    }

    @Test
    public void testIsAtMost() {
        assertTrue(McpProtocolVersion.V_2025_03_26.isAtMost(McpProtocolVersion.V_2025_03_26));
        assertTrue(McpProtocolVersion.V_2025_03_26.isAtMost(McpProtocolVersion.V_2026_07_28));
        assertTrue(McpProtocolVersion.V_2025_11_25.isAtMost(McpProtocolVersion.V_2025_11_25));
        assertTrue(McpProtocolVersion.V_2025_06_18.isAtMost(McpProtocolVersion.V_2025_11_25));
        assertFalse(McpProtocolVersion.V_2025_06_18.isAtMost(McpProtocolVersion.V_2025_03_26));
        assertFalse(McpProtocolVersion.V_2026_07_28.isAtMost(McpProtocolVersion.V_2025_11_25));
    }

    @Test
    public void testSupportsRequestLevelClientInfo() {
        assertTrue(McpProtocolVersion.V_2026_07_28.supportsRequestLevelClientInfo());
        assertFalse(McpProtocolVersion.V_2025_11_25.supportsRequestLevelClientInfo());
        assertFalse(McpProtocolVersion.V_2025_06_18.supportsRequestLevelClientInfo());
        assertFalse(McpProtocolVersion.V_2025_03_26.supportsRequestLevelClientInfo());
    }

    @Test
    public void testIsOlderThan() {
        assertTrue(McpProtocolVersion.V_2025_03_26.isOlderThan(McpProtocolVersion.V_2025_06_18));
        assertTrue(McpProtocolVersion.V_2025_06_18.isOlderThan(McpProtocolVersion.V_2025_11_25));
        assertTrue(McpProtocolVersion.V_2025_11_25.isOlderThan(McpProtocolVersion.V_2026_07_28));

        assertFalse(McpProtocolVersion.V_2026_07_28.isOlderThan(McpProtocolVersion.V_2025_11_25));
        assertFalse(McpProtocolVersion.V_2025_11_25.isOlderThan(McpProtocolVersion.V_2025_11_25));
    }
}
