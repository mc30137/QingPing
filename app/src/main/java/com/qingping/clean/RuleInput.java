package com.qingping.clean;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 新规则的表单校验。已保存的旧规则仍由 RuleStore 兼容读取。 */
final class RuleInput {
    enum Error { FORMAT, TYPE, SPECIAL, SCOPE, EMPTY, XY, PERCENT, REGEX, DELAY }

    final Rule rule;
    final Error error;
    final String detail;

    private RuleInput(Rule rule, Error error, String detail) {
        this.rule = rule;
        this.error = error;
        this.detail = detail;
    }

    private static RuleInput invalid(Error error) {
        return new RuleInput(null, error, null);
    }

    static boolean singleLine(String s, int limit) {
        if (s == null || s.length() > limit) return false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isISOControl(c) || c == 0xfeff || c == 0xfffd || c == 0x2028 || c == 0x2029
                    || Character.isLowSurrogate(c)) return false;
            if (Character.isHighSurrogate(c)
                    && (++i == s.length() || !Character.isLowSurrogate(s.charAt(i)))) return false;
        }
        return true;
    }

    // 即使待匹配文字只有 16 字符，空匹配的大次数重复和歧义分组仍可能耗尽主线程。
    // 在 Pattern.compile 之前限制结构。语法正确性仍由平台检查。
    static boolean boundedRegex(String value) {
        if (!singleLine(value, 4096) || value.isEmpty()) return false;
        int[] start = new int[32];
        int depth = 0, choices = 0, cost = 0, groups = 0, classes = 0;
        boolean complexGroup = false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean repeatGroup = complexGroup;
            complexGroup = false;
            if (c == '\\') {
                if (value.startsWith("\\Q", i)) {
                    int end = value.indexOf("\\E", i + 2);
                    if (end == -1) break;
                    // 空引用编译后消失，不能借此把量词与前面的复杂组隔开。
                    if (end == i + 2) complexGroup = repeatGroup;
                    i = end + 1;
                } else {
                    if (value.startsWith("\\c", i)) return false;
                    i++;
                }
            } else if (c == '[') {
                if (++classes > 32) return false;
                if (i + 1 < value.length() && value.charAt(i + 1) == '^') i++;
                if (i + 1 < value.length() && value.charAt(i + 1) == ']') i++;
            } else if (classes > 0) {
                if (c == ']') classes--;
            } else if (c == '(') {
                if (depth == start.length || ++groups > 128) return false;
                start[depth++] = choices;
                if (i + 1 < value.length() && value.charAt(i + 1) == '?') {
                    i++;
                    // 注释模式会忽略量词前的空格，不能按相邻字符判断重复。
                    for (int j = i + 1; j < value.length() && Character.isLetter(value.charAt(j)); j++) {
                        if (value.charAt(j) == 'x') return false;
                    }
                }
            } else if (c == ')') {
                if (depth == 0) return false;
                complexGroup = choices != start[--depth];
            } else if (c == '|') {
                choices++;
                if (depth > 0) cost++;
            } else if (c == '?') {
                choices++;
                cost++;
            } else if (c == '*' || c == '+' || c == '{') {
                if (repeatGroup) return false;
                if (c == '{') {
                    int n = 0;
                    while (i + 1 < value.length()) {
                        char digit = value.charAt(i + 1);
                        if (digit == ',') n = 0;
                        else if (digit >= '0' && digit <= '9') n = 10 * n + digit - '0';
                        else break;
                        if (n > 256) return false;
                        i++;
                    }
                }
                choices++;
                cost += 3;
            }
            if (cost > 12 || choices > 128) return false;
        }
        return depth == 0 && classes == 0;
    }

    static boolean validStored(Rule rule) {
        if (rule == null || rule.type < Rule.TYPE_TEXT || rule.type > Rule.TYPE_SPECIAL_PKG
                || !singleLine(rule.pkg, 255) || rule.pkg.trim().isEmpty()
                || !Rule.validScope(rule.type, rule.pkg)
                || !singleLine(rule.value, 4096) || rule.value.trim().isEmpty()
                || rule.delayMs < 0 || rule.delayMs > 10000) return false;
        if (Rule.isCoordinate(rule.type)) {
            int[] xy = Rule.parseXy(rule.value);
            return xy != null && (rule.type != Rule.TYPE_IMG_AD_XY || (xy[0] <= 1000 && xy[1] <= 1000));
        }
        return rule.type != Rule.TYPE_TEXT || rule.pattern() != null;
    }

    static RuleInput parse(int type, String pkg, String value, String delayText) {
        if (type < Rule.TYPE_TEXT || type > Rule.TYPE_SPECIAL_PKG) return invalid(Error.TYPE);
        if (!singleLine(pkg, 255) || !singleLine(value, 4096) || !singleLine(delayText, 32)) {
            return invalid(Error.FORMAT);
        }
        pkg = pkg.trim();
        if (pkg.isEmpty()) pkg = Rule.ANY;
        if (!Rule.validScope(type, pkg)) {
            if (type == Rule.TYPE_SPECIAL_PKG) return invalid(Error.SPECIAL);
            return invalid(Rule.isCoordinate(type) ? Error.SCOPE : Error.FORMAT);
        }
        value = value.trim();
        if (value.isEmpty()) {
            if (type != Rule.TYPE_SPECIAL_PKG) return invalid(Error.EMPTY);
            value = "special";
        }
        if (Rule.isCoordinate(type)) {
            int[] xy = Rule.parseXy(value);
            if (xy == null) return invalid(Error.XY);
            if (type == Rule.TYPE_IMG_AD_XY && (xy[0] > 1000 || xy[1] > 1000)) {
                return invalid(Error.PERCENT);
            }
        }
        if (type == Rule.TYPE_TEXT) {
            if (!boundedRegex(value)) return new RuleInput(null, Error.REGEX, "正则分组或重复过于复杂");
            try {
                Pattern.compile(value, Pattern.CASE_INSENSITIVE);
            } catch (PatternSyntaxException e) {
                return new RuleInput(null, Error.REGEX, e.getDescription());
            } catch (IllegalArgumentException | StackOverflowError e) {
                return new RuleInput(null, Error.REGEX, "正则无法编译");
            }
        }
        delayText = delayText.trim();
        long delay;
        try {
            delay = delayText.isEmpty() ? 0 : Long.parseLong(delayText);
        } catch (NumberFormatException e) {
            return invalid(Error.DELAY);
        }
        if (delay < 0 || delay > 10000) return invalid(Error.DELAY);
        return new RuleInput(new Rule(pkg, type, value, delay, false), null, null);
    }
}
