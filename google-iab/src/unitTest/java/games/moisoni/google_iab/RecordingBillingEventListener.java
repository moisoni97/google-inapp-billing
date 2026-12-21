package games.moisoni.google_iab;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;

import games.moisoni.google_iab.listener.BillingEventListener;
import games.moisoni.google_iab.model.BillingResponse;
import games.moisoni.google_iab.model.ProductInfo;
import games.moisoni.google_iab.model.PurchaseInfo;
import games.moisoni.google_iab.type.ProductType;

final class RecordingBillingEventListener implements BillingEventListener {

    static final class FetchedPurchasesEvent {
        final ProductType productType;
        final List<PurchaseInfo> purchases;

        FetchedPurchasesEvent(ProductType productType, List<PurchaseInfo> purchases) {
            this.productType = productType;
            this.purchases = purchases;
        }
    }

    static final class ProductQueryErrorEvent {
        final String productId;
        final BillingResponse response;

        ProductQueryErrorEvent(String productId, BillingResponse response) {
            this.productId = productId;
            this.response = response;
        }
    }

    final List<List<ProductInfo>> productsFetchedEvents = new ArrayList<>();
    final List<FetchedPurchasesEvent> purchasedProductsFetchedEvents = new ArrayList<>();
    final List<List<PurchaseInfo>> productsPurchasedEvents = new ArrayList<>();
    final List<PurchaseInfo> acknowledgedPurchases = new ArrayList<>();
    final List<PurchaseInfo> consumedPurchases = new ArrayList<>();
    final List<BillingResponse> billingErrors = new ArrayList<>();
    final List<ProductQueryErrorEvent> productQueryErrors = new ArrayList<>();
    int totalEvents = 0;

    @Override
    public void onProductsFetched(@NonNull List<ProductInfo> productDetails) {
        totalEvents++;
        productsFetchedEvents.add(productDetails);
    }

    @Override
    public void onPurchasedProductsFetched(@NonNull ProductType productType, @NonNull List<PurchaseInfo> purchases) {
        totalEvents++;
        purchasedProductsFetchedEvents.add(new FetchedPurchasesEvent(productType, purchases));
    }

    @Override
    public void onProductsPurchased(@NonNull List<PurchaseInfo> purchases) {
        totalEvents++;
        productsPurchasedEvents.add(purchases);
    }

    @Override
    public void onPurchaseAcknowledged(@NonNull PurchaseInfo purchase) {
        totalEvents++;
        acknowledgedPurchases.add(purchase);
    }

    @Override
    public void onPurchaseConsumed(@NonNull PurchaseInfo purchase) {
        totalEvents++;
        consumedPurchases.add(purchase);
    }

    @Override
    public void onBillingError(@NonNull BillingConnector billingConnector, @NonNull BillingResponse response) {
        totalEvents++;
        billingErrors.add(response);
    }

    @Override
    public void onProductQueryError(@NonNull String productId, @NonNull BillingResponse response) {
        totalEvents++;
        productQueryErrors.add(new ProductQueryErrorEvent(productId, response));
    }

    void clear() {
        productsFetchedEvents.clear();
        purchasedProductsFetchedEvents.clear();
        productsPurchasedEvents.clear();
        acknowledgedPurchases.clear();
        consumedPurchases.clear();
        billingErrors.clear();
        productQueryErrors.clear();
        totalEvents = 0;
    }
}
