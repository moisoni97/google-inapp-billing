package games.moisoni.google_iab;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleObserver;
import androidx.lifecycle.LifecycleOwner;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

final class FakeLifecycle extends Lifecycle {

    private final List<LifecycleObserver> observers = new CopyOnWriteArrayList<>();
    private final AtomicInteger removeCount = new AtomicInteger(0);
    @Nullable
    private final FakeScheduler mainThreadEnforcer;
    private volatile State state = State.INITIALIZED;
    private final LifecycleOwner owner = () -> FakeLifecycle.this;

    FakeLifecycle(@Nullable FakeScheduler mainThreadEnforcer) {
        this.mainThreadEnforcer = mainThreadEnforcer;
    }

    @Override
    public void addObserver(@NonNull LifecycleObserver observer) {
        enforceMainThread("addObserver");
        observers.add(observer);
    }

    @Override
    public void removeObserver(@NonNull LifecycleObserver observer) {
        enforceMainThread("removeObserver");
        observers.remove(observer);
        removeCount.incrementAndGet();
    }

    @NonNull
    @Override
    public State getCurrentState() {
        return state;
    }

    int getObserverCount() {
        return observers.size();
    }

    int getRemoveCount() {
        return removeCount.get();
    }

    void dispatchResume() {
        state = State.RESUMED;
        for (LifecycleObserver observer : new ArrayList<>(observers)) {
            if (observer instanceof DefaultLifecycleObserver) {
                ((DefaultLifecycleObserver) observer).onResume(owner);
            }
        }
    }

    void dispatchDestroy() {
        state = State.DESTROYED;
        for (LifecycleObserver observer : new ArrayList<>(observers)) {
            if (observer instanceof DefaultLifecycleObserver) {
                ((DefaultLifecycleObserver) observer).onDestroy(owner);
            }
        }
    }

    private void enforceMainThread(String methodName) {
        if (mainThreadEnforcer != null && !mainThreadEnforcer.isMainThread()) {
            throw new IllegalStateException("Method " + methodName + " must be called on the main thread");
        }
    }
}
