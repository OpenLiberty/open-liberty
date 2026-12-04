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

import java.util.ArrayList;
import java.util.List;

import org.junit.internal.AssumptionViolatedException;
import org.junit.rules.TestRule;
import org.junit.runner.Description;
import org.junit.runners.model.MultipleFailureException;
import org.junit.runners.model.Statement;

import com.ibm.websphere.simplicity.log.Log;

import componenttest.custom.junit.runner.RepeatTestFilter;
import componenttest.rules.repeater.RepeatTestAction;

/**
 * A {@link TestRule} that repeats the tests in a suite with MCP protocol version 2026-07-28
 * against an already-running beta server without stopping or restarting it.
 * <p>
 * This rule must be placed <em>inside</em> {@link ServerLifecycleRule} in the suite's {@link org.junit.rules.RuleChain},
 * so that the server is already running when this rule executes.
 * <p>
 * When evaluated:
 * <ol>
 * <li>It runs the wrapped statement once as-is (pass 1).</li>
 * <li>If {@link BetaRepeatAction#isActive()} is {@code true}, it runs the same statement a second time against
 * the same running server (pass 2), temporarily swapping the {@link BetaRepeatAction} on the
 * {@link RepeatTestFilter} stack for {@link Mcp2026RepeatAction}. The original action is restored in a {@code finally} block.</li>
 * </ol>
 * Errors from each pass are collected and rethrown using {@link MultipleFailureException#assertEmpty(List)},
 * labeled with the corresponding pass action ID. {@link AssumptionViolatedException}s are not treated as failures.
 */
public class Mcp2026RepeatRule implements TestRule {

    private static final Class<?> c = Mcp2026RepeatRule.class;

    @Override
    public Statement apply(Statement base, Description description) {
        return new Statement() {
            @Override
            public void evaluate() throws Throwable {
                final String m = "evaluate";
                List<Throwable> errors = new ArrayList<>();

                String descriptionDisplayName = description != null ? description.getDisplayName() : "tests";
                String currentActionId = RepeatTestFilter.isAnyRepeatActionActive()
                                ? RepeatTestFilter.getMostRecentRepeatAction().getID()
                                : "DEFAULT";

                // Pass 1: Run as-is
                Log.info(c, m, "===================================");
                Log.info(c, m, "");
                Log.info(c, m, "Running " + descriptionDisplayName + " with action: " + currentActionId);
                Log.info(c, m, "");
                Log.info(c, m, "===================================");
                try {
                    base.evaluate();
                } catch (AssumptionViolatedException e) {
                    // Test assumption violated; do not treat as failure
                    Log.info(c, m, "Pass with action " + currentActionId + " skipped with assumption violation: " + e.getMessage());
                } catch (Throwable t) {
                    errors.add(new AssertionError("[" + currentActionId + "] " + t.getMessage(), t));
                } finally {
                    Log.info(c, m, "===================================");
                    Log.info(c, m, "");
                    Log.info(c, m, "Exiting " + descriptionDisplayName + " with action: " + currentActionId);
                    Log.info(c, m, "");
                    Log.info(c, m, "===================================");
                }

                // Pass 2: If running on a beta runtime, run a second pass with protocol version 2026-07-28
                if (BetaRepeatAction.isActive()) {
                    RepeatTestAction originalAction = RepeatTestFilter.deactivateRepeatAction();
                    Mcp2026RepeatAction repeat2026Action = new Mcp2026RepeatAction();
                    RepeatTestFilter.activateRepeatAction(repeat2026Action);
                    try {
                        Log.info(c, m, "===================================");
                        Log.info(c, m, "");
                        Log.info(c, m, "Running " + descriptionDisplayName + " with action: " + repeat2026Action.getID());
                        Log.info(c, m, "");
                        Log.info(c, m, "===================================");
                        try {
                            base.evaluate();
                        } catch (AssumptionViolatedException e) {
                            Log.info(c, m, "Pass with action " + repeat2026Action.getID() + " skipped with assumption violation: " + e.getMessage());
                        } catch (Throwable t) {
                            errors.add(new AssertionError("[" + repeat2026Action.getID() + "] " + t.getMessage(), t));
                        } finally {
                            Log.info(c, m, "===================================");
                            Log.info(c, m, "");
                            Log.info(c, m, "Exiting " + descriptionDisplayName + " with action: " + repeat2026Action.getID());
                            Log.info(c, m, "");
                            Log.info(c, m, "===================================");
                        }
                    } finally {
                        RepeatTestFilter.deactivateRepeatAction();
                        RepeatTestFilter.activateRepeatAction(originalAction);
                    }
                }

                MultipleFailureException.assertEmpty(errors);
            }
        };
    }
}
