package com.qingping.clean;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Path;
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
import android.widget.Toast;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;

/** 接收 Android 事件，协调窗口、开屏与跨包返回，并执行系统操作。 */
public class ClearScreenService extends AccessibilityService implements SplashController.Host {
    private static final String TAG = "QingPing";
    public static volatile boolean sConnected = false;

    private final WindowTracker windows = new WindowTracker();
    private final ScreenReceiver screen = new ScreenReceiver(this::cancelActions, this::probeUnlock);
    private JumpController jump;
    private Set<String> specialPkgs = new HashSet<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private Set<String> imePackages;   // 系统已启用输入法包名，懒加载
    private ShotCapture shotCapture;

    private final SplashController splash = new SplashController(this, mainHandler, SystemClock::elapsedRealtime);
    private final SharedPreferences.OnSharedPreferenceChangeListener ruleListener = (prefs, key) -> {
        if (!sConnected) {
            return;
        }
        if (Prefs.K_SKIP.equals(key) && !prefs.getBoolean(key, true)) {
            splash.stop();
        } else if (key == null || Prefs.K_RULES.equals(key)) {
            reloadRules();
        }
    };
    private int screenW = 1080;
    private int screenH = 1920;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        sConnected = true;
        shotCapture = new ShotCapture(this);
        RuleStore.ensureDefaultImageAdRule(this);
        RuleStore.ensureDefaultSpecialRule(this);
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

    private void cancelActions() {
        mainHandler.removeCallbacks(campusCheck);
        pendingCampusTarget = null;
        splash.stop();
        finishJump();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(ruleListener);
        sConnected = false;
        cancelActions();
        screen.clear();
        // 延迟确认：系统重绑服务时会短暂 unbind，避免误报
        new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!sConnected) {
                    Notify.warnDisabled(getApplicationContext());
                }
            }
        }, 8000);
        return super.onUnbind(intent);
    }

    @Override
    public void onDestroy() {
        Prefs.sp(this).unregisterOnSharedPreferenceChangeListener(ruleListener);
        sConnected = false;
        cancelActions();
        mainHandler.removeCallbacksAndMessages(null);
        screen.close(this);
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
        cancelActions();
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        final int type = event.getEventType();
        final long now = SystemClock.elapsedRealtime();
        try {
            CharSequence p = event.getPackageName();
            String pkg = p == null ? null : p.toString();
            if (BlockEngine.isAuthPrompt(pkg, event.getClassName())) {
                if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    windows.protect(pkg);
                    Log.d(TAG, "protected window " + pkg);
                    cancelActions();
                }
                return;
            }
            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                if (!windows.protectedWindow() && windows.campusForeground() && isSpecial(pkg)) {
                    AccessibilityNodeInfo source = event.getSource();
                    if (source != null) {
                        try {
                            if (CampusAdPolicy.isAdSource(source)) {
                                windows.campusAdInteraction(now);
                            }
                        } finally {
                            source.recycle();
                        }
                    }
                }
                if (!windows.protectedWindow() && now - BlockEngine.lastAutoClickMs >= BlockEngine.AUTO_CLICK_IGNORE_MS) {
                    BlockEngine.lastUserClickMs = now;
                    finishJump();
                }
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED && pkg != null) {
                queueCampusCheck(pkg);
            }
            if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                onWindowsChanged(now);
            }
            if (pkg == null || screen.screenOff()) {
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                boolean payment = BlockEngine.isPaymentOrAuthWindow(pkg, event.getClassName());
                windows.protect(payment ? pkg : null);
                if (payment) {
                    cancelActions();
                }
                if (onWindowStateChanged(event, pkg, now)) {
                    return;
                }
            }
            splash.onEvent(pkg, now);
        } catch (Throwable t) {
            Log.w(TAG, "event handling error", t);
        }
    }

    /** 用系统 API 判断包名是不是输入法，避免硬编码各家输入法。 */
    private boolean isInputMethod(String pkg) {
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
        if (!windows.protectedWindow() && !screen.screenOff() && jump == null && windows.dueForProbe(now)) {
            probeForeground(false);
        }
    }

    private boolean probeUnlock() {
        if (!sConnected || !interactive() || jump != null) {
            Log.d(TAG, "unlock waiting for interactive window");
            return false;
        }
        return probeForeground(true);
    }

    /** 只探测活跃窗口。探测成功或已有开屏窗口时，解锁调度器可取消其余探测。 */
    private boolean probeForeground(boolean unlock) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            if (unlock) {
                Log.d(TAG, "unlock probe: root unavailable");
            }
            return false;
        }
        String fg;
        CharSequence cls;
        try {
            CharSequence name = root.getPackageName();
            fg = name == null ? null : name.toString();
            cls = root.getClassName();
        } finally {
            root.recycle();
        }
        if (fg == null || isInputMethod(fg)) {
            if (unlock) {
                Log.d(TAG, "unlock probe: invalid foreground or IME");
            }
            return false;
        }
        long now = SystemClock.elapsedRealtime();
        if (unlock) {
            boolean wasProtected = windows.protectedWindow();
            WindowTracker.Probe result = windows.onUnlock(fg, cls, now);
            Log.d(TAG, "unlock probe " + fg + " result=" + result + " protectedBefore=" + wasProtected);
            if (result != WindowTracker.Probe.OPEN) {
                return result == WindowTracker.Probe.ALREADY_OPEN;
            }
        } else if (queueCampusCheck(fg) || !windows.onWindowsChanged(fg, cls, now, splash.session())) {
            return false;
        }
        Log.d(TAG, (unlock ? "screen unlock" : "windows changed") + " -> reenter " + fg);
        openSplash(fg, now);
        return true;
    }

    // 某些 ROM 只发层级或内容变化。先等状态事件，再复查真实前台，不提交跨包来源。
    private String pendingCampusTarget;

    private boolean queueCampusCheck(String pkg) {
        if (jump != null || !windows.campusTarget(pkg) || !isSpecial(BlockEngine.SPECIAL_PKG)
                || !Prefs.bool(this, Prefs.K_JUMP, true)) {
            return false;
        }
        if (!pkg.equals(pendingCampusTarget)) {
            mainHandler.removeCallbacks(campusCheck);
            pendingCampusTarget = pkg;
            mainHandler.postDelayed(campusCheck, 250);
        }
        return true;
    }

    private final Runnable campusCheck = () -> {
        String target = pendingCampusTarget;
        pendingCampusTarget = null;
        if (target == null || !sConnected || jump != null || !interactive()
                || !windows.campusTarget(target) || !isSpecial(BlockEngine.SPECIAL_PKG)) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        BlockEngine.Decision d = BlockEngine.onWindowSwitch(BlockEngine.SPECIAL_PKG, target,
                0, now, Prefs.bool(this, Prefs.K_JUMP, true), false, false, true);
        if (!d.block) {
            return;
        }
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return;
        }
        try {
            if (!BlockEngine.canAct(target, String.valueOf(root.getPackageName()), root.getClassName())
                    || isInputMethod(target)) {
                return;
            }
        } finally {
            root.recycle();
        }
        splash.stop();
        jump = new JumpController(BlockEngine.SPECIAL_PKG, target, d.reason, now);
        checkJump();
    };

    private boolean onWindowStateChanged(AccessibilityEvent event, String pkg, long now) {
        if (jump != null) {
            if (jump.target.equals(pkg)) {
                jump.remnant = true;
                return true;
            }
            if (jump.from.equals(pkg)) {
                jump.remnant = false;
                checkJump();
            } else if (!WindowTracker.systemUi(pkg)) {
                finishJump();
            }
        }
        if (isSpecial(pkg) && CampusAdPolicy.isLogin(pkg, event.getClassName())) {
            windows.protect(pkg);
            cancelActions();
            return true;
        }
        if (isInputMethod(pkg)) {
            cancelActions();
            return true;
        }
        WindowTracker.Options options = new WindowTracker.Options(
                Prefs.bool(this, Prefs.K_JUMP, true), Prefs.bool(this, Prefs.K_STRICT, false),
                Prefs.bool(this, Prefs.K_SHAKE, true), isSpecial(BlockEngine.SPECIAL_PKG));
        WindowTracker.Change change = windows.onState(pkg, event.getClassName(), now, splash.session(), options);
        if (change.action != WindowTracker.Action.IGNORE) {
            mainHandler.removeCallbacks(campusCheck);
            pendingCampusTarget = null;
        }
        if (change.decision != null) {
            Log.d(TAG, "jump decision " + change.from + " -> " + pkg + " gap=" + change.gap
                    + " return=" + change.returning + " block=" + change.decision.block
                    + " reason=" + change.decision.reason);
        }
        switch (change.action) {
            case BLOCK:
                cancelActions();
                jump = new JumpController(change.from, pkg, change.decision.reason, now);
                checkJump();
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

    private final Runnable jumpProbe = this::checkJump;

    private void finishJump() {
        mainHandler.removeCallbacks(jumpProbe);
        jump = null;
    }

    private void checkJump() {
        mainHandler.removeCallbacks(jumpProbe);
        JumpController current = jump;
        if (current == null || !sConnected || !interactive() || windows.protectedWindow()
                || !Prefs.bool(this, Prefs.K_JUMP, true)) {
            finishJump();
            return;
        }
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            String active = root == null || root.getPackageName() == null
                    ? null : root.getPackageName().toString();
            if (active != null && (!BlockEngine.canAct(active, active, root.getClassName())
                    || isInputMethod(active))) {
                finishJump();
                return;
            }
            long now = SystemClock.elapsedRealtime();
            switch (current.observe(now, active)) {
                case BACK:
                    if (current.shot == null) {
                        current.shot = testShot(current.from);
                    }
                    if (!stillActive(current.target, root.getWindowId())) {
                        finishJump();
                        return;
                    }
                    boolean ok = performGlobalAction(GLOBAL_ACTION_BACK);
                    BlockEngine.markBackAttempt(now);
                    current.dispatched(ok);
                    Log.d(TAG, "BACK " + current.target + " dispatched=" + ok);
                    break;
                case CONFIRM:
                    finishJump();
                    BlockEngine.markJumpBlocked(now);
                    if (isSpecial(current.from)) {
                        openSplash(current.from, now);
                    }
                    StatsRecorder.record(this, current.from, StatsDb.TYPE_JUMP, "自动返回", current.shot);
                    Log.d(TAG, "BACK confirmed " + current.target + " -> " + current.from);
                    hint("已拦截跳转：" + AppLabel.name(this, current.target) + "（" + current.reason + "）");
                    return;
                case CANCEL:
                    finishJump();
                    return;
                default:
                    break;
            }
            mainHandler.postDelayed(jumpProbe, 75);
        } catch (RuntimeException e) {
            finishJump();
            Log.w(TAG, "jump check failed", e);
        } finally {
            if (root != null) {
                root.recycle();
            }
        }
    }

    @Override
    public boolean canScan() {
        return sConnected && jump == null && !windows.protectedWindow()
                && Prefs.bool(this, Prefs.K_SKIP, true) && interactive();
    }

    @Override
    public boolean dispatchTap(String pkg, int x, int y, Consumer<Boolean> result) {
        Path path = new Path();
        path.moveTo(x, y);
        GestureDescription gesture = new GestureDescription.Builder()
                .addStroke(new GestureDescription.StrokeDescription(path, 0, 60)).build();
        long now = SystemClock.elapsedRealtime();
        boolean sent = dispatchGesture(gesture, new GestureResultCallback() {
            @Override
            public void onCompleted(GestureDescription gesture) {
                result.accept(true);
            }

            @Override
            public void onCancelled(GestureDescription gesture) {
                result.accept(false);
            }
        }, mainHandler);
        if (sent) {
            BlockEngine.lastAutoClickMs = now;
            if (isSpecial(pkg)) {
                windows.campusAdInteraction(now);
            }
        }
        return sent;
    }

    @Override
    public void onSkipped(String pkg, String shot) {
        boolean enhanced = isSpecial(pkg);
        StatsRecorder.record(this, pkg, StatsDb.TYPE_SKIP, enhanced ? "校园广告关闭" : "跳过按钮", shot);
        hint((enhanced ? "已关闭校园广告：" : "已跳过开屏广告：") + AppLabel.name(this, pkg));
    }

    @Override
    public boolean stillActive(String pkg, int windowId) {
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return false;
        }
        try {
            return root.getWindowId() == windowId && root.getPackageName() != null
                    && BlockEngine.canAct(pkg, root.getPackageName().toString(), root.getClassName())
                    && interactive();
        } finally {
            root.recycle();
        }
    }

    @Override
    public String testShot(String pkg) {
        if (!Prefs.bool(this, Prefs.K_TEST_MODE, false)
                || !ShotCapture.supported() || shotCapture == null) {
            return null;
        }
        String path = shotCapture.prepare(pkg);
        if (path != null) {
            shotCapture.capture(path);
        }
        return path;
    }

    private void reloadRules() {
        try {
            List<Rule> rules = RuleStore.all(this);
            specialPkgs = RuleStore.specialPkgs(rules);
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

    private void hint(String msg) {
        if (!Prefs.bool(this, Prefs.K_HINT, false)) {
            return;
        }
        try {
            Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
        } catch (Throwable ignored) {
        }
    }

}
