package com.qingping.clean;

import android.accessibilityservice.GestureDescription;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.lang.reflect.Field;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;

import static android.view.accessibility.AccessibilityEvent.*;

/** T8 / T9。所有窗口、点击和内容变化都经过真实服务入口，仅读取内部状态做断言。 */
public final class ServiceEventTest {
    private static final String CAMPUS = BlockEngine.SPECIAL_PKG;
    private static final String WALLET = "com.eg.android.AlipayGphone";
    private static final String FISH = "com.taobao.idlefish";
    private static final String VIDEO = "com.ss.android.ugc.aweme";
    private static final String CLONE = "com.miui.securitycore";
    private static final String PERMISSION = "com.android.permissioncontroller";
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    static class Phone extends ClearScreenService {
        final Handler tasks = field("mainHandler", Handler.class);
        final WindowTracker tracker = field("windows", WindowTracker.class);
        final JumpState state = tracker.jumpState();
        final JumpCoordinator coordinator = field("jump", JumpCoordinator.class);
        final SplashController scanner = field("splash", SplashController.class);
        final Queue<Boolean> results = new ArrayDeque<>();
        final List<GestureResultCallback> gestures = new ArrayList<>();
        AccessibilityNodeInfo root;
        AccessibilityWindowInfo window;
        List<AccessibilityWindowInfo> list;
        int backs, jumps, skips, reads;
        Runnable duringShot;
        boolean throwBack, throwRoot;

        <T> T field(String name, Class<T> type) {
            try {
                Field f = ClearScreenService.class.getDeclaredField(name);
                f.setAccessible(true);
                return type.cast(f.get(this));
            } catch (ReflectiveOperationException e) {
                throw new AssertionError(e);
            }
        }

        Phone() {
            SystemClock.tasks = tasks;
            SystemClock.sleepMs = 0;
            onServiceConnected();
        }

        void broadcast(String action) {
            receiver.onReceive(this, new Intent(action));
        }

        @Override public AccessibilityNodeInfo getRootInActiveWindow() {
            reads++;
            if (throwRoot) throw new IllegalStateException("root unavailable");
            return root;
        }
        @Override public List<AccessibilityWindowInfo> getWindows() { return list; }
        @Override public boolean performGlobalAction(int action) {
            check(action == GLOBAL_ACTION_BACK, "只允许 BACK");
            backs++;
            if (throwBack) throw new IllegalStateException("BACK failed");
            return results.isEmpty() || results.remove();
        }
        @Override public boolean dispatchGesture(GestureDescription g, GestureResultCallback cb, Handler h) {
            gestures.add(cb);
            return true;
        }
        @Override public ShotFiles.Request testShot(String pkg) {
            if (duringShot != null) duringShot.run();
            return null;
        }

        void root(String pkg, String cls, int id) {
            root = new AccessibilityNodeInfo();
            root.pkg = pkg;
            root.className = cls;
            root.windowId = id;
            window = new AccessibilityWindowInfo();
            window.id = id;
            list = List.of(window);
        }

        void event(int type, String pkg, String cls, int id, AccessibilityNodeInfo source) {
            AccessibilityEvent e = new AccessibilityEvent();
            e.type = type;
            e.pkg = pkg;
            e.cls = cls;
            e.window = id;
            e.source = source;
            onAccessibilityEvent(e);
        }

        void show(String pkg, String cls, int id) {
            root(pkg, cls, id);
            event(TYPE_WINDOW_STATE_CHANGED, pkg, cls, id, null);
        }

        void click(String pkg, int id, String viewId) {
            AccessibilityNodeInfo source = new AccessibilityNodeInfo();
            source.pkg = pkg;
            source.windowId = id;
            source.id = viewId;
            event(TYPE_VIEW_CLICKED, pkg, "android.view.View", id, source);
        }

        AccessibilityNodeInfo countdown(int id, int seconds) {
            root(CAMPUS, "android.widget.FrameLayout", id);
            AccessibilityNodeInfo button = new AccessibilityNodeInfo();
            button.pkg = CAMPUS;
            button.parent = root;
            button.id = CampusAdPolicy.COUNTDOWN;
            button.windowId = id;
            button.text = seconds + "S | 跳过";
            button.x = 840;
            button.y = 80;
            button.w = 120;
            button.h = 40;
            root.children.add(button);
            event(TYPE_WINDOW_STATE_CHANGED, CAMPUS, CampusGuard.SPLASH, id, null);
            tasks.advance(0);
            return button;
        }

        void stopped(String owner, int backCount, int jumpCount, int taps, boolean cooldown, String abandoned) {
            check(backs == backCount && gestures.size() == taps, "动作次数 " + backs + "/" + gestures.size());
            check(jumps == jumpCount && skips == 0, "不能误记账 " + jumps + "/" + skips);
            check(!coordinator.isActive() && scanner.session() == null && tasks.size() == 0
                    && field("pendingCampusTarget", String.class) == null, "无 BACK、扫描或补查残留");
            check(Objects.equals(owner, tracker.currentPkg()), "归属 " + tracker.currentPkg() + " expected " + owner);
            check(state.inCooldown(CAMPUS, tasks.now()) == cooldown, "冷却 " + tasks.now());
            check(abandoned == null ? !state.abandonedFrom(CAMPUS) : state.isAbandoned(CAMPUS, abandoned),
                    "放弃状态 " + abandoned);
        }
    }

    private static Phone campus() {
        Phone p = new Phone();
        p.show(CAMPUS, CampusGuard.SPLASH, 1);
        return p;
    }

    private static Phone afterReturn() {
        Phone p = campus();
        p.show(WALLET, "AdDetail", 10);
        p.show(CAMPUS, CampusGuard.LANDING, 11);
        check(p.jumps == 1 && p.backs == 2, "跨包确认并派发站内返回");
        p.tasks.advance(100);
        p.show(CAMPUS, CampusGuard.SPLASH, 2);
        check(p.jumps == 2 && !p.coordinator.isActive(), "站内返回确认");
        return p;
    }

    private static Phone repeat() {
        return repeat(12);
    }

    private static Phone repeat(int window) {
        Phone p = afterReturn();
        p.tasks.advance(1300);
        p.show(WALLET, "AdDetail", window);
        check(p.backs == 2 && p.coordinator.isActive() && p.tasks.size() == 1, "1400ms 开始等待");
        return p;
    }

    private static void repeatSensitiveFallthrough() {
        for (String cls : List.of("CashierActivity", "LoginActivity", "PasswordActivity", "WalletIap",
                "PayActivity", "MspContainerActivity", "VerifyActivity", "SigninActivity", "SDKOAuth",
                "WalletBrandUI", "FlyBirdWindowActivity", "OrderHandlerUI", "WXEntryActivity")) {
            for (int dt : new int[]{99, 100, 101}) {
                Phone p = repeat();
                p.tasks.advance(dt);
                p.show(WALLET, cls, 13);
                int reads = p.reads;
                p.event(TYPE_WINDOW_CONTENT_CHANGED, FISH, "View", 20, null);
                p.event(TYPE_WINDOWS_CHANGED, WALLET, "View", 13, null);
                p.tasks.advance(500);
                check(p.tracker.protectedWindow() && reads == p.reads, "敏感页禁止重新分流 " + cls);
                p.stopped(WALLET, 2, 2, 0, false, null);
            }
        }
    }

    private static void firstCrossPackageFocusLoss() {
        for (String pkg : List.of(WALLET, FISH, VIDEO)) {
            for (int i = 0; i < 11; i++) {
                Phone p = campus();
                p.root(pkg, "AdDetail", 20);
                if (i == 0) p.window.focused = false;
                if (i == 1) p.list = null;
                if (i == 2) p.root.focused = true;
                if (i == 3) p.list = List.of(p.window, new AccessibilityWindowInfo());
                if (i == 4) p.window.type = 3;
                if (i == 5) p.window.active = false;
                if (i == 6) p.root.windowId = -1;
                if (i == 8) p.root(pkg, "NewActivity", 21);
                if (i == 9) p.list = List.of(p.window, p.window);
                if (i == 10) p.list = List.of();
                p.event(TYPE_WINDOW_STATE_CHANGED, pkg, "AdDetail", i == 7 ? -1 : 20, null);
                p.tasks.advance(4000);
                p.stopped(CAMPUS, 0, 0, 0, false, null);
            }
        }
        for (String pkg : List.of(FISH, VIDEO)) {
            Phone p = campus();
            p.root(pkg, "AdDetail", 20);
            p.window.focused = false;
            p.event(TYPE_WINDOW_CONTENT_CHANGED, pkg, "View", 20, null);
            p.tasks.advance(250);
            p.stopped(CAMPUS, 0, 0, 0, false, null);
            p = campus();
            p.show(pkg, "AdDetail", 20);
            p.tasks.advance(pkg.equals(VIDEO) ? 1100 : 600);
            p.window.focused = false;
            p.tasks.advance(500);
            p.stopped(CAMPUS, pkg.equals(VIDEO) ? 2 : 1, 0, 0, true, pkg);
        }
    }

    private static void repeatInputDuringShot() {
        for (String cls : List.of("CashierActivity", "EditText", "PasswordActivity", "WXEntry", "null", "old")) {
            Phone p = repeat();
            p.duringShot = () -> {
                if (cls.equals("old")) p.root(CAMPUS, CampusGuard.HOME, 1);
                else if (cls.equals("null")) p.root = null;
                else if (cls.equals("EditText")) p.root.focused = true;
                else p.root.className = cls;
            };
            p.tasks.advance(150);
            p.stopped(CAMPUS, 2, 2, 0, false, null);
        }
    }

    private static void repeatWindowSwapAt149() {
        for (boolean event : new boolean[]{false, true}) {
            Phone p = repeat(25);
            p.tasks.advance(149);
            if (event) p.show(WALLET, "MainActivity", 26);
            else p.root(WALLET, "MainActivity", 26);
            p.tasks.advance(1);
            p.stopped(CAMPUS, 2, 2, 0, false, null);
        }
        Phone widget = repeat(25);
        widget.tasks.advance(149);
        widget.event(TYPE_WINDOW_STATE_CHANGED, WALLET, "android.widget.FrameLayout", 26, null);
        widget.tasks.advance(1);
        widget.stopped(CAMPUS, 2, 2, 0, false, null);
        for (int dt : new int[]{149, 150, 151}) {
            Phone p = repeat();
            p.tasks.advance(dt);
            check(p.backs == (dt < 150 ? 2 : 3), "补救等待 " + dt);
        }
    }

    private static void protectionSurvivesIgnoredState() {
        for (String pkg : List.of(CLONE, PERMISSION)) {
            Phone p = campus();
            p.show(pkg, "Chooser", 99);
            for (String cls : List.of("android.widget.FrameLayout", "android.view.View", "Toast", "")) {
                p.show(FISH, cls, 20);
            }
            p.show(FISH, "AdDetail", -1);
            p.show(FISH, "AdDetail", 99);
            check(p.tracker.protectedWindow(), "原受保护窗口编号不能解除保护");
            p.root(pkg, "Chooser", 99);
            p.event(TYPE_WINDOW_STATE_CHANGED, FISH, "AdDetail", 20, null);
            p.root(FISH, "Detail", 20);
            p.window.focused = false;
            p.event(TYPE_WINDOW_STATE_CHANGED, FISH, "Detail", 20, null);
            p.event(TYPE_WINDOW_CONTENT_CHANGED, FISH, "View", 20, null);
            p.tasks.advance(501);
            check(p.tracker.protectedWindow(), "控件、无效窗口、后台事件均不解锁");
            p.stopped(CAMPUS, 0, 0, 0, false, null);
            p.show(CAMPUS, CampusGuard.HOME, 21);
            check(!p.tracker.protectedWindow(), "真实应用窗口恢复");
            p.show(pkg, "Chooser", 99);
            p.show(FISH, "MainActivity", 22);
            p.stopped(FISH, 0, 0, 0, false, null);
        }
    }

    private static void userClickThenThirdTarget() {
        Phone p = repeat();
        p.tasks.advance(110);
        p.click(WALLET, 12, "more");
        p.stopped(CAMPUS, 2, 2, 0, false, WALLET);
        p.tasks.advance(10);
        p.show(FISH, "MainActivity", 30);
        check(!p.coordinator.isActive() && p.backs == 2 && p.jumps == 2
                && FISH.equals(p.tracker.currentPkg()), "1520ms 人工转到第三应用");
        p.stopped(FISH, 2, 2, 0, false, null);
        p = campus();
        p.event(TYPE_WINDOW_CONTENT_CHANGED, FISH, "View", 4, null);
        check(FISH.equals(p.field("pendingCampusTarget", String.class)), "补查已排队");
        p.click(CAMPUS, 1, "other");
        p.root(FISH, "AdDetail", 4);
        p.tasks.advance(500);
        p.stopped(CAMPUS, 0, 0, 0, false, null);
    }

    private static void userClickWhileSettling() {
        Phone p = new Phone();
        AccessibilityNodeInfo button = p.countdown(41, 3);
        p.tasks.advance(100);
        check(p.tasks.size() == 2, "轮询和倒计时复核均已排队");
        p.click(CAMPUS, 41, "other");
        button.text = "2S | 跳过";
        p.event(TYPE_WINDOW_STATE_CHANGED, CAMPUS, CampusGuard.SPLASH, 41, null);
        p.tasks.advance(1000);
        p.stopped(CAMPUS, 0, 0, 0, false, null);
        p.tasks.advance(500);
        p.event(TYPE_WINDOW_STATE_CHANGED, CAMPUS, CampusGuard.SPLASH, 41, null);
        p.tasks.advance(250);
        check(p.gestures.isEmpty(), "人工介入后重开同一窗口不触摸旧倒计时");
        for (int delay : new int[]{399, 400, 401}) {
            for (int variant = 0; variant < 4; variant++) {
                p = new Phone();
                p.countdown(41, 2);
                p.tasks.advance(delay);
                check(p.gestures.size() == 1, "已派发原手势");
                String id = variant == 1 ? "other" : variant == 2 ? null : CampusAdPolicy.COUNTDOWN;
                p.click(CAMPUS, variant == 3 ? 42 : 41, id);
                if (variant == 0 && delay == 399) {
                    check(p.scanner.session() != null, "准确回声保留确认");
                    p.click(CAMPUS, 41, id);
                }
                p.gestures.get(0).onCompleted(null);
                p.tasks.advance(500);
                p.stopped(CAMPUS, 0, 0, 1, false, null);
            }
        }
    }

    private static void staleSourceCannotConfirm() {
        Phone p = campus();
        p.show(WALLET, "AdDetail", 20);
        p.root(CAMPUS, CampusGuard.HOME, 1);
        p.window.focused = false;
        p.tasks.advance(75);
        p.root(WALLET, "AdDetail", 20);
        p.tasks.advance(75);
        p.event(TYPE_WINDOW_STATE_CHANGED, CAMPUS, CampusGuard.LANDING, 11, null);
        p.stopped(CAMPUS, 1, 0, 0, true, WALLET);
        check(!p.state.takeCampusReturn(WALLET, p.tasks.now()), "失焦来源未获补救资格");

        p = campus();
        p.show(WALLET, "AdDetail", 20);
        p.root(CAMPUS, CampusGuard.HOME, 1);
        p.tasks.advance(75);
        p.event(TYPE_WINDOW_STATE_CHANGED, CAMPUS, CampusGuard.LANDING, 11, null);
        check(p.jumps == 1 && p.backs == 1 && !p.state.takeCampusReturn(WALLET, p.tasks.now()),
                "真实返回后陈旧事件不能提供落地证据");
    }

    private static void landingWindowABA() {
        Phone p = campus();
        for (int id : new int[]{11, 12, 11}) p.show(CAMPUS, CampusGuard.LANDING, id);
        p.stopped(CAMPUS, 2, 0, 0, false, null);
        p.show("com.miui.home", "Launcher", 30);
        p.show(CAMPUS, CampusGuard.SPLASH, 40);
        p.show(CAMPUS, CampusGuard.LANDING, 11);
        check(p.backs == 3, "新前台会话可以复用编号");
        p = campus();
        for (int id = 100; id <= 132; id++) p.show(CAMPUS, CampusGuard.LANDING, id);
        p.show(CAMPUS, CampusGuard.LANDING, 100);
        p.stopped(CAMPUS, 32, 0, 0, false, null);
    }

    private static void countdownWindowABA() {
        Phone p = new Phone();
        for (int id : new int[]{41, 42, 41}) {
            p.countdown(id, 2);
            p.show(CLONE, "Chooser", 90);
        }
        for (var callback : p.gestures) callback.onCompleted(null);
        p.tasks.advance(4000);
        p.stopped(CAMPUS, 0, 0, 2, false, null);
        p.show(CAMPUS, CampusGuard.HOME, 30);
        p.show("com.miui.home", "Launcher", 31);
        p.countdown(41, 2);
        check(p.gestures.size() == 3, "新会话允许新开屏复用编号");
        p = new Phone();
        for (int id = 100; id <= 132; id++) {
            p.countdown(id, 2);
            p.show(CLONE, "Chooser", 90);
        }
        p.countdown(100, 2);
        p.show(CLONE, "Chooser", 90);
        p.stopped(CAMPUS, 0, 0, 32, false, null);
    }

    private static void abandonedStaleSource() {
        for (int mode = 0; mode < 4; mode++) {
            Phone p = campus();
            p.throwBack = mode == 3;
            p.show(WALLET, "AdDetail", 20);
            p.root = null;
            p.throwRoot = mode == 1;
            if (mode == 2) p.show(CLONE, "Chooser", 50);
            p.tasks.advance(1500);
            p.throwRoot = false;
            p.root(WALLET, "AdDetail", 20);
            p.event(TYPE_WINDOW_STATE_CHANGED, CAMPUS, CampusGuard.HOME, 1, null);
            p.tasks.advance(1600);
            p.event(TYPE_WINDOWS_CHANGED, WALLET, "View", 20, null);
            p.event(TYPE_WINDOW_CONTENT_CHANGED, WALLET, "View", 20, null);
            p.tasks.advance(300);
            p.stopped(CAMPUS, 1, 0, 0, false, WALLET);
            p.show(WALLET, "AdDetail", 20);
            p.stopped(WALLET, 1, 0, 0, false, null);
        }
        Phone p = campus();
        p.show(FISH, "AdDetail", 20);
        p.root = null;
        p.tasks.advance(3100);
        p.show(CAMPUS, CampusGuard.HOME, 5);
        check(!p.state.abandonedFrom(CAMPUS), "真实恢复才解除放弃");
        p.show(FISH, "AdDetail", 21);
        check(p.backs == 2, "真实恢复后允许新跳转");
    }

    private static void lateCountdownProbe() {
        for (int delay : new int[]{4999, 5000, 5001}) {
            Phone p = new Phone();
            AccessibilityNodeInfo button = p.countdown(41, 4);
            p.tasks.block(delay);
            button.text = "2S | 跳过";
            p.tasks.advance(1000);
            p.click(CAMPUS, 41, "other");
            p.stopped(CAMPUS, 0, 0, delay < 5000 ? 1 : 0, false, null);
        }
        Phone p = new Phone();
        AccessibilityNodeInfo button = p.countdown(41, 3);
        button.text = "2S | 跳过";
        p.duringShot = () -> p.tasks.block(5001);
        p.tasks.advance(200);
        check(p.tasks.now() >= 6201, "最后复核跨越截止时间");
        p.tasks.advance(1000);
        p.click(CAMPUS, 41, "other");
        p.stopped(CAMPUS, 0, 0, 0, false, null);
    }

    private static void rebindDuringRepeat() {
        for (int mode = 0; mode < 3; mode++) {
            Phone p = repeat();
            p.tasks.advance(149);
            Runnable stale = p.tasks.next();
            if (mode == 0) p.onUnbind(null);
            if (mode == 1) p.onInterrupt();
            Phone next = mode == 2 ? new Phone() : p;
            if (mode != 1) check(p.receiver == null, "旧绑定释放屏幕广播");
            if (mode == 0) next.onServiceConnected();
            check(next.receiver == next.field("screen", ScreenReceiver.class), "当前绑定监听屏幕广播");
            stale.run();
            p.tasks.advance(100);
            p.stopped(null, 2, 2, 0, false, null);
            check(!next.state.takeCampusReturn(WALLET, next.tasks.now()), "不继承补救");
            next.show(CAMPUS, CampusGuard.SPLASH, 1);
            // 窗口列表已切到新目标，活动根仍暂不可读。
            next.root(FISH, "AdDetail", 17);
            next.root = null;
            next.event(TYPE_WINDOW_STATE_CHANGED, FISH, "AdDetail", 17, null);
            next.root(FISH, "AdDetail", 17);
            int before = next.backs;
            stale.run();
            check(next.backs == before && next.coordinator.isActive() && next.tasks.size() == 1,
                    "旧回调不能提前执行新一代操作");
            next.tasks.advance(75);
            check(next.backs == before + 1, "新一代独立轮询");
        }
        Phone p = afterReturn();
        p.onInterrupt();
        check(!p.state.takeCampusReturn(WALLET, p.tasks.now()), "中断清空未消费资格");
        p = new Phone();
        p.countdown(41, 2);
        p.onUnbind(null);
        p.onServiceConnected();
        p.gestures.get(0).onCompleted(null);
        p.stopped(null, 0, 0, 1, false, null);
    }

    private static void boundaries() {
        for (boolean first : new boolean[]{false, true}) {
            for (boolean second : new boolean[]{false, true}) {
                Phone p = campus();
                p.results.add(first);
                p.results.add(second);
                p.show(FISH, "AdDetail", 20);
                p.show(FISH, "Detail", 20);
                p.tasks.advance(first ? 450 : 150);
                check(p.backs == 2 && p.results.isEmpty(), "BACK 组合 " + first + "/" + second);
                if (first || second) {
                    p.root(CAMPUS, CampusGuard.HOME, 1);
                    p.tasks.advance(75);
                    check(p.jumps == 1 && !p.coordinator.isActive()
                            && !p.state.abandonedFrom(CAMPUS), "至少一次派发且已确认");
                } else p.stopped(CAMPUS, 2, 0, 0, true, FISH);
            }
        }
        for (int dt : new int[]{-1, 0, 1}) {
            for (int threshold : new int[]{150, 450, 650}) {
                Phone p = campus();
                p.results.add(threshold != 150);
                p.show(FISH, "AdDetail", 20);
                if (threshold == 450) p.show(FISH, "Detail", 20);
                p.tasks.advance(75);
                p.tasks.block(threshold - 75 + dt);
                p.tasks.advance(0);
                check(p.backs == (dt < 0 ? 1 : 2), "重试边界 " + (threshold + dt));
            }
            Phone p = afterReturn();
            p.tasks.advance(1400 + dt);
            p.show(WALLET, "AdDetail", 12);
            check(p.backs == (dt < 0 ? 2 : 3), "冷却边界 " + (1500 + dt));
            for (String pkg : List.of(WALLET, VIDEO)) {
                p = campus();
                p.show(pkg, "AdDetail", 20);
                p.root = null;
                int limit = pkg.equals(VIDEO) ? 3000 : 1500;
                p.tasks.advance(limit + dt);
                check(p.coordinator.isActive() == (dt < 0), "监控边界 " + (limit + dt));
                if (dt >= 0) p.stopped(CAMPUS, 1, 0, 0, true, pkg);
            }
        }
    }


    private static void auditShortWindowAndUserTakeover() {
        for (int delay : new int[]{0, 20, 74, 75, 76}) {
            Phone p = campus();
            p.show(VIDEO, "AdDetail", 20);
            p.tasks.advance(675);
            check(p.backs == 2, "second BACK reached");
            p.show(VIDEO, "OtherWindow", 21);
            p.tasks.advance(delay);
            p.show(VIDEO, "AdDetail", 20);
            p.tasks.advance(1900);
            check(p.backs == 2, "even transient target A-B-A must revoke third BACK " + delay);
        }
        for (int elapsed : new int[]{0, 1299, 1300, 1301, 2500}) {
            Phone p = campus();
            p.tasks.advance(0);
            p.click(CAMPUS, 1, "user-control");
            p.tasks.advance(elapsed);
            p.countdown(1, 2);
            check(p.gestures.isEmpty(), "manual takeover before readable button " + elapsed);
        }
        Phone p = campus();
        p.tasks.advance(0);
        p.click(CAMPUS, 1, "user-control");
        p.tasks.advance(2500);
        p.countdown(2, 2);
        check(p.gestures.size() == 1, "new opening is not suppressed by previous manual takeover");

        for (boolean focused : new boolean[]{false, true}) {
            p = campus();
            int[] shots = {0};
            p.root(FISH, "AdDetail", 20);
            p.window.focused = focused;
            p.duringShot = () -> shots[0]++;
            p.event(TYPE_WINDOW_STATE_CHANGED, FISH, "AdDetail", 20, null);
            check(shots[0] == (focused ? 1 : 0), "do not request test screenshot of an unfocused window");
            check(p.backs == (focused ? 1 : 0), "focus protects BACK");
        }
        for (String cls : List.of("org.example.author.ReaderActivity", "org.example.reader.ReaderActivity",
                "org.example.reader.LoginActivity", "org.example.auth.EntryActivity",
                "org.example.oauth2.RedirectActivity", "org.example.reader.AuthorizationActivity")) {
            p = new Phone();
            p.show("org.example.reader", cls, 10);
            boolean protectedPage = !cls.endsWith("ReaderActivity");
            check(p.tracker.protectedWindow() == protectedPage, "auth class semantics " + cls);
            if (!protectedPage) check(p.scanner.session() != null, "normal reading page is not blocked");
        }
    }

    private static void splitTap() {
        for (int mode = 0; mode < 4; mode++) {
            Phone p = new Phone();
            String pkg = "org.example.reader";
            p.root(pkg, "SplashActivity", 5);
            AccessibilityNodeInfo button = new AccessibilityNodeInfo();
            button.pkg = pkg;
            button.windowId = 5;
            button.parent = p.root;
            button.text = "跳过";
            button.x = 800; button.y = 80; button.w = 120; button.h = 50;
            p.root.children.add(button);
            AccessibilityWindowInfo other = new AccessibilityWindowInfo();
            other.id = 6;
            other.type = mode == 2 ? 3 : 1;
            other.active = mode == 1;
            other.focused = mode == 2 || mode == 3;
            p.window.focused = mode != 3;
            p.list = List.of(other, p.window);
            p.event(TYPE_WINDOW_STATE_CHANGED, pkg, "SplashActivity", 5, null);
            p.event(TYPE_WINDOWS_CHANGED, pkg, "", 5, null);
            p.tasks.advance(100);
            check(p.gestures.size() == (mode == 0 ? 1 : 0), "画中画、分屏、浮层点击 " + mode);
        }
    }

    private static void backgroundSource() {
        Phone p = new Phone();
        p.show(FISH, "Detail", 2);
        AccessibilityWindowInfo pip = new AccessibilityWindowInfo();
        pip.id = 1;
        pip.active = pip.focused = false;
        p.list = List.of(pip, p.window);
        p.event(TYPE_WINDOW_STATE_CHANGED, CAMPUS, CampusGuard.SPLASH, 1, null);
        check(FISH.equals(p.tracker.currentPkg()), "后台校园不能成为来源");
        p.event(TYPE_WINDOW_STATE_CHANGED, FISH, "Detail", 2, null);
        p.tasks.advance(3001);
        check(p.backs == 0 && p.jumps == 0, "分屏前台重复事件不能误返回");
    }

    private static void splitBack() {
        for (String from : List.of(CAMPUS, "org.example.reader")) {
            Phone p = new Phone();
            p.show(from, "SplashActivity", 1);
            p.root(FISH, "Detail", 2);
            AccessibilityWindowInfo overlay = new AccessibilityWindowInfo();
            overlay.id = 3;
            overlay.type = 3;
            p.duringShot = () -> p.list = List.of(p.window, overlay);
            p.event(TYPE_WINDOW_STATE_CHANGED, FISH, "Detail", 2, null);
            p.tasks.advance(1600);
            check(p.backs == 0 && p.jumps == 0 && !p.coordinator.isActive(), "截屏期间浮层抢焦 " + from);
        }
    }

    private static void instantLock() {
        for (String dest : List.of(CAMPUS, "com.miui.home")) {
            Phone p = campus();
            p.show(VIDEO, "Detail", 2);
            check(p.backs == 1, "熄屏前首按");
            ScreenReceiver screen = p.field("screen", ScreenReceiver.class);
            p.broadcast(Intent.ACTION_SCREEN_OFF);
            p.event(TYPE_WINDOW_CONTENT_CHANGED, FISH, "View", 3, null);
            check(p.tasks.size() == 0 && !p.coordinator.isActive(), "黑屏内容事件不能重排补查");
            p.broadcast(Intent.ACTION_SCREEN_ON);
            android.app.KeyguardManager.locked = true;
            try {
                p.show(FISH, "Detail", 3);
                check(!screen.probe() && CAMPUS.equals(p.tracker.currentPkg()), "锁屏事件隔离");
            } finally {
                android.app.KeyguardManager.locked = false;
            }
            p.tasks.advance(1);
            p.show(dest, "HomeActivity", 4);
            check(p.state.inCooldown(CAMPUS, p.tasks.now()), "瞬解不能提前解除冷却");
            p.tasks.advance(3001);
            check(p.backs == 1 && p.jumps == 0 && !p.coordinator.isActive()
                    && !p.state.inCooldown(CAMPUS, p.tasks.now()), "解锁无迟到补按 " + dest);
        }
    }

    private static void lockedContent() {
        Phone p = new Phone();
        p.countdown(1, 2);
        check(p.gestures.size() == 1 && p.state.hasRecentAutoClick(CAMPUS, p.tasks.now()), "熄屏前触摸");
        p.broadcast(Intent.ACTION_SCREEN_OFF);
        check(!p.state.hasRecentAutoClick(CAMPUS, p.tasks.now()), "撤销旧触摸热区和回声");
        p.broadcast(Intent.ACTION_SCREEN_ON);
        android.app.KeyguardManager.locked = true;
        try {
            p.root(FISH, "Detail", 2);
            p.event(TYPE_WINDOW_CONTENT_CHANGED, FISH, "View", 2, null);
        } finally {
            android.app.KeyguardManager.locked = false;
        }
        p.tasks.advance(251);
        p.stopped(CAMPUS, 0, 0, 1, false, null);
    }

    private static void storm() {
        Phone p = campus();
        p.show(VIDEO, "Detail", 2);
        int initialReads = p.reads;
        for (int i = 0; i < 500; i++) {
            p.event(TYPE_WINDOW_CONTENT_CHANGED, i % 2 == 0 ? VIDEO : FISH, "View", 2, null);
            p.event(TYPE_WINDOW_STATE_CHANGED, VIDEO, "Detail", 2, null);
            if (i % 25 == 0) p.tasks.advance(1);
            check(p.backs == 1 && p.tasks.size() <= 1 && CAMPUS.equals(p.tracker.currentPkg())
                    && p.state.inCooldown(CAMPUS, p.tasks.now()), "风暴不重入 " + i);
        }
        check(p.reads == initialReads, "重复事件不额外查根");
        p.click(VIDEO, 2, "manual");
        p.tasks.advance(3100);
        p.stopped(CAMPUS, 1, 0, 0, false, VIDEO);
    }

    private static void chooserChain() {
        for (String relay : List.of(CLONE, "com.android.intentresolver")) {
            for (String target : List.of(WALLET, "com.taobao.taobao")) {
                Phone p = campus();
                p.show(relay, "ResolverActivity", 2);
                p.show(target, "Detail", 3);
                check(p.backs == 0 && target.equals(p.tracker.currentPkg()), "人工选择 " + relay);
                p.show(CAMPUS, CampusGuard.SPLASH, 4);
                p.click(CAMPUS, 4, "manual");
                p.tasks.advance(1);
                p.show(target.equals(WALLET) ? VIDEO : FISH, "Detail", 5);
                p.tasks.advance(2000);
                check(p.backs == 0 && p.jumps == 0 && p.gestures.isEmpty(), "选择后回跳再接管");
            }
        }
    }

    private static void manualBoundary() {
        for (String target : List.of(FISH, VIDEO)) {
            for (int dt : new int[]{1299, 1300, 1301}) {
                Phone p = campus();
                p.show(CLONE, "Chooser", 6);
                p.show(target.equals(VIDEO) ? WALLET : "com.taobao.taobao", "Detail", 7);
                p.show(CAMPUS, CampusGuard.SPLASH, 8);
                p.click(CAMPUS, 8, "manual");
                p.tasks.advance(dt);
                p.show(target, "Detail", 2);
                check(p.backs == (dt < 1300 ? 0 : 1), "人工宽限 " + dt + target);
            }
        }
    }

    private static void corruptPrefs() {
        android.content.Context context = new android.content.Context();
        SharedPreferences prefs = Prefs.sp(context);
        for (Object value : List.of("false", 0, false, Long.MAX_VALUE, Set.of("x"))) {
            prefs.values.put("key", value);
            check(Prefs.bool(context, "key", true) == !(value instanceof Boolean)
                    && !Prefs.bool(context, "key", false)
                    && Prefs.intValue(context, "key", -1) == (value instanceof Integer ? 0 : -1)
                    && Prefs.str(context, "key", "fallback").equals(value instanceof String ? value : "fallback")
                    && prefs.values.get("key") == value, "错型回退且保留原值 " + value);
        }
        check(Prefs.bool(null, "key", true) && Prefs.intValue(context, null, 42) == 42
                && Prefs.str(null, null, null) == null, "空上下文及键返回默认值");
    }

    public static void run() {
        corruptPrefs();
        splitTap();
        backgroundSource();
        splitBack();
        instantLock();
        lockedContent();
        storm();
        chooserChain();
        manualBoundary();
        auditShortWindowAndUserTakeover();
        repeatSensitiveFallthrough();
        firstCrossPackageFocusLoss();
        repeatInputDuringShot();
        repeatWindowSwapAt149();
        protectionSurvivesIgnoredState();
        userClickThenThirdTarget();
        userClickWhileSettling();
        staleSourceCannotConfirm();
        landingWindowABA();
        countdownWindowABA();
        abandonedStaleSource();
        lateCountdownProbe();
        rebindDuringRepeat();
        boundaries();
        check(Log.warnings == 2, "仅两次故意注入的异常 " + Log.warnings);
        System.out.println("ServiceEventTest passed: " + checks + " (22 scenarios + boundaries)");
    }
}

// 只替代系统外设、持久层与 UI。统计经过真实 onJumpConfirmed / onSkipped 出口。
class StatsDb { static final int TYPE_JUMP = 1, TYPE_SKIP = 2; }
class StatsRecorder {
    static void refresh(Object c) {}
    static void record(Object c, String pkg, int type, String msg, ShotFiles.Request shot) {
        ServiceEventTest.Phone phone = (ServiceEventTest.Phone) c;
        if (type == StatsDb.TYPE_JUMP) phone.jumps++;
        else phone.skips++;
    }
}
class RuleStore {
    static void ensureDefaults(Object c) {}
    static List<Rule> all(Object c) { return List.of(new Rule("*", Rule.TYPE_TEXT, RuleMatcher.SKIP_REGEX, 0, true)); }
    static Set<String> specialPkgs(List<Rule> rules) { return Set.of(BlockEngine.SPECIAL_PKG); }
}
class ShotCapture {
    ShotCapture(Object c) {}
    static boolean supported() { return false; }
    ShotFiles.Request capture(String pkg) { return null; }
}
class Notify {
    static void cancelAlert(Object c) {}
    static void warnDisabled(Object c) {}
}
class AppLabel { static String name(Object c, String pkg) { return pkg; } }
class R { static class string { static final int hint_jump=1, hint_campus=2, hint_skip=3; } }
