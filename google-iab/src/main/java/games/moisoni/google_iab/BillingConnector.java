package games.moisoni.google_iab;

import static com.android.billingclient.api.BillingClient.BillingResponseCode.BILLING_UNAVAILABLE;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.DEVELOPER_ERROR;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.ERROR;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.ITEM_NOT_OWNED;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.ITEM_UNAVAILABLE;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.NETWORK_ERROR;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.OK;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.SERVICE_DISCONNECTED;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE;
import static com.android.billingclient.api.BillingClient.BillingResponseCode.USER_CANCELED;
import static com.android.billingclient.api.BillingClient.FeatureType.SUBSCRIPTIONS;
import static com.android.billingclient.api.BillingClient.ProductType.INAPP;
import static com.android.billingclient.api.BillingClient.ProductType.SUBS;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;

import com.android.billingclient.api.AcknowledgePurchaseParams;
import com.android.billingclient.api.BillingClient;
import com.android.billingclient.api.BillingClientStateListener;
import com.android.billingclient.api.BillingFlowParams;
import com.android.billingclient.api.BillingResult;
import com.android.billingclient.api.ConsumeParams;
import com.android.billingclient.api.PendingPurchasesParams;
import com.android.billingclient.api.ProductDetails;
import com.android.billingclient.api.Purchase;
import com.android.billingclient.api.QueryProductDetailsParams;
import com.android.billingclient.api.QueryPurchasesParams;
import com.android.billingclient.api.UnfetchedProduct;

import java.io.IOException;
import java.security.PublicKey;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import games.moisoni.google_iab.listener.BillingEventAction;
import games.moisoni.google_iab.type.ErrorType;
import games.moisoni.google_iab.type.ProductType;
import games.moisoni.google_iab.status.PurchasedResult;
import games.moisoni.google_iab.type.SkuProductType;
import games.moisoni.google_iab.status.SupportState;
import games.moisoni.google_iab.listener.BillingEventListener;
import games.moisoni.google_iab.model.BillingResponse;
import games.moisoni.google_iab.model.ProductInfo;
import games.moisoni.google_iab.model.PurchaseInfo;

/**
 * Connects to Google Play Billing, fetches product details and owned purchases, launches purchase flows
 * and consumes / acknowledges purchases
 * <p>
 * Set the product IDs and options, then call connect(). Events are delivered to the BillingEventListener on the main thread
 */
public class BillingConnector implements DefaultLifecycleObserver {

    interface MainThreadScheduler {
        void post(@NonNull Runnable runnable);

        void postDelayed(@NonNull Runnable runnable, long delayMillis);

        void removeCallbacks(@NonNull Runnable runnable);

        void removeCallbacksAndMessages(@Nullable Object token);

        boolean isMainThread();
    }

    private static final class AndroidMainThreadScheduler implements MainThreadScheduler {
        private final Handler handler = new Handler(Looper.getMainLooper());

        @Override
        public void post(@NonNull Runnable runnable) {
            handler.post(runnable);
        }

        @Override
        public void postDelayed(@NonNull Runnable runnable, long delayMillis) {
            handler.postDelayed(runnable, delayMillis);
        }

        @Override
        public void removeCallbacks(@NonNull Runnable runnable) {
            handler.removeCallbacks(runnable);
        }

        @Override
        public void removeCallbacksAndMessages(@Nullable Object token) {
            handler.removeCallbacksAndMessages(token);
        }

        @Override
        public boolean isMainThread() {
            return Looper.myLooper() == Looper.getMainLooper();
        }
    }

    private final MainThreadScheduler mainThreadScheduler;
    @Nullable
    private final Boolean playStoreAvailabilityOverride;

    private static final String TAG = "BillingConnector";
    private static final int defaultResponseCode = 99; // Custom response code not used by the official BillingClient API

    private static final long RECONNECT_TIMER_START_MILLISECONDS = 1000L;
    private static final long RECONNECT_TIMER_MAX_TIME_MILLISECONDS = 1000L * 60L * 15L;
    private final AtomicLong reconnectMilliseconds = new AtomicLong(RECONNECT_TIMER_START_MILLISECONDS);

    private final String base64Key;
    private final Object publicKeyLock = new Object();
    private volatile boolean publicKeyInitialized = false;
    private PublicKey cachedPublicKey;

    private final Context context;
    private final AtomicReference<Lifecycle> lifecycleRef = new AtomicReference<>();

    private BillingClient billingClient;
    private volatile BillingEventListener billingEventListener;
    private volatile boolean isReleased = false;
    private boolean callbacksCleared = false;

    private final Object productIdsSync = new Object();
    private volatile List<String> consumableIds;
    private volatile List<String> nonConsumableIds;
    private volatile List<String> subscriptionIds;
    private volatile Map<String, SkuProductType> productTypeById = Collections.emptyMap();

    private final ConcurrentHashMap<String, ProductInfo> fetchedProductInfoMap = new ConcurrentHashMap<>();
    private final List<PurchaseInfo> purchasedProductsList = new ArrayList<>();

    private final Object purchasedProductsSync = new Object(); // Object for thread safety

    private final AtomicInteger productDetailsQueriesPending = new AtomicInteger(0);

    private final AtomicInteger connectionGeneration = new AtomicInteger(0);

    // Set when the product details query of that type succeeds (even if some products were not returned), reset on every new connection
    // The refreshPurchases() method re-runs only the queries that failed, so missing products are not reported again on every resume
    private volatile boolean queriedInAppDetails = false;
    private volatile boolean queriedSubsDetails = false;

    // Purchase tokens with a consume/acknowledge request in progress or already completed by this instance
    // Prevents duplicate requests and callbacks when purchase flows overlap (e.g. a purchase update during a purchases query)
    private final Set<String> handledPurchaseTokens = Collections.newSetFromMap(new ConcurrentHashMap<>());

    // A purchases query sent before the consumption finished can still return them, they must not be listed as owned again
    private final Set<String> consumedPurchaseTokens = new HashSet<>();

    // Purchase tokens of PENDING purchases already reported by the automatic consumption/acknowledgment
    // Purchases are refreshed on every resume and a PENDING payment can take a long time to clear, so the warning is reported once
    private final Set<String> warnedPendingPurchaseTokens = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private volatile boolean shouldAutoAcknowledge = false;
    private volatile boolean shouldAutoConsume = false;
    private volatile boolean shouldEnableLogging = false;

    private final AtomicBoolean isConnecting = new AtomicBoolean(false);

    private volatile boolean isConnected = false;
    private volatile boolean playStoreVerified = false;

    // Tracked per product type so one query does not wait for (or hide the failure of) the other
    // Only set by a successful query and never reset, so later refreshes keep the last known state
    private volatile boolean fetchedInAppPurchases = false;
    private volatile boolean fetchedSubsPurchases = false;

    private final Runnable retryConnectRunnable = () -> {
        if (isReleased || isConnected || isConnecting.get()) {
            return;
        }
        long currentVal, newVal;
        do {
            currentVal = reconnectMilliseconds.get();
            newVal = Math.min(currentVal * 2, RECONNECT_TIMER_MAX_TIME_MILLISECONDS);
        } while (!reconnectMilliseconds.compareAndSet(currentVal, newVal));
        connect();
    };

    /**
     * BillingConnector public constructor
     * <p>
     * Must be called on the main thread when a lifecycle is provided
     *
     * @param context   - is any context, only its application context is kept
     * @param base64Key - is the license key (public key) from Play Console, used to verify the signature of purchases
     *                  Null or empty disables the verification
     * @param lifecycle - (optional) the lifecycle object to automatically manage the BillingConnector's
     *                  lifecycle. If provided, purchases are refreshed each time the lifecycle owner resumes
     *                  and release() is called when it is destroyed. Can be null if manual lifecycle
     *                  management is preferred
     */
    public BillingConnector(@NonNull Context context, @Nullable String base64Key, @Nullable Lifecycle lifecycle) {
        this.context = context.getApplicationContext();
        this.base64Key = base64Key;
        this.mainThreadScheduler = new AndroidMainThreadScheduler();
        this.playStoreAvailabilityOverride = null;
        this.init();

        if (lifecycle != null) {
            this.lifecycleRef.set(lifecycle);
            lifecycle.addObserver(this);
        }
    }

    BillingConnector(@Nullable Context context,
                     @Nullable String base64Key,
                     @Nullable Lifecycle lifecycle,
                     @NonNull BillingClient billingClient,
                     @NonNull MainThreadScheduler mainThreadScheduler,
                     @Nullable Boolean playStoreInstalled) {
        this.context = context != null ? context.getApplicationContext() : null;
        this.base64Key = base64Key;
        this.mainThreadScheduler = mainThreadScheduler;
        this.playStoreAvailabilityOverride = playStoreInstalled;
        this.billingClient = billingClient;

        if (lifecycle != null) {
            this.lifecycleRef.set(lifecycle);
            lifecycle.addObserver(this);
        }
    }

    /**
     * To initialize BillingConnector
     */
    private void init() {
        // Intentionally not calling enableAutoServiceReconnection(): in Play Billing 9 it reconnects
        // lazily on API calls and makes isReady() return true even while disconnected, which conflicts
        // with BillingConnector's isConnected state, CLIENT_DISCONNECTED events, and automatic product/purchase re-sync
        billingClient = BillingClient.newBuilder(context)
                .enablePendingPurchases(PendingPurchasesParams.newBuilder().enablePrepaidPlans().enableOneTimeProducts().build())
                .setListener(this::onPurchasesUpdated)
                .build();
    }

    /**
     * Receives the result of every purchase flow
     * <p>
     * Also receives the errors returned immediately by BillingClient.launchBillingFlow()
     * (Play Billing posts them here as well), so this is the only place where purchase flow errors are reported
     */
    void onPurchasesUpdated(@NonNull BillingResult billingResult, @Nullable List<Purchase> purchases) {
        int responseCode = billingResult.getResponseCode();

        if (responseCode == OK) {
            if (purchases != null) {
                processPurchases(ProductType.COMBINED, purchases, false);
            } else {
                Log("Purchase flow: finished with OK response but no purchases were returned");
            }
            return;
        }

        ErrorType errorType = findErrorType(responseCode);

        if (responseCode == USER_CANCELED) {
            Log("Purchase flow: user pressed back or canceled a dialog." + " Response code: " + responseCode);
        } else {
            Log("Purchase flow: failed -> " + new BillingResponse(errorType, billingResult));
        }

        postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                new BillingResponse(errorType, billingResult)));

        // Re-sync owned purchases, e.g. to consume a consumable that is still owned
        if (responseCode == ITEM_ALREADY_OWNED) {
            refreshPurchases();
        }
    }

    /**
     * To attach an event listener to establish a bridge with the caller
     * <p>
     * Events are posted to the main thread and the listener is read when each event is delivered,
     * so setting it before or right after connect() (on the main thread) misses no event
     * Events delivered while no listener is set are dropped
     */
    public final void setBillingEventListener(@Nullable BillingEventListener billingEventListener) {
        this.billingEventListener = billingEventListener;
    }

    /**
     * To set consumable products IDs
     * <p>
     * Consumables can be purchased again once consumed. Must be called before connect()
     */
    @NonNull
    public final BillingConnector setConsumableIds(@Nullable List<String> consumableIds) {
        List<String> copy = consumableIds != null ? Collections.unmodifiableList(new ArrayList<>(consumableIds)) : null;
        synchronized (productIdsSync) {
            this.consumableIds = copy;
            rebuildProductTypeIndexLocked();
        }
        return this;
    }

    /**
     * To set non-consumable products IDs
     * <p>
     * Non-consumables are purchased once and acknowledged. Must be called before connect()
     */
    @NonNull
    public final BillingConnector setNonConsumableIds(@Nullable List<String> nonConsumableIds) {
        List<String> copy = nonConsumableIds != null ? Collections.unmodifiableList(new ArrayList<>(nonConsumableIds)) : null;
        synchronized (productIdsSync) {
            this.nonConsumableIds = copy;
            rebuildProductTypeIndexLocked();
        }
        return this;
    }

    /**
     * To set subscription products IDs
     * <p>
     * Subscriptions are acknowledged. Must be called before connect()
     */
    @NonNull
    public final BillingConnector setSubscriptionIds(@Nullable List<String> subscriptionIds) {
        List<String> copy = subscriptionIds != null ? Collections.unmodifiableList(new ArrayList<>(subscriptionIds)) : null;
        synchronized (productIdsSync) {
            this.subscriptionIds = copy;
            rebuildProductTypeIndexLocked();
        }
        return this;
    }

    private void rebuildProductTypeIndexLocked() {
        List<String> consumables = consumableIds;
        List<String> nonConsumables = nonConsumableIds;
        List<String> subs = subscriptionIds;

        int totalSize = (consumables != null ? consumables.size() : 0)
                + (nonConsumables != null ? nonConsumables.size() : 0)
                + (subs != null ? subs.size() : 0);
        if (totalSize == 0) {
            productTypeById = Collections.emptyMap();
            return;
        }

        Map<String, SkuProductType> map = new HashMap<>(totalSize);
        if (subs != null) {
            for (String id : subs) {
                if (id != null) {
                    map.put(id, SkuProductType.SUBSCRIPTION);
                }
            }
        }
        if (nonConsumables != null) {
            for (String id : nonConsumables) {
                if (id != null) {
                    map.put(id, SkuProductType.NON_CONSUMABLE);
                }
            }
        }
        if (consumables != null) {
            for (String id : consumables) {
                if (id != null) {
                    map.put(id, SkuProductType.CONSUMABLE);
                }
            }
        }
        productTypeById = Collections.unmodifiableMap(map);
    }

    /**
     * To auto acknowledge the purchase
     * <p>
     * Non-consumable and subscription purchases are acknowledged as soon as they are PURCHASED
     * Without it, call acknowledgePurchase() within 3 days, otherwise Google refunds the purchase
     */
    @NonNull
    public final BillingConnector autoAcknowledge() {
        shouldAutoAcknowledge = true;
        return this;
    }

    /**
     * To auto consume the purchase
     * <p>
     * Consumable purchases are consumed as soon as they are PURCHASED
     * Without it, call consumePurchase() within 3 days, otherwise Google refunds the purchase
     */
    @NonNull
    public final BillingConnector autoConsume() {
        shouldAutoConsume = true;
        return this;
    }

    /**
     * To enable logging for debugging
     * <p>
     * Logs to Logcat with the tag "BillingConnector". Don't enable it in release builds
     */
    @NonNull
    public final BillingConnector enableLogging() {
        shouldEnableLogging = true;
        return this;
    }

    /**
     * Returns the state of the billing client
     * <p>
     * True when the billing client is connected and product details have been fetched,
     * purchase() and subscribe() require it
     */
    public final boolean isReady() {
        return isConnected && billingClient != null && billingClient.isReady() && !fetchedProductInfoMap.isEmpty();
    }

    /**
     * Returns a boolean state of the purchase before consuming or acknowledging it
     * <p>
     * Only requires a connected billing client, not fetched product details,
     * so owned products without available details can still be consumed or acknowledged
     *
     * @param purchaseInfo - is the purchase that has to be checked
     */
    private boolean checkPurchaseBeforeInteraction(@NonNull PurchaseInfo purchaseInfo) {
        if (isReleased) {
            return false;
        }

        if (billingClient == null || !billingClient.isReady()) {
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.CLIENT_NOT_READY,
                    "Client is not ready yet", defaultResponseCode)));
            return false;
        }

        if (isNullOrBlank(purchaseInfo.getPurchaseToken())) {
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Purchase token cannot be null or empty", defaultResponseCode)));
            return false;
        }
        return true;
    }

    private static boolean isNullOrBlank(@Nullable String value) {
        return value == null || value.trim().isEmpty();
    }

    private static boolean isInvalidActivity(@Nullable Activity activity) {
        return activity == null || activity.isFinishing() || activity.isDestroyed();
    }

    /**
     * Maps Google Billing response codes to ErrorType
     */
    ErrorType findErrorType(int responseCode) {
        switch (responseCode) {
            case USER_CANCELED:
                return ErrorType.USER_CANCELED;
            case SERVICE_UNAVAILABLE:
                return ErrorType.SERVICE_UNAVAILABLE;
            case BILLING_UNAVAILABLE:
                return ErrorType.BILLING_UNAVAILABLE;
            case ITEM_UNAVAILABLE:
                return ErrorType.ITEM_UNAVAILABLE;
            case DEVELOPER_ERROR:
                return ErrorType.DEVELOPER_ERROR;
            case ERROR:
                return ErrorType.ERROR;
            case ITEM_ALREADY_OWNED:
                return ErrorType.ITEM_ALREADY_OWNED;
            case ITEM_NOT_OWNED:
                return ErrorType.ITEM_NOT_OWNED;
            case SERVICE_DISCONNECTED:
                return ErrorType.CLIENT_DISCONNECTED;
            case NETWORK_ERROR:
                return ErrorType.NETWORK_ERROR;
            case FEATURE_NOT_SUPPORTED:
                return ErrorType.FEATURE_NOT_SUPPORTED;
            default:
                return ErrorType.BILLING_ERROR;
        }
    }

    /**
     * To connect the billing client with Google Play
     * <p>
     * Once connected, product details are fetched, then owned purchases. A lost connection is re-established automatically
     * <p>
     * Does nothing if the billing client is already connected or connecting, or after release()
     *
     * @throws IllegalArgumentException if no product IDs were set, a product ID is null,
     *                                  or a product ID appears more than once across the lists
     */
    @NonNull
    public final BillingConnector connect() {
        if (isReleased) {
            Log("Cannot connect: BillingConnector has already been released");
            return this;
        }

        if (isConnected || (billingClient != null && billingClient.isReady())) {
            Log("Billing service: already connected");
            return this;
        }

        // Atomically prevent concurrent connection attempts
        if (!isConnecting.compareAndSet(false, true)) {
            Log("Billing service: connection already in progress");
            return this;
        }

        if (!playStoreVerified) {
            boolean playStoreInstalled = playStoreAvailabilityOverride != null
                    ? playStoreAvailabilityOverride
                    : isPlayStoreInstalled(context);
            if (!playStoreInstalled) {
                isConnecting.set(false);
                postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.PLAY_STORE_NOT_INSTALLED,
                        "Google Play Store is not installed", BILLING_UNAVAILABLE)));
                return this;
            }
            playStoreVerified = true;
        }

        List<String> productInAppList = getInAppProductIds();
        List<String> productSubsList = getSubsProductIds();

        List<String> allProductList = new ArrayList<>(productInAppList.size() + productSubsList.size());
        allProductList.addAll(productInAppList);
        allProductList.addAll(productSubsList);

        // Check if any list is provided
        if (allProductList.isEmpty()) {
            isConnecting.set(false);
            throw new IllegalArgumentException("At least one list of consumables, non-consumables or subscriptions is needed");
        }

        // Check for null product IDs, Play Billing would otherwise throw later, inside the connection callback
        if (allProductList.contains(null)) {
            isConnecting.set(false);
            throw new IllegalArgumentException("Product IDs cannot be null");
        }

        // Check for duplicates product IDs
        int allIdsSize = allProductList.size();
        int allIdsSizeDistinct = new HashSet<>(allProductList).size();
        if (allIdsSize != allIdsSizeDistinct) {
            isConnecting.set(false);
            throw new IllegalArgumentException("The product ID must appear only once in a list. Also, it must not be in different lists");
        }

        Log("Billing service: connecting...");
        mainThreadScheduler.removeCallbacks(retryConnectRunnable);
        try {
            billingClient.startConnection(new BillingClientStateListener() {
                @Override
                public void onBillingServiceDisconnected() {
                    isConnected = false;
                    isConnecting.set(false);

                    if (isReleased) {
                        return;
                    }

                    postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.CLIENT_DISCONNECTED,
                            "Billing service: disconnected", defaultResponseCode)));

                    Log("Billing service: Trying to reconnect...");
                    retryBillingClientConnection();
                }

                @Override
                public void onBillingSetupFinished(@NonNull BillingResult billingResult) {
                    isConnecting.set(false);

                    if (isReleased) {
                        return;
                    }

                    switch (billingResult.getResponseCode()) {
                        case OK:
                            // Start a new generation so late responses from a previous connection are ignored
                            int generation = connectionGeneration.incrementAndGet();

                            // Keep existing fetchedProductInfoMap entries until new queries succeed so isReady() stays true across reconnects
                            queriedInAppDetails = false;
                            queriedSubsDetails = false;

                            int queryCount = 0;
                            if (!productInAppList.isEmpty()) queryCount++;
                            if (!productSubsList.isEmpty()) queryCount++;

                            // Set before isConnected, so a concurrent refreshPurchases() sees the sync in progress
                            productDetailsQueriesPending.set(queryCount);

                            isConnected = true;
                            Log("Billing service: connected");

                            // Reset the reconnect timer on successful connection
                            reconnectMilliseconds.set(RECONNECT_TIMER_START_MILLISECONDS);
                            mainThreadScheduler.removeCallbacks(retryConnectRunnable);

                            // Query consumable and non-consumable product details
                            if (!productInAppList.isEmpty()) {
                                queryProductDetails(INAPP, productInAppList, generation);
                            }

                            // Query subscription product details
                            if (!productSubsList.isEmpty()) {
                                queryProductDetails(SUBS, productSubsList, generation);
                            }
                            break;
                        case SERVICE_UNAVAILABLE:
                        case SERVICE_DISCONNECTED:
                        case NETWORK_ERROR:
                        case ERROR:
                            Log("Billing service: transient setup error -> " + billingResult.getResponseCode() + " " + billingResult.getDebugMessage());
                            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                                    new BillingResponse(findErrorType(billingResult.getResponseCode()), billingResult)));
                            retryBillingClientConnection();
                            break;
                        case BILLING_UNAVAILABLE:
                            Log("Billing service: unavailable");
                            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                                    new BillingResponse(ErrorType.BILLING_UNAVAILABLE, billingResult)));
                            break;
                        default:
                            Log("Billing service: error -> " + billingResult.getResponseCode() + " " + billingResult.getDebugMessage());
                            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                                    new BillingResponse(findErrorType(billingResult.getResponseCode()), billingResult)));
                            break;
                    }
                }
            });
        } catch (Exception e) {
            isConnecting.set(false);
            Log("Billing service: startConnection failed: " + e.getMessage());
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.BILLING_ERROR,
                    "Billing service connection failed: " + e.getMessage(), defaultResponseCode)));
        }

        return this;
    }

    /**
     * Returns whether any in-app (consumable or non-consumable) product IDs are configured
     */
    private boolean hasInAppProducts() {
        List<String> consumables = consumableIds;
        List<String> nonConsumables = nonConsumableIds;
        return (consumables != null && !consumables.isEmpty())
                || (nonConsumables != null && !nonConsumables.isEmpty());
    }

    /**
     * Returns whether any subscription product IDs are configured
     */
    private boolean hasSubsProducts() {
        List<String> subs = subscriptionIds;
        return subs != null && !subs.isEmpty();
    }

    /**
     * Returns the consumable and non-consumable product IDs
     */
    @NonNull
    private List<String> getInAppProductIds() {
        List<String> consumables = consumableIds;
        List<String> nonConsumables = nonConsumableIds;
        List<String> productInAppList = new ArrayList<>(
                (consumables != null ? consumables.size() : 0)
                        + (nonConsumables != null ? nonConsumables.size() : 0));

        if (consumables != null) {
            productInAppList.addAll(consumables);
        }

        if (nonConsumables != null) {
            productInAppList.addAll(nonConsumables);
        }
        return productInAppList;
    }

    /**
     * Returns the subscription product IDs
     */
    @NonNull
    private List<String> getSubsProductIds() {
        List<String> subs = subscriptionIds;
        return subs != null ? new ArrayList<>(subs) : new ArrayList<>();
    }

    /**
     * Re-syncs product details and owned purchases with Google Play
     * <p>
     * Called automatically when the lifecycle owner resumes (if a Lifecycle was provided to the constructor)
     * <p>
     * Re-runs the product details query of a product type whose last query failed (e.g. while offline),
     * which then queries owned purchases. Otherwise, it queries owned purchases directly, so purchases completed
     * outside the app (e.g. PENDING payments that cleared) are acknowledged/consumed
     * <p>
     * Products that Google Play did not return in a successful query are not queried again until the next connection,
     * so onProductQueryError() is reported once per connection, not on every refresh
     * <p>
     * Does nothing while the billing client is not connected, purchases are synced once the connection is established
     */
    public final void refreshPurchases() {
        if (isReleased) {
            return;
        }

        if (!isConnected || billingClient == null || !billingClient.isReady()) {
            Log("Refresh purchases: billing client is not connected yet, purchases will sync once connected");
            return;
        }

        List<String> productInAppList = getInAppProductIds();
        List<String> productSubsList = getSubsProductIds();

        // Re-run only the product details queries that failed, a successful one is not repeated even if some products were missing
        boolean shouldQueryInApp = !productInAppList.isEmpty() && !queriedInAppDetails;
        boolean shouldQuerySubs = !productSubsList.isEmpty() && !queriedSubsDetails;

        int queryCount = 0;
        if (shouldQueryInApp) queryCount++;
        if (shouldQuerySubs) queryCount++;

        // Skip while product details queries are running, they fetch owned purchases when they finish
        if (!productDetailsQueriesPending.compareAndSet(0, queryCount)) {
            Log("Refresh purchases: sync already in progress");
            return;
        }

        int generation = connectionGeneration.get();

        if (queryCount == 0) {
            Log("Refresh purchases: querying owned purchases...");
            fetchPurchasedProducts(generation);
            return;
        }

        Log("Refresh purchases: re-running failed product details queries...");

        if (shouldQueryInApp) {
            queryProductDetails(INAPP, productInAppList, generation);
        }

        if (shouldQuerySubs) {
            queryProductDetails(SUBS, productSubsList, generation);
        }
    }

    /**
     * Retries the billing client connection with exponential backoff
     * Max out at the time specified by RECONNECT_TIMER_MAX_TIME_MILLISECONDS (15 minutes)
     */
    private void retryBillingClientConnection() {
        synchronized (retryConnectRunnable) {
            if (isReleased) {
                return;
            }
            long currentDelay = reconnectMilliseconds.get();
            mainThreadScheduler.removeCallbacks(retryConnectRunnable);
            mainThreadScheduler.postDelayed(retryConnectRunnable, currentDelay);
        }
    }

    /**
     * Fires a query in Play Console to show products available to purchase
     *
     * @param generation - is the connection generation the query belongs to, responses from an earlier one are ignored
     */
    private void queryProductDetails(String productType, @NonNull List<String> productList, int generation) {
        List<QueryProductDetailsParams.Product> products = new ArrayList<>();
        for (String productId : productList) {
            products.add(QueryProductDetailsParams.Product.newBuilder()
                    .setProductId(productId)
                    .setProductType(productType)
                    .build());
        }

        QueryProductDetailsParams productDetailsParams = QueryProductDetailsParams.newBuilder()
                .setProductList(products)
                .build();

        billingClient.queryProductDetailsAsync(productDetailsParams, (billingResult, productDetailsResult) -> {
            // A reconnection happened since this query was sent, the new connection runs its own queries
            if (isReleased || generation != connectionGeneration.get()) {
                Log("Query Product Details: ignoring a response from a previous connection");
                return;
            }

            if (billingResult.getResponseCode() == OK) {
                // Products missing from a successful query are reported below, refreshPurchases() doesn't run it again
                if (productType.equals(SUBS)) {
                    queriedSubsDetails = true;
                } else {
                    queriedInAppDetails = true;
                }

                List<ProductDetails> productDetailsList = productDetailsResult.getProductDetailsList();

                HashSet<String> foundProductIds = new HashSet<>();
                for (ProductDetails details : productDetailsList) {
                    foundProductIds.add(details.getProductId());
                }

                // Play Billing reports why each product was not returned
                Map<String, Integer> unfetchedStatusCodes = new HashMap<>();
                List<UnfetchedProduct> unfetchedProducts = productDetailsResult.getUnfetchedProductList();
                for (UnfetchedProduct unfetchedProduct : unfetchedProducts) {
                    unfetchedStatusCodes.put(unfetchedProduct.getProductId(), unfetchedProduct.getStatusCode());
                }

                for (String productId : productList) {
                    if (!foundProductIds.contains(productId)) {
                        String errorMessage = "Product ID '" + productId + "' " + findUnfetchedProductReason(unfetchedStatusCodes.get(productId));
                        Log("Query Product Details: " + errorMessage);
                        postBillingEvent(listener -> listener.onProductQueryError(productId, new BillingResponse(ErrorType.PRODUCT_ID_QUERY_FAILED,
                                errorMessage, defaultResponseCode)));
                    }
                }

                List<ProductInfo> fetchedProductInfo = new ArrayList<>(productDetailsList.size());
                for (ProductDetails productDetails : productDetailsList) {
                    ProductInfo productInfo = generateProductInfo(productDetails);
                    fetchedProductInfo.add(productInfo);
                    fetchedProductInfoMap.put(productInfo.getProduct(), productInfo);
                }

                // Remove stale entries of this product type that were not returned in the latest OK response
                Iterator<Map.Entry<String, ProductInfo>> staleIterator = fetchedProductInfoMap.entrySet().iterator();
                while (staleIterator.hasNext()) {
                    Map.Entry<String, ProductInfo> entry = staleIterator.next();
                    if (Objects.equals(productType, entry.getValue().getType()) && !foundProductIds.contains(entry.getKey())) {
                        staleIterator.remove();
                    }
                }

                if (fetchedProductInfo.isEmpty()) {
                    Log("Query Product Details: No valid products found. Make sure product IDs are configured on Play Console");
                    postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.BILLING_ERROR,
                            "No products found", defaultResponseCode)));
                } else {
                    Log("Query Product Details: data found for " + fetchedProductInfo.size() + " products");

                    List<ProductInfo> immutableFetchedProducts = Collections.unmodifiableList(fetchedProductInfo);
                    switch (productType) {
                        case INAPP:
                        case SUBS:
                            postBillingEvent(listener -> listener.onProductsFetched(immutableFetchedProducts));
                            break;
                        default:
                            throw new IllegalStateException("Product type is not implemented");
                    }
                }
            } else {
                Log("Query Product Details: failed with response code: " + billingResult.getResponseCode());
                postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                        new BillingResponse(findErrorType(billingResult.getResponseCode()), billingResult)));
            }

            // Always unblock the pipeline when a query finishes (success, empty, or error)
            // Unblock the pipeline even if this specific query failed (API response code is not OK)
            if (productDetailsQueriesPending.decrementAndGet() == 0) {
                fetchPurchasedProducts(generation);
            }
        });
    }

    /**
     * Returns why the details of a product were not returned by Play Billing
     *
     * @param statusCode - is the UnfetchedProduct status code, or null if Play Billing did not report the product
     */
    @NonNull
    String findUnfetchedProductReason(@Nullable Integer statusCode) {
        if (statusCode == null) {
            return "not found. Make sure it is configured correctly in the Play Console";
        }

        switch (statusCode) {
            case UnfetchedProduct.StatusCode.PRODUCT_NOT_FOUND:
                return "not found. Make sure it exists and is active in the Play Console";
            case UnfetchedProduct.StatusCode.INVALID_PRODUCT_ID_FORMAT:
                return "has an invalid format. Make sure it matches the product ID in the Play Console";
            case UnfetchedProduct.StatusCode.NO_ELIGIBLE_OFFER:
                return "has no offer the user is eligible for";
            case UnfetchedProduct.StatusCode.UNKNOWN:
                return "could not be fetched for an unknown reason";
            default:
                return "could not be fetched (status code: " + statusCode + ")";
        }
    }

    /**
     * Returns a new ProductInfo object containing the product type and product details
     *
     * @param productDetails - is the object provided by the billing client API
     */
    @NonNull
    private ProductInfo generateProductInfo(@NonNull ProductDetails productDetails) {
        SkuProductType skuProductType;

        switch (productDetails.getProductType()) {
            case INAPP:
                boolean consumable = findSkuProductType(productDetails.getProductId()) == SkuProductType.CONSUMABLE;
                if (consumable) {
                    skuProductType = SkuProductType.CONSUMABLE;
                } else {
                    skuProductType = SkuProductType.NON_CONSUMABLE;
                }
                break;
            case SUBS:
                skuProductType = SkuProductType.SUBSCRIPTION;
                break;
            default:
                throw new IllegalStateException("Product type is not implemented correctly");
        }

        return new ProductInfo(skuProductType, productDetails);
    }

    /**
     * Returns the product type based on the product ID lists provided by the developer
     * <p>
     * Does not rely on ProductDetails, so owned products can be handled even when their details are unavailable
     *
     * @param productId - is the product ID to look up
     * @return the product type, or null if the product ID is not in any list
     */
    @Nullable
    private SkuProductType findSkuProductType(@Nullable String productId) {
        if (productId == null) {
            return null;
        }
        return productTypeById.get(productId);
    }

    /**
     * Returns purchases details for currently owned items without a network request
     *
     * @param generation - is the connection generation the query belongs to, responses from an earlier one are ignored
     */
    private void fetchPurchasedProducts(int generation) {
        if (isReleased || generation != connectionGeneration.get()) {
            return;
        }

        boolean hasInApp = hasInAppProducts();
        boolean hasSubs = hasSubsProducts();

        // Mark unconfigured types as fetched so isPurchased() does not stay stuck returning PURCHASED_PRODUCTS_NOT_FETCHED_YET
        if (!hasInApp) {
            fetchedInAppPurchases = true;
        }
        if (!hasSubs) {
            fetchedSubsPurchases = true;
        }

        if (billingClient != null && billingClient.isReady()) {
            if (hasInApp) {
                billingClient.queryPurchasesAsync(
                        QueryPurchasesParams.newBuilder().setProductType(INAPP).build(),
                        (billingResult, purchases) -> {
                            if (isReleased || generation != connectionGeneration.get()) {
                                Log("Query IN-APP Purchases: ignoring a response from a previous connection");
                                return;
                            }

                            if (billingResult.getResponseCode() == OK) {
                                if (purchases.isEmpty()) {
                                    Log("Query IN-APP Purchases: the list is empty");
                                } else {
                                    Log("Query IN-APP Purchases: data found and progress");
                                }

                                processPurchases(ProductType.INAPP, purchases, true);
                            } else {
                                Log("Query IN-APP Purchases: failed with response code: " + billingResult.getResponseCode() + " " + billingResult.getDebugMessage());
                                postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                                        new BillingResponse(ErrorType.FETCH_PURCHASED_PRODUCTS_ERROR, billingResult)));
                            }
                        }
                );
            }

            // Query subscription purchases only when subscriptions are configured and supported by the device
            if (hasSubs) {
                SupportState subsSupportState = isSubscriptionSupported();
                if (subsSupportState == SupportState.NOT_SUPPORTED) {
                    // Devices without subscription support cannot own subscriptions
                    fetchedSubsPurchases = true;
                } else if (subsSupportState == SupportState.SUPPORTED) {
                    billingClient.queryPurchasesAsync(
                            QueryPurchasesParams.newBuilder().setProductType(SUBS).build(),
                            (billingResult, purchases) -> {
                                if (isReleased || generation != connectionGeneration.get()) {
                                    Log("Query SUBS Purchases: ignoring a response from a previous connection");
                                    return;
                                }

                                if (billingResult.getResponseCode() == OK) {
                                    if (purchases.isEmpty()) {
                                        Log("Query SUBS Purchases: the list is empty");
                                    } else {
                                        Log("Query SUBS Purchases: data found and progress");
                                    }

                                    processPurchases(ProductType.SUBS, purchases, true);
                                } else {
                                    Log("Query SUBS Purchases: failed with response code: " + billingResult.getResponseCode() + " " + billingResult.getDebugMessage());
                                    postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                                            new BillingResponse(ErrorType.FETCH_PURCHASED_PRODUCTS_ERROR, billingResult)));
                                }
                            }
                    );
                }
            }
        } else {
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.FETCH_PURCHASED_PRODUCTS_ERROR,
                    "Billing client is not ready yet", defaultResponseCode)));
        }
    }

    /**
     * Before using subscriptions, device-support must be checked
     * Not all devices support subscriptions
     * <p>
     * Returns NOT_SUPPORTED when Play Billing reports FEATURE_NOT_SUPPORTED or BILLING_UNAVAILABLE,
     * and DISCONNECTED while the billing client is not connected or when a transient error occurs
     */
    @NonNull
    public SupportState isSubscriptionSupported() {
        if (isReleased || billingClient == null || !billingClient.isReady()) {
            Log("Subscriptions support check: client is not ready");
            return SupportState.DISCONNECTED;
        }

        BillingResult response = billingClient.isFeatureSupported(SUBSCRIPTIONS);
        int responseCode = response.getResponseCode();

        switch (responseCode) {
            case OK:
                Log("Subscriptions support check: success");
                return SupportState.SUPPORTED;
            case FEATURE_NOT_SUPPORTED:
            case BILLING_UNAVAILABLE:
                Log("Subscriptions support check: not supported -> " + responseCode + " " + response.getDebugMessage());
                return SupportState.NOT_SUPPORTED;
            case SERVICE_DISCONNECTED:
                Log("Subscriptions support check: billing service is disconnected");
                return SupportState.DISCONNECTED;
            default:
                Log("Subscriptions support check: transient error -> " + responseCode + " " + response.getDebugMessage());
                return SupportState.DISCONNECTED;
        }
    }

    /**
     * Checks purchases signature for more security
     */
    private void processPurchases(ProductType productType, @NonNull List<Purchase> allPurchases, boolean purchasedProductsFetched) {
        List<PurchaseInfo> signatureValidPurchases = new ArrayList<>();

        List<Purchase> validPurchases = new ArrayList<>();
        for (Purchase purchase : allPurchases) {
            if (isPurchaseSignatureValid(purchase)) {
                validPurchases.add(purchase);
            } else {
                // Report rejected purchases so a wrong license key or a tampered purchase does not fail silently
                List<Purchase.Product> purchaseProducts = purchase.getProductsList();
                List<String> rejectedProductIds = new ArrayList<>(purchaseProducts.size());
                for (Purchase.Product purchaseProduct : purchaseProducts) {
                    rejectedProductIds.add(purchaseProduct.getProductId());
                }
                String rejectedProducts = rejectedProductIds.toString();
                Log("Handling purchases: signature verification failed for products: " + rejectedProducts +
                        ". Make sure the license key matches the one from Play Console");

                postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.SIGNATURE_VERIFICATION_FAILED,
                        "Purchase signature verification failed for products: " + rejectedProducts, defaultResponseCode)));
            }
        }

        for (Purchase purchase : validPurchases) {
            for (Purchase.Product purchaseProduct : purchase.getProductsList()) {
                String productId = purchaseProduct.getProductId();
                ProductInfo foundProductInfo = fetchedProductInfoMap.get(productId);
                if (foundProductInfo != null) {
                    PurchaseInfo purchaseInfo = new PurchaseInfo(foundProductInfo, purchase);
                    signatureValidPurchases.add(purchaseInfo);
                    continue;
                }

                // Keep owned products even without details (deactivated product or failed details query)
                // Otherwise the user loses the entitlement and unacknowledged purchases get refunded
                SkuProductType skuProductType = findSkuProductType(productId);
                if (skuProductType != null) {
                    Log("Handling purchases: product details unavailable for owned product: " + productId);
                    signatureValidPurchases.add(new PurchaseInfo(skuProductType, productId, purchase));
                } else {
                    Log("Handling purchases: skipping product: " + productId + " because it is not in any product ID list");
                }
            }
        }

        // Synchronize access to purchasedProductsList
        synchronized (purchasedProductsSync) {
            // Drop purchases already consumed by this instance (the query may have been sent before the consumption finished)
            Iterator<PurchaseInfo> consumedIterator = signatureValidPurchases.iterator();
            while (consumedIterator.hasNext()) {
                PurchaseInfo purchaseInfo = consumedIterator.next();
                if (consumedPurchaseTokens.contains(purchaseInfo.getPurchaseToken())) {
                    Log("Handling purchases: ignoring already consumed purchase: " + purchaseInfo.getProduct());
                    consumedIterator.remove();
                }
            }

            // Clear existing purchases of this type when fetching (to avoid duplicates)
            if (purchasedProductsFetched) {
                Iterator<PurchaseInfo> iterator = purchasedProductsList.iterator();
                while (iterator.hasNext()) {
                    PurchaseInfo purchaseInfo = iterator.next();
                    boolean isSubscription = purchaseInfo.getSkuProductType() == SkuProductType.SUBSCRIPTION;

                    if (productType == ProductType.SUBS && isSubscription) {
                        iterator.remove();
                    } else if (productType == ProductType.INAPP && !isSubscription) {
                        iterator.remove();
                    } else if (productType == ProductType.COMBINED) {
                        iterator.remove();
                    }
                }
            } else if (!signatureValidPurchases.isEmpty()) {
                // Remove any existing entries with matching tokens to prevent duplicates (when updating from onPurchasesUpdated)
                Set<String> incomingTokens = new HashSet<>(signatureValidPurchases.size());
                for (PurchaseInfo newPurchase : signatureValidPurchases) {
                    incomingTokens.add(newPurchase.getPurchaseToken());
                }
                Iterator<PurchaseInfo> iterator = purchasedProductsList.iterator();
                while (iterator.hasNext()) {
                    if (incomingTokens.contains(iterator.next().getPurchaseToken())) {
                        iterator.remove();
                    }
                }
            }

            // Add new purchases
            purchasedProductsList.addAll(signatureValidPurchases);
        }

        List<PurchaseInfo> immutablePurchases = Collections.unmodifiableList(signatureValidPurchases);

        if (purchasedProductsFetched) {
            // Mark as fetched before posting, so isPurchased() is accurate inside onPurchasedProductsFetched
            if (productType == ProductType.INAPP) {
                fetchedInAppPurchases = true;
            } else if (productType == ProductType.SUBS) {
                fetchedSubsPurchases = true;
            }

            postBillingEvent(listener -> listener.onPurchasedProductsFetched(productType, immutablePurchases));
        } else if (!immutablePurchases.isEmpty()) {
            // Skip the callback when every purchase was rejected, the errors were already reported
            postBillingEvent(listener -> listener.onProductsPurchased(immutablePurchases));
        }

        // Track processed tokens to prevent duplicate consume/acknowledge on multi-product purchases
        Set<String> processedConsumeTokens = new HashSet<>();
        Set<String> processedAcknowledgeTokens = new HashSet<>();
        boolean autoConsume = shouldAutoConsume;
        boolean autoAcknowledge = shouldAutoAcknowledge;

        for (PurchaseInfo purchaseInfo : immutablePurchases) {
            String token = purchaseInfo.getPurchaseToken();
            boolean isPending = purchaseInfo.isPending();

            if (!isPending) {
                warnedPendingPurchaseTokens.remove(token);
            }

            boolean isConsumable = purchaseInfo.getSkuProductType() == SkuProductType.CONSUMABLE;
            boolean willAutoConsume = autoConsume && isConsumable;
            boolean willAutoAcknowledge = autoAcknowledge && !isConsumable;

            if (!willAutoConsume && !willAutoAcknowledge) {
                continue;
            }

            if (isPending) {
                // Only record once the client can actually emit the pending warning for this token
                if (isReleased || billingClient == null || !billingClient.isReady() || isNullOrBlank(token)) {
                    if (willAutoConsume && processedConsumeTokens.add(token)) {
                        consumePurchase(purchaseInfo);
                    }
                    if (willAutoAcknowledge && processedAcknowledgeTokens.add(token)) {
                        acknowledgePurchase(purchaseInfo);
                    }
                    continue;
                }
                if (!warnedPendingPurchaseTokens.add(token)) {
                    Log("Handling purchases: purchase is still PENDING: " + purchaseInfo.getProduct());
                    continue;
                }
            }

            if (willAutoConsume && processedConsumeTokens.add(token)) {
                consumePurchase(purchaseInfo);
            }

            if (willAutoAcknowledge && processedAcknowledgeTokens.add(token)) {
                acknowledgePurchase(purchaseInfo);
            }
        }
    }

    /**
     * Returns all tracked PurchaseInfo entries sharing the given purchase token, ensuring fallback is included
     */
    @NonNull
    private List<PurchaseInfo> findPurchasesByToken(@NonNull String token, @NonNull PurchaseInfo fallback) {
        List<PurchaseInfo> matchingPurchases = new ArrayList<>();
        synchronized (purchasedProductsSync) {
            for (PurchaseInfo entry : purchasedProductsList) {
                if (token.equals(entry.getPurchaseToken())) {
                    matchingPurchases.add(entry);
                }
            }
        }
        if (!matchingPurchases.contains(fallback)) {
            matchingPurchases.add(fallback);
        }
        return matchingPurchases;
    }

    /**
     * Consume consumable products so that the user can buy the item again
     * <p>
     * Consumable products might be bought/consumed by users multiple times (for e.g. diamonds, coins etc.)
     * They have to be consumed within 3 days, otherwise Google will refund the products
     * <p>
     * Only CONSUMABLE purchases in PURCHASED state are consumed. A PENDING purchase can't be consumed yet,
     * CONSUME_WARNING is reported instead. Other purchases (non-consumables, subscriptions) are ignored and only logged,
     * so every owned purchase can safely be passed to this method
     * <p>
     * For multi-product purchases sharing a purchase token, one consume request is sent and onPurchaseConsumed()
     * is delivered for each product of that purchase
     * <p>
     * The result is reported through onPurchaseConsumed() or CONSUME_ERROR
     */
    public void consumePurchase(@NonNull PurchaseInfo purchaseInfo) {
        if (checkPurchaseBeforeInteraction(purchaseInfo)) {
            if (purchaseInfo.getSkuProductType() == SkuProductType.CONSUMABLE) {
                if (purchaseInfo.getPurchase().getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
                    String token = purchaseInfo.getPurchaseToken();
                    if (!handledPurchaseTokens.add(token)) {
                        Log("Handling consumables: purchase is already being consumed or was consumed: " + purchaseInfo.getProduct());
                        return;
                    }

                    List<PurchaseInfo> targetPurchases = findPurchasesByToken(token, purchaseInfo);

                    ConsumeParams consumeParams = ConsumeParams.newBuilder()
                            .setPurchaseToken(token).build();

                    billingClient.consumeAsync(consumeParams, (billingResult, purchaseToken) -> {
                        if (billingResult.getResponseCode() == OK) {
                            // Remove every entry of this purchase (multi-product purchases share the same token)
                            synchronized (purchasedProductsSync) {
                                consumedPurchaseTokens.add(token);

                                Iterator<PurchaseInfo> iterator = purchasedProductsList.iterator();
                                while (iterator.hasNext()) {
                                    if (iterator.next().getPurchaseToken().equals(token)) {
                                        iterator.remove();
                                    }
                                }
                            }
                            for (PurchaseInfo consumedPurchase : targetPurchases) {
                                postBillingEvent(listener -> listener.onPurchaseConsumed(consumedPurchase));
                            }
                        } else {
                            // Allow a later retry
                            handledPurchaseTokens.remove(token);

                            Log("Handling consumables: error during consumption attempt: " + billingResult.getDebugMessage());

                            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                                    new BillingResponse(ErrorType.CONSUME_ERROR, billingResult)));
                        }
                    });
                } else if (purchaseInfo.getPurchase().getPurchaseState() == Purchase.PurchaseState.PENDING) {
                    Log("Handling consumables: purchase can not be consumed because the state is PENDING. " +
                            "A purchase can be consumed only when the state is PURCHASED");

                    postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.CONSUME_WARNING,
                            "Warning: purchase can not be consumed because the state is PENDING. Please consume the purchase later", defaultResponseCode)));
                } else {
                    Log("Handling consumables: purchase can not be consumed because its state is unspecified: " + purchaseInfo.getProduct());
                }
            } else {
                Log("Handling consumables: ignoring " + purchaseInfo.getProduct() + " because it is not a consumable. " +
                        "Non-consumables and subscriptions are acknowledged with acknowledgePurchase()");
            }
        }
    }

    /**
     * Acknowledge non-consumable products and subscriptions
     * <p>
     * This will avoid refunding for these products to users by Google
     * <p>
     * Only NON_CONSUMABLE and SUBSCRIPTION purchases in PURCHASED state that are not acknowledged yet are acknowledged.
     * A PENDING purchase can't be acknowledged yet, ACKNOWLEDGE_WARNING is reported instead. Other purchases
     * (consumables, already acknowledged purchases) are ignored and only logged, so every owned purchase can safely be passed to this method
     * <p>
     * For multi-product purchases sharing a purchase token, one acknowledge request is sent and onPurchaseAcknowledged()
     * is delivered for each product of that purchase
     * <p>
     * The result is reported through onPurchaseAcknowledged() or ACKNOWLEDGE_ERROR
     */
    public void acknowledgePurchase(@NonNull PurchaseInfo purchaseInfo) {
        if (checkPurchaseBeforeInteraction(purchaseInfo)) {
            switch (purchaseInfo.getSkuProductType()) {
                case NON_CONSUMABLE:
                case SUBSCRIPTION:
                    if (purchaseInfo.getPurchase().getPurchaseState() == Purchase.PurchaseState.PURCHASED) {
                        if (!purchaseInfo.getPurchase().isAcknowledged()) {
                            String token = purchaseInfo.getPurchaseToken();
                            if (!handledPurchaseTokens.add(token)) {
                                Log("Handling acknowledges: purchase is already being acknowledged or was acknowledged: " + purchaseInfo.getProduct());
                                return;
                            }

                            List<PurchaseInfo> targetPurchases = findPurchasesByToken(token, purchaseInfo);

                            AcknowledgePurchaseParams acknowledgePurchaseParams = AcknowledgePurchaseParams.newBuilder()
                                    .setPurchaseToken(token).build();

                            billingClient.acknowledgePurchase(acknowledgePurchaseParams, billingResult -> {
                                if (billingResult.getResponseCode() == OK) {
                                    for (PurchaseInfo acknowledgedPurchase : targetPurchases) {
                                        postBillingEvent(listener -> listener.onPurchaseAcknowledged(acknowledgedPurchase));
                                    }
                                } else {
                                    // Allow a later retry
                                    handledPurchaseTokens.remove(token);

                                    Log("Handling acknowledges: error during acknowledgment attempt: " + billingResult.getDebugMessage());

                                    postBillingEvent(listener -> listener.onBillingError(BillingConnector.this,
                                            new BillingResponse(ErrorType.ACKNOWLEDGE_ERROR, billingResult)));
                                }
                            });
                        } else {
                            Log("Handling acknowledges: purchase is already acknowledged: " + purchaseInfo.getProduct());
                        }
                    } else if (purchaseInfo.getPurchase().getPurchaseState() == Purchase.PurchaseState.PENDING) {
                        Log("Handling acknowledges: purchase can not be acknowledged because the state is PENDING. " +
                                "A purchase can be acknowledged only when the state is PURCHASED");

                        postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.ACKNOWLEDGE_WARNING,
                                "Warning: purchase can not be acknowledged because the state is PENDING. Please acknowledge the purchase later", defaultResponseCode)));
                    } else {
                        Log("Handling acknowledges: purchase can not be acknowledged because its state is unspecified: " + purchaseInfo.getProduct());
                    }
                    break;
                case CONSUMABLE:
                    Log("Handling acknowledges: ignoring " + purchaseInfo.getProduct() + " because it is a consumable. " +
                            "Consumables are consumed with consumePurchase(), which also acknowledges them");
                    break;
            }
        }
    }

    /**
     * Called to purchase a non-consumable/consumable product
     * <p>
     * Requires isReady() and must be called on the main thread. The result is reported through onProductsPurchased()
     * or onBillingError() (e.g. USER_CANCELED)
     * <p>
     * For subscriptions, use subscribe()
     */
    public final void purchase(@NonNull Activity activity, @NonNull String productId) {
        ProductDetails productDetails = findProductDetailsBeforePurchase(activity, productId);
        if (productDetails == null) {
            return;
        }

        if (productDetails.getProductType().equals(SUBS)) {
            Log("Product: " + productId + " is a subscription. Use subscribe() instead of purchase()");
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Product " + productId + " is a subscription. Use subscribe() instead of purchase()", defaultResponseCode)));
            return;
        }

        launchBillingFlow(activity, productDetails, null);
    }

    /**
     * Validates the activity and the product before launching a billing flow
     *
     * @return the product details, or null if the billing flow can not be launched (the error is already reported)
     */
    @Nullable
    private ProductDetails findProductDetailsBeforePurchase(@Nullable Activity activity, @Nullable String productId) {
        if (isInvalidActivity(activity)) {
            Log("Billing client can not launch billing flow because activity is invalid");
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Activity is null or finishing", defaultResponseCode)));
            return null;
        }

        if (!isReady()) {
            Log("Billing client is not ready yet: not connected or product details not fetched");
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.CLIENT_NOT_READY,
                    "Client is not ready yet", defaultResponseCode)));
            return null;
        }

        if (isNullOrBlank(productId)) {
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Product ID cannot be null or empty", defaultResponseCode)));
            return null;
        }

        ProductInfo productInfo = fetchedProductInfoMap.get(productId);
        if (productInfo == null) {
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.PRODUCT_NOT_EXIST,
                    "The product ID: " + productId + " doesn't seem to exist on Play Console", defaultResponseCode)));
            return null;
        }

        return productInfo.getProductDetails();
    }

    /**
     * Launches the Google Play billing flow for a single product
     *
     * @param offerToken - selects the subscription base plan / offer, null for in-app products
     */
    private void launchBillingFlow(@NonNull Activity activity, @NonNull ProductDetails productDetails, @Nullable String offerToken) {
        BillingFlowParams.ProductDetailsParams.Builder productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
                .setProductDetails(productDetails);

        if (offerToken != null) {
            productDetailsParams.setOfferToken(offerToken);
        }

        BillingFlowParams billingFlowParams = BillingFlowParams.newBuilder()
                .setProductDetailsParamsList(Collections.singletonList(productDetailsParams.build()))
                .build();

        BillingResult billingResult = billingClient.launchBillingFlow(activity, billingFlowParams);

        // Play Billing also posts this failure to onPurchasesUpdated, which reports it
        // Reporting it here as well would trigger onBillingError twice
        if (billingResult.getResponseCode() != OK) {
            Log("Launch billing flow failed with response code: " + billingResult.getResponseCode() + " " + billingResult.getDebugMessage());
        }
    }

    /**
     * Called to purchase a subscription with offers
     * <p>
     * Selects the base plan or offer by its index in ProductInfo.getSubscriptionOfferDetails()
     * Google Play does not guarantee the order of offers and only returns the offers the user is eligible for,
     * so subscribe(activity, productId, basePlanId, offerId) is safer
     * <p>
     * For a subscription with only one base plan and no offers, use subscribe(activity, productId) method or selectedOfferIndex = 0
     * <p>
     * Requires isReady() and must be called on the main thread. The result is reported through onProductsPurchased()
     * or onBillingError() (e.g. USER_CANCELED)
     */
    public final void subscribe(@NonNull Activity activity, @NonNull String productId, int selectedOfferIndex) {
        ProductDetails productDetails = findProductDetailsBeforePurchase(activity, productId);
        if (productDetails == null) {
            return;
        }

        if (!productDetails.getProductType().equals(SUBS)) {
            Log("Product: " + productId + " is not a subscription. Use purchase() instead of subscribe()");
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Product " + productId + " is not a subscription. Use purchase() instead of subscribe()", defaultResponseCode)));
            return;
        }

        List<ProductDetails.SubscriptionOfferDetails> offerDetails = productDetails.getSubscriptionOfferDetails();
        if (offerDetails == null || selectedOfferIndex < 0 || selectedOfferIndex >= offerDetails.size()) {
            Log("Invalid selectedOfferIndex: " + selectedOfferIndex + " for product: " + productId +
                    ". Offer details size: " + (offerDetails != null ? offerDetails.size() : "null"));
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Invalid subscription offer index provided", defaultResponseCode)));
            return;
        }

        launchBillingFlow(activity, productDetails, offerDetails.get(selectedOfferIndex).getOfferToken());
    }

    /**
     * Called to purchase a simple subscription
     * <p>
     * This method assumes the desired offer is the first one available (index 0)
     * For subscriptions with multiple base plans or offers, use subscribe(activity, productId, basePlanId, offerId)
     * <p>
     * Requires isReady() and must be called on the main thread. The result is reported through onProductsPurchased()
     * or onBillingError() (e.g. USER_CANCELED)
     */
    public final void subscribe(@NonNull Activity activity, @NonNull String productId) {
        subscribe(activity, productId, 0);
    }

    /**
     * Called to purchase a subscription with a specific base plan or offer
     * <p>
     * Safer than selecting an offer by index, since Google Play does not guarantee the order of offers
     * The available IDs can be read from ProductInfo.getSubscriptionOfferDetails() (getBasePlanId() / getOfferId())
     * <p>
     * Google Play only returns offers the user is eligible for (e.g. a free trial that was already used is not returned)
     * <p>
     * Requires isReady() and must be called on the main thread. The result is reported through onProductsPurchased()
     * or onBillingError() (e.g. USER_CANCELED)
     *
     * @param basePlanId - is the base plan ID from Play Console
     * @param offerId    - is the offer ID from Play Console, or null to purchase the base plan without an offer
     */
    public final void subscribe(@NonNull Activity activity, @NonNull String productId, @NonNull String basePlanId, @Nullable String offerId) {
        ProductDetails productDetails = findProductDetailsBeforePurchase(activity, productId);
        if (productDetails == null) {
            return;
        }

        if (!productDetails.getProductType().equals(SUBS)) {
            Log("Product: " + productId + " is not a subscription. Use purchase() instead of subscribe()");
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Product " + productId + " is not a subscription. Use purchase() instead of subscribe()", defaultResponseCode)));
            return;
        }

        if (isNullOrBlank(basePlanId)) {
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Base plan ID cannot be null or empty", defaultResponseCode)));
            return;
        }

        boolean basePlanFound = false;
        String offerToken = null;

        List<ProductDetails.SubscriptionOfferDetails> offerDetails = productDetails.getSubscriptionOfferDetails();
        if (offerDetails != null) {
            for (ProductDetails.SubscriptionOfferDetails details : offerDetails) {
                if (!basePlanId.equals(details.getBasePlanId())) {
                    continue;
                }
                basePlanFound = true;

                // The base plan itself has no offer ID
                boolean isSameOffer = offerId == null ? details.getOfferId() == null : offerId.equals(details.getOfferId());
                if (isSameOffer) {
                    offerToken = details.getOfferToken();
                    break;
                }
            }
        }

        // Base plan is missing: wrong ID or inactive base plan
        if (!basePlanFound) {
            Log("Base plan: " + basePlanId + " not found for subscription: " + productId);
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Base plan " + basePlanId + " not found for subscription " + productId, defaultResponseCode)));
            return;
        }

        // Offer is missing: wrong ID, inactive offer or the user is not eligible for it
        if (offerToken == null) {
            Log("Offer: " + offerId + " is not available for base plan: " + basePlanId + " of subscription: " + productId);
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.ITEM_UNAVAILABLE,
                    "Offer " + offerId + " is not available for base plan " + basePlanId + " (not found or the user is not eligible)", defaultResponseCode)));
            return;
        }

        launchBillingFlow(activity, productDetails, offerToken);
    }

    /**
     * Called to let the user cancel a subscription
     * <p>
     * Opens the Google Play subscriptions page, where the user can cancel it (a subscription can't be canceled from the app)
     * Opens the page of the given subscription, or the general subscriptions page when productId is null or empty
     */
    public final void unsubscribe(@NonNull Activity activity, @Nullable String productId) {
        if (isInvalidActivity(activity)) {
            Log("Handling subscription cancellation: invalid activity");
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.DEVELOPER_ERROR,
                    "Activity is null or finishing", defaultResponseCode)));
            return;
        }

        try {
            Uri.Builder subscriptionUri = Uri.parse("https://play.google.com/store/account/subscriptions").buildUpon();

            // Open the subscription's own page when a product ID is given, otherwise the general subscriptions page
            if (!isNullOrBlank(productId)) {
                subscriptionUri.appendQueryParameter("sku", productId)
                        .appendQueryParameter("package", activity.getPackageName());
            } else {
                Log("Handling subscription cancellation: no product ID provided, opening the subscriptions page");
            }

            Intent intent = new Intent();
            intent.setAction(Intent.ACTION_VIEW);
            intent.setData(subscriptionUri.build());

            activity.startActivity(intent);
        } catch (Exception e) {
            Log("Handling subscription cancellation: error while trying to unsubscribe"
                    + "\nError: " + e.getMessage());
            postBillingEvent(listener -> listener.onBillingError(BillingConnector.this, new BillingResponse(ErrorType.BILLING_ERROR,
                    "Error opening subscription settings: " + e.getMessage(), defaultResponseCode)));
        }
    }

    /**
     * Checks if a subscription is currently active
     * <p>
     * Only matches subscription products. Based on the purchases fetched so far, so it returns false
     * until purchases are fetched or after release()
     * Use isPurchased() to tell "not owned" apart from "not fetched yet"
     *
     * @param productId - is the subscription product ID to check
     */
    public boolean isSubscriptionActive(@Nullable String productId) {
        if (isReleased || productId == null) {
            return false;
        }
        synchronized (purchasedProductsSync) {
            for (PurchaseInfo purchaseInfo : purchasedProductsList) {
                if (purchaseInfo.getSkuProductType() == SkuProductType.SUBSCRIPTION
                        && purchaseInfo.getProduct().equals(productId)
                        && purchaseInfo.isPurchased()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Checks if a subscription is currently active and auto-renewing
     * <p>
     * Only matches subscription products. False once the user canceled it (the subscription stays active
     * until the end of the paid period), until purchases are fetched, or after release()
     *
     * @param productId - is the subscription product ID to check
     */
    public boolean isSubscriptionAutoRenewing(@Nullable String productId) {
        if (isReleased || productId == null) {
            return false;
        }
        synchronized (purchasedProductsSync) {
            for (PurchaseInfo purchaseInfo : purchasedProductsList) {
                if (purchaseInfo.getSkuProductType() == SkuProductType.SUBSCRIPTION
                        && purchaseInfo.getProduct().equals(productId)
                        && purchaseInfo.isPurchased()) {
                    return purchaseInfo.isAutoRenewing();
                }
            }
        }
        return false;
    }

    /**
     * Checks if a purchase is in pending state
     * <p>
     * Pending purchases require completion through the Google Play Store
     * and will eventually transition to PURCHASED or canceled state
     * <p>
     * Based on the purchases fetched so far, so it returns false until purchases are fetched or after release()
     *
     * @param productId - is the product ID to check
     */
    public boolean isPurchasePending(@Nullable String productId) {
        if (isReleased || productId == null) {
            return false;
        }
        synchronized (purchasedProductsSync) {
            for (PurchaseInfo purchaseInfo : purchasedProductsList) {
                if (purchaseInfo.getProduct().equals(productId) && purchaseInfo.isPending()) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Checks if Google Play Store is installed on the device using a three-step verification:
     * 1. Checks for the In-App Billing service ("com.android.vending.billing.InAppBillingService.BIND")
     * 2. Checks for the Play Store package ("com.android.vending")
     * 3. Verifies if the Play Store app can handle market URLs (fallback)
     *
     * @param context - the application context
     * @return true if Play Store is installed, false otherwise
     */
    public boolean isPlayStoreInstalled(@NonNull Context context) {
        if (isBillingServiceAvailable(context)) {
            return true;
        }
        if (isPlayStoreInstalledByPackage(context)) {
            return true;
        }
        return canHandlePlayStoreUrl(context);
    }

    /**
     * Checks if Google Play Store billing service is available
     * Works on Android 11+ (API 30+) without requiring broad package visibility
     *
     * @param context - the application context
     * @return true if the billing service is available, false otherwise
     */
    private boolean isBillingServiceAvailable(@NonNull Context context) {
        try {
            Intent intent = new Intent("com.android.vending.billing.InAppBillingService.BIND");
            intent.setPackage("com.android.vending");
            List<ResolveInfo> resolveInfoList = context.getPackageManager().queryIntentServices(intent, 0);
            return !resolveInfoList.isEmpty();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Checks if Google Play Store is installed by verifying the existence of its package
     *
     * @param context - the application context
     * @return true if Play Store package exists, false otherwise
     */
    private boolean isPlayStoreInstalledByPackage(@NonNull Context context) {
        try {
            PackageManager pm = context.getPackageManager();
            pm.getPackageInfo("com.android.vending", 0);
            return true;
        } catch (PackageManager.NameNotFoundException e) {
            Log("Google Play Store is not installed by package check");
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Checks if the Play Store app can handle market URLs as a fallback verification
     *
     * @param context - the application context
     * @return true if Play Store handles market URLs, false otherwise
     */
    private boolean canHandlePlayStoreUrl(@NonNull Context context) {
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + context.getPackageName()));
            intent.setPackage("com.android.vending");
            PackageManager pm = context.getPackageManager();
            ResolveInfo resolveInfo = pm.resolveActivity(intent, 0);
            return resolveInfo != null && "com.android.vending".equals(resolveInfo.activityInfo.packageName);
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * Returns a list of all purchased products
     * <p>
     * A read-only snapshot of the purchases fetched so far (all product types), empty until purchases are fetched
     * Also contains PENDING purchases, check PurchaseInfo.isPurchased()
     */
    @NonNull
    public List<PurchaseInfo> getPurchasedProductsList() {
        synchronized (purchasedProductsSync) {
            return Collections.unmodifiableList(new ArrayList<>(purchasedProductsList));
        }
    }

    /**
     * Checks purchase state synchronously by ProductInfo
     * <p>
     * Same as isPurchased(productInfo.getProduct())
     */
    @NonNull
    public final PurchasedResult isPurchased(@NonNull ProductInfo productInfo) {
        return isPurchased(productInfo.getProduct());
    }

    /**
     * Checks purchase state synchronously by product ID
     * <p>
     * Answers from purchases fetched or completed so far, so it returns YES for a completed purchase
     * even if the initial purchases query failed, and keeps answering while product details are unavailable
     * (e.g. the app started offline, or the product was deactivated in Play Console) or while reconnecting
     *
     * @param productId - is the product ID to check
     * @return YES when the product is owned and PURCHASED,
     * NO once purchases of the product's type were fetched, and it is not owned (or is still PENDING),
     * PURCHASED_PRODUCTS_NOT_FETCHED_YET while connected and purchases of the product's type were not fetched yet,
     * CLIENT_NOT_READY while not connected and purchases of the product's type were not fetched yet, or after release()
     */
    @NonNull
    public final PurchasedResult isPurchased(@Nullable String productId) {
        if (isReleased) {
            return PurchasedResult.CLIENT_NOT_READY;
        }

        // Check completed purchases first so a purchase delivered via onPurchasesUpdated returns YES
        // even if the initial queryPurchasesAsync failed
        if (productId != null) {
            synchronized (purchasedProductsSync) {
                for (PurchaseInfo purchaseInfo : purchasedProductsList) {
                    if (purchaseInfo.getProduct().equals(productId) && purchaseInfo.isPurchased()) {
                        return PurchasedResult.YES;
                    }
                }
            }
        }

        // Check the fetch state of this product's type only (unknown product IDs are treated as in-app)
        boolean isSubscription = findSkuProductType(productId) == SkuProductType.SUBSCRIPTION;
        boolean fetchedPurchasesOfType = isSubscription ? fetchedSubsPurchases : fetchedInAppPurchases;

        if (!fetchedPurchasesOfType) {
            // Connected means the purchases query is running (or failed and is retried on the next refresh)
            return isConnected ? PurchasedResult.PURCHASED_PRODUCTS_NOT_FETCHED_YET : PurchasedResult.CLIENT_NOT_READY;
        }

        return PurchasedResult.NO;
    }

    /**
     * Checks purchase signature validity
     */
    private boolean isPurchaseSignatureValid(@NonNull Purchase purchase) {
        if (isNullOrBlank(base64Key)) {
            return true;
        }
        PublicKey publicKey = getOrDecodePublicKey();
        if (publicKey == null) {
            return false;
        }
        return Security.verifyPurchase(publicKey, purchase.getOriginalJson(), purchase.getSignature(), shouldEnableLogging);
    }

    @Nullable
    private PublicKey getOrDecodePublicKey() {
        if (!publicKeyInitialized) {
            synchronized (publicKeyLock) {
                if (!publicKeyInitialized) {
                    try {
                        cachedPublicKey = Security.generatePublicKey(base64Key);
                    } catch (IOException e) {
                        Log("Error generating PublicKey from encoded key: " + e.getMessage());
                        cachedPublicKey = null;
                    }
                    // Volatile write publishes cachedPublicKey (or null on failure) before setting the flag
                    publicKeyInitialized = true;
                }
            }
        }
        return cachedPublicKey;
    }

    /**
     * Posts a listener callback on the UI thread, discarding it if the connector was released
     * or the listener was cleared
     * <p>
     * Covers races where BillingClient completes after release()
     */
    private void postBillingEvent(@NonNull BillingEventAction action) {
        if (isReleased) {
            return;
        }

        mainThreadScheduler.post(() -> {
            if (isReleased) {
                return;
            }

            BillingEventListener listener = billingEventListener;
            if (listener != null) {
                action.dispatch(listener);
            }
        });
    }

    /**
     * To print a log while debugging BillingConnector
     */
    private void Log(String debugMessage) {
        if (shouldEnableLogging) {
            Log.d(TAG, debugMessage);
        }
    }

    /**
     * Called to release the BillingClient instance
     * <p>
     * To avoid leaks this method should be called when BillingConnector is no longer needed
     * (called automatically when a lifecycle was provided to the constructor, and it is destroyed)
     * <p>
     * Ends the connection and stops all callbacks. The instance can't be connected again, create a new one instead
     * <p>
     * Safe to call from any thread and safe to call more than once
     */
    public void release() {
        // Mark as released first so concurrent BillingClient callbacks cannot enqueue listener work
        isReleased = true;

        isConnecting.set(false);

        // End the connection in any state (not only when ready) so a connection still being established is not leaked
        if (billingClient != null) {
            Log("BillingConnector instance release: ending connection...");
            billingClient.endConnection();
        }

        isConnected = false;

        // Clear pending callbacks once so a second concurrent release() cannot cancel a posted observer removal
        synchronized (retryConnectRunnable) {
            if (!callbacksCleared) {
                callbacksCleared = true;
                mainThreadScheduler.removeCallbacksAndMessages(null);
            }
        }

        billingEventListener = null;

        Lifecycle observedLifecycle = lifecycleRef.getAndSet(null);
        if (observedLifecycle != null) {
            if (mainThreadScheduler.isMainThread()) {
                observedLifecycle.removeObserver(this);
            } else {
                // Post after removeCallbacksAndMessages(null) so the observer removal is not canceled
                mainThreadScheduler.post(() -> observedLifecycle.removeObserver(this));
            }
        }
    }

    /**
     * Syncs purchases each time the lifecycle owner resumes
     * <p>
     * Handles purchases completed while the app was in background (e.g. PENDING payments that cleared)
     */
    @Override
    public void onResume(@NonNull LifecycleOwner owner) {
        DefaultLifecycleObserver.super.onResume(owner);
        refreshPurchases();
    }

    /**
     * Releases the BillingConnector when the lifecycle owner is destroyed
     */
    @Override
    public void onDestroy(@NonNull LifecycleOwner owner) {
        DefaultLifecycleObserver.super.onDestroy(owner);
        release();
    }
}
