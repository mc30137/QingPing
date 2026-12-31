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
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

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

    private static boolean matches(StatsDb.Summary summary, int skips, int jumps, int apps, int today) {
        return summary.skips == skips && summary.jumps == jumps
                && summary.apps == apps && summary.today == today;
    }

    private static void migration(StatsDb stats, File path, int version, boolean partial) {
        seed(path, version, partial);
        check(stats.getWritableDatabase().getVersion() == 3, "数据库版本");
        check(stats.summary().today == 2, "只回填今日区间");
        check(matches(stats.summary(), 700, 5, 1, 2), "保留旧汇总");
        check(stats.allEvents().size() == 4, "保留旧明细");
        if (version == 2) {
            check("skip".equals(stats.allEvents().get(0).how), "保留方式");
            check(stats.shotLogs().size() == (partial ? 0 : 1), "截图关联");
        }
        stats.record("old", 2, "jump", null, START + 1, ZONE);
        stats.close();
        check(stats.summary().today == 3 && stats.summary().jumps == 6, "重开不重复回填");
        stats.close();
        SQLiteDatabase.deleteDatabase(path);
    }

    private static void counters(StatsDb stats) {
        check(stats.summary().today == 0, "新库");
        stats.record("bad", 0, null, null, START, ZONE);
        stats.record("bad", StatsDb.TYPE_SKIP, null, null, -1, ZONE);
        check(stats.allEvents().isEmpty() && matches(stats.summary(), 0, 0, 0, 0), "非法事件不写库");
        SQLiteDatabase db = stats.getWritableDatabase();
        for (int i = 0; i < 501; i++) {
            stats.record("test", StatsDb.TYPE_SKIP, null, null, START + i, ZONE);
        }
        stats.record("other", StatsDb.TYPE_JUMP, "jump", "test.jpg", END - 1, ZONE);
        stats.record("late", StatsDb.TYPE_SKIP, null, null, START - 1, ZONE);
        check(stats.summary().today == 502, "跨午夜及超过 500 条后计数");
        List<StatsDb.Event> events = stats.allEvents();
        check(events.size() == 500 && events.get(498).atMs == START + 3
                        && events.get(499).atMs == START - 1,
                "按插入顺序保留最近 500 条");
        StatsDb.Snapshot count = stats.snapshot(true);
        check(matches(count.summary, 502, 1, 3, 502)
                && count.rows.size() == 3, "列表和汇总一致");
        check("test".equals(count.rows.get(0).pkg)
                && "other".equals(stats.snapshot(false).rows.get(0).pkg), "次数与时间排序");
        check(matches(stats.summary(), 502, 1, 3, 502), "跳过与跳转累计");
        check(stats.shotLogs().size() == 1, "截图写入");
        stats.clearShots();
        check(stats.shotLogs().isEmpty() && stats.summary().today == 502
                && matches(stats.summary(), 502, 1, 3, 502), "清截图保留统计");
        db.execSQL("CREATE TEMP TRIGGER fail_insert BEFORE INSERT ON events "
                + "BEGIN SELECT RAISE(ABORT,'expected test failure'); END");
        stats.record("failed", 2, null, null, START, ZONE);
        check(stats.summary().today == 502 && matches(stats.summary(), 502, 1, 3, 502)
                && stats.allEvents().size() == 500, "插入失败回滚两类汇总");
        db.execSQL("CREATE TEMP TRIGGER fail_clear BEFORE DELETE ON events "
                + "BEGIN SELECT RAISE(ABORT,'expected test failure'); END");
        check(!stats.clear() && stats.summary().today == 502 && matches(stats.summary(), 502, 1, 3, 502),
                "清空失败回滚");
        db.execSQL("DROP TRIGGER fail_clear");
        db.execSQL("DROP TRIGGER fail_insert");
        db.execSQL("CREATE TEMP TRIGGER ignore_delete BEFORE DELETE ON events "
                + "BEGIN SELECT RAISE(IGNORE); END");
        stats.record("extra", 1, null, null, START, ZONE);
        check(matches(stats.summary(), 502, 1, 3, 502) && stats.allEvents().size() == 500,
                "静默跳过裁剪回滚新记录");
        check(!stats.clear() && matches(stats.summary(), 502, 1, 3, 502)
                && stats.allEvents().size() == 500, "静默跳过删除回滚已清表");
        db.execSQL("DROP TRIGGER ignore_delete");
        check(stats.clear() && stats.summary().today == 0 && stats.allEvents().isEmpty()
                && stats.snapshot(false).rows.isEmpty()
                && DatabaseUtils.queryNumEntries(db, "daily_stats") == 0, "清空全部统计");
        stats.close();
    }

    private static List<StatsDb.ShotLog> longList(StatsDb stats, File dir) {
        String existing = new File(dir, "QP_sample.jpg").getPath();
        String missing = new File(dir, "QP_missing.jpg").getPath();
        for (int i = 0; i < 105; i++) {
            stats.record("row" + i, StatsDb.TYPE_SKIP, null,
                    i % 2 == 0 ? existing : missing, START, ZONE);
        }
        List<StatsDb.ShotLog> logs = stats.shotLogs();
        check(logs.size() == 100 && logs.get(0).pkg.equals("row104")
                && logs.get(99).pkg.equals("row5"), "同毫秒日志按 ID 倒序，限制 100 条");
        check(stats.allEvents().get(0).pkg.equals("row104"), "CSV 同毫秒顺序一致");
        check(matches(stats.summary(), 105, 0, 105, 105), "首页汇总不受日志上限影响");
        stats.close();
        return logs;
    }

    private static void malformed(StatsDb stats) {
        SQLiteDatabase db = stats.getWritableDatabase();
        for (String col : new String[]{"skip", "jump"}) {
            db.execSQL("INSERT INTO stats(pkg," + col + ") VALUES('a',9223372036854775806),('b',1)");
            stats.record("b", col.equals("skip") ? 1 : 2, null, null, START, ZONE);
            check(stats.summary().today == 0 && stats.snapshot(true).rows.get(1).total == 1
                    && stats.allEvents().isEmpty(), "跨包同列合计越界回滚 " + col);
            db.execSQL("DELETE FROM stats");
        }
        for (String bad : new String[]{"-1", "253402300800000", "1.5", "'bad'", "9223372036854775807"}) {
            db.execSQL("INSERT INTO stats(pkg,last_ms) VALUES('bad'," + bad + ")");
            db.execSQL("INSERT INTO events(pkg,type,at_ms) VALUES('bad',1," + bad + ")");
            stats.record("bad", 1, null, null, START, ZONE);
            for (Runnable query : new Runnable[]{stats::summary, () -> stats.snapshot(false), stats::allEvents}) {
                try {
                    query.run();
                    throw new AssertionError("无效时间被读出 " + bad);
                } catch (IllegalStateException expected) {
                    check(DatabaseUtils.longForQuery(db, "SELECT skip FROM stats", null) == 0
                            && DatabaseUtils.queryNumEntries(db, "daily_stats") == 0, "坏时间不重写");
                }
            }
            check(stats.clear(), "允许显式清空损坏表");
        }
        stats.record("x", 1, new String(new char[65537]), null, START, ZONE);
        stats.record("x", 1, "a\ud800", null, START, ZONE);
        stats.record("x", 1, null, null, START, null);
        check(matches(stats.summary(), 0, 0, 0, 0) && stats.allEvents().isEmpty(), "异常字段拒绝入库");
        stats.close();
    }

    private static void overflow(StatsDb stats) {
        SQLiteDatabase db = stats.getWritableDatabase();
        db.execSQL("INSERT INTO stats(pkg,skip,jump) VALUES('full',9223372036854775806,1)");
        stats.record("full", StatsDb.TYPE_SKIP, null, null, START, ZONE);
        check(stats.snapshot(true).rows.get(0).total == Long.MAX_VALUE && stats.allEvents().isEmpty()
                && stats.summary().today == 0, "包内合计越界回滚");
        db.execSQL("INSERT INTO daily_stats VALUES(?,9223372036854775807)", new Object[]{TODAY.toEpochDay()});
        stats.record("extra", StatsDb.TYPE_SKIP, null, null, START, ZONE);
        check(stats.summary().today == Long.MAX_VALUE && stats.summary().apps == 1 && stats.allEvents().isEmpty(),
                "日计数溢出回滚应用汇总");
        db.execSQL("UPDATE daily_stats SET total = total + 1");
        try {
            stats.snapshot(false);
            throw new AssertionError("REAL 日计数不能截断");
        } catch (IllegalStateException expected) {}
        db.execSQL("DELETE FROM daily_stats");
        db.execSQL("INSERT INTO stats(pkg,skip) VALUES('negative',-1)");
        try {
            stats.summary();
            throw new AssertionError("负数不能被其余计数掩盖");
        } catch (IllegalStateException expected) {}
        db.execSQL("INSERT INTO events(pkg,type,at_ms) VALUES('bad',4294967297,0)");
        try {
            stats.allEvents();
            throw new AssertionError("越界类型不能截成跳过");
        } catch (ArithmeticException expected) {}
        check(stats.clear(), "清理隔离数据");
        stats.close();
    }

    private static void reuse(ShotLoader loader, List<StatsDb.ShotLog> logs, Runnable done)
            throws InterruptedException {
        Object[] rows = new Object[7];
        Arrays.setAll(rows, i -> new Object());
        CountDownLatch started = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        loader.submit(rows[0], false, () -> {
            started.countDown();
            try {
                if (!release.await(3, TimeUnit.SECONDS)) throw new AssertionError("模拟读取超时");
            } catch (InterruptedException e) {
                throw new AssertionError(e);
            }
            return "old";
        }, stale -> { throw new AssertionError("已经开始的旧任务覆盖复用行"); });
        check(started.await(3, TimeUnit.SECONDS), "后台任务已开始");
        int[] returned = {0};
        for (int i = 0; i < logs.size(); i++) {
            int position = i;
            loader.load(rows[i % rows.length], logs.get(i).shot, false, image -> {
                check(position >= logs.size() - rows.length, "只更新仍在显示的行");
                check((image != null) == (position % 2 == 0), "有图和缺图不串行");
                if (++returned[0] == rows.length) done.run();
            });
        }
        Object recycled = new Object();
        loader.load(recycled, logs.get(0).shot, false, image -> {
            throw new AssertionError("回收后仍显示图片");
        });
        loader.cancel(recycled);
        release.countDown();
    }

    private static void images(File dir, List<StatsDb.ShotLog> logs) throws Exception {
        File file = new File(dir, "QP_sample.jpg");
        try (FileOutputStream out = new FileOutputStream(file)) {
            Bitmap source = Bitmap.createBitmap(128, 256, Bitmap.Config.ARGB_8888);
            check(source.compress(Bitmap.CompressFormat.JPEG, 90, out), "生成测试图");
        }
        ShotLoader loader = new ShotLoader(() -> dir);
        reuse(loader, logs, () -> {
            loader.reset();
            preview(loader, file);
        });
    }

    private static void preview(ShotLoader loader, File file) {
        Object row = new Object();
        String path = file.getPath();
        String missing = new File(file.getParentFile(), "QP_missing.jpg").getPath();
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

    private static void csv(File dir) throws Exception {
        StatsDb.Event skip = new StatsDb.Event("one", StatsDb.TYPE_SKIP, 0, null);
        StatsDb.Event jump = new StatsDb.Event("two", StatsDb.TYPE_JUMP, 0, "a,\nb");
        List<StatsDb.Event> events = Arrays.asList(skip, jump);
        File out = StatsCsv.write(dir, events, pkg -> "名,\"称");
        byte[] original = Files.readAllBytes(out.toPath());
        String content = new String(original, StandardCharsets.UTF_8);
        String header = "\uFEFF时间,应用,包名,类型,方式\r\n";
        check(content.startsWith(header), "CSV 编码及表头");
        check(content.contains("\"名,\"\"称\",\"one\",\"跳过开屏\",\"\"\r\n")
                && content.endsWith("\"two\",\"拦截跳转\",\"a, b\"\r\n"), "CSV 转义和空字段");
        try {
            StatsCsv.write(dir, events, pkg -> {
                if ("two".equals(pkg)) throw new IllegalStateException("expected");
                return pkg;
            });
            throw new AssertionError("未触发导出失败");
        } catch (IllegalStateException expected) {
            check(Arrays.equals(original, Files.readAllBytes(out.toPath())), "导出失败保留旧文件");
            check(!new File(dir, "qingping_stats.csv.tmp").exists(), "清理未完成的 CSV");
        }
        StatsCsv.write(dir, java.util.Collections.emptyList(), pkg -> pkg);
        check(header.equals(new String(Files.readAllBytes(out.toPath()), StandardCharsets.UTF_8)),
                "空明细替换旧文件");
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
        checks += RuleStoreTest.run();
        migration(stats, path, 1, false);
        migration(stats, path, 2, false);
        migration(stats, path, 2, true);
        counters(stats);
        malformed(stats);
        overflow(stats);
        csv(dir);
        List<StatsDb.ShotLog> logs = longList(stats, dir);
        System.out.println("Storage and rules passed: " + checks);
        Looper.prepareMainLooper();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            throw new AssertionError("图片解码超时");
        }, 10000);
        images(dir, logs);
        Looper.loop();
    }
}
