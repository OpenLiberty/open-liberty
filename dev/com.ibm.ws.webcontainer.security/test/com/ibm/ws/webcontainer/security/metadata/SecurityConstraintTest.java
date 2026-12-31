/*******************************************************************************
 * Copyright (c) 2011, 2026 IBM Corporation and others.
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
package com.ibm.ws.webcontainer.security.metadata;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.List;

import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import test.common.SharedOutputManager;

import com.ibm.ws.webcontainer.security.metadata.SecurityConstraint;

/**
 *
 */
public class SecurityConstraintTest {

    private static SharedOutputManager outputMgr;
    private static List<String> testRoles;
    private static SecurityConstraint securityConstraint;

    @BeforeClass
    public static void setUpBeforeClass() throws Exception {
        outputMgr = SharedOutputManager.getInstance();
        outputMgr.captureStreams();
        testRoles = createTestRoles();
        securityConstraint = createTestSecurityConstraint();
    }

    @AfterClass
    public static void tearDownAfterClass() throws Exception {
        outputMgr.restoreStreams();
    }

    @After
    public void tearDown() throws Exception {
        outputMgr.resetStreams();
    }

    @Test
    public void getRoles() {
        final String methodName = "getRoles";
        try {
            List<String> roles = securityConstraint.getRoles();
            assertEquals("The roles must be the same as the ones used in the constructor.", testRoles, roles);
        } catch (Throwable t) {
            outputMgr.failWithThrowable(methodName, t);
        }
    }

    @Test
    public void isSSLRequired() {
        final String methodName = "isSSLRequired";
        try {
            assertFalse("The SSL required must be the same as the one used in the constructor.", securityConstraint.isSSLRequired());
        } catch (Throwable t) {
            outputMgr.failWithThrowable(methodName, t);
        }
    }

    @Test
    public void isAccessPrecluded() {
        final String methodName = "isAccessPrecluded";
        try {
            assertFalse("The access precluded must be the same as the one used in the constructor.", securityConstraint.isAccessPrecluded());
        } catch (Throwable t) {
            outputMgr.failWithThrowable(methodName, t);
        }
    }

    @Test
    public void isAccessPrecluded_hasAuthConstraintAndEmptyRoles() {
        final String methodName = "isAccessPrecluded_hasAuthConstraintAndEmptyRoles";
        try {
            SecurityConstraint constraint = new SecurityConstraint(null, new ArrayList<String>(), false, false, false, false, true);
            assertTrue("Access must be precluded when there is an auth-constraint and no roles.", constraint.isAccessPrecluded());
        } catch (Throwable t) {
            outputMgr.failWithThrowable(methodName, t);
        }
    }

    @Test
    public void isAccessPrecluded_hasAuthConstraintAndRolesPopulatedDynamically() {
        final String methodName = "isAccessPrecluded_hasAuthConstraintAndRolesPopulatedDynamically";
        try {
            List<String> roles = new ArrayList<String>();
            SecurityConstraint constraint = new SecurityConstraint(null, roles, false, false, false, false, true);
            assertTrue("Access must be precluded while the roles are empty.", constraint.isAccessPrecluded());

            roles.add("tester");
            assertFalse("Access must not be precluded once the roles list is populated.", constraint.isAccessPrecluded());
            assertEquals("The roles must reflect the dynamically populated list.", roles, constraint.getRoles());
        } catch (Throwable t) {
            outputMgr.failWithThrowable(methodName, t);
        }
    }

    @Test
    public void isAccessPrecluded_noAuthConstraintAndEmptyRoles() {
        final String methodName = "isAccessPrecluded_noAuthConstraintAndEmptyRoles";
        try {
            SecurityConstraint constraint = new SecurityConstraint(null, new ArrayList<String>(), false, false, false, false, false);
            assertFalse("Access must not be precluded when there is no auth-constraint.", constraint.isAccessPrecluded());
        } catch (Throwable t) {
            outputMgr.failWithThrowable(methodName, t);
        }
    }

    private static SecurityConstraint createTestSecurityConstraint() {
        boolean accessPrecluded = false;
        boolean sslRequired = false;
        boolean fromHttpConstraint = false;
        boolean accessUncovered = false;
        SecurityConstraint securityConstraint = new SecurityConstraint(null, testRoles, sslRequired, accessPrecluded, fromHttpConstraint, accessUncovered);
        return securityConstraint;
    }

    private static List<String> createTestRoles() {
        List<String> roles = new ArrayList<String>();
        roles.add("tester");
        return roles;
    }
}
