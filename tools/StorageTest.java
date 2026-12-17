package com.qingping.clean;

import android.content.Context;
import android.content.ContextWrapper;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import java.io.File;
import java.io.FileOutputStream;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;

/** 在独立的 app_process 中运行，所有文件定向到本次测试的临时目录。 */
public final class StorageTest {
    private static int checks;
    private static final ZoneId ZONE = ZoneId.systemDefault();
    private static final LocalDate TODAY = LocalDate.now(ZONE);
    private static final long START = TODAY.atStartOfDay(ZONE).toInstant().toEpochMilli();
    private static final long END = TODAY.plusDays(1).atStartOfDay(ZONE).toInstant().toEpochMilli();

    private static void check(boolean ok, String name) {
        if (!ok) {
            throw new AssertionError(name);
        }
        checks++;
    }

    private static void seed(File path, int version, boolean partial) {
        try (SQLiteDatabase db = SQLiteDatabase.openOrCreateDatabase(path, null)) {
            db.execSQL("CREATE TABLE stats(pkg TEXT PRIMARY KEY, skip INTEGER, jump INTEGER, last_ms INTEGER)");
            db.execSQL("INSERT INTO stats VALUES('old', 700, 5, ?)", new Object[]{START});
            db.execSQL("CREATE TABLE events(id INTEGER PRIMARY KEY AUTOINCREMENT, "
                    + "pkg TEXT, type INTEGER, at_ms INTEGER)");
            for (long at : new long[]{START - 1, START, END - 1, END}) {
                db.execSQL("INSERT INTO events(pkg,type,at_ms) VALUES('old',1,?)", new Object[]{at});
            }
            if (version == 2) {
                db.execSQL("ALTER TABLE events ADD COLUMN how TEXT");
                db.execSQL("UPDATE events SET how = 'skip'");
                if (!partial) {
                    db.execSQL("ALTER TABLE events ADD COLUMN shot TEXT");
                    db.execSQL("UPDATE events SET shot = 'old.jpg' WHERE id = 2");
                }
            }
            db.setVersion(version);
        }
    }

    private static void migration(StatsDb stats, File path, int version, boolean partial) {
        seed(path, version, partial);
        check(stats.getWritableDatabase().getVersion() == 3, "数据库版本");
        check(stats.todayTotal() == 2, "只回填今日区间");
        check(Arrays.equals(stats.totals(), new int[]{700, 5, 1}), "保留旧汇总");
        check(stats.allEvents().size() == 4, "保留旧明细");
        if (version == 2) {
            check("skip".equals(stats.allEvents().get(0).how), "保留方式");
            check(stats.shotLogs().size() == (partial ? 0 : 1), "截图关联");
        }
        stats.record("old", 2, "jump", null, START + 1, ZONE);
        stats.close();
        check(stats.todayTotal() == 3 && stats.totals()[1] == 6, "重开不重复回填");
        stats.close();
        SQLiteDatabase.deleteDatabase(path);
    }

    private static void counters(StatsDb stats) {
        check(stats.todayTotal() == 0, "新库");
        SQLiteDatabase db = stats.getWritableDatabase();
        for (int i = 0; i < 501; i++) {
            stats.record("test", StatsDb.TYPE_SKIP, null, null, START + i, ZONE);
        }
        stats.record("other", StatsDb.TYPE_JUMP, "jump", "test.jpg", END - 1, ZONE);
        stats.record("late", StatsDb.TYPE_SKIP, null, null, START - 1, ZONE);
        check(stats.todayTotal() == 502, "跨午夜及超过 500 条后计数");
        List<StatsDb.Event> events = stats.allEvents();
        check(events.size() == 500 && events.get(498).atMs == START + 3
                        && events.get(499).atMs == START - 1,
                "按插入顺序保留最近 500 条");
        int[] totals = {502, 1, 3};
        check(Arrays.equals(stats.totals(), totals), "跳过与跳转累计");
        check(stats.shotLogs().size() == 1, "截图写入");
        stats.clearShots();
        check(stats.shotLogs().isEmpty() && stats.todayTotal() == 502
                && Arrays.equals(stats.totals(), totals), "清截图保留统计");
        db.execSQL("CREATE TEMP TRIGGER fail_insert BEFORE INSERT ON events "
                + "BEGIN SELECT RAISE(ABORT,'expected test failure'); END");
        stats.record("failed", 2, null, null, START, ZONE);
        check(stats.todayTotal() == 502 && Arrays.equals(stats.totals(), totals)
                && stats.allEvents().size() == 500, "插入失败回滚两类汇总");
        db.execSQL("CREATE TEMP TRIGGER fail_clear BEFORE DELETE ON events "
                + "BEGIN SELECT RAISE(ABORT,'expected test failure'); END");
        check(!stats.clear() && stats.todayTotal() == 502 && Arrays.equals(stats.totals(), totals),
                "清空失败回滚");
        db.execSQL("DROP TRIGGER fail_clear");
        check(stats.clear() && stats.todayTotal() == 0 && stats.allEvents().isEmpty()
                && stats.queryAll(false).isEmpty()
                && DatabaseUtils.queryNumEntries(db, "daily_stats") == 0, "清空全部统计");
        stats.close();
    }

    private static void images(File dir) throws Exception {
        File file = new File(dir, "sample.jpg");
        try (FileOutputStream out = new FileOutputStream(file)) {
            Bitmap source = Bitmap.createBitmap(128, 256, Bitmap.Config.ARGB_8888);
            check(source.compress(Bitmap.CompressFormat.JPEG, 90, out), "生成测试图");
        }
        ShotLoader loader = new ShotLoader();
        Object row = new Object();
        String path = file.getPath();
        String missing = new File(dir, "missing.jpg").getPath();
        loader.load(row, path, false, image -> { throw new AssertionError("刷新后回填"); });
        loader.reset();
        loader.load(row, missing, false, image -> { throw new AssertionError("复用后回填"); });
        loader.load(row, path, false, thumb -> {
            check(Looper.myLooper() == Looper.getMainLooper(), "主线程回填");
            check(thumb != null && thumb.getWidth() == 16, "缩略图");
            loader.load(row, path, false, cached -> check(cached == thumb, "复用缩略图"));
            loader.load(row, path, true, preview -> {
                check(preview != null && preview.getWidth() == 64, "预览独立采样");
                check(file.delete(), "删除测试图");
                loader.reset();
                loader.load(row, path, false, gone -> {
                    check(gone == null, "刷新清缓存，缺图不复用");
                    loader.close();
                    System.out.println("StorageTest passed: " + checks);
                    System.exit(0);
                });
            });
        });
    }

    public static void main(String[] args) throws Exception {
        Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> {
            failure.printStackTrace(System.err);
            System.exit(1);
        });
        File dir = new File(args[0]);
        File path = new File(dir, "test.db");
        check(!path.exists(), "使用全新隔离库");
        StatsDb stats = StatsDb.get(new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getDatabasePath(String name) { return path; }
        });
        migration(stats, path, 1, false);
        migration(stats, path, 2, false);
        migration(stats, path, 2, true);
        counters(stats);
        System.out.println("SQLite passed: " + checks);
        Looper.prepareMainLooper();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            throw new AssertionError("图片解码超时");
        }, 10000);
        images(dir);
        Looper.loop();
    }
}
