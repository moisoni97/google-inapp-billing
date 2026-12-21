package games.moisoni.google_iab;

import static com.android.billingclient.api.BillingClient.BillingResponseCode;
import static com.android.billingclient.api.BillingClient.ProductType;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.app.Activity;

import com.android.billingclient.api.Purchase;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.security.KeyPair;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import games.moisoni.google_iab.model.ProductInfo;
import games.moisoni.google_iab.status.PurchasedResult;
import games.moisoni.google_iab.type.ErrorType;

public class BillingConnectorPurchaseProcessingTest {

    private FakeBillingClient billingClient;
    private FakeScheduler scheduler;
    private RecordingBillingEventListener listener;

    @Before
    public void setUp() {
        TestBillingFixtures.installJvmBase64Decoder();
        billingClient = new FakeBillingClient();
        scheduler = new FakeScheduler();
        listener = new RecordingBillingEventListener();
    }

    @After
    public void tearDown() {
        Security.resetBase64DecoderForTest();
    }

    private BillingConnector createConnector(String base64Key) {
        BillingConnector connector = new BillingConnector(null, base64Key, null, billingClient, scheduler, Boolean.TRUE);
        connector.setBillingEventListener(listener);
        return connector;
    }

    private void connectInAppAndSubs(BillingConnector connector, List<String> consumables,
                                     List<String> nonConsumables, List<String> subs) {
        if (consumables != null) connector.setConsumableIds(consumables);
        if (nonConsumables != null) connector.setNonConsumableIds(nonConsumables);
        if (subs != null) connector.setSubscriptionIds(subs);
        connector.connect();
        billingClient.completeConnectionOk();

        boolean hasInApp = (consumables != null && !consumables.isEmpty())
                || (nonConsumables != null && !nonConsumables.isEmpty());
        if (hasInApp) {
            java.util.ArrayList<com.android.billingclient.api.ProductDetails> inAppDetails = new java.util.ArrayList<>();
            if (consumables != null) {
                for (String id : consumables) inAppDetails.add(TestBillingFixtures.inAppProduct(id));
            }
            if (nonConsumables != null) {
                for (String id : nonConsumables) inAppDetails.add(TestBillingFixtures.inAppProduct(id));
            }
            billingClient.takeProductDetailsQuery(ProductType.INAPP).respondOk(inAppDetails);
        }
        if (subs != null && !subs.isEmpty()) {
            java.util.ArrayList<com.android.billingclient.api.ProductDetails> subDetails = new java.util.ArrayList<>();
            for (String id : subs) subDetails.add(TestBillingFixtures.defaultSubscriptionProduct(id));
            billingClient.takeProductDetailsQuery(ProductType.SUBS).respondOk(subDetails);
        }
    }

    @Test
    public void signatureVerification_rejectsInvalidAndAcceptsValidWithCachedKey() {
        KeyPair validKeys = TestBillingFixtures.generateRsaKeyPair();
        KeyPair wrongKeys = TestBillingFixtures.generateRsaKeyPair();
        BillingConnector connector = createConnector(TestBillingFixtures.encodePublicKey(validKeys));
        connector.autoConsume().autoAcknowledge();

        connectInAppAndSubs(connector, Collections.singletonList("coins_100"),
                Collections.singletonList("remove_ads"), null);
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());
        listener.clear();

        // Invalid signature is rejected and excluded from owned list, auto-consume, and auto-acknowledge
        Purchase invalidConsumable = TestBillingFixtures.signedPurchase("coins_100", "tok_bad_1", wrongKeys.getPrivate());
        Purchase invalidNonConsumable = TestBillingFixtures.signedPurchase("remove_ads", "tok_bad_2", wrongKeys.getPrivate());

        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.OK),
                Arrays.asList(invalidConsumable, invalidNonConsumable));

        assertEquals(2, listener.billingErrors.size());
        assertEquals(ErrorType.SIGNATURE_VERIFICATION_FAILED, listener.billingErrors.get(0).getErrorType());
        assertEquals(ErrorType.SIGNATURE_VERIFICATION_FAILED, listener.billingErrors.get(1).getErrorType());
        assertTrue(listener.productsPurchasedEvents.isEmpty());
        assertTrue(connector.getPurchasedProductsList().isEmpty());
        assertEquals(PurchasedResult.NO, connector.isPurchased("remove_ads"));
        assertTrue(billingClient.consumeRequests.isEmpty());
        assertTrue(billingClient.acknowledgeRequests.isEmpty());

        // Valid signatures pass consistently using the cached RSA PublicKey
        listener.clear();
        Purchase validConsumable = TestBillingFixtures.signedPurchase("coins_100", "tok_ok_1", validKeys.getPrivate());
        Purchase validNonConsumable = TestBillingFixtures.signedPurchase("remove_ads", "tok_ok_2", validKeys.getPrivate());

        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.OK),
                Arrays.asList(validConsumable, validNonConsumable));

        assertTrue(listener.billingErrors.isEmpty());
        assertEquals(1, listener.productsPurchasedEvents.size());
        assertEquals(2, listener.productsPurchasedEvents.get(0).size());
        assertEquals(1, billingClient.consumeRequests.size());
        assertEquals("tok_ok_1", billingClient.consumeRequests.get(0).purchaseToken);
        assertEquals(1, billingClient.acknowledgeRequests.size());
        assertEquals("tok_ok_2", billingClient.acknowledgeRequests.get(0).purchaseToken);
    }

    @Test
    public void signatureVerification_invalidBase64Key_cachesFailureCleanly() {
        BillingConnector connector = createConnector("!!!malformed-key!!!");
        connector.autoAcknowledge();

        connectInAppAndSubs(connector, null, Collections.singletonList("remove_ads"), null);
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());
        listener.clear();

        Purchase p1 = TestBillingFixtures.purchase("remove_ads", "tok_1", TestBillingFixtures.JSON_STATE_PURCHASED, false, false);
        Purchase p2 = TestBillingFixtures.purchase("remove_ads", "tok_2", TestBillingFixtures.JSON_STATE_PURCHASED, false, false);

        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.OK), Collections.singletonList(p1));
        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.OK), Collections.singletonList(p2));

        assertEquals(2, listener.billingErrors.size());
        assertEquals(ErrorType.SIGNATURE_VERIFICATION_FAILED, listener.billingErrors.get(0).getErrorType());
        assertEquals(ErrorType.SIGNATURE_VERIFICATION_FAILED, listener.billingErrors.get(1).getErrorType());
        assertTrue(connector.getPurchasedProductsList().isEmpty());
        assertTrue(billingClient.acknowledgeRequests.isEmpty());
    }

    @Test
    public void pendingPurchase_warnsOnceAcrossRefreshesThenConsumesAndAcknowledgesWhenPurchased() {
        BillingConnector connector = createConnector(null);
        connector.autoConsume().autoAcknowledge();

        connectInAppAndSubs(connector, Collections.singletonList("coins_100"),
                Collections.singletonList("remove_ads"), null);

        Purchase pendingCoins = TestBillingFixtures.purchase(
                "coins_100", "tok_coins", TestBillingFixtures.JSON_STATE_PENDING, false, false);
        Purchase pendingAds = TestBillingFixtures.purchase(
                "remove_ads", "tok_ads", TestBillingFixtures.JSON_STATE_PENDING, false, false);

        // Initial fetch sees both pending -> emits CONSUME_WARNING and ACKNOWLEDGE_WARNING once each
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Arrays.asList(pendingCoins, pendingAds));
        assertEquals(2, listener.billingErrors.size());
        assertEquals(ErrorType.CONSUME_WARNING, listener.billingErrors.get(0).getErrorType());
        assertEquals(ErrorType.ACKNOWLEDGE_WARNING, listener.billingErrors.get(1).getErrorType());
        assertTrue(billingClient.consumeRequests.isEmpty());
        assertTrue(billingClient.acknowledgeRequests.isEmpty());

        // Subsequent refresh while still pending suppresses repeat warnings
        listener.clear();
        connector.refreshPurchases();
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Arrays.asList(pendingCoins, pendingAds));
        assertTrue(listener.billingErrors.isEmpty());

        // Once both transition to PURCHASED, warnings are pruned and consume/acknowledge RPCs are sent
        Purchase purchasedCoins = TestBillingFixtures.purchase(
                "coins_100", "tok_coins", TestBillingFixtures.JSON_STATE_PURCHASED, false, false);
        Purchase purchasedAds = TestBillingFixtures.purchase(
                "remove_ads", "tok_ads", TestBillingFixtures.JSON_STATE_PURCHASED, false, false);

        connector.refreshPurchases();
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Arrays.asList(purchasedCoins, purchasedAds));

        assertTrue(listener.billingErrors.isEmpty());
        assertEquals(1, billingClient.consumeRequests.size());
        assertEquals("tok_coins", billingClient.consumeRequests.get(0).purchaseToken);
        assertEquals(1, billingClient.acknowledgeRequests.size());
        assertEquals("tok_ads", billingClient.acknowledgeRequests.get(0).purchaseToken);

        billingClient.consumeRequests.get(0).respondOk();
        billingClient.acknowledgeRequests.get(0).respondOk();

        assertEquals(1, listener.consumedPurchases.size());
        assertEquals("coins_100", listener.consumedPurchases.get(0).getProduct());
        assertEquals(1, listener.acknowledgedPurchases.size());
        assertEquals("remove_ads", listener.acknowledgedPurchases.get(0).getProduct());
    }

    @Test
    public void multiProductPurchase_sendsOneRpcPerTokenAndDeliversCallbacksForEveryProduct() {
        BillingConnector connector = createConnector(null);
        connector.autoConsume().autoAcknowledge();

        connectInAppAndSubs(connector,
                Arrays.asList("coins_100", "gems_50"),
                Arrays.asList("remove_ads", "pro_theme"),
                null);
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());
        listener.clear();

        Purchase multiConsumable = TestBillingFixtures.multiProductPurchase(
                Arrays.asList(
                        TestBillingFixtures.purchaseProductEntry("coins_100", 2, false),
                        TestBillingFixtures.purchaseProductEntry("gems_50", 1, false)),
                "tok_multi_consume");
        Purchase multiNonConsumable = TestBillingFixtures.multiProductPurchase(
                Arrays.asList(
                        TestBillingFixtures.purchaseProductEntry("remove_ads", 1, false),
                        TestBillingFixtures.purchaseProductEntry("pro_theme", 1, false)),
                "tok_multi_ack");

        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.OK),
                Arrays.asList(multiConsumable, multiNonConsumable));

        assertEquals(1, billingClient.consumeRequests.size());
        assertEquals("tok_multi_consume", billingClient.consumeRequests.get(0).purchaseToken);
        assertEquals(1, billingClient.acknowledgeRequests.size());
        assertEquals("tok_multi_ack", billingClient.acknowledgeRequests.get(0).purchaseToken);

        billingClient.consumeRequests.get(0).respondOk();
        billingClient.acknowledgeRequests.get(0).respondOk();

        assertEquals(2, listener.consumedPurchases.size());
        assertEquals("coins_100", listener.consumedPurchases.get(0).getProduct());
        assertEquals(2, listener.consumedPurchases.get(0).getQuantity());
        assertEquals("gems_50", listener.consumedPurchases.get(1).getProduct());

        assertEquals(2, listener.acknowledgedPurchases.size());
        assertEquals("remove_ads", listener.acknowledgedPurchases.get(0).getProduct());
        assertEquals("pro_theme", listener.acknowledgedPurchases.get(1).getProduct());
    }

    @Test
    public void callbackLists_areUnmodifiable() {
        BillingConnector connector = createConnector(null);
        connectInAppAndSubs(connector, null, Collections.singletonList("remove_ads"), null);

        List<ProductInfo> fetchedProducts = listener.productsFetchedEvents.get(0);
        assertUnmodifiable(fetchedProducts);

        Purchase owned = TestBillingFixtures.purchase(
                "remove_ads", "tok_1", TestBillingFixtures.JSON_STATE_PURCHASED, true, false);
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.singletonList(owned));
        assertUnmodifiable(listener.purchasedProductsFetchedEvents.get(0).purchases);

        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.OK), Collections.singletonList(owned));
        assertUnmodifiable(listener.productsPurchasedEvents.get(0));
    }

    @Test
    public void consumedTokens_filteredOutFromLateQueryPurchasesResponse() {
        BillingConnector connector = createConnector(null);
        connector.autoConsume();

        connectInAppAndSubs(connector, Collections.singletonList("coins_100"), null, null);
        // Hold the initial queryPurchasesAsync in flight
        FakeBillingClient.PendingPurchasesQuery inFlightQuery = billingClient.takePurchasesQuery(ProductType.INAPP);

        Purchase consumable = TestBillingFixtures.purchase(
                "coins_100", "tok_consumed", TestBillingFixtures.JSON_STATE_PURCHASED, false, false);
        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.OK),
                Collections.singletonList(consumable));
        assertEquals(1, billingClient.consumeRequests.size());
        billingClient.consumeRequests.get(0).respondOk();

        // Late queryPurchasesAsync returns the already-consumed token
        inFlightQuery.respondOk(Collections.singletonList(consumable));

        assertEquals(1, listener.purchasedProductsFetchedEvents.size());
        assertTrue(listener.purchasedProductsFetchedEvents.get(0).purchases.isEmpty());
        assertTrue(connector.getPurchasedProductsList().isEmpty());
        assertEquals(PurchasedResult.NO, connector.isPurchased("coins_100"));
    }

    @Test
    public void isPurchased_stateMatrix() {
        BillingConnector connector = createConnector(null);
        connector.setNonConsumableIds(Arrays.asList("item_owned", "item_pending", "item_other"));

        // Before connect
        assertEquals(PurchasedResult.CLIENT_NOT_READY, connector.isPurchased("item_owned"));

        connector.connect();
        billingClient.completeConnectionOk();
        billingClient.takeProductDetailsQuery(ProductType.INAPP).respondOk(Arrays.asList(
                TestBillingFixtures.inAppProduct("item_owned"),
                TestBillingFixtures.inAppProduct("item_pending"),
                TestBillingFixtures.inAppProduct("item_other")));

        // Connected, before initial purchases query finishes
        assertEquals(PurchasedResult.PURCHASED_PRODUCTS_NOT_FETCHED_YET, connector.isPurchased("item_owned"));
        assertEquals(PurchasedResult.PURCHASED_PRODUCTS_NOT_FETCHED_YET, connector.isPurchased("item_other"));

        // Purchased via onPurchasesUpdated before initial query succeeds -> YES immediately
        Purchase boughtEarly = TestBillingFixtures.purchase(
                "item_owned", "tok_early", TestBillingFixtures.JSON_STATE_PURCHASED, false, false);
        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.OK),
                Collections.singletonList(boughtEarly));
        assertEquals(PurchasedResult.YES, connector.isPurchased("item_owned"));
        assertEquals(PurchasedResult.PURCHASED_PRODUCTS_NOT_FETCHED_YET, connector.isPurchased("item_other"));

        // Complete initial fetch with owned + pending
        Purchase pendingItem = TestBillingFixtures.purchase(
                "item_pending", "tok_pend", TestBillingFixtures.JSON_STATE_PENDING, false, false);
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Arrays.asList(boughtEarly, pendingItem));

        assertEquals(PurchasedResult.YES, connector.isPurchased("item_owned"));
        assertEquals(PurchasedResult.NO, connector.isPurchased("item_pending"));
        assertEquals(PurchasedResult.NO, connector.isPurchased("item_other"));

        // After release -> CLIENT_NOT_READY
        connector.release();
        assertEquals(PurchasedResult.CLIENT_NOT_READY, connector.isPurchased("item_owned"));
        assertEquals(PurchasedResult.CLIENT_NOT_READY, connector.isPurchased("item_other"));
    }

    @Test
    public void subscriptionAndPendingHelpers_ignoreNonConsumablesAndReturnFalseAfterRelease() {
        BillingConnector connector = createConnector(null);
        connectInAppAndSubs(connector, null, Collections.singletonList("remove_ads"),
                Arrays.asList("sub_auto", "sub_canceled", "sub_pending"));

        Purchase ownedNonConsumable = TestBillingFixtures.purchase(
                "remove_ads", "tok_nc", TestBillingFixtures.JSON_STATE_PURCHASED, true, true);
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.singletonList(ownedNonConsumable));

        Purchase autoRenewingSub = TestBillingFixtures.purchase(
                "sub_auto", "tok_sub1", TestBillingFixtures.JSON_STATE_PURCHASED, true, true);
        Purchase canceledSub = TestBillingFixtures.purchase(
                "sub_canceled", "tok_sub2", TestBillingFixtures.JSON_STATE_PURCHASED, true, false);
        Purchase pendingSub = TestBillingFixtures.purchase(
                "sub_pending", "tok_sub3", TestBillingFixtures.JSON_STATE_PENDING, false, false);
        billingClient.takePurchasesQuery(ProductType.SUBS)
                .respondOk(Arrays.asList(autoRenewingSub, canceledSub, pendingSub));

        assertTrue(connector.isSubscriptionActive("sub_auto"));
        assertTrue(connector.isSubscriptionAutoRenewing("sub_auto"));

        assertTrue(connector.isSubscriptionActive("sub_canceled"));
        assertFalse(connector.isSubscriptionAutoRenewing("sub_canceled"));

        assertFalse(connector.isSubscriptionActive("sub_pending"));
        assertFalse(connector.isSubscriptionAutoRenewing("sub_pending"));
        assertTrue(connector.isPurchasePending("sub_pending"));

        // Non-consumables must be ignored by subscription helpers even if JSON had autoRenewing=true
        assertFalse(connector.isSubscriptionActive("remove_ads"));
        assertFalse(connector.isSubscriptionAutoRenewing("remove_ads"));
        assertFalse(connector.isPurchasePending("remove_ads"));

        connector.release();

        assertFalse(connector.isSubscriptionActive("sub_auto"));
        assertFalse(connector.isSubscriptionAutoRenewing("sub_auto"));
        assertFalse(connector.isPurchasePending("sub_pending"));
    }

    @Test
    public void subscribe_validatesProductTypeOfferIndexAndOfferId() {
        BillingConnector connector = createConnector(null);
        connectInAppAndSubs(connector, null, Collections.singletonList("remove_ads"),
                Collections.singletonList("sub_pro"));
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());
        billingClient.takePurchasesQuery(ProductType.SUBS).respondOk(Collections.emptyList());

        Activity activity = new Activity();

        // Reject non-SUBS product across all subscribe overloads
        listener.clear();
        connector.subscribe(activity, "remove_ads");
        connector.subscribe(activity, "remove_ads", 0);
        connector.subscribe(activity, "remove_ads", "monthly-base", null);
        assertEquals(3, listener.billingErrors.size());
        for (games.moisoni.google_iab.model.BillingResponse error : listener.billingErrors) {
            assertEquals(ErrorType.DEVELOPER_ERROR, error.getErrorType());
        }
        assertTrue(billingClient.launchedFlows.isEmpty());

        // Reject invalid offer indices (-1 and out of bounds)
        listener.clear();
        connector.subscribe(activity, "sub_pro", -1);
        connector.subscribe(activity, "sub_pro", 2);
        assertEquals(2, listener.billingErrors.size());
        assertEquals(ErrorType.DEVELOPER_ERROR, listener.billingErrors.get(0).getErrorType());
        assertEquals(ErrorType.DEVELOPER_ERROR, listener.billingErrors.get(1).getErrorType());
        assertTrue(billingClient.launchedFlows.isEmpty());

        // Reject unknown base plan with DEVELOPER_ERROR and unavailable offer ID with ITEM_UNAVAILABLE
        listener.clear();
        connector.subscribe(activity, "sub_pro", "missing-base", null);
        connector.subscribe(activity, "sub_pro", "monthly-base", "missing-offer");
        assertEquals(2, listener.billingErrors.size());
        assertEquals(ErrorType.DEVELOPER_ERROR, listener.billingErrors.get(0).getErrorType());
        assertEquals(ErrorType.ITEM_UNAVAILABLE, listener.billingErrors.get(1).getErrorType());
        assertTrue(billingClient.launchedFlows.isEmpty());

        // Valid overloads launch the billing flow with the expected offer token
        listener.clear();
        connector.subscribe(activity, "sub_pro", "monthly-base", "free-trial");
        connector.subscribe(activity, "sub_pro", 0);
        assertTrue(listener.billingErrors.isEmpty());
        assertEquals(2, billingClient.launchedFlows.size());
        assertEquals("token-trial", billingClient.launchedFlows.get(0).offerToken);
        assertEquals("token-base", billingClient.launchedFlows.get(1).offerToken);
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
