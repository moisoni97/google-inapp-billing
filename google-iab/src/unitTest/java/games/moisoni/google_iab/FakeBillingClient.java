package games.moisoni.google_iab;

import android.app.Activity;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.AcknowledgePurchaseResponseListener;
import com.android.billingclient.api.AlternativeBillingOnlyAvailabilityListener;
import com.android.billingclient.api.AlternativeBillingOnlyInformationDialogListener;
import com.android.billingclient.api.AlternativeBillingOnlyReportingDetailsListener;
import com.android.billingclient.api.BillingChoiceInfoResponseListener;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingConfigResponseListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingProgramAvailabilityListener;
import com.android.billingclient.api.BillingProgramInformationDialogListener;
import com.android.billingclient.api.BillingProgramInformationDialogParams;
import com.android.billingclient.api.BillingProgramReportingDetailsListener;
import com.android.billingclient.api.BillingProgramReportingDetailsParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.BillingTestObjects;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.ConsumeResponseListener;
import com.android.billingclient.api.ExternalOfferAvailabilityListener;
import com.android.billingclient.api.ExternalOfferInformationDialogListener;
import com.android.billingclient.api.ExternalOfferReportingDetailsListener;
import com.android.billingclient.api.GetBillingChoiceInfoParams;
import com.android.billingclient.api.GetBillingConfigParams;
import com.android.billingclient.api.InAppMessageParams;
import com.android.billingclient.api.InAppMessageResponseListener;
import com.android.billingclient.api.LaunchExternalLinkParams;
import com.android.billingclient.api.LaunchExternalLinkResponseListener;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.ProductDetailsResponseListener;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.PurchasesResponseListener;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryProductDetailsResult;
import com.android.billingclient.api.QueryPurchasesParams;
import com.android.billingclient.api.SubscriptionManagementActionFlowParams;
import com.android.billingclient.api.SubscriptionManagementActionFlowResponseListener;
import com.android.billingclient.api.UnfetchedProduct;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class FakeBillingClient extends BillingClient {

    static final class PendingProductDetailsQuery {
        final String productType;
        final List<String> productIds;
        final ProductDetailsResponseListener listener;

        PendingProductDetailsQuery(String productType, List<String> productIds, ProductDetailsResponseListener listener) {
            this.productType = productType;
            this.productIds = productIds;
            this.listener = listener;
        }

        void respondOk(List<ProductDetails> details) {
            respondOk(details, Collections.emptyList());
        }

        void respondOk(List<ProductDetails> details, List<UnfetchedProduct> unfetched) {
            listener.onProductDetailsResponse(
                    TestBillingFixtures.billingResult(BillingResponseCode.OK),
                    QueryProductDetailsResult.create(details, unfetched));
        }

        void respondError(int responseCode, String debugMessage) {
            listener.onProductDetailsResponse(
                    TestBillingFixtures.billingResult(responseCode, debugMessage),
                    QueryProductDetailsResult.create(Collections.emptyList(), Collections.emptyList()));
        }
    }

    static final class PendingPurchasesQuery {
        final String productType;
        final PurchasesResponseListener listener;

        PendingPurchasesQuery(String productType, PurchasesResponseListener listener) {
            this.productType = productType;
            this.listener = listener;
        }

        void respondOk(List<Purchase> purchases) {
            listener.onQueryPurchasesResponse(
                    TestBillingFixtures.billingResult(BillingResponseCode.OK),
                    purchases);
        }
    }

    static final class PendingConsume {
        final String purchaseToken;
        final ConsumeResponseListener listener;

        PendingConsume(String purchaseToken, ConsumeResponseListener listener) {
            this.purchaseToken = purchaseToken;
            this.listener = listener;
        }

        void respondOk() {
            listener.onConsumeResponse(TestBillingFixtures.billingResult(BillingResponseCode.OK), purchaseToken);
        }
    }

    static final class PendingAcknowledge {
        final String purchaseToken;
        final AcknowledgePurchaseResponseListener listener;

        PendingAcknowledge(String purchaseToken, AcknowledgePurchaseResponseListener listener) {
            this.purchaseToken = purchaseToken;
            this.listener = listener;
        }

        void respondOk() {
            listener.onAcknowledgePurchaseResponse(TestBillingFixtures.billingResult(BillingResponseCode.OK));
        }
    }

    static final class LaunchedFlow {
        final Activity activity;
        final String productId;
        @Nullable
        final String offerToken;
        final BillingFlowParams params;

        LaunchedFlow(Activity activity, String productId, @Nullable String offerToken, BillingFlowParams params) {
            this.activity = activity;
            this.productId = productId;
            this.offerToken = offerToken;
            this.params = params;
        }
    }

    private volatile boolean ready = false;
    private volatile int connectionState = ConnectionState.DISCONNECTED;
    private volatile BillingClientStateListener currentStateListener;
    private final Map<String, BillingResult> featureSupportResults = new HashMap<>();

    int startConnectionCount = 0;
    int endConnectionCount = 0;

    final List<PendingProductDetailsQuery> productDetailsQueries = new ArrayList<>();
    final List<PendingPurchasesQuery> purchasesQueries = new ArrayList<>();
    final List<PendingConsume> consumeRequests = new ArrayList<>();
    final List<PendingAcknowledge> acknowledgeRequests = new ArrayList<>();
    final List<LaunchedFlow> launchedFlows = new ArrayList<>();

    void setSubscriptionsSupportResult(BillingResult result) {
        featureSupportResults.put(FeatureType.SUBSCRIPTIONS, result);
    }

    void completeConnectionOk() {
        completeConnection(TestBillingFixtures.billingResult(BillingResponseCode.OK));
    }

    void completeConnection(BillingResult result) {
        BillingClientStateListener listener = currentStateListener;
        if (listener == null) {
            throw new IllegalStateException("No active startConnection listener");
        }
        if (result.getResponseCode() == BillingResponseCode.OK) {
            ready = true;
            connectionState = ConnectionState.CONNECTED;
        } else {
            ready = false;
            connectionState = ConnectionState.DISCONNECTED;
        }
        listener.onBillingSetupFinished(result);
    }

    void disconnectService() {
        BillingClientStateListener listener = currentStateListener;
        if (listener == null) {
            throw new IllegalStateException("No active startConnection listener");
        }
        ready = false;
        connectionState = ConnectionState.DISCONNECTED;
        listener.onBillingServiceDisconnected();
    }

    PendingProductDetailsQuery takeProductDetailsQuery(String productType) {
        for (int i = 0; i < productDetailsQueries.size(); i++) {
            if (productType.equals(productDetailsQueries.get(i).productType)) {
                return productDetailsQueries.remove(i);
            }
        }
        throw new AssertionError("Expected pending product details query for type: " + productType);
    }

    PendingPurchasesQuery takePurchasesQuery(String productType) {
        for (int i = 0; i < purchasesQueries.size(); i++) {
            if (productType.equals(purchasesQueries.get(i).productType)) {
                return purchasesQueries.remove(i);
            }
        }
        throw new AssertionError("Expected pending purchases query for type: " + productType);
    }

    @Override
    public int getConnectionState() {
        return connectionState;
    }

    @NonNull
    @Override
    public BillingResult isFeatureSupported(@NonNull String feature) {
        BillingResult result = featureSupportResults.get(feature);
        return result != null ? result : TestBillingFixtures.billingResult(BillingResponseCode.OK);
    }

    @Override
    public boolean isReady() {
        return ready;
    }

    @Override
    public void startConnection(@NonNull BillingClientStateListener listener) {
        startConnectionCount++;
        connectionState = ConnectionState.CONNECTING;
        currentStateListener = listener;
    }

    @Override
    public void endConnection() {
        endConnectionCount++;
        ready = false;
        connectionState = ConnectionState.CLOSED;
    }

    @NonNull
    @Override
    public BillingResult launchBillingFlow(@NonNull Activity activity, @NonNull BillingFlowParams params) {
        launchedFlows.add(new LaunchedFlow(
                activity,
                BillingTestObjects.getFirstProductId(params),
                BillingTestObjects.getFirstOfferToken(params),
                params));
        return TestBillingFixtures.billingResult(BillingResponseCode.OK);
    }

    @Override
    public void queryPurchasesAsync(@NonNull QueryPurchasesParams params, @NonNull PurchasesResponseListener listener) {
        purchasesQueries.add(new PendingPurchasesQuery(BillingTestObjects.getProductType(params), listener));
    }

    @Override
    public void queryProductDetailsAsync(@NonNull QueryProductDetailsParams params, @NonNull ProductDetailsResponseListener listener) {
        productDetailsQueries.add(new PendingProductDetailsQuery(
                BillingTestObjects.getProductType(params),
                BillingTestObjects.getProductIds(params),
                listener));
    }

    @Override
    public void consumeAsync(@NonNull ConsumeParams consumeParams, @NonNull ConsumeResponseListener listener) {
        consumeRequests.add(new PendingConsume(consumeParams.getPurchaseToken(), listener));
    }

    @Override
    public void acknowledgePurchase(@NonNull AcknowledgePurchaseParams acknowledgePurchaseParams, @NonNull AcknowledgePurchaseResponseListener listener) {
        acknowledgeRequests.add(new PendingAcknowledge(acknowledgePurchaseParams.getPurchaseToken(), listener));
    }

    @NonNull
    @Override
    public Set<SubscriptionManagementActionFlowParams.SubscriptionManagementAction> getSupportedSubscriptionManagementActions() {
        return Collections.emptySet();
    }

    @Override
    public void launchSubscriptionManagementActionFlow(@NonNull Activity activity, @NonNull SubscriptionManagementActionFlowParams params, @NonNull SubscriptionManagementActionFlowResponseListener listener) {
        throw new UnsupportedOperationException();
    }

    @NonNull
    @Override
    public BillingResult showInAppMessages(@NonNull Activity activity, @NonNull InAppMessageParams params, @NonNull InAppMessageResponseListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void getBillingConfigAsync(@NonNull GetBillingConfigParams params, @NonNull BillingConfigResponseListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void isAlternativeBillingOnlyAvailableAsync(@NonNull AlternativeBillingOnlyAvailabilityListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void createAlternativeBillingOnlyReportingDetailsAsync(@NonNull AlternativeBillingOnlyReportingDetailsListener listener) {
        throw new UnsupportedOperationException();
    }

    @NonNull
    @Override
    public BillingResult showAlternativeBillingOnlyInformationDialog(@NonNull Activity activity, @NonNull AlternativeBillingOnlyInformationDialogListener listener) {
        throw new UnsupportedOperationException();
    }

    @Deprecated
    @Override
    public void isExternalOfferAvailableAsync(@NonNull ExternalOfferAvailabilityListener listener) {
        throw new UnsupportedOperationException();
    }

    @Deprecated
    @Override
    public void createExternalOfferReportingDetailsAsync(@NonNull ExternalOfferReportingDetailsListener listener) {
        throw new UnsupportedOperationException();
    }

    @Deprecated
    @NonNull
    @Override
    public BillingResult showExternalOfferInformationDialog(@NonNull Activity activity, @NonNull ExternalOfferInformationDialogListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void isBillingProgramAvailableAsync(int program, @NonNull BillingProgramAvailabilityListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void createBillingProgramReportingDetailsAsync(@NonNull BillingProgramReportingDetailsParams params, @NonNull BillingProgramReportingDetailsListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void launchExternalLink(@NonNull Activity activity, @NonNull LaunchExternalLinkParams params, @NonNull LaunchExternalLinkResponseListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void showBillingProgramInformationDialog(@NonNull Activity activity, @NonNull BillingProgramInformationDialogParams params, @NonNull BillingProgramInformationDialogListener listener) {
        throw new UnsupportedOperationException();
    }

    @Override
    public void getBillingChoiceInfoAsync(@NonNull GetBillingChoiceInfoParams params, @NonNull BillingChoiceInfoResponseListener listener) {
        throw new UnsupportedOperationException();
    }
}
