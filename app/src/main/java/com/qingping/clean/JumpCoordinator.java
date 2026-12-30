package com.qingping.clean;

import android.os.Handler;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.HashSet;
import java.util.Set;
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
        boolean focusedApplication(int windowId);
        ShotFiles.Request testShot(String pkg);
        boolean performBack();
        void onJumpConfirmed(String from, String target, String reason, ShotFiles.Request shot, long now);
    }

    private final Host host;
    private final JumpState state;
    private final Handler handler;
    private final LongSupplier clock;
    private Runnable probe;
    private JumpController active;
    private final Set<Integer> landingAttempts = new HashSet<>();
    private boolean attempted;
    private int initialWindow;

    void endCampusSession() {
        landingAttempts.clear();
    }

    private void begin(JumpController next) {
        cancel();
        active = next;
        initialWindow = -1;
        probe = () -> {
            if (active == next) check();
        };
    }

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
        start(from, target, reason, now, campusRetry, -1);
    }

    void start(String from, String target, String reason, long now, boolean campusRetry, int window) {
        begin(new JumpController(from, target, reason, now, campusRetry, -1));
        initialWindow = window;
        check();
    }

    void startRepeat(String target, int window, long now) {
        if (window < 0) {
            cancel();
            return;
        }
        begin(new JumpController(BlockEngine.SPECIAL_PKG, target,
                BlockEngine.Decision.CAMPUS_REPEAT.reason, now));
        active.setRepeatWindow(window);
        // 等待短暂的自动回跳或授权页切换，避免对过渡窗口按返回。
        handler.postDelayed(probe, 150);
    }

    void startLanding(int window, long now) {
        if (window < 0 || landingAttempts.contains(window) || landingAttempts.size() >= 32) return;
        begin(new JumpController(BlockEngine.SPECIAL_PKG, BlockEngine.SPECIAL_PKG,
                "校园站内广告页", now, false, window));
        check();
    }

    void cancel() {
        if (active != null && attempted && !active.internal()) {
            state.markAbandoned(active.from, active.target, clock.getAsLong());
        }
        finish();
    }

    private void finish() {
        if (probe != null) handler.removeCallbacks(probe);
        probe = null;
        active = null;
        attempted = false;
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

    // 控件等被过滤的状态事件只能撤销资格，不能作为新的补按证据。
    void onIgnoredState(String pkg, int window) {
        if (active == null || !active.target.equals(pkg)) return;
        active.noteTargetWindow(window);
        cancelChangedRepeat(pkg, window);
    }

    private boolean cancelChangedRepeat(String pkg, int window) {
        if (active == null || !active.repeat() || active.wasSent() || !active.target.equals(pkg)
                || active.matchesRepeat(window)) return false;
        cancel();
        return true;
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
            if (active.repeat()) {
                // 不把换窗事件重新交给普通跨包策略。
                if (cancelChangedRepeat(pkg, window)) return true;
                if (window < 0 || !CampusGuard.repeatWindow(pkg, cls)) {
                    cancel();
                    return true;
                }
                active.setRepeatWindow(window);
            }
            active.targetEvent(true, window);
            return true;
        }
        if (active.from.equals(pkg)) {
            if (active.repeat() && !active.wasSent()) {
                cancel();
                return false;
            }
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
        if (attempted && !current.internal()) {
            state.markBackAttempt(current.from, now);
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
                    if (root.getWindowId() < 0
                            || (!attempted && initialWindow >= 0 && root.getWindowId() != initialWindow)
                            || SplashScanner.inputFocused(root)) {
                        if (active == current) cancel();
                        return;
                    }
                    if (expire(current, clock.getAsLong())) return;
                    dispatch(current, root.getWindowId());
                    break;
                case CONFIRM:
                    if (!verified(current, current.from, root.getWindowId())) {
                        if (active == current) cancel();
                        return;
                    }
                    now = clock.getAsLong();
                    if (expire(current, now)) return;
                    finish();
                    if (!current.internal()) {
                        state.markJumpBlocked(current.from, now);
                        if (!current.repeat() && BlockEngine.SPECIAL_PKG.equals(current.from)
                                && host.isSpecial(current.from)) state.rememberCampusReturn(current.target);
                    }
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

    private boolean verified(JumpController current, String pkg, int windowId) {
        if (windowId < 0 || !host.stillActive(pkg, windowId) || active != current) return false;
        // 根查询可能阻塞。最后独立核实交互窗口，不能对已抢焦的系统页执行全局 BACK。
        if (!host.focusedApplication(windowId)) return false;
        return active == current && allowed(current) && active == current;
    }

    private void dispatch(JumpController current, int windowId) {
        if (expire(current, clock.getAsLong())) return;
        // 截屏是测试模式下的独立副作用；不得在焦点复核前申请。
        if (!verified(current, current.target, windowId)) {
            if (active == current) cancel();
            return;
        }
        if (expire(current, clock.getAsLong())) return;
        if (current.shot == null) {
            current.shot = host.testShot(current.from);
        }
        if (expire(current, clock.getAsLong())) return;
        // 截屏申请可阻塞或触发窗口变化；BACK 前仍需最后复核。
        if (!verified(current, current.target, windowId)) {
            if (active == current) cancel();
            return;
        }
        long now = clock.getAsLong();
        if (expire(current, now)) return;
        // 授权弹窗可能在派发前打断。只有真正尝试过返回才去重。
        attempted = true;
        if (current.internal()) {
            landingAttempts.add(windowId);
            state.sawCampusLanding();
        } else {
            state.markBackAttempt(current.from, now);
        }
        boolean ok = host.performBack();
        if (active != current) return;
        current.dispatched(now, ok, windowId);
        Log.d(TAG, "BACK " + current.target + " dispatched=" + ok + " reason=" + current.reason);
        if (current.isDone()) cancel();
    }
}
