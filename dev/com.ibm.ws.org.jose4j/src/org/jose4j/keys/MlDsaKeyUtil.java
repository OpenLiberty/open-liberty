package org.jose4j.keys;

import org.jose4j.jws.AlgorithmIdentifiers;
import org.jose4j.lang.InvalidKeyException;
import org.jose4j.lang.JoseException;
import org.jose4j.lang.UncheckedJoseException;

import java.io.ByteArrayOutputStream;
import java.security.InvalidAlgorithmParameterException;
import java.security.Key;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.spec.AlgorithmParameterSpec;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

/**
 * Support for ML-DSA keys as used with the "AKP" JWK key type of RFC 9964.
 * The public key ("pub") is the raw FIPS 204 public key and the private key ("priv") is the 32 byte seed.
 */
public class MlDsaKeyUtil extends KeyPairUtil
{
    public static final int SEED_LENGTH = 32;

    private static final String GENERIC_ALGORITHM_NAME = "ML-DSA";

    // the 2.16.840.1.101.3.4.3.x OIDs for ML-DSA-44, -65 and -87 are the last byte of the encoded OID
    private static final ParameterSet[] PARAMETER_SETS = new ParameterSet[]
    {
        new ParameterSet(AlgorithmIdentifiers.ML_DSA_44, 0x11, 1312),
        new ParameterSet(AlgorithmIdentifiers.ML_DSA_65, 0x12, 1952),
        new ParameterSet(AlgorithmIdentifiers.ML_DSA_87, 0x13, 2592)
    };

    private static final byte[] OID_PREFIX = new byte[] {0x06, 0x09, 0x60, (byte) 0x86, 0x48, 0x01, 0x65, 0x03, 0x04, 0x03};

    private static final int TAG_INTEGER = 0x02;
    private static final int TAG_BIT_STRING = 0x03;
    private static final int TAG_OCTET_STRING = 0x04;
    private static final int TAG_SEQUENCE = 0x30;
    private static final int TAG_CONTEXT_0_PRIMITIVE = 0x80; // [0] IMPLICIT OCTET STRING, the seed

    private final ParameterSet parameterSet;

    public MlDsaKeyUtil(String algorithm)
    {
        this(algorithm, null, null);
    }

    public MlDsaKeyUtil(String algorithm, String provider, SecureRandom secureRandom)
    {
        super(provider, secureRandom);
        parameterSet = parameterSetFor(algorithm);
        if (parameterSet == null)
        {
            throw new IllegalArgumentException("\"" + algorithm + "\" is not a known ML-DSA algorithm.");
        }
    }

    @Override
    String getAlgorithm()
    {
        return parameterSet.name;
    }

    public static boolean isMlDsaAlgorithm(String algorithm)
    {
        return parameterSetFor(algorithm) != null;
    }

    /**
     * @param keyAlgorithm the value of {@link Key#getAlgorithm()}
     * @return true if it is the name of an ML-DSA key (either parameter set specific or the generic "ML-DSA")
     */
    public static boolean isMlDsaKeyAlgorithm(String keyAlgorithm)
    {
        return GENERIC_ALGORITHM_NAME.equalsIgnoreCase(keyAlgorithm) || isMlDsaAlgorithm(keyAlgorithm);
    }

    /**
     * @param keyAlgorithm the value of {@link Key#getAlgorithm()}
     * @param algorithm one of ML-DSA-44, ML-DSA-65, or ML-DSA-87
     * @return true if a key with the given key algorithm name can be used with the given algorithm
     */
    public static boolean isKeyAlgorithmCompatible(String keyAlgorithm, String algorithm)
    {
        return algorithm.equalsIgnoreCase(keyAlgorithm) || GENERIC_ALGORITHM_NAME.equalsIgnoreCase(keyAlgorithm);
    }

    public static int publicKeyLength(String algorithm)
    {
        return requireParameterSet(algorithm).publicKeyLength;
    }

    /**
     * Determine the ML-DSA algorithm identifier of a public key, from its algorithm name or,
     * when that is generic, from the size of the public key.
     */
    public static String algorithmIdentifier(PublicKey publicKey)
    {
        ParameterSet byName = parameterSetFor(publicKey.getAlgorithm());
        if (byName != null)
        {
            return byName.name;
        }

        int length = rawPublicKey(publicKey).length;
        for (ParameterSet ps : PARAMETER_SETS)
        {
            if (ps.publicKeyLength == length)
            {
                return ps.name;
            }
        }
        throw new UncheckedJoseException("Unable to determine the ML-DSA parameter set from public key of " + length + " bytes.");
    }

    public PublicKey publicKey(byte[] rawPublicKey) throws JoseException
    {
        if (rawPublicKey.length != parameterSet.publicKeyLength)
        {
            throw new InvalidKeyException("An " + parameterSet.name + " public key must be " + parameterSet.publicKeyLength +
                    " bytes but the \"pub\" value is " + rawPublicKey.length + " bytes.");
        }

        ByteArrayOutputStream algId = new ByteArrayOutputStream();
        writeTlv(algId, TAG_SEQUENCE, oid());

        ByteArrayOutputStream bitString = new ByteArrayOutputStream();
        bitString.write(0); // no unused bits
        bitString.write(rawPublicKey, 0, rawPublicKey.length);

        ByteArrayOutputStream spki = new ByteArrayOutputStream();
        spki.write(algId.toByteArray(), 0, algId.size());
        writeTlv(spki, TAG_BIT_STRING, bitString.toByteArray());

        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        writeTlv(encoded, TAG_SEQUENCE, spki.toByteArray());

        try
        {
            return getKeyFactory().generatePublic(new X509EncodedKeySpec(encoded.toByteArray()));
        }
        catch (InvalidKeySpecException e)
        {
            throw new InvalidKeyException("Invalid " + parameterSet.name + " public key: " + e, e);
        }
    }

    public PrivateKey privateKey(byte[] seed) throws JoseException
    {
        if (seed.length != SEED_LENGTH)
        {
            throw new InvalidKeyException("An ML-DSA private key (seed) must be " + SEED_LENGTH +
                    " bytes but the \"priv\" value is " + seed.length + " bytes.");
        }

        // PKCS#8 PrivateKeyInfo with the seed only choice of ML-DSA-PrivateKey ([0] IMPLICIT OCTET STRING) from RFC 9881
        ByteArrayOutputStream privateKeyChoice = new ByteArrayOutputStream();
        writeTlv(privateKeyChoice, TAG_CONTEXT_0_PRIMITIVE, seed);

        ByteArrayOutputStream info = new ByteArrayOutputStream();
        writeTlv(info, TAG_INTEGER, new byte[] {0});
        writeTlv(info, TAG_SEQUENCE, oid());
        writeTlv(info, TAG_OCTET_STRING, privateKeyChoice.toByteArray());

        ByteArrayOutputStream encoded = new ByteArrayOutputStream();
        writeTlv(encoded, TAG_SEQUENCE, info.toByteArray());

        try
        {
            return getKeyFactory().generatePrivate(new PKCS8EncodedKeySpec(encoded.toByteArray()));
        }
        catch (InvalidKeySpecException e)
        {
            throw new InvalidKeyException("Invalid " + parameterSet.name + " private key: " + e, e);
        }
    }

    /**
     * Generates a key pair. RFC 9964 represents the private key as the seed so the provider needs to
     * make the seed available in the encoding of the private key (BouncyCastle does, other providers might not).
     */
    public KeyPair generateKeyPair() throws JoseException
    {
        KeyPairGenerator keyGenerator = getKeyPairGenerator();
        try
        {
            AlgorithmParameterSpec spec;
            try
            {
                Class<?> clazz = Class.forName("java.security.spec.NamedParameterSpec");
                spec = (AlgorithmParameterSpec) clazz.getConstructor(String.class).newInstance(parameterSet.name);
            }
            catch (Exception | NoClassDefFoundError e)
            {
                throw new JoseException("Unable to create " + parameterSet.name + " key pair: " + e, e);
            }

            if (secureRandom == null)
            {
                keyGenerator.initialize(spec);
            }
            else
            {
                keyGenerator.initialize(spec, secureRandom);
            }
            KeyPair keyPair = keyGenerator.generateKeyPair();
            if (rawSeed(keyPair.getPrivate()) == null)
            {
                throw new JoseException("The " + keyGenerator.getProvider().getName() + " provider does not make the seed of a generated " +
                        parameterSet.name + " private key available, which is required to represent it as an AKP JWK. Use a provider that does (e.g. BouncyCastle).");
            }
            return keyPair;
        }
        catch (InvalidAlgorithmParameterException e)
        {
            throw new JoseException("Unable to create " + parameterSet.name + " key pair: " + e, e);
        }
    }

    /**
     * @return the raw (FIPS 204 pkEncode) public key extracted from the X.509 SubjectPublicKeyInfo encoding of the key
     */
    public static byte[] rawPublicKey(Key publicKey)
    {
        byte[] encoded = publicKey.getEncoded();
        if (encoded == null)
        {
            throw new UncheckedJoseException("The ML-DSA public key does not support encoding so the raw public key cannot be obtained.");
        }

        try
        {
            int[] spki = readTlv(encoded, 0, TAG_SEQUENCE);
            int[] algId = readTlv(encoded, spki[1], TAG_SEQUENCE);
            int[] bitString = readTlv(encoded, algId[1] + algId[2], TAG_BIT_STRING);
            if (bitString[2] < 1 || encoded[bitString[1]] != 0)
            {
                throw new IllegalArgumentException("unexpected unused bits in public key BIT STRING");
            }
            return Arrays.copyOfRange(encoded, bitString[1] + 1, bitString[1] + bitString[2]);
        }
        catch (IllegalArgumentException e)
        {
            throw new UncheckedJoseException("Unable to get the raw ML-DSA public key from its encoding: " + e, e);
        }
    }

    /**
     * @return the 32 byte seed if it can be obtained from the PKCS#8 encoding of the private key, or null if it cannot
     * (some providers only encode the expanded form of the private key, from which the seed cannot be recovered)
     */
    public static byte[] rawSeed(PrivateKey privateKey)
    {
        byte[] encoded = privateKey.getEncoded();
        if (encoded == null)
        {
            return null;
        }

        try
        {
            int[] info = readTlv(encoded, 0, TAG_SEQUENCE);
            int[] version = readTlv(encoded, info[1], TAG_INTEGER);
            int[] algId = readTlv(encoded, version[1] + version[2], TAG_SEQUENCE);
            int[] privateKeyOctets = readTlv(encoded, algId[1] + algId[2], TAG_OCTET_STRING);

            int offset = privateKeyOctets[1];
            int tag = encoded[offset] & 0xff;
            if (tag == TAG_OCTET_STRING) // some providers wrap the choice in an additional OCTET STRING
            {
                offset = readTlv(encoded, offset, TAG_OCTET_STRING)[1];
                tag = encoded[offset] & 0xff;
            }
            if (tag == TAG_CONTEXT_0_PRIMITIVE) // seed
            {
                return seedAt(encoded, offset, TAG_CONTEXT_0_PRIMITIVE);
            }
            else if (tag == TAG_SEQUENCE) // both: seed followed by the expanded key
            {
                int[] both = readTlv(encoded, offset, TAG_SEQUENCE);
                return seedAt(encoded, both[1], TAG_OCTET_STRING);
            }
            return null; // expandedKey only
        }
        catch (IllegalArgumentException e)
        {
            return null;
        }
    }

    private static byte[] seedAt(byte[] encoded, int offset, int expectedTag)
    {
        int[] seed = readTlv(encoded, offset, expectedTag);
        return seed[2] == SEED_LENGTH ? Arrays.copyOfRange(encoded, seed[1], seed[1] + seed[2]) : null;
    }

    private byte[] oid()
    {
        byte[] oid = Arrays.copyOf(OID_PREFIX, OID_PREFIX.length + 1);
        oid[OID_PREFIX.length] = (byte) parameterSet.oidLastByte;
        return oid;
    }

    private static ParameterSet parameterSetFor(String algorithm)
    {
        for (ParameterSet ps : PARAMETER_SETS)
        {
            if (ps.name.equalsIgnoreCase(algorithm))
            {
                return ps;
            }
        }
        return null;
    }

    private static ParameterSet requireParameterSet(String algorithm)
    {
        ParameterSet ps = parameterSetFor(algorithm);
        if (ps == null)
        {
            throw new IllegalArgumentException("\"" + algorithm + "\" is not a known ML-DSA algorithm.");
        }
        return ps;
    }

    private static void writeTlv(ByteArrayOutputStream out, int tag, byte[] value)
    {
        out.write(tag);
        int length = value.length;
        if (length < 0x80)
        {
            out.write(length);
        }
        else if (length <= 0xff)
        {
            out.write(0x81);
            out.write(length);
        }
        else
        {
            out.write(0x82);
            out.write(length >> 8);
            out.write(length & 0xff);
        }
        out.write(value, 0, length);
    }

    /**
     * Reads a DER tag and length at the offset.
     * @return int array of {tag, offset of the value, length of the value}
     */
    private static int[] readTlv(byte[] der, int offset, int expectedTag)
    {
        if (offset + 2 > der.length)
        {
            throw new IllegalArgumentException("truncated DER");
        }
        int tag = der[offset] & 0xff;
        if (tag != expectedTag)
        {
            throw new IllegalArgumentException("unexpected DER tag " + tag + " (expected " + expectedTag + ")");
        }
        int length = der[offset + 1] & 0xff;
        int valueOffset = offset + 2;
        if (length >= 0x80)
        {
            int numLengthBytes = length & 0x7f;
            if (numLengthBytes < 1 || numLengthBytes > 3 || valueOffset + numLengthBytes > der.length)
            {
                throw new IllegalArgumentException("unsupported DER length");
            }
            length = 0;
            for (int i = 0; i < numLengthBytes; i++)
            {
                length = (length << 8) | (der[valueOffset++] & 0xff);
            }
        }
        if (length < 0 || valueOffset + length > der.length)
        {
            throw new IllegalArgumentException("truncated DER");
        }
        return new int[] {tag, valueOffset, length};
    }

    private static class ParameterSet
    {
        final String name;
        final int oidLastByte;
        final int publicKeyLength;

        ParameterSet(String name, int oidLastByte, int publicKeyLength)
        {
            this.name = name;
            this.oidLastByte = oidLastByte;
            this.publicKeyLength = publicKeyLength;
        }
    }
}
