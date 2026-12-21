package games.moisoni.google_iab;

import static com.android.billingclient.api.BillingClient.BillingResponseCode;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.android.billingclient.api.UnfetchedProduct;

import org.junit.Before;
import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

import games.moisoni.google_iab.type.ErrorType;

public class BillingConnectorValidationTest {

    private FakeBillingClient billingClient;
    private BillingConnector connector;

    @Before
    public void setUp() {
        billingClient = new FakeBillingClient();
        FakeScheduler scheduler = new FakeScheduler();
        connector = new BillingConnector(null, null, null, billingClient, scheduler, Boolean.TRUE);
    }

    @Test
    public void connect_emptyProductLists_throwsAndResetsIsConnecting() {
        assertConnectThrowsIllegalArgument();
        assertEquals(0, billingClient.startConnectionCount);

        connector.setConsumableIds(Collections.emptyList())
                .setNonConsumableIds(Collections.emptyList())
                .setSubscriptionIds(Collections.emptyList());
        assertConnectThrowsIllegalArgument();
        assertEquals(0, billingClient.startConnectionCount);

        connector.setConsumableIds(Collections.singletonList("coins_100"));
        connector.connect();
        assertEquals(1, billingClient.startConnectionCount);
    }

    @Test
    public void connect_nullProductIds_throwsAndResetsIsConnecting() {
        connector.setConsumableIds(Arrays.asList("coins_100", null));
        assertConnectThrowsIllegalArgument();

        connector.setConsumableIds(null)
                .setNonConsumableIds(Collections.singletonList(null));
        assertConnectThrowsIllegalArgument();

        connector.setNonConsumableIds(null)
                .setSubscriptionIds(Arrays.asList("sub_pro", null));
        assertConnectThrowsIllegalArgument();
        assertEquals(0, billingClient.startConnectionCount);

        connector.setSubscriptionIds(Collections.singletonList("sub_pro"));
        connector.connect();
        assertEquals(1, billingClient.startConnectionCount);
    }

    @Test
    public void connect_duplicateWithinSingleList_throwsAndResetsIsConnecting() {
        connector.setConsumableIds(Arrays.asList("coins_100", "coins_100"));
        assertConnectThrowsIllegalArgument();

        connector.setConsumableIds(null)
                .setNonConsumableIds(Arrays.asList("remove_ads", "remove_ads"));
        assertConnectThrowsIllegalArgument();

        connector.setNonConsumableIds(null)
                .setSubscriptionIds(Arrays.asList("sub_pro", "sub_pro"));
        assertConnectThrowsIllegalArgument();
        assertEquals(0, billingClient.startConnectionCount);

        connector.setSubscriptionIds(Collections.singletonList("sub_pro"));
        connector.connect();
        assertEquals(1, billingClient.startConnectionCount);
    }

    @Test
    public void connect_duplicateAcrossLists_throwsAndResetsIsConnecting() {
        connector.setConsumableIds(Collections.singletonList("shared_id"))
                .setNonConsumableIds(Collections.singletonList("shared_id"));
        assertConnectThrowsIllegalArgument();

        connector.setConsumableIds(null)
                .setNonConsumableIds(Collections.singletonList("shared_id"))
                .setSubscriptionIds(Collections.singletonList("shared_id"));
        assertConnectThrowsIllegalArgument();

        connector.setConsumableIds(Collections.singletonList("shared_id"))
                .setNonConsumableIds(null)
                .setSubscriptionIds(Collections.singletonList("shared_id"));
        assertConnectThrowsIllegalArgument();
        assertEquals(0, billingClient.startConnectionCount);

        connector.setConsumableIds(Collections.singletonList("coins_100"))
                .setNonConsumableIds(Collections.singletonList("remove_ads"))
                .setSubscriptionIds(Collections.singletonList("sub_pro"));
        connector.connect();
        assertEquals(1, billingClient.startConnectionCount);
    }

    @Test
    public void findErrorType_mapsAllPlayBillingResponseCodes() {
        assertEquals(ErrorType.USER_CANCELED, connector.findErrorType(BillingResponseCode.USER_CANCELED));
        assertEquals(ErrorType.SERVICE_UNAVAILABLE, connector.findErrorType(BillingResponseCode.SERVICE_UNAVAILABLE));
        assertEquals(ErrorType.BILLING_UNAVAILABLE, connector.findErrorType(BillingResponseCode.BILLING_UNAVAILABLE));
        assertEquals(ErrorType.ITEM_UNAVAILABLE, connector.findErrorType(BillingResponseCode.ITEM_UNAVAILABLE));
        assertEquals(ErrorType.DEVELOPER_ERROR, connector.findErrorType(BillingResponseCode.DEVELOPER_ERROR));
        assertEquals(ErrorType.ERROR, connector.findErrorType(BillingResponseCode.ERROR));
        assertEquals(ErrorType.ITEM_ALREADY_OWNED, connector.findErrorType(BillingResponseCode.ITEM_ALREADY_OWNED));
        assertEquals(ErrorType.ITEM_NOT_OWNED, connector.findErrorType(BillingResponseCode.ITEM_NOT_OWNED));
        assertEquals(ErrorType.CLIENT_DISCONNECTED, connector.findErrorType(BillingResponseCode.SERVICE_DISCONNECTED));
        assertEquals(ErrorType.NETWORK_ERROR, connector.findErrorType(BillingResponseCode.NETWORK_ERROR));
        assertEquals(ErrorType.FEATURE_NOT_SUPPORTED, connector.findErrorType(BillingResponseCode.FEATURE_NOT_SUPPORTED));

        @SuppressWarnings("deprecation")
        int serviceTimeout = BillingResponseCode.SERVICE_TIMEOUT;
        assertEquals(ErrorType.BILLING_ERROR, connector.findErrorType(serviceTimeout));
        assertEquals(ErrorType.BILLING_ERROR, connector.findErrorType(BillingResponseCode.OK));
        assertEquals(ErrorType.BILLING_ERROR, connector.findErrorType(999));
    }

    @Test
    public void findUnfetchedProductReason_mapsAllStatusCodes() {
        assertEquals("not found. Make sure it is configured correctly in the Play Console",
                connector.findUnfetchedProductReason(null));
        assertEquals("not found. Make sure it exists and is active in the Play Console",
                connector.findUnfetchedProductReason(UnfetchedProduct.StatusCode.PRODUCT_NOT_FOUND));
        assertEquals("has an invalid format. Make sure it matches the product ID in the Play Console",
                connector.findUnfetchedProductReason(UnfetchedProduct.StatusCode.INVALID_PRODUCT_ID_FORMAT));
        assertEquals("has no offer the user is eligible for",
                connector.findUnfetchedProductReason(UnfetchedProduct.StatusCode.NO_ELIGIBLE_OFFER));
        assertEquals("could not be fetched for an unknown reason",
                connector.findUnfetchedProductReason(UnfetchedProduct.StatusCode.UNKNOWN));

        String crossSellReason = connector.findUnfetchedProductReason(UnfetchedProduct.StatusCode.NOT_ELIGIBLE_FOR_CROSS_SELL);
        assertEquals("could not be fetched (status code: " + UnfetchedProduct.StatusCode.NOT_ELIGIBLE_FOR_CROSS_SELL + ")",
                crossSellReason);
        assertTrue(connector.findUnfetchedProductReason(42).contains("42"));
    }

    private void assertConnectThrowsIllegalArgument() {
        try {
            connector.connect();
            fail("Expected IllegalArgumentException");
        } catch (IllegalArgumentException expected) {
            // Expected validation error
        }
    }
}
