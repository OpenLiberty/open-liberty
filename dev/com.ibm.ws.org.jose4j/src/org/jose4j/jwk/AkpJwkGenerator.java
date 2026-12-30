package org.jose4j.jwk;

import org.jose4j.keys.MlDsaKeyUtil;
import org.jose4j.lang.JoseException;

import java.security.KeyPair;
import java.security.SecureRandom;

/**
 * Generates AKP (RFC 9964) JWKs for the ML-DSA algorithms.
 */
public class AkpJwkGenerator
{
    /**
     * @param algorithm one of ML-DSA-44, ML-DSA-65, or ML-DSA-87
     */
    public static AlgorithmKeyPairJsonWebKey generateJwk(String algorithm) throws JoseException
    {
        return generateJwk(algorithm, null, null);
    }

    public static AlgorithmKeyPairJsonWebKey generateJwk(String algorithm, String provider, SecureRandom secureRandom) throws JoseException
    {
        if (!MlDsaKeyUtil.isMlDsaAlgorithm(algorithm))
        {
            throw new IllegalArgumentException("Cannot create AKP JWK. The algorithm \"" + algorithm + "\" is unknown or unsupported.");
        }

        KeyPair kp = new MlDsaKeyUtil(algorithm, provider, secureRandom).generateKeyPair();
        AlgorithmKeyPairJsonWebKey jwk = (AlgorithmKeyPairJsonWebKey) PublicJsonWebKey.Factory.newPublicJwk(kp.getPublic());
        jwk.setPrivateKey(kp.getPrivate());
        return jwk;
    }
}
