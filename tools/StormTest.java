package com.qingping.clean;

import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static android.content.Intent.*;
import static android.view.accessibility.AccessibilityEvent.*;

/** W6。真实服务、广播、控制器与虚拟主线程。不依赖设备或系统墙钟。 */
public final class StormTest {
    private static final String A = BlockEngine.SPECIAL_PKG, B = "com.taobao.idlefish";
    private static final String C = "example.reader", D = "com.ss.android.ugc.aweme";
    private static final String PAY = "com.eg.android.AlipayGphone";
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    private static final class Phone extends ServiceEventTest.Phone {
        Runnable onList;
        @Override public List<AccessibilityWindowInfo> getWindows() {
            if (onList != null) onList.run();
            return list;
        }

        void start() { show(A, CampusGuard.SPLASH, 1); }

        AccessibilityNodeInfo skip(int window) {
            root(C, "Splash", 5);
            AccessibilityNodeInfo button = new AccessibilityNodeInfo();
            button.pkg = C;
            button.text = "跳过";
            button.windowId = window;
            button.x = 800; button.y = 80; button.w = 120; button.h = 50;
            root.children.add(button);
            event(TYPE_WINDOW_STATE_CHANGED, C, "Splash", 5, null);
            return button;
        }
    }

    private static void splitMatrix() {
        for (int type : new int[]{1, 3, 4, 5}) {
            for (int mask = 0; mask < 64; mask++) {
                Phone p = new Phone();
                p.start();
                p.root(B, "Detail", 2);
                p.window.active = (mask & 1) != 0;
                p.window.focused = (mask & 2) != 0;
                p.window.display = (mask >> 4) & 1;
                AccessibilityWindowInfo other = new AccessibilityWindowInfo();
                other.id = (mask & 32) == 0 ? 3 : 2;
                other.type = type;
                other.active = (mask & 4) != 0;
                other.focused = (mask & 8) != 0;
                p.list = List.of(p.window, other);
                p.event(TYPE_WINDOW_STATE_CHANGED, B, "Detail", 2, null);
                check(p.backs == (mask == 3 ? 1 : 0) && p.jumps == 0, "分屏 " + type + "/" + mask);
            }
        }
    }

    private static void displayChurn() {
        Phone p = new Phone();
        p.show(C, "Reader", 7);
        for (int i = 0; i < 256; i++) {
            p.root(B, "Video", 8);
            p.window.display = i % 4;
            if (p.window.display == 0) {
                // 主屏画中画窗口可见，但焦点仍属于阅读器。
                p.window.focused = false;
                p.window.active = false;
                AccessibilityWindowInfo reader = new AccessibilityWindowInfo();
                reader.id = 7;
                p.list = List.of(reader, p.window);
            }
            p.event(TYPE_WINDOW_STATE_CHANGED, B, "Video", 8, null);
            p.event(TYPE_WINDOWS_CHANGED, B, "Video", 8, null);
            p.tasks.advance(5);
            check(C.equals(p.tracker.currentPkg()) && p.backs == 0 && p.gestures.isEmpty()
                    && p.scanner.session() == null, "副屏或无焦点画中画 " + i);
        }
        p.show(B, "com.android.wm.shell.pip.phone.PipMenuActivity", 8);
        check(C.equals(p.tracker.currentPkg()) && p.backs == 0, "画中画操作菜单不触发返回");
        p.show("reader.next", "Reader", 8);
        check("reader.next".equals(p.tracker.currentPkg()), "重新获得主屏焦点可复用窗口号");
    }

    private static void staleOwnership() {
        for (int mode = 0; mode < 5; mode++) {
            Phone p = new Phone();
            p.show(C, "Reader", 7);
            if (mode == 1) p.root = null;
            if (mode == 2) p.root.windowId = 8;
            if (mode == 3) p.list = List.of();
            if (mode == 4) p.list = null;
            p.event(TYPE_WINDOW_STATE_CHANGED, A, CampusGuard.SPLASH, 7, null);
            check(C.equals(p.tracker.currentPkg()), "旧 ID 不能转交来源 " + mode);
            p.show(C, "Reader", 7);
            check(p.backs == 0, "旧列表不能使真实前台遭 BACK");
        }
    }

    private static void staleSamePackage() {
        for (int mode = 0; mode < 5; mode++) {
            Phone p = new Phone();
            p.show(C, "Reader", 7);
            p.tasks.advance(13000);
            if (mode == 1) p.window.id = 8; // 列表领先活动根
            if (mode == 2) p.root.windowId = 8; // 活动根领先列表
            if (mode >= 3) p.root(C, "Detail", 8);
            if (mode == 3) p.window.focused = false;
            p.event(TYPE_WINDOW_STATE_CHANGED, C, "Detail", 8, null);
            p.show("com.android.chrome", "Browser", 9);
            check(p.backs == (mode == 4 ? 1 : 0), "仅真实同包前台可续期 1200 ms 瞬时拦截 " + mode);
        }
    }

    private static void staleLauncher() {
        for (String pkg : List.of("com.miui.home", "com.android.settings")) {
            Phone p = new Phone();
            p.countdown(41, 2);
            p.event(TYPE_WINDOW_STATE_CHANGED, pkg, "Main", 99, null);
            check(A.equals(p.tracker.currentPkg()), "后台系统页不能接管来源 " + pkg);
            p.countdown(41, 2);
            check(p.gestures.size() == 1 && A.equals(p.tracker.currentPkg()), "后台系统页不能清空校园去重 " + pkg);
            p.show(pkg, "Main", 99);
            check(pkg.equals(p.tracker.currentPkg()) && p.backs == 0, "真实系统页仅切换归属 " + pkg);
            p.show(A, CampusGuard.HOME, 40);
            p.countdown(41, 2);
            p.tasks.advance(500);
            check(p.gestures.size() == 2, "真实离开后新会话允许编号复用 " + pkg);
        }
    }

    private static void cooldownProbe() {
        for (int type : new int[]{TYPE_WINDOW_CONTENT_CHANGED, TYPE_WINDOWS_CHANGED}) {
            for (int age : new int[]{1499, 1500, 1501}) {
                Phone p = new Phone();
                p.start();
                p.show(B, "Detail", 2);
                p.show(A, CampusGuard.HOME, 3);
                p.tasks.advance(age);
                p.root(B, "Detail", 4);
                p.onList = () -> {
                    p.onList = null;
                    p.tasks.block(2); // 焦点查询可能跨越冷却截止时间
                };
                p.event(type, B, "View", 4, null);
                p.tasks.advance(250);
                check(p.backs == (age < 1500 ? 1 : 2) && p.jumps == 1 && A.equals(p.tracker.currentPkg()),
                        "按事件到达时的冷却判定 " + type + "/" + age);
            }
        }
    }

    private static void staleButton() {
        for (int id : new int[]{-1, 4, 5}) {
            Phone p = new Phone();
            p.skip(id);
            p.tasks.advance(500);
            check(p.gestures.size() == (id == 5 ? 1 : 0), "控件与活动根窗口一致 " + id);
        }
    }

    private static void delayedCheck() {
        for (int event : new int[]{TYPE_WINDOW_CONTENT_CHANGED, TYPE_WINDOWS_CHANGED}) {
            for (int id : new int[]{-1, 20, 21}) {
                for (int age : new int[]{250, 1499, 1500, 1501, 60000}) {
                    Phone p = new Phone();
                    p.start();
                    p.root(B, "Detail", id);
                    p.event(event, B, "View", id, null);
                    p.root(B, "Detail", 20);
                    p.tasks.block(age);
                    p.tasks.advance(0);
                    check(p.backs == (id == 20 && age < 1500 ? 1 : 0),
                            "补查窗口与原时限 " + event + "/" + id + "/" + age);
                }
            }
        }
    }

    private static void confirmationRace() {
        for (int mode = 0; mode < 4; mode++) {
            Phone p = new Phone();
            p.skip(5);
            p.root.children.clear();
            p.gestures.get(0).onCompleted(null);
            p.tasks.advance(150);
            int action = mode;
            p.onList = () -> {
                p.onList = null;
                if (action == 1) p.tasks.block(3000);
                if (action == 2) p.broadcast(ACTION_SCREEN_OFF);
                if (action == 3) android.app.KeyguardManager.locked = true;
            };
            try {
                p.tasks.advance(200);
                check(p.skips == (mode == 0 ? 1 : 0), "最后一次焦点复核失效 " + mode);
            } finally {
                android.app.KeyguardManager.locked = false;
            }
        }
    }

    private static void pendingShake() {
        Phone p = new Phone();
        p.show(C, "Reader", 1);
        p.tasks.advance(13000);
        Looper.worker = true;
        try {
            ClearScreenService.onShakeDetected(SystemClock.elapsedRealtime());
        } finally {
            Looper.worker = false;
        }
        Runnable old = p.tasks.next();
        p.broadcast(ACTION_SCREEN_OFF);
        p.broadcast(ACTION_SCREEN_ON);
        p.broadcast(ACTION_USER_PRESENT);
        old.run();
        p.tasks.advance(1);
        p.show(B, "Detail", 2);
        check(p.backs == 0 && B.equals(p.tracker.currentPkg()), "熄屏前排队的摇动不能在瞬解后重建证据");
    }

    private static void wakeReplay() throws Exception {
        for (String first : List.of(ACTION_SCREEN_ON, ACTION_USER_PRESENT)) {
            for (int off : new int[]{0, 1, 19999, 20000, 20001, 86400000}) {
                for (int type : new int[]{TYPE_WINDOW_STATE_CHANGED, TYPE_WINDOW_CONTENT_CHANGED, TYPE_WINDOWS_CHANGED}) {
                    Phone p = new Phone();
                    p.start();
                    AccessibilityEvent old = new AccessibilityEvent();
                    old.type = type; old.pkg = B; old.cls = "Detail"; old.window = 2;
                    p.tasks.advance(1);
                    p.broadcast(ACTION_SCREEN_OFF);
                    PowerManager.interactive = false;
                    try {
                        p.broadcast(first);
                        check(p.field("screen", ScreenReceiver.class).screenOff(), "不可交互时忽略迟到广播");
                    } finally {
                        PowerManager.interactive = true;
                    }
                    SystemClock.sleepMs = off;
                    p.broadcast(first);
                    p.broadcast(ACTION_SCREEN_ON);
                    p.broadcast(ACTION_USER_PRESENT);
                    ScreenReceiver screen = p.field("screen", ScreenReceiver.class);
                    var field = ScreenReceiver.class.getDeclaredField("handler");
                    field.setAccessible(true);
                    Handler unlock = (Handler) field.get(screen);
                    check(unlock.size() == (off < 20000 ? 0 : 5), "解锁阈值与去重 " + off);
                    p.root(B, "Detail", 2);
                    p.onAccessibilityEvent(old);
                    p.tasks.advance(251);
                    check(p.backs == 0 && p.gestures.isEmpty(), "旧事件不能跨熄屏 " + type);
                    p.show(B, "Detail", 2);
                    check(p.backs == 1, "新状态仍可独立判定 " + off);
                }
            }
        }
    }

    private static void fiveHops() {
        for (int age : new int[]{1, 1499, 1500, 1501}) {
            Phone p = new Phone();
            p.start();
            p.show(B, "Detail", 2);
            p.show(C, "Reader", 3);
            p.show(D, "Detail", 4);
            p.show(A, CampusGuard.HOME, 5);
            check(p.backs == 2 && p.jumps == 0 && A.equals(p.tracker.currentPkg()), "第三包打断两次返回");
            p.tasks.advance(age);
            p.show(B, "Detail", 6);
            check(p.backs == (age < 1500 ? 2 : 3), "C 的 BACK 不能覆盖 A 的冷却 " + age);
        }
    }

    // 从 A 出发，每跳改包。全链短于 450 ms，且不含站内广告事件，故无任何补按资格。
    private static void boundedChains() {
        String[] pkgs = {A, B, C, D, PAY};
        int explored = 0;
        for (int hops = 3; hops <= 5; hops++) {
            for (int code = 0; code < (1 << (2 * hops)); code++) {
                Phone p = new Phone();
                p.start();
                Set<String> attempted = new HashSet<>();
                int previous = 0;
                for (int i = 0; i < hops; i++) {
                    int next = (previous + 1 + ((code >> (2 * i)) & 3)) % pkgs.length;
                    String dest = pkgs[next], owner = p.tracker.currentPkg();
                    int backs = p.backs, jumps = p.jumps;
                    p.tasks.advance(10);
                    p.show(dest, dest.equals(PAY) ? "CashierActivity" : dest.equals(A) ? CampusGuard.HOME : "Detail",
                            2 + (i % 3));
                    if (p.backs != backs) {
                        if (p.backs != backs + 1 || dest.equals(PAY) || owner.equals(PAY)
                                || dest.equals(owner) || !attempted.add(owner)) {
                            throw new AssertionError("非法 BACK " + hops + "/" + code + "/" + i);
                        }
                    }
                    if (p.jumps > p.backs || (p.jumps != jumps && !dest.equals(owner))
                            || !p.gestures.isEmpty() || p.tasks.size() > 1) {
                        throw new AssertionError("非法确认或任务堆积 " + hops + "/" + code + "/" + i);
                    }
                    previous = next;
                }
                explored++;
            }
        }
        check(explored == 1344, "穷举 3–5 跳");
    }

    private static void clockMatrix() {
        for (long start : new long[]{0, 10000, Long.MAX_VALUE - 10000}) {
            JumpState state = new JumpState();
            state.markBackAttempt(A, start);
            state.markBackAttempt(C, start + 1);
            state.markAbandoned(A, B, start);
            for (long now : new long[]{start - 1, start, start + 1, start + 1499, start + 1500,
                    start + 1501, Long.MAX_VALUE, start + 1501}) {
                check(state.inCooldown(A, now) == (now >= start && now < start + 1500)
                        && state.inCooldown(C, now) == (now > start && now <= start + 1500)
                        && state.isAbandoned(A, B), "单调时钟边界 " + start + "/" + now);
            }
        }
        for (long sleep : new long[]{0, 1, 1499, 1500, 1501, 86400000}) {
            Phone p = new Phone();
            p.start();
            p.show(B, "Detail", 2);
            Runnable stale = p.tasks.next();
            p.broadcast(ACTION_SCREEN_OFF);
            SystemClock.sleepMs = sleep;
            p.broadcast(ACTION_USER_PRESENT);
            stale.run();
            check(p.state.inCooldown(A, SystemClock.elapsedRealtime()) == (sleep < 1500)
                    && p.state.isAbandoned(A, B) && p.backs == 1 && p.jumps == 0, "深睡与到期 " + sleep);
        }
    }

    private static void backgroundRemnant() {
        for (int id : new int[]{-1, 2, 3}) {
            Phone p = new Phone();
            p.show(C, "Reader", 1);
            p.show(B, "Detail", 2);
            p.event(TYPE_WINDOW_STATE_CHANGED, B, "Detail", id, null);
            p.tasks.advance(500);
            check(p.backs == (id == 2 ? 2 : 1), "后台同包窗口不能授予前台补按 " + id);
        }
    }

    private static void paymentAndRepeat() {
        for (String sensitive : List.of("CashierActivity", "LoginActivity", "PayActivity")) {
            for (String target : List.of(B, D, PAY)) {
                Phone p = new Phone();
                p.start();
                p.show(PAY, sensitive, 2);
                p.show(A, CampusGuard.HOME, 3);
                check(p.backs == 0 && p.scanner.session() == null, "支付回跳只恢复归属");
                p.show(target, "Detail", 4);
                if (target.equals(PAY)) {
                    check(p.backs == 0 && PAY.equals(p.tracker.currentPkg()), "支付调用方回跳保留豁免");
                    continue;
                }
                check(p.backs == 1 && p.jumps == 0, "新外跳独立判定");
                p.show(A, CampusGuard.HOME, 5);
                p.show(target, "Detail", 6);
                p.tasks.advance(151);
                check(p.backs == 1 && p.jumps == 1, "没有站内广告证据不得二跳");
            }
        }
    }

    private static void staleLandingReturn() {
        Phone p = new Phone();
        p.start();
        p.show(A, CampusGuard.LANDING, 11);
        p.event(TYPE_WINDOW_STATE_CHANGED, A, CampusGuard.HOME, 12, null);
        p.root(A, "OtherPage", 12);
        p.tasks.advance(150);
        check(p.jumps == 0, "失配的首页事件不能留给复用编号的新页确认");
    }

    private static void thirdBackABA() {
        for (String cls : List.of("Other", "android.widget.FrameLayout", "android.view.View", "Toast")) {
            Phone p = new Phone();
            p.start();
            p.show(D, "Detail", 2);
            p.tasks.advance(675);
            p.event(TYPE_WINDOW_STATE_CHANGED, D, cls, 3, null);
            p.event(TYPE_WINDOW_STATE_CHANGED, D, "Detail", 2, null);
            p.tasks.advance(2400);
            check(p.backs == 2 && p.jumps == 0, "换窗即撤销第三次资格 " + cls);
        }
    }

    private static void rateStorm() {
        for (int age : new int[]{119, 120, 121}) {
            Phone p = new Phone();
            p.show(C, "Reader", 7);
            p.tasks.advance(13000);
            p.show(C, "Reader", 7);
            int reads = p.reads;
            p.tasks.advance(age);
            p.show(C, "Reader", 7);
            check(p.reads - reads == (age < 120 ? 0 : 1), "普通重复事件查根边界 " + age);
            p.tasks.advance(1201 - age);
            p.show("com.android.chrome", "Browser", 9);
            check(p.backs == (age < 120 ? 0 : 1), "被合并的事件不能续期 " + age);
        }
        for (int hz : new int[]{50, 100, 200}) {
            for (String target : List.of(B, D)) {
                Phone p = new Phone();
                p.start();
                p.show(target, "Detail", 2);
                int reads = p.reads;
                for (int i = 0; i < hz * 3; i++) {
                    p.event(i % 2 == 0 ? TYPE_WINDOW_STATE_CHANGED : TYPE_WINDOW_CONTENT_CHANGED,
                            target, "Detail", 2, null);
                    p.tasks.advance(1000 / hz);
                    check(p.tasks.size() <= 1 && p.jumps == 0 && p.gestures.isEmpty(), "单路监控 " + hz);
                }
                check(p.backs == (target.equals(D) ? 3 : 2) && p.reads - reads <= 48,
                        "限次与查询上限 " + hz + "/" + target + "/" + (p.reads - reads));
            }
        }
    }

    public static void run() throws Exception {
        splitMatrix();
        displayChurn();
        staleOwnership();
        staleSamePackage();
        staleLauncher();
        cooldownProbe();
        staleButton();
        delayedCheck();
        confirmationRace();
        pendingShake();
        wakeReplay();
        fiveHops();
        boundedChains();
        clockMatrix();
        backgroundRemnant();
        paymentAndRepeat();
        staleLandingReturn();
        thirdBackABA();
        rateStorm();
        System.out.println("StormTest passed: " + checks);
    }
}
