package games.moisoni.google_iab;

import android.util.Base64;
import android.util.Log;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.KeyFactory;
import java.security.NoSuchAlgorithmException;
import java.security.PublicKey;
import java.security.Signature;
import java.security.SignatureException;
import java.security.spec.InvalidKeySpecException;
import java.security.spec.X509EncodedKeySpec;

/**
 * Security-related methods. For a secure implementation, all of this code should be implemented on
 * a server that communicates with the application on the device.
 */
class Security {
    static final private String TAG = "IABUtil/Security";
    static final private String KEY_FACTORY_ALGORITHM = "RSA";
    static final private String SIGNATURE_ALGORITHM = "SHA1withRSA";

    interface Base64Decoder {
        byte[] decode(String input);
    }

    private static final Base64Decoder DEFAULT_BASE64_DECODER =
            input -> Base64.decode(input, Base64.DEFAULT);

    private static volatile Base64Decoder base64Decoder = DEFAULT_BASE64_DECODER;

    static void setBase64DecoderForTest(Base64Decoder decoder) {
        base64Decoder = decoder != null ? decoder : DEFAULT_BASE64_DECODER;
    }

    static void resetBase64DecoderForTest() {
        base64Decoder = DEFAULT_BASE64_DECODER;
    }

    private static boolean isEmpty(String value) {
        return value == null || value.isEmpty();
    }

    /**
     * Verifies that the data was signed with the given signature using a pre-decoded public key.
     *
     * @param publicKey  the decoded RSA public key to use for verifying
     * @param signedData the signed JSON string (signed, not encrypted)
     * @param signature  the signature for the data, signed with the private key
     * @param shouldLog  whether verification failures should be printed to logcat
     */
    static boolean verifyPurchase(PublicKey publicKey, String signedData, String signature, boolean shouldLog) {
        if (publicKey == null || isEmpty(signedData) || isEmpty(signature)) {
            if (shouldLog) Log.w(TAG, "Purchase verification failed: missing data.");
            return false;
        }
        return verify(publicKey, signedData, signature, shouldLog);
    }

    /**
     * Generates a PublicKey instance from a string containing the Base64-encoded public key.
     *
     * @param encodedPublicKey Base64-encoded public key
     * @throws IOException if encoding algorithm is not supported or key specification
     *                     is invalid
     */
    static PublicKey generatePublicKey(String encodedPublicKey) throws IOException {
        if (isEmpty(encodedPublicKey)) {
            throw new IOException("Encoded public key is null or empty");
        }
        try {
            byte[] decodedKey = base64Decoder.decode(encodedPublicKey);
            KeyFactory keyFactory = KeyFactory.getInstance(KEY_FACTORY_ALGORITHM);
            return keyFactory.generatePublic(new X509EncodedKeySpec(decodedKey));
        } catch (NoSuchAlgorithmException e) {
            // "RSA" is guaranteed to be available
            throw new RuntimeException(e);
        } catch (InvalidKeySpecException e) {
            // Logged by the caller, together with the rest of the verification failure
            throw new IOException("Invalid key specification: " + e);
        } catch (IllegalArgumentException e) {
            throw new IOException("Base64 decoding failed for public key: " + e);
        }
    }

    /**
     * Verifies that the signature from the server matches the computed signature on the data.
     * Returns true if the data is correctly signed.
     *
     * @param publicKey  public key associated with the developer account
     * @param signedData signed data from server
     * @param signature  server signature
     * @param shouldLog  whether verification failures should be printed to logcat
     * @return true if the data and signature match
     */
    static private boolean verify(PublicKey publicKey, String signedData, String signature, boolean shouldLog) {
        byte[] signatureBytes;
        try {
            signatureBytes = base64Decoder.decode(signature);
        } catch (IllegalArgumentException e) {
            if (shouldLog) Log.w(TAG, "Base64 decoding failed.");
            return false;
        }
        try {
            Signature signatureAlgorithm = Signature.getInstance(SIGNATURE_ALGORITHM);
            signatureAlgorithm.initVerify(publicKey);
            signatureAlgorithm.update(signedData.getBytes(StandardCharsets.UTF_8));
            if (!signatureAlgorithm.verify(signatureBytes)) {
                if (shouldLog) Log.w(TAG, "Signature verification failed...");
                return false;
            }
            return true;
        } catch (NoSuchAlgorithmException e) {
            // "RSA" is guaranteed to be available
            throw new RuntimeException(e);
        } catch (InvalidKeyException e) {
            if (shouldLog) Log.e(TAG, "Invalid key specification.");
        } catch (SignatureException e) {
            if (shouldLog) Log.e(TAG, "Signature exception.");
        }
        return false;
    }
}
