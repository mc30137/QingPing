package com.qingping.clean;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.time.ZoneId;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.IntConsumer;

/** 统计读写按入队顺序执行。导出只在队列内取明细，文件操作另用线程。 */
final class StatsRecorder {
    private static final ScheduledExecutorService IO = Executors.newSingleThreadScheduledExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final AtomicBoolean refreshPending = new AtomicBoolean();

    private static final ExecutorService EXPORT = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean exporting = new AtomicBoolean();

    private StatsRecorder() {}

    static <T> PageQuery<T> query() {
        return new PageQuery<>(IO, MAIN::post, e -> Log.e("QingPing", "stats load failed", e));
    }

    static void exportCsv(Context context) {
        Context app = context.getApplicationContext();
        if (!exporting.compareAndSet(false, true)) {
            Toast.makeText(app, R.string.stats_export_busy, Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            IO.execute(() -> {
                try {
                    List<StatsDb.Event> events = StatsDb.get(app).allEvents();
                    EXPORT.execute(() -> writeCsv(app, events));
                } catch (RuntimeException e) {
                    exportDone(app, app.getString(R.string.stats_export_failed, e.getMessage()));
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException rejected) {
            exportDone(app, app.getString(R.string.stats_export_failed, rejected.getMessage()));
        }
    }

    private static void writeCsv(Context app, List<StatsDb.Event> events) {
        try {
            File dir = app.getExternalFilesDir(null);
            if (dir == null) {
                exportDone(app, app.getString(R.string.storage_unavailable));
                return;
            }
            File out = StatsCsv.write(dir, events, pkg -> AppLabel.name(app, pkg));
            exportDone(app, app.getString(R.string.stats_export_done, out.getAbsolutePath()));
        } catch (Exception e) {
            exportDone(app, app.getString(R.string.stats_export_failed, e.getMessage()));
        }
    }

    private static void exportDone(Context app, String message) {
        exporting.set(false);
        MAIN.post(() -> Toast.makeText(app, message, Toast.LENGTH_LONG).show());
    }

    static void record(Context context, String pkg, int type, String how, ShotFiles.Request shot) {
        long at = System.currentTimeMillis();
        if (!StatsDb.validEvent(pkg, type, at) || !StatsDb.validField(how)) return;
        Context app = context.getApplicationContext();
        ZoneId zone = ZoneId.systemDefault();
        IO.execute(() -> {
            String path = shot == null ? null : ShotCapture.pathOf(app, shot);
            StatsDb.get(app).record(pkg, type, how, path, at, zone);
            refresh(app);
        });
    }

    static void refresh(Context context) {
        Context app = context.getApplicationContext();
        if (refreshPending.compareAndSet(false, true)) {
            IO.schedule(() -> {
                refreshPending.set(false);
                try {
                    Notify.refreshGuard(app, StatsDb.get(app).summary());
                } catch (RuntimeException e) {
                    Log.e("QingPing", "guard stats failed", e);
                }
            }, 250, TimeUnit.MILLISECONDS);
        }
    }

    static void clear(Context context, Consumer<Boolean> done) {
        Context app = context.getApplicationContext();
        IO.execute(() -> {
            boolean success = StatsDb.get(app).clear();
            refresh(app);
            MAIN.post(() -> done.accept(success));
        });
    }

    static void clearShots(Context context, IntConsumer done) {
        Context app = context.getApplicationContext();
        CompletableFuture<Integer> files = ShotCapture.clearAll(app);
        CompletableFuture<Void> links = CompletableFuture.runAsync(() -> StatsDb.get(app).clearShots(), IO);
        files.thenCombine(links, (count, ignored) -> count).whenCompleteAsync((count, error) -> {
            if (error != null) {
                Log.e("QingPing", "clear shots failed", error);
                done.accept(-1);
            } else {
                done.accept(count);
            }
        }, MAIN::post);
    }
}
