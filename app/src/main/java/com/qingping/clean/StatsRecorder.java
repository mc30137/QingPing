package com.qingping.clean;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.time.ZoneId;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** 写入、清空与通知在同一线程上按顺序执行。队列只保存应用上下文和不可变事件参数。 */
final class StatsRecorder {
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean refreshPending = new AtomicBoolean();

    private StatsRecorder() {}

    static void record(Context context, String pkg, int type, String how, String shot) {
        Context app = context.getApplicationContext();
        long at = System.currentTimeMillis();
        ZoneId zone = ZoneId.systemDefault();
        IO.execute(() -> {
            StatsDb.get(app).record(pkg, type, how, shot, at, zone);
            refresh(app);
        });
    }

    static void refresh(Context context) {
        Context app = context.getApplicationContext();
        if (refreshPending.compareAndSet(false, true)) {
            IO.schedule(() -> {
                refreshPending.set(false);
                Notify.refreshGuard(app);
            }, 250, TimeUnit.MILLISECONDS);
        }
    }

    static void clear(Context context, java.util.function.Consumer<Boolean> done) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            boolean success = StatsDb.get(app).clear();
            refresh(app);
            MAIN.post(() -> done.accept(success));
        });
    }

    static void clearShots(Context context, java.util.function.IntConsumer done) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            int count = ShotCapture.clearAll(app);
            StatsDb.get(app).clearShots();
            MAIN.post(() -> done.accept(count));
        });
    }
}
