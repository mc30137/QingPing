package com.qingping.clean;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** 只有状态事件可以提交跨包切换。层级探测和解锁仅为扫描开窗。 */
final class WindowTracker {
    static final long SPLASH_MS = 12_000;
    static final long SPECIAL_MS = 300_000;
    private final Map<String, Long> windowEnter = new HashMap<>();
    private final JumpState jumpState;
    private String lastPkg;
    private long lastWindowAt;
    private String prevPkg;
    private long prevPkgSwitchAt;
    private long lastWinCheckAt;
    private long campusAdAt = -1;

    WindowTracker() {
        this(new JumpState());
    }

    WindowTracker(JumpState state) {
        this.jumpState = state;
    }

    JumpState jumpState() {
        return jumpState;
    }

    String currentPkg() {
        return lastPkg;
    }

    boolean onUserClick(String pkg, long now) {
        if (protectedWindow()) {
            return false;
        }
        return jumpState.recordUserClick(pkg, now);
    }

    void onAutoClick(String pkg, long now) {
        jumpState.recordAutoClick(pkg, now);
    }

    void onShake(long now) {
        if (!protectedWindow() && lastPkg != null) {
            jumpState.recordShake(lastPkg, now);
        }
    }

    boolean campusForeground() {
        return BlockEngine.SPECIAL_PKG.equals(lastPkg);
    }

    void campusAdInteraction(long now) {
        if (campusForeground()) {
            campusAdAt = now;
        }
    }

    boolean campusTarget(String pkg) {
        return campusForeground() && !protectedWindow() && BlockEngine.isSplashAdTarget(pkg);
    }

    private boolean recentCampusAd(long now) {
        return campusAdAt >= 0 && now >= campusAdAt && now - campusAdAt <= 4000;
    }
    // 只记录受保护窗口的归属，不更新跨包来源。锁屏期间的系统窗口可能没有退出事件。
    private String protectedPkg;

    void protect(String pkg) {
        protectedPkg = pkg;
    }

    boolean protectedWindow() {
        return protectedPkg != null;
    }

    static final class Options {
        final boolean jump, strict, shake, enhanced;

        Options(boolean jump, boolean strict, boolean shake, boolean enhanced) {
            this.jump = jump;
            this.strict = strict;
            this.shake = shake;
            this.enhanced = enhanced;
        }
    }

    enum Action { IGNORE, KEEP, LEAVE, START, BLOCK }

    static final class Change {
        final Action action;
        final String from;
        final long gap;
        final boolean returning;
        final BlockEngine.Decision decision;

        Change(Action action, String from, long gap, boolean returning, BlockEngine.Decision decision) {
            this.action = action;
            this.from = from;
            this.gap = gap;
            this.returning = returning;
            this.decision = decision;
        }
    }

    static boolean isSystemUiWindow(String pkg) {
        return pkg != null && pkg.toLowerCase(Locale.ROOT).contains("systemui");
    }

    static boolean systemUi(String pkg) {
        if (pkg == null) {
            return false;
        }
        String p = pkg.toLowerCase(Locale.ROOT);
        return p.contains("systemui") || p.startsWith("miui.")
                || p.startsWith("com.miui.") || p.contains("launcher");
    }

    private static boolean scanAllowed(String pkg, CharSequence cls) {
        return pkg != null && !"null".equals(pkg) && !systemUi(pkg)
                && !BlockEngine.isNoSplashPkg(pkg) && BlockEngine.canAct(pkg, pkg, cls);
    }

    private boolean returning(String pkg, long now) {
        return BlockEngine.isCallerReturn(lastPkg, pkg, prevPkg, now - prevPkgSwitchAt);
    }

    private boolean guarded(long now, SplashSession session) {
        Long start = windowEnter.get(lastPkg);
        if (start == null || now < start || now - start > BlockEngine.SPLASH_JUMP_GUARD_MS) {
            return false;
        }
        return session == null || !session.pkg.equals(lastPkg) || session.confirmedAt < start
                || now - session.confirmedAt <= BlockEngine.POST_SKIP_GRACE_MS;
    }

    private void open(String pkg, long now) {
        windowEnter.entrySet().removeIf(e -> now - e.getValue() > SPECIAL_MS);
        windowEnter.put(pkg, now);
    }

    private static boolean scanning(String pkg, SplashSession active, long now) {
        return active != null && active.pkg.equals(pkg) && !active.expired(now);
    }

    boolean dueForProbe(long now) {
        if (lastWinCheckAt != 0 && now - lastWinCheckAt < 250) {
            return false;
        }
        lastWinCheckAt = now;
        return true;
    }

    boolean onWindowsChanged(String fg, CharSequence cls, long now, SplashSession active) {
        if (protectedWindow() || lastPkg == null || lastPkg.equals(fg) || !scanAllowed(fg, cls)
                || scanning(fg, active, now)
                || (guarded(now, active) && BlockEngine.isSplashAdTarget(fg))
                || BlockEngine.suppressReturnScan(lastPkg, returning(fg, now), false)) {
            return false;
        }
        Long last = windowEnter.get(fg);
        if (last != null && now - last < 1500) {
            return false;
        }
        open(fg, now);
        return true;
    }

    enum Probe { RETRY, ALREADY_OPEN, OPEN }

    Probe onUnlock(String fg, CharSequence cls, long now) {
        if (!scanAllowed(fg, cls) || fg.equals(protectedPkg)) {
            return Probe.RETRY;
        }
        // 仅在真实解锁、已读到另一个可扫描的活动窗口后清理旧保护。
        protectedPkg = null;
        jumpState.clearAbandoned();
        Long last = windowEnter.get(fg);
        if (last != null && now - last < UnlockController.PROBE_WINDOW_MS + 1500) {
            return Probe.ALREADY_OPEN;
        }
        open(fg, now);
        return Probe.OPEN;
    }

    Change onState(String pkg, CharSequence className, long now, SplashSession active, Options options) {
        String cls = className == null ? "" : className.toString();
        if (pkg == null || pkg.isEmpty() || BlockEngine.isAuthPrompt(pkg, className)
                || pkg.toLowerCase(Locale.ROOT).contains("systemui")
                || cls.startsWith("android.widget.") || cls.startsWith("android.view.")
                || cls.contains("Toast")) {
            return new Change(Action.IGNORE, lastPkg, 0, false, null);
        }
        String from = lastPkg;
        boolean changed = !pkg.equals(from);
        long gap = now - lastWindowAt;
        boolean payment = BlockEngine.isPaymentOrAuthWindow(pkg, className);
        boolean back = payment || returning(pkg, now);
        boolean recoveringAbandoned = changed && from != null && jumpState.isAbandoned(from, pkg);
        BlockEngine.Decision decision = null;
        if (changed && from != null) {
            boolean enhanced = options.enhanced && campusForeground();
            boolean adClick = enhanced && recentCampusAd(now);
            // 返回上个包只是支付回跳的启发式信号，已识别支付窗口始终豁免。
            if (enhanced && !payment && (adClick || BlockEngine.isSplashAdTarget(pkg))) {
                back = false;
            }
            decision = BlockEngine.onWindowSwitch(from, pkg, gap, now, options.jump,
                    options.strict, options.shake, enhanced, guarded(now, active) || adClick,
                    back, jumpState);
            if (decision.block) {
                return new Change(Action.BLOCK, from, gap, back, decision);
            }
        }
        if (BlockEngine.isLauncher(pkg)) {
            prevPkg = null;
            prevPkgSwitchAt = 0;
        } else if (changed && from != null && !systemUi(from) && !BlockEngine.isExcluded(from)) {
            prevPkg = from;
            prevPkgSwitchAt = now;
        }
        if (!changed) {
            jumpState.clearAbandoned();
        } else {
            jumpState.onWindowCommitted(pkg);
            campusAdAt = -1;
        }
        lastPkg = pkg;
        lastWindowAt = now;
        Action action = changed && active != null && !active.pkg.equals(pkg)
                ? Action.LEAVE : Action.KEEP;
        boolean resumeCampus = !changed && options.enhanced && campusForeground() && active == null;
        if ((changed || resumeCampus) && !recoveringAbandoned
                && !BlockEngine.suppressReturnScan(from, back, payment)
                && scanAllowed(pkg, className) && !scanning(pkg, active, now)) {
            if (changed) {
                open(pkg, now);
            }
            action = Action.START;
        }
        return new Change(action, from, gap, back, decision);
    }
}
