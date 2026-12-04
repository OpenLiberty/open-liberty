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

/**
 * A {@link BetaRepeatAction} which also makes the tests speak MCP protocol version 2026-07-28.
 * <p>
 * That protocol version is only available on a beta runtime, so this action is a beta repeat: its {@link #ID} starts with
 * {@link BetaRepeatAction#ID}, which means {@link BetaRepeatAction#isActive()} is also true during this repeat and
 * {@link ServerLifecycleRule} starts the server as a beta runtime.
 * <p>
 * A suite is repeated three times by using {@link Mcp2026RepeatRule} inside {@link ServerLifecycleRule}:
 * <ol>
 * <li>{@code RepeatTests.withoutModification()}: normal runtime, protocol version 2025-11-25</li>
 * <li>{@link BetaRepeatAction}: beta runtime, protocol version 2025-11-25</li>
 * <li>{@link Mcp2026RepeatAction}: beta runtime, protocol version 2026-07-28</li>
 * </ol>
 * <p>
 * Tests which cannot run on 2026-07-28 can use {@code @SkipForRepeat(Mcp2026RepeatAction.ID)}. Note that
 * {@code @SkipForRepeat} matches whole ids, so a test which skips {@link BetaRepeatAction#ID} to run only on a normal
 * runtime must also skip {@link #ID}.
 */
public class Mcp2026RepeatAction extends BetaRepeatAction {

    /** The id of this action, for use with {@code @SkipForRepeat} */
    public static final String ID = BetaRepeatAction.ID + "_2026_07_28";

    /**
     * Returns whether the tests are currently running in the 2026-07-28 repeat.
     * <p>
     * This is not called {@code isActive()} because that would hide {@link BetaRepeatAction#isActive()}, which has a
     * different meaning (and is also true in this repeat).
     *
     * @return {@code true} if the tests should use protocol version 2026-07-28
     */
    public static boolean isProtocol2026Active() {
        return RepeatTestFilter.isRepeatActionActive(ID);
    }

    @Override
    public String getID() {
        return ID;
    }

    @Override
    public String toString() {
        return super.toString() + ", MCP protocol version 2026-07-28";
    }
}
