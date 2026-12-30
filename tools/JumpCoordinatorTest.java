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
        boolean special = true;
        boolean stillActiveOk = true;
        boolean applicationFocused = true;
        int focusChecks;
        Runnable duringShot, duringCheck, duringFocus;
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
            if (coordinator.onWindowState(pkg, cls, root == null ? -1 : root.windowId, now)) {
                return null;
            }
            if (windows.jumpState().abandonedFrom(pkg) && root != null && pkg.equals(root.pkg)
                    && focusedApplication(root.windowId)) windows.jumpState().clearAbandoned();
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
        public boolean isSpecial(String pkg) {
            return special && BlockEngine.SPECIAL_PKG.equals(pkg);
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
            if (duringCheck != null) duringCheck.run();
            return stillActiveOk && root != null && root.windowId == windowId
                    && BlockEngine.canAct(pkg, root.pkg, root.getClassName()) && !SplashScanner.inputFocused(root);
        }

        @Override
        public boolean focusedApplication(int windowId) {
            focusChecks++;
            if (duringFocus != null) duringFocus.run();
            return applicationFocused && root != null && root.windowId == windowId;
        }

        @Override
        public ShotFiles.Request testShot(String pkg) {
            if (duringShot != null) duringShot.run();
            return new ShotFiles().request("shot-" + pkg);
        }

        @Override
        public boolean performBack() {
            backCalls++;
            return backResults.isEmpty() || backResults.poll();
        }

        @Override
        public void onJumpConfirmed(String from, String target, String reason, ShotFiles.Request shot, long now) {
            confirmed.add(from + "->" + target + ":" + shot.pkg);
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

    private static void missingAfterBack() {
        Rig r = new Rig();
        r.setRoot(TARGET);
        r.onState(TARGET, "AdActivity");
        r.setRoot(null);
        r.tasks.advance(BlockEngine.BLOCK_COOLDOWN_MS);
        check(r.backCalls == 1 && r.confirmed.isEmpty() && r.tasks.size() == 0, "BACK 后窗口丢失，超时停止");
        check(r.windows.jumpState().isAbandoned(APP, TARGET), "BACK 后空根超时也要放弃本次目标");
        r.tasks.advance(1600);
        r.setRoot(TARGET);
        r.tasks.advance(4000);
        check(!r.windows.onWindowsChanged(TARGET, "DetailActivity", r.tasks.now(), null),
                "开屏防护结束后层级事件仍不能给放弃目标补开扫描");
        WindowTracker.Change recovery = r.onState(TARGET, "DetailActivity");
        check(recovery != null && recovery.action == KEEP && r.backCalls == 1, "冷却后不重拦已放弃目标");
    }

    private static void dispatchBoundary() {
        for (int i = 0; i < 3; i++) {
            Rig r = new Rig();
            r.setRoot(TARGET);
            Runnable slow = () -> r.tasks.block(BlockEngine.BLOCK_COOLDOWN_MS);
            if (i == 0) r.duringShot = slow;
            if (i == 1) r.duringCheck = slow;
            if (i == 2) r.duringCheck = () -> r.canAct = false;
            r.onState(TARGET, "AdActivity");
            check(r.backCalls == 0 && !r.coordinator.isActive() && r.tasks.size() == 0,
                    "截屏或复核期间超时、关闭开关不派发 BACK " + i);
            check(!r.windows.jumpState().isAbandoned(APP, TARGET)
                    && !r.windows.jumpState().inCooldown(APP, r.tasks.now()), "未执行不进放弃或冷却 " + i);
        }

        Rig prior = new Rig();
        prior.setRoot(null);
        prior.onState(TARGET, "AdActivity");
        prior.onState(TARGET, "AdActivity");
        prior.setRoot(TARGET);
        prior.tasks.advance(600);
        check(prior.backCalls == 1, "首次派发前的重复事件不能触发第二次 BACK");
        prior.onState(TARGET, "DetailActivity");
        prior.tasks.advance(75);
        check(prior.backCalls == 2, "派发后真实残留窗口允许一次补救");

        Rig replaced = new Rig();
        replaced.setRoot(TARGET);
        replaced.duringShot = () -> {
            replaced.duringShot = null;
            replaced.setRoot(null);
            replaced.coordinator.start(APP, THIRD, "replacement", replaced.tasks.now());
        };
        replaced.onState(TARGET, "AdActivity");
        check(replaced.backCalls == 0 && replaced.coordinator.isActive() && replaced.tasks.size() == 1,
                "旧回调不能取消替换后的目标");
        replaced.setRoot(THIRD);
        replaced.tasks.advance(75);
        check(replaced.backCalls == 1 && replaced.tasks.size() == 1, "新任务正常派发并保持单一轮询");
    }

    private static void transientSystemUi() {
        Rig r = new Rig();
        r.setRoot(TARGET);
        r.onState(TARGET, "AdActivity");
        r.setRoot("com.android.systemui", "NotificationShade", 2);
        r.tasks.advance(450);
        check(r.coordinator.isActive() && r.backCalls == 1 && r.confirmed.isEmpty(),
                "前台短暂系统浮层只等待");
        r.setRoot(APP);
        r.tasks.advance(75);
        check(r.confirmed.size() == 1 && !r.coordinator.isActive(), "浮层消失后仅来源包确认");

        Rig auth = new Rig();
        auth.setRoot("com.android.systemui", "BiometricPrompt", 3);
        auth.onState(TARGET, "AdActivity");
        check(!auth.coordinator.isActive() && auth.backCalls == 0 && auth.tasks.size() == 0,
                "系统授权弹窗不能按瞬时浮层等待");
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
        rEcho.windows.onAutoClick(APP, rEcho.tasks.now(), 1, "skip");
        rEcho.setRoot(TARGET);
        rEcho.backResults.add(true);
        rEcho.onState(TARGET, "AdActivity");
        rEcho.tasks.advance(100);
        if (!rEcho.windows.jumpState().consumeEcho(APP, rEcho.tasks.now(), 1, "skip")) rEcho.userClick(APP);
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

    private static void campusLanding() {
        String sport = BlockEngine.SPECIAL_PKG;
        Rig r = new Rig();
        r.setRoot(sport, "android.widget.FrameLayout", 10);
        r.coordinator.startLanding(11, r.tasks.now());
        r.tasks.advance(150);
        check(r.backCalls == 0, "同包旧首页不能收到广告页返回");
        r.setRoot(sport, "android.widget.FrameLayout", 11);
        r.tasks.advance(75);
        check(r.backCalls == 1 && r.confirmed.isEmpty(), "同包仅对事件对应的窗口返回");
        r.coordinator.onWindowState(sport, CampusGuard.LANDING, 11, r.tasks.now());
        r.tasks.advance(700);
        check(r.backCalls == 1 && r.confirmed.isEmpty(), "同包广告页未消失不能重试或记账");
        r.setRoot(sport, "android.widget.FrameLayout", 10);
        r.tasks.advance(150);
        check(r.confirmed.isEmpty(), "仅窗口 ID 变化不足以确认校园主页");
        r.coordinator.onWindowState(sport, CampusGuard.HOME, 10, r.tasks.now());
        check(r.confirmed.size() == 1 && !r.coordinator.isActive() && r.tasks.size() == 0,
                "首页类名与活动窗口同时吻合，确认站内返回一次");
        check(!r.windows.jumpState().inCooldown(sport, r.tasks.now()), "站内返回不干扰紧随的跨包拦截");
        r.setRoot(sport, "View", 11);
        r.coordinator.startLanding(11, r.tasks.now());
        check(r.backCalls == 1 && !r.coordinator.isActive(), "已按过返回的广告窗口不能重复执行");

        Rig chooser = new Rig();
        chooser.setRoot(sport, "View", 70);
        chooser.coordinator.startLanding(70, chooser.tasks.now());
        chooser.tasks.advance(150);
        chooser.setRoot("com.miui.securitycore", "android.widget.FrameLayout", 72);
        chooser.coordinator.onWindowState(sport, CampusGuard.HOME, 71, chooser.tasks.now());
        check(chooser.backCalls == 1 && chooser.confirmed.isEmpty() && !chooser.coordinator.isActive(),
                "真实分身选择器盖住首页，不追加返回、不虚报成功");
        check(chooser.windows.onState("com.miui.securitycore", "com.miui.xspace.ui.activity.XSpaceResolveActivity",
                chooser.tasks.now(), null, SETTINGS).action == IGNORE, "选择器不成为来源");

        Rig covered = new Rig();
        covered.setRoot(AUTH, "GrantPermissionsActivity", 23);
        covered.coordinator.startLanding(22, covered.tasks.now());
        check(covered.backCalls == 0 && !covered.coordinator.isActive(), "权限页覆盖时取消操作");
        covered.setRoot(sport, "View", 22);
        covered.coordinator.startLanding(22, covered.tasks.now());
        check(covered.backCalls == 1, "权限页离开后重新收到确切广告事件，仍可首次返回");
        covered.coordinator.onWindowState(sport, "android.widget.FrameLayout", 22, covered.tasks.now());
        check(covered.coordinator.isActive(), "同一窗口内部控件事件保持返回确认");
        covered.userClick(sport);
        check(!covered.coordinator.isActive() && covered.confirmed.isEmpty()
                && !covered.windows.jumpState().isAbandoned(sport, sport), "站内用户点击停止监控");

        for (int i = 0; i < 8; i++) {
            Rig x = new Rig();
            x.setRoot(sport, "android.widget.FrameLayout", 15);
            if (i == 0) x.special = false;
            if (i == 1) x.root.focused = true;
            if (i == 2) x.duringCheck = () -> x.special = false;
            if (i == 3) x.setRoot(AUTH, "GrantPermissionsActivity", 15);
            if (i == 4) x.setRoot(sport, "WalletPay", 15);
            if (i == 5) x.duringShot = () -> x.setRoot(sport, "Home", 17);
            if (i == 6) x.setRoot(HOME, "Launcher", 15);
            if (i == 7) x.coordinator.startLanding(-1, x.tasks.now());
            else x.coordinator.startLanding(15, x.tasks.now());
            x.tasks.advance(1600);
            check(x.backCalls == 0 && x.confirmed.isEmpty() && x.tasks.size() == 0,
                    "站内拦截边界保护 " + i);
        }
        Rig timed = new Rig();
        timed.setRoot(sport, "View", 27);
        timed.coordinator.startLanding(27, timed.tasks.now());
        timed.tasks.advance(1600);
        check(timed.backCalls == 1 && timed.confirmed.isEmpty() && timed.tasks.size() == 0
                && !timed.windows.jumpState().isAbandoned(sport, sport), "站内返回超时无残留、无跨包污染");
    }

    private static void campusLandingFocus() {
        String sport = BlockEngine.SPECIAL_PKG;
        for (int i = 0; i < 6; i++) {
            Rig r = new Rig();
            r.setRoot(sport, "android.widget.FrameLayout", 91);
            if (i == 0) r.applicationFocused = false;
            if (i == 1) r.duringFocus = () -> r.windows.protect(AUTH);
            if (i == 2) r.duringFocus = () -> r.special = false;
            if (i == 3) r.duringFocus = () -> r.tasks.block(1500);
            if (i == 4) r.duringFocus = r.coordinator::cancel;
            if (i == 5) r.duringFocus = () -> r.setRoot(sport, CampusGuard.HOME, 92);
            r.coordinator.startLanding(91, r.tasks.now());
            r.tasks.advance(1600);
            check(r.focusChecks == 1 && r.backCalls == 0 && r.confirmed.isEmpty()
                    && !r.coordinator.isActive() && r.tasks.size() == 0
                    && !r.windows.jumpState().inCooldown(sport, r.tasks.now()), "站内派发前失焦或被打断 " + i);
            r.applicationFocused = r.special = true;
            r.duringFocus = null;
            r.windows.protect(null);
            r.setRoot(sport, "android.widget.FrameLayout", 91);
            r.coordinator.startLanding(91, r.tasks.now());
            check(r.backCalls == 1 && r.focusChecks == 3, "失焦取消不消耗真实站内返回机会；截屏前后均复核 " + i);
        }
        for (String from : new String[]{APP, sport}) {
            Rig r = new Rig();
            r.applicationFocused = false;
            r.setRoot(TARGET);
            r.coordinator.start(from, TARGET, "跨包", r.tasks.now(), sport.equals(from));
            check(r.backCalls == 0 && r.focusChecks == 1, "跨包失焦取消 " + from);
        }
    }

    private static void campusSequence() {
        String sport = BlockEngine.SPECIAL_PKG;
        Rig r = new Rig();
        r.onState(HOME, "Launcher");
        check(r.windows.campusWindow(sport, CampusGuard.LANDING, 100, r.tasks.now(), SETTINGS)
                == WindowTracker.CampusWindow.NORMAL, "未进入校园前不抢先拦截");
        r.onState(sport, CampusGuard.SPLASH);
        r.tasks.advance(3000);
        check(r.windows.campus.recordMotion(r.tasks.now()), "广告页捕获微动");
        r.windows.onAutoClick(sport, r.tasks.now(), 1, "skip");
        r.windows.campusAdInteraction(r.tasks.now());
        r.tasks.advance(90);
        r.onState(sport, CampusGuard.HOME);
        r.tasks.advance(2100);
        check(r.windows.campusWindow(sport, CampusGuard.RELAY, 102, r.tasks.now(), SETTINGS)
                == WindowTracker.CampusWindow.RELAY && sport.equals(r.windows.currentPkg())
                && r.backCalls == 0, "广告中转层不能接收返回或改来源");
        r.windows.protect("com.miui.securitycenter");
        r.tasks.advance(180);
        check(r.windows.campusWindow(sport, CampusGuard.LANDING, 103, r.tasks.now(), SETTINGS)
                == WindowTracker.CampusWindow.NORMAL, "系统启动确认框期间不拦截");
        r.windows.protect(null);
        for (WindowTracker.Options off : new WindowTracker.Options[]{
                new WindowTracker.Options(false, false, true, true),
                new WindowTracker.Options(true, false, true, false)}) {
            check(r.windows.campusWindow(sport, CampusGuard.LANDING, 103, r.tasks.now(), off)
                    == WindowTracker.CampusWindow.NORMAL, "跳转开关和白名单隔离站内广告页");
        }
        check(r.windows.campusWindow(sport, CampusGuard.LANDING, 103, r.tasks.now(), SETTINGS)
                == WindowTracker.CampusWindow.LANDING, "广告页实际到达后拦截");
        r.setRoot(sport, "View", 103);
        r.coordinator.startLanding(103, r.tasks.now());
        r.tasks.advance(150);
        r.setRoot(sport, "View", 101);
        r.coordinator.onWindowState(sport, CampusGuard.HOME, 101, r.tasks.now());
        check(r.confirmed.size() == 1 && r.backCalls == 1, "真实主页窗口确认一次站内返回");
        r.tasks.advance(200);
        r.setRoot(TARGET);
        WindowTracker.Change block = r.windows.onState(TARGET, "Detail", r.tasks.now(), null, SETTINGS);
        check(block.action == BLOCK && sport.equals(block.from), "连续外跳仍保留校园来源");
        r.coordinator.start(block.from, TARGET, block.decision.reason, r.tasks.now(),
                r.windows.campusRetry(TARGET, r.tasks.now(), true));
        r.tasks.advance(700);
        r.setRoot(sport, "View", 101);
        r.tasks.advance(150);
        check(r.confirmed.size() == 2 && r.backCalls == 3 && r.tasks.size() == 0,
                "第一次跨包返回无效，补救后确认且无残留");
    }

    private static void campusRetained() {
        String sport = BlockEngine.SPECIAL_PKG;
        Rig r = new Rig();
        r.setRoot(TARGET);
        r.coordinator.start(sport, TARGET, "校园", r.tasks.now(), true);
        r.tasks.advance(600);
        check(r.backCalls == 1, "校园落地页等待首次返回生效");
        r.tasks.advance(75);
        check(r.backCalls == 2, "同一广告窗口持续停留时补救一次");
        r.tasks.advance(400);
        r.setRoot(sport);
        r.tasks.advance(75);
        check(r.backCalls == 2 && r.confirmed.size() == 1, "校园两次返回只确认一次");
        for (int i = 0; i < 7; i++) {
            Rig x = new Rig();
            String target = i == 1 ? "com.eg.android.AlipayGphone" : TARGET;
            x.setRoot(target);
            x.coordinator.start(i == 0 ? APP : sport, target, "校园", x.tasks.now(), i != 2);
            x.tasks.advance(300);
            if (i == 3) x.userClick(target);
            if (i == 4) x.special = false;
            if (i == 5) x.root.focused = true;
            if (i == 6) x.setRoot(AUTH);
            x.tasks.advance(1500);
            check(x.backCalls == 1 && x.confirmed.isEmpty() && x.tasks.size() == 0,
                    "非校园、非广告、普通模式、人工、开关、输入或授权不补按 " + i);
        }
        Rig transientRoot = new Rig();
        transientRoot.setRoot(TARGET);
        transientRoot.coordinator.start(sport, TARGET, "校园", transientRoot.tasks.now(), true);
        transientRoot.tasks.advance(525);
        transientRoot.setRoot(null);
        transientRoot.tasks.advance(75);
        transientRoot.setRoot(TARGET);
        transientRoot.tasks.advance(300);
        check(transientRoot.backCalls == 1, "根窗口不可读打断持续停留");
        transientRoot.setRoot(sport);
        transientRoot.tasks.advance(75);
        check(transientRoot.confirmed.size() == 1, "原返回生效无需补按");
    }

    private static void campusDouyin() {
        String sport = BlockEngine.SPECIAL_PKG;
        String target = "com.ss.android.ugc.aweme";
        for (int i = 0; i < 3; i++) {
            Rig r = new Rig();
            String dest = i == 2 ? target + ".lite" : target;
            r.setRoot(dest);
            r.coordinator.start(i == 0 ? APP : sport, dest, "隔离", r.tasks.now(), i != 1);
            r.coordinator.onWindowState(dest, r.root.className, r.root.windowId, r.tasks.now());
            r.tasks.advance(1500);
            check(r.backCalls == 2 && !r.coordinator.isActive() && r.tasks.size() == 0,
                    "其他来源、普通模式和极速版不延长抖音监控 " + i);
        }
        for (int i = 0; i < 9; i++) {
            Rig r = new Rig();
            r.setRoot(target, "Detail", 21);
            r.coordinator.start(sport, target, "校园", r.tasks.now(), true);
            r.setRoot(target, "Main", 22);
            r.coordinator.onWindowState(target, r.root.className, r.root.windowId, r.tasks.now());
            r.tasks.advance(1100);
            check(r.backCalls == 2, "抖音第二次返回后先等待 " + i);
            if (i == 1) r.userClick(target);
            if (i == 2) r.setRoot(AUTH);
            if (i == 3) r.special = false;
            if (i == 4) r.root.focused = true;
            if (i == 5) r.root.windowId++;
            if (i == 6) r.setRoot(HOME);
            if (i == 7) r.setRoot(null);
            r.tasks.advance(650);
            check(r.backCalls == (i == 0 || i == 8 ? 3 : 2), "仅稳定停留可第三次返回 " + i);
            if (i == 0) r.setRoot(sport);
            r.tasks.advance(2000);
            check(r.confirmed.size() == (i == 0 ? 1 : 0) && r.tasks.size() == 0
                    && r.backCalls <= 3, "抖音返回上限和实际确认 " + i);
        }
    }

    private static Rig afterReturn(String target, boolean landing) {
        Rig r = new Rig();
        String sport = BlockEngine.SPECIAL_PKG;
        r.onState(HOME, "Launcher");
        r.onState(sport, CampusGuard.SPLASH);
        r.setRoot(target, "AdDetail", 10);
        check(r.onState(target, "AdDetail").action == BLOCK, "校园首次外跳");
        r.setRoot(sport, CampusGuard.LANDING, 11);
        r.coordinator.onWindowState(sport, CampusGuard.LANDING, 11, r.tasks.now());
        check(r.confirmed.size() == 1, "跨包返回已确认");
        if (landing) {
            check(r.windows.campusWindow(sport, CampusGuard.LANDING, 11, r.tasks.now(), SETTINGS)
                    == WindowTracker.CampusWindow.LANDING, "识别精确广告落地页");
            r.coordinator.startLanding(11, r.tasks.now());
            r.tasks.advance(100);
            r.setRoot(sport, CampusGuard.SPLASH, 12);
            r.coordinator.onWindowState(sport, CampusGuard.SPLASH, 12, r.tasks.now());
        }
        return r;
    }

    private static void campusRepeat() {
        String sport = BlockEngine.SPECIAL_PKG;
        String wallet = "com.eg.android.AlipayGphone";
        for (String dest : new String[]{wallet, "com.ss.android.ugc.aweme", "com.taobao.idlefish"}) {
            // 旧包 15 轮跨包确认至再次拉起目标的时间差，窗口和控件使用测试替身。
            for (int delay : new int[]{382,576,438,293,480,373,446,404,198,424,287,415,498,508,333}) {
                Rig r = afterReturn(dest, true);
                r.tasks.advance(delay - 100);
                r.setRoot(dest, "AdDetail", 13);
                WindowTracker.Change c = r.windows.onState(dest, "AdDetail", r.tasks.now(), null, SETTINGS);
                check(c.action == BLOCK && c.decision == BlockEngine.Decision.CAMPUS_REPEAT,
                        "同一广告再次拉起 " + delay);
                r.coordinator.startRepeat(dest, 13, r.tasks.now());
                r.tasks.advance(149);
                check(r.backCalls == 2, "短暂等待");
                r.tasks.advance(1);
                check(r.backCalls == 3 && r.confirmed.size() == 2, "二跳派发不等于返回");
                r.setRoot(sport, CampusGuard.SPLASH, 12);
                r.tasks.advance(100);
                check(r.confirmed.size() == 3 && r.tasks.size() == 0, "二跳确认清理");
                r.windows.campusWindow(sport, CampusGuard.LANDING, 14, r.tasks.now(), SETTINGS);
                check(r.windows.onState(dest, "AdDetail", r.tasks.now(), null, SETTINGS).action != BLOCK,
                        "补救确认后不再循环");
            }
        }
        for (int i = 0; i < 12; i++) {
            Rig r = afterReturn(wallet, i != 0);
            if (i == 1) r.userClick(sport);
            if (i == 2) r.userClick(wallet);
            if (i == 3) r.windows.protect(AUTH);
            if (i == 4) r.windows.jumpState().markAbandoned(sport, wallet, r.tasks.now());
            String cls = i == 5 ? "H5PayActivity" : i == 6 ? "CashierActivity"
                    : i == 7 ? "SDKOAuth" : i == 8 ? "PasswordActivity" : "AdDetail";
            WindowTracker.Options opts = new WindowTracker.Options(i != 9, false, true, i != 10);
            check(r.windows.onState(i == 11 ? TARGET : wallet, cls, r.tasks.now(), null, opts).action != BLOCK,
                    "冷却不放宽 " + i);
        }
        for (int i = 0; i < 14; i++) {
            Rig r = afterReturn(wallet, true);
            r.setRoot(wallet, "AdDetail", 20);
            r.coordinator.startRepeat(wallet, 20, r.tasks.now());
            if (i == 0) r.applicationFocused = false;
            if (i == 1) r.root.focused = true;
            if (i == 2) r.setRoot(AUTH);
            if (i == 3) r.setRoot(wallet, "WalletPay", 20);
            if (i == 4) r.setRoot("com.miui.securitycore");
            if (i == 5) r.root.windowId++;
            if (i == 6) r.special = false;
            if (i == 7) r.userClick(wallet);
            if (i == 8) r.coordinator.onWindowState(wallet, "CashierActivity", 21, r.tasks.now());
            if (i == 9) r.setRoot(wallet, "LoginActivity", 20);
            if (i == 10) r.duringFocus = () -> r.windows.protect(AUTH);
            if (i == 11) r.setRoot(sport, CampusGuard.HOME, 22);
            if (i == 12) r.coordinator.onWindowState(sport, CampusGuard.HOME, 22, r.tasks.now());
            if (i == 13) r.setRoot(HOME);
            r.tasks.advance(2000);
            check(r.backCalls == 2 && r.confirmed.size() == 2 && r.tasks.size() == 0,
                    "二跳派发前撤销 " + i);
        }
        Rig swap = afterReturn(wallet, true);
        swap.setRoot(wallet, "AdDetail", 25);
        swap.coordinator.startRepeat(wallet, 25, swap.tasks.now());
        swap.tasks.advance(200);
        swap.setRoot(wallet, "AdDetail", 26);
        swap.coordinator.onWindowState(wallet, "AdDetail", 26, swap.tasks.now());
        swap.tasks.advance(500);
        check(swap.backCalls == 4, "同一目标返回后仍有新广告窗口，按既有间隔补救");
        swap.coordinator.onWindowState(wallet, "AdDetail", 26, swap.tasks.now());
        swap.tasks.advance(1800);
        check(swap.backCalls == 4 && swap.confirmed.size() == 2 && !swap.coordinator.isActive()
                && swap.windows.jumpState().isAbandoned(sport, wallet), "二跳超时无循环、不计成功");
        Rig invalidated = afterReturn(wallet, true);
        invalidated.windows.protect("com.miui.securitycore");
        invalidated.windows.protect(null);
        check(invalidated.windows.onState(wallet, "AdDetail", invalidated.tasks.now(), null, SETTINGS)
                .action != BLOCK, "分身选择器结束后不复用旧证据");
        Rig expired = afterReturn(wallet, true);
        expired.tasks.advance(BlockEngine.BLOCK_COOLDOWN_MS - 100);
        check(!expired.windows.jumpState().takeCampusReturn(wallet, expired.tasks.now()),
                "冷却期结束时不再适用二跳例外");
    }

    public static void main(String[] args) {
        campusRepeat();
        campusDouyin();
        campusLanding();
        campusLandingFocus();
        campusSequence();
        campusRetained();
        delayedRootAndConfirm();
        firstBackFailSecondSuccess();
        twiceBackFailRecovery();
        timeoutWithSentAndNullRoot();
        missingAfterBack();
        dispatchBoundary();
        transientSystemUi();
        userInterventionAndAutoEcho();
        launcherSystemUiAndInterruptions();
        System.out.println("JumpCoordinatorTest passed: " + checks);
    }
}
