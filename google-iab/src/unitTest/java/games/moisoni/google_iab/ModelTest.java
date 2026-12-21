package games.moisoni.google_iab;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.BillingTestObjects;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;

import org.json.JSONObject;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import games.moisoni.google_iab.model.BillingResponse;
import games.moisoni.google_iab.model.ProductInfo;
import games.moisoni.google_iab.model.PurchaseInfo;
import games.moisoni.google_iab.model.SubscriptionOfferDetails;
import games.moisoni.google_iab.type.ErrorType;
import games.moisoni.google_iab.type.SkuProductType;

public class ModelTest {

    @Test
    public void productInfo_oneTimeProduct_populatesFieldsAndEmptyUnmodifiableOffers() {
        ProductDetails details = TestBillingFixtures.inAppProduct(
                "coins_100", "100 Coins (Demo)", "100 Coins", "Gives 100 coins", "€0.99", 990000L, "EUR");
        ProductInfo info = new ProductInfo(SkuProductType.CONSUMABLE, details);

        assertEquals(SkuProductType.CONSUMABLE, info.getSkuProductType());
        assertSame(details, info.getProductDetails());
        assertEquals("coins_100", info.getProduct());
        assertEquals("100 Coins (Demo)", info.getTitle());
        assertEquals("100 Coins", info.getName());
        assertEquals("Gives 100 coins", info.getDescription());
        assertEquals(BillingClient.ProductType.INAPP, info.getType());
        assertEquals("€0.99", info.getOneTimePurchaseOfferFormattedPrice());
        assertEquals(990000L, info.getOneTimePurchaseOfferPriceAmountMicros());
        assertEquals("EUR", info.getOneTimePurchaseOfferPriceCurrencyCode());
        assertTrue(info.getSubscriptionOfferDetails().isEmpty());
        assertUnmodifiable(info.getSubscriptionOfferDetails());
    }

    @Test
    public void productInfo_subscriptionProduct_populatesOffersAndUnmodifiableList() {
        ProductDetails details = TestBillingFixtures.defaultSubscriptionProduct("sub_pro");
        ProductInfo info = new ProductInfo(SkuProductType.SUBSCRIPTION, details);

        assertEquals(SkuProductType.SUBSCRIPTION, info.getSkuProductType());
        assertEquals("sub_pro", info.getProduct());
        assertEquals(BillingClient.ProductType.SUBS, info.getType());
        assertNull(info.getOneTimePurchaseOfferFormattedPrice());
        assertEquals(0L, info.getOneTimePurchaseOfferPriceAmountMicros());
        assertNull(info.getOneTimePurchaseOfferPriceCurrencyCode());

        List<SubscriptionOfferDetails> offers = info.getSubscriptionOfferDetails();
        assertEquals(2, offers.size());
        assertEquals("monthly-base", offers.get(0).getBasePlanId());
        assertNull(offers.get(0).getOfferId());
        assertEquals("token-base", offers.get(0).getOfferToken());
        assertEquals("free-trial", offers.get(1).getOfferId());
        assertEquals("token-trial", offers.get(1).getOfferToken());
        assertEquals(2, offers.get(1).getPricingPhases().size());
        assertUnmodifiable(offers);
    }

    @Test
    public void purchaseInfo_perProductQuantityAndAutoRenewing_fromProductsList() {
        Purchase purchase = TestBillingFixtures.multiProductPurchase(
                Arrays.asList(
                        TestBillingFixtures.purchaseProductEntry("coins_100", 3, false),
                        TestBillingFixtures.purchaseProductEntry("sub_pro", 1, true),
                        TestBillingFixtures.purchaseProductEntry("bonus_zero", 0, null),
                        TestBillingFixtures.purchaseProductEntry("bonus_neg", -2, null),
                        TestBillingFixtures.purchaseProductEntry("bonus_missing", null, null)
                ),
                "tok_multi"
        );

        ProductInfo coinsProductInfo = new ProductInfo(SkuProductType.CONSUMABLE, TestBillingFixtures.inAppProduct("coins_100"));
        PurchaseInfo coinsPurchase = new PurchaseInfo(coinsProductInfo, purchase);
        PurchaseInfo subPurchase = new PurchaseInfo(SkuProductType.SUBSCRIPTION, "sub_pro", purchase);
        PurchaseInfo zeroQty = new PurchaseInfo(SkuProductType.CONSUMABLE, "bonus_zero", purchase);
        PurchaseInfo negQty = new PurchaseInfo(SkuProductType.CONSUMABLE, "bonus_neg", purchase);
        PurchaseInfo missingQty = new PurchaseInfo(SkuProductType.CONSUMABLE, "bonus_missing", purchase);
        PurchaseInfo unmatchedProduct = new PurchaseInfo(SkuProductType.NON_CONSUMABLE, "not_in_list", purchase);

        assertSame(coinsProductInfo, coinsPurchase.getProductInfo());
        assertSame(purchase, coinsPurchase.getPurchase());
        assertEquals(SkuProductType.CONSUMABLE, coinsPurchase.getSkuProductType());
        assertEquals("coins_100", coinsPurchase.getProduct());
        assertEquals("tok_multi", coinsPurchase.getPurchaseToken());
        assertEquals("GPA.MULTI-tok_multi", coinsPurchase.getOrderId());
        assertEquals("games.moisoni.test", coinsPurchase.getPackageName());
        assertEquals("sig", coinsPurchase.getSignature());
        assertEquals(1700000000000L, coinsPurchase.getPurchaseTime());
        assertEquals(Purchase.PurchaseState.PURCHASED, coinsPurchase.getPurchaseState());
        assertTrue(coinsPurchase.isPurchased());
        assertFalse(coinsPurchase.isPending());
        assertFalse(coinsPurchase.isAcknowledged());
        assertEquals(3, coinsPurchase.getQuantity());
        assertFalse(coinsPurchase.isAutoRenewing());

        assertNull(subPurchase.getProductInfo());
        assertEquals(1, subPurchase.getQuantity());
        assertTrue(subPurchase.isAutoRenewing());

        // Non-positive or missing quantity must fall back to 1
        assertEquals(1, zeroQty.getQuantity());
        assertEquals(1, negQty.getQuantity());
        assertEquals(1, missingQty.getQuantity());
        assertEquals(1, unmatchedProduct.getQuantity());
        assertFalse(unmatchedProduct.isAutoRenewing());

        assertEquals(Arrays.asList("coins_100", "sub_pro", "bonus_zero", "bonus_neg", "bonus_missing"),
                coinsPurchase.getProducts());
        assertUnmodifiable(coinsPurchase.getProducts());
    }

    @Test
    public void purchaseInfo_pendingStateAndEqualsHashCode() {
        Purchase pendingPurchase = TestBillingFixtures.purchase(
                "remove_ads", "tok_1", TestBillingFixtures.JSON_STATE_PENDING, false, false);
        Purchase sameTokenPurchase = TestBillingFixtures.purchase(
                "remove_ads", "tok_1", TestBillingFixtures.JSON_STATE_PURCHASED, true, false);
        Purchase differentTokenPurchase = TestBillingFixtures.purchase(
                "remove_ads", "tok_2", TestBillingFixtures.JSON_STATE_PURCHASED, true, false);

        PurchaseInfo a = new PurchaseInfo(SkuProductType.NON_CONSUMABLE, "remove_ads", pendingPurchase);
        PurchaseInfo b = new PurchaseInfo(SkuProductType.NON_CONSUMABLE, "remove_ads", sameTokenPurchase);
        PurchaseInfo differentProduct = new PurchaseInfo(SkuProductType.NON_CONSUMABLE, "other_item", sameTokenPurchase);
        PurchaseInfo differentToken = new PurchaseInfo(SkuProductType.NON_CONSUMABLE, "remove_ads", differentTokenPurchase);

        assertTrue(a.isPending());
        assertFalse(a.isPurchased());
        assertTrue(b.isPurchased());
        assertFalse(b.isPending());

        assertEqualsContract(a, b, "tok_1");
        assertNotEquals(a, differentProduct);
        assertNotEquals(a, differentToken);
    }

    @Test
    public void subscriptionOfferDetails_unmodifiableListsAndNullTagsHandling() {
        JSONObject phaseJson = TestBillingFixtures.pricingPhase(
                "$4.99", 4990000L, "P1M", 0, ProductDetails.RecurrenceMode.INFINITE_RECURRING);
        ProductDetails.PricingPhase billingPhase = BillingTestObjects.pricingPhaseFromJson(phaseJson);

        List<String> mutableTags = new ArrayList<>(Arrays.asList("tag1", "tag2"));
        SubscriptionOfferDetails withTags = new SubscriptionOfferDetails(
                "offer_1", Collections.singletonList(billingPhase), mutableTags, "offer_tok", "base_plan");
        mutableTags.add("mutated");

        assertEquals("offer_1", withTags.getOfferId());
        assertEquals("offer_tok", withTags.getOfferToken());
        assertEquals("base_plan", withTags.getBasePlanId());
        assertEquals(Arrays.asList("tag1", "tag2"), withTags.getOfferTags());
        assertEquals(1, withTags.getPricingPhases().size());
        assertUnmodifiable(withTags.getOfferTags());
        assertUnmodifiable(withTags.getPricingPhases());

        SubscriptionOfferDetails withNulls = new SubscriptionOfferDetails(null, null, null, "tok_base", "base_plan");
        assertNull(withNulls.getOfferId());
        assertTrue(withNulls.getOfferTags().isEmpty());
        assertTrue(withNulls.getPricingPhases().isEmpty());
        assertUnmodifiable(withNulls.getOfferTags());
        assertUnmodifiable(withNulls.getPricingPhases());
    }

    @Test
    public void pricingPhases_gettersEqualsHashCodeAndToString() {
        SubscriptionOfferDetails.PricingPhases p1 = new SubscriptionOfferDetails.PricingPhases(
                "$4.99", 4990000L, "USD", "P1M", 0, ProductDetails.RecurrenceMode.INFINITE_RECURRING);
        SubscriptionOfferDetails.PricingPhases p2 = new SubscriptionOfferDetails.PricingPhases(
                "$4.99", 4990000L, "USD", "P1M", 0, ProductDetails.RecurrenceMode.INFINITE_RECURRING);
        SubscriptionOfferDetails.PricingPhases differentPrice = new SubscriptionOfferDetails.PricingPhases(
                "$9.99", 9990000L, "USD", "P1M", 0, ProductDetails.RecurrenceMode.INFINITE_RECURRING);
        SubscriptionOfferDetails.PricingPhases differentPeriod = new SubscriptionOfferDetails.PricingPhases(
                "$4.99", 4990000L, "USD", "P1Y", 0, ProductDetails.RecurrenceMode.INFINITE_RECURRING);

        assertEquals("$4.99", p1.getFormattedPrice());
        assertEquals(4990000L, p1.getPriceAmountMicros());
        assertEquals("USD", p1.getPriceCurrencyCode());
        assertEquals("P1M", p1.getBillingPeriod());
        assertEquals(0, p1.getBillingCycleCount());
        assertEquals(ProductDetails.RecurrenceMode.INFINITE_RECURRING, p1.getRecurrenceMode());

        assertEqualsContract(p1, p2, "$4.99");
        assertNotEquals(p1, differentPrice);
        assertNotEquals(p1, differentPeriod);

        String text = p1.toString();
        assertTrue(text.contains("$4.99"));
        assertTrue(text.contains("4990000"));
        assertTrue(text.contains("USD"));
        assertTrue(text.contains("P1M"));
    }

    @Test
    public void billingResponse_bothConstructorsGettersAndToString() {
        BillingResponse direct = new BillingResponse(ErrorType.CLIENT_NOT_READY, "Not connected", 99);
        assertEquals(ErrorType.CLIENT_NOT_READY, direct.getErrorType());
        assertEquals("Not connected", direct.getDebugMessage());
        assertEquals(99, direct.getResponseCode());
        assertEquals("BillingResponse: Error type: CLIENT_NOT_READY Response code: 99 Message: Not connected",
                direct.toString());

        BillingResult result = TestBillingFixtures.billingResult(
                BillingClient.BillingResponseCode.NETWORK_ERROR, "No internet");
        BillingResponse fromResult = new BillingResponse(ErrorType.NETWORK_ERROR, result);
        assertEquals(ErrorType.NETWORK_ERROR, fromResult.getErrorType());
        assertEquals("No internet", fromResult.getDebugMessage());
        assertEquals(BillingClient.BillingResponseCode.NETWORK_ERROR, fromResult.getResponseCode());
        assertTrue(fromResult.toString().contains("NETWORK_ERROR"));
        assertTrue(fromResult.toString().contains("No internet"));
    }

    private static void assertEqualsContract(Object instance, Object equalInstance, Object differentType) {
        assertEquals(instance, equalInstance);
        assertEquals(equalInstance, instance);
        assertEquals(instance.hashCode(), equalInstance.hashCode());
        assertNotEquals(null, instance);
        assertNotEquals(differentType, instance);
    }

    private static <T> void assertUnmodifiable(List<T> list) {
        try {
            list.add(null);
            fail("Expected UnsupportedOperationException");
        } catch (UnsupportedOperationException expected) {
            // Expected unmodifiable list
        }
    }
}
