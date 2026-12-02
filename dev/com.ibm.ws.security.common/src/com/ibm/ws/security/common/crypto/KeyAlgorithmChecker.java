/*******************************************************************************
 * Copyright (c) 2020, 2026 IBM Corporation and others.
 * All rights reserved. This program and the accompanying materials
 * are made available under the terms of the Eclipse Public License 2.0
 * which accompanies this distribution, and is available at
 * http://www.eclipse.org/legal/epl-2.0/
 * 
 * SPDX-License-Identifier: EPL-2.0
 *
 * Contributors:
 * IBM Corporation - initial API and implementation
 *******************************************************************************/
package com.ibm.ws.security.common.crypto;

import java.security.Key;
import java.security.interfaces.ECKey;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.ECParameterSpec;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.ibm.websphere.ras.Tr;
import com.ibm.websphere.ras.TraceComponent;
import com.ibm.ws.ffdc.annotation.FFDCIgnore;

public class KeyAlgorithmChecker {

    private static final TraceComponent tc = Tr.register(KeyAlgorithmChecker.class);

    private static final Pattern HSA_PATTERN = Pattern.compile("HS[0-9]{3,}");
    private static final Pattern RSA_PATTERN = Pattern.compile("RS[0-9]{3,}");
    private static final Pattern ESA_PATTERN = Pattern.compile("ES[0-9]{3,}");
    private static final Pattern MLDSA_PATTERN = Pattern.compile("ML-DSA-[0-9]{2,}", Pattern.CASE_INSENSITIVE);
    private static final Pattern ALG_PATTERN = Pattern.compile("[RHEP]S([0-9]{3,})", Pattern.CASE_INSENSITIVE);
    private static final Pattern RSA_ENC_PATTERN = Pattern.compile("RSA1_5|RSA-OAEP(-[0-9]{3,})?");
    private static final Pattern EC_ENC_PATTERN = Pattern.compile("ECDH-ES(\\+A[0-9]{3,}KW)?");

    public static int UNKNOWN_HASH_SIZE = 0;

    private KeyAlgorithmChecker() {
        // no one should new up an instance of this class.
    }

    public static boolean isHSAlgorithm(String alg) {
        if (alg == null) {
            return false;
        }
        Matcher m = HSA_PATTERN.matcher(alg);
        return m.matches();
    }

    public static boolean isPublicKeyValidType(Key key, String supportedSigAlg) {
        if (key == null || supportedSigAlg == null) {
            // Rely on caller to do the appropriate checks if the key or algorithm is null
            return true;
        }
        if (isRSAlgorithm(supportedSigAlg)) {
            return isValidRSAPublicKey(key);
        } else if (isESAlgorithm(supportedSigAlg)) {
            return isValidECPublicKey(supportedSigAlg, key);
        } else if (isMlDsaAlgorithm(supportedSigAlg)) {
            return isValidMlDsaPublicKey(supportedSigAlg, key);
        }
        if (tc.isDebugEnabled()) {
            Tr.debug(tc, "Did not find matching algorithm support for [" + supportedSigAlg + "]");
        }
        return false;
    }

    public static boolean isRSAlgorithm(String alg) {
        if (alg == null) {
            return false;
        }
        Matcher m = RSA_PATTERN.matcher(alg);
        return m.matches();
    }

    public static boolean isValidRSAPublicKey(Key key) {
        String keyAlgorithm = key.getAlgorithm();
        // TODO - any way to check hash bit size?
        return (keyAlgorithm.equals("RSA") && key instanceof RSAPublicKey);
    }

    public static boolean isESAlgorithm(String alg) {
        if (alg == null) {
            return false;
        }
        Matcher m = ESA_PATTERN.matcher(alg);
        return m.matches();
    }

    public static boolean isValidECPublicKey(String supportedSigAlg, Key key) {
        if (!("EC".equals(key.getAlgorithm()) && key instanceof ECPublicKey)) {
            return false;
        }
        return isValidECKeyParameters(supportedSigAlg, (ECPublicKey) key);
    }

    static boolean isValidECKeyParameters(String supportedSigAlg, ECKey key) {
        ECParameterSpec params = key.getParams();
        int fieldSize = params.getCurve().getField().getFieldSize();
        if (tc.isDebugEnabled()) {
            Tr.debug(tc, "Comparing supported algorithm [" + supportedSigAlg + "] against key field size [" + fieldSize + "]");
        }
        int supportedAlgKeySize = getHashSizeFromAlgorithm(supportedSigAlg);
        if (fieldSize == 521) {
            // Special case
            return supportedAlgKeySize == 512;
        }
        return (supportedAlgKeySize == fieldSize);
    }

    /**
     * Extracts the hash size from algorithm strings such as RS256, HS384, or ES512.
     */
    @FFDCIgnore(Exception.class)
    public static int getHashSizeFromAlgorithm(String algorithm) {
        int hashSize = UNKNOWN_HASH_SIZE;
        Matcher algMatcher = ALG_PATTERN.matcher(algorithm);
        if (!algMatcher.matches()) {
            if (tc.isDebugEnabled()) {
                Tr.debug(tc, "Algorithm [" + algorithm + "] did not match expected regex " + ALG_PATTERN.toString());
            }
            return hashSize;
        }
        String hashSizeString = algMatcher.group(1);
        try {
            hashSize = Integer.parseInt(hashSizeString);
        } catch (Exception e) {
            if (tc.isDebugEnabled()) {
                Tr.debug(tc, "Caught exception parsing hash size string [" + hashSizeString + "]: " + e);
            }
            return hashSize;
        }
        return hashSize;
    }

    public static boolean isPrivateKeyValidType(Key key, String supportedSigAlg) {
        if (key == null || supportedSigAlg == null) {
            // Rely on caller to do the appropriate checks if the key or algorithm is null
            return true;
        }
        if (isRSAlgorithm(supportedSigAlg)) {
            return isValidRSAPrivateKey(key);
        } else if (isESAlgorithm(supportedSigAlg)) {
            return isValidECPrivateKey(supportedSigAlg, key);
        } else if (isMlDsaAlgorithm(supportedSigAlg)) {
            return isValidMlDsaPrivateKey(supportedSigAlg, key);
        }
        if (tc.isDebugEnabled()) {
            Tr.debug(tc, "Did not find matching algorithm support for [" + supportedSigAlg + "]");
        }
        return false;
    }

    public static boolean isValidRSAPrivateKey(Key key) {
        String keyAlgorithm = key.getAlgorithm();
        // TODO - any way to check hash bit size?
        return (keyAlgorithm.equals("RSA") && key instanceof RSAPrivateKey);
    }

    public static boolean isValidECPrivateKey(String supportedSigAlg, Key key) {
        if (!("EC".equals(key.getAlgorithm()) && key instanceof ECPrivateKey)) {
            return false;
        }
        return isValidECKeyParameters(supportedSigAlg, (ECPrivateKey) key);
    }

    public static boolean isMlDsaAlgorithm(String alg) {
        if (alg == null) {
            return false;
        }
        Matcher m = MLDSA_PATTERN.matcher(alg);
        return m.matches();
    }

    public static boolean isValidMlDsaPublicKey(String supportedSigAlg, Key key) {
        if (key == null || !(key instanceof java.security.PublicKey)) {
            return false;
        }
        String keyAlgorithm = key.getAlgorithm();
        if (keyAlgorithm == null) {
            return false;
        }
        return isMlDsaKeyAlgorithm(keyAlgorithm, supportedSigAlg);
    }

    public static boolean isValidMlDsaPrivateKey(String supportedSigAlg, Key key) {
        if (key == null || !(key instanceof java.security.PrivateKey)) {
            return false;
        }
        String keyAlgorithm = key.getAlgorithm();
        if (keyAlgorithm == null) {
            return false;
        }
        return isMlDsaKeyAlgorithm(keyAlgorithm, supportedSigAlg);
    }

    private static boolean isMlDsaKeyAlgorithm(String keyAlgorithm, String supportedSigAlg) {
        String keyAlgUpper = keyAlgorithm.toUpperCase();
        if (keyAlgUpper.equals("ML-DSA") || keyAlgUpper.equals("MLDSA")) {
            return true;
        }
        String sigAlgUpper = supportedSigAlg != null ? supportedSigAlg.toUpperCase() : "";
        if (keyAlgUpper.equals(sigAlgUpper)) {
            return true;
        }
        return keyAlgUpper.replace("-", "").equals(sigAlgUpper.replace("-", ""));
    }

    public static boolean isRSAEncryptionAlgorithm(String alg) {
        if (alg == null) {
            return false;
        }
        Matcher m = RSA_ENC_PATTERN.matcher(alg);
        return m.matches();
    }

    public static boolean isECEncryptionAlgorithm(String alg) {
        if (alg == null) {
            return false;
        }
        Matcher m = EC_ENC_PATTERN.matcher(alg);
        return m.matches();
    }

}
