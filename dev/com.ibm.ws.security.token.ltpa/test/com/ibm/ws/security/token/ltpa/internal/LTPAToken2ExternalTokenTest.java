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
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import java.util.HashMap;
import java.util.Map;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TestRule;

import com.ibm.websphere.security.auth.InvalidTokenException;
import com.ibm.ws.common.crypto.CryptoUtils;
import com.ibm.ws.common.encoder.Base64Coder;
import com.ibm.ws.crypto.ltpakeyutil.LTPAKeyUtil;
import com.ibm.ws.crypto.ltpakeyutil.LTPAPrivateKey;
import com.ibm.ws.crypto.ltpakeyutil.LTPAPublicKey;
import com.ibm.ws.security.token.ltpa.LTPAKeyInfoManager;
import com.ibm.wsspi.security.ltpa.Token;

import test.UTLocationHelper;
import test.common.SharedOutputManager;

/**
 * Validates tokens whose user data text is written out by the test and signed
 * with the LTPA keys, as another LTPA token producer (for example WebSEAL)
 * would do. LTPAToken2FactoryTest signs and validates with Liberty itself, so
 * it cannot detect a difference between the user data text signed by another
 * producer and the text Liberty re-creates when it validates the signature.
 */
public class LTPAToken2ExternalTokenTest {

    private static SharedOutputManager outputMgr = SharedOutputManager.getInstance();

    @Rule
    public TestRule managerRule = outputMgr;

    private static final String KEYIMPORTFILE_CORRECT = "${server.config.dir}/resources/security/security.token.ltpa.keys.correct.txt";
    private static final byte[] KEYPASSWORD_CORRECT = "WebAS".getBytes();
    private static final byte[] SHARED_KEY = Base64Coder.base64Encode("Three can keep a secret when two are no longer there").getBytes();

    private LTPAPrivateKey ltpaPrivateKey;
    private LTPAPublicKey ltpaPublicKey;
    private LTPAToken2Factory tokenFactory;
    private long expiration;

    @Before
    public void setUp() throws Exception {
        LTPAKeyInfoManager keyInfoManager = new LTPAKeyInfoManager();
        keyInfoManager.prepareLTPAKeyInfo(UTLocationHelper.getLocationManager(),
                                          KEYIMPORTFILE_CORRECT,
                                          KEYPASSWORD_CORRECT, null, false);
        ltpaPrivateKey = new LTPAPrivateKey(keyInfoManager.getPrivateKey(KEYIMPORTFILE_CORRECT));
        ltpaPublicKey = new LTPAPublicKey(keyInfoManager.getPublicKey(KEYIMPORTFILE_CORRECT));

        Map<String, Object> tokenFactoryMap = new HashMap<String, Object>();
        tokenFactoryMap.put("expiration", 120L);
        tokenFactoryMap.put("primary_ltpa_shared_key", SHARED_KEY);
        tokenFactoryMap.put("primary_ltpa_public_key", ltpaPublicKey);
        tokenFactoryMap.put("primary_ltpa_private_key", ltpaPrivateKey);
        tokenFactoryMap.put("expirationDifferenceAllowed", 0L);
        tokenFactory = new LTPAToken2Factory();
        tokenFactory.initialize(tokenFactoryMap);

        expiration = System.currentTimeMillis() + 60 * 60 * 1000;
    }

    /**
     * Builds the encrypted token bytes as: userData % expiration % base64(signature),
     * with the signature computed over signedUserData and the encrypted
     * userData text being tokenUserData.
     */
    private byte[] createTokenBytes(String signedUserData, String tokenUserData) throws Exception {
        byte[] digest = CryptoUtils.getMessageDigestForLTPA().digest(Base64Coder.getBytes(signedUserData));
        byte[][] rawPrivateKey = LTPAKeyUtil.getRawKey(ltpaPrivateKey);
        LTPAKeyUtil.setRSAKey(rawPrivateKey);
        byte[] signature = LTPAKeyUtil.signISO9796(rawPrivateKey, digest, 0, digest.length);

        String signText = Base64Coder.toString(Base64Coder.base64Encode(signature));
        byte[] userDataBytes = Base64Coder.getBytes(tokenUserData);
        byte[] rest = ("%" + expiration + "%" + signText).getBytes("ISO-8859-1");
        byte[] plain = new byte[userDataBytes.length + rest.length];
        System.arraycopy(userDataBytes, 0, plain, 0, userDataBytes.length);
        System.arraycopy(rest, 0, plain, userDataBytes.length, rest.length);
        return LTPAKeyUtil.encrypt(plain, SHARED_KEY, CryptoUtils.AES_CBC_CIPHER);
    }

    private Token validate(String userData) throws Exception {
        Token token = tokenFactory.validateTokenBytes(createTokenBytes(userData, userData));
        assertNotNull("There must be a validated token.", token);
        assertTrue("Token is invalid.", token.isValid());
        return token;
    }

    /** A DN with an escaped comma (RFC 4514) and a single backslash, as written by WebSEAL. */
    @Test
    public void testSingleBackslashBeforeComma() throws Exception {
        Token token = validate("expire:" + expiration + "$u:user\\:realm/CN=LASTNAME FIRST\\, GIVEN,OU=x");
        assertEquals("user:realm/CN=LASTNAME FIRST\\, GIVEN,OU=x", token.getAttributes("u")[0]);
    }

    /** A backslash before another character, not a delimiter. */
    @Test
    public void testSingleBackslashBeforeLetter() throws Exception {
        Token token = validate("expire:" + expiration + "$u:user\\:realm/a\\b");
        assertEquals("user:realm/a\\b", token.getAttributes("u")[0]);
    }

    /** A backslash before a delimiter, #35187. */
    @Test
    public void testBackslashBeforePipe() throws Exception {
        Token token = validate("expire:" + expiration + "$u:user\\:realm/a\\\\\\|b");
        assertEquals("user:realm/a\\|b", token.getAttributes("u")[0]);
    }

    /** Two consecutive backslashes before a letter. */
    @Test
    public void testDoubleBackslashBeforeLetter() throws Exception {
        Token token = validate("expire:" + expiration + "$u:user\\:realm/a\\\\\\b");
        assertEquals("user:realm/a\\\\b", token.getAttributes("u")[0]);
    }

    /** A signature over different user data text must be rejected. */
    @Test
    public void testSignatureOverDifferentUserDataIsRejected() throws Exception {
        String signed = "expire:" + expiration + "$u:user\\:realm/CN=A\\, B";
        String tampered = "expire:" + expiration + "$u:user\\:realm/CN=A\\, C";
        byte[] tokenBytes = createTokenBytes(signed, tampered);
        try {
            tokenFactory.validateTokenBytes(tokenBytes);
            fail("The token with a signature over different user data must be rejected.");
        } catch (InvalidTokenException e) {
            // expected
        }
    }
}
