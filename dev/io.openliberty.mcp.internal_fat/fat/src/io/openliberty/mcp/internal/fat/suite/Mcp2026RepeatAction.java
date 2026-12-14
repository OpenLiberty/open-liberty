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
 * A {@link RepeatTestAction} which makes the tests speak MCP protocol version 2026-07-28.
 * <p>
 * This action is used in a {@code RepeatTests} which is <em>inside</em> {@link ServerLifecycleRule} (see
 * {@link McpMainServerSuite}), so repeating with it does not restart the server. It is only enabled when the server
 * is a beta runtime, because that protocol version is only available there. It is stacked on top of the
 * {@link BetaRepeatAction}, so both are active during the repeat. This means:
 * <ul>
 * <li>{@link BetaRepeatAction#isActive()} is still true, so {@code @SkipForRepeat(BetaRepeatAction.ID)} also skips this repeat.</li>
 * <li>Test names end with {@code _MCP_BETA_2026_07_28}.</li>
 * </ul>
 * Tests which cannot run with protocol version 2026-07-28 can use {@code @SkipForRepeat(Mcp2026RepeatAction.ID)}.
 */
public class Mcp2026RepeatAction implements RepeatTestAction {

    /** The id of this action, for use with {@code @SkipForRepeat} */
    public static final String ID = "2026_07_28";

    /**
     * Returns whether the tests are currently running in the 2026-07-28 repeat.
     *
     * @return {@code true} if the tests should use protocol version 2026-07-28
     */
    public static boolean isProtocol2026Active() {
        return RepeatTestFilter.isRepeatActionActive(ID);
    }

    @Override
    public boolean isEnabled() {
        return BetaRepeatAction.isActive();
    }

    @Override
    public void setup() {}

    @Override
    public String getID() {
        return ID;
    }

    @Override
    public String toString() {
        return "MCP protocol version 2026-07-28";
    }
}
