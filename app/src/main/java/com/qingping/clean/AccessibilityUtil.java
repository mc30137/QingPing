package com.qingping.clean;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.provider.Settings;
import android.text.TextUtils;

/** 只能「检查」和「跳转设置页」；普通应用无权写入 ACCESSIBILITY_ENABLED。 */
public final class AccessibilityUtil {
    private AccessibilityUtil() {
    }

    public static boolean isEnabled(Context c) {
        try {
            String raw = Settings.Secure.getString(c.getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (TextUtils.isEmpty(raw)) {
                return false;
            }
            ComponentName cn = new ComponentName(c, ClearScreenService.class);
            String full = cn.flattenToString();
            String shortForm = cn.flattenToShortString();
            for (String part : raw.split(":")) {
                if (part.equalsIgnoreCase(full) || part.equalsIgnoreCase(shortForm)) {
                    return true;
                }
            }
        } catch (Exception ignored) {
        }
        return false;
    }

    public static void openSettings(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Exception e) {
            try {
                Intent i = new Intent(Settings.ACTION_SETTINGS);
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                c.startActivity(i);
            } catch (Exception ignored) {
            }
        }
    }

    /** Android 13+ 侧载应用需要先在这里的右上角菜单点「允许受限设置」 */
    public static void openAppDetails(Context c) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + c.getPackageName()));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            c.startActivity(i);
        } catch (Exception ignored) {
        }
    }
}
