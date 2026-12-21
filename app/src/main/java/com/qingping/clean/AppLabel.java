package com.qingping.clean;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;
import android.util.LruCache;

/** 把包名显示成应用名与图标。Android 11+ 依赖 Manifest 里的 &lt;queries&gt; 声明。 */
public final class AppLabel {
    private static final LruCache<String, String> CACHE = new LruCache<>(128);

    static final class Badge {
        final String label;
        final Drawable.ConstantState icon;

        Badge(Context app, String pkg) {
            label = name(app, pkg);
            icon = iconState(app, pkg);
        }
    }

    static String cachedName(String pkg) {
        return pkg == null ? "未知应用" : CACHE.get(pkg);
    }

    private AppLabel() {
    }

    public static String name(Context c, String pkg) {
        if (pkg == null) {
            return "未知应用";
        }
        String cached = CACHE.get(pkg);
        if (cached != null) {
            return cached;
        }
        String result;
        try {
            PackageManager pm = c.getPackageManager();
            ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
            result = pm.getApplicationLabel(info).toString();
        } catch (Exception e) {
            result = shortPkg(pkg);
        }
        CACHE.put(pkg, result);
        return result;
    }

    private static Drawable.ConstantState iconState(Context c, String pkg) {
        try {
            return c.getPackageManager().getApplicationIcon(pkg).getConstantState();
        } catch (Exception e) {
            return null;
        }
    }

    public static String shortPkg(String pkg) {
        if (pkg == null) {
            return "";
        }
        int i = pkg.lastIndexOf('.');
        return i >= 0 ? pkg.substring(i + 1) : pkg;
    }
}
