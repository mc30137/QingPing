package com.qingping.clean;

import android.content.Context;
import android.content.SharedPreferences;

/** 所有开关都存本机 SharedPreferences，不含任何云端同步。 */
public final class Prefs {
    public static final String K_SKIP = "skip_enabled";
    public static final String K_JUMP = "jump_enabled";
    public static final String K_STRICT = "strict_mode";
    public static final String K_SHAKE = "shake_guard";
    public static final String K_HINT = "show_hint";
    public static final String K_TEST_MODE = "test_mode";
    public static final String K_GUARD = "guard_enabled";
    public static final String K_RULES = "custom_rules_json";
    public static final String K_DEFAULT_IMG_RULE = "default_img_rule_added";
    public static final String K_DEFAULT_SPECIAL_RULE = "default_special_rule_added";

    private static final String FILE = "qingping_prefs";

    private Prefs() {
    }

    static SharedPreferences sp(Context c) {
        Context app = c.getApplicationContext();
        return (app == null ? c : app).getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static boolean bool(Context c, String key, boolean def) {
        if (c == null || key == null) return def;
        try {
            return sp(c).getBoolean(key, def);
        } catch (ClassCastException badValue) {
            return def;
        }
    }

    public static void setBool(Context c, String key, boolean value) {
        sp(c).edit().putBoolean(key, value).apply();
    }

    public static int intValue(Context c, String key, int def) {
        if (c == null || key == null) return def;
        try {
            return sp(c).getInt(key, def);
        } catch (ClassCastException badValue) {
            return def;
        }
    }

    public static void setInt(Context c, String key, int value) {
        sp(c).edit().putInt(key, value).apply();
    }

    public static String str(Context c, String key, String def) {
        if (c == null || key == null) return def;
        try {
            String value = sp(c).getString(key, def);
            return value == null ? def : value;
        } catch (ClassCastException badValue) {
            return def;
        }
    }

    public static void setStr(Context c, String key, String value) {
        sp(c).edit().putString(key, value).apply();
    }
}
