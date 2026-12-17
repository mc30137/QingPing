package com.qingping.clean;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Path;
import android.graphics.Rect;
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

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 连接 Android 事件、开屏会话、手势与跨包返回。 */
public class ClearScreenService extends AccessibilityService {
    private static final String TAG = "QingPing";
    public static volatile boolean sConnected = false;

    private static final long SKIP_COOLDOWN_MS = 3000;    // 成功点击后的冷却
    private final WindowTracker windows = new WindowTracker();
    private final ScreenReceiver screen = new ScreenReceiver(this::cancelActions, this::probeUnlock);
    private SplashSession session;
    private SplashScanner scanner;
    private SplashScanner.Target pendingButton;
    private JumpController jump;
    private Set<String> specialPkgs = new HashSet<>();
    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private Set<String> imePackages;   // 系统已启用输入法包名，懒加载
    private ShotCapture shotCapture;

    private List<Rule> rules = new ArrayList<>();
    private final SharedPreferences.OnSharedPreferenceChangeListener ruleListener = (prefs, key) -> {
        if (sConnected && (key == null || Prefs.K_RULES.equals(key))) {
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
        pollHandler.removeCallbacks(campusCheck);
        pendingCampusTarget = null;
        clearSession();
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
        pollHandler.removeCallbacksAndMessages(null);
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
                            if (SplashScanner.campusAdSource(source)) {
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
            // 先在 maybeSkip 内检查会话、包名与节流，再读取偏好设置。
            maybeSkip(pkg, now);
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
        } else if (queueCampusCheck(fg) || !windows.onWindowsChanged(fg, cls, now, session)) {
            return false;
        }
        Log.d(TAG, (unlock ? "screen unlock" : "windows changed") + " -> reenter " + fg);
        startSplashPoll(fg, now);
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
            pollHandler.removeCallbacks(campusCheck);
            pendingCampusTarget = pkg;
            pollHandler.postDelayed(campusCheck, 250);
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
        clearSession();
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
        if (isSpecial(pkg) && String.valueOf(event.getClassName()).contains("LoginActivity")) {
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
        WindowTracker.Change change = windows.onState(pkg, event.getClassName(), now, session, options);
        if (change.action != WindowTracker.Action.IGNORE) {
            pollHandler.removeCallbacks(campusCheck);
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
                clearSession();
                break;
            case START:
                startSplashPoll(pkg, now);
                break;
            case IGNORE:
                return true;
            default:
                break;
        }
        return false;
    }

    private void startSplashPoll(String pkg, long enterMs) {
        clearSession();
        if (!Prefs.bool(this, Prefs.K_SKIP, true)) {
            return;
        }
        updateScreenSize();
        session = new SplashSession(pkg, enterMs, isSpecial(pkg));
        scanner = new SplashScanner(session, rules, screenW, screenH);
        Log.d(TAG, "poll start " + pkg + " enter=" + enterMs);
        pollHandler.post(pollRunnable);
    }

    private void clearSession() {
        pollHandler.removeCallbacks(pollRunnable);
        pollHandler.removeCallbacks(confirmProbe);
        scanner = null;
        session = null;
        pendingButton = null;
    }

    private final Runnable pollRunnable = this::poll;

    private void poll() {
        SplashSession current = session;
        if (current == null || !sConnected) {
            return;
        }
        long now = SystemClock.elapsedRealtime();
        if (!current.expired(now)) {
            maybeSkip(current.pkg, now);
        }
        if (current != session) {
            return;
        }
        long delay = current.nextPollDelay(SystemClock.elapsedRealtime());
        if (delay >= 0) {
            pollHandler.postDelayed(pollRunnable, delay);
        }
    }

    private final Runnable jumpProbe = this::checkJump;

    private void finishJump() {
        pollHandler.removeCallbacks(jumpProbe);
        jump = null;
    }

    private void checkJump() {
        pollHandler.removeCallbacks(jumpProbe);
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
                        startSplashPoll(current.from, now);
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
            pollHandler.postDelayed(jumpProbe, 75);
        } catch (RuntimeException e) {
            finishJump();
            Log.w(TAG, "jump check failed", e);
        } finally {
            if (root != null) {
                root.recycle();
            }
        }
    }

    private boolean usable(AccessibilityNodeInfo root, String pkg) {
        return root != null && root.getPackageName() != null
                && BlockEngine.canAct(pkg, root.getPackageName().toString(), root.getClassName())
                && !BlockEngine.isNoSplashPkg(pkg) && !SplashScanner.inputFocused(root);
    }

    private final Runnable confirmProbe = () -> {
        if (session != null && session.pending()) {
            maybeSkip(session.pkg, SystemClock.elapsedRealtime());
        }
    };

    private void maybeSkip(String pkg, long now) {
        SplashSession current = session;
        if (current != null && current.confirmationExpired(now)) {
            // 失去前台或查询持续不可用时，不能在很久以后把缺失补记为成功。
            cancelTap(current, pendingButton);
        }
        if (current == null || !current.pkg.equals(pkg) || !sConnected || screen.screenOff()
                || windows.protectedWindow() || jump != null || current.busy()
                || (current.confirmedAt != 0 && now - current.confirmedAt < (current.special ? 600 : SKIP_COOLDOWN_MS))) {
            return;
        }
        if (current.expired(now)) {
            clearSession();
            return;
        }
        if (current.special != isSpecial(pkg)) {
            cancelActions();
            return;
        }
        if (!Prefs.bool(this, Prefs.K_SKIP, true) || !current.beginScan(now) || !interactive()) {
            return;
        }
        long startNs = System.nanoTime();
        long rootNs = startNs, focusNs = startNs, resultNs = 0;
        boolean queried = false;
        boolean found = false;
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            rootNs = focusNs = System.nanoTime();
            if (!current.pending() && rootNs - startNs >= SplashScanner.SCAN_NS) {
                return;
            }
            boolean ready = usable(root, pkg);
            focusNs = System.nanoTime();
            if (!ready) {
                current.observe(now, false, false);
                return;
            }
            SplashScanner.Target hit;
            queried = true;
            if (pendingButton == null) {
                hit = scanner.find(root, now, startNs);
            } else {
                SplashScanner.Presence status = scanner.recheck(root, now, pendingButton);
                if (status == SplashScanner.Presence.MOVED || status == SplashScanner.Presence.UNKNOWN) {
                    Log.d(TAG, "button changed " + pkg + " status=" + status);
                    cancelTap(current, pendingButton);
                    return;
                }
                hit = status == SplashScanner.Presence.PRESENT ? pendingButton : null;
            }
            found = hit != null;
            resultNs = System.nanoTime();
            if (hit != null && hit.coordinate) {
                tap(current, root, hit);
                return;
            }
            switch (current.observe(now, true, hit != null)) {
                case TAP:
                    tap(current, root, hit);
                    break;
                case CONFIRM:
                    pendingButton = null;
                    StatsRecorder.record(this, pkg, StatsDb.TYPE_SKIP,
                            current.special ? "校园广告关闭" : "跳过按钮", current.shot);
                    current.shot = null;
                    Log.d(TAG, "SKIPPED " + pkg + " confirmed");
                    hint((current.special ? "已关闭校园广告：" : "已跳过开屏广告：") + AppLabel.name(this, pkg));
                    break;
                case STOP:
                    current.suppress(pendingButton);
                    pendingButton = null;
                    break;
                case WAIT:
                    if (current.pending() && hit == null) {
                        pollHandler.removeCallbacks(confirmProbe);
                        pollHandler.postDelayed(confirmProbe, 160);
                    }
                    break;
                default:
                    break;
            }
        } catch (RuntimeException e) {
            current.observe(now, false, false);
            Log.w(TAG, "scan unavailable", e);
        } finally {
            if (root != null) {
                root.recycle();
            }
            long endNs = System.nanoTime();
            if (resultNs == 0) {
                resultNs = endNs;
            }
            current.endScan(SystemClock.elapsedRealtime());
            Log.d(TAG, "scan " + pkg + " hit=" + found + " cost=" + (resultNs - startNs) / 1000000
                    + "ms rootMs=" + (rootNs - startNs) / 1000000
                    + " focusMs=" + (focusNs - rootNs) / 1000000
                    + " searchMs=" + (resultNs - focusNs) / 1000000
                    + " totalMs=" + (endNs - startNs) / 1000000
                    + (queried && scanner != null ? " queries=" + scanner.queries()
                    + " nodes=" + scanner.visitedNodes() + " fallbackMs=" + scanner.fallbackMs()
                    + " incomplete=" + scanner.incomplete() : " skipped=true"));
        }
    }

    /** 兜底遍历可能跨越窗口切换，最后一刻重新验证包名、窗口、焦点与坐标。 */
    private void tap(SplashSession current, AccessibilityNodeInfo scanned, SplashScanner.Target hit) {
        int windowId = scanned.getWindowId();
        int children = scanned.getChildCount();
        Rect original = new Rect();
        scanned.getBoundsInScreen(original);
        AccessibilityNodeInfo active = getRootInActiveWindow();
        if (active == null) {
            return;
        }
        try {
            if (active.getWindowId() != windowId || !active.refresh() || !usable(active, current.pkg)
                    || !interactive()) {
                return;
            }
            Rect bounds = new Rect();
            active.getBoundsInScreen(bounds);
            boolean verifiable = !hit.coordinate;
            if (verifiable) {
                hit = scanner.verify(active, hit);
                if (hit == null) {
                    return;
                }
            } else if (children != active.getChildCount() || !original.equals(bounds)
                    || !scanner.safeCoordinate(active, hit)) {
                return;
            }
            if (!bounds.contains(hit.x, hit.y) || hit.x < 0 || hit.x >= screenW
                    || hit.y < 0 || hit.y >= screenH) {
                return;
            }
            if (current.shot == null && verifiable) {
                current.shot = testShot(current.pkg);
            }
            if (!stillActive(current.pkg, windowId)) {
                return;
            }
            Path path = new Path();
            path.moveTo(hit.x, hit.y);
            GestureDescription gesture = new GestureDescription.Builder()
                    .addStroke(new GestureDescription.StrokeDescription(path, 0, 60)).build();
            long now = SystemClock.elapsedRealtime();
            final SplashScanner.Target dispatched = hit;
            current.dispatched(now, !verifiable);
            GestureResultCallback callback = new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gesture) {
                    if (session == current && verifiable && pendingButton == dispatched) {
                        current.completed(true);
                        pollHandler.removeCallbacks(confirmProbe);
                        pollHandler.postDelayed(confirmProbe, 150);
                    }
                }

                @Override
                public void onCancelled(GestureDescription gesture) {
                    if (pendingButton == dispatched) {
                        cancelTap(current, dispatched);
                    }
                }
            };
            try {
                if (!dispatchGesture(gesture, callback, pollHandler)) {
                    cancelTap(current, dispatched);
                    return;
                }
            } catch (RuntimeException failure) {
                cancelTap(current, dispatched);
                throw failure;
            }
            BlockEngine.lastAutoClickMs = now;
            if (current.special) {
                windows.campusAdInteraction(now);
            }
            if (verifiable) {
                pendingButton = hit;
            }
            Log.d(TAG, "gesture " + current.pkg + " at " + hit.x + "," + hit.y
                    + (current.special ? " campusId=" + hit.id : "")
                    + " coordinate=" + hit.coordinate + " verify=" + verifiable);
        } finally {
            active.recycle();
        }
    }

    private void cancelTap(SplashSession current, SplashScanner.Target target) {
        if (current != session) {
            return;
        }
        current.cancelButton(target);
        pollHandler.removeCallbacks(confirmProbe);
        pendingButton = null;
    }

    private boolean stillActive(String pkg, int windowId) {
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

    private String testShot(String pkg) {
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
            rules = RuleStore.all(this);
            specialPkgs = RuleStore.specialPkgs(rules);
            if (session != null && session.special != isSpecial(session.pkg)) {
                clearSession();
            } else if (session != null) {
                scanner = new SplashScanner(session, rules, screenW, screenH);
            }
        } catch (Throwable t) {
            Log.w(TAG, "reload rules failed", t);
        }
    }

    /** 是否启用「应用专属增强」：只对规则页里白名单中的包名生效，其它应用完全不受影响。 */
    private boolean isSpecial(String pkg) {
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
