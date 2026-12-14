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

import java.util.Collections;
import java.util.List;
import java.util.Optional;

import org.junit.Test;

import io.openliberty.mcp.internal.ToolMetadata;
import io.openliberty.mcp.internal.responses.CacheScope;
import io.openliberty.mcp.internal.security.Authorizer;
import io.openliberty.mcp.internal.security.SecurityRequirement;
import io.openliberty.mcp.internal.security.SecurityRequirement.SecurityAnnotation;

/**
 * Tests the {@code cacheScope} of a {@code tools/list} result, which is {@code public} when the list is the
 * same for all callers and {@code private} when it is not.
 */
public class AuthorizerCacheScopeTest {

    private static ToolMetadata tool(SecurityAnnotation annotation, String... roles) {
        SecurityRequirement requirement = new SecurityRequirement(annotation, List.of(roles));
        return new ToolMetadata("tool", null, null, null, Optional.empty(), false, null, null, args -> null, null, Optional.empty(),
                                requirement, null, null, null);
    }

    /**
     * With no tools there is nothing which can differ between callers
     */
    @Test
    public void testNoToolsIsPublic() {
        assertEquals(CacheScope.PUBLIC, Authorizer.listCacheScope(Collections.emptyList()));
    }

    /**
     * Tools which are not restricted to roles are the same for every caller: unannotated and {@code @PermitAll}
     * tools are listed to everyone, and {@code @DenyAll} tools are listed to nobody
     */
    @Test
    public void testToolsWithoutRolesArePublic() {
        assertEquals(CacheScope.PUBLIC, Authorizer.listCacheScope(List.of(tool(SecurityAnnotation.NONE),
                                                                          tool(SecurityAnnotation.PERMIT),
                                                                          tool(SecurityAnnotation.DENY))));
    }

    /**
     * A {@code @RolesAllowed} tool is listed only to callers who have one of its roles, so one of them among
     * tools which are open to everyone is enough to make the list differ between callers
     */
    @Test
    public void testOneRolesAllowedToolIsPrivate() {
        assertEquals(CacheScope.PRIVATE, Authorizer.listCacheScope(List.of(tool(SecurityAnnotation.NONE),
                                                                           tool(SecurityAnnotation.PERMIT),
                                                                           tool(SecurityAnnotation.DENY),
                                                                           tool(SecurityAnnotation.ROLES, "admin", "user"))));
    }
}