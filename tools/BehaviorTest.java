package com.qingping.clean;

import java.util.Arrays;
import java.util.List;

import static com.qingping.clean.SplashSession.Step.*;

/** 通过 tools/test_behavior.py 运行。时间来自测试输入，不需要手机或 Android SDK。 */
public final class BehaviorTest {
    private static int checks;
    private static final String APP = "com.baidu.netdisk";
    private static final String TARGET = "com.taobao.taobao";

    private static void check(boolean ok, String label) {
        if (!ok) {
            throw new AssertionError(label);
        }
        checks++;
    }

    private static void rules() {
        for (int type : new int[]{Rule.TYPE_XY, Rule.TYPE_IMG_AD_XY}) {
            for (String pkg : new String[]{"*", "", "  ", null, "com.*"}) {
                check(!new Rule(pkg, type, "1,2", 0, false).matchesPkg(APP), "坐标范围 " + pkg);
            }
            Rule rule = new Rule(APP, type, "1,2", 0, false);
            check(rule.matchesPkg(APP) && !rule.matchesPkg(TARGET), "包名隔离");
        }
        check(Rule.parseXy("-1,23") == null && Rule.parseXy("1,2,") == null, "错误坐标");
        check(Rule.validScope(Rule.TYPE_SPECIAL_PKG, Rule.SPECIAL_PKG), "增强白名单");
        check(!Rule.validScope(Rule.TYPE_SPECIAL_PKG, "com.tencent.mobileqq"), "QQ 不增强");
        List<Rule> rules = Arrays.asList(new Rule("*", Rule.TYPE_TEXT, RuleMatcher.SKIP_REGEX, 0, true),
                new Rule("*", Rule.TYPE_ID, "count_down", 0, true));
        for (String label : new String[]{"Skip 3", "4S | 跳过", "跳过 (5s)", "5s • 跳过", "关闭广告"}) {
            check(RuleMatcher.matches(rules, "tv.danmaku.bili", .96f, label, null, null), label);
        }
        check(RuleMatcher.matches(rules, "tv.danmaku.bili", .96f, null, null,
                "tv.danmaku.bili:id/count_down"), "底部 ID");
        check(!RuleMatcher.matches(rules, APP, .1f, "跳过开屏广告", null, null), "搜索建议");
        check(!SplashPolicy.forPackage("com.tencent.mobileqq", true).continuous, "QQ 隔离");
        check(SplashPolicy.forPackage(Rule.SPECIAL_PKG, true).continuous, "增强");
        check(!BlockEngine.canAct(APP, "com.android.permissioncontroller", "GrantPermissionsActivity"), "授权");
        check(!BlockEngine.canAct(APP, APP, "PermissionDialog"), "同包权限");
        check(!BlockEngine.canAct(APP, APP, "WXPayEntryActivity"), "同包支付");
        check(!BlockEngine.canAct(APP, null, null), "未知窗口");
        check(!BlockEngine.canAct(APP, TARGET, null), "前台切换");
        check(BlockEngine.canAct(APP, APP, "MainActivity"), "普通活动");
        check(!BlockEngine.onWindowSwitch("com.tencent.mobileqq", "tv.danmaku.bili",
                400, 1000000, true, false, false, true, true).block, "增强不作用于 QQ");
        check(!BlockEngine.onWindowSwitch(APP, Rule.SPECIAL_PKG, 400, 1000000,
                true, false, false, true, true).block, "增强只检查来源");
    }

    private static void splash() {
        SplashSession s = new SplashSession(APP, 1000, false);
        check(!s.takeFallback(2999) && s.takeFallback(3000) && !s.takeFallback(5000), "两秒后最多一次");
        s.dispatched(3000, true);
        check(!s.allowsCoordinate() && s.observe(3300, true, false) == STOP, "图片广告切首页不重试");
        check(s.confirmedAt == 0, "坐标不误报");
        s = new SplashSession(APP, 1000, false);
        for (int i = 0; i < 4; i++) {
            long now = 1200 + i * 400;
            check(s.observe(now, true, true) == TAP, "第 " + (i + 1) + " 次点击");
            s.dispatched(now, false);
            check(s.observe(now + 50, true, false) == WAIT, "手势未完成");
            s.completed(true);
            check(s.observe(now + 150, true, true) == WAIT, "仍可见，不立即重试");
        }
        check(s.observe(3100, true, true) == STOP && s.confirmedAt == 0, "四次失败不记账");
        s = new SplashSession(APP, 1000, false);
        check(s.observe(1200, true, true) == TAP, "命中");
        s.dispatched(1200, false);
        s.completed(true);
        check(s.observe(1350, true, false) == WAIT, "短暂缺失");
        check(s.observe(1500, false, false) == WAIT, "查询失败");
        check(s.observe(1650, true, false) == WAIT, "失败后重新确认");
        check(s.observe(1800, true, false) == CONFIRM, "连续两次消失");
        check(s.observe(2000, true, false) == STOP, "只计一次");
        s = new SplashSession(APP, 3000, false);
        s.dispatched(3300, false);
        s.completed(false);
        check(s.observe(4000, true, false) == STOP && s.confirmedAt == 0, "取消手势不记账");
        s = new SplashSession(Rule.SPECIAL_PKG, 1000, true);
        int traversals = 0;
        for (long now = 1000; now < 301000; now += 1000) {
            if (s.takeFallback(now)) {
                traversals++;
            }
        }
        check(traversals == 1, "五分钟内仅一次兜底遍历");
        check(s.takeCloseQuery(310000) && !s.takeCloseQuery(311499)
                && s.takeCloseQuery(311500), "专属 ID 独立限频");
        s = new SplashSession(APP, 1000, false);
        s.dispatched(1200, false);
        s.cancelButton(new SplashScanner.Target(500, 200, "pkg:id/skip", null, false));
        check(s.observe(1600, true, true) == STOP && s.confirmedAt == 0, "普通手势取消后停止重试");
    }

    private static void jump() {
        for (String launcher : new String[]{"com.miui.home", "com.android.launcher3"}) {
            check(!BlockEngine.isCallerReturn(launcher, APP, APP, 7594), "桌面重开不算回跳");
            check(!BlockEngine.suppressReturnScan(launcher, true, false), "桌面重开允许轮询");
        }
        for (String payer : new String[]{"com.tencent.mm", "com.eg.android.AlipayGphone", "com.google.android.gms"}) {
            boolean back = BlockEngine.isCallerReturn(payer, APP, APP, 7594);
            check(back && BlockEngine.suppressReturnScan(payer, back, false), "支付或授权回跳不扫描");
        }
        check(!BlockEngine.isCallerReturn("com.tencent.mm", APP, APP, 180000), "回跳过期");
        check(BlockEngine.suppressReturnScan(APP, false, true), "收银台不扫描");
        JumpController j = new JumpController(APP, TARGET, "", 1000);
        check(j.observe(1000, null) == JumpController.Step.WAIT, "无窗口不返回");
        check(j.observe(1100, TARGET) == JumpController.Step.BACK, "目标已确认");
        j.dispatched(1100, false);
        check(j.observe(1300, null) == JumpController.Step.WAIT, "未知窗口禁止重试");
        check(j.observe(1400, TARGET) == JumpController.Step.BACK, "允许一次重试");
        j.dispatched(1400, false);
        check(j.observe(1500, APP) == JumpController.Step.CANCEL, "两次失败");
        j = new JumpController(APP, TARGET, "", 1000);
        j.observe(1000, TARGET);
        j.dispatched(1000, true);
        check(j.observe(1500, TARGET) == JumpController.Step.WAIT, "无残余事件不重复返回");
        check(j.observe(1600, APP) == JumpController.Step.CONFIRM, "确认来源");
        check(j.observe(1700, APP) == JumpController.Step.CANCEL, "只计一次返回");
        j = new JumpController(APP, TARGET, "", 1000);
        check(j.observe(1100, "com.android.permissioncontroller") == JumpController.Step.CANCEL, "权限弹窗");
        j = new JumpController(APP, TARGET, "", 1000);
        check(j.observe(2600, TARGET) == JumpController.Step.CANCEL, "超时放弃");
        JumpState state = new JumpState();
        state.markBackAttempt(APP, 20000);
        check(!BlockEngine.onWindowSwitch(APP, TARGET, 900, 20900,
                true, false, true, false, true, false, state).block, "失败冷却");
        check(BlockEngine.onWindowSwitch(APP, TARGET, 1800, 21800,
                true, false, true, false, true, false, state).block, "冷却结束");
    }

    public static void main(String[] args) {
        rules();
        splash();
        jump();
        System.out.println("BehaviorTest passed: " + checks);
    }
}
