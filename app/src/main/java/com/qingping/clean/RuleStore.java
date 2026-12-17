package com.qingping.clean;

import android.content.Context;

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
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "splash_skip", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "tt_splash_skip", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "ad_skip", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "btn_skip", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "iv_close_ad", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "close_ad", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "ad_close", 0, true));
        list.add(new Rule(Rule.ANY, Rule.TYPE_ID, "count_down", 0, true));
        return list;
    }

    /**
     * 首次运行写入一条「白名单式」默认规则，只针对百度网盘的自绘圆环跳过按钮。
     * 写成自定义规则而不是内置规则，是为了让用户在「管理拦截规则」里能看见、能删除；
     * 标记位保证只写一次，删掉后不会自己长回来。
     */
    public static void ensureDefaultImageAdRule(Context c) {
        if (Prefs.bool(c, Prefs.K_DEFAULT_IMG_RULE, false)) {
            return;
        }
        List<Rule> list = custom(c);
        boolean exists = false;
        for (Rule r : list) {
            if (r.type == Rule.TYPE_IMG_AD_XY && "com.baidu.netdisk".equals(r.pkg)) {
                exists = true;
                break;
            }
        }
        if (!exists) {
            // 906,67 为千分比，对应右上角跳过圆环的常见位置；900ms 等广告素材渲染完，
            // 避免把「启动白屏」误判成纯图片广告而浪费唯一一次点击
            list.add(new Rule("com.baidu.netdisk", Rule.TYPE_IMG_AD_XY, "906,67", 900, false));
            save(c, list);
        }
        Prefs.setBool(c, Prefs.K_DEFAULT_IMG_RULE, true);
    }

    /** 运动世界校园：广告形态多变，默认给它一条可删除的「应用专属增强」白名单规则。 */
    public static final String SPECIAL_PKG_DEFAULT =
            Rule.SPECIAL_PKG;

    public static void ensureDefaultSpecialRule(Context c) {
        if (Prefs.bool(c, Prefs.K_DEFAULT_SPECIAL_RULE, false)) {
            return;
        }
        List<Rule> list = custom(c);
        boolean exists = false;
        for (Rule r : list) {
            if (r.type == Rule.TYPE_SPECIAL_PKG && SPECIAL_PKG_DEFAULT.equals(r.pkg)) {
                exists = true;
                break;
            }
        }
        if (!exists) {
            list.add(new Rule(SPECIAL_PKG_DEFAULT, Rule.TYPE_SPECIAL_PKG,
                    "special", 0, false));
            save(c, list);
        }
        Prefs.setBool(c, Prefs.K_DEFAULT_SPECIAL_RULE, true);
    }

    /** 当前启用「专属增强」的包名集合；只对白名单内的应用放宽规则。 */
    public static Set<String> specialPkgs(List<Rule> rules) {
        Set<String> out = new HashSet<>();
        for (Rule r : rules) {
            if (r.type == Rule.TYPE_SPECIAL_PKG && Rule.validScope(r.type, r.pkg)) {
                out.add(r.pkg);
            }
        }
        return out;
    }

    public static List<Rule> custom(Context c) {
        List<Rule> out = new ArrayList<>();
        String raw = Prefs.str(c, Prefs.K_RULES, "");
        if (raw == null || raw.isEmpty()) {
            return out;
        }
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null) {
                    out.add(fromJson(o));
                }
            }
        } catch (Exception ignored) {
            // 坏数据不阻塞服务，按空规则处理
        }
        return out;
    }

    public static List<Rule> all(Context c) {
        List<Rule> list = builtin();
        list.addAll(custom(c));
        return list;
    }

    public static void add(Context c, Rule r) {
        List<Rule> list = custom(c);
        r.id = System.currentTimeMillis();
        r.builtin = false;
        list.add(r);
        save(c, list);
    }

    public static void remove(Context c, long id) {
        List<Rule> list = custom(c);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (list.get(i).id == id) {
                list.remove(i);
            }
        }
        save(c, list);
    }

    public static void clear(Context c) {
        Prefs.setStr(c, Prefs.K_RULES, "[]");
    }

    private static void save(Context c, List<Rule> list) {
        JSONArray arr = new JSONArray();
        for (Rule r : list) {
            try {
                arr.put(toJson(r));
            } catch (Exception ignored) {
            }
        }
        Prefs.setStr(c, Prefs.K_RULES, arr.toString());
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

    private static Rule fromJson(JSONObject o) {
        Rule r = new Rule();
        r.id = o.optLong("id", System.nanoTime());
        r.pkg = o.optString("pkg", Rule.ANY);
        r.type = o.optInt("type", Rule.TYPE_TEXT);
        r.value = o.optString("value", "");
        r.delayMs = o.optLong("delay", 0);
        r.builtin = false;
        return r;
    }
}
