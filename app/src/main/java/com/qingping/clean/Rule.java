package com.qingping.clean;

import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/** 一条拦截规则。内置规则由代码提供，自定义规则由用户添加并保存在本机。 */
public class Rule {
    public static final int TYPE_TEXT = 0;   // 控件文字 / contentDescription 正则
    public static final int TYPE_ID = 1;     // 控件 resource-id 片段（小写包含）
    public static final int TYPE_XY = 2;     // 屏幕绝对坐标点击（用户手动配置）
    public static final int TYPE_IMG_AD_XY = 3; // 千分比坐标，仅全屏极简图片广告页触发
    public static final int TYPE_SPECIAL_PKG = 4; // 应用专属增强：仅对该包名启用宽松识别与严格跳转拦截
    public static final String ANY = "*";

    public long id;
    public String pkg = ANY;
    public int type = TYPE_TEXT;
    public String value = "";
    public long delayMs = 0;
    public boolean builtin = false;

    private transient Pattern pattern;

    public Rule() {
    }

    public Rule(String pkg, int type, String value, long delayMs, boolean builtin) {
        this.pkg = pkg;
        this.type = type;
        this.value = value;
        this.delayMs = delayMs;
        this.builtin = builtin;
        this.id = (pkg + "/" + type + "/" + value).hashCode();
    }

    public boolean matchesPkg(String target) {
        if (type == TYPE_SPECIAL_PKG || isCoordinate(type)) {
            return validScope(type, pkg) && pkg.equals(target);
        }
        return ANY.equals(pkg) || (target != null && target.equalsIgnoreCase(pkg));
    }

    /** 文字规则用正则；用户写了非法正则时退化为字面量，避免服务崩溃。 */
    public Pattern pattern() {
        if (type != TYPE_TEXT) {
            return null;
        }
        if (pattern == null) {
            try {
                pattern = Pattern.compile(value, Pattern.CASE_INSENSITIVE);
            } catch (PatternSyntaxException e) {
                pattern = Pattern.compile(Pattern.quote(value), Pattern.CASE_INSENSITIVE);
            }
        }
        return pattern;
    }

    public String typeName() {
        switch (type) {
            case TYPE_ID:
                return "控件 ID";
            case TYPE_XY:
                return "坐标点击";
            case TYPE_IMG_AD_XY:
                return "图片广告坐标";
            case TYPE_SPECIAL_PKG:
                return "应用专属增强";
            default:
                return "文字规则";
        }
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
