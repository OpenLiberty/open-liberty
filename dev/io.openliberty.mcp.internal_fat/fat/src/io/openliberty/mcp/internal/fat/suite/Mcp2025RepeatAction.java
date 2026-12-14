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

import componenttest.rules.repeater.RepeatTestAction;

/**
 * A {@link RepeatTestAction} which does nothing, and is the first iteration of the {@code RepeatTests} which is inside
 * {@link ServerLifecycleRule} (see {@link McpMainServerSuite}), followed by {@link Mcp2026RepeatAction}.
 * <p>
 * {@code RepeatTests.withoutModification()} cannot be used for this because it pushes {@code NO_MODIFICATION_ACTION}
 * onto the repeat stack, and a class annotated with {@code @SkipForRepeat(SkipForRepeat.NO_MODIFICATION)} (meaning
 * "only run on a beta runtime") would then be skipped on the beta runtime too.
 * <p>
 * Test names end with {@code _2025_11_25} (after {@code _MCP_BETA} on a beta runtime).
 */
public class Mcp2025RepeatAction implements RepeatTestAction {

    /** The id of this action, for use with {@code @SkipForRepeat} */
    public static final String ID = "2025_11_25";

    @Override
    public boolean isEnabled() {
        return true;
    }

    @Override
    public void setup() {}

    @Override
    public String getID() {
        return ID;
    }

    @Override
    public String toString() {
        return "MCP protocol version 2025-11-25";
    }
}
