/*******************************************************************************
 * Copyright (c) 2025, 2026 IBM Corporation and others.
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
package com.ibm.ws.security.javaeesec.identitystore;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

import javax.naming.NamingEnumeration;
import javax.naming.directory.DirContext;
import javax.naming.directory.SearchControls;
import javax.naming.directory.SearchResult;
import javax.naming.ldap.LdapName;
import javax.security.enterprise.credential.UsernamePasswordCredential;
import javax.security.enterprise.identitystore.CredentialValidationResult;
import javax.security.enterprise.identitystore.IdentityStore.ValidationType;
import javax.security.enterprise.identitystore.LdapIdentityStoreDefinition;
import javax.security.enterprise.identitystore.LdapIdentityStoreDefinition.LdapSearchScope;

import org.jmock.Expectations;
import org.jmock.Mockery;
import org.jmock.integration.junit4.JUnit4Mockery;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.BeforeClass;
import org.junit.Test;

import test.common.SharedOutputManager;

/**
 * Verify that {@link LdapIdentityStore} escapes caller supplied values before they are used in an
 * LDAP search filter (RFC 4515) or in a distinguished name (RFC 4514), and that a null or blank
 * password is rejected before any directory search is performed.
 *
 * The private methods under test are invoked by reflection. The {@link LdapIdentityStoreDefinition}
 * is built with a {@link Proxy} backed by a map of defaults so each test only states what it changes.
 */
public class LdapIdentityStoreTest {

    private static SharedOutputManager outputMgr = SharedOutputManager.getInstance().trace("com.ibm.ws.security.javaeesec.*=all");

    private final Mockery mockery = new JUnit4Mockery();

    /** Nothing listens on this port, so a directory connection attempt fails immediately. */
    private static final String UNREACHABLE_URL = "ldap://127.0.0.1:1";

    private static final String USER_FILTER = "(&(objectClass=inetOrgPerson)(uid=%s))";
    private static final String USER_FILTER_PREFIX = "(&(objectClass=inetOrgPerson)(uid=";
    private static final String USER_FILTER_SUFFIX = "))";
    private static final String NO_SUBSTITUTION_FILTER = "(objectClass=inetOrgPerson)";

    private static final String GROUP_FILTER = "(&(objectclass=groupofnames)(member=%s))";
    private static final String GROUP_FILTER_PREFIX = "(&(objectclass=groupofnames)(member=";
    private static final String GROUP_FILTER_SUFFIX = "))";
    private static final String GROUP_BASE = "ou=groups,dc=domain,dc=com";

    @BeforeClass
    public static void setUpBeforeClass() throws Exception {
        outputMgr.captureStreams();
    }

    @AfterClass
    public static void tearDownAfterClass() throws Exception {
        outputMgr.restoreStreams();
    }

    @After
    public void tearDown() {
        mockery.assertIsSatisfied();
    }

    /*
     * ------------------------------------------------------------------
     * getFormattedFilter: caller value is escaped, template is not
     * ------------------------------------------------------------------
     */

    @Test
    public void getFormattedFilter_plainName() throws Throwable {
        assertEquals(USER_FILTER_PREFIX + "alice" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, "alice", "uid"));
    }

    @Test
    public void getFormattedFilter_specialCharName() throws Throwable {
        assertEquals(USER_FILTER_PREFIX + "root\\29\\28employeeNumber=7\\2a" + USER_FILTER_SUFFIX,
                     formatFilter(USER_FILTER, "root)(employeeNumber=7*", "uid"));
    }

    @Test
    public void getFormattedFilter_wildcardSuffix() throws Throwable {
        assertEquals(USER_FILTER_PREFIX + "ali\\2a" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, "ali*", "uid"));
    }

    @Test
    public void getFormattedFilter_wildcardOnly() throws Throwable {
        assertEquals(USER_FILTER_PREFIX + "\\2a" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, "*", "uid"));
    }

    @Test
    public void getFormattedFilter_backslash() throws Throwable {
        assertEquals(USER_FILTER_PREFIX + "a\\5cb" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, "a\\b", "uid"));
    }

    @Test
    public void getFormattedFilter_nul() throws Throwable {
        assertEquals(USER_FILTER_PREFIX + "a\\00b" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, "a\u0000b", "uid"));
    }

    @Test
    public void getFormattedFilter_parentheses() throws Throwable {
        assertEquals(USER_FILTER_PREFIX + "\\28" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, "(", "uid"));
        assertEquals(USER_FILTER_PREFIX + "\\29" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, ")", "uid"));
        assertEquals(USER_FILTER_PREFIX + "\\28x\\29" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, "(x)", "uid"));
    }

    @Test
    public void getFormattedFilter_allSpecialCharacters() throws Throwable {
        assertEquals(USER_FILTER_PREFIX + "\\5c\\2a\\28\\29\\00" + USER_FILTER_SUFFIX,
                     formatFilter(USER_FILTER, "\\*()\u0000", "uid"));
    }

    @Test
    public void getFormattedFilter_nameContainingFormatSpecifiers() throws Throwable {
        // The escaped caller is a format argument, so %s and %d inside it must come through literally.
        assertEquals(USER_FILTER_PREFIX + "a%sb%dc%%" + USER_FILTER_SUFFIX, formatFilter(USER_FILTER, "a%sb%dc%%", "uid"));
        // Same value with a template that has no %s goes through concatenation instead of String.format.
        assertEquals("(&" + NO_SUBSTITUTION_FILTER + "(uid=a%sb%dc%%))", formatFilter(NO_SUBSTITUTION_FILTER, "a%sb%dc%%", "uid"));
    }

    @Test
    public void getFormattedFilter_vTemplate() throws Throwable {
        String template = "(&(objectClass=inetOrgPerson)(uid=%v))";
        assertEquals(USER_FILTER_PREFIX + "alice" + USER_FILTER_SUFFIX, formatFilter(template, "alice", "uid"));
        assertEquals(USER_FILTER_PREFIX + "root\\29\\28employeeNumber=7\\2a" + USER_FILTER_SUFFIX,
                     formatFilter(template, "root)(employeeNumber=7*", "uid"));
    }

    @Test
    public void getFormattedFilter_noSubstitution_plainName() throws Throwable {
        assertEquals("(&(objectClass=inetOrgPerson)(uid=alice))", formatFilter(NO_SUBSTITUTION_FILTER, "alice", "uid"));
    }

    @Test
    public void getFormattedFilter_noSubstitution_specialCharName() throws Throwable {
        assertEquals("(&(objectClass=inetOrgPerson)(uid=root\\29\\28employeeNumber=7\\2a))",
                     formatFilter(NO_SUBSTITUTION_FILTER, "root)(employeeNumber=7*", "uid"));
    }

    @Test
    public void getFormattedFilter_noSubstitution_templateWithoutParentheses() throws Throwable {
        assertEquals("(&(objectClass=inetOrgPerson)(uid=ali\\2a))", formatFilter("objectClass=inetOrgPerson", "ali*", "uid"));
    }

    @Test
    public void getFormattedFilter_templateAndAttributeAreNotEscaped() throws Throwable {
        // Wildcards, parentheses and backslashes configured by the administrator are kept as is.
        assertEquals("(&(objectClass=inet*Person)(uid=alice))", formatFilter("(&(objectClass=inet*Person)(uid=%s))", "alice", "uid"));
        assertEquals("(&(objectClass=inet*Person)(u*id=alice))", formatFilter("(objectClass=inet*Person)", "alice", "u*id"));
    }

    /*
     * ------------------------------------------------------------------
     * getUserDn with an empty callerSearchBase: DN value is escaped
     * ------------------------------------------------------------------
     */

    @Test
    public void getUserDn_emptySearchBase_plainName() throws Throwable {
        assertEquals("uid=alice,dc=domain,dc=com", userDn(emptySearchBaseStore(), "alice"));
    }

    @Test
    public void getUserDn_emptySearchBase_escapesSpecialCharacters() throws Throwable {
        String dn = userDn(emptySearchBaseStore(), "doe, john+admin");
        assertEquals("uid=doe\\, john\\+admin,dc=domain,dc=com", dn);
        assertEquals(3, new LdapName(dn).size());
    }

    @Test
    public void getUserDn_emptySearchBase_cannotAddRdns() throws Throwable {
        String dn = userDn(emptySearchBaseStore(), "x,ou=evil");
        // Rdn.escapeValue() escapes both the comma and the equals sign.
        assertEquals("uid=x\\,ou\\=evil,dc=domain,dc=com", dn);
        // uid + dc + dc only; the special-character ou=evil must not become its own RDN.
        assertEquals(3, new LdapName(dn).size());
    }

    @Test
    public void getUserDn_emptySearchBase_nullName() throws Throwable {
        assertNull(userDn(emptySearchBaseStore(), null));
    }

    /*
     * ------------------------------------------------------------------
     * getGroupsByMember: callerDn is escaped in the filter handed to DirContext.search
     * ------------------------------------------------------------------
     */

    @Test
    public void getGroupsByMember_plainDn() throws Throwable {
        assertGroupSearchFilter(GROUP_FILTER, "uid=alice,ou=users,dc=domain,dc=com",
                                GROUP_FILTER_PREFIX + "uid=alice,ou=users,dc=domain,dc=com" + GROUP_FILTER_SUFFIX);
    }

    @Test
    public void getGroupsByMember_dnWithSpecialCharacters() throws Throwable {
        assertGroupSearchFilter(GROUP_FILTER, "uid=a\\b,ou=(x)*,dc=domain,dc=com",
                                GROUP_FILTER_PREFIX + "uid=a\\5cb,ou=\\28x\\29\\2a,dc=domain,dc=com" + GROUP_FILTER_SUFFIX);
    }

    @Test
    public void getGroupsByMember_dnWithSpecialCharFilter() throws Throwable {
        assertGroupSearchFilter(GROUP_FILTER, "uid=x)(cn=*",
                                GROUP_FILTER_PREFIX + "uid=x\\29\\28cn=\\2a" + GROUP_FILTER_SUFFIX);
    }

    @Test
    public void getGroupsByMember_noSubstitutionFilter() throws Throwable {
        assertGroupSearchFilter("(objectclass=groupofnames)", "uid=a\\b,ou=(x)*,dc=domain,dc=com",
                                "(&(objectclass=groupofnames)(member=uid=a\\5cb,ou=\\28x\\29\\2a,dc=domain,dc=com))");
    }

    /*
     * ------------------------------------------------------------------
     * validate: null/blank password is rejected before any directory search
     * ------------------------------------------------------------------
     */

    @Test
    public void validate_blankPassword_returnsInvalidWithoutSearch() {
        LdapIdentityStore store = newStore(unreachableDirectory());
        String[] names = { "alice", "nobody", "root)(employeeNumber=7*", "ali*", "uid=alice,dc=domain,dc=com" };
        String[] passwords = { " ", " \t ", "" };
        for (String name : names) {
            for (String password : passwords) {
                CredentialValidationResult result = store.validate(new UsernamePasswordCredential(name, password));
                assertEquals("name='" + name + "', password length=" + password.length(),
                             CredentialValidationResult.Status.INVALID, result.getStatus());
            }
        }
    }

    @Test
    public void validate_blankPassword_existingAndNonExistingNamesAreIndistinguishable() {
        LdapIdentityStore store = newStore(unreachableDirectory());
        CredentialValidationResult existing = store.validate(new UsernamePasswordCredential("alice", " "));
        CredentialValidationResult missing = store.validate(new UsernamePasswordCredential("no-such-user", " "));
        assertEquals(CredentialValidationResult.Status.INVALID, existing.getStatus());
        assertEquals(existing.getStatus(), missing.getStatus());
    }

    @Test
    public void validate_blankPassword_emptySearchBase() {
        Map<String, Object> overrides = unreachableDirectory();
        overrides.put("callerSearchBase", "");
        LdapIdentityStore store = newStore(overrides);
        CredentialValidationResult result = store.validate(new UsernamePasswordCredential("doe, john+admin", "   "));
        assertEquals(CredentialValidationResult.Status.INVALID, result.getStatus());
    }

    /*
     * ------------------------------------------------------------------
     * Helpers
     * ------------------------------------------------------------------
     */

    private static Map<String, Object> unreachableDirectory() {
        Map<String, Object> overrides = new HashMap<String, Object>();
        overrides.put("url", UNREACHABLE_URL);
        return overrides;
    }

    private static LdapIdentityStore emptySearchBaseStore() {
        Map<String, Object> overrides = new HashMap<String, Object>();
        overrides.put("callerSearchBase", "");
        return newStore(overrides);
    }

    private static LdapIdentityStore newStore(Map<String, Object> overrides) {
        return new LdapIdentityStore(newDefinition(overrides));
    }

    private String formatFilter(String template, String caller, String attribute) throws Throwable {
        LdapIdentityStore store = newStore(null);
        return (String) invoke(store, "getFormattedFilter", new Class<?>[] { String.class, String.class, String.class },
                               template, caller, attribute);
    }

    private static String userDn(LdapIdentityStore store, String callerName) throws Throwable {
        return (String) invoke(store, "getUserDn", new Class<?>[] { String.class, String.class, SearchControls.class },
                               callerName, "(unused)", new SearchControls());
    }

    @SuppressWarnings("unchecked")
    private void assertGroupSearchFilter(String groupSearchFilter, String callerDn, final String expectedFilter) throws Throwable {
        final DirContext context = mockery.mock(DirContext.class);
        final NamingEnumeration<SearchResult> noResults = new EmptyEnumeration();

        mockery.checking(new Expectations() {
            {
                oneOf(context).search(with(equal(new LdapName(GROUP_BASE))), with(equal(expectedFilter)), with(any(SearchControls.class)));
                will(returnValue(noResults));
            }
        });

        Set<String> groups = (Set<String>) invoke(newStore(null), "getGroupsByMember",
                                                  new Class<?>[] { DirContext.class, String.class, String.class, String.class },
                                                  context, callerDn, GROUP_BASE, groupSearchFilter);
        assertTrue(groups.isEmpty());
        mockery.assertIsSatisfied();
    }

    /** Invoke a private instance method and rethrow whatever it throws. */
    private static Object invoke(Object target, String methodName, Class<?>[] parameterTypes, Object... args) throws Throwable {
        Method method = LdapIdentityStore.class.getDeclaredMethod(methodName, parameterTypes);
        method.setAccessible(true);
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }

    /**
     * Build an {@link LdapIdentityStoreDefinition} that answers every attribute from a map of defaults
     * overlaid with the supplied overrides.
     */
    private static LdapIdentityStoreDefinition newDefinition(Map<String, Object> overrides) {
        final Map<String, Object> values = new HashMap<String, Object>();
        values.put("bindDn", "cn=root");
        values.put("bindDnPassword", "password");
        values.put("callerBaseDn", "dc=domain,dc=com");
        values.put("callerNameAttribute", "uid");
        values.put("callerSearchBase", "ou=users,dc=domain,dc=com");
        values.put("callerSearchFilter", USER_FILTER);
        values.put("callerSearchScope", LdapSearchScope.SUBTREE);
        values.put("callerSearchScopeExpression", "");
        values.put("groupMemberAttribute", "member");
        values.put("groupMemberOfAttribute", "memberof");
        values.put("groupNameAttribute", "cn");
        values.put("groupSearchBase", GROUP_BASE);
        values.put("groupSearchFilter", "(objectclass=groupofnames)");
        values.put("groupSearchScope", LdapSearchScope.SUBTREE);
        values.put("groupSearchScopeExpression", "");
        values.put("maxResults", Integer.valueOf(1000));
        values.put("maxResultsExpression", "");
        values.put("priority", Integer.valueOf(80));
        values.put("priorityExpression", "");
        values.put("readTimeout", Integer.valueOf(0));
        values.put("readTimeoutExpression", "");
        values.put("url", UNREACHABLE_URL);
        values.put("useFor", new ValidationType[] { ValidationType.PROVIDE_GROUPS, ValidationType.VALIDATE });
        values.put("useForExpression", "");
        if (overrides != null) {
            values.putAll(overrides);
        }

        InvocationHandler handler = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method method, Object[] args) {
                String name = method.getName();
                if ("annotationType".equals(name)) {
                    return LdapIdentityStoreDefinition.class;
                } else if ("hashCode".equals(name)) {
                    return Integer.valueOf(System.identityHashCode(proxy));
                } else if ("equals".equals(name)) {
                    return Boolean.valueOf(proxy == args[0]);
                } else if ("toString".equals(name)) {
                    return "LdapIdentityStoreDefinition(test proxy)";
                }
                if (!values.containsKey(name)) {
                    throw new IllegalStateException("No test value for LdapIdentityStoreDefinition." + name + "()");
                }
                return values.get(name);
            }
        };

        return (LdapIdentityStoreDefinition) Proxy.newProxyInstance(LdapIdentityStoreDefinition.class.getClassLoader(),
                                                                    new Class<?>[] { LdapIdentityStoreDefinition.class },
                                                                    handler);
    }

    /** A {@link NamingEnumeration} with no elements. */
    private static class EmptyEnumeration implements NamingEnumeration<SearchResult> {
        @Override
        public SearchResult next() {
            throw new java.util.NoSuchElementException();
        }

        @Override
        public boolean hasMore() {
            return false;
        }

        @Override
        public void close() {
        }

        @Override
        public boolean hasMoreElements() {
            return false;
        }

        @Override
        public SearchResult nextElement() {
            throw new java.util.NoSuchElementException();
        }
    }
}
