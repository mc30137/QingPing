package com.qingping.clean;

import java.util.TreeMap;

import static com.qingping.clean.WindowTracker.Action.*;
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
        check(w.onUnlock(APP, null, 5700) == ALREADY_OPEN, "重复开窗");
        w.protect("android");
        check(!w.onWindowsChanged("com.example.other", null, 28000, null), "保护期间不启动层级扫描");
        check(w.onUnlock(AUTH, null, 30000) == RETRY, "解锁授权窗口");
        check(w.onUnlock(HOME, null, 30100) == RETRY, "解锁桌面");
        check(w.onUnlock(APP, "PermissionDialog", 30200) == RETRY, "同包权限框");
        check(w.onUnlock(APP, null, 31000) == OPEN, "长熄屏返回原应用");
        check(!w.protectedWindow(), "解锁确认真实前台后清除旧系统窗口保护");
        w.protect(APP);
        check(w.onUnlock(APP, "MainActivity", 32000) == RETRY && w.protectedWindow(), "同包授权仍保护");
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
        check(w.onUnlock("com.example.other", null, 30000) == OPEN, "解锁探测跨包");
        check(APP.equals(state(w, "com.example.other", 31000).from), "解锁探测不改来源");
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
    }

    public static void main(String[] args) {
        windows();
        unlock();
        System.out.println("WindowTest passed: " + checks);
    }
}
