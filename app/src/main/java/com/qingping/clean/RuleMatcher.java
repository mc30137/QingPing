package com.qingping.clean;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 只判断一个可见小控件，位置按屏幕高度归一化。 */
final class RuleMatcher {
    private static final String TIMER = "\\(?\\d{1,2}(?:\\s*s|秒)?\\)?";
    private static final String SEP = "[\\s|•·/-]*";
    static final String SKIP_REGEX = "^(?:(?:跳过|跳过广告|点击跳过|关闭广告|关闭该广告|skip|skip\\s*ad)"
            + SEP + "(?:" + TIMER + ")?|" + TIMER + SEP + "(?:跳过|skip))$";
    private static final Pattern STRONG = Pattern.compile(SKIP_REGEX, Pattern.CASE_INSENSITIVE);

    private static boolean strong(CharSequence s) {
        return s != null && s.length() <= 14 && STRONG.matcher(s).matches();
    }

    private static boolean textMatches(Pattern pattern, CharSequence s) {
        return s != null && s.length() <= 16 && pattern.matcher(s).find();
    }

    static boolean matches(List<Rule> rules, String pkg, boolean special, float top,
                           CharSequence text, CharSequence desc, String id) {
        String part = id == null ? "" : id.substring(id.indexOf('/') + 1).toLowerCase(Locale.ROOT);
        if (special && Rule.SPECIAL_PKG.equals(pkg)) {
            String joined = ((text == null ? "" : text) + " " + (desc == null ? "" : desc))
                    .toLowerCase(Locale.ROOT);
            if (joined.length() <= 24 && (joined.contains("跳过") || joined.contains("skip")
                    || joined.contains("关闭") || joined.contains("close")
                    || joined.contains("×") || joined.contains("✕"))) {
                return true;
            }
            if (part.contains("skip") || part.contains("close")
                    || part.contains("count_down") || part.contains("splash")) {
                return true;
            }
        } else if (top > 0.3f && !strong(text) && !strong(desc) && !part.contains("skip")
                && !part.contains("close_ad") && !part.contains("ad_close") && !part.contains("count_down")) {
            return false;
        }
        for (Rule rule : rules) {
            if (!rule.matchesPkg(pkg) || rule.value.isEmpty()) {
                continue;
            }
            if (rule.type == Rule.TYPE_TEXT
                    && (textMatches(rule.pattern(), text) || textMatches(rule.pattern(), desc))) {
                return true;
            }
            if (rule.type == Rule.TYPE_ID && part.contains(rule.value.toLowerCase(Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }
}
