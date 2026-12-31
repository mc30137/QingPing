package com.qingping.clean;

import java.util.TreeMap;

import static com.qingping.clean.WindowTracker.Action.*;
import static com.qingping.clean.WindowTracker.CampusWindow.*;
import static com.qingping.clean.WindowTracker.Probe.*;

public final class WindowTest {
    private static final String HOME = "com.miui.home";
    private static final String APP = "com.baidu.netdisk";
    private static final String TARGET = "com.taobao.taobao";
    private static final String AUTH = "com.android.permissioncontroller";
    private static final WindowTracker.Options SETTINGS =
            new WindowTracker.Options(true, false, true, true);
    private static int checks;

    private static void check(boolean ok, String caseName) {
        if (!ok) {
            throw new AssertionError(caseName);
        }
        checks++;
    }

    private static WindowTracker.Change state(WindowTracker w, String pkg, long time) {
        return w.onState(pkg, "MainActivity", time, null, SETTINGS);
    }

    private static void regressions() {
        WindowTracker w = new WindowTracker();
        check(!w.dueForProbe(-1) && w.dueForProbe(0) && !w.dueForProbe(0)
                && !w.dueForProbe(249) && w.dueForProbe(250), "零时刻只探测一次");
        state(w, APP, 1000);
        w.protect(AUTH, 7);
        check(w.onUnlock(APP, "Main", 999, true) == RETRY && w.sameProtectedWindow(7),
                "回退时间不能解除授权保护");
        w.protect(null);
        check(w.onUnlock(APP, "Main", 10000, true) == OPEN, "新窗口独立计时");
        for (long bad : new long[]{Long.MIN_VALUE, -1, 0, 999, 9999}) {
            w.recoverOwner(TARGET, bad);
            check(state(w, TARGET, bad).action == IGNORE && APP.equals(w.currentPkg())
                    && !w.onWindowsChanged(HOME, "Main", bad, null)
                    && w.onUnlock(APP, "Main", bad, true) == RETRY, "回退不提交 " + bad);
        }
        check(state(w, APP, 10001).gap == 9001, "回退与补扫不污染来源计时");
        for (String bad : new String[]{null, "", " ", "null", "x".repeat(1025), "x\u0000y",
                "com.android.wm.shell.pip.phone.PipMenuActivity", "com.android.systemui.pip.phone.PipMenuActivity"}) {
            check(w.onState(TARGET, bad, 10002, null, SETTINGS).action == IGNORE
                    && APP.equals(w.currentPkg()), "缺失、畸形类名或画中画菜单不提交");
        }
        w.recoverOwner(null, 11000);
        w.recoverOwner(AUTH, 11000);
        check(APP.equals(w.currentPkg()) && WindowTracker.ignoredState("bad pkg", "Main"), "拒绝异常归属");
        check(w.onUserClick(APP, 10900) && state(w, TARGET, 10899).action == IGNORE
                && !w.onUserClick(TARGET, 10800) && w.jumpState().hasRecentUserClick(APP, 11000),
                "回退不能绕过或覆盖人工点击保护");
        check(w.onState("reader.app", "Main", 11000, null, SETTINGS, () -> {
            w.resetSession();
            return true;
        }).action == IGNORE && w.currentPkg() == null, "复核期间重绑作废旧事件");
        java.util.Random random = new java.util.Random(7123);
        WindowTracker.Options off = new WindowTracker.Options(false, false, false, false);
        String owner = null;
        for (int i = 0; i < 2048; i++) {
            String pkg = "reader.p" + i;
            boolean focused = random.nextBoolean();
            WindowTracker.Change change = w.onState(pkg, "Reader", i, null, off, () -> focused);
            if (focused) owner = pkg;
            check(java.util.Objects.equals(owner, w.currentPkg())
                    && change.action == (focused ? START : IGNORE), "快速焦点切换 " + i);
        }
    }

    private static void windows() {
        WindowTracker w = new WindowTracker();
        check(w.dueForProbe(1000) && !w.dueForProbe(1249) && w.dueForProbe(1250), "层级节流");
        check(state(w, HOME, 2000).action == KEEP, "桌面不扫描");
        check(w.onWindowsChanged(APP, null, 2300, null), "先收到层级变化");
        SplashSession s = new SplashSession(APP, 2300, false);
        WindowTracker.Change first = w.onState(APP, "Splash", 2600, s, SETTINGS);
        check(first.action == KEEP && HOME.equals(first.from) && first.gap == 600, "层级变化不提交跨包状态");
        check(!w.onWindowsChanged(APP, null, 4300, s), "同包窗口保持会话");
        check(!w.onWindowsChanged(TARGET, null, 4500, s), "广告落地页不提前轮询");
        check(state(w, AUTH, 4700).action == IGNORE, "权限窗口不改状态");
        check(w.onState(APP, "android.widget.Toast", 4800, s, SETTINGS).action == IGNORE, "浮层");
        WindowTracker.Change blocked = state(w, TARGET, 5300);
        check(blocked.action == BLOCK && APP.equals(blocked.from) && blocked.gap == 2700, "跨包拦截");
        check(state(w, APP, 5600).action == KEEP, "被拦目标不成为来源");
        check(w.onUnlock(APP, null, 5700, true) == ALREADY_OPEN, "重复开窗");
        w.protect("android");
        check(!w.onWindowsChanged("com.example.other", null, 28000, null), "保护期间不启动层级扫描");
        check(w.onUnlock(AUTH, null, 30000, true) == RETRY, "解锁授权窗口");
        check(w.onUnlock(HOME, null, 30100, true) == RETRY, "解锁桌面");
        check(w.onUnlock(APP, "PermissionDialog", 30200, true) == RETRY, "同包权限框");
        check(w.onUnlock(APP, "Main", 30900, false) == RETRY && w.protectedWindow(), "解锁失焦不清保护");
        check(w.onUnlock(APP, null, 31000, true) == OPEN, "长熄屏返回原应用");
        check(!w.protectedWindow(), "解锁确认真实前台后清除旧系统窗口保护");
        w.protect(APP);
        check(w.onUnlock(APP, "MainActivity", 32000, true) == RETRY && w.protectedWindow(), "同包授权仍保护");
        w.protect(null);
        blocked = state(w, TARGET, 33000);
        check(blocked.action == BLOCK && blocked.gap == 27400, "解锁只刷新防护期");
        state(w, HOME, 36000);
        check(state(w, APP, 37000).action == START, "桌面重开");
        state(w, "com.tencent.mm", 40000);
        check(!w.onWindowsChanged(APP, null, 45000, null), "微信回跳层级事件");
        WindowTracker.Change back = state(w, APP, 45001);
        check(back.action == KEEP && back.returning, "微信回跳状态事件");
        check(w.onState(APP, "MainActivity", 46000, null, SETTINGS).action == KEEP, "内部切页");
        check(w.onState(HOME, "Home", 47000, s, SETTINGS).action == LEAVE, "离开清理旧会话");
        state(w, BlockEngine.SPECIAL_PKG, 48000);
        check(state(w, "com.example.app", 50500).action == BLOCK, "专属来源");
        w = new WindowTracker();
        state(w, APP, 1000);
        s = new SplashSession(APP, 1000, false);
        s.confirmedAt = 1900;
        check(w.onState(TARGET, "Main", 4000, s, SETTINGS).action == START, "跳过后防护早停");
        w = new WindowTracker();
        state(w, APP, 1000);
        check(w.onUnlock("com.example.other", null, 30000, true) == OPEN, "解锁探测跨包");
        check(APP.equals(state(w, "com.example.other", 31000).from), "解锁探测不改来源");
    }

    private static void campus() {
        WindowTracker w = new WindowTracker();
        String sport = BlockEngine.SPECIAL_PKG;
        state(w, TARGET, 1000);
        check(state(w, sport, 10000).action == START, "从商业应用进入校园");
        w.onUserClick(sport, 19900);
        check(state(w, TARGET, 20000).action != BLOCK, "校园用户点击优先于严格分支");
        w = new WindowTracker();
        state(w, sport, 10000);
        check(state(w, TARGET, 20000).action == BLOCK, "没有人工介入的首页商业跳转");
        check(w.campusTarget(TARGET) && !w.campusTarget(AUTH), "无状态事件的目标过滤");
        check(state(w, "com.xiaomi.market", 400000).action == BLOCK, "五分钟后商店跳转");
        check(state(w, sport, 401000).action == START, "返回校园恢复扫描");
        w.campusAdInteraction(408000);
        check(state(w, "com.example.promo", 409000).action == BLOCK, "横幅引发未知包跳转");
        check(w.onState("com.tencent.mm", "WalletPay", 409100, null, SETTINGS).action != BLOCK,
                "真实收银台豁免");
        w = new WindowTracker();
        state(w, sport, 10000);
        check(w.onState(TARGET, "Main", 30000, null,
                new WindowTracker.Options(true, false, true, false)).action != BLOCK, "关闭增强");
        w = new WindowTracker();
        state(w, sport, 10000);
        w.campusAdInteraction(11000);
        check(state(w, "com.example.other", 20000).action == START, "交互过期不滥拦");
        check(!w.campusTarget(TARGET), "离开校园后不影响其他包");
    }

    private static void campusRedirects() {
        String sport = BlockEngine.SPECIAL_PKG;
        String promo = "com.example.promo";
        WindowTracker w = new WindowTracker();
        state(w, sport, 1000);
        check(CampusGuard.lightMotion(true, 0.6) && !CampusGuard.lightMotion(true, 0.2)
                && CampusGuard.lightMotion(false, 11.4) && !CampusGuard.lightMotion(false, 9.8),
                "校园能识别小幅扭动，平放无信号");
        check(!w.campus.recordMotion(999) && w.campus.recordMotion(12000), "仅采纳开屏期间微动");
        check(!w.jumpState().hasActiveShake(sport, 12000), "微动不写入通用摇动记录");
        check(state(w, promo, 15000).action == BLOCK, "微动后延迟跨包跳转");
        check(!w.campus.recordMotion(15000) && !w.campus.afterMotion(16001, true),
                "微动不能自我续期");
        check(state(w, promo, 16001).action != BLOCK, "微动过期不拦普通包");
        check(!w.campus.watching(16002, true), "离开校园清除微动");
        w = new WindowTracker();
        state(w, sport, 1000);
        w.campusAdInteraction(5000);
        check(w.campusRetry(TARGET, 11000, true) && !w.campusRetry(AUTH, 11000, true),
                "校园广告有界补救只对商业目标生效");
        check(state(w, promo, 11000).action == BLOCK, "跳过六秒后的广告冷启动");
        check(w.campusWindow(sport, CampusGuard.LANDING + "Other", 8, 11000, SETTINGS) == NORMAL
                && w.campusWindow(sport + ".other", CampusGuard.LANDING, 8, 11000, SETTINGS) == NORMAL
                && w.campusWindow(sport, CampusGuard.LANDING, -1, 11000, SETTINGS) == IGNORE_LANDING,
                "透明层、近似类名、近似包名、无窗口均不触发站内返回");
        check(w.campusWindow(sport, CampusGuard.LANDING, 8, 11000, SETTINGS) == LANDING, "识别指定校园广告页");
        check(w.campusWindow(sport, CampusGuard.LANDING, 10, 14000, SETTINGS) == IGNORE_LANDING,
                "过期不拦站内网页");
        w.onAutoClick(sport, 15000, 1, "skip");
        w.campusAdInteraction(15000);
        check(w.jumpState().consumeEcho(sport, 15100, 1, "skip") && w.campus.watching(15200, true), "自身手势回声不终止保护");
        check(w.onUserClick(sport, 15700) && !w.campus.watching(15800, true)
                && !w.campus.recordMotion(15800), "普通功能点击结束微动和延迟保护");
        check(w.onUserClick(sport, 18000, true) && w.campus.recordMotion(19000), "新的广告交互重新生效");
        w.campus.clear();
        check(w.campusWindow(sport, CampusGuard.LANDING, 9, 19000, SETTINGS) == IGNORE_LANDING,
                "熄屏或移除白名单清空保护");
        check(CampusGuard.systemRelay("com.miui.systemAdSolution", "com.miui.app.deeplink.DeepLinkActivity")
                && !CampusGuard.systemRelay(sport, "com.miui.app.deeplink.DeepLinkActivity"),
                "系统广告深链中转要求包名和类名同时符合");
        w.onState(sport, CampusGuard.SPLASH, 20000, null, SETTINGS);
        check(w.campus.watching(20010, true), "同包再次开屏重新保护");
        check(!w.campus.recordMotion(33000), "平常使用校园不采纳轻微移动");
        WindowTracker caller = new WindowTracker();
        state(caller, promo, 1000);
        state(caller, sport, 3000);
        caller.campusAdInteraction(6000);
        check(state(caller, promo, 12000).action != BLOCK, "扩展防护不能拦截回原调用方");
        for (int i = 0; i < 10; i++) {
            w = new WindowTracker();
            state(w, sport, 1000);
            if (i == 0) w.campus.recordMotion(11000);
            else w.campusAdInteraction(6000);
            if (i == 1) w.onUserClick(sport, 12500);
            if (i == 2) w.jumpState().markAbandoned(sport, promo, 12500);
            if (i == 3) w.jumpState().markBackAttempt(sport, 12500);
            if (i == 4) w.campus.clear();
            String to = i == 5 ? AUTH : i == 6 ? "com.tencent.mm" : promo;
            WindowTracker.Options options = new WindowTracker.Options(i != 7, false, i != 0, i != 8);
            check(w.onState(to, i == 9 ? "WalletPay" : "Main", 13000, null, options).action != BLOCK,
                    "延迟外跳保护不能绕过开关、人工、放弃、冷却、授权或支付 " + i);
        }
    }

    private static void isolation() {
        WindowTracker w = new WindowTracker();
        String other = "com.example.b";
        state(w, APP, 1000);
        check(w.onUserClick(APP, 1500), "A内记录用户点击");
        check(state(w, other, 1800).action == START, "切入B");
        check(state(w, TARGET, 2200).action == BLOCK, "A内点击不豁免B到C的跳转");

        w = new WindowTracker();
        state(w, APP, 1000);
        w.onAutoClick(APP, 1200, 1, "skip");
        check(state(w, other, 1300).action == START, "自动点击后切入B");
        check(w.onUserClick(other, 1400), "B内点击不被A的自动点击回声过滤");
        check(state(w, "tv.danmaku.bili", 1500).action == START, "A的自动点击不触发B的热区误判");

        w = new WindowTracker();
        state(w, APP, 1000);
        w.onShake(1200);
        check(state(w, other, 1500).action == START, "摇动后切入B");
        SplashSession sB = new SplashSession(other, 1500, false);
        sB.confirmedAt = 1500;
        check(w.onState(TARGET, "MainActivity", 3050, sB, SETTINGS).action == START, "A的摇动状态不继承到B");

        w = new WindowTracker();
        state(w, HOME, 1000);
        check(w.onUserClick(HOME, 1100), "桌面点击");
        check(state(w, BlockEngine.SPECIAL_PKG, 1200).action == START, "桌面打开校园保留增强");
        check(w.onState("com.tencent.mm", "WalletPay", 1400, null, SETTINGS).action != BLOCK, "微信收银台保留豁免");
        check(state(w, BlockEngine.SPECIAL_PKG, 2000).action == KEEP, "微信支付回跳校园保留豁免");
        check(w.onState(AUTH, "GrantPermissionsActivity", 2200, null, SETTINGS).action == IGNORE, "系统权限框保留豁免");
    }

    private static final class Queue implements UnlockController.Tasks {
        final TreeMap<Long, Runnable> tasks = new TreeMap<>();
        long time;
        int probes;
        boolean valid;

        public void post(Runnable task, long delay) { tasks.put(time + delay, task); }
        public void clear() { tasks.clear(); }
        public boolean probe() { probes++; return valid; }

        void advance(long delta) {
            long end = time + delta;
            while (!tasks.isEmpty() && tasks.firstKey() <= end) {
                time = tasks.firstKey();
                tasks.pollFirstEntry().getValue().run();
            }
            time = end;
        }
    }

    private static void unlock() {
        Queue q = new Queue();
        UnlockController u = new UnlockController(q);
        u.onScreenOff(0);
        check(u.screenOff(), "熄屏");
        u.onScreenOn(19999);
        q.advance(12000);
        u.onUserPresent(32000);
        check(q.probes == 0 && q.tasks.isEmpty(), "等待解锁不计入熄屏");
        u.onScreenOff(40000);
        u.onScreenOn(60000);
        u.onScreenOn(60010);
        check(q.tasks.size() == 1, "只安排一次兜底");
        u.onUserPresent(61000);
        u.onUserPresent(61001);
        check(q.tasks.size() == 5 && !u.screenOff(), "阈值边界、重复解锁");
        q.advance(399);
        check(q.probes == 0, "等待窗口恢复");
        q.advance(1);
        check(q.probes == 1, "首次探测");
        q.valid = true;
        q.advance(600);
        check(q.probes == 2 && q.tasks.isEmpty(), "成功取消后续探测");
        u.onUserPresent(90000);
        check(q.tasks.isEmpty(), "同周期迟到广播");
        u.onScreenOff(100000);
        u.onScreenOn(121000);
        q.advance(6400);
        check(q.probes == 3 && q.tasks.isEmpty(), "缺少 USER_PRESENT 时兜底");
        u.onScreenOff(140000);
        u.onScreenOn(165000);
        q.valid = false;
        q.advance(11000);
        check(q.probes == 8, "锁屏时完成五次探测");
        u.onUserPresent(180000);
        q.valid = true;
        q.advance(400);
        check(q.probes == 9, "真正解锁仍可触发");
        u.onScreenOff(185000);
        u.onUserPresent(210000);
        u.onScreenOff(210100);
        q.advance(12000);
        check(q.probes == 9 && q.tasks.isEmpty(), "再次熄屏取消残留任务");
        new UnlockController(q).onUserPresent(230000);
        q.advance(400);
        check(q.probes == 10, "重绑后无熄屏时刻");

        u.onScreenOff(240000);
        u.onScreenOn(260000);
        Runnable fallback = q.tasks.firstEntry().getValue();
        u.cancelPending();
        u.onScreenOn(260100);
        check(q.tasks.size() == 1, "中断后可重新安排兜底");
        u.onUserPresent(260200);
        Runnable stale = q.tasks.firstEntry().getValue();
        u.cancelPending();
        u.onUserPresent(260300);
        check(q.tasks.size() == 5, "中断后真实解锁能重排");
        u.onScreenOff(260400);
        u.onScreenOn(280400);
        fallback.run();
        stale.run();
        check(q.probes == 10 && q.tasks.size() == 1, "旧回调不能在下一轮抢跑");
        q.advance(6400);
        check(q.probes == 11 && q.tasks.isEmpty(), "本轮兜底仍有效");
    }

    public static void main(String[] args) {
        regressions();
        windows();
        campus();
        campusRedirects();
        isolation();
        unlock();
        System.out.println("WindowTest passed: " + checks);
    }
}
