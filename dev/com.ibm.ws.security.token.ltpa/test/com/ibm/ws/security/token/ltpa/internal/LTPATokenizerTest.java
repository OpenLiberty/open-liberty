/*******************************************************************************
 * Copyright (c) 2026 IBM Corporation and others.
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
package com.ibm.ws.security.token.ltpa.internal;

import static org.junit.Assert.assertEquals;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

import org.junit.Test;

/**
 * Tests the escaping of user data in {@link LTPATokenizer}.
 *
 * Expected strings are written out literally (not produced by the code under
 * test) so that the test detects a change in the user data format, which would
 * break the validation of tokens signed by other LTPA token producers.
 */
public class LTPATokenizerTest {

    private static Map<String, ArrayList<String>> userMap(String user) {
        Map<String, ArrayList<String>> map = new HashMap<String, ArrayList<String>>();
        ArrayList<String> list = new ArrayList<String>();
        list.add(user);
        map.put("u", list);
        return map;
    }

    private static void assertUserData(String user, String expectedUserData) {
        assertEquals("createUserData", expectedUserData, LTPATokenizer.createUserData(userMap(user)));
        Map<String, ArrayList<String>> parsed = LTPATokenizer.parseUserData(expectedUserData);
        assertEquals("parseUserData", user, parsed.get("u").get(0));
    }

    /** Backslash before a non-delimiter is not doubled, e.g. an escaped comma in a DN. */
    @Test
    public void testBackslashBeforeNonDelimiterIsNotDoubled() {
        assertUserData("CN=LASTNAME FIRST\\, GIVEN,OU=x", "u:CN=LASTNAME FIRST\\, GIVEN,OU=x");
        assertUserData("a\\b", "u:a\\b");
    }

    /** Backslash before a delimiter is doubled, then the delimiter is escaped (#35187). */
    @Test
    public void testBackslashBeforeDelimiterIsDoubled() {
        assertUserData("a\\|b", "u:a\\\\\\|b");
        assertUserData("a\\:b", "u:a\\\\\\:b");
        assertUserData("a\\$b", "u:a\\\\\\$b");
        assertUserData("a\\%b", "u:a\\\\\\%b");
    }

    /** Consecutive backslashes round trip. */
    @Test
    public void testConsecutiveBackslashes() {
        assertUserData("a\\\\b", "u:a\\\\\\b");
        assertUserData("a\\\\,b", "u:a\\\\\\,b");
    }

    /** Backslash at the end of the value is doubled. */
    @Test
    public void testTrailingBackslashIsDoubled() {
        assertUserData("abc\\", "u:abc\\\\");
    }

    /** Delimiters without a backslash are escaped. */
    @Test
    public void testDelimitersAreEscaped() {
        assertUserData("a|b:c$d%e", "u:a\\|b\\:c\\$d\\%e");
    }

    /** User data signed by another producer, with a single backslash before a comma, is parsed as is. */
    @Test
    public void testParseSingleBackslashBeforeComma() {
        Map<String, ArrayList<String>> parsed = LTPATokenizer.parseUserData("expire:1700000000000$u:user\\:realm/CN=A\\, B,OU=x");
        assertEquals("user:realm/CN=A\\, B,OU=x", parsed.get("u").get(0));
        assertEquals("1700000000000", parsed.get("expire").get(0));
    }
}
