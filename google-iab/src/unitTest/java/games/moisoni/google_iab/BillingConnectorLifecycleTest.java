package games.moisoni.google_iab;

import static com.android.billingclient.api.BillingClient.BillingResponseCode;
import static com.android.billingclient.api.BillingClient.ProductType;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

import java.util.Collections;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class BillingConnectorLifecycleTest {

    private FakeBillingClient billingClient;
    private FakeScheduler scheduler;
    private RecordingBillingEventListener listener;

    @Before
    public void setUp() {
        billingClient = new FakeBillingClient();
        scheduler = new FakeScheduler();
        listener = new RecordingBillingEventListener();
    }

    @Test
    public void release_preventsDeliveryOfQueuedAndSubsequentCallbacks() {
        scheduler.pausePostedCallbacks();
        BillingConnector connector = new BillingConnector(null, null, null, billingClient, scheduler, Boolean.TRUE);
        connector.setBillingEventListener(listener);
        connector.setNonConsumableIds(Collections.singletonList("remove_ads"));

        connector.connect();
        billingClient.completeConnectionOk();

        // Enqueue an onProductsFetched callback without draining the scheduler yet
        billingClient.takeProductDetailsQuery(ProductType.INAPP)
                .respondOk(Collections.singletonList(TestBillingFixtures.inAppProduct("remove_ads")));
        FakeBillingClient.PendingPurchasesQuery purchasesQuery = billingClient.takePurchasesQuery(ProductType.INAPP);
        assertEquals(1, scheduler.getPendingPostedCount());

        // Release clears queued callbacks and prevents any future delivery
        connector.release();
        scheduler.drainPosted();
        assertEquals(0, listener.totalEvents);

        // Late callbacks arriving after release must also be dropped
        purchasesQuery.respondOk(Collections.emptyList());
        connector.onPurchasesUpdated(TestBillingFixtures.billingResult(BillingResponseCode.USER_CANCELED, "canceled"), null);
        scheduler.drainPosted();
        assertEquals(0, listener.totalEvents);
    }

    @Test
    public void release_cancelsPendingReconnectRetries() {
        BillingConnector connector = new BillingConnector(null, null, null, billingClient, scheduler, Boolean.TRUE);
        connector.setBillingEventListener(listener);
        connector.setConsumableIds(Collections.singletonList("coins_100"));

        connector.connect();
        billingClient.completeConnection(TestBillingFixtures.billingResult(BillingResponseCode.SERVICE_UNAVAILABLE, "down"));
        assertEquals(1, scheduler.getPendingDelayedCount());
        int attemptsBeforeRelease = billingClient.startConnectionCount;

        connector.release();

        assertEquals(0, scheduler.getPendingDelayedCount());
        scheduler.advanceTimeBy(60_000L);
        assertEquals(attemptsBeforeRelease, billingClient.startConnectionCount);

        // Connecting again after release is a no-op
        connector.connect();
        assertEquals(attemptsBeforeRelease, billingClient.startConnectionCount);
    }

    @Test
    public void release_repeatedAndOffMainThreadWithLifecycle_removesObserverCleanly() {
        scheduler.pausePostedCallbacks();
        FakeLifecycle lifecycle = new FakeLifecycle(scheduler);
        BillingConnector connector = new BillingConnector(null, null, lifecycle, billingClient, scheduler, Boolean.TRUE);
        connector.setBillingEventListener(listener);
        connector.setConsumableIds(Collections.singletonList("coins_100"));

        assertEquals(1, lifecycle.getObserverCount());

        // Simulate calling release() from a background thread
        scheduler.setMainThread(false);
        connector.release();
        connector.release();

        // Observer removal was posted to main thread and NOT cleared by the second release()
        assertEquals(1, lifecycle.getObserverCount());
        assertEquals(1, scheduler.getPendingPostedCount());

        scheduler.setMainThread(true);
        scheduler.drainPosted();

        assertEquals(0, lifecycle.getObserverCount());
        assertEquals(1, lifecycle.getRemoveCount());
    }

    @Test
    public void release_concurrentCallsFromBackgroundThreadsWithLifecycle_removeObserverOnceWithoutThrowing() throws Exception {
        scheduler.pausePostedCallbacks();
        scheduler.bindMainThreadToCurrentThread();
        FakeLifecycle lifecycle = new FakeLifecycle(scheduler);
        BillingConnector connector = new BillingConnector(null, null, lifecycle, billingClient, scheduler, Boolean.TRUE);
        connector.setBillingEventListener(listener);
        connector.setConsumableIds(Collections.singletonList("coins_100"));
        connector.connect();
        billingClient.completeConnection(TestBillingFixtures.billingResult(BillingResponseCode.SERVICE_UNAVAILABLE, "retry"));

        int threadCount = 8;
        CountDownLatch ready = new CountDownLatch(threadCount);
        CountDownLatch start = new CountDownLatch(1);
        CountDownLatch done = new CountDownLatch(threadCount);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread[] threads = new Thread[threadCount];

        try {
            for (int i = 0; i < threadCount; i++) {
                threads[i] = new Thread(() -> {
                    ready.countDown();
                    try {
                        if (!start.await(5, TimeUnit.SECONDS)) {
                            failure.compareAndSet(null, new AssertionError("Timed out waiting to start concurrent release"));
                            return;
                        }
                        connector.release();
                    } catch (Throwable t) {
                        failure.compareAndSet(null, t);
                    } finally {
                        done.countDown();
                    }
                });
                threads[i].start();
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            assertTrue(done.await(5, TimeUnit.SECONDS));
        } finally {
            for (Thread thread : threads) {
                if (thread != null) {
                    thread.join(1000L);
                }
            }
        }

        assertNull("Unexpected exception during concurrent release", failure.get());

        // Drain posted observer removal on the bound main thread
        scheduler.drainPosted();
        assertEquals(0, lifecycle.getObserverCount());
        assertEquals(1, lifecycle.getRemoveCount());
        assertEquals(0, scheduler.getPendingDelayedCount());
    }

    @Test
    public void lifecycleCallbacks_onResumeRefreshesPurchasesAndOnDestroyReleases() {
        FakeLifecycle lifecycle = new FakeLifecycle(scheduler);
        BillingConnector connector = new BillingConnector(null, null, lifecycle, billingClient, scheduler, Boolean.TRUE);
        connector.setBillingEventListener(listener);
        connector.setNonConsumableIds(Collections.singletonList("remove_ads"));

        connector.connect();
        billingClient.completeConnectionOk();
        billingClient.takeProductDetailsQuery(ProductType.INAPP)
                .respondOk(Collections.singletonList(TestBillingFixtures.inAppProduct("remove_ads")));
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());

        assertTrue(billingClient.purchasesQueries.isEmpty());

        lifecycle.dispatchResume();
        assertEquals(1, billingClient.purchasesQueries.size());
        billingClient.takePurchasesQuery(ProductType.INAPP).respondOk(Collections.emptyList());

        assertEquals(0, billingClient.endConnectionCount);
        lifecycle.dispatchDestroy();

        assertEquals(1, billingClient.endConnectionCount);
        assertEquals(0, lifecycle.getObserverCount());
        assertEquals(1, lifecycle.getRemoveCount());
    }
}
