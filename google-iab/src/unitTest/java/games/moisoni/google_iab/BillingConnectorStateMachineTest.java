package games.moisoni.google_iab;

import static com.android.billingclient.api.BillingClient.BillingResponseCode;
import static com.android.billingclient.api.BillingClient.ProductType;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import games.moisoni.google_iab.status.PurchasedResult;
import games.moisoni.google_iab.status.SupportState;
import games.moisoni.google_iab.type.ErrorType;

public class BillingConnectorStateMachineTest {

    private static final long FIFTEEN_MINUTES_MILLIS = 1000L * 60L * 15L;

    private FakeBillingClient billingClient;
    private FakeScheduler scheduler;
    private RecordingBillingEventListener listener;
    private BillingConnector connector;

    @Before
    public void setUp() {
        billingClient = new FakeBillingClient();
        scheduler = new FakeScheduler();
        listener = new RecordingBillingEventListener();
        connector = new BillingConnector(null, null, null, billingClient, scheduler, Boolean.TRUE);
        connector.setBillingEventListener(listener);
    }

    @Test
    public void exponentialBackoff_doublesCapsAtFifteenMinutesAndResetsOnOk() {
        connector.setConsumableIds(Collections.singletonList("coins_100"));
        connector.connect();

        long[] expectedDelays = {
                1000L, 2000L, 4000L, 8000L, 16000L, 32000L, 64000L, 128000L, 256000L, 512000L,
                FIFTEEN_MINUTES_MILLIS, FIFTEEN_MINUTES_MILLIS
        };

        for (long expectedDelay : expectedDelays) {
            billingClient.completeConnection(TestBillingFixtures.billingResult(BillingResponseCode.SERVICE_UNAVAILABLE, "retry"));
            assertEquals(Collections.singletonList(expectedDelay), scheduler.getPendingDelayedDelays());
            assertTrue(scheduler.runNextDelayed());
        }

        // Successful connection resets the backoff timer back to 1s
        billingClient.completeConnectionOk();
        assertEquals(0, scheduler.getPendingDelayedCount());

        billingClient.disconnectService();
        assertEquals(Collections.singletonList(1000L), scheduler.getPendingDelayedDelays());
    }

    @Test
    public void overlappingRetryCalls_deduplicateWithoutDoublingDelay() {
        connector.setConsumableIds(Collections.singletonList("coins_100"));
        connector.connect();
        billingClient.completeConnectionOk();

        billingClient.disconnectService();
        billingClient.disconnectService();
        billingClient.disconnectService();

        assertEquals(1, scheduler.getPendingDelayedCount());
        assertEquals(Collections.singletonList(1000L), scheduler.getPendingDelayedDelays());

        // Executing the single deduplicated retry starts one reconnect attempt
        int beforeRetry = billingClient.startConnectionCount;
        scheduler.advanceTimeBy(1000L);
        assertEquals(beforeRetry + 1, billingClient.startConnectionCount);

        billingClient.completeConnection(TestBillingFixtures.billingResult(BillingResponseCode.NETWORK_ERROR, "offline"));
        assertEquals(Collections.singletonList(2000L), scheduler.getPendingDelayedDelays());
    }

    @Test
    public void permanentSetupErrors_doNotScheduleRetries() {
        int[] permanentCodes = {
                BillingResponseCode.BILLING_UNAVAILABLE,
                BillingResponseCode.FEATURE_NOT_SUPPORTED,
                BillingResponseCode.DEVELOPER_ERROR
        };
        ErrorType[] expectedTypes = {
                ErrorType.BILLING_UNAVAILABLE,
                ErrorType.FEATURE_NOT_SUPPORTED,
                ErrorType.DEVELOPER_ERROR
        };

        for (int i = 0; i < permanentCodes.length; i++) {
            FakeBillingClient client = new FakeBillingClient();
            FakeScheduler localScheduler = new FakeScheduler();
            RecordingBillingEventListener localListener = new RecordingBillingEventListener();
            BillingConnector localConnector = new BillingConnector(null, null, null, client, localScheduler, Boolean.TRUE);
            localConnector.setBillingEventListener(localListener);
            localConnector.setConsumableIds(Collections.singletonList("coins_100"));

            localConnector.connect();
            client.completeConnection(TestBillingFixtures.billingResult(permanentCodes[i], "permanent"));

            assertEquals(1, localListener.billingErrors.size());
            assertEquals(expectedTypes[i], localListener.billingErrors.get(0).getErrorType());
            assertEquals(0, localScheduler.getPendingDelayedCount());
        }
    }

    @Test
    public void playStoreNotInstalled_reportsErrorWithoutConnectingOrRetrying() {
        BillingConnector noPlayStoreConnector = new BillingConnector(null, null, null, billingClient, scheduler, Boolean.FALSE);
        noPlayStoreConnector.setBillingEventListener(listener);
        noPlayStoreConnector.setConsumableIds(Collections.singletonList("coins_100"));

        noPlayStoreConnector.connect();

        assertEquals(0, billingClient.startConnectionCount);
        assertEquals(0, scheduler.getPendingDelayedCount());
        assertEquals(1, listener.billingErrors.size());
        assertEquals(ErrorType.PLAY_STORE_NOT_INSTALLED, listener.billingErrors.get(0).getErrorType());
        assertEquals(BillingResponseCode.BILLING_UNAVAILABLE, listener.billingErrors.get(0).getResponseCode());
    }

    @Test
    public void transientSetupErrors_scheduleRetries() {
        int[] transientCodes = {
                BillingResponseCode.SERVICE_UNAVAILABLE,
                BillingResponseCode.SERVICE_DISCONNECTED,
                BillingResponseCode.NETWORK_ERROR,
                BillingResponseCode.ERROR
        };
        ErrorType[] expectedTypes = {
                ErrorType.SERVICE_UNAVAILABLE,
                ErrorType.CLIENT_DISCONNECTED,
                ErrorType.NETWORK_ERROR,
                ErrorType.ERROR
        };

        for (int i = 0; i < transientCodes.length; i++) {
            FakeBillingClient client = new FakeBillingClient();
            FakeScheduler localScheduler = new FakeScheduler();
            RecordingBillingEventListener localListener = new RecordingBillingEventListener();
            BillingConnector localConnector = new BillingConnector(null, null, null, client, localScheduler, Boolean.TRUE);
            localConnector.setBillingEventListener(localListener);
            localConnector.setConsumableIds(Collections.singletonList("coins_100"));

            localConnector.connect();
            client.completeConnection(TestBillingFixtures.billingResult(transientCodes[i], "transient"));

            assertEquals(1, localListener.billingErrors.size());
            assertEquals(expectedTypes[i], localListener.billingErrors.get(0).getErrorType());
            assertEquals(Collections.singletonList(1000L), localScheduler.getPendingDelayedDelays());
        }
    }

    @Test
    public void staleConnectionGeneration_ignoresOldProductDetailsAndPurchasesResponses() {
        connector.setNonConsumableIds(Collections.singletonList("remove_ads"));
        connector.connect();
        billingClient.completeConnectionOk();

        // Capture generation 1 details query and complete it to obtain generation 1 purchases query
        FakeBillingClient.PendingProductDetailsQuery gen1Details = billingClient.takeProductDetailsQuery(ProductType.INAPP);
        gen1Details.respondOk(Collections.singletonList(TestBillingFixtures.inAppProduct("remove_ads")));
        FakeBillingClient.PendingPurchasesQuery gen1Purchases = billingClient.takePurchasesQuery(ProductType.INAPP);

        // Disconnect and reconnect -> generation 2
        billingClient.disconnectService();
        scheduler.runNextDelayed();
        billingClient.completeConnectionOk();
        FakeBillingClient.PendingProductDetailsQuery gen2Details = billingClient.takeProductDetailsQuery(ProductType.INAPP);

        // Also disconnect and reconnect again -> generation 3, leaving gen2Details stale
        billingClient.disconnectService();
        scheduler.runNextDelayed();
        billingClient.completeConnectionOk();
        FakeBillingClient.PendingProductDetailsQuery gen3Details = billingClient.takeProductDetailsQuery(ProductType.INAPP);

        listener.clear();

        // Late responses from generations 1 and 2 must be ignored
        gen1Purchases.respondOk(Collections.singletonList(
                TestBillingFixtures.purchase("remove_ads", "tok_stale", TestBillingFixtures.JSON_STATE_PURCHASED, true, false)));
        gen2Details.respondOk(Collections.singletonList(TestBillingFixtures.inAppProduct("remove_ads")));

        assertEquals(0, listener.totalEvents);
        assertEquals(PurchasedResult.PURCHASED_PRODUCTS_NOT_FETCHED_YET, connector.isPurchased("remove_ads"));
        assertTrue(billingClient.purchasesQueries.isEmpty());

        // Current generation 3 responses are processed normally
        gen3Details.respondOk(Collections.singletonList(TestBillingFixtures.inAppProduct("remove_ads")));
        assertEquals(1, listener.productsFetchedEvents.size());

        FakeBillingClient.PendingPurchasesQuery gen3Purchases = billingClient.takePurchasesQuery(ProductType.INAPP);
        gen3Purchases.respondOk(Collections.emptyList());
        assertEquals(1, listener.purchasedProductsFetchedEvents.size());
        assertEquals(PurchasedResult.NO, connector.isPurchased("remove_ads"));
    }

    @Test
    public void unconfiguredSubs_notQueriedAndIsPurchasedReturnsNo() {
        connector.setNonConsumableIds(Collections.singletonList("remove_ads"));
        connector.connect();
        billingClient.completeConnectionOk();

        assertEquals(1, billingClient.productDetailsQueries.size());
        assertEquals(ProductType.INAPP, billingClient.productDetailsQueries.get(0).productType);

        billingClient.takeProductDetailsQuery(ProductType.INAPP)
                .respondOk(Collections.singletonList(TestBillingFixtures.inAppProduct("remove_ads")));

        assertEquals(1, billingClient.purchasesQueries.size());
        assertEquals(ProductType.INAPP, billingClient.purchasesQueries.get(0).productType);

        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());

        assertEquals(1, listener.purchasedProductsFetchedEvents.size());
        assertEquals(games.moisoni.google_iab.type.ProductType.INAPP, listener.purchasedProductsFetchedEvents.get(0).productType);
        assertTrue(listener.billingErrors.isEmpty());
        assertEquals(PurchasedResult.NO, connector.isPurchased("remove_ads"));
        assertEquals(PurchasedResult.NO, connector.isPurchased("unconfigured_sub"));
    }

    @Test
    public void unconfiguredInApp_notQueriedAndIsPurchasedReturnsNo() {
        connector.setSubscriptionIds(Collections.singletonList("sub_pro"));
        connector.connect();
        billingClient.completeConnectionOk();

        assertEquals(1, billingClient.productDetailsQueries.size());
        assertEquals(ProductType.SUBS, billingClient.productDetailsQueries.get(0).productType);

        billingClient.takeProductDetailsQuery(ProductType.SUBS)
                .respondOk(Collections.singletonList(TestBillingFixtures.defaultSubscriptionProduct("sub_pro")));

        assertEquals(1, billingClient.purchasesQueries.size());
        assertEquals(ProductType.SUBS, billingClient.purchasesQueries.get(0).productType);

        billingClient.takePurchasesQuery(ProductType.SUBS).respondOk(Collections.emptyList());

        assertEquals(1, listener.purchasedProductsFetchedEvents.size());
        assertEquals(games.moisoni.google_iab.type.ProductType.SUBS, listener.purchasedProductsFetchedEvents.get(0).productType);
        assertTrue(listener.billingErrors.isEmpty());
        assertEquals(PurchasedResult.NO, connector.isPurchased("sub_pro"));
        assertEquals(PurchasedResult.NO, connector.isPurchased("unconfigured_inapp"));
    }

    @Test
    public void isSubscriptionSupported_treatsTransientErrorsAsDisconnected() {
        connector.setSubscriptionIds(Collections.singletonList("sub_pro"));
        assertEquals(SupportState.DISCONNECTED, connector.isSubscriptionSupported());

        connector.connect();
        billingClient.completeConnectionOk();

        billingClient.setSubscriptionsSupportResult(
                TestBillingFixtures.billingResult(BillingResponseCode.OK));
        assertEquals(SupportState.SUPPORTED, connector.isSubscriptionSupported());

        billingClient.setSubscriptionsSupportResult(
                TestBillingFixtures.billingResult(BillingResponseCode.FEATURE_NOT_SUPPORTED));
        assertEquals(SupportState.NOT_SUPPORTED, connector.isSubscriptionSupported());

        billingClient.setSubscriptionsSupportResult(
                TestBillingFixtures.billingResult(BillingResponseCode.BILLING_UNAVAILABLE));
        assertEquals(SupportState.NOT_SUPPORTED, connector.isSubscriptionSupported());

        billingClient.setSubscriptionsSupportResult(
                TestBillingFixtures.billingResult(BillingResponseCode.SERVICE_UNAVAILABLE));
        assertEquals(SupportState.DISCONNECTED, connector.isSubscriptionSupported());

        billingClient.setSubscriptionsSupportResult(
                TestBillingFixtures.billingResult(BillingResponseCode.ERROR));
        assertEquals(SupportState.DISCONNECTED, connector.isSubscriptionSupported());

        billingClient.setSubscriptionsSupportResult(
                TestBillingFixtures.billingResult(BillingResponseCode.SERVICE_DISCONNECTED));
        assertEquals(SupportState.DISCONNECTED, connector.isSubscriptionSupported());

        billingClient.setSubscriptionsSupportResult(
                TestBillingFixtures.billingResult(BillingResponseCode.NETWORK_ERROR));
        assertEquals(SupportState.DISCONNECTED, connector.isSubscriptionSupported());
    }

    @Test
    public void refreshPurchases_onlyReQueriesProductTypesWhoseDetailsFailed() {
        connector.setNonConsumableIds(Arrays.asList("remove_ads", "missing_item"))
                .setSubscriptionIds(Collections.singletonList("sub_pro"));
        connector.connect();
        billingClient.completeConnectionOk();

        // INAPP fails, SUBS succeeds
        billingClient.takeProductDetailsQuery(ProductType.INAPP)
                .respondError(BillingResponseCode.NETWORK_ERROR, "offline");
        billingClient.takeProductDetailsQuery(ProductType.SUBS)
                .respondOk(Collections.singletonList(TestBillingFixtures.defaultSubscriptionProduct("sub_pro")));

        // Complete initial purchase queries triggered after both details queries settled
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());
        billingClient.takePurchasesQuery(ProductType.SUBS).respondOk(Collections.emptyList());

        listener.clear();

        // Refresh must re-query INAPP details only, not SUBS
        connector.refreshPurchases();
        assertEquals(1, billingClient.productDetailsQueries.size());
        assertEquals(ProductType.INAPP, billingClient.productDetailsQueries.get(0).productType);
        assertTrue(billingClient.purchasesQueries.isEmpty());

        // Succeed INAPP details with one missing product reported via UnfetchedProduct
        billingClient.takeProductDetailsQuery(ProductType.INAPP).respondOk(
                Collections.singletonList(TestBillingFixtures.inAppProduct("remove_ads")),
                Collections.singletonList(TestBillingFixtures.unfetchedInAppNotFound()));

        assertEquals(1, listener.productQueryErrors.size());
        assertEquals("missing_item", listener.productQueryErrors.get(0).productId);
        assertEquals(ErrorType.PRODUCT_ID_QUERY_FAILED, listener.productQueryErrors.get(0).response.getErrorType());

        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());
        billingClient.takePurchasesQuery(ProductType.SUBS).respondOk(Collections.emptyList());

        listener.clear();

        // Next refresh must skip both details queries (no repeat onProductQueryError) and query purchases directly
        connector.refreshPurchases();
        assertTrue(billingClient.productDetailsQueries.isEmpty());
        assertEquals(2, billingClient.purchasesQueries.size());
        assertTrue(listener.productQueryErrors.isEmpty());
    }

    @Test
    public void queryProductDetails_mapsNonOkErrorAndRetainsThenPrunesCacheAcrossReconnect() {
        connector.setNonConsumableIds(Arrays.asList("item_a", "item_b"))
                .setSubscriptionIds(Collections.singletonList("sub_pro"));
        connector.connect();
        billingClient.completeConnectionOk();

        billingClient.takeProductDetailsQuery(ProductType.INAPP).respondOk(Arrays.asList(
                TestBillingFixtures.inAppProduct("item_a"),
                TestBillingFixtures.inAppProduct("item_b")));
        billingClient.takeProductDetailsQuery(ProductType.SUBS)
                .respondError(BillingResponseCode.SERVICE_UNAVAILABLE, "subs down");

        assertEquals(1, listener.billingErrors.size());
        assertEquals(ErrorType.SERVICE_UNAVAILABLE, listener.billingErrors.get(0).getErrorType());
        assertEquals(BillingResponseCode.SERVICE_UNAVAILABLE, listener.billingErrors.get(0).getResponseCode());
        assertTrue(connector.isReady());

        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());
        billingClient.takePurchasesQuery(ProductType.SUBS).respondOk(Collections.emptyList());

        // Disconnect and reconnect
        billingClient.disconnectService();
        assertFalse(connector.isReady());

        scheduler.runNextDelayed();
        billingClient.completeConnectionOk();

        // Cached product details are kept across reconnect so isReady() is immediately true
        assertTrue(connector.isReady());

        // New INAPP response drops item_b and updates item_a; SUBS fails with NETWORK_ERROR
        listener.clear();
        billingClient.takeProductDetailsQuery(ProductType.INAPP)
                .respondOk(Collections.singletonList(TestBillingFixtures.inAppProduct(
                        "item_a", "Item A Updated", "Item A", "Updated desc", "$2.99", 2990000L, "USD")));
        billingClient.takeProductDetailsQuery(ProductType.SUBS)
                .respondError(BillingResponseCode.NETWORK_ERROR, "network lost");

        assertEquals(1, listener.productsFetchedEvents.size());
        assertEquals("$2.99", listener.productsFetchedEvents.get(0).get(0).getOneTimePurchaseOfferFormattedPrice());

        boolean sawNetworkError = false;
        for (games.moisoni.google_iab.model.BillingResponse error : listener.billingErrors) {
            if (error.getErrorType() == ErrorType.NETWORK_ERROR) {
                sawNetworkError = true;
                break;
            }
        }
        assertTrue(sawNetworkError);

        // Pruned item_b must now report PRODUCT_NOT_EXIST while updated item_a launches billing flow
        listener.clear();
        Activity activity = new Activity();
        connector.purchase(activity, "item_b");
        assertEquals(1, listener.billingErrors.size());
        assertEquals(ErrorType.PRODUCT_NOT_EXIST, listener.billingErrors.get(0).getErrorType());
        assertTrue(billingClient.launchedFlows.isEmpty());

        connector.purchase(activity, "item_a");
        assertEquals(1, billingClient.launchedFlows.size());
        assertEquals("item_a", billingClient.launchedFlows.get(0).productId);
    }
}
