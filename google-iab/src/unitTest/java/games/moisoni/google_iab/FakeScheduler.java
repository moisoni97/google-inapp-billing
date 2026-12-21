package games.moisoni.google_iab;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

final class FakeScheduler implements BillingConnector.MainThreadScheduler {

    static final class DelayedTask {
        final Runnable runnable;
        final long delayMillis;
        final long dueTimeMillis;

        DelayedTask(Runnable runnable, long delayMillis, long dueTimeMillis) {
            this.runnable = runnable;
            this.delayMillis = delayMillis;
            this.dueTimeMillis = dueTimeMillis;
        }
    }

    private final Object lock = new Object();
    private final Queue<Runnable> postedTasks = new ArrayDeque<>();
    private final List<DelayedTask> delayedTasks = new ArrayList<>();

    private boolean autoRunPosted = true;
    private boolean mainThread = true;
    private Thread mainThreadIdentity = null;
    private long nowMillis = 0L;

    void pausePostedCallbacks() {
        synchronized (lock) {
            this.autoRunPosted = false;
        }
    }

    void setMainThread(boolean mainThread) {
        synchronized (lock) {
            this.mainThread = mainThread;
            this.mainThreadIdentity = null;
        }
    }

    void bindMainThreadToCurrentThread() {
        synchronized (lock) {
            this.mainThreadIdentity = Thread.currentThread();
        }
    }

    @Override
    public void post(@NonNull Runnable runnable) {
        boolean runNow;
        synchronized (lock) {
            runNow = autoRunPosted;
            if (!runNow) {
                postedTasks.add(runnable);
            }
        }
        if (runNow) {
            runnable.run();
        }
    }

    @Override
    public void postDelayed(@NonNull Runnable runnable, long delayMillis) {
        synchronized (lock) {
            delayedTasks.add(new DelayedTask(runnable, delayMillis, nowMillis + delayMillis));
        }
    }

    @Override
    public void removeCallbacks(@NonNull Runnable runnable) {
        synchronized (lock) {
            postedTasks.removeIf(task -> task == runnable);
            delayedTasks.removeIf(task -> task.runnable == runnable);
        }
    }

    @Override
    public void removeCallbacksAndMessages(@Nullable Object token) {
        if (token == null) {
            synchronized (lock) {
                postedTasks.clear();
                delayedTasks.clear();
            }
        }
    }

    @Override
    public boolean isMainThread() {
        synchronized (lock) {
            if (mainThreadIdentity != null) {
                return Thread.currentThread() == mainThreadIdentity;
            }
            return mainThread;
        }
    }

    int getPendingPostedCount() {
        synchronized (lock) {
            return postedTasks.size();
        }
    }

    int getPendingDelayedCount() {
        synchronized (lock) {
            return delayedTasks.size();
        }
    }

    List<Long> getPendingDelayedDelays() {
        synchronized (lock) {
            List<Long> delays = new ArrayList<>(delayedTasks.size());
            for (DelayedTask task : delayedTasks) {
                delays.add(task.delayMillis);
            }
            return delays;
        }
    }

    void drainPosted() {
        while (true) {
            Runnable next;
            synchronized (lock) {
                next = postedTasks.poll();
            }
            if (next == null) {
                return;
            }
            next.run();
        }
    }

    boolean runNextDelayed() {
        DelayedTask next = null;
        synchronized (lock) {
            int bestIndex = -1;
            for (int i = 0; i < delayedTasks.size(); i++) {
                DelayedTask candidate = delayedTasks.get(i);
                if (next == null || candidate.dueTimeMillis < next.dueTimeMillis) {
                    next = candidate;
                    bestIndex = i;
                }
            }
            if (bestIndex >= 0) {
                delayedTasks.remove(bestIndex);
                nowMillis = Math.max(nowMillis, next.dueTimeMillis);
            }
        }
        if (next == null) {
            return false;
        }
        next.runnable.run();
        return true;
    }

    void advanceTimeBy(long millis) {
        long target;
        synchronized (lock) {
            target = nowMillis + millis;
        }
        while (true) {
            DelayedTask due = null;
            synchronized (lock) {
                int bestIndex = -1;
                for (int i = 0; i < delayedTasks.size(); i++) {
                    DelayedTask candidate = delayedTasks.get(i);
                    if (candidate.dueTimeMillis <= target
                            && (due == null || candidate.dueTimeMillis < due.dueTimeMillis)) {
                        due = candidate;
                        bestIndex = i;
                    }
                }
                if (bestIndex >= 0) {
                    delayedTasks.remove(bestIndex);
                    nowMillis = Math.max(nowMillis, due.dueTimeMillis);
                } else {
                    nowMillis = Math.max(nowMillis, target);
                    break;
                }
            }
            due.runnable.run();
        }
    }
}
