package com.qingping.clean;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.util.Log;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/** 按包名统计拦截次数，全部存本机 SQLite；明细只保留最近 500 条。 */
public final class StatsDb extends SQLiteOpenHelper {
    public static final int TYPE_SKIP = 1;
    public static final int TYPE_JUMP = 2;

    private static final String TAG = "QingPing";
    private static final String DB_NAME = "qingping_stats.db";
    private static final int DB_VERSION = 3;
    private static volatile StatsDb sInstance;

    static final class Row {
        final String pkg;
        final long skip, jump, total;
        final long lastMs;

        Row(Cursor row) {
            pkg = row.getString(0);
            skip = count(row.getLong(1));
            jump = count(row.getLong(2));
            total = Math.addExact(skip, jump);
            lastMs = row.getLong(3);
        }
    }

    static final class Event {
        final String pkg, how;
        final int type;
        final long atMs;

        Event(String pkg, int type, long atMs, String how) {
            this.pkg = pkg;
            this.type = type;
            this.atMs = atMs;
            this.how = how;
        }
    }

    static final class ShotLog {
        final long id, atMs;
        final String pkg, how, shot;
        final int type;

        ShotLog(Cursor row) {
            id = row.getLong(0);
            pkg = row.getString(1);
            type = row.getInt(2);
            atMs = row.getLong(3);
            how = row.getString(4);
            shot = row.getString(5);
        }
    }

    private StatsDb(Context c) {
        super(c.getApplicationContext(), DB_NAME, null, DB_VERSION);
    }

    public static StatsDb get(Context c) {
        if (sInstance == null) {
            synchronized (StatsDb.class) {
                if (sInstance == null) {
                    sInstance = new StatsDb(c);
                }
            }
        }
        return sInstance;
    }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS stats ("
                + "pkg TEXT PRIMARY KEY, "
                + "skip INTEGER NOT NULL DEFAULT 0, "
                + "jump INTEGER NOT NULL DEFAULT 0, "
                + "last_ms INTEGER NOT NULL DEFAULT 0)");
        db.execSQL("CREATE TABLE IF NOT EXISTS events ("
                + "id INTEGER PRIMARY KEY AUTOINCREMENT, pkg TEXT, type INTEGER, at_ms INTEGER, "
                + "how TEXT, shot TEXT)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_events_time ON events(at_ms)");
        createDailyStats(db);
    }

    private static void createDailyStats(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE daily_stats (day INTEGER PRIMARY KEY, total INTEGER NOT NULL)");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        if (oldVersion < 3) {
            // v1 → v2 曾忽略 ALTER 失败，两种旧库都检查缺列。
            boolean addHow, addShot;
            try (Cursor c = db.rawQuery("SELECT * FROM events LIMIT 0", null)) {
                addHow = c.getColumnIndex("how") < 0;
                addShot = c.getColumnIndex("shot") < 0;
            }
            if (addHow) {
                db.execSQL("ALTER TABLE events ADD COLUMN how TEXT");
            }
            if (addShot) {
                db.execSQL("ALTER TABLE events ADD COLUMN shot TEXT");
            }
            createDailyStats(db);
            // 旧版已裁掉的明细无法还原日期，不能把累计值算到今天。
            ZoneId zone = ZoneId.systemDefault();
            LocalDate today = LocalDate.now(zone);
            for (LocalDate day : new LocalDate[]{today.minusDays(1), today}) {
                db.execSQL("INSERT INTO daily_stats(day, total) SELECT ?, COUNT(*) FROM events "
                                + "WHERE at_ms >= ? AND at_ms < ?",
                        new Object[]{day.toEpochDay(), day.atStartOfDay(zone).toInstant().toEpochMilli(),
                                day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()});
            }
        }
    }

    private static long localDay(long atMs, ZoneId zone) {
        return Instant.ofEpochMilli(atMs).atZone(zone).toLocalDate().toEpochDay();
    }

    private static void trimDailyStats(SQLiteDatabase db) {
        // 保留昨天，允许跨午夜入队及切换时区回到前一天。
        db.execSQL("DELETE FROM daily_stats WHERE day < ?",
                new Object[]{LocalDate.now().minusDays(1).toEpochDay()});
    }

    /**
     * 汇总和明细同一事务写入，使用确认时刻而非后台执行时刻。
     * @param how  拦截方式（跳过按钮 / 图片广告坐标 / 自动返回等）
     * @param shot 测试模式下「点击之前」的截图绝对路径，未开启时为 null
     */
    synchronized void record(String pkg, int type, String how, String shot, long now, ZoneId zone) {
        if (!validEvent(pkg, type, now)) {
            return;
        }
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                db.execSQL("INSERT OR IGNORE INTO stats(pkg, skip, jump, last_ms) VALUES(?, 0, 0, 0)",
                        new Object[]{pkg});
                String col = type == TYPE_JUMP ? "jump" : "skip";
                db.execSQL("UPDATE stats SET " + col + " = " + col + " + 1, last_ms = ? WHERE pkg = ?",
                        new Object[]{now, pkg});
                Object[] day = {localDay(now, zone)};
                db.execSQL("INSERT OR IGNORE INTO daily_stats(day, total) VALUES(?, 0)", day);
                db.execSQL("UPDATE daily_stats SET total = total + 1 WHERE day = ?", day);
                trimDailyStats(db);
                ContentValues cv = new ContentValues();
                cv.put("pkg", pkg);
                cv.put("type", type);
                cv.put("at_ms", now);
                cv.put("how", how);
                cv.put("shot", shot);
                db.insertOrThrow("events", null, cv);
                db.execSQL("DELETE FROM events WHERE id NOT IN "
                        + "(SELECT id FROM events ORDER BY id DESC LIMIT 500)");
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            Log.e(TAG, "record failed", e);
        }
    }

    static boolean validEvent(String pkg, int type, long atMs) {
        return pkg != null && !pkg.isEmpty() && (type == TYPE_SKIP || type == TYPE_JUMP)
                && atMs >= 0 && atMs < 253402300800000L; // UTC 10000-01-01
    }

    private static long count(long value) {
        if (value < 0) throw new IllegalStateException("统计计数为负");
        return value;
    }

    static final class Summary {
        final long skips, jumps, today;
        final int apps;

        Summary(long skips, long jumps, int apps, long today) {
            this.skips = count(skips);
            this.jumps = count(jumps);
            this.apps = apps;
            this.today = count(today);
        }
    }

    static final class Snapshot {
        final List<Row> rows;
        final Summary summary;

        Snapshot(List<Row> rows, long today) {
            this.rows = rows;
            long skips = 0, jumps = 0;
            for (Row row : rows) {
                skips = Math.addExact(skips, row.skip);
                jumps = Math.addExact(jumps, row.jump);
            }
            summary = new Summary(skips, jumps, rows.size(), today);
        }
    }

    // 与 record/clear 共用锁，列表和今日计数之间不会插入写操作。
    synchronized Snapshot snapshot(boolean byCount) {
        List<Row> rows = new ArrayList<>();
        String order = byCount ? "skip + jump DESC, last_ms DESC, pkg" : "last_ms DESC, pkg";
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT pkg, skip, jump, last_ms FROM stats ORDER BY " + order, null)) {
            while (c.moveToNext()) {
                rows.add(new Row(c));
            }
        }
        return new Snapshot(rows, todayTotal());
    }

    // 首页及通知只读取汇总，不为每个应用创建列表行。
    synchronized Summary summary() {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COALESCE(SUM(skip),0), COALESCE(SUM(jump),0), COUNT(*), "
                        + "COALESCE((SELECT total FROM daily_stats WHERE day = ?),0) FROM stats",
                new String[]{Long.toString(LocalDate.now().toEpochDay())})) {
            c.moveToFirst();
            return new Summary(c.getLong(0), c.getLong(1), c.getInt(2), c.getLong(3));
        }
    }

    private long todayTotal() {
        return DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT COALESCE(SUM(total), 0) FROM daily_stats WHERE day = ?",
                new String[]{Long.toString(LocalDate.now().toEpochDay())});
    }

    synchronized List<Event> allEvents() {
        List<Event> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT pkg, type, at_ms, how FROM events ORDER BY at_ms DESC, id DESC", null)) {
            while (c.moveToNext()) {
                out.add(new Event(c.getString(0), c.getInt(1), c.getLong(2), c.getString(3)));
            }
        }
        return out;
    }

    /** 测试模式下的截图记录，按时间倒序，最多 100 条。 */
    synchronized List<ShotLog> shotLogs() {
        List<ShotLog> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, pkg, type, at_ms, how, shot FROM events "
                        + "WHERE shot IS NOT NULL AND shot <> '' ORDER BY at_ms DESC, id DESC LIMIT 100",
                null)) {
            while (c.moveToNext()) {
                out.add(new ShotLog(c));
            }
        }
        return out;
    }

    /** 清空测试日志：只去掉明细里的截图关联，不动按应用统计。 */
    synchronized void clearShots() {
        getWritableDatabase().execSQL("UPDATE events SET shot = NULL WHERE shot IS NOT NULL");
    }

    synchronized boolean clear() {
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                db.execSQL("DELETE FROM stats");
                db.execSQL("DELETE FROM daily_stats");
                db.execSQL("DELETE FROM events");
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
            return true;
        } catch (Exception e) {
            Log.e(TAG, "clear failed", e);
            return false;
        }
    }
}
