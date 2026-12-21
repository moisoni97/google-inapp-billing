package games.moisoni.google_inapp_billing;

import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.widget.Button;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import java.util.ArrayList;
import java.util.List;

import games.moisoni.google_iab.BillingConnector;
import games.moisoni.google_iab.listener.BillingEventListener;
import games.moisoni.google_iab.status.PurchasedResult;
import games.moisoni.google_iab.type.ProductType;
import games.moisoni.google_iab.model.BillingResponse;
import games.moisoni.google_iab.model.ProductInfo;
import games.moisoni.google_iab.model.PurchaseInfo;

/**
 * This is an example of how to implement a one-time product purchase
 * Below, you'll see a simple "remove ads button" scenario
 * <p>
 * Following this logic, you'll be able to integrate any one-time product purchase or subscriptions
 * <p>
 * We have a boolean variable "userPrefersAdFree" that will be `true` only when the API successfully acknowledges the purchase
 * The state of the variable will be saved using SharedPreferences so we can retrieve it in other activities/fragments
 * Before showing the ads, we'll always check the value of the variable and proceed only if its value is set to `false`
 * <p>
 * The logic is simple and should be self-explanatory
 */
public class RemoveAdsExampleActivity extends AppCompatActivity {

    private static final String TAG = "RemoveAdsExample";

    private BillingConnector billingConnector;
    private Button removeAdsButton;

    // This is the variable in which we'll store the status of the purchase
    // Once we'll have the data stored, we can retrieve it in any activity or fragment,
    // to update the code and the UI accordingly to the user purchase
    private boolean userPrefersAdFree = false;

    // Only surface connection errors after the user starts a purchase, not during background retries
    private boolean showPurchaseErrors = false;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_remove_ads_example);

        loadUserPreferences();
        initializeBillingClient();
        removeAds();
    }

    private void loadUserPreferences() {
        // Must be initialized once before it's used (usually in your Application class)
        new SharedPrefsHelper.Builder()
                .setContext(getApplicationContext())
                .setUseDefaultSharedPreference(true)
                .build();

        // Here we are loading the data into our variable
        // It's very important to call this before trying to access the variable so you'll have the correct status of the purchase
        // Notice this is the first thing called in the "onCreate" method
        userPrefersAdFree = SharedPrefsHelper.getBoolean("userPrefersAdFree", false);
    }

    private void initializeBillingClient() {
        List<String> nonConsumableIds = new ArrayList<>();
        nonConsumableIds.add(getString(R.string.remove_ads_play_console_id));

        billingConnector = new BillingConnector(this, getString(R.string.license_key_play_console), getLifecycle())
                .setNonConsumableIds(nonConsumableIds)
                .autoAcknowledge()
                .enableLogging()
                .connect();

        billingConnector.setBillingEventListener(new BillingEventListener() {
            @Override
            public void onProductsFetched(@NonNull List<ProductInfo> productDetails) {

            }

            // This IS the listener in which we can restore previous purchases
            // It's triggered after connecting and each time the activity resumes, so it also keeps the status in sync (e.g. after a refund)
            @Override
            public void onPurchasedProductsFetched(@NonNull ProductType productType, @NonNull List<PurchaseInfo> purchases) {
                if (productType != ProductType.INAPP) {
                    return;
                }

                PurchaseInfo removeAdsPurchase = findRemoveAdsPurchase(purchases);

                if (removeAdsPurchase != null && removeAdsPurchase.isAcknowledged() && !userPrefersAdFree) {
                    // Here we are saving the purchase status into our "userPrefersAdFree" variable
                    // A purchase that is not acknowledged yet is granted in onPurchaseAcknowledged
                    userPrefersAdFree = true;
                    SharedPrefsHelper.putBoolean("userPrefersAdFree", true);
                    updateRemoveAdsButton();

                    Toast.makeText(RemoveAdsExampleActivity.this, "The previous purchase was successfully restored.", Toast.LENGTH_SHORT).show();
                } else if (removeAdsPurchase == null && userPrefersAdFree
                        && billingConnector.isPurchased(getString(R.string.remove_ads_play_console_id)) == PurchasedResult.NO) {
                    // The product is no longer owned (e.g. refunded), so ads are shown again
                    userPrefersAdFree = false;
                    SharedPrefsHelper.putBoolean("userPrefersAdFree", false);
                    updateRemoveAdsButton();
                }
            }

            // This IS NOT the listener in which we'll give user entitlement for purchases (the purchase can still be PENDING, see README.md)
            @Override
            public void onProductsPurchased(@NonNull List<PurchaseInfo> purchases) {
                showPurchaseErrors = false;
            }

            // This IS the listener in which we'll give user entitlement for purchases (the README.md explains why)
            @Override
            public void onPurchaseAcknowledged(@NonNull PurchaseInfo purchase) {
                String acknowledgedProduct = purchase.getProduct();

                if (acknowledgedProduct.equalsIgnoreCase(getString(R.string.remove_ads_play_console_id))) {

                    // Here we are saving the purchase status into our "userPrefersAdFree" variable
                    userPrefersAdFree = true;
                    SharedPrefsHelper.putBoolean("userPrefersAdFree", true);
                    updateRemoveAdsButton();

                    Toast.makeText(RemoveAdsExampleActivity.this, "The purchase was successfully made.", Toast.LENGTH_SHORT).show();
                }
            }

            @Override
            public void onPurchaseConsumed(@NonNull PurchaseInfo purchase) {

            }

            @Override
            public void onProductQueryError(@NonNull String productId, @NonNull BillingResponse response) {

            }

            @Override
            public void onBillingError(@NonNull BillingConnector billingConnector, @NonNull BillingResponse response) {
                // Errors are reported for the connection too, not only for the purchase flow
                // Transient connection errors are retried automatically in the background, so only display
                // them when the user initiated a purchase
                switch (response.getErrorType()) {
                    case CLIENT_NOT_READY:
                        showPurchaseErrors = false;
                        Toast.makeText(RemoveAdsExampleActivity.this, "Google Play is not ready yet. Please try again in a moment.", Toast.LENGTH_SHORT).show();
                        break;
                    case USER_CANCELED:
                        showPurchaseErrors = false;
                        break;
                    case ACKNOWLEDGE_WARNING:
                        // This response will be triggered when the purchase is still PENDING (reported once per purchase)
                        Toast.makeText(RemoveAdsExampleActivity.this, "The transaction is still pending. Please come back later to receive the purchase!", Toast.LENGTH_SHORT).show();
                        break;
                    case NETWORK_ERROR:
                    case SERVICE_UNAVAILABLE:
                        if (showPurchaseErrors) {
                            showPurchaseErrors = false;
                            Toast.makeText(RemoveAdsExampleActivity.this, "Google Play can't be reached at the moment. Check your internet connection!", Toast.LENGTH_SHORT).show();
                        } else {
                            Log.w(TAG, "Connection error: " + response.getErrorType() + " - " + response.getDebugMessage());
                        }
                        break;
                    case BILLING_UNAVAILABLE:
                        if (showPurchaseErrors) {
                            showPurchaseErrors = false;
                            // For example, the Play Store is outdated, no Google account is signed in, or billing is not available in the user's country
                            Toast.makeText(RemoveAdsExampleActivity.this, "Purchases are not available on this device or Google account.", Toast.LENGTH_SHORT).show();
                        } else {
                            Log.w(TAG, "Billing unavailable: " + response.getDebugMessage());
                        }
                        break;
                    case ERROR:
                        if (showPurchaseErrors) {
                            showPurchaseErrors = false;
                            Toast.makeText(RemoveAdsExampleActivity.this, "Something went wrong. Please try again later!", Toast.LENGTH_SHORT).show();
                        } else {
                            Log.w(TAG, "Billing error: " + response.getDebugMessage());
                        }
                        break;
                    case ITEM_ALREADY_OWNED:
                        showPurchaseErrors = false;
                        // The library refreshes the purchases after this error, onPurchasedProductsFetched restores the purchase
                        Toast.makeText(RemoveAdsExampleActivity.this, "You already own this product, restoring the purchase...", Toast.LENGTH_SHORT).show();
                        break;
                }
            }
        });
    }

    @Nullable
    private PurchaseInfo findRemoveAdsPurchase(@NonNull List<PurchaseInfo> purchases) {
        String removeAdsProductId = getString(R.string.remove_ads_play_console_id);
        for (PurchaseInfo purchaseInfo : purchases) {
            // PENDING purchases are listed too, only PURCHASED ones count
            if (purchaseInfo.getProduct().equalsIgnoreCase(removeAdsProductId) && purchaseInfo.isPurchased()) {
                return purchaseInfo;
            }
        }
        return null;
    }

    private void removeAds() {
        removeAdsButton = findViewById(R.id.remove_ads_button);
        updateRemoveAdsButton();
        removeAdsButton.setOnClickListener(v -> {
            showPurchaseErrors = true;
            billingConnector.purchase(RemoveAdsExampleActivity.this, getString(R.string.remove_ads_play_console_id));
        });
    }

    private void updateRemoveAdsButton() {
        removeAdsButton.setEnabled(!userPrefersAdFree);
        removeAdsButton.setVisibility(userPrefersAdFree ? View.GONE : View.VISIBLE);
    }
}