package com.qingping.clean;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import java.lang.reflect.Proxy;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 只模拟本轮用到的偏好设置接口，JSON 解析和规则存取使用实际 Android 实现。 */
final class RuleStoreTest extends ContextWrapper {
    private final Map<String, Object> saved = new HashMap<>();
    private final Map<String, Object> pending = new HashMap<>();
    private int writes;
    private int checks;

    private RuleStoreTest() {
        super(null);
    }

    @Override public Context getApplicationContext() {
        return this;
    }

    @Override public SharedPreferences getSharedPreferences(String name, int mode) {
        return (SharedPreferences) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{SharedPreferences.class, SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "getString":
                        case "getBoolean":
                            return saved.getOrDefault(args[0], args[1]);
                        case "edit":
                            return proxy;
                        case "putBoolean":
                        case "putString":
                            pending.put((String) args[0], args[1]);
                            return proxy;
                        case "apply":
                            saved.putAll(pending);
                            pending.clear();
                            writes++;
                            return null;
                        default:
                            throw new AssertionError(method);
                    }
                });
    }

    private void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    static int run() {
        RuleStoreTest test = new RuleStoreTest();
        test.defaults();
        test.corruption();
        return test.checks;
    }

    private void rejected(Object bad) {
        saved.clear();
        saved.put(Prefs.K_RULES, bad);
        int before = writes;
        RuleStore.ensureDefaults(this);
        check(RuleStore.custom(this).isEmpty()
                && !RuleStore.add(this, new Rule("*", Rule.TYPE_ID, "skip", 0, false))
                && !RuleStore.remove(this, 7) && before == writes
                && saved.get(Prefs.K_RULES) == bad, "损坏批次不得部分启用或重写 " + checks);
    }

    private void corruption() {
        String row = "{\"id\":7,\"pkg\":\"reader.app\",\"type\":1,\"value\":\"skip\"}";
        String pair = "[" + row + "," + row.replace(":7", ":8") + "]";
        for (int i = 0; i < pair.length(); i++) rejected(pair.substring(0, i));
        for (String bad : new String[]{
                row.replace("\"id\":7,", ""), row.replace("7", "7,\"id\":8"),
                row.replace("7", "7,\"\\u0069d\":8"), row.replace("7", "9223372036854775808"),
                row.replace("7", "-9223372036854775809"), row.replace("7", "1e2"),
                row.replace("7", "\"7\""), row.replace("7", "null"),
                row.replace("\"reader.app\"", "null"), row.replace("\"skip\"", "null"),
                row.replace("skip", " "), row.replace("skip", "\\q"), row.replace("skip", "\\uD800"),
                row.replace("skip", "\\u+041"), row.replace("skip", "\\u12xz"),
                row.replace("skip", new String(new char[4097]).replace('\0', 's')),
                row.replace("skip", "ok\",\"extra\":1,\"x\":\"bad")}) {
            rejected("[" + row.replace(":7", ":8") + "," + bad + "]");
        }
        rejected(42);
        rejected(false);
        StringBuilder batch = new StringBuilder("[");
        for (int i = 0; i < 1024; i++) {
            if (i != 0) batch.append(',');
            batch.append(row.replace(":7", ":" + i));
        }
        saved.clear();
        saved.put(Prefs.K_RULES, batch.toString() + "]");
        int before = writes;
        check(RuleStore.custom(this).size() == 1024 && !RuleStore.add(this, null)
                && !RuleStore.add(this, new Rule("*", 1, "skip", 0, false))
                && writes == before, "最大条数只读不追加");
        rejected(batch.append(',').append(row.replace(":7", ":1024")).append(']').toString());
        RuleStore.clear(this);
        check(RuleStore.add(this, new Rule("reader.app", 0, "^Skip\\s*\\d$", 0, false))
                && RuleStore.custom(this).get(0).pattern().matcher("Skip 3").matches(),
                "显式清除后可保存带 JSON 转义的正则");
    }

    private void defaults() {
        RuleStore.ensureDefaults(this);
        List<Rule> initial = RuleStore.custom(this);
        check(writes == 1 && initial.size() == 2, "一次写入两条默认规则与标记");
        check(initial.get(0).pkg.equals("com.baidu.netdisk") && initial.get(0).delayMs == 900
                && initial.get(0).value.equals("906,67"), "默认图片规则");
        check(RuleStore.specialPkgs(initial).contains(Rule.SPECIAL_PKG), "默认增强");
        RuleStore.ensureDefaults(this);
        check(writes == 1, "重复启动不重写");
        RuleStore.remove(this, initial.get(0).id);
        RuleStore.ensureDefaults(this);
        check(RuleStore.custom(this).size() == 1, "单条删除不恢复");
        RuleStore.clear(this);
        RuleStore.ensureDefaults(this);
        check(RuleStore.custom(this).isEmpty() && RuleStore.all(this).size() == RuleStore.builtin().size(),
                "清空不恢复且内置保留");
        saved.clear();
        RuleStore.add(this, new Rule("com.baidu.netdisk", Rule.TYPE_IMG_AD_XY, "911,50", 1200, false));
        RuleStore.ensureDefaults(this);
        List<Rule> migrated = RuleStore.custom(this);
        check(migrated.size() == 2 && migrated.get(0).value.equals("911,50")
                && migrated.get(0).delayMs == 1200, "已有图片规则保留");
        saved.clear();
        saved.put(Prefs.K_DEFAULT_IMG_RULE, true);
        RuleStore.ensureDefaults(this);
        check(RuleStore.custom(this).size() == 1 && RuleStore.custom(this).get(0).type == Rule.TYPE_SPECIAL_PKG,
                "只补尚未初始化的增强");
        StringBuilder batch = new StringBuilder("[");
        for (int i = 0; i < 1000; i++) {
            if (i > 0) batch.append(',');
            batch.append("{\"id\":").append(i).append(",\"pkg\":\"same.app\",\"type\":1,\"value\":\"skip\"}");
        }
        saved.put(Prefs.K_RULES, batch.append(']').toString());
        check(RuleStore.custom(this).size() == 1000 && RuleStore.remove(this, 42)
                && RuleStore.custom(this).size() == 999, "同包多规则往返");
        String legacy = "{\"value\":\"skip\",\"type\":1,\"id\":-7,\"pkg\":\"*\"}";
        saved.put(Prefs.K_RULES, "[" + legacy + "]");
        Rule old = RuleStore.custom(this).get(0);
        check(old.delayMs == 0 && old.id == -7, "旧规则字段乱序、负 ID 和缺省延迟");
        for (String bad : new String[]{"", "[", "[{}]", "[null]", batch.substring(0, batch.length() - 1), "[]x", "[[[]]]",
                "[" + legacy + "," + legacy + "]",
                "[" + legacy.replace("}", ",\"delay\":-1}") + "]",
                "[" + legacy.replace("}", ",\"delay\":10001}") + "]",
                "[{\"id\":5,\"pkg\":\"*\",\"type\":0,\"value\":\"(a?){99999999}\"}]",
                "[{\"id\":5,\"pkg\":\"*\",\"type\":0,\"value\":\"(\"}]",
                "[{\"id\":5,\"pkg\":\"p\",\"type\":3,\"value\":\"1001,0\"}]",
                "[" + new String(new char[1024 * 1024]) + "]"}) {
            saved.clear();
            saved.put(Prefs.K_RULES, bad);
            int before = writes;
            RuleStore.ensureDefaults(this);
            check(!RuleStore.add(this, new Rule("*", Rule.TYPE_ID, "skip", 0, false))
                    && !RuleStore.remove(this, 1) && before == writes
                    && bad.equals(saved.get(Prefs.K_RULES)), "坏数据禁止改写");
        }
        RuleStore.clear(this);
        RuleStore.ensureDefaults(this);
        check(RuleStore.custom(this).isEmpty(), "显式清空坏数据后不恢复默认坐标");
        saved.clear();
        saved.put(Prefs.K_DEFAULT_IMG_RULE, "false");
        int before = writes;
        RuleStore.ensureDefaults(this);
        check(writes == before, "默认标记类型错误不崩溃不重写");
        saved.clear();
        saved.put(Prefs.K_DEFAULT_SPECIAL_RULE, true);
        RuleStore.ensureDefaults(this);
        check(RuleStore.custom(this).size() == 1 && RuleStore.specialPkgs(RuleStore.all(this)).isEmpty(),
                "只补尚未初始化的图片规则");
    }
}
