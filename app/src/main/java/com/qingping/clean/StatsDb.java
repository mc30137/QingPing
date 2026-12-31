package com.qingping.clean;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.database.sqlite.SQLiteStatement;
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
    private static final long TIME_LIMIT = 253402300800000L; // UTC 10000-01-01
    private static final int MAX_EVENTS = 500;
    private static final int MAX_FIELD = 65536;
    // SQLite 的整数加法溢出会提升为 REAL，Cursor.getLong 则会丢掉类型信息。
    private static final String VALID_COUNTS = "typeof(skip)='integer' AND typeof(jump)='integer' "
            + "AND skip >= 0 AND jump >= 0 AND typeof(skip + jump)='integer' "
            + "AND typeof(last_ms)='integer' AND last_ms >= 0 AND last_ms < " + TIME_LIMIT
            + " AND typeof(pkg)='text' AND length(pkg) BETWEEN 1 AND " + MAX_FIELD;
    private static final String VALID_DAY = "typeof(total)='integer' AND total >= 0";
    private static final String TODAY = "SELECT COALESCE((SELECT CASE WHEN " + VALID_DAY
            + " THEN total ELSE -1 END FROM daily_stats WHERE day = ?),0)";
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
            type = eventType(row);
            atMs = row.getLong(3);
            how = row.getString(4);
            shot = row.getString(5);
            if (!validEvent(pkg, type, atMs) || !validField(how) || !validField(shot)) {
                throw new IllegalStateException("无效截图明细");
            }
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
                                + "WHERE at_ms >= ? AND at_ms < ? AND typeof(at_ms)='integer' "
                                + "AND typeof(type)='integer' AND type IN (1,2) "
                                + "AND typeof(pkg)='text' AND length(pkg) BETWEEN 1 AND " + MAX_FIELD,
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
        if (!validEvent(pkg, type, now) || !validField(how) || !validField(shot) || zone == null) {
            return;
        }
        try {
            SQLiteDatabase db = getWritableDatabase();
            db.beginTransaction();
            try {
                db.execSQL("INSERT OR IGNORE INTO stats(pkg, skip, jump, last_ms) VALUES(?, 0, 0, 0)",
                        new Object[]{pkg});
                String col = type == TYPE_JUMP ? "jump" : "skip";
                try (SQLiteStatement update = db.compileStatement("UPDATE stats SET " + col + " = "
                        + col + " + 1, last_ms = ? WHERE pkg = ? AND " + VALID_COUNTS
                        + " AND skip + jump < " + Long.MAX_VALUE
                        // 单包仍可自增时，同列跨包 SUM 也可能溢出。
                        + " AND (SELECT SUM(" + col + ") FROM stats) < " + Long.MAX_VALUE)) {
                    update.bindLong(1, now);
                    update.bindString(2, pkg);
                    if (update.executeUpdateDelete() != 1) throw new IllegalStateException("应用计数异常");
                }
                long day = localDay(now, zone);
                db.execSQL("INSERT OR IGNORE INTO daily_stats(day, total) VALUES(?, 0)", new Object[]{day});
                try (SQLiteStatement update = db.compileStatement("UPDATE daily_stats SET total = total + 1 "
                        + "WHERE day = ? AND " + VALID_DAY + " AND total < " + Long.MAX_VALUE)) {
                    update.bindLong(1, day);
                    if (update.executeUpdateDelete() != 1) throw new IllegalStateException("日计数异常");
                }
                trimDailyStats(db);
                ContentValues cv = new ContentValues();
                cv.put("pkg", pkg);
                cv.put("type", type);
                cv.put("at_ms", now);
                cv.put("how", how);
                cv.put("shot", shot);
                if (db.insertOrThrow("events", null, cv) == -1) {
                    throw new IllegalStateException("明细未写入");
                }
                db.execSQL("DELETE FROM events WHERE id NOT IN "
                        + "(SELECT id FROM events ORDER BY id DESC LIMIT " + MAX_EVENTS + ")");
                if (DatabaseUtils.queryNumEntries(db, "events") > MAX_EVENTS) {
                    throw new IllegalStateException("明细裁剪失败");
                }
                db.setTransactionSuccessful();
            } finally {
                db.endTransaction();
            }
        } catch (Exception e) {
            Log.e(TAG, "record failed", e);
        }
    }

    static boolean validEvent(String pkg, int type, long atMs) {
        return pkg != null && !pkg.isEmpty() && validField(pkg) && !pkg.trim().isEmpty()
                && (type == TYPE_SKIP || type == TYPE_JUMP) && atMs >= 0 && atMs < TIME_LIMIT;
    }

    // SQLite 和 UTF-8 编码前先拒绝残缺代理对，避免写入后静默变成替换字符。
    static boolean validField(String value) {
        if (value == null) return true;
        if (value.length() > MAX_FIELD) return false;
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isLowSurrogate(ch)) return false;
            if (Character.isHighSurrogate(ch)
                    && (++i == value.length() || !Character.isLowSurrogate(value.charAt(i)))) return false;
        }
        return true;
    }

    private static int eventType(Cursor row) {
        if (row.getType(2) != Cursor.FIELD_TYPE_INTEGER || row.getType(3) != Cursor.FIELD_TYPE_INTEGER) {
            throw new IllegalStateException("无效事件类型或时间");
        }
        return Math.toIntExact(row.getLong(2));
    }

    private static long count(long value) {
        if (value < 0) throw new IllegalStateException("统计计数为负");
        return value;
    }

    static final class Summary {
        final long skips, jumps, today;
        final int apps;

        Summary(long skips, long jumps, int apps, long today) {
            if (apps < 0) throw new IllegalStateException("应用数为负");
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
                "SELECT pkg, skip, jump, last_ms, " + VALID_COUNTS + " FROM stats ORDER BY " + order, null)) {
            while (c.moveToNext()) {
                if (c.getInt(4) != 1) throw new IllegalStateException("应用计数异常");
                rows.add(new Row(c));
            }
        }
        return new Snapshot(rows, todayTotal());
    }

    // 首页及通知只读取汇总，不为每个应用创建列表行。
    synchronized Summary summary() {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COALESCE(SUM(skip),0), COALESCE(SUM(jump),0), COUNT(*), "
                        + "(" + TODAY + "), COALESCE(MIN(" + VALID_COUNTS + "),1) FROM stats",
                new String[]{Long.toString(LocalDate.now().toEpochDay())})) {
            if (!c.moveToFirst() || c.getInt(4) != 1) throw new IllegalStateException("应用计数异常");
            return new Summary(c.getLong(0), c.getLong(1), Math.toIntExact(c.getLong(2)), c.getLong(3));
        }
    }

    private long todayTotal() {
        return DatabaseUtils.longForQuery(getReadableDatabase(), TODAY,
                new String[]{Long.toString(LocalDate.now().toEpochDay())});
    }

    synchronized List<Event> allEvents() {
        List<Event> out = new ArrayList<>();
        int remaining = 4 * 1024 * 1024; // 限制损坏库一次导出快照保留的 UTF-16 单元。
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT id, pkg, type, at_ms, how FROM events ORDER BY at_ms DESC, id DESC", null)) {
            while (c.moveToNext()) {
                Event event = new Event(c.getString(1), eventType(c), c.getLong(3), c.getString(4));
                if (out.size() >= MAX_EVENTS || !validEvent(event.pkg, event.type, event.atMs)
                        || !validField(event.how)) throw new IllegalStateException("无效统计明细");
                remaining -= event.pkg.length() + (event.how == null ? 0 : event.how.length());
                if (remaining < 0) throw new IllegalStateException("统计明细过大");
                out.add(event);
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
                // RAISE(IGNORE) 不抛异常，也不能让部分清空提交。
                if (DatabaseUtils.queryNumEntries(db, "stats") != 0
                        || DatabaseUtils.queryNumEntries(db, "daily_stats") != 0
                        || DatabaseUtils.queryNumEntries(db, "events") != 0) {
                    throw new IllegalStateException("统计未完全清空");
                }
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
