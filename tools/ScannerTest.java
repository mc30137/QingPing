package com.qingping.clean;

import android.view.accessibility.AccessibilityNodeInfo;
import java.util.Arrays;
import java.util.List;

public final class ScannerTest {
    private static final String APP = "com.baidu.netdisk";
    private static final List<Rule> RULES = Arrays.asList(
            new Rule("*", Rule.TYPE_TEXT, RuleMatcher.SKIP_REGEX, 0, true),
            new Rule("*", Rule.TYPE_ID, "skip", 0, true),
            new Rule(APP, Rule.TYPE_IMG_AD_XY, "906,67", 900, false));
    private static int checks;

    private static SplashScanner scanner(SplashSession session) {
        return new SplashScanner(session, RULES, 1000, 2000, () -> 0L);
    }

    private static void check(boolean result, String label) {
        if (!result) {
            throw new AssertionError(label);
        }
        checks++;
    }

    private static void campus() {
        String pkg = BlockEngine.SPECIAL_PKG;
        SplashSession session = new SplashSession(pkg, 1000, true);
        SplashScanner scanner = scanner(session);
        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        AccessibilityNodeInfo button = new AccessibilityNodeInfo();
        root.pkg = button.pkg = pkg;
        button.w = button.h = 64;
        button.y = 1600;
        root.children.add(button);
        button.parent = root;
        SplashScanner late = new SplashScanner(new SplashSession(pkg, 1000, true),
                Arrays.asList(new Rule(pkg, Rule.TYPE_IMG_AD_XY, "906,67", 900, false)),
                1000, 2000, () -> 0L);
        check(late.find(root, 14000, null) == null, "校园长驻扫描不执行过期坐标");
        root.reads = 0;
        button.desc = "关闭验证";
        check(scanner.find(root, 3000, null) == null, "不关闭验证码");
        button.desc = "关闭";
        check(scanner.find(root, 5100, null) == null, "普通关闭不误点");
        root.id = pkg + ":id/home_banner";
        check(SplashScanner.campusAdSource(button), "首页无 ID 的轮播卡片");
        SplashScanner.Target banner = scanner.find(root, 7000, null);
        check(banner != null && !banner.coordinate, "横幅关闭按钮");
        root.id = null;
        button.id = pkg + ":id/ad_close";
        button.desc = "";
        SplashScanner.Target icon = scanner.find(root, 9000, null);
        check(icon != null && icon.id.equals(button.id) && root.reads == 2, "广告 ID 快查");
        root.id = pkg + ":id/home_ad";
        button.id = pkg + ":id/tianmu_suspend_iv_pic";
        check(scanner.find(root, 11000, null) == null, "不点击天目广告图片");
        button.id = pkg + ":id/tianmu_suspend_rl_container";
        check(scanner.find(root, 13000, null) == null, "不点击广告容器");
        button.id = pkg + ":id/tianmu_suspend_iv_close";
        int reads = root.reads;
        icon = scanner.find(root, 15000, null);
        check(icon != null && icon.id.equals(button.id) && root.reads == reads,
                "天目悬浮广告关闭控件直查");
        check(scanner.verify(root, icon) != null, "悬浮广告派发前复查");
        button.id = null;
        button.text = "2S | 跳过";
        check(scanner.find(root, 15300, icon) == null, "新广告不干扰旧广告确认");
        check(scanner.find(root, 15900, null) != null, "接续广告仍可扫");
        check(!session.expired(500000) && session.nextPollDelay(500000) == -1, "五分钟后按事件扫描");
        for (int i = 0; i < 4; i++) {
            session.dispatched(20000 + i * 500, false);
            session.completed(true);
        }
        check(session.observe(22500, true, true) == SplashSession.Step.STOP
                && !session.busy() && !session.pending(), "单条广告失败不终止整轮");
    }

    public static void main(String[] args) {
        campus();
        SplashSession session = new SplashSession(APP, 1000, false);
        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        check(scanner(session).find(root, 1900, null) == null, "没有采样，不点图片");
        SplashScanner.Target image = scanner(session).find(root, 3100, null);
        check(image.coordinate && image.x == 906 && image.y == 134, "白名单全屏图片");
        session.dispatched(3100, true);
        for (int i = 0; i < 90; i++) {
            root.children.add(new AccessibilityNodeInfo());
        }
        check(scanner(session).find(root, 3800, null) == null && root.reads == 0, "首页不重复点击");
        session = new SplashSession(APP, 1000, false);
        check(scanner(session).find(root, 3100, null) == null, "复杂页面不点图片");
        for (int i = 0; i < 70; i++) {
            root.children.add(new AccessibilityNodeInfo());
        }
        session = new SplashSession(APP, 1000, false);
        root.reads = 0;
        check(scanner(session).find(root, 3100, null) == null && root.reads == 119, "含根最多 120 节点");
        root.children.clear();
        root.h = 1200;
        session = new SplashSession(APP, 1000, false);
        check(scanner(session).find(root, 3100, null) == null, "非全屏不点");
        root.h = 2000;
        AccessibilityNodeInfo button = new AccessibilityNodeInfo();
        button.x = 850;
        button.y = 1750;
        button.w = 120;
        button.h = 80;
        button.text = "Skip 3";
        root.children.add(button);
        root.reads = 0;
        session = new SplashSession(APP, 1000, false);
        SplashScanner.Target text = scanner(session).find(root, 1500, null);
        check(!text.coordinate && text.y == 1790 && root.reads == 0, "底部快速路径");
        check(!scanner(session).safeCoordinate(root, image), "派发前新出现跳过文字");
        button.y = 180;
        check(scanner(session).verify(root, text) == null, "按钮移动后放弃旧位置");
        button.focused = true;
        check(SplashScanner.inputFocused(root), "聚焦输入框");
        button.focused = false;
        button.text = "";
        button.id = APP + ":id/btn_skip";
        SplashScanner.Target icon = scanner(session).find(root, 3100, null);
        check(!icon.coordinate && root.reads == 1, "兜底命中仅 ID 节点");
        check(scanner(session).verify(root, icon) != null, "完整 ID 可验证");
        check(scanner(session).find(root, 3300, icon) != null && root.reads == 1, "图标仍在，无二次遍历");
        root.children.clear();
        check(scanner(session).find(root, 3600, icon) == null, "图标消失");
        session = new SplashSession(APP, 1000, false);
        check(session.nextPollDelay(1000) == 130, "首轮不重复调度");
        check(session.nextPollDelay(1523) == 127, "跳过逾期轮次");
        check(session.nextPollDelay(12001) == -1, "普通轮询结束");
        check(!session.expired(13000) && session.expired(13001), "保留事件补扫窗口");
        SplashSession special = new SplashSession(BlockEngine.SPECIAL_PKG, 1000, true);
        check(special.nextPollDelay(23000) == 1000 && special.nextPollDelay(301001) == -1,
                "专属轮询上限");
        root.reads = 0;
        for (int i = 0; i < 50; i++) {
            root.children.add(new AccessibilityNodeInfo());
        }
        long[] clock = {0};
        SplashScanner slow = new SplashScanner(session, RULES, 1000, 2000, () -> clock[0] += 20000000L);
        check(slow.find(root, 3100, null) == null && slow.incomplete(), "超时页面不触发坐标");
        check(root.reads == 5 && slow.visitedNodes() == 6, "超时停止 IPC");
        root.children.clear();
        button.text = "Skip 3";
        root.children.add(button);
        check(slow.find(root, 3300, null) != null && slow.visitedNodes() == 0 && !slow.incomplete(),
                "超时后快速查询仍有效");
        root.children.clear();
        check(slow.find(root, 3600, null) == null && root.reads == 5, "超时后不重复遍历");
        System.out.println("ScannerTest passed: " + checks);
    }
}
