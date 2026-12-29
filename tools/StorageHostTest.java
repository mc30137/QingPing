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

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        List<Rule> rules = new ArrayList<>();
        for (int i = 0; i < 1000; i++) {
            rules.add(RuleInput.parse(Rule.TYPE_SPECIAL_PKG, Rule.SPECIAL_PKG, "", "").rule);
            rules.add(RuleInput.parse(Rule.TYPE_ID, "app." + i, "skip" + i, "").rule);
        }
        check(RuleStore.specialPkgs(rules).equals(java.util.Set.of(Rule.SPECIAL_PKG)));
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
