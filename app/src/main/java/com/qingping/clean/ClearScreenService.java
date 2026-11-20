package com.qingping.clean;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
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
import java.util.regex.Pattern;

/**
 * 核心拦截服务。
 *
 * 开屏广告：进入应用窗口后 6 秒内，除了响应窗口事件，还按时间表主动轮询控件树。
 *           这是必需的 —— 腾讯体育这类开屏页的「跳过」按钮由广告 SDK 异步渲染，
 *           窗口刚建立时控件树里还没有它，之后又不会再发 content changed 事件，
 *           只靠被动扫描必然漏掉。命中文字 / 控件 ID 时执行 ACTION_CLICK，
 *           节点不可点击时用 dispatchGesture 点其屏幕中心。
 *           找不到跳过节点时不做任何坐标猜测，避免在聊天等常规界面误触。
 * 误触跳转：检测极短时间内的跨包窗口切换，排除刚发生过点击事件的情况，命中时执行
 *           GLOBAL_ACTION_BACK 返回原应用。
 *
 * 扫描有严格节流、节点数与深度上限，避免拖慢无障碍回调。
 */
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
    private static final int MAX_SKIP_ATTEMPTS = 4;       // 同一开屏最多重试点击几次
    private static final int MAX_NODES = 400;
    private static final int MAX_DEPTH = 18;
    private static final int MAX_TEXT_LEN = 16;

    /** 快速路径关键词：交给系统侧 findAccessibilityNodeInfosByText 一次查询完，覆盖绝大多数开屏跳过按钮 */
    private static final String[] QUICK_TEXT_KEYS = {"跳过", "skip", "关闭"};
    /** 专属增强应用的扩展关键词：这类 App 常见「关闭」「×」「跳过 N」等多种关闭控件 */
    private static final String[] SPECIAL_QUICK_KEYS =
            {"跳过", "skip", "关闭", "×", "✕", "close"};

    /** 中部区域只允许这种「极短且完全匹配」的跳过按钮文字，防止搜索建议被误点。 */
    private static final Pattern STRONG_SKIP = Pattern.compile(
            "^(?:(?:跳过|跳过广告|点击跳过|关闭广告|关闭该广告|skip|skip\\s*ad)[\\s|•·/-]*(?:\\(?\\d{1,2}(?:\\s*s|秒)?\\)?|\\d{1,2})?|(?:\\(?\\d{1,2}(?:\\s*s|秒)?\\)?|\\d{1,2})[\\s|•·/-]*(?:跳过|skip))$",
            Pattern.CASE_INSENSITIVE);

    /** 开屏期主动扫描的时间表（相对进入窗口的毫秒数），前密后疏覆盖异步渲染 */
    private static final long[] SPLASH_POLL_MS =
            {0, 130, 280, 450, 650, 900, 1200, 1600, 2100, 2800, 3700, 4700, 5600,
                    6800, 8000, 9500, 11000};

    private final Map<String, Long> lastScan = new HashMap<>();
    private final Map<String, Long> lastSkip = new HashMap<>();
    private final Map<String, Long> windowEnter = new HashMap<>();
    private final Map<String, Long> xyFired = new HashMap<>();
    private final Map<String, Integer> skipAttempts = new HashMap<>();   // pkg@enter -> 已点击次数
    private final Map<String, Long> pendingSkip = new HashMap<>();       // 命中过跳过节点、等待其消失
    private final Map<String, Integer> imgClicks = new HashMap<>();      // 图片规则已点次数
    private final Map<String, Long> imgPending = new HashMap<>();        // 已点、等页面变复杂确认
    private final Set<String> imgDone = new HashSet<>();                 // 已确认成功或已放弃
    private final Map<String, String> pendingShot = new HashMap<>();     // 测试模式：pkg -> 截图路径
    private final Set<String> shotFired = new HashSet<>();               // 测试模式：同一次拦截只截一张
    private final Set<String> fallbackDone = new HashSet<>();            // pkg@enter：已做过一次受限树遍历
    private final Map<String, int[]> pageStats = new HashMap<>();        // pkg@enter -> [节点数, 文字节点数]
    private final Map<String, Long> lastFallbackAt = new HashMap<>();    // 专属增强应用上次兜底遍历时间
    private Set<String> specialPkgs = new HashSet<>();                   // 启用专属增强规则的白名单包名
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
    private static volatile String lastBlockedPkg = null;
    private static volatile long lastBlockedAt = 0;
    private static volatile long lastRemnantBackAt = 0;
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
        registerScreenReceiver();
        Notify.cancelAlert(this);
        Notify.refreshGuard(this);
        Log.i(TAG, "accessibility service connected, screen " + screenW + "x" + screenH);
    }

    @Override
    public boolean onUnbind(Intent intent) {
        sConnected = false;
        stopSplashPoll();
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
        stopSplashPoll();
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
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (event == null) {
            return;
        }
        final int type = event.getEventType();
        final long now = System.currentTimeMillis();
        try {
            if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) {
                // 用户主动点击：排除清屏自身手势派发的点击事件
                // 点击事件偶尔不带包名，因此放在包名判空之前处理。
                if (now - BlockEngine.lastAutoClickMs >= BlockEngine.AUTO_CLICK_IGNORE_MS) {
                    BlockEngine.lastUserClickMs = now;
                }
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOWS_CHANGED) {
                // 这个事件常常不带包名，必须在判空之前单独处理
                onWindowsChanged(now);
            }
            CharSequence p = event.getPackageName();
            if (p == null) {
                return;
            }
            final String pkg = p.toString();
            if (isAuthPrompt(pkg, event.getClassName())) {
                // 系统运行时权限对话框（「仅本次允许」就在这里勾选）：完全不介入。
                // 不扫描、不点击、不返回、不启动轮询，也不改跨包跳转状态机，
                // 否则专属严格拦截会把它当成广告跳转，一条 GLOBAL_ACTION_BACK
                // 直接把弹窗关掉，用户根本来不及选。
                Log.d(TAG, "auth prompt ignored " + pkg);
                return;
            }
            if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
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
        if (now - lastWinCheckAt < 250) {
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
        if (fg.equals(lastBlockedPkg) && now - lastBlockedAt < BlockEngine.BLOCK_COOLDOWN_MS) {
            return;
        }
        if (lastPkg != null && isInSplashGuard(lastPkg, now) && BlockEngine.isSplashAdTarget(fg)) {
            // 开屏期跨包跳向广告目标：留给 TYPE_WINDOW_STATE_CHANGED 统一拦截，这里不抢先为广告落地页启动轮询
            return;
        }
        if (prevPkg != null && prevPkg.equals(fg) && now - prevPkgSwitchAt < 180_000
                && (BlockEngine.isPaymentOrSocialPkg(lastPkg) || BlockEngine.isExcluded(lastPkg))) {
            return;   // 从微信支付/支付宝/系统服务弹窗返回原商户应用，不算重新冷启动
        }
        Long lastEnter = windowEnter.get(fg);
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
        windowEnter.put(fg, now);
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
            long now = System.currentTimeMillis();
            if (Intent.ACTION_SCREEN_OFF.equals(action)) {
                screenOffAt = now;
                unlockHandler.removeCallbacks(unlockProbe);
                Log.d(TAG, "screen off");
            } else if (Intent.ACTION_USER_PRESENT.equals(action)) {
                Log.d(TAG, "user present");
                triggerUnlockScan();
            } else if (Intent.ACTION_SCREEN_ON.equals(action)) {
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
        long now = System.currentTimeMillis();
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
            if (!sConnected) {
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
            long now = System.currentTimeMillis();
            Long last = windowEnter.get(fg);
            if (last != null
                    && now - last < UNLOCK_PROBE_MS[UNLOCK_PROBE_MS.length - 1] + 1500) {
                Log.d(TAG, "unlock probe already armed " + fg + " delta=" + (now - last));
                return;
            }
            // 只开扫描窗口，绝不改 lastPkg / lastWindowAt：那两个字段属于跨包跳转状态机，
            // 在这里抢先更新会把随后到达的窗口事件判成「同一应用」，广告跳转就拦不住了。
            windowEnter.put(fg, now);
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
        Long skipped = lastSkip.get(from);
        // 已经成功跳过广告：只再保护 1.5 秒防点偏热区，之后早停避免主界面误拦
        if (skipped != null && skipped >= enter && now - skipped > BlockEngine.POST_SKIP_GRACE_MS) {
            return false;
        }
        return true;
    }

    /** @return 是否执行了跳转拦截 */
    private boolean onWindowStateChanged(AccessibilityEvent event, String pkg, long now) {
        // 如果这个包名是我们刚刚（1.5s 冷却期内）成功拦截的广告落地目标，
        // 随后到达的该目标内部 Activity/DecorView 事件属于正在被退出的残余窗口（如欢迎页拉起主页），
        // 必须将其弹回，绝不能将其更新为 lastPkg，更不能为其启动开屏轮询！
        if (pkg.equals(lastBlockedPkg) && now - lastBlockedAt < BlockEngine.BLOCK_COOLDOWN_MS) {
            if (now - lastRemnantBackAt > 220) {
                AccessibilityNodeInfo root = getRootInActiveWindow();
                String activePkg = null;
                if (root != null) {
                    try {
                        CharSequence rp = root.getPackageName();
                        activePkg = rp == null ? null : rp.toString();
                    } finally {
                        root.recycle();
                    }
                }
                if (activePkg == null || pkg.equals(activePkg)) {
                    lastRemnantBackAt = now;
                    boolean ok = performGlobalAction(GLOBAL_ACTION_BACK);
                    Log.d(TAG, "remnant window for blocked " + pkg + " BACK=" + ok);
                }
            }
            return true;
        }

        // 输入法弹出/收起：直接停止轮询，绝不更新 lastPkg 状态机，避免切断真实应用的跨包链条
        if (isInputMethod(pkg)) {
            stopSplashPoll();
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
        boolean callerReturn = (!sameApp && prevPkg != null && prevPkg.equals(pkg)
                && now - prevPkgSwitchAt < 180_000) || paymentWindow;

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
                lastBlockedPkg = pkg;
                lastBlockedAt = now;
                lastRemnantBackAt = now;
                testShot(from, "jump@" + now);
                boolean backOk = performGlobalAction(GLOBAL_ACTION_BACK);
                Log.d(TAG, "jump blocked " + from + " -> " + pkg + " BACK=" + backOk + " reason=" + d.reason);
                if (!backOk) {
                    // 窗口动画未结束时 performGlobalAction 可能瞬时返回 false，延时 150ms 校验当前活跃窗口后兜底重试一次
                    final String blockedTarget = pkg;
                    pollHandler.postDelayed(new Runnable() {
                        @Override
                        public void run() {
                            AccessibilityNodeInfo root = getRootInActiveWindow();
                            String activePkg = null;
                            if (root != null) {
                                try {
                                    CharSequence rp = root.getPackageName();
                                    activePkg = rp == null ? null : rp.toString();
                                } finally {
                                    root.recycle();
                                }
                            }
                            if (activePkg == null || blockedTarget.equals(activePkg)) {
                                boolean retryOk = performGlobalAction(GLOBAL_ACTION_BACK);
                                Log.d(TAG, "retry performGlobalAction BACK -> " + retryOk);
                            }
                        }
                    }, 150);
                }
                // 拦截成功：停止刚才可能存在的开屏轮询，不更新 lastPkg，不给广告落地页启动轮询
                stopSplashPoll();
                // 统计记在「被广告打断的原应用」名下，而不是被打开的应用商店
                StatsDb.get(this).record(from, StatsDb.TYPE_JUMP, "自动返回",
                        pendingShot.remove(from));
                BlockEngine.markJumpBlocked();
                hint("已拦截跳转：" + AppLabel.name(this, pkg) + "（" + d.reason + "）");
                Notify.refreshGuard(this);
                return true;
            }
        }

        // 已经正常切到合法窗口（或已成功弹回原应用），清理残余拦截标记
        if (lastBlockedPkg != null && !pkg.equals(lastBlockedPkg) && !isSystemUi(pkg)) {
            lastBlockedPkg = null;
        }

        // 未拦截跳转（包括同一个 App 内部切页面，或者从桌面正常打开一个 App）
        if (!sameApp && from != null && !isSystemUi(from) && !BlockEngine.isExcluded(from)) {
            prevPkg = from;
            prevPkgSwitchAt = now;
        }
        lastPkg = pkg;
        lastWindowAt = now;

        // 只在「跨应用进入一个新应用」时启动开屏轮询。应用内切 Activity、输入法、支付回调与从支付页返回商户应用都不算开屏
        boolean returnFromPayOrAuth = callerReturn
                && (paymentWindow || BlockEngine.isPaymentOrSocialPkg(from) || BlockEngine.isExcluded(from));
        if (!sameApp && !returnFromPayOrAuth && !paymentWindow
                && !BlockEngine.isNoSplashPkg(pkg)
                && !isSystemUi(pkg)
                && !isAuthPrompt(pkg, event.getClassName())
                && Prefs.bool(this, Prefs.K_SKIP, true)
                && !BlockEngine.isExcluded(pkg)) {
            windowEnter.put(pkg, now);
            Log.d(TAG, "window enter " + pkg + " enter=" + now);
            startSplashPoll(pkg, now);
        }

        return false;
    }

    /** 主动轮询：广告 SDK 异步渲染跳过按钮时，窗口事件早已结束，必须自己定时再扫。 */
    private void startSplashPoll(String pkg, long enterMs) {
        if (polling && pkg.equals(pollPkg) && enterMs == pollEnter) {
            return;   // 同一次开屏，保持原有轮询节奏
        }
        pollHandler.removeCallbacks(pollRunnable);
        polling = true;
        pollPkg = pkg;
        pollEnter = enterMs;
        pollIndex = 0;
        Log.d(TAG, "poll start " + pkg + " enter=" + enterMs);
        pollHandler.post(pollRunnable);
    }

    private void stopSplashPoll() {
        polling = false;
        pollHandler.removeCallbacks(pollRunnable);
    }

    private final Runnable pollRunnable = new Runnable() {
        @Override
        public void run() {
            if (!polling || !sConnected || pollPkg == null) {
                return;
            }
            long now = System.currentTimeMillis();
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
            // 本窗口已经成功点过就停止，避免多余手势
            Long sk = lastSkip.get(pollPkg);
            // 专属应用一次跳过后继续扫，后面可能还有插屏 / 横幅广告
            if (!polling || (!special && sk != null && sk >= pollEnter)) {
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

    /**
     * 开屏扫描。性能是这里的关键：AccessibilityNodeInfo.getChild() 是逐节点
     * 跨进程调用，实测百度网盘 146 个节点的一遍完整递归要 1.5–2.4 秒；v1.4 起
     * 为防搜索框误触又做了两遍遍历，耗时直接翻倍，这才是「三秒才跳过」的真因。
     *
     * 现在把查询交给系统侧一次做完：
     *   findFocus(FOCUS_INPUT)                 一次 IPC 判断有没有聚焦输入框
     *   findAccessibilityNodeInfosByText(...)  一次 IPC 拿到所有含「跳过/skip」的节点
     * 命中后只在本地做正则 / 位置 / 面积校验，绝不全树递归。
     * 只有快速路径没命中时才走一遍（不是两遍）树遍历兜底，覆盖自定义正则与控件 ID 规则。
     */
    private void maybeSkip(String pkg, long now) {
        if (BlockEngine.isNoSplashPkg(pkg) || BlockEngine.isExcluded(pkg)) {
            return;
        }
        // 轮询期间正常扫描。轮询结束后，只要仍在本次「进入应用」的窗口期内，
        // 内容变化事件也允许再扫 —— 后台切回的热启动广告常比冷启动晚出现几秒。
        if (polling && !pkg.equals(pollPkg)) {
            return;
        }
        Long last = lastScan.get(pkg);
        if (last != null && now - last < SCAN_INTERVAL_MS) {
            return;
        }
        lastScan.put(pkg, now);

        boolean special = isSpecial(pkg);
        long windowMs = special ? SPECIAL_WINDOW_MS : SPLASH_WINDOW_MS;
        Long enter = windowEnter.get(pkg);
        if (enter == null || now - enter > windowMs) {
            return;   // 只在开屏阶段工作，避免在应用主界面误点
        }
        Long skipped = lastSkip.get(pkg);
        if (skipped != null && now - skipped < SKIP_COOLDOWN_MS) {
            return;
        }
        if (now - rulesLoadedAt > RULES_TTL_MS) {
            reloadRules();
        }
        if (fireCoordinateRules(pkg, enter, now)) {
            return;
        }

        AccessibilityNodeInfo root = getRootInActiveWindow();
        if (root == null) {
            return;
        }
        CharSequence rootPkg = root.getPackageName();
        if (rootPkg != null && (!pkg.equals(rootPkg.toString())
                || isAuthPrompt(rootPkg.toString(), null))) {
            root.recycle();
            return;   // 权限授权弹窗是独立窗口，绝不在上面找「跳过」并点击
        }
        Rect rootBounds = new Rect();
        root.getBoundsInScreen(rootBounds);
        int minScreen = Math.min(screenW, screenH);
        int maxScreen = Math.max(screenW, screenH);
        int minRoot = Math.min(rootBounds.width(), rootBounds.height());
        int maxRoot = Math.max(rootBounds.width(), rootBounds.height());
        boolean fullScreen = minRoot >= minScreen * 0.85f && maxRoot >= maxScreen * 0.85f;
        long t0 = System.currentTimeMillis();
        Log.d(TAG, "scan " + pkg + " rootPkg=" + rootPkg + " elapsed=" + (now - enter)
                + " fullScreen=" + fullScreen);
        // [剩余节点预算, 含文字的节点数, 是否存在聚焦输入框]
        int[] info = new int[]{MAX_NODES, 0, 0};
        boolean hit = false;
        try {
            // ① 一次 IPC：聚焦输入框检测，取代原来「第一遍只探测不点击」的整树遍历
            AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
            if (focus != null) {
                CharSequence fc = focus.getClassName();
                if (fc != null && fc.toString().contains("EditText")) {
                    info[2] = 1;
                }
                focus.recycle();
            }
            if (info[2] == 0) {
                // ② 一次 IPC（每个关键词一次）：系统侧按文字找节点，同时匹配 text 与
                //    contentDescription，大小写不敏感的包含匹配。返回的结果仍要过
                //    matches() 的完全匹配正则与位置约束，搜索建议不会被误点。
                List<AccessibilityNodeInfo> found = new ArrayList<>();
                String[] keys = special ? SPECIAL_QUICK_KEYS : QUICK_TEXT_KEYS;
                for (String kw : keys) {
                    try {
                        List<AccessibilityNodeInfo> one =
                                root.findAccessibilityNodeInfosByText(kw);
                        if (one != null) {
                            found.addAll(one);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                for (AccessibilityNodeInfo n : found) {
                    try {
                        if (n.isVisibleToUser() && matches(n, pkg)) {
                            Log.d(TAG, "quick match text=" + n.getText()
                                    + " desc=" + n.getContentDescription());
                            testShot(pkg, pkg + "@" + enter);
                            if (clickNode(n)) {
                                hit = true;
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        n.recycle();
                    }
                }
                // ③ 兜底树遍历：每个开屏窗口最多一次、限 120 节点，用于覆盖控件 ID /
                //    自定义正则规则，并给白名单图片广告规则提供页面复杂度统计。
                //    关键：推迟到开屏 2 秒后再做。开屏头 2 秒是「跳过」按钮出现的高频
                //    时段，全部留给上面的系统侧查询；否则一次 1–6 秒的遍历会把主线程
                //    占满，按钮出现后要等遍历结束才被扫到。
                String fk = pkg + "@" + enter;
                boolean doFallback;
                int budget = 120;
                if (special) {
                    // 专属应用广告形态多变（纯图片、只有 contentDescription、只有控件 ID），
                    // 每 1.5 秒做一次较宽的受限遍历兜底，且不再限制「开屏 2 秒后」。
                    Long lf = lastFallbackAt.get(pkg);
                    doFallback = (lf == null || now - lf >= 1500);
                    budget = 200;
                } else {
                    doFallback = (now - enter) >= 2000 && !fallbackDone.contains(fk);
                }
                if (!hit && doFallback) {
                    fallbackDone.add(fk);
                    lastFallbackAt.put(pkg, now);
                    info[0] = budget;
                    hit = scan(root, pkg, 0, info, true);
                    pageStats.put(fk, new int[]{budget - info[0], info[1]});
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "node scan failed", t);
        } finally {
            root.recycle();
        }
        Log.d(TAG, "scan result hit=" + hit + " cost=" + (System.currentTimeMillis() - t0)
                + "ms fallback=" + fallbackDone.contains(pkg + "@" + enter));
        if (info[2] != 0) {
            Log.d(TAG, "skip scan: focused input box");
            return;
        }
        String key = pkg + "@" + enter;
        if (hit) {
            Integer n = skipAttempts.get(key);
            int attempt = (n == null ? 0 : n) + 1;
            skipAttempts.put(key, attempt);
            if (!pendingSkip.containsKey(key)) {
                pendingSkip.put(key, now);
            }
            if (attempt < MAX_SKIP_ATTEMPTS) {
                return;
            }
            pendingSkip.remove(key);
            skipAttempts.remove(key);
            onSkipped(pkg, now, "跳过按钮×" + attempt);
            return;
        }
        if (pendingSkip.containsKey(key)) {
            pendingSkip.remove(key);
            skipAttempts.remove(key);
            onSkipped(pkg, now, "跳过按钮");
            return;
        }
        int[] stats = pageStats.get(key);
        // 没做过兜底遍历时用 999 表示「页面不简单」，避免在没有统计时误触发坐标点击
        fireImageAdRules(pkg, enter, now,
                stats == null ? 999 : stats[0], stats == null ? 999 : stats[1], fullScreen);
    }

    private boolean fireCoordinateRules(String pkg, long enter, long now) {
        for (Rule r : rules) {
            if (r.type != Rule.TYPE_XY || !r.matchesPkg(pkg) || now - enter < r.delayMs) {
                continue;
            }
            String key = r.id + "@" + enter;
            if (xyFired.containsKey(key)) {
                continue;
            }
            int[] xy = parseXy(r.value);
            if (xy == null) {
                continue;
            }
            xyFired.put(key, now);
            testShot(pkg, pkg + "@" + enter);
            if (clickPoint(xy[0], xy[1])) {
                onSkipped(pkg, now, "坐标规则");
                return true;
            }
        }
        return false;
    }

    /**
     * 白名单式图片广告坐标规则。value 是千分比（906,67 → 屏幕宽 90.6%、高 6.7%），
     * 因此换分辨率仍能落在右上角跳过按钮上。触发条件由调用方严格限定：
     * 没有命中任何文字/ID 跳过规则、根窗口全屏、控件树极简、同一窗口只点一次。
     */
    private void fireImageAdRules(String pkg, long enter, long now,
                                  int scanned, int textNodes, boolean fullScreen) {
        boolean simplePage = scanned <= 60 && textNodes <= 8;
        for (Rule r : rules) {
            if (r.type != Rule.TYPE_IMG_AD_XY || !r.matchesPkg(pkg)
                    || now - enter < r.delayMs) {
                continue;
            }
            String key = r.id + "@" + enter;
            if (imgDone.contains(key)) {
                continue;
            }
            if (!simplePage) {
                // 点过之后页面变成主界面（节点/文字明显变多），才确认为一次成功。
                // 不要求全屏，广告跳过后弹出的非全屏窗口也能确认。
                if (imgPending.containsKey(key)) {
                    imgPending.remove(key);
                    imgDone.add(key);
                    onSkipped(pkg, now, "图片广告坐标");
                }
                continue;
            }
            if (!fullScreen) {
                continue;   // 更新弹窗 / Dialog，不点
            }
            int[] xy = parseXy(r.value);
            if (xy == null || xy[0] < 0 || xy[0] > 1000 || xy[1] < 0 || xy[1] > 1000) {
                continue;
            }
            Integer n = imgClicks.get(key);
            int attempt = (n == null ? 0 : n) + 1;
            if (attempt > 2) {
                imgDone.add(key);   // 点了两次页面仍没变化，放弃且不计假阳性
                continue;
            }
            imgClicks.put(key, attempt);
            imgPending.put(key, now);
            testShot(pkg, pkg + "@" + enter);
            float x = screenW * xy[0] / 1000f;
            float y = screenH * xy[1] / 1000f;
            Log.d(TAG, "image-ad rule " + pkg + " try=" + attempt + " at " + x + "," + y
                    + " scanned=" + scanned + " textNodes=" + textNodes);
            clickPoint(x, y);   // 不立即记账，等页面变复杂再确认
        }
    }

    private boolean scan(AccessibilityNodeInfo node, String pkg, int depth,
                         int[] info, boolean allowClick) {
        if (node == null || depth > MAX_DEPTH || info[0] <= 0) {
            return false;
        }
        info[0]--;
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        if ((text != null && text.length() > 0) || (desc != null && desc.length() > 0)) {
            info[1]++;
        }
        if (node.isFocused()) {
            CharSequence nodeCls = node.getClassName();
            if (nodeCls != null && nodeCls.toString().contains("EditText")) {
                info[2] = 1;
            }
        }

        if (allowClick && node.isVisibleToUser() && matches(node, pkg)) {
            Rect bounds = new Rect();
            node.getBoundsInScreen(bounds);
            Log.d(TAG, "match text=" + node.getText() + " desc=" + node.getContentDescription()
                    + " clickable=" + node.isClickable() + " bounds=" + bounds);
            Long enterMs = windowEnter.get(pkg);
            testShot(pkg, pkg + "@" + (enterMs == null ? 0L : enterMs));
            if (clickNode(node)) {
                return true;
            }
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && info[0] > 0; i++) {
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                continue;
            }
            boolean done;
            try {
                done = scan(child, pkg, depth + 1, info, allowClick);
            } catch (Throwable ignored) {
                done = false;
            } finally {
                child.recycle();
            }
            if (done) {
                return true;
            }
        }
        return false;
    }

    private boolean matches(AccessibilityNodeInfo node, String pkg) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.width() <= 0 || r.height() <= 0) {
            return false;
        }
        // 排除整屏容器 / 大卡片，防止长文本里出现「跳过」二字导致误点
        if (r.width() > screenW * 0.6f || r.height() > screenH * 0.3f) {
            return false;
        }
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        String id = node.getViewIdResourceName();
        String idPart = "";
        if (id != null) {
            int slash = id.indexOf('/');
            idPart = (slash >= 0 ? id.substring(slash + 1) : id).toLowerCase();
        }

        if (isSpecial(pkg)) {
            // 「应用专属增强」白名单：广告形态多变（2S | 跳过、content-desc="关闭"、
            // ad_close / count_down 这类 ID、纯图片关闭按钮），所以用宽松匹配且不限位置。
            // 仍然受三重约束：小面积控件、开屏/使用窗口期、聚焦输入框放弃整棵树；
            // 且只在规则页白名单内的包名生效，其它应用完全走原来的严格规则。
            String joined = (text == null ? "" : text.toString()) + " "
                    + (desc == null ? "" : desc.toString());
            String low = joined.toLowerCase();
            if (joined.length() <= 24 && (low.contains("跳过") || low.contains("skip")
                    || low.contains("关闭") || low.contains("close")
                    || low.contains("×") || low.contains("✕"))) {
                return true;
            }
            if (idPart.contains("skip") || idPart.contains("close")
                    || idPart.contains("count_down") || idPart.contains("splash")) {
                return true;
            }
        } else {
            float top = r.top / (float) screenH;
            // 高置信度信号：极短且完全匹配的「跳过 N」文字，或明确表示跳过/倒计时的控件 ID。
            // 这类节点即使在屏幕下半部也放行（B 站的 Skip 3 就在右下角）。
            boolean strong = strongSkip(text) || strongSkip(desc) || skipId(idPart);
            if (top > 0.6f && !strong) {
                return false;
            }
            if (top > 0.3f && !strong) {
                return false;
            }
        }

        for (Rule rule : rules) {
            if (rule.type == Rule.TYPE_XY || !rule.matchesPkg(pkg)) {
                continue;
            }
            if (rule.type == Rule.TYPE_TEXT) {
                Pattern p = rule.pattern();
                if (p == null) {
                    continue;
                }
                if (text != null && text.length() <= MAX_TEXT_LEN && p.matcher(text).find()) {
                    return true;
                }
                if (desc != null && desc.length() <= MAX_TEXT_LEN && p.matcher(desc).find()) {
                    return true;
                }
            } else if (rule.type == Rule.TYPE_ID) {
                if (!idPart.isEmpty() && idPart.contains(rule.value.toLowerCase())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean strongSkip(CharSequence s) {
        return s != null && s.length() <= 14 && STRONG_SKIP.matcher(s).matches();
    }

    private static boolean skipId(String idPart) {
        // count_down：B 站开屏广告的倒计时/跳过按钮 id（tv.danmaku.bili:id/count_down）
        return idPart.contains("skip") || idPart.contains("close_ad")
                || idPart.contains("ad_close") || idPart.contains("count_down");
    }

    private boolean clickNode(AccessibilityNodeInfo node) {
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        // 关键：腾讯/穿山甲等广告 SDK 的跳过按钮常是自绘 View，只处理真实
        // MotionEvent。AccessibilityNodeInfo.ACTION_CLICK 会返回 true（走 performClick），
        // 但广告根本不关。所以必须以 dispatchGesture 的真实触摸手势为主。
        boolean gestureOk = r.width() > 0 && r.height() > 0
                && clickPoint(r.centerX(), r.centerY());
        boolean actionOk = false;
        try {
            if (node.isClickable()) {
                actionOk = node.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            }
        } catch (Throwable ignored) {
        }
        Log.d(TAG, "click node gesture=" + gestureOk + " action=" + actionOk
                + " bounds=" + r);
        return gestureOk || actionOk;
    }

    private boolean clickPoint(float x, float y) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.N) {
            return false;
        }
        try {
            Path path = new Path();
            path.moveTo(x, y);
            GestureDescription.Builder builder = new GestureDescription.Builder();
            builder.addStroke(new GestureDescription.StrokeDescription(path, 0, 60));
            boolean ok = dispatchGesture(builder.build(), null, null);
            if (ok) {
                BlockEngine.lastAutoClickMs = System.currentTimeMillis();
            }
            Log.d(TAG, "gesture " + x + "," + y + " -> " + ok);
            return ok;
        } catch (Throwable t) {
            Log.w(TAG, "gesture failed", t);
            return false;
        }
    }

    private void onSkipped(String pkg, long now, String how) {
        Log.d(TAG, "SKIPPED " + pkg + " via " + how);
        lastSkip.put(pkg, now);
        StatsDb.get(this).record(pkg, StatsDb.TYPE_SKIP, how, pendingShot.remove(pkg));
        hint("已跳过开屏广告（" + how + "）：" + AppLabel.name(this, pkg));
        Notify.refreshGuard(this);
        if (!isSpecial(pkg)) {
            stopSplashPoll();   // 专属应用保持轮询，后面可能还有广告
        }
        trimCaches();
    }

    private void trimCaches() {
        if (lastScan.size() > 100) {
            lastScan.clear();
        }
        if (lastSkip.size() > 100) {
            lastSkip.clear();
        }
        if (windowEnter.size() > 100) {
            windowEnter.clear();
        }
        if (xyFired.size() > 200) {
            xyFired.clear();
        }
        if (skipAttempts.size() > 200) {
            skipAttempts.clear();
        }
        if (pendingSkip.size() > 200) {
            pendingSkip.clear();
        }
        if (imgClicks.size() > 200) {
            imgClicks.clear();
            imgPending.clear();
            imgDone.clear();
        }
        if (fallbackDone.size() > 200) {
            fallbackDone.clear();
            pageStats.clear();
            lastFallbackAt.clear();
        }
    }

    private void reloadRules() {
        try {
            rules = RuleStore.all(this);
            specialPkgs = RuleStore.specialPkgs(this);
            rulesLoadedAt = System.currentTimeMillis();
        } catch (Throwable t) {
            Log.w(TAG, "reload rules failed", t);
        }
    }

    /** 是否启用「应用专属增强」：只对规则页里白名单中的包名生效，其它应用完全不受影响。 */
    private boolean isSpecial(String pkg) {
        return pkg != null && specialPkgs.contains(pkg);
    }

    /**
     * 测试模式：在「点击之前」截屏才能拍到广告页本身（记账发生在按钮消失之后，
     * 那时画面已经是主界面了）。路径先确定再异步写文件，因此记账时即可写入明细。
     * 同一次拦截只截一张；未开启测试模式时本方法几乎零开销。
     */
    private void testShot(String pkg, String key) {
        if (!Prefs.bool(this, Prefs.K_TEST_MODE, false)
                || !ShotCapture.supported() || shotCapture == null) {
            return;
        }
        if (shotFired.size() > 300) {
            shotFired.clear();
        }
        if (pendingShot.size() > 100) {
            pendingShot.clear();
        }
        if (shotFired.contains(key)) {
            return;
        }
        shotFired.add(key);
        String path = shotCapture.prepare(pkg);
        if (path == null) {
            return;
        }
        pendingShot.put(pkg, path);
        Log.d(TAG, "SHOT request " + key + " -> " + path);
        shotCapture.capture(path);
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

    static int[] parseXy(String value) {
        if (value == null) {
            return null;
        }
        String[] parts = value.split(",");
        if (parts.length != 2) {
            return null;
        }
        try {
            return new int[]{Integer.parseInt(parts[0].trim()), Integer.parseInt(parts[1].trim())};
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
