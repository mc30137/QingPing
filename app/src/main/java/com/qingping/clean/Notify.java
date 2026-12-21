package com.qingping.clean;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;

public final class Notify {
    public static final int ID_GUARD = 1001;
    public static final int ID_ALERT = 1002;
    private static final String CH_GUARD = "qingping_guard";
    private static final String CH_ALERT = "qingping_alert";

    private Notify() {
    }

    public static void ensureChannels(Context c) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm == null) {
                return;
            }
            NotificationChannel guard = new NotificationChannel(CH_GUARD, "守护状态",
                    NotificationManager.IMPORTANCE_LOW);
            guard.setDescription("常驻通知，用于维持拦截服务运行");
            guard.setShowBadge(false);
            nm.createNotificationChannel(guard);

            NotificationChannel alert = new NotificationChannel(CH_ALERT, "服务异常提醒",
                    NotificationManager.IMPORTANCE_HIGH);
            alert.setDescription("无障碍服务被系统关闭时提醒重新开启");
            nm.createNotificationChannel(alert);
        } catch (Throwable ignored) {
        }
    }

    private static PendingIntent contentIntent(Context c) {
        Intent i = new Intent(c, MainActivity.class);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getActivity(c, 1, i, flags);
    }

    // 首次进入前台不能等 SQLite 建库或升级，tick 随后异步补齐累计值。
    static Notification guard(Context c, StatsDb.Summary summary) {
        ensureChannels(c);
        String content = summary == null ? c.getString(R.string.guard_starting)
                : c.getString(R.string.guard_summary, summary.skips, summary.jumps);
        Notification.Builder b = new Notification.Builder(c, CH_GUARD);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("清屏正在守护")
                .setContentText(content)
                .setContentIntent(contentIntent(c))
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE);
        return b.build();
    }

    static void refreshGuard(Context c, StatsDb.Summary summary) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(ID_GUARD, guard(c, summary));
            }
        } catch (Throwable ignored) {
            // 用户拒绝通知权限时不显示，但服务仍然运行
        }
    }

    public static void warnDisabled(Context c) {
        ensureChannels(c);
        Notification.Builder b = new Notification.Builder(c, CH_ALERT);
        b.setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("清屏需要重新开启")
                .setContentText("无障碍服务已被系统关闭，点此前往设置")
                .setContentIntent(contentIntent(c))
                .setAutoCancel(true)
                .setOnlyAlertOnce(true);
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.notify(ID_ALERT, b.build());
            }
        } catch (Throwable ignored) {
        }
    }

    public static void cancelAlert(Context c) {
        try {
            NotificationManager nm = c.getSystemService(NotificationManager.class);
            if (nm != null) {
                nm.cancel(ID_ALERT);
            }
        } catch (Throwable ignored) {
        }
    }
}
