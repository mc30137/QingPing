package com.qingping.clean;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 一条拦截规则。内置规则由代码提供，自定义规则由用户添加并保存在本机。 */
public final class Rule {
    public static final int TYPE_TEXT = 0;   // 控件文字 / contentDescription 正则
    public static final int TYPE_ID = 1;     // 控件 resource-id 片段（小写包含）
    public static final int TYPE_XY = 2;     // 屏幕绝对坐标点击（用户手动配置）
    public static final int TYPE_IMG_AD_XY = 3; // 千分比坐标，仅全屏极简图片广告页触发
    public static final int TYPE_SPECIAL_PKG = 4; // 应用专属增强：仅对该包名启用宽松识别与严格跳转拦截
    public static final String ANY = "*";

    public final long id;
    public final String pkg;
    public final int type;
    public final String value;
    public final long delayMs;
    public final boolean builtin;

    private transient Pattern pattern;

    public Rule(String pkg, int type, String value, long delayMs, boolean builtin) {
        this((pkg + "/" + type + "/" + value).hashCode(), pkg, type, value, delayMs, builtin);
    }

    Rule(long id, String pkg, int type, String value, long delayMs, boolean builtin) {
        this.id = id;
        this.pkg = pkg;
        this.type = type;
        this.value = value;
        this.delayMs = delayMs;
        this.builtin = builtin;
    }

    public boolean matchesPkg(String target) {
        if (type == TYPE_SPECIAL_PKG || isCoordinate(type)) {
            return validScope(type, pkg) && pkg.equals(target);
        }
        return ANY.equals(pkg) || (target != null && target.equalsIgnoreCase(pkg));
    }

    /** 存储校验与匹配共用编译结果。异常输入不参与匹配或读改写。 */
    public Pattern pattern() {
        if (type != TYPE_TEXT) {
            return null;
        }
        if (pattern == null) {
            if (!builtin && !RuleInput.boundedRegex(value)) return null;
            try {
                pattern = Pattern.compile(value, Pattern.CASE_INSENSITIVE);
            } catch (PatternSyntaxException e) {
                return null;
            }
        }
        return pattern;
    }

    static final String SPECIAL_PKG = BlockEngine.SPECIAL_PKG;

    static boolean isCoordinate(int type) {
        return type == TYPE_XY || type == TYPE_IMG_AD_XY;
    }

    static boolean validScope(int type, String pkg) {
        if (type == TYPE_SPECIAL_PKG) {
            return SPECIAL_PKG.equals(pkg);
        }
        return !isCoordinate(type) || (pkg != null && !pkg.trim().isEmpty() && !pkg.contains("*"));
    }

    static int[] parseXy(String value) {
        if (value == null) {
            return null;
        }
        String[] parts = value.split(",", -1);
        if (parts.length != 2) {
            return null;
        }
        try {
            int x = Integer.parseInt(parts[0].trim());
            int y = Integer.parseInt(parts[1].trim());
            return x >= 0 && y >= 0 ? new int[]{x, y} : null;
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
