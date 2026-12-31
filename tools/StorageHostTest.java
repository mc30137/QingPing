package com.qingping.clean;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.AbstractList;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** 只运行 JVM 可执行的生产逻辑。android.jar 仅为类加载提供签名。 */
public final class StorageHostTest {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static void boundaries(Path dir) throws Exception {
        for (long time : new long[]{Long.MIN_VALUE, -1, 0, 1, 253402300799999L, 253402300800000L, Long.MAX_VALUE}) {
            for (int type : new int[]{Integer.MIN_VALUE, -1, 0, 1, 2, 3, Integer.MAX_VALUE}) {
                check(StatsDb.validEvent("app", type, time)
                        == (time >= 0 && time <= 253402300799999L && (type == 1 || type == 2)));
            }
        }
        try {
            new StatsDb.Summary(0, 0, -1, 0);
            throw new AssertionError("负应用数");
        } catch (IllegalStateException expected) {}
        check(RuleStore.specialPkgs(null).isEmpty() && RuleStore.specialPkgs(Arrays.asList(null,
                new Rule(Rule.SPECIAL_PKG, 4, null, 0, false))).isEmpty());
        String escaped = "\\u8df3".repeat(4096);
        check(RuleStore.validEncoding("[\"" + escaped + "\"]")
                && !RuleStore.validEncoding("[\"" + escaped + "a\"]"));
        for (int i = 0; i < 128; i++) {
            char c = (char) i;
            check(RuleStore.validEncoding("[\"\\" + c + "\"]") == ("\"\\/bfnrt".indexOf(c) >= 0));
        }
        List<StatsDb.Event> rows = new ArrayList<>();
        List<String> expected = new ArrayList<>();
        for (String prefix : new String[]{"", "\r\n", "\t\u001f", "\u00a0", "\u200b", "\ufeff",
                "\u2028\u2029", "\u3000", "\u0085", "\u2066\u200e"}) {
            for (char op : "=+-@＝＋－＠﹦﹢﹣﹫−".toCharArray()) {
                String raw = prefix + op + "1,\"跳过😀\"";
                String safe = "\"'" + prefix.replaceAll("[\\p{Cc}\\u2028\\u2029]", " ")
                        + op + "1,\"\"跳过😀\"\"\"";
                rows.add(new StatsDb.Event(raw, 2, 0, raw));
                expected.add("," + safe + "," + safe + ",\"拦截跳转\"," + safe);
            }
        }
        Path csv = StatsCsv.write(dir.toFile(), rows, pkg -> pkg).toPath();
        String[] lines = Files.readString(csv).split("\r\n", -1);
        check(lines.length == rows.size() + 2 && lines[0].equals("\ufeff时间,应用,包名,类型,方式")
                && lines[lines.length - 1].isEmpty());
        for (int i = 0; i < rows.size(); i++) check(lines[i + 1].endsWith(expected.get(i)));
        String max = "😀".repeat(32768);
        StatsCsv.write(dir.toFile(), List.of(new StatsDb.Event("x", 1, 0, max)), pkg -> null);
        check(Files.readString(csv).endsWith(",\"\",\"x\",\"跳过开屏\",\"" + max + "\"\r\n"));
        byte[] previous = Files.readAllBytes(csv);
        for (StatsDb.Event bad : new StatsDb.Event[]{null, new StatsDb.Event(null, 1, 0, ""),
                new StatsDb.Event(" ", 1, 0, ""), new StatsDb.Event("\udc00", 1, 0, ""),
                new StatsDb.Event(max + "x", 1, 0, ""), new StatsDb.Event("x", 2, 0, max + "x"),
                new StatsDb.Event("x", 1, 0, "a\ud800")}) {
            try {
                StatsCsv.write(dir.toFile(), Arrays.asList(rows.get(0), bad), pkg -> pkg);
                throw new AssertionError("无效尾行不能替换旧文件");
            } catch (IOException expectedFailure) {
                check(Arrays.equals(previous, Files.readAllBytes(csv))
                        && !Files.exists(dir.resolve("qingping_stats.csv.tmp")));
            }
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        boundaries(dir);
        List<Rule> rules = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            rules.add(RuleInput.parse(Rule.TYPE_SPECIAL_PKG, Rule.SPECIAL_PKG, "", "").rule);
            rules.add(RuleInput.parse(Rule.TYPE_ID, "app.p" + i, "skip" + i, "").rule);
        }
        check(!rules.contains(null) && RuleStore.specialPkgs(rules).equals(java.util.Set.of(Rule.SPECIAL_PKG)));
        android.database.Cursor cursor = (android.database.Cursor) java.lang.reflect.Proxy.newProxyInstance(
                StorageHostTest.class.getClassLoader(), new Class<?>[]{android.database.Cursor.class},
                (obj, method, params) -> {
                    if (method.getName().equals("getString")) return "pkg";
                    if (method.getName().equals("getLong")) return (int) params[0] == 1 ? 1L << 33 : 1L;
                    throw new AssertionError(method);
                });
        StatsDb.Row large = new StatsDb.Row(cursor);
        check(large.total == (1L << 33) + 1);
        StatsDb.Snapshot snapshot = new StatsDb.Snapshot(java.util.Collections.nCopies(10000, large), 1L << 32);
        check(snapshot.summary.skips == (10000L << 33) && snapshot.summary.jumps == 10000
                && snapshot.summary.today == 1L << 32);
        check(!StatsDb.validEvent("pkg", 3, 0));
        try {
            new StatsDb.Summary(0, -1, 1, 0);
            throw new AssertionError();
        } catch (IllegalStateException expected) {}
        List<StatsDb.Event> rows = new AbstractList<>() {
            @Override public int size() { return 10000; }
            @Override public StatsDb.Event get(int i) {
                return new StatsDb.Event("@pkg" + (i % 10), StatsDb.TYPE_SKIP, i,
                        "\r\n+1,\"x\"" + i);
            }
        };
        Path csv = StatsCsv.write(dir.toFile(), List.of(), pkg -> pkg).toPath();
        check(Files.readAllLines(csv).size() == 1);
        Files.write(csv, new byte[]{(byte) 0xe4, (byte) 0xb8});
        byte[] original = Files.readAllBytes(csv);
        Path stale = dir.resolve("qingping_stats.csv.tmp");
        Files.createLink(stale, csv);
        try {
            StatsCsv.write(dir.toFile(), List.of(new StatsDb.Event("x", 1, -1, "")), pkg -> pkg);
            throw new AssertionError();
        } catch (IOException expected) {
            check(Arrays.equals(original, Files.readAllBytes(csv)) && !Files.exists(stale));
        }
        for (int mode = 0; mode < 6; mode++) {
            final int fault = mode;
            int[] reads = {0};
            try {
                StatsCsv.write(dir.toFile(), mode < 2
                        ? List.of(new StatsDb.Event("pkg", 1, mode == 0 ? -1 : Long.MAX_VALUE, ""))
                        : rows, pkg -> {
                            if (++reads[0] < 5000) return pkg;
                            if (fault == 2) throw new IllegalStateException();
                            if (fault == 3) return "x".repeat(65537);
                            if (fault == 4) return "\ud800";
                            throw new IllegalArgumentException();
                        });
                throw new AssertionError();
            } catch (IOException | IllegalStateException | IllegalArgumentException expected) {
                check(Arrays.equals(original, Files.readAllBytes(csv)));
                check(!Files.exists(dir.resolve("qingping_stats.csv.tmp")));
            }
        }
        String format = new String(Character.toChars(0xE0001));
        StatsCsv.write(dir.toFile(), List.of(new StatsDb.Event("pkg", 1, 1, "ok")), pkg -> format + "=1");
        check(Files.readString(csv).contains("\"'" + format + "=1\""));
        StatsCsv.write(dir.toFile(), rows, pkg -> "\ufeff\t=-名,\"称");
    }
}
