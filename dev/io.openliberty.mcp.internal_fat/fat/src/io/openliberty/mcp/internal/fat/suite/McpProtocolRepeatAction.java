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

import componenttest.custom.junit.runner.RepeatTestFilter;
import componenttest.rules.repeater.RepeatTestAction;

/**
 * A {@link RepeatTestAction} which makes the tests speak one MCP protocol version.
 * <p>
 * Two of these are used in a {@code RepeatTests} which is <em>inside</em> {@link ServerLifecycleRule} (see
 * {@link McpMainServerSuite}), so repeating with them does not restart the server:
 * <ul>
 * <li>{@link #v2025_11_25()}: always enabled. {@code RepeatTests.withoutModification()} cannot be used for this
 * because it pushes {@code NO_MODIFICATION_ACTION} onto the repeat stack, and a class annotated with
 * {@code @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)} (meaning "only run on a beta runtime") would then be skipped on
 * the beta runtime too. Test names end with {@code _2025_11_25} (after {@code _MCP_BETA} on a beta runtime).</li>
 * <li>{@link #v2026_07_28()}: only enabled when {@link BetaRepeatAction#isActive()}, because that protocol version is
 * only available on a beta runtime. It is stacked on top of {@link BetaRepeatAction}, so both are active during the
 * repeat. This means {@code @SkipForRepeat(BetaRepeatAction.ID)} also skips this repeat, and test names end with
 * {@code _MCP_BETA_2026_07_28}.</li>
 * </ul>
 * Tests which cannot run with one of the protocol versions can use {@code @SkipForRepeat} with {@link #ID_2025_11_25} or
 * {@link #ID_2026_07_28}.
 */
public class McpProtocolRepeatAction implements RepeatTestAction {

    /** The id of the 2025-11-25 repeat, for use with {@code @SkipForRepeat} */
    public static final String ID_2025_11_25 = "2025_11_25";

    /** The id of the 2026-07-28 repeat, for use with {@code @SkipForRepeat} */
    public static final String ID_2026_07_28 = "2026_07_28";

    private final String id;
    private final String protocolVersion;

    private McpProtocolRepeatAction(String id, String protocolVersion) {
        this.id = id;
        this.protocolVersion = protocolVersion;
    }

    /**
     * Creates the repeat which runs the tests with protocol version 2025-11-25.
     */
    public static McpProtocolRepeatAction v2025_11_25() {
        return new McpProtocolRepeatAction(ID_2025_11_25, "2025-11-25");
    }

    /**
     * Creates the repeat which runs the tests with protocol version 2026-07-28. It is only enabled on a beta runtime.
     */
    public static McpProtocolRepeatAction v2026_07_28() {
        return new McpProtocolRepeatAction(ID_2026_07_28, "2026-07-28");
    }

    /**
     * Returns whether the tests are currently running in the 2026-07-28 repeat.
     *
     * @return {@code true} if the tests should use protocol version 2026-07-28
     */
    public static boolean isProtocol2026Active() {
        return RepeatTestFilter.isRepeatActionActive(ID_2026_07_28);
    }

    @Override
    public boolean isEnabled() {
        return !ID_2026_07_28.equals(id) || BetaRepeatAction.isActive();
    }

    @Override
    public void setup() {}

    @Override
    public String getID() {
        return id;
    }

    @Override
    public String toString() {
        return "MCP protocol version " + protocolVersion;
    }
}
