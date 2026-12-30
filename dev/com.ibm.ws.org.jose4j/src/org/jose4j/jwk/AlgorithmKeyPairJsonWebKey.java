package org.jose4j.jwk;

import org.jose4j.base64url.Base64Url;
import org.jose4j.keys.MlDsaKeyUtil;
import org.jose4j.lang.InvalidKeyException;
import org.jose4j.lang.JoseException;
import org.jose4j.lang.UncheckedJoseException;

import java.security.PublicKey;
import java.util.Map;

/**
 * The Algorithm Key Pair (AKP) JWK key type from RFC 9964, which is used to represent ML-DSA keys.
 * The "alg" parameter is required, "pub" holds the public key, and "priv" holds the private key,
 * which for ML-DSA is the 32 byte seed.
 */
public class AlgorithmKeyPairJsonWebKey extends PublicJsonWebKey
{
    public static final String KEY_TYPE = "AKP";
    public static final String PUBLIC_KEY_MEMBER_NAME = "pub";
    public static final String PRIVATE_KEY_MEMBER_NAME = "priv";

    public AlgorithmKeyPairJsonWebKey(PublicKey publicKey)
    {
        super(publicKey);
        if (!MlDsaKeyUtil.isMlDsaKeyAlgorithm(publicKey.getAlgorithm()))
        {
            throw new UncheckedJoseException("Unable to create an AKP JWK from a " + publicKey.getAlgorithm() + " key.");
        }
        setAlgorithm(MlDsaKeyUtil.algorithmIdentifier(publicKey));
    }

    public AlgorithmKeyPairJsonWebKey(Map<String, Object> params) throws JoseException
    {
        this(params, null);
    }

    public AlgorithmKeyPairJsonWebKey(Map<String, Object> params, String jcaProvider) throws JoseException
    {
        super(params, jcaProvider);

        String algorithm = getString(params, ALGORITHM_PARAMETER, true);
        if (!MlDsaKeyUtil.isMlDsaAlgorithm(algorithm))
        {
            throw new InvalidKeyException("\"" + algorithm + "\" is an unknown or unsupported value of the \"alg\" parameter for the AKP key type.");
        }

        MlDsaKeyUtil keyUtil = keyUtil();
        byte[] pub = Base64Url.decode(getString(params, PUBLIC_KEY_MEMBER_NAME, true));
        key = keyUtil.publicKey(pub);

        checkForBareKeyCertMismatch();

        if (params.containsKey(PRIVATE_KEY_MEMBER_NAME))
        {
            byte[] priv = Base64Url.decode(getString(params, PRIVATE_KEY_MEMBER_NAME, false));
            privateKey = keyUtil.privateKey(priv);
        }

        removeFromOtherParams(PUBLIC_KEY_MEMBER_NAME, PRIVATE_KEY_MEMBER_NAME);
    }

    @Override
    public String getKeyType()
    {
        return KEY_TYPE;
    }

    @Override
    protected String produceThumbprintHashInput()
    {
        // RFC 9964 section 6, the required members in lexicographic order
        String template = "{\"alg\":\"%s\",\"kty\":\"AKP\",\"pub\":\"%s\"}";
        return String.format(template, getAlgorithm(), Base64Url.encode(MlDsaKeyUtil.rawPublicKey(key)));
    }

    @Override
    protected void fillPublicTypeSpecificParams(Map<String, Object> params)
    {
        params.put(PUBLIC_KEY_MEMBER_NAME, Base64Url.encode(MlDsaKeyUtil.rawPublicKey(key)));
    }

    @Override
    protected void fillPrivateTypeSpecificParams(Map<String, Object> params)
    {
        if (privateKey != null)
        {
            byte[] seed = MlDsaKeyUtil.rawSeed(privateKey);
            if (seed == null)
            {
                throw new UncheckedJoseException("Unable to get the seed from the " + getAlgorithm() +
                        " private key, which is needed to represent it as the \"priv\" member of an AKP JWK.");
            }
            params.put(PRIVATE_KEY_MEMBER_NAME, Base64Url.encode(seed));
        }
    }

    private MlDsaKeyUtil keyUtil()
    {
        return new MlDsaKeyUtil(getAlgorithm(), jcaProvider, null);
    }
}
