package com.qingping.clean;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/** 开机 / 快速启动 / 应用更新后拉起守护服务。BOOT_COMPLETED 属于允许启动前台服务的豁免场景。 */
public class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "QingPing";
    public static final String ACTION_RESTART = "com.qingping.clean.ACTION_RESTART";

    @Override
    public void onReceive(Context context, Intent intent) {
        startGuard(context);
    }

    public static void startGuard(Context c) {
        Context app = c.getApplicationContext();
        try {
            Intent i = new Intent(app, KeepAliveService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Throwable t) {
            Log.e(TAG, "start guard service failed: " + t);
        }
        // 系统会根据用户已保存的无障碍设置自动重新绑定服务；若被 ROM 关掉，
        // 只能提醒用户手动重开 —— 写入 Settings.Secure 需要 WRITE_SECURE_SETTINGS，
        // 该权限仅能通过 adb / root / Shizuku 授予普通应用。
        if (!AccessibilityUtil.isEnabled(app)) {
            Notify.warnDisabled(app);
        }
    }
}
