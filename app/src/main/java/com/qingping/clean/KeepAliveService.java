package com.qingping.clean;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.Sensor;
import android.hardware.SensorEvent;
import android.hardware.SensorEventListener;
import android.hardware.SensorManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.util.Log;

/**
 * 守护服务：常驻通知（前台服务）+ 每分钟巡检无障碍状态 + 摇一摇传感器监听。
 * 遵循熄屏注销、亮屏按需恢复策略，确保熄屏零功耗。
 */
public class KeepAliveService extends Service implements SensorEventListener {
    private static final String TAG = "QingPing";
    private static final long TICK_MS = 60000;
    private static final float SHAKE_THRESHOLD = 14.5f;  // 加速度合值：仅真实摇晃触发（开屏微动已由会话防护期覆盖）
    private static final float ROTATE_THRESHOLD = 2.2f;  // 陀螺仪角速度 rad/s：防日常手持或抬手支付误触发

    private final Handler handler = new Handler(Looper.getMainLooper());
    private SensorManager sensorManager;
    private boolean sensorRegistered;
    private long sensorStartNanos;
    private boolean screenReceiverRegistered;
    private long lastShakeAt;
    private long lastCampusMotionAt;

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (!screenReceiverRegistered || intent == null) {
                return;
            }
            String action = intent.getAction();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                Log.d(TAG, "screen off -> unregister sensor");
                unregisterSensor();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)
                    || Intent.ACTION_USER_PRESENT.equals(action)) {
                Log.d(TAG, "screen interactive -> sync sensor");
                syncSensor();
            }
        }
    };

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            try {
                if (AccessibilityUtil.isEnabled(KeepAliveService.this)) {
                    Notify.cancelAlert(KeepAliveService.this);
                } else {
                    Notify.warnDisabled(KeepAliveService.this);
                }
                StatsRecorder.refresh(KeepAliveService.this);
                syncSensor();
            } catch (Throwable t) {
                Log.w(TAG, "tick error", t);
            }
            handler.postDelayed(this, TICK_MS);
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        sensorManager = (SensorManager) getSystemService(Context.SENSOR_SERVICE);
        registerScreenReceiver();
    }

    private void registerScreenReceiver() {
        if (screenReceiverRegistered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, filter);
            }
            screenReceiverRegistered = true;
        } catch (Throwable t) {
            Log.w(TAG, "register screenReceiver failed", t);
        }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            // Android 8+ 要求 startForegroundService 后 5 秒内调用 startForeground
            startForeground(Notify.ID_GUARD, Notify.guard(this, null));
        } catch (Throwable t) {
            // Android 12+ 后台启动前台服务被拒时优雅退出，避免崩溃
            Log.e(TAG, "startForeground failed", t);
            stopSelf();
            return START_NOT_STICKY;
        }
        handler.removeCallbacks(tick);
        handler.post(tick);
        syncSensor();
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        handler.removeCallbacks(tick);
        unregisterSensor();
        if (screenReceiverRegistered) {
            try {
                unregisterReceiver(screenReceiver);
            } catch (Throwable ignored) {
            }
            screenReceiverRegistered = false;
        }
        super.onDestroy();
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 用户划掉最近任务时尽力重启；国产 ROM 可能拦截此闹钟，不保证成功
        try {
            Intent i = new Intent(this, BootReceiver.class).setAction(BootReceiver.ACTION_RESTART);
            int flags = PendingIntent.FLAG_ONE_SHOT | PendingIntent.FLAG_IMMUTABLE;
            PendingIntent pi = PendingIntent.getBroadcast(this, 7, i, flags);
            AlarmManager am = (AlarmManager) getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.set(AlarmManager.ELAPSED_REALTIME,
                        SystemClock.elapsedRealtime() + 1500, pi);
            }
        } catch (Throwable ignored) {
        }
        super.onTaskRemoved(rootIntent);
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    private void syncSensor() {
        boolean want = Prefs.bool(this, Prefs.K_SHAKE, true);
        PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
        boolean screenOn = pm == null || pm.isInteractive();
        if (want && screenOn && !sensorRegistered) {
            registerSensor();
        } else if ((!want || !screenOn) && sensorRegistered) {
            unregisterSensor();
        }
    }

    private void registerSensor() {
        if (sensorManager == null) {
            return;
        }
        boolean ok = false;
        sensorStartNanos = SystemClock.elapsedRealtimeNanos();
        try {
            Sensor acc = sensorManager.getDefaultSensor(Sensor.TYPE_ACCELEROMETER);
            if (acc != null) {
                ok |= sensorManager.registerListener(this, acc, SensorManager.SENSOR_DELAY_UI);
            }
            // 「转动手机」类互动广告靠陀螺仪触发，加速度计几乎测不到缓慢旋转
            Sensor gyro = sensorManager.getDefaultSensor(Sensor.TYPE_GYROSCOPE);
            if (gyro != null) {
                ok |= sensorManager.registerListener(this, gyro, SensorManager.SENSOR_DELAY_UI);
            }
        } catch (Throwable ignored) {
        }
        sensorRegistered = ok;
    }

    private void unregisterSensor() {
        if (sensorManager != null && sensorRegistered) {
            try {
                sensorManager.unregisterListener(this);
            } catch (Throwable ignored) {
            }
        }
        sensorRegistered = false;
    }

    @Override
    public void onSensorChanged(SensorEvent event) {
        // 注销后排队的旧采样不能在瞬解重注册后重新建立摇动证据。
        if (!sensorRegistered || event == null || event.timestamp < sensorStartNanos
                || event.sensor == null || event.values == null
                || event.values.length < 3) {
            return;
        }
        float x = event.values[0];
        float y = event.values[1];
        float z = event.values[2];
        double magnitude = Math.sqrt(x * x + y * y + z * z);
        boolean gyro = event.sensor.getType() == Sensor.TYPE_GYROSCOPE;
        boolean motion = gyro
                ? magnitude > ROTATE_THRESHOLD
                : magnitude > SHAKE_THRESHOLD;
        long now = SystemClock.elapsedRealtime();
        if (motion && now - lastShakeAt > 700) {
            lastShakeAt = now;
            // 无法屏蔽其他应用的传感器读取，只能在检测到摇动/转动后开一个严格拦截窗口
            ClearScreenService.onShakeDetected(now);
        }
        // 不改变通用灵敏度或采样率，校园的小幅扭动信号有独立的节流与时限。
        if (now - lastCampusMotionAt > 700 && CampusGuard.lightMotion(gyro, magnitude)) {
            lastCampusMotionAt = now;
            ClearScreenService.onCampusMotion(now);
        }
    }

    @Override
    public void onAccuracyChanged(Sensor sensor, int accuracy) {
    }
}
