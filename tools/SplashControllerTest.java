package com.qingping.clean;

import android.os.Handler;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Consumer;

/** 使用真实的控制器、会话和扫描器。只替换 Android 主线程、活动窗口与手势出口。 */
public final class SplashControllerTest {
    private static final String APP = "tv.danmaku.bili";
    private static final String SPORT = Rule.SPECIAL_PKG;
    private static final List<Rule> RULES = Arrays.asList(
            new Rule("*", Rule.TYPE_TEXT, RuleMatcher.SKIP_REGEX, 0, true),
            new Rule("*", Rule.TYPE_ID, "count_down", 0, true));
    private static int checks;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        checks++;
    }

    private static final class Phone implements SplashController.Host {
        final Handler tasks = new Handler();
        final SplashController controller = new SplashController(this, tasks, tasks::now);
        final List<Consumer<Boolean>> gestures = new ArrayList<>();
        final List<String> events = new ArrayList<>();
        final AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        final AccessibilityNodeInfo button = new AccessibilityNodeInfo();
        final String pkg;
        boolean enhanced, allowed = true, active = true, accepted = true, missing, broken;
        int reads, shots, x, y;
        Runnable beforeRefresh;

        Phone(String pkg) {
            this.pkg = pkg;
            root.pkg = button.pkg = pkg;
            button.parent = root;
            button.text = "Skip 3";
            button.id = pkg + ":id/count_down";
            button.w = 100;
            button.h = 60;
            button.x = 840;
            button.y = 1800;
            root.children.add(button);
            controller.setRules(RULES);
        }

        void start() {
            controller.start(pkg, tasks.now(), 1000, 2000);
            controller.onEvent(pkg, tasks.now());
            tasks.advance(0);
        }

        @Override public boolean isSpecial(String name) { return enhanced; }
        @Override public boolean canScan() { return allowed; }
        @Override public AccessibilityNodeInfo getRootInActiveWindow() {
            reads++;
            if (reads == 2 && beforeRefresh != null) beforeRefresh.run();
            return missing ? null : root;
        }
        @Override public boolean stillActive(String name, int window) {
            return active && window == root.windowId && name.equals(root.pkg);
        }
        @Override public String testShot(String name) { return "shot" + ++shots; }
        @Override public boolean dispatchTap(String name, int x, int y, Consumer<Boolean> callback) {
            this.x = x;
            this.y = y;
            gestures.add(callback);
            if (broken) throw new IllegalStateException("模拟系统拒绝手势");
            return accepted;
        }
        @Override public void onSkipped(String name, String shot) { events.add(name + "/" + shot); }
    }

    private static void success() {
        Phone p = new Phone(APP);
        p.start();
        check(p.gestures.size() == 1 && p.x == 890 && p.y == 1830, "初次轮询和窗口事件只点一次底部中心");
        check(p.events.isEmpty() && p.shots == 1, "派发不记账");
        p.tasks.advance(200);
        check(p.gestures.size() == 1 && p.events.isEmpty(), "手势未完成时不重试");
        p.root.children.clear();
        p.gestures.get(0).accept(true);
        p.tasks.advance(160);
        check(p.events.isEmpty(), "第一次缺失不记账");
        p.tasks.advance(300);
        check(p.events.equals(Arrays.asList(APP + "/shot1")), "两次确认后关联本轮截图");
        p.tasks.advance(15000);
        check(p.gestures.size() == 1 && p.events.size() == 1 && p.tasks.size() == 0, "结束后不再触摸和记账");
    }

    private static void staleCallbacks() {
        Phone p = new Phone(APP);
        p.start();
        Consumer<Boolean> old = p.gestures.get(0);
        p.controller.stop();
        check(p.tasks.size() == 0 && p.controller.session() == null, "熄屏或授权取消全部开屏任务");
        p.start();
        old.accept(false);
        old.accept(true);
        check(p.tasks.size() == 2 && p.controller.session().busy(), "同包重开，旧回调不改变新手势");
        p.root.children.clear();
        p.tasks.advance(400);
        check(p.events.isEmpty(), "旧回调不替新手势记账");
        p.gestures.get(1).accept(true);
        p.tasks.advance(500);
        check(p.events.equals(Arrays.asList(APP + "/shot2")), "只确认重开后的操作");
        p.start();
        int reads = p.reads;
        p.tasks.advance(121);
        p.controller.onEvent("com.example.other", p.tasks.now());
        check(p.reads == reads, "其他包内容事件不触发当前扫描");
        p.controller.stop();
        p.tasks.advance(60000);
        check(p.reads == reads && p.tasks.size() == 0, "停止不残留轮询");

        boolean[] unrelated = {false};
        p.tasks.postDelayed(() -> unrelated[0] = true, 500);
        p.start();
        p.controller.stop();
        p.tasks.advance(500);
        check(unrelated[0], "开屏停止不能移除共用 Handler 上的其他任务");
    }

    private static void guards() {
        for (String cls : new String[]{"PermissionDialog", "WXPayEntryActivity"}) {
            Phone p = new Phone(APP);
            p.root.className = cls;
            p.start();
            p.tasks.advance(3500);
            check(p.shots == 0 && p.gestures.isEmpty() && p.root.reads == 0, "豁免 " + cls);
        }
        Phone locked = new Phone(APP);
        locked.allowed = false;
        locked.start();
        check(locked.reads == 0, "锁屏或跳转时不读窗口");
        for (String pkg : new String[]{"android", "com.android.permissioncontroller", "com.tencent.mm"}) {
            Phone p = new Phone(pkg);
            p.start();
            check(p.gestures.isEmpty() && p.shots == 0, "排除 " + pkg);
        }
        for (int mode = 0; mode < 7; mode++) {
            Phone p = new Phone(APP);
            final int value = mode;
            p.beforeRefresh = () -> {
                switch (value) {
                    case 0: p.root.windowId++; break;
                    case 1: p.root.pkg = "com.example.other"; break;
                    case 2: p.button.x -= 100; break;
                    case 3: p.button.focused = true; break;
                    case 4: p.root.refreshable = false; break;
                    case 5: p.root.children.clear(); break;
                    case 6: p.allowed = false; break;
                }
            };
            p.start();
            check(p.gestures.isEmpty() && p.shots == 0, "派发前窗口复核 " + mode);
        }
        Phone late = new Phone(APP);
        late.active = false;
        late.start();
        check(late.gestures.isEmpty(), "最后一次检查已离开前台");
        late.active = true;
        late.tasks.advance(130);
        late.gestures.get(0).accept(true);
        late.root.children.clear();
        late.tasks.advance(600);
        check(late.events.equals(Arrays.asList(APP + "/shot2")), "未派发的截图不关联新操作");
        Phone stopped = new Phone(APP);
        stopped.beforeRefresh = stopped.controller::stop;
        stopped.start();
        check(stopped.gestures.isEmpty() && stopped.tasks.size() == 0, "复查期间取消后不能再派发手势");
    }

    private static void unsuccessful() {
        for (int mode = 0; mode < 4; mode++) {
            Phone p = new Phone(APP);
            p.accepted = mode != 1;
            p.broken = mode == 2;
            p.start();
            if (mode == 0) p.gestures.get(0).accept(false);
            p.root.children.clear();
            p.tasks.advance(8000);
            if (mode == 3) p.gestures.get(0).accept(true);
            p.tasks.advance(500);
            check(p.gestures.size() == 1 && p.events.isEmpty(), "取消、拒绝、异常、超时 " + mode);
        }
        Phone p = new Phone(APP);
        p.start();
        for (int i = 0; i < 4; i++) {
            check(p.gestures.size() == i + 1, "按钮未消失重试 " + i);
            p.gestures.get(i).accept(true);
            for (int n = 0; n < 30 && p.gestures.size() == i + 1; n++) p.tasks.advance(100);
        }
        p.tasks.advance(12000);
        check(p.gestures.size() == 4 && p.shots == 1 && p.events.isEmpty(), "四次停止且不记账");
    }

    private static void coordinate() {
        Phone p = new Phone(APP);
        p.root.children.clear();
        p.controller.setRules(Arrays.asList(new Rule(APP, Rule.TYPE_IMG_AD_XY, "906,67", 900, false)));
        p.start();
        p.tasks.advance(1999);
        check(p.gestures.isEmpty(), "两秒内绝不走图片坐标");
        p.tasks.advance(500);
        check(p.gestures.size() == 1 && p.x == 906 && p.y == 134, "白名单全屏极简页面单次手势");
        p.gestures.get(0).accept(true);
        p.tasks.advance(10000);
        check(p.shots == 0 && p.events.isEmpty() && p.gestures.size() == 1, "无节点不记账、不重试");
    }

    private static Phone campus() {
        Phone p = new Phone(SPORT);
        p.enhanced = true;
        p.button.text = "";
        p.button.id = SPORT + ":id/tianmu_suspend_iv_close";
        return p;
    }

    private static void ruleChanges() {
        Phone p = campus();
        p.start();
        check(p.gestures.size() == 1, "专属策略立即按 ID 识别");
        p.enhanced = false;
        p.controller.setRules(RULES);
        p.gestures.get(0).accept(true);
        check(p.controller.session() == null && p.tasks.size() == 0, "移除白名单撤销等待中的确认");
        p.start();
        p.tasks.advance(4000);
        check(p.gestures.size() == 1 && p.events.isEmpty(), "关闭专属增强后回落通用规则");
        p.enhanced = true;
        p.controller.setRules(RULES);
        check(p.controller.session() == null, "中途启用增强不复用旧会话");
        p.start();
        p.gestures.get(1).accept(false);
        p.controller.setRules(RULES);
        p.tasks.advance(3000);
        check(p.gestures.size() == 2 && p.events.isEmpty(), "重读规则不清空失败按钮");
        p.button.id = SPORT + ":id/ad_close";
        p.tasks.advance(2500);
        check(p.gestures.size() == 3, "下一广告仍可响应");
        p.gestures.get(2).accept(true);
        p.root.children.clear();
        p.tasks.advance(600);
        check(p.events.equals(Arrays.asList(SPORT + "/shot3")), "只记录后续确认成功的按钮");
    }

    private static void delayedConfirmation() {
        Phone p = campus();
        p.root.children.clear();
        p.start();
        p.tasks.advance(65000);
        check(p.tasks.size() == 0, "长驻页面无广告时停止轮询");
        p.root.children.add(p.button);
        p.controller.onEvent(SPORT, p.tasks.now());
        check(p.gestures.size() == 1, "事件唤起长驻页面");
        p.gestures.get(0).accept(true);
        p.tasks.advance(200);
        check(p.events.isEmpty(), "关闭动画未结束时不能确认");
        p.root.children.clear();
        p.tasks.advance(600);
        check(p.events.size() == 1 && p.tasks.size() == 0, "主动轮询结束后仍能完成两次确认并停下");
        p.tasks.advance(1800);
        p.root.children.add(p.button);
        p.controller.onEvent(SPORT, p.tasks.now());
        check(p.gestures.size() == 2, "确认后仍处理后续广告");
        p.tasks.advance(3100);
        p.gestures.get(1).accept(true);
        check(!p.controller.session().pending() && p.events.size() == 1 && p.tasks.size() == 0,
                "系统丢失回调时超时，迟到的完成事件无效");
    }

    private static void unreliableWindow() {
        Phone p = new Phone(APP);
        p.start();
        p.gestures.get(0).accept(true);
        p.root.children.clear();
        p.tasks.advance(150);
        p.missing = true;
        p.tasks.advance(190);
        p.missing = false;
        p.tasks.advance(140);
        check(p.events.isEmpty(), "中间读不到窗口时必须重新确认");
        p.tasks.advance(500);
        check(p.events.size() == 1, "窗口恢复后能再次确认");
        p = new Phone(APP);
        p.start();
        p.gestures.get(0).accept(true);
        p.missing = true;
        p.tasks.advance(4000);
        p.root.children.clear();
        p.missing = false;
        p.tasks.advance(4000);
        check(p.events.isEmpty() && p.tasks.size() == 0, "超时后不能根据新页面补记");
    }

    private static void windowSequence() {
        Phone p = new Phone(APP);
        WindowTracker w = new WindowTracker();
        WindowTracker.Options settings = new WindowTracker.Options(true, false, false, false);
        w.onState("com.miui.home", "Home", p.tasks.now(), null, settings);
        p.tasks.advance(300);
        check(w.onWindowsChanged(APP, "FrameLayout", p.tasks.now(), null), "层级事件可启动控制器");
        p.start();
        SplashSession started = p.controller.session();
        WindowTracker.Change enter = w.onState(APP, "Splash", p.tasks.now(), started, settings);
        check(enter.action == WindowTracker.Action.KEEP && "com.miui.home".equals(enter.from),
                "随后状态事件复用开屏会话，保留真实跨包来源");
        p.gestures.get(0).accept(true);
        p.root.children.clear();
        p.tasks.advance(150);
        WindowTracker.Change leave = w.onState("com.xiaomi.market", "Main", p.tasks.now(), started, settings);
        check(leave.action == WindowTracker.Action.BLOCK && APP.equals(leave.from), "跳转先于消失确认");
        p.controller.stop();
        p.tasks.advance(21000);
        check(p.events.isEmpty() && p.tasks.size() == 0, "跳转取消开屏确认，防止重复记账");
        check(w.onUnlock(APP, "Main", p.tasks.now()) == WindowTracker.Probe.OPEN, "解锁补开扫描窗口");
        p.start();
        check(w.onUnlock(APP, "Main", p.tasks.now()) == WindowTracker.Probe.ALREADY_OPEN,
                "同次解锁不重复启动控制器");
    }

    public static void main(String[] args) {
        success();
        staleCallbacks();
        guards();
        unsuccessful();
        coordinate();
        ruleChanges();
        delayedConfirmation();
        unreliableWindow();
        windowSequence();
        check(Log.warnings == 1, "只有模拟系统拒绝手势产生警告");
        System.out.println("SplashControllerTest passed: " + checks);
    }
}
