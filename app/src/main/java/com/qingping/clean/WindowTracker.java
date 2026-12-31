package com.qingping.clean;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;

/** 只有状态事件可以提交跨包切换。层级探测和解锁仅为扫描开窗。 */
final class WindowTracker {
    static final long SPLASH_MS = 12_000;
    static final long SPECIAL_MS = 300_000;
    private final Map<String, Long> windowEnter = new LinkedHashMap<>();
    private final JumpState jumpState;
    private String lastPkg;
    private long lastWindowAt;
    private String prevPkg;
    private long prevPkgSwitchAt;
    private long lastWinCheckAt = -1;
    private long lastOpenAt;
    private long ownerRevision;
    private long lastClickAt;
    final CampusGuard campus = new CampusGuard();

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
        return onUserClick(pkg, now, false);
    }

    boolean onUserClick(String pkg, long now, boolean adSource) {
        if (stale(now) || protectedWindow() || !jumpState.recordUserClick(pkg, now)) return false;
        lastClickAt = now;
        if (campusForeground()) {
            jumpState.associateClick(lastPkg);
            if (adSource && lastPkg.equals(pkg)) campus.adInteraction(now);
            else campus.clear();
        }
        return true;
    }

    void resetSession() {
        ownerRevision++;
        campus.clear();
        jumpState.resetSession();
        lastPkg = prevPkg = null;
        lastWindowAt = prevPkgSwitchAt = lastOpenAt = lastClickAt = 0;
        lastWinCheckAt = -1;
        windowEnter.clear();
    }

    void onAutoClick(String pkg, long now, int window, String id) {
        if (!stale(now)) jumpState.recordAutoClick(pkg, now, window, id);
    }

    void onShake(long now) {
        if (!stale(now) && !protectedWindow() && lastPkg != null) {
            jumpState.recordShake(lastPkg, now);
        }
    }

    boolean campusForeground() {
        return BlockEngine.SPECIAL_PKG.equals(lastPkg);
    }

    void campusAdInteraction(long now) {
        if (!stale(now) && campusForeground()) {
            campus.adInteraction(now);
        }
    }

    boolean campusTarget(String pkg) {
        return campusForeground() && !protectedWindow() && BlockEngine.isSplashAdTarget(pkg);
    }

    boolean campusRetry(String target, long now, boolean shakeEnabled) {
        return campusTarget(target) && campus.watching(now, shakeEnabled)
                && !jumpState.hasRecentUserClick(target, now)
                && !jumpState.hasAbandonedUserClick(lastPkg, now);
    }

    // 延迟外跳必须继续经过 BlockEngine 的来源、排除名单、开关、放弃和冷却判定。
    private boolean delayedCampusJump(String target, long now, boolean shakeEnabled) {
        return (campus.afterAd(now) || campus.afterMotion(now, shakeEnabled))
                && !BlockEngine.isPaymentOrSocialPkg(target)
                && !jumpState.hasRecentUserClick(lastPkg, now)
                && !jumpState.hasRecentUserClick(target, now)
                && !jumpState.hasAbandonedUserClick(lastPkg, now);
    }

    // 只记录受保护窗口的归属，不更新跨包来源。锁屏期间的系统窗口可能没有退出事件。
    private String protectedPkg;
    private int protectedId = -1;

    void protect(String pkg) {
        protect(pkg, -1);
    }

    void protect(String pkg, int id) {
        if (pkg != null) jumpState.clearCampusReturn();
        protectedPkg = pkg;
        protectedId = id;
    }

    boolean sameProtectedWindow(int window) {
        return protectedWindow() && protectedId >= 0 && protectedId == window;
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
    enum CampusWindow { NORMAL, RELAY, LANDING, IGNORE_LANDING }

    // 同包广告页不经过跨包提交。中转层只提供证据，不在其上返回。
    CampusWindow campusWindow(String pkg, CharSequence cls, int window, long now, Options options) {
        if (stale(now) || options == null || !options.enhanced || !options.jump
                || !campusForeground() || protectedWindow()) {
            return CampusWindow.NORMAL;
        }
        if (CampusGuard.systemRelay(pkg, cls)) return CampusWindow.RELAY;
        if (!BlockEngine.SPECIAL_PKG.equals(pkg)) return CampusWindow.NORMAL;
        if (CampusGuard.named(cls, CampusGuard.RELAY)) {
            if (campus.watching(now, options.shake) || !jumpState.hasRecentUserClick(pkg, now)) {
                campus.adInteraction(now);
            }
            return CampusWindow.RELAY;
        }
        if (!CampusGuard.named(cls, CampusGuard.LANDING)) return CampusWindow.NORMAL;
        if (window < 0 || !campus.watching(now, options.shake)
                || jumpState.hasRecentUserClick(pkg, now)) return CampusWindow.IGNORE_LANDING;
        return CampusWindow.LANDING;
    }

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

    private static boolean pipMenu(String cls) {
        return "com.android.wm.shell.pip.phone.PipMenuActivity".equals(cls)
                || "com.android.systemui.pip.phone.PipMenuActivity".equals(cls)
                || "com.android.wm.shell.pip.phone.PipMenuView".equals(cls);
    }

    private static boolean scanAllowed(String pkg, CharSequence cls) {
        String name = BlockEngine.classText(cls);
        return (cls == null || name != null) && !pipMenu(name)
                && BlockEngine.validPackage(pkg) && !systemUi(pkg)
                && !BlockEngine.isNoSplashPkg(pkg) && BlockEngine.canAct(pkg, pkg, name);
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

    // 层级和解锁开窗独立计时，不得刷新跨包来源或跳转间隔。
    private boolean stale(long now) {
        return now < lastWindowAt || now < lastOpenAt || now < lastClickAt;
    }

    private void open(String pkg, long now) {
        lastOpenAt = now;
        windowEnter.remove(pkg);
        // 以开窗顺序淘汰，避免高频切包时反复遍历整个缓存。
        var entries = windowEnter.entrySet().iterator();
        while (entries.hasNext()) {
            long start = entries.next().getValue();
            if (windowEnter.size() < 1024 && now - start <= SPECIAL_MS) break;
            entries.remove();
        }
        windowEnter.put(pkg, now);
    }

    private static boolean scanning(String pkg, SplashSession active, long now) {
        return active != null && active.pkg.equals(pkg) && !active.expired(now);
    }

    boolean dueForProbe(long now) {
        if (stale(now) || lastWinCheckAt >= 0 && now - lastWinCheckAt < 250) {
            return false;
        }
        lastWinCheckAt = now;
        return true;
    }

    boolean onWindowsChanged(String fg, CharSequence cls, long now, SplashSession active) {
        if (stale(now) || (campusForeground() && jumpState.hasRecentUserClick(lastPkg, now))
                || protectedWindow() || lastPkg == null || lastPkg.equals(fg) || !scanAllowed(fg, cls)
                || jumpState.isAbandoned(lastPkg, fg)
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

    Probe onUnlock(String fg, CharSequence cls, long now, boolean focused) {
        if (stale(now) || !scanAllowed(fg, cls) || fg.equals(protectedPkg)
                || (protectedWindow() && !focused) || jumpState.isAbandoned(lastPkg, fg)) {
            return Probe.RETRY;
        }
        // 仅在真实解锁、已读到另一个可扫描的活动窗口后清理旧保护。
        protect(null);
        Long last = windowEnter.get(fg);
        if (last != null && now - last < UnlockController.PROBE_WINDOW_MS + 1500) {
            return Probe.ALREADY_OPEN;
        }
        open(fg, now);
        return Probe.OPEN;
    }

    static boolean ignoredState(String pkg, CharSequence className) {
        String cls = BlockEngine.classText(className);
        return !BlockEngine.validPackage(pkg) || cls == null || pipMenu(cls) || BlockEngine.isAuthPrompt(pkg, cls)
                || isSystemUiWindow(pkg) || cls.startsWith("android.widget.")
                || cls.startsWith("android.view.") || cls.contains("Toast");
    }

    // 支付等敏感页仅恢复已核实的归属，不能进入任何动作判定。
    void recoverOwner(String pkg, long now) {
        if (stale(now) || !BlockEngine.validPackage(pkg) || BlockEngine.isAuthPrompt(pkg, null)) return;
        ownerRevision++;
        if (!pkg.equals(lastPkg)) {
            prevPkg = lastPkg;
            prevPkgSwitchAt = now;
            jumpState.onWindowCommitted(pkg);
            campus.clear();
        }
        lastPkg = pkg;
        lastWindowAt = now;
    }

    Change onState(String pkg, CharSequence className, long now, SplashSession active, Options options) {
        return onState(pkg, className, now, active, options, () -> true);
    }

    Change onState(String pkg, CharSequence className, long now, SplashSession active, Options options,
                   BooleanSupplier verifyNewOwner) {
        className = BlockEngine.classText(className);
        if (stale(now) || options == null || verifyNewOwner == null
                || ignoredState(pkg, className) || protectedWindow()) {
            return new Change(Action.IGNORE, lastPkg, 0, false, null);
        }
        String from = lastPkg;
        boolean changed = !pkg.equals(from);
        long gap = now - lastWindowAt;
        boolean payment = BlockEngine.isPaymentOrAuthWindow(pkg, className);
        boolean back = payment || returning(pkg, now);
        boolean recoveringAbandoned = changed && from != null && jumpState.isAbandoned(from, pkg);
        boolean userTransition = changed && options.enhanced && campusForeground()
                && jumpState.hasRecentUserClick(from, now);
        BlockEngine.Decision decision = null;
        if (changed && from != null) {
            boolean enhanced = options.enhanced && campusForeground();
            boolean adClick = enhanced && campus.recentAd(now);
            // 返回上个包只是支付回跳的启发式信号，已识别支付窗口始终豁免。
            if (enhanced && !payment && (adClick || BlockEngine.isSplashAdTarget(pkg))) {
                back = false;
            }
            boolean guard = guarded(now, active) || adClick
                    || (enhanced && delayedCampusJump(pkg, now, options.shake));
            decision = BlockEngine.onWindowSwitch(from, pkg, gap, now, options.jump,
                    options.strict, options.shake, enhanced, guard,
                    back, jumpState);
            if (decision == BlockEngine.Decision.COOLDOWN && enhanced && !protectedWindow()
                    && campus.watching(now, options.shake) && CampusGuard.repeatWindow(pkg, className)
                    && jumpState.takeCampusReturn(pkg, now)) {
                decision = BlockEngine.Decision.CAMPUS_REPEAT;
            }
            if (decision.block) {
                return new Change(Action.BLOCK, from, gap, back, decision);
            }
        }
        long revision = ownerRevision;
        if (changed && (!verifyNewOwner.getAsBoolean() || revision != ownerRevision
                || protectedWindow() || stale(now))) {
            return new Change(Action.IGNORE, from, gap, back, null);
        }
        ownerRevision++;
        if (BlockEngine.isLauncher(pkg)) {
            prevPkg = null;
            prevPkgSwitchAt = 0;
        } else if (changed && from != null && !systemUi(from) && !BlockEngine.isExcluded(from)) {
            prevPkg = from;
            prevPkgSwitchAt = now;
        }
        if (changed) {
            jumpState.onWindowCommitted(pkg);
            if (options.enhanced && options.jump && !back && BlockEngine.SPECIAL_PKG.equals(pkg)) {
                campus.enter(now);
            } else {
                campus.clear();
            }
        }
        if (!changed && options.enhanced && options.jump && campusForeground()
                && CampusGuard.named(className, CampusGuard.SPLASH) && !campus.watching(now, options.shake)) {
            campus.enter(now);
        }
        lastPkg = pkg;
        lastWindowAt = now;
        Action action = changed && active != null && !active.pkg.equals(pkg)
                ? Action.LEAVE : Action.KEEP;
        boolean resumeCampus = !changed && options.enhanced && campusForeground() && active == null
                && !jumpState.hasRecentUserClick(pkg, now) && !jumpState.abandonedFrom(pkg);
        if ((changed || resumeCampus) && !recoveringAbandoned && !userTransition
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
