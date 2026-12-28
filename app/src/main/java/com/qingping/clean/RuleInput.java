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

    static RuleInput parse(int type, String pkg, String value, String delayText) {
        if (type < Rule.TYPE_TEXT || type > Rule.TYPE_SPECIAL_PKG) return invalid(Error.TYPE);
        if (!singleLine(pkg, 255) || !singleLine(value, 4096) || !singleLine(delayText, 32)) {
            return invalid(Error.FORMAT);
        }
        pkg = pkg.trim();
        if (pkg.isEmpty()) pkg = Rule.ANY;
        if (!Rule.validScope(type, pkg)) {
            return invalid(type == Rule.TYPE_SPECIAL_PKG ? Error.SPECIAL : Error.SCOPE);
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
            try {
                Pattern.compile(value, Pattern.CASE_INSENSITIVE);
            } catch (PatternSyntaxException e) {
                return new RuleInput(null, Error.REGEX, e.getDescription());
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
