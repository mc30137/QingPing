package com.qingping.clean;

import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/** 只判断一个可见小控件，位置按屏幕高度归一化。 */
final class RuleMatcher {
    // RuleStore 最多加载 1024 条自定义规则和 5 条内置规则。
    static final int MAX_RULES = 1024 + 5;
    private static final String SECONDS = "\\d{1,2}(?:\\s*s|秒)?";
    private static final String TIMER = "(?:" + SECONDS + "|\\(" + SECONDS + "\\))";
    private static final String SEP = "[\\s|•·/-]*";
    static final String SKIP_REGEX = "^(?:(?:跳过|跳过广告|点击跳过|关闭广告|关闭该广告|skip|skip\\s*ad)"
            + SEP + "(?:" + TIMER + ")?|" + TIMER + SEP + "(?:跳过|skip))$";
    private static final Pattern STRONG = Pattern.compile(SKIP_REGEX, Pattern.CASE_INSENSITIVE);
    private static final Pattern SENSITIVE = Pattern.compile(
            "密\\s*码|支\\s*付|付款|收银|登\\s*[录陆]|授权|验证|确认|确定|password|passcode|pay|cashier|"
                    + "(?:log|sign)in(?![a-z])|(?<![a-z])(?:log|sign)[\\s_-]+in(?![a-z])|"
                    + "confirm|auth(?!or)|authori[sz]|verify|credential",
            Pattern.CASE_INSENSITIVE);

    // 先限制长度再取不可变快照。损坏的 CharSequence 不能靠另一个字段或 ID 放行。
    static String label(CharSequence s) {
        if (s == null) return null;
        try {
            int length = s.length();
            if (length < 0 || length > 64) return null;
            String value = s.toString();
            if (value == null || value.length() != length) return null;
            for (int i = 0; i < length; i++) {
                char c = value.charAt(i);
                if (Character.getType(c) == Character.FORMAT || Character.isLowSurrogate(c)) return null;
                if (Character.isHighSurrogate(c)
                        && (++i == length || !Character.isLowSurrogate(value.charAt(i)))) return null;
            }
            return value;
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    private static boolean unsafeLabel(String value) {
        return value != null && SENSITIVE.matcher(value).find();
    }

    static boolean unsafeId(String part) {
        return part != null && part.length() <= 4096 && SENSITIVE.matcher(idTokens(part)).find();
    }

    // 同一份读数用于判定、生成复查条件和计算校园点击位置。
    static final class Labels {
        final String text, desc, id;
        final boolean unsafe;

        Labels(CharSequence rawText, CharSequence rawDesc, String id) {
            this.id = id;
            text = label(rawText);
            desc = label(rawDesc);
            unsafe = rawText != null && text == null || rawDesc != null && desc == null
                    || unsafeLabel(text) || unsafeLabel(desc) || unsafeId(idPart(id));
        }
    }

    static boolean applicable(Rule rule, String pkg) {
        return rule != null && (Rule.ANY.equals(rule.pkg) || BlockEngine.validPackage(rule.pkg))
                && rule.value != null && !rule.value.isEmpty() && rule.value.length() <= 4096
                && rule.delayMs >= 0 && rule.delayMs <= 10000 && rule.matchesPkg(pkg);
    }

    static boolean strong(CharSequence s) {
        String value = label(s);
        return value != null && value.length() <= 14 && STRONG.matcher(value).matches();
    }

    private static boolean textMatches(Rule rule, String s) {
        if (s == null || s.length() > 16) return false;
        if (rule.builtin && SKIP_REGEX.equals(rule.value)) return STRONG.matcher(s).matches();
        if (rule.builtin && !RuleInput.boundedRegex(rule.value)) return false;
        try {
            Pattern pattern = rule.pattern();
            return pattern != null && pattern.matcher(s).find();
        } catch (StackOverflowError tooComplex) {
            return false;
        }
    }

    private static final Pattern ACRONYM = Pattern.compile("([A-Z]+)([A-Z][a-z])");
    private static final Pattern CAMEL = Pattern.compile("([a-z0-9])([A-Z])");

    static String idTokens(String part) {
        if (part == null || part.length() > 4096) return "";
        for (int i = 0; i < part.length(); i++) {
            if (Character.isUpperCase(part.charAt(i))) {
                part = ACRONYM.matcher(part).replaceAll("$1_$2");
                part = CAMEL.matcher(part).replaceAll("$1_$2").toLowerCase(Locale.ROOT);
                break;
            }
        }
        return "_" + part + "_";
    }

    static String words(String part) {
        if (part == null || part.length() > 4096) return "";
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
        return earliestDelay(rules, pkg, top, new Labels(text, desc, id));
    }

    static long earliestDelay(List<Rule> rules, String pkg, float top, Labels labels) {
        if (!(top >= 0 && top <= 1)) return Long.MAX_VALUE;
        return ruleDelay(rules, pkg, labels, top > 0.3f);
    }

    static long ruleDelay(List<Rule> rules, String pkg, CharSequence text, CharSequence desc, String id) {
        return ruleDelay(rules, pkg, new Labels(text, desc, id), false);
    }

    private static String idPart(String id) {
        return id == null || id.length() > 4096 ? "" : id.substring(id.indexOf('/') + 1);
    }

    static long ruleDelay(List<Rule> rules, String pkg, Labels labels, boolean requireStrong) {
        if (rules == null || rules.isEmpty() || rules.size() > MAX_RULES
                || !BlockEngine.validPackage(pkg) || labels.unsafe) {
            return Long.MAX_VALUE;
        }
        String text = labels.text;
        String desc = labels.desc;
        String part = idPart(labels.id);
        String w = part.isEmpty() ? "" : words(part);
        if (requireStrong && !strong(text) && !strong(desc) && !w.contains("_skip_")
                && !w.contains("_close_ad_") && !w.contains("_ad_close_") && !w.contains("_count_down_")) {
            return Long.MAX_VALUE;
        }
        long delay = Long.MAX_VALUE;
        String lower = null;
        for (Rule rule : rules) {
            if (!applicable(rule, pkg)) {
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
