package com.qingping.clean;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.JsonReader;
import android.util.JsonToken;

import java.io.IOException;
import java.io.StringReader;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 规则存取：内置规则随版本更新，自定义规则由用户维护。 */
public final class RuleStore {
    private RuleStore() {
    }

    /**
     * 通用规则。只用「跳过」这类高辨识度文字与常见 id 命名片段，
     * 刻意不写死某个 App 的精确控件 ID —— 那些 ID 会随版本变化，写死反而误导。
     */
    public static List<Rule> builtin() {
        List<Rule> list = new ArrayList<>();
        // 完全匹配：跳过按钮文字，覆盖「跳过」「Skip 3」「4S | 跳过」「跳过 (5s)」「5s • 跳过」等常见倒计时形态。
        // 用完全匹配与前后边界限定，防止搜索建议里的「跳过开屏广告」、正文标题中的英文单词被误点。
        list.add(new Rule(Rule.ANY, Rule.TYPE_TEXT,
                RuleMatcher.SKIP_REGEX, 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "skip", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "close_ad", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "ad_close", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "count_down", 0, true));
        return list;
    }

    /** 规则和各自的一次性标记同批提交。已删除的默认规则不能随下次启动恢复。 */
    static synchronized void ensureDefaults(Context c) {
        if (c == null) return;
        boolean image, special;
        try {
            // 读改写不能使用宽容的 Prefs 默认值，否则错型标记会恢复用户删掉的规则。
            SharedPreferences saved = Prefs.sp(c);
            image = !saved.getBoolean(Prefs.K_DEFAULT_IMG_RULE, false);
            special = !saved.getBoolean(Prefs.K_DEFAULT_SPECIAL_RULE, false);
        } catch (ClassCastException badMarker) {
            return;
        }
        if (!image && !special) return;
        List<Rule> list = read(c);
        if (list == null) return;
        SharedPreferences.Editor editor = Prefs.sp(c).edit();
        if (addDefaults(list, image, special)) {
            String encoded = encode(list);
            if (encoded == null) return;
            editor.putString(Prefs.K_RULES, encoded);
        }
        editor.putBoolean(Prefs.K_DEFAULT_IMG_RULE, true)
                .putBoolean(Prefs.K_DEFAULT_SPECIAL_RULE, true).apply();
    }

    private static boolean addDefaults(List<Rule> rules, boolean image, boolean special) {
        for (Rule r : rules) {
            if (r.type == Rule.TYPE_IMG_AD_XY && "com.baidu.netdisk".equals(r.pkg)) image = false;
            if (r.type == Rule.TYPE_SPECIAL_PKG && Rule.SPECIAL_PKG.equals(r.pkg)) special = false;
        }
        if (image) {
            // 千分比，延迟 900ms 避开启动白屏。
            rules.add(new Rule("com.baidu.netdisk", Rule.TYPE_IMG_AD_XY, "906,67", 900, false));
        }
        if (special) {
            rules.add(new Rule(Rule.SPECIAL_PKG, Rule.TYPE_SPECIAL_PKG, "special", 0, false));
        }
        return image || special;
    }

    /** 当前启用「专属增强」的包名集合；只对白名单内的应用放宽规则。 */
    public static Set<String> specialPkgs(List<Rule> rules) {
        Set<String> out = new HashSet<>();
        if (rules == null) return out;
        for (Rule r : rules) {
            if (r != null && r.type == Rule.TYPE_SPECIAL_PKG && RuleInput.validStored(r)) {
                out.add(r.pkg);
            }
        }
        return out;
    }

    public static List<Rule> custom(Context c) {
        List<Rule> rules = read(c);
        return rules == null ? new ArrayList<>() : rules;
    }

    // 缺键才是新装。读取失败时服务仅用内置规则，所有读改写操作必须中止。
    private static final int MAX_RULES = 1024;
    private static final int MAX_JSON = 1024 * 1024;

    private static List<Rule> read(Context c) {
        try {
            String raw = Prefs.sp(c).getString(Prefs.K_RULES, "[]");
            if (!validEncoding(raw)) return null;
            List<Rule> rules = new ArrayList<>();
            Set<Long> ids = new HashSet<>();
            try (JsonReader in = new JsonReader(new StringReader(raw))) {
                in.beginArray();
                while (in.hasNext()) {
                    if (rules.size() >= MAX_RULES) return null;
                    Rule rule = readRule(in);
                    if (rule == null || !ids.add(rule.id)) return null;
                    rules.add(rule);
                }
                in.endArray();
                return in.peek() == JsonToken.END_DOCUMENT ? rules : null;
            }
        } catch (IOException | RuntimeException badData) {
            return null;
        }
    }

    // 部分平台 JsonReader 会把未知反斜杠转义直接解成普通字符，改变正则含义。
    // 提前限制单个字符串的解码长度，避免为损坏字段分配整个 JSON 大小的缓冲。
    static boolean validEncoding(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > MAX_JSON) return false;
        boolean quoted = false;
        int length = 0;
        for (int i = 0; i < raw.length(); i++) {
            char ch = raw.charAt(i);
            if (ch == '"') {
                quoted = !quoted;
                length = 0;
            } else if (quoted) {
                if (ch < 0x20 || ++length > 4096) return false;
                if (ch != '\\') continue;
                if (++i == raw.length()) return false;
                char escaped = raw.charAt(i);
                if (escaped == 'u') {
                    for (int j = 0; j < 4; j++) {
                        if (++i == raw.length() || "0123456789abcdefABCDEF".indexOf(raw.charAt(i)) < 0) {
                            return false;
                        }
                    }
                } else if ("\"\\/bfnrt".indexOf(escaped) < 0) return false;
            }
        }
        return !quoted;
    }

    private static Rule readRule(JsonReader in) throws IOException {
        in.beginObject();
        Set<String> keys = new HashSet<>();
        String pkg = null, value = null;
        int type = -1;
        long id = 0, delay = 0;
        while (in.hasNext()) {
            String key = in.nextName();
            if (!keys.add(key)) return null;
            if (key.equals("pkg") || key.equals("value")) {
                if (in.peek() != JsonToken.STRING) return null;
                if (key.equals("pkg")) pkg = in.nextString();
                else value = in.nextString();
            } else {
                if (in.peek() != JsonToken.NUMBER) return null;
                String number = in.nextString();
                int first = number.startsWith("-") ? 1 : 0;
                if (number.length() > 20 || number.length() > first + 1 && number.charAt(first) == '0') {
                    return null;
                }
                switch (key) {
                    case "id": id = Long.parseLong(number); break;
                    case "type": type = Integer.parseInt(number); break;
                    case "delay": delay = Long.parseLong(number); break;
                    default: return null;
                }
            }
        }
        in.endObject();
        if (!keys.contains("id")) return null;
        Rule rule = new Rule(id, pkg, type, value, delay, false);
        return RuleInput.validStored(rule) ? rule : null;
    }

    public static List<Rule> all(Context c) {
        List<Rule> list = builtin();
        list.addAll(custom(c));
        return list;
    }

    public static synchronized boolean add(Context c, Rule r) {
        if (r == null) return false;
        List<Rule> list = read(c);
        if (list == null || list.size() >= MAX_RULES) return false;
        long id = System.currentTimeMillis();
        Set<Long> used = new HashSet<>();
        for (Rule existing : list) used.add(existing.id);
        while (used.contains(id)) id++;
        list.add(new Rule(id, r.pkg, r.type, r.value, r.delayMs, false));
        String encoded = encode(list);
        if (encoded == null) return false;
        Prefs.setStr(c, Prefs.K_RULES, encoded);
        return true;
    }

    public static synchronized boolean remove(Context c, long id) {
        List<Rule> list = read(c);
        if (list == null) return false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id == id) {
                list.remove(i);
            }
        }
        String encoded = encode(list);
        if (encoded == null) return false;
        Prefs.setStr(c, Prefs.K_RULES, encoded);
        return true;
    }

    public static synchronized void clear(Context c) {
        // 坏数据会阻止首次初始化。用户确认清空后也不能在下次启动重新添加默认坐标。
        Prefs.sp(c).edit().putString(Prefs.K_RULES, "[]")
                .putBoolean(Prefs.K_DEFAULT_IMG_RULE, true)
                .putBoolean(Prefs.K_DEFAULT_SPECIAL_RULE, true).apply();
    }

    private static String encode(List<Rule> list) {
        if (list.size() > MAX_RULES) return null;
        JSONArray arr = new JSONArray();
        try {
            Set<Long> ids = new HashSet<>();
            for (Rule r : list) {
                if (!RuleInput.validStored(r) || !ids.add(r.id)) return null;
                arr.put(toJson(r));
            }
            String result = arr.toString();
            return result != null && result.length() <= MAX_JSON ? result : null;
        } catch (JSONException failure) {
            return null;
        }
    }

    private static JSONObject toJson(Rule r) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", r.id);
        o.put("pkg", r.pkg);
        o.put("type", r.type);
        o.put("value", r.value);
        o.put("delay", r.delayMs);
        return o;
    }
}
