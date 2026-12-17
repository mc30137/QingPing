package com.qingping.clean;

import android.os.Handler;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.function.LongSupplier;

/**
 * 协调一次跨包跳转的返回派发、状态轮询与失败/超时/人工介入恢复。
 * 绝不修改 WindowTracker 的来源包状态（lastPkg / lastWindowAt）。
 */
final class JumpCoordinator {
    private static final String TAG = "QingPing";
    static final long POLL_MS = 75;

    interface Host {
        boolean canActJump();
        boolean isInputMethod(String pkg);
        AccessibilityNodeInfo getRootInActiveWindow();
        boolean stillActive(String pkg, int windowId);
        String testShot(String pkg);
        boolean performBack();
        void onJumpConfirmed(String from, String target, String reason, String shot, long now);
    }

    private final Host host;
    private final JumpState state;
    private final Handler handler;
    private final LongSupplier clock;
    private final Runnable probe = this::check;
    private JumpController active;

    JumpCoordinator(Host host, JumpState state, Handler handler, LongSupplier clock) {
        this.host = host;
        this.state = state;
        this.handler = handler;
        this.clock = clock;
    }

    boolean isActive() {
        return active != null;
    }

    void start(String from, String target, String reason, long now) {
        cancel();
        active = new JumpController(from, target, reason, now);
        check();
    }

    void cancel() {
        handler.removeCallbacks(probe);
        active = null;
    }

    void onUserClick(String pkg, long now) {
        if (active == null) {
            return;
        }
        if (active.target.equals(pkg)) {
            state.markAbandoned(active.from, active.target, now);
        }
        cancel();
    }

    boolean onWindowState(String pkg, long now) {
        if (active == null) {
            return false;
        }
        if (active.target.equals(pkg)) {
            active.remnant = true;
            return true;
        }
        if (active.from.equals(pkg)) {
            active.remnant = false;
            check();
            return active != null;
        }
        if (WindowTracker.isSystemUiWindow(pkg)) {
            return true;
        }
        cancel();
        return false;
    }

    void check() {
        handler.removeCallbacks(probe);
        JumpController current = active;
        if (current == null || !host.canActJump()) {
            cancel();
            return;
        }
        AccessibilityNodeInfo root = null;
        try {
            root = host.getRootInActiveWindow();
            String fg = root == null || root.getPackageName() == null
                    ? null : root.getPackageName().toString();
            if (fg != null && (!BlockEngine.canAct(fg, fg, root.getClassName())
                    || host.isInputMethod(fg))) {
                cancel();
                return;
            }
            long now = clock.getAsLong();
            switch (current.observe(now, fg)) {
                case BACK:
                    if (current.shot == null) {
                        current.shot = host.testShot(current.from);
                    }
                    if (active != current || !host.stillActive(current.target, root.getWindowId())) {
                        cancel();
                        return;
                    }
                    boolean ok = host.performBack();
                    if (active != current) {
                        return;
                    }
                    state.markBackAttempt(current.from, now);
                    current.dispatched(ok);
                    Log.d(TAG, "BACK " + current.target + " dispatched=" + ok);
                    if (current.isDone()) {
                        state.markAbandoned(current.from, current.target, now);
                        cancel();
                        return;
                    }
                    break;
                case CONFIRM:
                    cancel();
                    state.markJumpBlocked(current.from, now);
                    Log.d(TAG, "BACK confirmed " + current.target + " -> " + current.from);
                    host.onJumpConfirmed(current.from, current.target, current.reason, current.shot, now);
                    return;
                case CANCEL:
                    if (current.target.equals(fg) && current.attempts() > 0) {
                        state.markBackAttempt(current.from, now);
                        state.markAbandoned(current.from, current.target, now);
                    }
                    cancel();
                    return;
                default:
                    break;
            }
            if (active == current) {
                handler.postDelayed(probe, POLL_MS);
            }
        } catch (RuntimeException e) {
            cancel();
            Log.w(TAG, "jump check failed", e);
        } finally {
            if (root != null) {
                root.recycle();
            }
        }
    }
}
