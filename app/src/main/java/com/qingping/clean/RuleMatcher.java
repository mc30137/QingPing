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

    static boolean strong(CharSequence s) {
        return s != null && s.length() <= 14 && STRONG.matcher(s).matches();
    }

    private static boolean textMatches(Rule rule, CharSequence s) {
        if (s == null || s.length() > 16) return false;
        Pattern pattern = rule.pattern();
        return pattern != null && pattern.matcher(s).find();
    }

    private static final Pattern CAMEL = Pattern.compile("([a-z0-9])([A-Z])");

    static String words(String part) {
        if (part.length() > 4096) return "";
        for (int i = 0; i < part.length(); i++) {
            if (Character.isUpperCase(part.charAt(i))) {
                part = CAMEL.matcher(part).replaceAll("$1_$2").toLowerCase(Locale.ROOT);
                break;
            }
        }
        return "_" + part + "_";
    }

    static boolean matches(List<Rule> rules, String pkg, float top,
                           CharSequence text, CharSequence desc, String id) {
        return earliestDelay(rules, pkg, top, text, desc, id) != Long.MAX_VALUE;
    }

    // 多条规则独立生效，延迟规则不会阻塞已经可用的内置规则。
    static long earliestDelay(List<Rule> rules, String pkg, float top,
                              CharSequence text, CharSequence desc, String id) {
        String part = idPart(id);
        String w = part.isEmpty() ? "" : words(part);
        if (top > 0.3f && !strong(text) && !strong(desc) && !w.contains("_skip_")
                && !w.contains("_close_ad_") && !w.contains("_ad_close_") && !w.contains("_count_down_")) {
            return Long.MAX_VALUE;
        }
        return ruleDelay(rules, pkg, text, desc, part, w);
    }

    static long ruleDelay(List<Rule> rules, String pkg, CharSequence text, CharSequence desc, String id) {
        String part = idPart(id);
        return ruleDelay(rules, pkg, text, desc, part, part.isEmpty() ? "" : words(part));
    }

    private static String idPart(String id) {
        return id == null || id.length() > 4096 ? "" : id.substring(id.indexOf('/') + 1);
    }

    private static long ruleDelay(List<Rule> rules, String pkg, CharSequence text, CharSequence desc,
                                  String part, String w) {
        long delay = Long.MAX_VALUE;
        String lower = null;
        for (Rule rule : rules) {
            if (!rule.matchesPkg(pkg) || rule.value.isEmpty()) {
                continue;
            }
            boolean hit = rule.type == Rule.TYPE_TEXT
                    && (textMatches(rule, text) || textMatches(rule, desc));
            if (rule.type == Rule.TYPE_ID && !part.isEmpty()) {
                if (!rule.builtin && lower == null) lower = part.toLowerCase(Locale.ROOT);
                hit = rule.builtin ? w.contains("_" + rule.value + "_")
                        : lower.contains(rule.value.toLowerCase(Locale.ROOT));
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
