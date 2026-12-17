package com.qingping.clean;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;

import java.util.function.BooleanSupplier;

/** 解锁回调独占 Handler，取消探测不会影响开屏轮询或 BACK 确认。 */
final class ScreenReceiver extends BroadcastReceiver implements UnlockController.Tasks {
    private static final String TAG = "QingPing";
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final UnlockController unlock = new UnlockController(this);
    private final Runnable cancelActions;
    private final BooleanSupplier probe;
    private boolean registered;

    ScreenReceiver(Runnable cancelActions, BooleanSupplier probe) {
        this.cancelActions = cancelActions;
        this.probe = probe;
    }

    void register(Context context) {
        if (registered) {
            return;
        }
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.registerReceiver(this, filter, Context.RECEIVER_NOT_EXPORTED);
            } else {
                context.registerReceiver(this, filter);
            }
            registered = true;
        } catch (RuntimeException e) {
            Log.w(TAG, "register screen receiver failed", e);
        }
    }

    void close(Context context) {
        clear();
        if (registered) {
            context.unregisterReceiver(this);
            registered = false;
        }
    }

    boolean screenOff() {
        return unlock.screenOff();
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        long now = SystemClock.elapsedRealtime();
        if (Intent.ACTION_SCREEN_OFF.equals(action)) {
            unlock.onScreenOff(now);
            cancelActions.run();
            Log.d(TAG, "screen off");
        } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
            unlock.onScreenOn(now);
            Log.d(TAG, "screen on");
        } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
            unlock.onUserPresent(now);
            Log.d(TAG, "user present");
        }
    }

    @Override
    public void post(Runnable task, long delay) {
        if (delay == 400 || delay == 6000) {
            Log.d(TAG, "unlock scheduled delay=" + delay);
        }
        handler.postDelayed(task, delay);
    }

    @Override
    public void clear() {
        handler.removeCallbacksAndMessages(null);
    }

    @Override
    public boolean probe() {
        try {
            return probe.getAsBoolean();
        } catch (RuntimeException e) {
            Log.w(TAG, "unlock probe failed", e);
            return false;
        }
    }
}
