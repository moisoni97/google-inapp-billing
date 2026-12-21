package com.android.billingclient.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

public final class BillingTestObjects {

    private BillingTestObjects() {
    }

    @NonNull
    public static ProductDetails productDetailsFromJson(@NonNull String json) {
        try {
            return new ProductDetails(json);
        } catch (Exception e) {
            throw new IllegalStateException("Failed to create ProductDetails from test JSON", e);
        }
    }

    @NonNull
    public static UnfetchedProduct unfetchedProductFromJson(@NonNull String json) {
        try {
            return new UnfetchedProduct(json);
        } catch (JSONException e) {
            throw new IllegalStateException("Failed to create UnfetchedProduct from test JSON", e);
        }
    }

    @NonNull
    public static ProductDetails.PricingPhase pricingPhaseFromJson(@NonNull JSONObject json) {
        return new ProductDetails.PricingPhase(json);
    }

    @NonNull
    public static String getProductType(@NonNull QueryProductDetailsParams params) {
        return params.a();
    }

    @NonNull
    public static List<String> getProductIds(@NonNull QueryProductDetailsParams params) {
        List<?> products = params.b();
        List<String> ids = new ArrayList<>(products.size());
        for (Object item : products) {
            ids.add(((QueryProductDetailsParams.Product) item).a());
        }
        return ids;
    }

    @NonNull
    public static String getProductType(@NonNull QueryPurchasesParams params) {
        return params.a();
    }

    @NonNull
    public static String getFirstProductId(@NonNull BillingFlowParams params) {
        BillingFlowParams.ProductDetailsParams first = (BillingFlowParams.ProductDetailsParams) params.i().get(0);
        return first.b().getProductId();
    }

    @Nullable
    public static String getFirstOfferToken(@NonNull BillingFlowParams params) {
        BillingFlowParams.ProductDetailsParams first = (BillingFlowParams.ProductDetailsParams) params.i().get(0);
        return first.a();
    }
}
