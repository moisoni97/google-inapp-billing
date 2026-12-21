package games.moisoni.google_iab;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.IOException;
import java.security.KeyPair;
import java.security.PublicKey;
import java.util.Base64;

public class SecurityTest {

    private KeyPair keyPair;
    private String encodedPublicKey;
    private PublicKey publicKey;

    @Before
    public void setUp() throws IOException {
        TestBillingFixtures.installJvmBase64Decoder();
        keyPair = TestBillingFixtures.generateRsaKeyPair();
        encodedPublicKey = TestBillingFixtures.encodePublicKey(keyPair);
        publicKey = Security.generatePublicKey(encodedPublicKey);
    }

    @After
    public void tearDown() {
        Security.resetBase64DecoderForTest();
    }

    @Test
    public void verifyPurchase_validSha1WithRsaSignature_returnsTrue() {
        String payload = "{\"productId\":\"coins_100\",\"purchaseToken\":\"tok_1\"}";
        String signature = TestBillingFixtures.sign(payload, keyPair.getPrivate());

        assertTrue(Security.verifyPurchase(publicKey, payload, signature, false));
        assertTrue(Security.verifyPurchase(publicKey, payload, signature, true));
    }

    @Test
    public void verifyPurchase_tamperedPayload_returnsFalse() {
        String payload = "{\"productId\":\"coins_100\",\"purchaseToken\":\"tok_1\"}";
        String signature = TestBillingFixtures.sign(payload, keyPair.getPrivate());

        String tampered = "{\"productId\":\"coins_999\",\"purchaseToken\":\"tok_1\"}";
        assertFalse(Security.verifyPurchase(publicKey, tampered, signature, true));
    }

    @Test
    public void verifyPurchase_wrongPublicKey_returnsFalse() throws IOException {
        KeyPair otherKeyPair = TestBillingFixtures.generateRsaKeyPair();
        PublicKey otherPublicKey = Security.generatePublicKey(TestBillingFixtures.encodePublicKey(otherKeyPair));
        String payload = "{\"productId\":\"coins_100\",\"purchaseToken\":\"tok_1\"}";
        String signature = TestBillingFixtures.sign(payload, keyPair.getPrivate());

        assertFalse(Security.verifyPurchase(otherPublicKey, payload, signature, true));
    }

    @Test
    public void verifyPurchase_malformedBase64Signature_returnsFalseWithoutThrowing() {
        String payload = "{\"productId\":\"coins_100\"}";

        assertFalse(Security.verifyPurchase(publicKey, payload, "not!valid!base64@@@", true));
        assertFalse(Security.verifyPurchase(publicKey, payload, Base64.getEncoder().encodeToString("short".getBytes()), true));
    }

    @Test
    public void generatePublicKey_malformedOrInvalidKey_throwsIoException() {
        assertGenerateKeyThrows("not!valid!base64@@@");
        assertGenerateKeyThrows(Base64.getEncoder().encodeToString("not-an-x509-key".getBytes()));
        assertGenerateKeyThrows("");
        assertGenerateKeyThrows(null);
    }

    @Test
    public void verifyPurchase_nullOrEmptyInputs_returnsFalseWithoutThrowing() {
        String payload = "{\"productId\":\"coins_100\"}";
        String signature = TestBillingFixtures.sign(payload, keyPair.getPrivate());

        assertFalse(Security.verifyPurchase(null, payload, signature, true));
        assertFalse(Security.verifyPurchase(publicKey, null, signature, true));
        assertFalse(Security.verifyPurchase(publicKey, "", signature, true));
        assertFalse(Security.verifyPurchase(publicKey, payload, null, true));
        assertFalse(Security.verifyPurchase(publicKey, payload, "", true));
        assertFalse(Security.verifyPurchase(null, null, null, false));
    }

    @Test
    public void generatePublicKey_reusedAcrossMultiplePayloads_verifiesConsistently() throws IOException {
        PublicKey reusedKey = Security.generatePublicKey(encodedPublicKey);
        assertNotNull(reusedKey);

        String payload1 = "{\"productId\":\"item_a\",\"purchaseToken\":\"t1\"}";
        String payload2 = "{\"productId\":\"item_b\",\"purchaseToken\":\"t2\"}";
        String sig1 = TestBillingFixtures.sign(payload1, keyPair.getPrivate());
        String sig2 = TestBillingFixtures.sign(payload2, keyPair.getPrivate());

        assertTrue(Security.verifyPurchase(reusedKey, payload1, sig1, false));
        assertFalse(Security.verifyPurchase(reusedKey, payload1, sig2, false));
        assertTrue(Security.verifyPurchase(reusedKey, payload2, sig2, false));
        assertFalse(Security.verifyPurchase(reusedKey, payload2, sig1, false));
        assertFalse(Security.verifyPurchase(reusedKey, payload2 + " ", sig2, false));
    }

    private void assertGenerateKeyThrows(String invalidKey) {
        try {
            Security.generatePublicKey(invalidKey);
            fail("Expected IOException for key: " + invalidKey);
        } catch (IOException expected) {
            // Expected failure path
        }
    }
}
