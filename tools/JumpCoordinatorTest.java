package com.qingping.clean;

import android.os.Handler;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;

import static com.qingping.clean.WindowTracker.Action.*;

/**
 * 覆盖 JumpCoordinator + WindowTracker + JumpState 的闭环行为测试：
 * 延迟根节点、BACK 一次/两次失败、超时、人工介入、系统/桌面/第三方打断及真实返回。
 */
public final class JumpCoordinatorTest {
    private static final String HOME = "com.miui.home";
    private static final String APP = "com.baidu.netdisk";
    private static final String TARGET = "com.taobao.taobao";
    private static final String THIRD = "com.jingdong.app.mall";
    private static final String AUTH = "com.android.permissioncontroller";
    private static final String IME = "com.sohu.inputmethod.sogou";
    private static final WindowTracker.Options SETTINGS =
            new WindowTracker.Options(true, false, true, true);
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) {
            throw new AssertionError(label);
        }
        checks++;
    }

    private static final class Rig implements JumpCoordinator.Host {
        final Handler tasks = new Handler();
        final WindowTracker windows = new WindowTracker();
        final JumpCoordinator coordinator = new JumpCoordinator(
                this, windows.jumpState(), tasks, tasks::now);
        final Queue<Boolean> backResults = new ArrayDeque<>();
        final List<String> confirmed = new ArrayList<>();
        AccessibilityNodeInfo root;
        boolean canAct = true;
        boolean stillActiveOk = true;
        int backCalls;

        Rig() {
            windows.onState(HOME, "Home", tasks.now(), null, SETTINGS);
            tasks.advance(200);
            WindowTracker.Change enter = windows.onState(APP, "Splash", tasks.now(), null, SETTINGS);
            check(enter.action == START, "进入来源应用");
            tasks.advance(500);
        }

        void setRoot(String pkg) {
            setRoot(pkg, "MainActivity", 1);
        }

        void setRoot(String pkg, String cls, int windowId) {
            if (pkg == null) {
                root = null;
                return;
            }
            AccessibilityNodeInfo n = new AccessibilityNodeInfo();
            n.pkg = pkg;
            n.className = cls;
            n.windowId = windowId;
            root = n;
        }

        WindowTracker.Change onState(String pkg, String cls) {
            long now = tasks.now();
            if (coordinator.onWindowState(pkg, now)) {
                return null;
            }
            WindowTracker.Change c = windows.onState(pkg, cls, now, null, SETTINGS);
            if (c.action == BLOCK) {
                coordinator.start(c.from, pkg, c.decision.reason, now);
            }
            return c;
        }

        void userClick(String pkg) {
            long now = tasks.now();
            if (windows.onUserClick(pkg, now)) {
                coordinator.onUserClick(pkg, now);
            }
        }

        @Override
        public boolean canActJump() {
            return canAct && !windows.protectedWindow();
        }

        @Override
        public boolean isInputMethod(String pkg) {
            return IME.equals(pkg);
        }

        @Override
        public AccessibilityNodeInfo getRootInActiveWindow() {
            return root;
        }

        @Override
        public boolean stillActive(String pkg, int windowId) {
            return stillActiveOk && root != null && pkg.equals(root.pkg) && root.windowId == windowId;
        }

        @Override
        public String testShot(String pkg) {
            return "shot-" + pkg;
        }

        @Override
        public boolean performBack() {
            backCalls++;
            return backResults.isEmpty() || backResults.poll();
        }

        @Override
        public void onJumpConfirmed(String from, String target, String reason, String shot, long now) {
            confirmed.add(from + "->" + target + ":" + shot);
        }
    }

    private static void delayedRootAndConfirm() {
        Rig r = new Rig();
        r.setRoot(null);
        WindowTracker.Change block = r.onState(TARGET, "AdActivity");
        check(block != null && block.action == BLOCK && r.coordinator.isActive(), "触发跳转拦截");
        check(r.backCalls == 0, "空根节点不派发 BACK");

        r.tasks.advance(75);
        r.setRoot(APP);
        r.tasks.advance(75);
        check(r.backCalls == 0 && r.coordinator.isActive(), "220ms内暂回来源窗口继续等待");

        r.setRoot(TARGET);
        r.backResults.add(true);
        r.tasks.advance(75);
        check(r.backCalls == 1 && r.coordinator.isActive(), "目标出现后派发 BACK");

        r.setRoot(APP);
        WindowTracker.Change c = r.onState(APP, "MainActivity");
        check(c != null && c.action == KEEP && !r.coordinator.isActive(), "返回来源包确认并释放事件");
        check(r.confirmed.size() == 1 && APP.equals(r.windows.currentPkg()), "仅记账一次且来源保持 APP");
        check(r.tasks.size() == 0, "确认后无残留任务");
    }

    private static void firstBackFailSecondSuccess() {
        Rig r = new Rig();
        r.setRoot(TARGET);
        r.backResults.add(false);
        r.backResults.add(true);
        r.onState(TARGET, "AdActivity");
        check(r.backCalls == 1 && r.coordinator.isActive(), "首次 BACK 失败");

        r.tasks.advance(75);
        check(r.backCalls == 1, "150ms 节流内不立即重试");
        r.tasks.advance(75);
        check(r.backCalls == 2 && r.coordinator.isActive(), "第二次 BACK 成功");

        r.setRoot(APP);
        r.tasks.advance(75);
        check(!r.coordinator.isActive() && r.confirmed.size() == 1, "第二次成功后确认记账");
        check(APP.equals(r.windows.currentPkg()), "来源保持 APP");
    }

    private static void twiceBackFailRecovery() {
        Rig r = new Rig();
        r.setRoot(TARGET);
        r.backResults.add(false);
        r.backResults.add(false);
        r.onState(TARGET, "AdActivity");
        r.tasks.advance(150);
        check(r.backCalls == 2 && !r.coordinator.isActive(), "两次 BACK 失败立即取消");
        check(r.tasks.size() == 0 && r.confirmed.isEmpty(), "无僵尸轮询且不记账");
        check(APP.equals(r.windows.currentPkg()), "失败后不凭空改写 lastPkg");

        // 冷却后仍在目标页收到有效窗口事件：应恢复为 TARGET，且不再重复拦截、不误开开屏扫描
        r.tasks.advance(1600);
        WindowTracker.Change recover = r.onState(TARGET, "DetailActivity");
        check(recover != null && recover.action == KEEP && TARGET.equals(r.windows.currentPkg()),
                "两次失败后有效窗口恢复 TARGET 且不重拦、不开开屏扫描");

        // 另一组：两次失败后用户自行返回来源页 APP，清理 abandoned，后续新跳转可再次拦截
        Rig r2 = new Rig();
        r2.setRoot(TARGET);
        r2.backResults.add(false);
        r2.backResults.add(false);
        r2.onState(TARGET, "AdActivity");
        r2.tasks.advance(150);
        check(!r2.coordinator.isActive(), "r2 两次失败取消");
        r2.tasks.advance(1600);
        r2.setRoot(APP);
        WindowTracker.Change backHome = r2.onState(APP, "MainActivity");
        check(backHome != null && backHome.action == KEEP && APP.equals(r2.windows.currentPkg()),
                "手动回来源包保持 APP 且不误开开屏");
        WindowTracker.Change nextBlock = r2.onState(TARGET, "AdActivity");
        check(nextBlock != null && nextBlock.action == BLOCK, "清理 abandoned 后再次跳转可拦截");
    }

    private static void timeoutWithSentAndNullRoot() {
        // 情形 A: BACK 返回 true 但目标页无视，1500ms 超时
        Rig r = new Rig();
        r.setRoot(TARGET);
        r.backResults.add(true);
        r.onState(TARGET, "AdActivity");
        check(r.backCalls == 1, "已派发一次 BACK");
        r.tasks.advance(1500);
        check(!r.coordinator.isActive() && r.confirmed.isEmpty(), "超时取消且不记账");
        check(APP.equals(r.windows.currentPkg()), "超时不改写 lastPkg");

        // 刚超时 +50ms 和冷却过期 +2000ms 收到目标事件均应恢复 lastPkg=TARGET，不再死循环拦截
        r.tasks.advance(50);
        WindowTracker.Change c1 = r.onState(TARGET, "DetailActivity");
        check(c1 != null && c1.action == KEEP && TARGET.equals(r.windows.currentPkg()),
                "超时后立即恢复 TARGET");

        Rig rLate = new Rig();
        rLate.setRoot(TARGET);
        rLate.backResults.add(true);
        rLate.onState(TARGET, "AdActivity");
        rLate.tasks.advance(3500);
        WindowTracker.Change c2 = rLate.onState(TARGET, "DetailActivity");
        check(c2 != null && c2.action == KEEP && TARGET.equals(rLate.windows.currentPkg()),
                "超时且冷却过期后仍恢复 TARGET");

        // 情形 B: 一直 root==null 导致 attempts==0 超时，不标记 abandoned，后续目标仍可拦截
        Rig rNull = new Rig();
        rNull.setRoot(null);
        rNull.onState(TARGET, "AdActivity");
        rNull.tasks.advance(1500);
        check(!rNull.coordinator.isActive() && rNull.backCalls == 0, "空窗口超时");
        rNull.tasks.advance(100);
        rNull.setRoot(TARGET);
        WindowTracker.Change retry = rNull.onState(TARGET, "AdActivity");
        check(retry != null && retry.action == BLOCK, "未派发过的超时允许后续再次拦截");
    }

    private static void userInterventionAndAutoEcho() {
        Rig r = new Rig();
        r.setRoot(TARGET);
        r.backResults.add(true);
        r.onState(TARGET, "AdActivity");
        check(r.coordinator.isActive(), "跳转监控中");

        r.tasks.advance(200);
        r.userClick(TARGET);
        check(!r.coordinator.isActive() && r.confirmed.isEmpty(), "目标页人工点击取消拦截");
        check(APP.equals(r.windows.currentPkg()), "人工点击本身不提交跨包状态");

        WindowTracker.Change recover = r.onState(TARGET, "ShopActivity");
        check(recover != null && recover.action == KEEP && TARGET.equals(r.windows.currentPkg()),
                "人工介入后进入目标页不重拦");

        // 人工在目标页点击后直接进入第三应用，也应继承 target 内点击宽限
        Rig r2 = new Rig();
        r2.setRoot(TARGET);
        r2.backResults.add(true);
        r2.onState(TARGET, "AdActivity");
        r2.tasks.advance(200);
        r2.userClick(TARGET);
        WindowTracker.Change third = r2.onState(THIRD, "MainActivity");
        check(third != null && third.action != BLOCK, "目标页人工点击后跳第三应用放行");

        // 自动点击回声在来源页不取消正在进行的跳转监控
        Rig rEcho = new Rig();
        rEcho.windows.onAutoClick(APP, rEcho.tasks.now());
        rEcho.setRoot(TARGET);
        rEcho.backResults.add(true);
        rEcho.onState(TARGET, "AdActivity");
        rEcho.tasks.advance(100);
        rEcho.userClick(APP);
        check(rEcho.coordinator.isActive(), "来源页自动点击回声不取消跳转");
    }

    private static void launcherSystemUiAndInterruptions() {
        // SystemUI 弹窗不取消，桌面状态事件立即取消并提交 HOME
        Rig r = new Rig();
        r.setRoot(TARGET);
        r.backResults.add(true);
        r.onState(TARGET, "AdActivity");
        check(r.onState("com.android.systemui", "NotificationShade") == null && r.coordinator.isActive(),
                "SystemUI 不取消跳转");
        WindowTracker.Change home = r.onState(HOME, "Launcher");
        check(home != null && !r.coordinator.isActive() && HOME.equals(r.windows.currentPkg()),
                "桌面事件取消跳转并提交 HOME");

        // 第三方窗口、权限弹窗、输入法、stillActive=false 均干净取消且不记账
        Rig r3 = new Rig();
        r3.setRoot(TARGET);
        r3.backResults.add(true);
        r3.onState(TARGET, "AdActivity");
        WindowTracker.Change third = r3.onState(THIRD, "Main");
        check(third != null && !r3.coordinator.isActive() && r3.confirmed.isEmpty(), "第三应用取消");

        Rig rAuth = new Rig();
        rAuth.setRoot(TARGET);
        rAuth.backResults.add(true);
        rAuth.onState(TARGET, "AdActivity");
        rAuth.setRoot(AUTH, "GrantPermissionsActivity", 2);
        rAuth.tasks.advance(75);
        check(!rAuth.coordinator.isActive() && rAuth.confirmed.isEmpty(), "权限框取消");

        Rig rIme = new Rig();
        rIme.setRoot(TARGET);
        rIme.backResults.add(true);
        rIme.onState(TARGET, "AdActivity");
        rIme.setRoot(IME, "InputMethod", 3);
        rIme.tasks.advance(75);
        check(!rIme.coordinator.isActive() && rIme.confirmed.isEmpty(), "输入法取消");

        Rig rInactive = new Rig();
        rInactive.setRoot(TARGET);
        rInactive.stillActiveOk = false;
        rInactive.onState(TARGET, "AdActivity");
        check(!rInactive.coordinator.isActive() && rInactive.backCalls == 0, "stillActive=false 取消");

        // 真实返回消费摇动，且不把目标包污染进 prevPkg
        Rig rShake = new Rig();
        rShake.windows.onShake(rShake.tasks.now());
        rShake.setRoot(TARGET);
        rShake.backResults.add(true);
        rShake.onState(TARGET, "AdActivity");
        rShake.setRoot(APP);
        rShake.tasks.advance(75);
        check(rShake.confirmed.size() == 1, "真实返回确认");
        check(!rShake.windows.jumpState().hasActiveShake(APP, rShake.tasks.now()), "确认后消费摇动");
        check(APP.equals(rShake.windows.currentPkg()), "lastPkg 保持 APP");
    }

    public static void main(String[] args) {
        delayedRootAndConfirm();
        firstBackFailSecondSuccess();
        twiceBackFailRecovery();
        timeoutWithSentAndNullRoot();
        userInterventionAndAutoEcho();
        launcherSystemUiAndInterruptions();
        System.out.println("JumpCoordinatorTest passed: " + checks);
    }
}
