package games.moisoni.google_iab;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.BillingTestObjects;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.UnfetchedProduct;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.PrivateKey;
import java.security.Signature;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

final class TestBillingFixtures {

    // Play Billing JSON uses 0 for PURCHASED and 4 for PENDING (Purchase.getPurchaseState maps 4 -> PENDING, else PURCHASED)
    static final int JSON_STATE_PURCHASED = 0;
    static final int JSON_STATE_PENDING = 4;

    private TestBillingFixtures() {
    }

    static BillingResult billingResult(int responseCode) {
        return billingResult(responseCode, "");
    }

    static BillingResult billingResult(int responseCode, String debugMessage) {
        return BillingResult.newBuilder()
                .setResponseCode(responseCode)
                .setDebugMessage(debugMessage)
                .build();
    }

    static ProductDetails inAppProduct(String productId) {
        return inAppProduct(productId, productId + " (Test App)", productId, "Description for " + productId, "$1.99", 1990000L, "USD");
    }

    static ProductDetails inAppProduct(String productId, String title, String name, String description,
                                       String formattedPrice, long priceAmountMicros, String currencyCode) {
        try {
            JSONObject offer = new JSONObject()
                    .put("formattedPrice", formattedPrice)
                    .put("priceAmountMicros", priceAmountMicros)
                    .put("priceCurrencyCode", currencyCode);
            JSONObject json = new JSONObject()
                    .put("productId", productId)
                    .put("type", BillingClient.ProductType.INAPP)
                    .put("title", title)
                    .put("name", name)
                    .put("description", description)
                    .put("packageName", "games.moisoni.test")
                    .put("oneTimePurchaseOfferDetails", offer);
            return BillingTestObjects.productDetailsFromJson(json.toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static ProductDetails subscriptionProduct(String productId, List<JSONObject> offers) {
        return subscriptionProduct(productId, productId + " (Test App)", productId, "Subscription " + productId, offers);
    }

    static ProductDetails subscriptionProduct(String productId, String title, String name, String description,
                                              List<JSONObject> offers) {
        try {
            JSONArray offerArray = new JSONArray();
            for (JSONObject offer : offers) {
                offerArray.put(offer);
            }
            JSONObject json = new JSONObject()
                    .put("productId", productId)
                    .put("type", BillingClient.ProductType.SUBS)
                    .put("title", title)
                    .put("name", name)
                    .put("description", description)
                    .put("packageName", "games.moisoni.test")
                    .put("subscriptionOfferDetails", offerArray);
            return BillingTestObjects.productDetailsFromJson(json.toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static JSONObject subscriptionOffer(@Nullable String offerId, String offerToken,
                                        List<String> offerTags, List<JSONObject> pricingPhases) {
        try {
            JSONObject offer = new JSONObject()
                    .put("basePlanId", "monthly-base")
                    .put("offerIdToken", offerToken);
            if (offerId != null) {
                offer.put("offerId", offerId);
            }
            JSONArray tags = new JSONArray();
            for (String tag : offerTags) {
                tags.put(tag);
            }
            offer.put("offerTags", tags);
            JSONArray phases = new JSONArray();
            for (JSONObject phase : pricingPhases) {
                phases.put(phase);
            }
            offer.put("pricingPhases", phases);
            return offer;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static JSONObject pricingPhase(String formattedPrice, long priceAmountMicros,
                                   String billingPeriod, int billingCycleCount, int recurrenceMode) {
        try {
            return new JSONObject()
                    .put("formattedPrice", formattedPrice)
                    .put("priceAmountMicros", priceAmountMicros)
                    .put("priceCurrencyCode", "USD")
                    .put("billingPeriod", billingPeriod)
                    .put("billingCycleCount", billingCycleCount)
                    .put("recurrenceMode", recurrenceMode);
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static ProductDetails defaultSubscriptionProduct(String productId) {
        JSONObject basePhase = pricingPhase("$4.99", 4990000L, "P1M", 0,
                ProductDetails.RecurrenceMode.INFINITE_RECURRING);
        JSONObject baseOffer = subscriptionOffer(null, "token-base",
                Collections.singletonList("standard"), Collections.singletonList(basePhase));
        JSONObject trialPhase = pricingPhase("Free", 0L, "P1W", 1,
                ProductDetails.RecurrenceMode.FINITE_RECURRING);
        JSONObject trialOffer = subscriptionOffer("free-trial", "token-trial",
                Collections.singletonList("trial"), java.util.Arrays.asList(trialPhase, basePhase));
        return subscriptionProduct(productId, java.util.Arrays.asList(baseOffer, trialOffer));
    }

    static UnfetchedProduct unfetchedInAppNotFound() {
        try {
            JSONObject json = new JSONObject()
                    .put("productId", "missing_item")
                    .put("type", BillingClient.ProductType.INAPP)
                    .put("statusCode", UnfetchedProduct.StatusCode.PRODUCT_NOT_FOUND);
            return BillingTestObjects.unfetchedProductFromJson(json.toString());
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static Purchase purchase(String productId, String purchaseToken, int jsonPurchaseState,
                             boolean acknowledged, boolean autoRenewing) {
        try {
            JSONObject json = new JSONObject()
                    .put("orderId", "GPA.1234-" + purchaseToken)
                    .put("packageName", "games.moisoni.test")
                    .put("productId", productId)
                    .put("purchaseTime", 1700000000000L)
                    .put("purchaseState", jsonPurchaseState)
                    .put("purchaseToken", purchaseToken)
                    .put("acknowledged", acknowledged)
                    .put("autoRenewing", autoRenewing)
                    .put("quantity", 1)
                    .put("developerPayload", "payload");
            return new Purchase(json.toString(), "sig");
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static Purchase signedPurchase(String productId, String purchaseToken, @NonNull PrivateKey privateKey) {
        try {
            JSONObject json = new JSONObject()
                    .put("orderId", "GPA.1234-" + purchaseToken)
                    .put("packageName", "games.moisoni.test")
                    .put("productId", productId)
                    .put("purchaseTime", 1700000000000L)
                    .put("purchaseState", JSON_STATE_PURCHASED)
                    .put("purchaseToken", purchaseToken)
                    .put("acknowledged", false)
                    .put("autoRenewing", false)
                    .put("quantity", 1);
            String payload = json.toString();
            return new Purchase(payload, sign(payload, privateKey));
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static Purchase multiProductPurchase(List<JSONObject> products, String purchaseToken) {
        try {
            JSONArray productsArray = new JSONArray();
            for (JSONObject p : products) {
                productsArray.put(p);
            }
            JSONObject json = new JSONObject()
                    .put("orderId", "GPA.MULTI-" + purchaseToken)
                    .put("packageName", "games.moisoni.test")
                    .put("products", productsArray)
                    .put("purchaseTime", 1700000000000L)
                    .put("purchaseState", JSON_STATE_PURCHASED)
                    .put("purchaseToken", purchaseToken)
                    .put("acknowledged", false);
            return new Purchase(json.toString(), "sig");
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static JSONObject purchaseProductEntry(String productId, @Nullable Integer quantity, @Nullable Boolean autoRenewing) {
        try {
            JSONObject obj = new JSONObject().put("productId", productId);
            if (quantity != null) {
                obj.put("quantity", quantity);
            }
            if (autoRenewing != null) {
                obj.put("autoRenewing", autoRenewing);
            }
            return obj;
        } catch (JSONException e) {
            throw new IllegalStateException(e);
        }
    }

    static KeyPair generateRsaKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static String encodePublicKey(KeyPair keyPair) {
        return Base64.getEncoder().encodeToString(keyPair.getPublic().getEncoded());
    }

    static String sign(String payload, PrivateKey privateKey) {
        try {
            Signature signer = Signature.getInstance("SHA1withRSA");
            signer.initSign(privateKey);
            signer.update(payload.getBytes(StandardCharsets.UTF_8));
            return Base64.getEncoder().encodeToString(signer.sign());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    static void installJvmBase64Decoder() {
        Security.setBase64DecoderForTest(Base64.getDecoder()::decode);
    }
}
