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

    public static class Row {
        public String pkg;
        public int skip;
        public int jump;
        public long lastMs;
        public int total;
    }

    public static class Event {
        public String pkg;
        public int type;
        public long atMs;
        public String how;
        public String shot;
    }

    /** 测试日志中的一条：带截图路径的拦截明细。 */
    public static class ShotLog {
        public long id;
        public String pkg;
        public int type;
        public long atMs;
        public String how;
        public String shot;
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
        if (pkg == null || pkg.isEmpty()) {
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

    public synchronized List<Row> queryAll(boolean byCount) {
        List<Row> out = new ArrayList<>();
        String order = byCount ? "total DESC, last_ms DESC" : "last_ms DESC";
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT pkg, skip, jump, last_ms, (skip + jump) AS total FROM stats ORDER BY " + order,
                null);
        if (c != null) {
            try {
                while (c.moveToNext()) {
                    Row r = new Row();
                    r.pkg = c.getString(0);
                    r.skip = c.getInt(1);
                    r.jump = c.getInt(2);
                    r.lastMs = c.getLong(3);
                    r.total = c.getInt(4);
                    out.add(r);
                }
            } finally {
                c.close();
            }
        }
        return out;
    }

    /** @return [累计跳过, 累计拦截跳转, 涉及应用数] */
    public synchronized int[] totals() {
        int[] t = new int[3];
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT COALESCE(SUM(skip),0), COALESCE(SUM(jump),0), COUNT(*) FROM stats", null);
        if (c != null) {
            try {
                if (c.moveToFirst()) {
                    t[0] = c.getInt(0);
                    t[1] = c.getInt(1);
                    t[2] = c.getInt(2);
                }
            } finally {
                c.close();
            }
        }
        return t;
    }

    public synchronized int todayTotal() {
        return (int) DatabaseUtils.longForQuery(getReadableDatabase(),
                "SELECT COALESCE(SUM(total), 0) FROM daily_stats WHERE day = ?",
                new String[]{Long.toString(LocalDate.now().toEpochDay())});
    }

    public synchronized List<Event> allEvents() {
        List<Event> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT pkg, type, at_ms, how, shot FROM events ORDER BY at_ms DESC", null);
        if (c != null) {
            try {
                while (c.moveToNext()) {
                    Event e = new Event();
                    e.pkg = c.getString(0);
                    e.type = c.getInt(1);
                    e.atMs = c.getLong(2);
                    e.how = c.getString(3);
                    e.shot = c.getString(4);
                    out.add(e);
                }
            } finally {
                c.close();
            }
        }
        return out;
    }

    /** 测试模式下的截图记录，按时间倒序，最多 100 条。 */
    public synchronized List<ShotLog> shotLogs() {
        List<ShotLog> out = new ArrayList<>();
        Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, pkg, type, at_ms, how, shot FROM events "
                        + "WHERE shot IS NOT NULL AND shot <> '' ORDER BY at_ms DESC LIMIT 100",
                null);
        if (c != null) {
            try {
                while (c.moveToNext()) {
                    ShotLog s = new ShotLog();
                    s.id = c.getLong(0);
                    s.pkg = c.getString(1);
                    s.type = c.getInt(2);
                    s.atMs = c.getLong(3);
                    s.how = c.getString(4);
                    s.shot = c.getString(5);
                    out.add(s);
                }
            } finally {
                c.close();
            }
        }
        return out;
    }

    /** 清空测试日志：只去掉明细里的截图关联，不动按应用统计。 */
    public synchronized void clearShots() {
        try {
            getWritableDatabase().execSQL(
                    "UPDATE events SET shot = NULL WHERE shot IS NOT NULL");
        } catch (Exception e) {
            Log.e(TAG, "clearShots failed", e);
        }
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
