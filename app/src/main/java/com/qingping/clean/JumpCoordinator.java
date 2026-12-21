package com.qingping.clean;

import android.os.Handler;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.function.LongSupplier;

/**
 * 协调跨包跳转或校园站内广告页的返回派发、状态轮询与失败/超时/人工介入恢复。
 * 绝不修改 WindowTracker 的来源包状态（lastPkg / lastWindowAt）。
 */
final class JumpCoordinator {
    private static final String TAG = "QingPing";
    static final long POLL_MS = 75;

    interface Host {
        boolean canActJump();
        boolean isSpecial(String pkg);
        boolean isInputMethod(String pkg);
        AccessibilityNodeInfo getRootInActiveWindow();
        boolean stillActive(String pkg, int windowId);
        ShotFiles.Request testShot(String pkg);
        boolean performBack();
        void onJumpConfirmed(String from, String target, String reason, ShotFiles.Request shot, long now);
    }

    private final Host host;
    private final JumpState state;
    private final Handler handler;
    private final LongSupplier clock;
    private final Runnable probe = this::check;
    private JumpController active;
    private int lastLandingAttempt = -1;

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
        start(from, target, reason, now, false);
    }

    void start(String from, String target, String reason, long now, boolean campusRetry) {
        cancel();
        active = new JumpController(from, target, reason, now, campusRetry, -1);
        check();
    }

    void startLanding(int window, long now) {
        if (window < 0 || lastLandingAttempt == window) return;
        cancel();
        active = new JumpController(BlockEngine.SPECIAL_PKG, BlockEngine.SPECIAL_PKG,
                "校园站内广告页", now, false, window);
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
        if (!active.internal() && active.target.equals(pkg)) {
            state.markAbandoned(active.from, active.target, now);
        }
        cancel();
    }

    boolean onWindowState(String pkg, long now) {
        return onWindowState(pkg, null, -1, now);
    }

    boolean onWindowState(String pkg, CharSequence cls, int window, long now) {
        if (active == null || expire(active, now)) {
            return false;
        }
        if (active.internal() && active.from.equals(pkg)) {
            if (!active.onCampusWindow(cls, window)) {
                cancel();
                return false;
            }
            check();
            return active != null;
        }
        if (active.target.equals(pkg)) {
            active.targetEvent(true);
            return true;
        }
        if (active.from.equals(pkg)) {
            active.targetEvent(false);
            check();
            return active != null;
        }
        if (WindowTracker.isSystemUiWindow(pkg)) {
            return true;
        }
        cancel();
        return false;
    }

    // 已发出的 BACK 即使到期时前台不可读，也不能在下一个目标事件上重复执行。
    private boolean expire(JumpController current, long now) {
        if (active != current) return true;
        if (current.remaining(now) > 0) return false;
        if (current.wasSent() && !current.internal()) {
            state.markBackAttempt(current.from, now);
            state.markAbandoned(current.from, current.target, now);
        }
        if (current.campusOnly()) Log.d(TAG, "campus BACK timeout sent=" + current.wasSent());
        cancel();
        return true;
    }

    private void check() {
        handler.removeCallbacks(probe);
        JumpController current = active;
        if (current == null || expire(current, clock.getAsLong())) return;
        AccessibilityNodeInfo root = null;
        try {
            if (!allowed(current)) {
                cancel();
                return;
            }
            root = host.getRootInActiveWindow();
            if (active != current) return;
            String fg = root == null || root.getPackageName() == null
                    ? null : root.getPackageName().toString();
            if (fg != null) {
                CharSequence cls = root.getClassName();
                if (BlockEngine.isAuthPrompt(fg, cls) || BlockEngine.isPaymentOrAuthWindow(fg, cls)
                        || host.isInputMethod(fg)) {
                    cancel();
                    return;
                }
                if (WindowTracker.isSystemUiWindow(fg)) {
                    fg = null; // 瞬时浮层只等待，不允许在其上执行或确认 BACK。
                } else if (BlockEngine.isExcluded(fg)) {
                    cancel();
                    return;
                }
            }
            long now = clock.getAsLong();
            if (expire(current, now)) return;
            switch (current.observe(now, fg, root == null ? -1 : root.getWindowId())) {
                case BACK:
                    if (current.campusOnly() && SplashScanner.inputFocused(root)) {
                        if (active == current) cancel();
                        return;
                    }
                    if (expire(current, clock.getAsLong())) return;
                    dispatch(current, root.getWindowId());
                    break;
                case CONFIRM:
                    cancel();
                    if (!current.internal()) state.markJumpBlocked(current.from, now);
                    Log.d(TAG, "BACK confirmed " + current.target + " -> " + current.from);
                    host.onJumpConfirmed(current.from, current.target, current.reason, current.shot, now);
                    return;
                case CANCEL:
                    cancel();
                    return;
                default:
                    break;
            }
            long after = clock.getAsLong();
            if (!expire(current, after)) {
                handler.postDelayed(probe, Math.min(POLL_MS, current.remaining(after)));
            }
        } catch (RuntimeException e) {
            if (active == current) cancel();
            Log.w(TAG, "jump check failed", e);
        } finally {
            if (root != null) {
                root.recycle();
            }
        }
    }

    private boolean allowed(JumpController current) {
        return host.canActJump() && (!current.campusOnly() || host.isSpecial(current.from));
    }

    private void dispatch(JumpController current, int windowId) {
        if (current.shot == null) {
            current.shot = host.testShot(current.from);
        }
        if (expire(current, clock.getAsLong())) return;
        if (!host.stillActive(current.target, windowId) || !allowed(current)) {
            if (active == current) cancel();
            return;
        }
        long now = clock.getAsLong();
        if (expire(current, now)) return;
        // 授权弹窗可能在派发前打断。只有真正尝试过返回才去重。
        if (current.internal()) lastLandingAttempt = windowId;
        boolean ok = host.performBack();
        if (active != current) return;
        if (!current.internal()) state.markBackAttempt(current.from, now);
        current.dispatched(now, ok);
        Log.d(TAG, "BACK " + current.target + " dispatched=" + ok + " reason=" + current.reason);
        if (current.isDone()) {
            if (!current.internal()) state.markAbandoned(current.from, current.target, now);
            cancel();
        }
    }
}
