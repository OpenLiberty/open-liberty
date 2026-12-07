package org.jose4j.jws;

import org.jose4j.jwk.AlgorithmKeyPairJsonWebKey;
import org.jose4j.keys.MlDsaKeyUtil;
import org.jose4j.lang.InvalidKeyException;

import java.security.PrivateKey;
import java.security.PublicKey;

/**
 * ML-DSA-44, ML-DSA-65, and ML-DSA-87 JWS algorithms from RFC 9964.
 * The context string is always empty and HashML-DSA is not supported.
 */
public class MlDsaAlgorithm extends BaseSignatureAlgorithm
{
    public MlDsaAlgorithm(String id)
    {
        super(id, id, AlgorithmKeyPairJsonWebKey.KEY_TYPE);
    }

    @Override
    public void validatePrivateKey(PrivateKey privateKey) throws InvalidKeyException
    {
        validateKeyAlgorithm(privateKey.getAlgorithm());
    }

    @Override
    public void validatePublicKey(PublicKey publicKey) throws InvalidKeyException
    {
        validateKeyAlgorithm(publicKey.getAlgorithm());
    }

    private void validateKeyAlgorithm(String keyAlgorithm) throws InvalidKeyException
    {
        if (!MlDsaKeyUtil.isKeyAlgorithmCompatible(keyAlgorithm, getAlgorithmIdentifier()))
        {
            throw new InvalidKeyException("The key (algorithm=" + keyAlgorithm + ") is not valid for " + getAlgorithmIdentifier());
        }
    }

    public static class MlDsa44 extends MlDsaAlgorithm
    {
        public MlDsa44()
        {
            super(AlgorithmIdentifiers.ML_DSA_44);
        }
    }

    public static class MlDsa65 extends MlDsaAlgorithm
    {
        public MlDsa65()
        {
            super(AlgorithmIdentifiers.ML_DSA_65);
        }
    }

    public static class MlDsa87 extends MlDsaAlgorithm
    {
        public MlDsa87()
        {
            super(AlgorithmIdentifiers.ML_DSA_87);
        }
    }
}
