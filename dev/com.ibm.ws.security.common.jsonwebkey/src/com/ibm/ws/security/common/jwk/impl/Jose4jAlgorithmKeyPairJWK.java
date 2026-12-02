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

package com.ibm.ws.security.common.jwk.impl;

import java.security.PrivateKey;
import java.security.PublicKey;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.Map.Entry;
import java.util.Set;

import org.jose4j.jwk.AkpJwkGenerator;
import org.jose4j.jwk.AlgorithmKeyPairJsonWebKey;
import org.jose4j.lang.JoseException;

import com.ibm.json.java.JSONObject;
import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.security.common.jwk.constants.TraceConstants;
import com.ibm.ws.security.common.jwk.interfaces.JWK;
import com.ibm.ws.security.common.jwk.internal.JwkConstants;
import com.ibm.ws.security.common.random.RandomUtils;

public class Jose4jAlgorithmKeyPairJWK extends AlgorithmKeyPairJsonWebKey implements JWK {

    private static final long serialVersionUID = 1L;

    private static final TraceComponent tc = Tr.register(Jose4jAlgorithmKeyPairJWK.class, TraceConstants.TRACE_GROUP, TraceConstants.MESSAGE_BUNDLE);
    protected long created = (new Date()).getTime();

    public static Jose4jAlgorithmKeyPairJWK getInstance(String alg, String use) {
        String kid = RandomUtils.getRandomAlphaNumeric(20);
        try {
            AlgorithmKeyPairJsonWebKey akpJwk = AkpJwkGenerator.generateJwk(alg);
            Jose4jAlgorithmKeyPairJWK jwk = new Jose4jAlgorithmKeyPairJWK(akpJwk.getPublicKey());
            jwk.setPrivateKey(akpJwk.getPrivateKey());
            jwk.setAlgorithm(alg);
            jwk.setUse(use == null ? JwkConstants.sig : use);
            jwk.setKeyId(kid);
            return jwk;
        } catch (Exception e) {
            if (tc.isDebugEnabled()) {
                Tr.debug(tc, "Failed to generate AKP JWK for algorithm [" + alg + "]: " + e);
            }
            return null;
        }
    }

    public static Jose4jAlgorithmKeyPairJWK getInstance(PublicKey publicKey, String alg, String use) {
        Jose4jAlgorithmKeyPairJWK jwk = new Jose4jAlgorithmKeyPairJWK(publicKey);
        jwk.setAlgorithm(alg);
        jwk.setUse(use == null ? JwkConstants.sig : use);
        return jwk;
    }

    public static Jose4jAlgorithmKeyPairJWK getInstance(String alg, String use, PublicKey publicKey, PrivateKey privateKey, String kid) {
        Jose4jAlgorithmKeyPairJWK jwk = getInstance(publicKey, alg, use);
        jwk.setPrivateKey(privateKey);
        jwk.setKeyId(kid);
        return jwk;
    }

    public static Jose4jAlgorithmKeyPairJWK getInstance(JSONObject keyObject) {
        Map<String, Object> params = new HashMap<String, Object>();
        Set<Entry<String, Object>> entries = keyObject.entrySet();
        for (Entry<String, Object> entry : entries) {
            params.put(entry.getKey(), entry.getValue());
        }

        Jose4jAlgorithmKeyPairJWK jwk = null;
        try {
            jwk = new Jose4jAlgorithmKeyPairJWK(params);
        } catch (JoseException e) {
            if (tc.isDebugEnabled()) {
                Tr.debug(tc, "hit exception creating AKP JWK = " + e.getMessage());
            }
        }
        return jwk;
    }

    public Jose4jAlgorithmKeyPairJWK(PublicKey publicKey) {
        super(publicKey);
    }

    public Jose4jAlgorithmKeyPairJWK(Map<String, Object> params) throws JoseException {
        super(params);
    }

    @Override
    public String getKeyID() {
        return getKeyId();
    }

    @Override
    public String getKeyX5t() {
        return null;
    }

    @Override
    public String getKeyX5tS256() {
        return null;
    }

    @Override
    public String getKeyUse() {
        return getUse();
    }

    @Override
    public byte[] getSharedKey() {
        return null;
    }

    @Override
    public long getCreated() {
        return created;
    }

    @Override
    public void parse() {
    }

    @Override
    public void generateKey() {
    }

    @Override
    public JSONObject getJsonObject() {
        Map<String, Object> params = toParams(OutputControlLevel.INCLUDE_SYMMETRIC);
        JSONObject jsonObject = new JSONObject();

        addProp(jsonObject, params, JwkConstants.kid);
        addProp(jsonObject, params, JwkConstants.use);
        addProp(jsonObject, params, JwkConstants.alg);
        addProp(jsonObject, params, JwkConstants.kty);
        addProp(jsonObject, params, JwkConstants.pub);

        if (tc.isDebugEnabled()) {
            Tr.debug(tc, "JSON Web Key(AKP):", jsonObject);
        }
        return jsonObject;
    }

    protected void addProp(JSONObject jsonObject, Map<String, Object> params, String key) {
        Object obj = params.get(key);
        if (obj != null) {
            if (obj instanceof String) {
                jsonObject.put(key, (String) obj);
            } else if (obj instanceof JSONObject) {
                jsonObject.put(key, ((JSONObject) obj).toString());
            }
        }
    }
}
