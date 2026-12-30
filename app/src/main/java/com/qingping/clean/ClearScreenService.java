package com.qingping.clean;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.PowerManager;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;
import android.widget.Toast;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** 接收 Android 事件，协调窗口、开屏与跨包返回，并执行系统操作。 */
public class ClearScreenService extends AccessibilityService
        implements SplashController.Host, JumpCoordinator.Host {
    private static final String TAG = "QingPing";
    private static final ServiceBinding<ClearScreenService> BINDING = new ServiceBinding<>();

    static boolean isConnected() {
        return BINDING.current() != null;
    }

    static void observeConnection(Runnable observer) {
        BINDING.observe(observer);
    }

    static void removeConnectionObserver(Runnable observer) {
        BINDING.remove(observer);
    }

    private volatile long generation;
    private final WindowTracker windows = new WindowTracker();
    private final ScreenReceiver screen = new ScreenReceiver(this::onScreenOff, this::probeUnlock);
    private Set<String> specialPkgs = new HashSet<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Set<String> imePackages;   // 系统已启用输入法包名，懒加载
    private ShotCapture shotCapture;

    private final SplashController splash = new SplashController(this, mainHandler, SystemClock::elapsedRealtime);
    private final JumpCoordinator jump = new JumpCoordinator(
            this, windows.jumpState(), mainHandler, SystemClock::elapsedRealtime);
    private final SharedPreferences.OnSharedPreferenceChangeListener ruleListener = (prefs, key) -> {
        if (BINDING.current() != this) {
            return;
        }
        if (Prefs.K_SKIP.equals(key) && !prefs.getBoolean(key, true)) {
            splash.stop();
        } else if (Prefs.K_JUMP.equals(key) && !prefs.getBoolean(key, true)) {
            windows.jumpState().clearCampusReturn();
            windows.campus.clear();
            cancelReturn();
        } else if (Prefs.K_SHAKE.equals(key) && !prefs.getBoolean(key, true)) {
            windows.campus.clearMotion();
        } else if (key == null || Prefs.K_RULES.equals(key)) {
            reloadRules();
        }
    };
    private int screenW = 1080;
    private int screenH = 1920;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        ClearScreenService previous = BINDING.current();
        if (previous != null && previous != this) previous.releaseSession();
        resetSession();
        BINDING.connect(this);
        shotCapture = new ShotCapture(this);
        RuleStore.ensureDefaults(this);
        reloadRules();
        Prefs.sp(this).registerOnSharedPreferenceChangeListener(ruleListener);
        updateScreenSize();
        screen.register(this);
        Notify.cancelAlert(this);
        StatsRecorder.refresh(this);
        Log.i(TAG, "accessibility service connected, screen " + screenW + "x" + screenH);
    }

    private void updateScreenSize() {
        // dispatchGesture 用屏幕绝对坐标，必须取真实尺寸（含状态栏）
        try {
            WindowManager wm = (WindowManager) getSystemService(WINDOW_SERVICE);
            DisplayMetrics real = new DisplayMetrics();
            if (wm != null) {
                wm.getDefaultDisplay().getRealMetrics(real);
                screenW = real.widthPixels;
                screenH = real.heightPixels;
            }
        } catch (Throwable ignored) {
        }
    }

    private boolean interactive() {
        PowerManager power = getSystemService(PowerManager.class);
        KeyguardManager keyguard = getSystemService(KeyguardManager.class);
        return !screen.screenOff() && power != null && power.isInteractive()
                && keyguard != null && !keyguard.isKeyguardLocked();
    }

    private void onScreenOff() {
        generation++; // 作废已出队的摇动、手势及补查回调，不重置来源与冷却。
        windows.jumpState().clearAutomation();
        windows.campus.clear();
        cancelActions();
    }

    private void cancelReturn() {
        clearCampusCheck();
        jump.cancel();
    }

    private void cancelActions() {
        lastOrdinaryWindow = -1;
        splash.stop();
        cancelReturn();
    }

    private void endCampusSession() {
        jump.endCampusSession();
        splash.endCampusSession();
    }

    private void resetSession() {
        generation++;
        lastOrdinaryWindow = -1;
        cancelReturn();
        jump.endCampusSession();
        splash.resetSession();
        windows.resetSession();
        screen.cancelPending();
        mainHandler.removeCallbacksAndMessages(null);
    }

    private void releaseSession() {
        resetSession();
        Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(ruleListener);
        screen.close(this);
    }

    private void disconnect() {
        releaseSession();
        BINDING.disconnect(this);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        disconnect();
        // 独立于本实例的任务队列，销毁后仍能检查重绑结果。
        Context app = getApplicationContext();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (!isConnected()) {
                Notify.warnDisabled(app);
            }
        }, 8000);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        disconnect();
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
        resetSession();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (BINDING.current() != this || event == null) {
            return;
        }
        final int type = event.getEventType();
        final long now = SystemClock.elapsedRealtime();
        try {
            CharSequence p = event.getPackageName();
            String pkg = p == null ? null : p.toString();
            CharSequence cls = event.getClassName();
            boolean auth = BlockEngine.isAuthPrompt(pkg, cls);
            if (auth || BlockEngine.isPaymentOrAuthWindow(pkg, cls)) {
                if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || !auth) {
                    if (pkg != null) windows.protect(pkg, event.getWindowId());
                    cancelActions();
                    windows.campus.clear();
                    // 授权与分身永不提交。仅已核实的应用敏感页可恢复归属。
                    if (!auth && type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                            && !screen.predatesWake(event.getEventTime())
                            && !WindowTracker.ignoredState(pkg, cls) && !BlockEngine.isExcluded(pkg)
                            && !isInputMethod(pkg) && matchesForeground(pkg, event.getWindowId(), RootUse.SENSITIVE_OWNER)) {
                        if (windows.campusForeground() && !BlockEngine.SPECIAL_PKG.equals(pkg)) endCampusSession();
                        windows.recoverOwner(pkg, now);
                    }
                }
                return;
            }
            if (screen.screenOff()) return;
            if (type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && !interactive()) {
                cancelActions();
                return;
            }
            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                if (!windows.protectedWindow()) handleClick(event, pkg, now);
                return;
            }
            if (screen.predatesWake(event.getEventTime())) return;
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && pkg != null) {
                queueCampusCheck(pkg, event.getWindowId(), now);
            }
            if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                onWindowsChanged(now);
            }
            if (pkg == null || screen.screenOff()) {
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                if (onWindowStateChanged(event, pkg, now)) {
                    return;
                }
            }
            splash.onEvent(pkg, now);
        } catch (Throwable t) {
            cancelActions();
            Log.w(TAG, "event handling error", t);
        }
    }

    private void handleClick(AccessibilityEvent event, String pkg, long now) {
        boolean adSource = false;
        AccessibilityNodeInfo source = event.getSource();
        if (source != null) {
            try {
                int window = event.getWindowId();
                if (window == source.getWindowId() && pkg != null && pkg.contentEquals(
                        String.valueOf(source.getPackageName())) && windows.jumpState().consumeEcho(
                        pkg, now, window, source.getViewIdResourceName())) return;
                adSource = windows.campusForeground() && isSpecial(pkg) && CampusAdPolicy.isAdSource(source);
            } finally {
                source.recycle();
            }
        }
        if (windows.onUserClick(pkg == null ? windows.currentPkg() : pkg, now, adSource)) {
            splash.userIntervened(pkg, event.getWindowId());
            clearCampusCheck();
            jump.onUserClick(pkg, now);
        }
    }

    /** 用系统 API 判断包名是不是输入法，避免硬编码各家输入法。 */
    @Override
    public boolean isInputMethod(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        if (imePackages == null) {
            Set<String> set = new HashSet<>();
            try {
                InputMethodManager imm =
                        (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) {
                    for (InputMethodInfo info : imm.getEnabledInputMethodList()) {
                        set.add(info.getPackageName());
                    }
                }
            } catch (Throwable ignored) {
            }
            imePackages = set;
        }
        if (imePackages.contains(pkg)) {
            return true;
        }
        // 部分 ROM 的输入法包名带厂商后缀（如 com.baidu.input → com.baidu.input_mi），
        // 系统 API 返回的可能是前者，这里做前缀兼容，避免把输入法切换当成跨应用冷启动。
        for (String p : imePackages) {
            if (pkg.startsWith(p + "_") || p.startsWith(pkg + "_")) {
                return true;
            }
        }
        return false;
    }

    private void onWindowsChanged(long now) {
        if (!windows.protectedWindow() && !screen.screenOff() && !jump.isActive() && windows.dueForProbe(now)) {
            probeForeground(false, now);
        }
    }

    private boolean probeUnlock() {
        if (BINDING.current() != this || !interactive() || jump.isActive()) {
            Log.d(TAG, "unlock waiting for interactive window");
            return false;
        }
        return probeForeground(true, SystemClock.elapsedRealtime());
    }

    /** 只探测活跃窗口。探测成功或已有开屏窗口时，解锁调度器可取消其余探测。 */
    private boolean probeForeground(boolean unlock, long eventAt) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            if (unlock) {
                Log.d(TAG, "unlock probe: root unavailable");
            }
            return false;
        }
        String fg;
        CharSequence cls;
        int window;
        try {
            window = root.getWindowId();
            CharSequence name = root.getPackageName();
            fg = name == null ? null : name.toString();
            cls = root.getClassName();
        } finally {
            root.recycle();
        }
        if (fg == null || isInputMethod(fg) || !BlockEngine.canAct(fg, fg, cls)
                || !focusedApplication(window) || !interactive()) {
            if (unlock) {
                Log.d(TAG, "unlock probe: invalid foreground or IME");
            }
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        if (unlock) {
            boolean wasProtected = windows.protectedWindow();
            WindowTracker.Probe result = windows.onUnlock(fg, cls, now,
                    wasProtected && !windows.sameProtectedWindow(window) && matchesForeground(fg, window, RootUse.ACTION));
            Log.d(TAG, "unlock probe " + fg + " result=" + result + " protectedBefore=" + wasProtected);
            if (result != WindowTracker.Probe.OPEN) {
                return result == WindowTracker.Probe.ALREADY_OPEN;
            }
            if (windows.campusForeground() && isSpecial(fg) && Prefs.bool(this, Prefs.K_JUMP, true)) {
                windows.campus.enter(now);
            }
        } else if (queueCampusCheck(fg, window, eventAt) || !windows.onWindowsChanged(fg, cls, now, splash.session())) {
            return false;
        }
        Log.d(TAG, (unlock ? "screen unlock" : "windows changed") + " -> reenter " + fg);
        openSplash(fg, now);
        return true;
    }

    // 某些 ROM 只发层级或内容变化。先等状态事件，再复查真实前台，不提交跨包来源。
    private String pendingCampusTarget;
    private int pendingCampusWindow = -1;
    private Runnable campusCheck;

    private void clearCampusCheck() {
        if (campusCheck != null) mainHandler.removeCallbacks(campusCheck);
        pendingCampusTarget = null;
        pendingCampusWindow = -1;
        campusCheck = null;
    }

    private boolean queueCampusCheck(String pkg, int window, long eventAt) {
        if (window < 0 || jump.isActive() || !windows.campusTarget(pkg) || !isSpecial(BlockEngine.SPECIAL_PKG)
                || windows.jumpState().isAbandoned(windows.currentPkg(), pkg)
                || windows.jumpState().hasRecentUserClick(windows.currentPkg(), eventAt)
                || !Prefs.bool(this, Prefs.K_JUMP, true)) {
            return false;
        }
        // 冷却内的层级证据既不能等到过期再补按，也不能落入通用补扫。
        if (windows.jumpState().inCooldown(windows.currentPkg(), eventAt)) return true;
        if (!pkg.equals(pendingCampusTarget) || window != pendingCampusWindow) {
            if (!interactive()) return false;
            clearCampusCheck();
            pendingCampusTarget = pkg;
            pendingCampusWindow = window;
            long token = generation;
            campusCheck = new Runnable() {
                @Override public void run() {
                    if (this != campusCheck || generation != token) return;
                    try {
                        checkCampusTarget(token, window, eventAt);
                    } catch (RuntimeException failure) {
                        Log.w(TAG, "campus check failed", failure);
                    }
                }
            };
            mainHandler.postDelayed(campusCheck, 250);
        }
        return true;
    }

    private void checkCampusTarget(long token, int expectedWindow, long eventAt) {
        String target = pendingCampusTarget;
        clearCampusCheck();
        if (target == null || BINDING.current() != this || jump.isActive() || !interactive()
                || !windows.campusTarget(target) || !isSpecial(BlockEngine.SPECIAL_PKG)) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (now < eventAt || now - eventAt >= BlockEngine.BLOCK_COOLDOWN_MS
                || windows.jumpState().hasRecentUserClick(target, now)) return;
        BlockEngine.Decision d = BlockEngine.onWindowSwitch(BlockEngine.SPECIAL_PKG, target,
                0, now, Prefs.bool(this, Prefs.K_JUMP, true), false, false, true,
                false, false, windows.jumpState());
        if (!d.block) {
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return;
        }
        int window;
        try {
            window = root.getWindowId();
            if (window != expectedWindow || !BlockEngine.canAct(target, String.valueOf(root.getPackageName()), root.getClassName())
                    || isInputMethod(target)) {
                return;
            }
        } finally {
            root.recycle();
        }
        if (generation != token || !canActJump() || jump.isActive() || !windows.campusTarget(target)
                || windows.jumpState().hasRecentUserClick(windows.currentPkg(), SystemClock.elapsedRealtime())) return;
        splash.campusRedirect();
        splash.stop();
        jump.start(BlockEngine.SPECIAL_PKG, target, d.reason, eventAt,
                windows.campusRetry(target, now, Prefs.bool(this, Prefs.K_SHAKE, true)), window);
    }

    private int lastOrdinaryWindow = -1;
    private String lastOrdinaryClass;
    private long lastOrdinaryAt;

    private boolean onWindowStateChanged(AccessibilityEvent event, String pkg, long now) {
        if (isInputMethod(pkg)) {
            cancelActions();
            return true;
        }
        CharSequence cls = event.getClassName();
        int window = event.getWindowId();
        if (WindowTracker.ignoredState(pkg, cls)) {
            jump.onIgnoredState(pkg, window);
            return true;
        }
        boolean landing = BlockEngine.SPECIAL_PKG.equals(pkg) && CampusGuard.named(cls, CampusGuard.LANDING);
        // 中转和落地先撤销触摸。开屏、首页等会改变窗口归属的事件则须先核实。
        boolean redirect = landing || (BlockEngine.SPECIAL_PKG.equals(pkg) && CampusGuard.named(cls, CampusGuard.RELAY))
                || CampusGuard.systemRelay(pkg, cls);
        if (redirect) splash.onCampusWindow(pkg, cls, window);
        boolean recovering = windows.jumpState().abandonedFrom(windows.currentPkg());
        boolean protectedBefore = windows.protectedWindow();
        boolean verified = protectedBefore || recovering || (landing && isSpecial(pkg));
        if (verified) {
            if (windows.sameProtectedWindow(window) || !matchesForeground(pkg, window, RootUse.OWNER)) return true;
            windows.protect(null);
            // 用户处理授权或选择了分身后，不能按旧来源立即拦截所选应用。
            if (protectedBefore && !pkg.equals(windows.currentPkg())) {
                if (windows.campusForeground()) endCampusSession();
                windows.recoverOwner(pkg, now);
                return true;
            }
            if (recovering && pkg.equals(windows.currentPkg()) && !landing) {
                windows.jumpState().clearAbandoned();
            }
        }
        if (jump.onWindowState(pkg, cls, window, now)) {
            return true;
        }
        // 分屏后台 Activity 也会发状态事件，不能据此把它当成下一次跳转的来源。
        if (!verified && !pkg.equals(windows.currentPkg()) && !BlockEngine.isExcluded(pkg)
                && !focusedApplication(window)) {
            if (windows.campusTarget(pkg)) splash.campusRedirect();
            cancelActions();
            return true;
        }
        if (!verified && pkg.equals(windows.currentPkg())) {
            // 普通窗口的重复状态只丢弃，不续期、不复用焦点。返回监控和敏感事件已优先处理。
            if (!windows.campusForeground() && window >= 0 && window == lastOrdinaryWindow
                    && lastOrdinaryClass.contentEquals(cls) && now >= lastOrdinaryAt
                    && now - lastOrdinaryAt < 120) return true;
            if (!matchesForeground(pkg, window, RootUse.OWNER)) return true;
        }
        WindowTracker.Options options = new WindowTracker.Options(
                Prefs.bool(this, Prefs.K_JUMP, true), Prefs.bool(this, Prefs.K_STRICT, false),
                Prefs.bool(this, Prefs.K_SHAKE, true), isSpecial(BlockEngine.SPECIAL_PKG));
        switch (windows.campusWindow(pkg, cls, window, now, options)) {
            case RELAY:
                Log.d(TAG, "campus ad relay window=" + window);
                return true;
            case LANDING:
                cancelActions();
                Log.d(TAG, "campus ad landing window=" + window);
                jump.startLanding(window, now);
                return true;
            case IGNORE_LANDING:
                splash.stop();
                return true;
            default:
                break;
        }
        // 已拦截的目标允许等待滞后的根，但不能仅凭旧焦点列表把未拦截的包提交为来源。
        WindowTracker.Change change = windows.onState(pkg, cls, now, splash.session(), options,
                () -> verified || matchesForeground(pkg, window, RootUse.STATE_OWNER));
        if (!redirect && change.action != WindowTracker.Action.IGNORE) splash.onCampusWindow(pkg, cls, window);
        if (change.action == WindowTracker.Action.KEEP && !windows.campusForeground()) {
            lastOrdinaryWindow = window;
            lastOrdinaryClass = cls.toString();
            lastOrdinaryAt = now;
        } else {
            lastOrdinaryWindow = -1;
        }
        if (change.action != WindowTracker.Action.IGNORE) {
            clearCampusCheck();
            if (BlockEngine.SPECIAL_PKG.equals(change.from) && !windows.campusForeground()) endCampusSession();
        }
        if (change.decision != null) {
            Log.d(TAG, "jump decision " + change.from + " -> " + pkg + " gap=" + change.gap
                    + " return=" + change.returning + " block=" + change.decision.block
                    + " reason=" + change.decision.reason);
        }
        switch (change.action) {
            case BLOCK:
                if (BlockEngine.SPECIAL_PKG.equals(change.from)) splash.campusRedirect();
                cancelActions();
                if (window < 0) return true;
                if (change.decision == BlockEngine.Decision.CAMPUS_REPEAT) {
                    jump.startRepeat(pkg, window, now);
                    return true;
                }
                jump.start(change.from, pkg, change.decision.reason, now,
                        options.enhanced && windows.campusRetry(pkg, now, options.shake), window);
                return true;
            case LEAVE:
                splash.stop();
                break;
            case START:
                openSplash(pkg, now);
                break;
            case IGNORE:
                return true;
            default:
                break;
        }
        return false;
    }

    private void openSplash(String pkg, long enterMs) {
        if (!Prefs.bool(this, Prefs.K_SKIP, true)) {
            splash.stop();
            return;
        }
        updateScreenSize();
        splash.start(pkg, enterMs, screenW, screenH);
    }

    // KeepAliveService 通过主线程注册传感器，微动不写入通用 JumpState。
    static void onCampusMotion(long now) {
        ClearScreenService service = BINDING.current();
        if (service != null && service.windows.campusForeground()
                && service.isSpecial(BlockEngine.SPECIAL_PKG)
                && !service.jump.isActive() && service.windows.campus.acceptsMotion(now)
                && Prefs.bool(service, Prefs.K_SHAKE, true) && service.canActJump()
                && service.windows.campus.recordMotion(now)) {
            Log.d(TAG, "campus motion guard");
        }
    }

    static void onShakeDetected(long now) {
        ClearScreenService service = BINDING.current();
        if (service == null) {
            return;
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            service.applyShake(now);
        } else {
            long token = service.generation;
            service.mainHandler.post(() -> {
                if (token == service.generation) service.applyShake(now);
            });
        }
    }

    private void applyShake(long now) {
        if (BINDING.current() == this && interactive()) {
            windows.onShake(now);
        }
    }

    @Override
    public boolean canActJump() {
        return BINDING.current() == this && interactive() && !windows.protectedWindow()
                && Prefs.bool(this, Prefs.K_JUMP, true);
    }

    @Override
    public boolean performBack() {
        return performGlobalAction(GLOBAL_ACTION_BACK);
    }

    @Override
    public void onJumpConfirmed(String from, String target, String reason, ShotFiles.Request shot, long now) {
        if (isSpecial(from)) {
            openSplash(from, now);
        }
        StatsRecorder.record(this, from, StatsDb.TYPE_JUMP, from.equals(target) ? reason : "自动返回", shot);
        hint(R.string.hint_jump, target, reason);
    }

    @Override
    public boolean canScan() {
        return BINDING.current() == this && !jump.isActive() && !windows.protectedWindow()
                && Prefs.bool(this, Prefs.K_SKIP, true) && interactive();
    }

    @Override
    public boolean dispatchTap(String pkg, int window, SplashScanner.Target target, Consumer<Boolean> result) {
        long token = generation;
        Path path = new Path();
        path.moveTo(target.x, target.y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 60)).build();
        long now = SystemClock.elapsedRealtime();
        boolean sent = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gesture) {
                if (generation == token && BINDING.current() == ClearScreenService.this) result.accept(true);
            }

            @Override
            public void onCancelled(GestureDescription gesture) {
                if (generation == token && BINDING.current() == ClearScreenService.this) result.accept(false);
            }
        }, mainHandler);
        if (sent && generation == token && BINDING.current() == this) {
            windows.onAutoClick(pkg, now, window, target.id);
            if (isSpecial(pkg)) {
                windows.campusAdInteraction(now);
            }
        }
        return sent;
    }

    @Override
    public void onSkipped(String pkg, ShotFiles.Request shot) {
        boolean enhanced = isSpecial(pkg);
        StatsRecorder.record(this, pkg, StatsDb.TYPE_SKIP, enhanced ? "校园广告关闭" : "跳过按钮", shot);
        hint(enhanced ? R.string.hint_campus : R.string.hint_skip, pkg, null);
    }

    @Override
    public boolean focusedApplication(int windowId) {
        // 切换时活动根可能仍是上一个窗口，再独立核对交互窗口和输入焦点。
        if (windowId < 0) return false;
        List<AccessibilityWindowInfo> list = getWindows();
        if (list == null) return false;
        try {
            boolean matched = false;
            for (AccessibilityWindowInfo w : list) {
                if (w == null) return false;
                if (w.getId() == windowId) {
                    if (matched || w.getType() != AccessibilityWindowInfo.TYPE_APPLICATION
                            || (Build.VERSION.SDK_INT >= 30 && w.getDisplayId() != 0)
                            || !w.isActive() || !w.isFocused()) return false;
                    matched = true;
                } else if (w.isActive() || w.isFocused()) {
                    return false;
                }
            }
            return matched;
        } finally {
            for (AccessibilityWindowInfo w : list) if (w != null) w.recycle();
        }
    }

    private enum RootUse { ACTION, OWNER, STATE_OWNER, SENSITIVE_OWNER }

    private boolean matchesForeground(String pkg, int window, RootUse use) {
        return interactive() && window >= 0 && matchesRoot(pkg, window, use)
                && focusedApplication(window) && interactive();
    }

    @Override
    public boolean stillActive(String pkg, int windowId) {
        return matchesRoot(pkg, windowId, RootUse.ACTION);
    }

    private boolean matchesRoot(String pkg, int windowId, RootUse use) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return false;
        }
        try {
            if (windowId < 0 || root.getWindowId() != windowId || root.getPackageName() == null
                    || !pkg.contentEquals(root.getPackageName()) || root.getClassName() == null
                    || root.getClassName().length() == 0 || BlockEngine.isAuthPrompt(pkg, root.getClassName())) {
                return false;
            }
            if (use == RootUse.SENSITIVE_OWNER) return true;
            // 排除应用只能提交已核实的普通归属。受保护状态的恢复仍仅对桌面例外。
            if ((use == RootUse.STATE_OWNER && BlockEngine.isExcluded(pkg))
                    || (use == RootUse.OWNER && BlockEngine.isLauncher(pkg))) {
                return !BlockEngine.isPaymentOrAuthWindow(pkg, root.getClassName());
            }
            return BlockEngine.canAct(pkg, pkg, root.getClassName()) && !SplashScanner.inputFocused(root);
        } finally {
            root.recycle();
        }
    }

    @Override
    public ShotFiles.Request testShot(String pkg) {
        if (!Prefs.bool(this, Prefs.K_TEST_MODE, false)
                || !ShotCapture.supported() || shotCapture == null) {
            return null;
        }
        return shotCapture.capture(pkg);
    }

    private void reloadRules() {
        try {
            List<Rule> rules = RuleStore.all(this);
            boolean campusEnabled = isSpecial(BlockEngine.SPECIAL_PKG);
            specialPkgs = RuleStore.specialPkgs(rules);
            if (campusEnabled && !isSpecial(BlockEngine.SPECIAL_PKG)) {
                windows.jumpState().clearCampusReturn();
                windows.campus.clear();
                if (windows.campusForeground()) cancelReturn();
            }
            splash.setRules(rules);
        } catch (Throwable t) {
            Log.w(TAG, "reload rules failed", t);
        }
    }

    /** 是否启用「应用专属增强」：只对规则页里白名单中的包名生效，其它应用完全不受影响。 */
    @Override
    public boolean isSpecial(String pkg) {
        return pkg != null && specialPkgs.contains(pkg);
    }

    private void hint(int message, String pkg, String reason) {
        if (!Prefs.bool(this, Prefs.K_HINT, false)) {
            return;
        }
        try {
            String name = AppLabel.name(this, pkg);
            Toast.makeText(this, getString(message, name, reason), Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

}
