package com.qingping.clean;

/** 每次熄屏开启新周期。仅在亮屏时计算熄屏长度，避免兜底延迟计入阈值。 */
final class UnlockController {
    private static final long MIN_OFF_MS = 20_000;
    private static final long[] PROBES = {400, 1000, 1800, 2800, 4200};
    static final long PROBE_WINDOW_MS = PROBES[PROBES.length - 1];

    interface Tasks {
        void post(Runnable task, long delay);
        void clear();
        boolean probe();
    }

    private final Tasks tasks;
    private long offAt = -1;
    private boolean screenOff;
    private boolean handled;
    private boolean scheduled;
    private boolean present;
    private long generation;

    UnlockController(Tasks tasks) {
        this.tasks = tasks;
    }

    boolean screenOff() {
        return screenOff;
    }

    void cancelPending() {
        generation++;
        tasks.clear();
        scheduled = false;
        present = false;
    }

    void onScreenOff(long now) {
        cancelPending();
        if (!screenOff) {
            offAt = now;
        }
        screenOff = true;
        handled = false;
    }

    private void wake(long now) {
        screenOff = false;
        if (offAt >= 0) {
            handled = now - offAt < MIN_OFF_MS;
            offAt = -1;
        }
    }

    void onScreenOn(long now) {
        wake(now);
        if (!handled && !scheduled && !present) {
            scheduled = true;
            long token = generation;
            tasks.post(() -> unlockFallback(token), 6000);
        }
    }

    void onUserPresent(long now) {
        wake(now);
        if (handled || present) {
            return;
        }
        // 若兜底探测时仍锁屏，真正解锁后重新安排，不能耗掉本次机会。
        cancelPending();
        present = true;
        scheduleProbes(generation);
    }

    private void unlockFallback(long token) {
        if (token == generation && scheduled && !present) scheduleProbes(token);
    }

    private void scheduleProbes(long token) {
        if (handled || screenOff) {
            return;
        }
        for (long delay : PROBES) {
            tasks.post(() -> probe(token), delay);
        }
    }

    private void probe(long token) {
        if (token != generation || handled || screenOff) return;
        // 探测期间也可能发生服务重置，不能据旧结果清掉新一轮任务。
        if (tasks.probe() && token == generation) {
            handled = true;
            tasks.clear();
        }
    }
}
