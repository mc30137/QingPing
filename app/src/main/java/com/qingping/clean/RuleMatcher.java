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

    private static final Pattern CAMEL = Pattern.compile("([a-z0-9])([A-Z])");

    private static String words(String part) {
        for (int i = 0; i < part.length(); i++) {
            if (Character.isUpperCase(part.charAt(i))) {
                part = CAMEL.matcher(part).replaceAll("$1_$2").toLowerCase(Locale.ROOT);
                break;
            }
        }
        return "_" + part + "_";
    }

    static boolean campusCloseId(String id) {
        return id != null && campusWords(words(id.substring(id.indexOf('/') + 1)));
    }

    private static boolean campusWords(String w) {
        return w.contains("_ad_close_") || w.contains("_close_ad_")
                || w.contains("_banner_close_") || w.contains("_close_banner_")
                || w.contains("_splash_close_") || w.contains("_close_splash_")
                || w.contains("_interstitial_close_") || w.contains("_ad_dismiss_")
                || (w.startsWith("_tianmu_") && w.endsWith("_close_"));
    }

    static boolean campusClose(CharSequence label) {
        if (label == null) {
            return false;
        }
        String value = label.toString().trim().toLowerCase(Locale.ROOT);
        return value.equals("关闭") || value.equals("close") || value.equals("×")
                || value.equals("✕") || value.equals("✖") || value.equals("关闭广告")
                || value.equals("关闭此广告") || value.equals("广告关闭") || value.equals("close ad");
    }

    static boolean matches(List<Rule> rules, String pkg, boolean special, float top,
                           CharSequence text, CharSequence desc, String id) {
        return earliestDelay(rules, pkg, special, top, text, desc, id) != Long.MAX_VALUE;
    }

    // 多条规则独立生效，延迟规则不会阻塞已经可用的内置规则。
    static long earliestDelay(List<Rule> rules, String pkg, boolean special, float top,
                              CharSequence text, CharSequence desc, String id) {
        String part = id == null ? "" : id.substring(id.indexOf('/') + 1);
        String w = part.isEmpty() ? "" : words(part);
        if (special && Rule.SPECIAL_PKG.equals(pkg)) {
            if (campusClose(text) || campusClose(desc) || strong(text) || strong(desc)
                    || campusWords(w)) {
                return 0;
            }
        } else if (top > 0.3f && !strong(text) && !strong(desc) && !w.contains("_skip_")
                && !w.contains("_close_ad_") && !w.contains("_ad_close_") && !w.contains("_count_down_")) {
            return Long.MAX_VALUE;
        }
        long delay = Long.MAX_VALUE;
        for (Rule rule : rules) {
            if (!rule.matchesPkg(pkg) || rule.value.isEmpty()) {
                continue;
            }
            boolean hit = rule.type == Rule.TYPE_TEXT
                    && (textMatches(rule.pattern(), text) || textMatches(rule.pattern(), desc));
            if (rule.type == Rule.TYPE_ID && !part.isEmpty()) {
                hit = rule.builtin ? w.contains("_" + rule.value + "_")
                        : part.toLowerCase(Locale.ROOT).contains(rule.value.toLowerCase(Locale.ROOT));
            }
            if (hit) {
                delay = Math.min(delay, rule.delayMs);
                if (delay == 0) {
                    break;
                }
            }
        }
        return delay;
    }
}
