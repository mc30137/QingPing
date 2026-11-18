package com.qingping.clean;

import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.graphics.drawable.Drawable;

import java.util.HashMap;
import java.util.Map;

/** 把包名显示成应用名与图标。Android 11+ 依赖 Manifest 里的 &lt;queries&gt; 声明。 */
public final class AppLabel {
    private static final Map<String, String> CACHE = new HashMap<>();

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

    public static Drawable icon(Context c, String pkg) {
        try {
            return c.getPackageManager().getApplicationIcon(pkg);
        } catch (Exception e) {
            return c.getDrawable(android.R.drawable.sym_def_app_icon);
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
