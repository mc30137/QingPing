package com.qingping.clean;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.app.KeyguardManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Path;
import android.graphics.Rect;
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
import android.widget.Toast;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 连接 Android 事件、开屏会话、手势与跨包返回。 */
public class ClearScreenService extends AccessibilityService {
    private static final String TAG = "QingPing";
    public static volatile boolean sConnected = false;

    private static final long SCAN_INTERVAL_MS = 120;     // 同一包名两次扫描的最小间隔
    private static final long SPLASH_WINDOW_MS = 12000;   // 热启动广告可能延迟数秒才出现
    private static final long SPECIAL_WINDOW_MS = 300000; // 专属增强应用：启动后 5 分钟内持续防护
    private static final long SKIP_COOLDOWN_MS = 3000;    // 成功点击后的冷却
    private static final long RULES_TTL_MS = 10000;       // 规则最多 10 秒后重新加载
    // 熄屏后解锁：前台 App 与窗口层级都没变，系统不会发任何窗口事件，
    // 只能靠屏幕广播补一个开屏窗口。B 站这类「离开一会儿回来弹广告」就属于此。
    private static final long MIN_SCREEN_OFF_MS = 20000;  // 熄屏不足 20 秒不触发，避免频繁亮屏误触
    private static final long UNLOCK_DEDUP_MS = 10000;    // 同一次解锁只处理一次
    private static final long[] UNLOCK_PROBE_MS = {400, 1000, 1800, 2800, 4200};
    /** 开屏期主动扫描的时间表（相对进入窗口的毫秒数），前密后疏覆盖异步渲染 */
    private static final long[] SPLASH_POLL_MS =
            {0, 130, 280, 450, 650, 900, 1200, 1600, 2100, 2800, 3700, 4700, 5600,
                    6800, 8000, 9500, 11000};

    // 跳转防护独立于开屏点击开关。一次只允许一个前台扫描会话。
    private final Map<String, Long> windowEnter = new HashMap<>();
    private SplashSession session;
    private SplashScanner.Target pendingButton;
    private JumpController jump;
    private boolean protectedWindow;
    private boolean screenOff;
    private Set<String> specialPkgs = new HashSet<>();
    private final Handler pollHandler = new Handler(Looper.getMainLooper());
    private final Handler unlockHandler = new Handler(Looper.getMainLooper());

    private long screenOffAt;          // 最近一次熄屏时刻
    private long handledUnlockAt;      // 最近一次已处理的解锁，用于去重
    private boolean screenReceiverRegistered;

    private boolean polling;
    private String pollPkg;
    private long pollEnter;
    private int pollIndex;
    private long lastWinCheckAt;
    private Set<String> imePackages;   // 系统已启用输入法包名，懒加载
    private ShotCapture shotCapture;

    private List<Rule> rules = new ArrayList<>();
    private long rulesLoadedAt = 0;
    private String lastPkg;
    private long lastWindowAt;
    private String prevPkg;
    private long prevPkgSwitchAt;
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
        updateScreenSize();
        registerScreenReceiver();
        Notify.cancelAlert(this);
        Notify.refreshGuard(this);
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
        return !screenOff && power != null && power.isInteractive()
                && keyguard != null && !keyguard.isKeyguardLocked();
    }

    private void cancelActions() {
        stopSplashPoll();
        session = null;
        pendingButton = null;
        finishJump();
    }

    @Override
    public boolean onUnbind(Intent intent) {
        sConnected = false;
        cancelActions();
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
        sConnected = false;
        cancelActions();
        pollHandler.removeCallbacksAndMessages(null);
        unlockHandler.removeCallbacksAndMessages(null);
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
            if (isAuthPrompt(pkg, event.getClassName())) {
                if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    protectedWindow = true;
                    cancelActions();
                }
                return;
            }
            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                if (!protectedWindow && now - BlockEngine.lastAutoClickMs >= BlockEngine.AUTO_CLICK_IGNORE_MS) {
                    BlockEngine.lastUserClickMs = now;
                    finishJump();
                }
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                onWindowsChanged(now);
            }
            if (pkg == null || screenOff) {
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                boolean payment = BlockEngine.isPaymentOrAuthWindow(pkg, event.getClassName());
                protectedWindow = payment;
                if (payment) {
                    cancelActions();
                }
                if (onWindowStateChanged(event, pkg, now)) {
                    return;   // 刚执行了返回，别再对广告落地页做跳过扫描
                }
            }
            if (Prefs.bool(this, Prefs.K_SKIP, true)
                    && !BlockEngine.isNoSplashPkg(pkg)
                    && !BlockEngine.isExcluded(pkg)) {
                maybeSkip(pkg, now);
            }
        } catch (Throwable t) {
            Log.w(TAG, "event handling error", t);
        }
    }

    /** 系统界面 / 桌面窗口不算「进入一个应用」，不能启动开屏轮询。 */
    private static boolean isSystemUi(String pkg) {
        if (pkg == null || pkg.isEmpty()) {
            return false;
        }
        String p = pkg.toLowerCase();
        return p.contains("systemui") || p.startsWith("miui.")
                || p.startsWith("com.miui.") || p.contains("launcher");
    }

    /** 判定收敛在纯 Java 的 BlockEngine，便于单独编译推演与验证。 */
    private static boolean isAuthPrompt(String pkg, CharSequence className) {
        return BlockEngine.isAuthPrompt(pkg, className);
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

    /**
     * v1.6：部分 ROM 从后台切回应用时只发 TYPE_WINDOWS_CHANGED（窗口层级变化），
     * 不发 TYPE_WINDOW_STATE_CHANGED。v1.3 时任何窗口事件都会刷新进入时间，所以能拦到
     * 热启动广告；v1.4 起只在跨应用切换时刷新，这类切回便完全不扫描。
     * 这里识别前台包名并重新开启一个开屏窗口，恢复热启动拦截；防误触仍由
     * 聚焦输入框探测、完全匹配文字规则、位置约束、输入法停止轮询四层承担。
     */
    private void onWindowsChanged(long now) {
        if (protectedWindow || screenOff || jump != null || now - lastWinCheckAt < 250) {
            return;   // 窗口动画期间该事件非常密集，节流
        }
        lastWinCheckAt = now;
        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return;
        }
        CharSequence rp;
        try {
            rp = root.getPackageName();
        } finally {
            root.recycle();
        }
        if (rp == null) {
            return;
        }
        String fg = rp.toString();
        if (fg.isEmpty() || "null".equals(fg) || isInputMethod(fg) || isInputMethod(lastPkg)
                || isAuthPrompt(fg, null) || BlockEngine.isExcluded(fg)
                || BlockEngine.isNoSplashPkg(fg)) {
            return;   // 权限授权弹窗、系统服务或无开屏应用出现时不刷新开屏窗口
        }
        // 下拉通知栏 / 回到桌面时活跃窗口属于 SystemUI 或 Launcher，不是目标应用
        if (isSystemUi(fg)) {
            return;
        }
        if (lastPkg != null && isInSplashGuard(lastPkg, now) && BlockEngine.isSplashAdTarget(fg)) {
            // 开屏期跨包跳向广告目标：留给 TYPE_WINDOW_STATE_CHANGED 统一拦截，这里不抢先为广告落地页启动轮询
            return;
        }
        boolean returning = BlockEngine.isCallerReturn(lastPkg, fg, prevPkg, now - prevPkgSwitchAt);
        if (BlockEngine.suppressReturnScan(lastPkg, returning, false)) {
            return;   // 从微信支付/支付宝/系统服务弹窗返回原商户应用，不算重新冷启动
        }
        Long lastEnter = windowEnter.get(fg);
        if (session != null && session.pkg.equals(fg) && now - session.enter < SPLASH_WINDOW_MS) {
            return;
        }
        if (lastEnter != null && now - lastEnter < 1500) {
            return;   // WINDOW_STATE_CHANGED 刚刚已经开过窗口，避免重复重启轮询
        }
        boolean appChanged = lastPkg != null && !lastPkg.equals(fg);
        long idle = now - lastWindowAt;
        if (!appChanged) {
            return;   // 应用内普通窗口变化（如收银台底部弹窗、搜索框、对话框）绝不算重新进入应用
        }
        // 只刷新开屏窗口，绝不改 lastPkg / lastWindowAt：这两个字段属于跨包跳转
        // 判定的状态机。若在这里抢先更新，随后到达的 WINDOW_STATE_CHANGED 会把
        // from 算成新应用，跨包跳转被误判成「同一应用」，广告跳转就拦不住了。
        openWindow(fg, now);
        Log.d(TAG, "windows changed -> reenter " + fg
                + " appChanged=" + appChanged + " idle=" + idle);
        if (Prefs.bool(this, Prefs.K_SKIP, true)) {
            startSplashPoll(fg, now);
        }
    }

    // ---------- 熄屏后解锁：补一个开屏扫描窗口 ----------
    //
    // 从桌面切回应用至少会发窗口层级变化；但「熄屏 → 解锁回到原来那个 App」时，
    // 前台包名、Activity 栈、窗口层级全都没变，系统不发任何窗口事件，
    // 只靠 onWindowStateChanged / onWindowsChanged 永远不会开启扫描窗口。
    // B 站这类「离开一会儿回来弹开屏广告」正是这种路径，必须用屏幕广播补齐。

    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (intent == null) {
                return;
            }
            String action = intent.getAction();
            long now = SystemClock.elapsedRealtime();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenOff = true;
                cancelActions();
                unlockHandler.removeCallbacks(unlockFallback);
                screenOffAt = now;
                unlockHandler.removeCallbacks(unlockProbe);
                Log.d(TAG, "screen off");
            } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                screenOff = false;
                Log.d(TAG, "user present");
                triggerUnlockScan();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
                screenOff = false;
                Log.d(TAG, "screen on");
                // 个别 ROM 不发 USER_PRESENT，6 秒后兜底触发一次（内部仍校验熄屏时长与去重）
                unlockHandler.postDelayed(unlockFallback, 6000);
            }
        }
    };

    private void registerScreenReceiver() {
        if (screenReceiverRegistered) {
            return;
        }
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_SCREEN_OFF);
        f.addAction(Intent.ACTION_SCREEN_ON);
        f.addAction(Intent.ACTION_USER_PRESENT);
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(screenReceiver, f, Context.RECEIVER_NOT_EXPORTED);
            } else {
                registerReceiver(screenReceiver, f);
            }
            screenReceiverRegistered = true;
            Log.d(TAG, "screen receiver registered");
        } catch (Throwable t) {
            Log.w(TAG, "register screen receiver failed", t);
        }
    }

    private final Runnable unlockFallback = new Runnable() {
        @Override
        public void run() {
            triggerUnlockScan();
        }
    };

    private void triggerUnlockScan() {
        long now = SystemClock.elapsedRealtime();
        long offFor = screenOffAt == 0 ? -1 : now - screenOffAt;
        // screenOffAt == 0 表示服务在熄屏期间被回收后重连，拿不到熄屏时刻。
        // 此时依然扫描：收到 USER_PRESENT 本身就是「刚解锁」的可靠信号。
        if (screenOffAt != 0 && offFor < MIN_SCREEN_OFF_MS) {
            Log.d(TAG, "unlock scan ignored offFor=" + offFor);
            return;
        }
        if (now - handledUnlockAt < UNLOCK_DEDUP_MS) {
            return;   // SCREEN_ON 与 USER_PRESENT 属于同一次解锁，只处理一次
        }
        handledUnlockAt = now;
        screenOffAt = 0;
        Log.d(TAG, "unlock scan start offFor=" + offFor);
        unlockHandler.removeCallbacks(unlockProbe);
        for (long d : UNLOCK_PROBE_MS) {
            unlockHandler.postDelayed(unlockProbe, d);
        }
    }

    /** 解锁后 Keyguard 消失、目标 Activity resume 都需要时间，因此多次探测前台包名。 */
    private final Runnable unlockProbe = new Runnable() {
        @Override
        public void run() {
            if (!sConnected || !interactive() || protectedWindow || jump != null) {
                return;
            }
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) {
                Log.d(TAG, "unlock probe: root null");
                return;
            }
            String fg;
            try {
                CharSequence p = root.getPackageName();
                fg = p == null ? null : p.toString();
            } finally {
                root.recycle();
            }
            if (fg == null || fg.isEmpty() || isSystemUi(fg) || isInputMethod(fg)
                    || isAuthPrompt(fg, null) || BlockEngine.isExcluded(fg)
                    || BlockEngine.isNoSplashPkg(fg)) {
                Log.d(TAG, "unlock probe skip fg=" + fg);
                return;
            }
            long now = SystemClock.elapsedRealtime();
            Long last = windowEnter.get(fg);
            if (last != null
                    && now - last < UNLOCK_PROBE_MS[UNLOCK_PROBE_MS.length - 1] + 1500) {
                Log.d(TAG, "unlock probe already armed " + fg + " delta=" + (now - last));
                return;
            }
            // 只开扫描窗口，绝不改 lastPkg / lastWindowAt：那两个字段属于跨包跳转状态机，
            // 在这里抢先更新会把随后到达的窗口事件判成「同一应用」，广告跳转就拦不住了。
            openWindow(fg, now);
            Log.d(TAG, "screen unlock -> reenter " + fg);
            if (Prefs.bool(ClearScreenService.this, Prefs.K_SKIP, true)) {
                startSplashPoll(fg, now);
            }
        }
    };

    /**
     * 判断源应用是否仍处于开屏跳转防护期内（未超 7s 且未早停）
     */
    private boolean isInSplashGuard(String from, long now) {
        if (from == null) {
            return false;
        }
        Long enter = windowEnter.get(from);
        if (enter == null) {
            return false;
        }
        long elapsed = now - enter;
        if (elapsed < 0 || elapsed > BlockEngine.SPLASH_JUMP_GUARD_MS) {
            return false;
        }
        return session == null || !session.pkg.equals(from) || session.confirmedAt < enter
                || now - session.confirmedAt <= BlockEngine.POST_SKIP_GRACE_MS;
    }

    private void openWindow(String pkg, long now) {
        windowEnter.entrySet().removeIf(e -> now - e.getValue() > SPECIAL_WINDOW_MS);
        windowEnter.put(pkg, now);
    }

    /** @return 是否执行了跳转拦截 */
    private boolean onWindowStateChanged(AccessibilityEvent event, String pkg, long now) {
        if (jump != null) {
            if (jump.target.equals(pkg)) {
                jump.remnant = true;
                return true;
            }
            if (jump.from.equals(pkg)) {
                jump.remnant = false;
                checkJump();
            } else if (!isSystemUi(pkg)) {
                finishJump();
            }
        }

        // 输入法弹出/收起：直接停止轮询，绝不更新 lastPkg 状态机，避免切断真实应用的跨包链条
        if (isInputMethod(pkg)) {
            cancelActions();
            return false;
        }

        CharSequence c = event.getClassName();
        String cls = c == null ? "" : c.toString();
        // Toast / 瞬态系统浮层（如动态岛/胶囊插件）不参与「跨应用跳转判定」，不破坏 lastPkg 状态机
        if (pkg.toLowerCase().contains("systemui")
                || cls.startsWith("android.widget.") || cls.startsWith("android.view.")
                || cls.contains("Toast")) {
            return false;
        }

        String from = lastPkg;
        boolean sameApp = from != null && from.equals(pkg);
        boolean paymentWindow = BlockEngine.isPaymentOrAuthWindow(pkg, c);
        boolean callerReturn = paymentWindow
                || BlockEngine.isCallerReturn(from, pkg, prevPkg, now - prevPkgSwitchAt);

        // 跨应用跳转判定：必须在刷新 windowEnter、startSplashPoll 以及更新 lastPkg 之前执行！
        if (!sameApp && from != null) {
            long gap = now - lastWindowAt;
            boolean inSplash = isInSplashGuard(from, now);
            Long srcEnter = windowEnter.get(from);
            // 只在「从专属应用跳出去」时严格拦截
            boolean specialActive = isSpecial(from)
                    && srcEnter != null && now - srcEnter < SPECIAL_WINDOW_MS;

            BlockEngine.Decision d = BlockEngine.onWindowSwitch(from, pkg, gap, now,
                    Prefs.bool(this, Prefs.K_JUMP, true),
                    Prefs.bool(this, Prefs.K_STRICT, false),
                    Prefs.bool(this, Prefs.K_SHAKE, true),
                    specialActive,
                    inSplash,
                    callerReturn);
            Log.d(TAG, "jump decision " + from + " -> " + pkg + " gap=" + gap
                    + " inSplash=" + inSplash + " special=" + specialActive
                    + " return=" + callerReturn
                    + " block=" + d.block + " reason=" + d.reason);

            if (d.block) {
                cancelActions();
                jump = new JumpController(from, pkg, d.reason, now);
                checkJump();
                return true;
            }
        }

        if (!sameApp && session != null && !session.pkg.equals(pkg)) {
            stopSplashPoll();
            session = null;
            pendingButton = null;
        }

        // 未拦截跳转（包括同一个 App 内部切页面，或者从桌面正常打开一个 App）
        if (BlockEngine.isLauncher(pkg)) {
            prevPkg = null;
            prevPkgSwitchAt = 0;
        } else if (!sameApp && from != null && !isSystemUi(from) && !BlockEngine.isExcluded(from)) {
            prevPkg = from;
            prevPkgSwitchAt = now;
        }
        lastPkg = pkg;
        lastWindowAt = now;

        // 只在「跨应用进入一个新应用」时启动开屏轮询。应用内切 Activity、输入法、支付回调与从支付页返回商户应用都不算开屏
        if (!sameApp && !BlockEngine.suppressReturnScan(from, callerReturn, paymentWindow)
                && !BlockEngine.isNoSplashPkg(pkg)
                && !isSystemUi(pkg)
                && !isAuthPrompt(pkg, event.getClassName())
                && !BlockEngine.isExcluded(pkg)
                && (session == null || !session.pkg.equals(pkg) || now - session.enter >= SPLASH_WINDOW_MS)) {
            openWindow(pkg, now);
            Log.d(TAG, "window enter " + pkg + " enter=" + now);
            if (Prefs.bool(this, Prefs.K_SKIP, true)) {
                startSplashPoll(pkg, now);
            }
        }

        return false;
    }

    /** 主动轮询：广告 SDK 异步渲染跳过按钮时，窗口事件早已结束，必须自己定时再扫。 */
    private void startSplashPoll(String pkg, long enterMs) {
        if (polling && pkg.equals(pollPkg) && enterMs == pollEnter) {
            return;   // 同一次开屏，保持原有轮询节奏
        }
        pollHandler.removeCallbacks(pollRunnable);
        pollHandler.removeCallbacks(confirmProbe);
        if (enterMs - rulesLoadedAt > RULES_TTL_MS) {
            reloadRules();
        }
        updateScreenSize();
        session = new SplashSession(pkg, enterMs, isSpecial(pkg));
        pendingButton = null;
        polling = true;
        pollPkg = pkg;
        pollEnter = enterMs;
        pollIndex = 0;
        Log.d(TAG, "poll start " + pkg + " enter=" + enterMs);
        pollHandler.post(pollRunnable);
    }

    private void stopSplashPoll() {
        polling = false;
        pollHandler.removeCallbacks(confirmProbe);
        pollHandler.removeCallbacks(pollRunnable);
    }

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!polling || !sConnected || pollPkg == null) {
                return;
            }
            long now = SystemClock.elapsedRealtime();
            long elapsed = now - pollEnter;
            boolean special = isSpecial(pollPkg);
            long windowMs = special ? SPECIAL_WINDOW_MS : SPLASH_WINDOW_MS;
            if (elapsed > windowMs) {
                stopSplashPoll();
                return;
            }
            try {
                maybeSkip(pollPkg, now);
            } catch (Throwable t) {
                Log.w(TAG, "poll scan failed", t);
            }
            if (!polling || session == null || session.finished()) {
                stopSplashPoll();
                return;
            }
            long target;
            if (pollIndex < SPLASH_POLL_MS.length) {
                target = SPLASH_POLL_MS[pollIndex++];
            } else if (special) {
                // 专属应用：时间表跑完后继续每秒扫一次，覆盖使用过程中随时弹出的插屏广告
                target = elapsed + 1000;
            } else {
                stopSplashPoll();
                return;
            }
            long delay = Math.max(80, target - elapsed);
            pollHandler.postDelayed(this, delay);
        }
    };

    private final Runnable jumpProbe = this::checkJump;

    private void finishJump() {
        pollHandler.removeCallbacks(jumpProbe);
        jump = null;
    }

    private void checkJump() {
        pollHandler.removeCallbacks(jumpProbe);
        JumpController current = jump;
        if (current == null || !sConnected || !interactive() || protectedWindow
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
                    StatsDb.get(this).record(current.from, StatsDb.TYPE_JUMP, "自动返回", current.shot);
                    Log.d(TAG, "BACK confirmed " + current.target + " -> " + current.from);
                    hint("已拦截跳转：" + AppLabel.name(this, current.target) + "（" + current.reason + "）");
                    Notify.refreshGuard(this);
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
        if (current == null || !current.pkg.equals(pkg) || !sConnected || screenOff
                || protectedWindow || jump != null || current.busy()
                || now - current.lastScan < SCAN_INTERVAL_MS
                || !Prefs.bool(this, Prefs.K_SKIP, true) || !interactive()
                || (current.confirmedAt != 0 && now - current.confirmedAt < SKIP_COOLDOWN_MS)) {
            return;
        }
        if (now - rulesLoadedAt > RULES_TTL_MS) {
            reloadRules();
        }
        if (now - current.enter > (current.special ? SPECIAL_WINDOW_MS : SPLASH_WINDOW_MS)
                || current.special != isSpecial(pkg)) {
            cancelActions();
            return;
        }
        current.lastScan = now;
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (!usable(root, pkg)) {
                current.observe(now, false, false);
                return;
            }
            SplashScanner scanner = new SplashScanner(current, rules, screenW, screenH);
            SplashScanner.Target hit = scanner.find(root, now, pendingButton);
            Log.d(TAG, "scan " + pkg + " hit=" + (hit != null) + " cost="
                    + (SystemClock.elapsedRealtime() - now) + "ms");
            if (hit != null && hit.coordinate) {
                tap(current, root, hit);
                return;
            }
            if (pendingButton != null && hit != null && !pendingButton.sameButton(hit)) {
                // 出现不同按钮，不能用它替代上次目标或推断成功。
                cancelActions();
                return;
            }
            switch (current.observe(now, true, hit != null)) {
                case TAP:
                    tap(current, root, hit);
                    break;
                case CONFIRM:
                    pendingButton = null;
                    StatsDb.get(this).record(pkg, StatsDb.TYPE_SKIP, "跳过按钮", current.shot);
                    current.shot = null;
                    Log.d(TAG, "SKIPPED " + pkg + " confirmed");
                    hint("已跳过开屏广告：" + AppLabel.name(this, pkg));
                    Notify.refreshGuard(this);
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
            SplashScanner scanner = new SplashScanner(current, rules, screenW, screenH);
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
            current.dispatched(now, !verifiable);
            GestureResultCallback callback = new GestureResultCallback() {
                @Override
                public void onCompleted(GestureDescription gesture) {
                    if (session == current && verifiable) {
                        current.completed(true);
                        pollHandler.removeCallbacks(confirmProbe);
                        pollHandler.postDelayed(confirmProbe, 150);
                    }
                }

                @Override
                public void onCancelled(GestureDescription gesture) {
                    current.completed(false);
                }
            };
            if (!dispatchGesture(gesture, callback, pollHandler)) {
                current.completed(false);
                return;
            }
            BlockEngine.lastAutoClickMs = now;
            if (verifiable) {
                pendingButton = hit;
            }
            Log.d(TAG, "gesture " + current.pkg + " at " + hit.x + "," + hit.y
                    + " coordinate=" + hit.coordinate + " verify=" + verifiable);
        } finally {
            active.recycle();
        }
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
            specialPkgs = RuleStore.specialPkgs(this);
            rulesLoadedAt = SystemClock.elapsedRealtime();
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
