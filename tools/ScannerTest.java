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

    private static void campusCountdown() {
        String pkg = Rule.SPECIAL_PKG;
        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        AccessibilityNodeInfo b = new AccessibilityNodeInfo();
        root.pkg = b.pkg = pkg;
        root.children.add(b);
        b.id = pkg + ":id/tev_countdown";
        b.text = "4S | 跳过";
        b.x = 50;
        b.y = 120;
        b.w = 200;
        b.h = 80;
        SplashScanner s = scanner(new SplashSession(pkg, 1000, true));
        SplashScanner.Target hit = s.find(root, 1200);
        check(hit.x == 200 && hit.y == 160 && !hit.coordinate, "只点分隔线右侧跳过文字");
        check(scanner(new SplashSession(pkg, 1000, false)).find(root, 1200).x == 150,
                "关闭校园增强后点控件中心");
        b.text = "3S|跳过";
        b.x += 10;
        check(s.verify(root, hit).x == 210, "派发前按新位置复核跳过文字");
        b.text = "跳过 | 3S";
        check(s.find(root, 1300).x == 160, "倒序按钮不偏移");
        b.text = "3S | 跳过";
        b.id += "_other";
        check(s.find(root, 1400).x == 160, "相似 ID 不偏移");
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
        check(late.find(root, 14000) == null, "校园长驻扫描不执行过期坐标");
        root.reads = 0;
        button.desc = "关闭验证";
        check(scanner.find(root, 3000) == null, "不关闭验证码");
        button.desc = "关闭";
        check(scanner.find(root, 5100) == null, "普通关闭不误点");
        root.id = pkg + ":id/home_banner";
        check(CampusAdPolicy.isAdSource(button), "首页无 ID 的轮播卡片");
        SplashScanner.Target banner = scanner.find(root, 7000);
        check(banner != null && !banner.coordinate, "横幅关闭按钮");
        root.id = null;
        button.id = pkg + ":id/ad_close";
        button.desc = "";
        SplashScanner.Target icon = scanner.find(root, 9000);
        check(icon != null && icon.id.equals(button.id) && root.reads == 1, "广告 ID 快查，校园也只遍历一次");
        root.id = pkg + ":id/home_ad";
        button.id = pkg + ":id/tianmu_suspend_iv_pic";
        check(scanner.find(root, 11000) == null, "不点击天目广告图片");
        button.id = pkg + ":id/tianmu_suspend_rl_container";
        check(scanner.find(root, 13000) == null, "不点击广告容器");
        button.id = pkg + ":id/tianmu_suspend_iv_close";
        int reads = root.reads;
        icon = scanner.find(root, 15000);
        check(icon != null && icon.id.equals(button.id) && root.reads == reads,
                "天目悬浮广告关闭控件直查");
        check(scanner.verify(root, icon) != null, "悬浮广告派发前复查");
        button.id = null;
        button.text = "2S | 跳过";
        check(scanner.recheck(root, 15300, icon) == SplashScanner.Presence.ABSENT, "新广告不干扰旧广告确认");
        check(scanner.find(root, 15900) != null, "接续广告仍可扫");
        check(!session.expired(500000) && session.nextPollDelay(500000) == -1, "五分钟后按事件扫描");
        for (int i = 0; i < 4; i++) {
            session.dispatched(20000 + i * 500, false);
            session.completed(true);
        }
        check(session.observe(22500, true, true) == SplashSession.Step.STOP
                && !session.busy() && !session.pending(), "单条广告失败不终止整轮");
    }

    private static void isolation() {
        String pkg = Rule.SPECIAL_PKG;
        check(CampusAdPolicy.isLogin(pkg, "demo.LoginActivity")
                && !CampusAdPolicy.isLogin(APP, "demo.LoginActivity"), "登录页匹配有包名边界");
        for (String name : new String[]{"com.tencent.mobileqq", "com.tencent.mm", APP, pkg + ".other", pkg}) {
            boolean enable = !pkg.equals(name);
            SplashSession s = new SplashSession(name, 1000, enable);
            AccessibilityNodeInfo root = new AccessibilityNodeInfo();
            AccessibilityNodeInfo b = new AccessibilityNodeInfo();
            root.pkg = b.pkg = name;
            b.parent = root;
            b.w = b.h = 60;
            b.text = "关闭";
            b.id = name + ":id/tianmu_suspend_iv_close";
            root.id = name + ":id/home_banner";
            root.children.add(b);
            SplashScanner sc = new SplashScanner(s, Arrays.asList(), 1000, 2000, () -> 0L);
            check(sc.find(root, 3500) == null && !s.takeCloseQuery(3500) && s.expired(13001),
                    "非白名单不得使用专属关闭和长驻扫描 " + name);
        }
        AccessibilityNodeInfo parent = new AccessibilityNodeInfo();
        AccessibilityNodeInfo label = new AccessibilityNodeInfo();
        AccessibilityNodeInfo close = new AccessibilityNodeInfo();
        parent.pkg = close.pkg = label.pkg = pkg;
        parent.children.add(close);
        parent.children.add(label);
        close.parent = parent;
        close.text = "×";
        label.text = "广告";
        SplashPolicy policy = SplashPolicy.forPackage(pkg, true);
        check(policy.matchDelay(RULES, pkg, close, .8f) == 0, "相邻可见广告标签可确认关闭按钮");
        label.visible = false;
        check(policy.matchDelay(RULES, pkg, close, .8f) == Long.MAX_VALUE, "隐藏标签不作广告证据");
        label.visible = true;
        label.pkg = APP;
        check(policy.matchDelay(RULES, pkg, close, .8f) == Long.MAX_VALUE, "不借用其他包的广告标签");
        for (String id : new String[]{"home_banner", "home_ad", "iv_banner",
                "tianmu_suspend_iv_pic", "tianmu_suspend_rl_container"}) {
            close.id = pkg + ":id/" + id;
            check(CampusAdPolicy.isAdSource(close)
                    && policy.matchDelay(RULES, pkg, close, .1f) == Long.MAX_VALUE, "广告主体只提供上下文 " + id);
        }
    }

    private static void regression117() {
        List<Rule> ids = Arrays.asList(new Rule("*", Rule.TYPE_ID, "ad_close", 0, true),
                new Rule("*", Rule.TYPE_ID, "close_ad", 0, true),
                new Rule("*", Rule.TYPE_ID, "skip", 0, true));
        for (String id : new String[]{"download_close", "upload_close", "thread_close",
                "close_address", "skipper", "unskippable"}) {
            check(!RuleMatcher.matches(ids, APP, .1f, "", "", APP + ":id/" + id)
                    && !CampusAdPolicy.isCloseId(id), "拒绝 ID 碰撞 " + id);
        }
        for (String id : new String[]{"iv_ad_close", "close_ad_btn", "tt_splash_skip", "btnSkipAd"}) {
            check(RuleMatcher.matches(ids, APP, .9f, "", "", APP + ":id/" + id), id);
        }
        check(RuleMatcher.matches(Arrays.asList(new Rule(APP, Rule.TYPE_ID, "oad_cl", 0, false)),
                APP, .1f, "", "", "download_close"), "保留用户自定义片段");
        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        AccessibilityNodeInfo b = new AccessibilityNodeInfo();
        root.children.add(b);
        b.w = b.h = 64;
        for (int type : new int[]{Rule.TYPE_ID, Rule.TYPE_TEXT}) {
            b.id = type == Rule.TYPE_ID ? APP + ":id/dismiss_button" : null;
            b.text = type == Rule.TYPE_TEXT ? "dismiss 3" : "";
            Rule rule = new Rule(APP, type, type == Rule.TYPE_ID ? "dismiss" : "dismiss [0-9]", 5000, false);
            SplashSession s = new SplashSession(APP, 1000, false);
            SplashScanner delayed = new SplashScanner(s, Arrays.asList(rule), 1000, 2000);
            root.reads = 0;
            check(delayed.find(root, 3100) == null, "兜底不能提前执行 " + type);
            check(delayed.find(root, 5999) == null, "延迟边界");
            if (type == Rule.TYPE_TEXT) {
                b.text = "dismiss 1";
            }
            b.x = 200;
            SplashScanner.Target due = delayed.find(root, 6000);
            check(due != null && due.x == 232 && root.reads == 1, "到期重新查询，不重复遍历");
            b.x = 0;
        }
        String pkg = Rule.SPECIAL_PKG;
        root.pkg = b.pkg = pkg;
        b.text = "";
        b.id = pkg + ":id/tianmu_suspend_iv_close";
        SplashSession s = new SplashSession(pkg, 1000, true);
        SplashScanner sc = scanner(s);
        SplashScanner.Target t = sc.find(root, 3000);
        b.y += 80;
        check(sc.verify(root, t) == null, "移动后绝不派发旧坐标");
        check(sc.recheck(root, 3200, t) == SplashScanner.Presence.MOVED, "移动不等于按钮消失");
        b.y = 0;
        b.w = 900;
        check(sc.recheck(root, 3400, t) == SplashScanner.Presence.UNKNOWN, "ID 仍在但尺寸不安全");
        b.w = 64;
        s.dispatched(3500, false);
        s.cancelButton(t);
        check(!s.pending() && !s.busy() && s.confirmedAt == 0, "取消不记账且不阻塞新广告");
        check(scanner(s).find(root, 14000) == null, "刷新扫描器保留失败记录");
        b.id = pkg + ":id/ad_close";
        SplashScanner.Target other = scanner(s).find(root, 16000);
        check(other != null, "失败不阻塞其他广告");
        s.cancelButton(other);
        check(s.suppressed(t) && s.suppressed(other), "不同失败记录不覆盖");
        b.id = t.id;
        b.y = 200;
        check(scanner(s).find(root, 18000) == null, "同一失败 ID 换位置仍不重试");
        check(scanner(new SplashSession(pkg, 19000, true)).find(root, 19100) != null,
                "新开屏重新允许相同按钮");

        root.pkg = b.pkg = APP;
        b.id = null;
        b.text = "跳过引导";
        Rule guide = new Rule(APP, Rule.TYPE_TEXT, "跳过引导", 5000, false);
        SplashScanner quick = new SplashScanner(new SplashSession(APP, 1000, false),
                Arrays.asList(guide), 1000, 2000);
        check(quick.find(root, 1100) == null && quick.find(root, 5999) == null, "快速路径尊重延迟");
        check(quick.find(root, 6000) != null, "快速路径到期命中");
        b.text = "dismiss";
        Rule dismiss = new Rule(APP, Rule.TYPE_TEXT, "dismiss", 5000, false);
        Rule point = new Rule(APP, Rule.TYPE_IMG_AD_XY, "906,67", 900, false);
        SplashScanner gone = new SplashScanner(new SplashSession(APP, 1000, false),
                Arrays.asList(dismiss, point), 1000, 2000);
        check(gone.find(root, 3100) == null, "有待执行规则时不走图片坐标");
        root.children.clear();
        check(gone.find(root, 6000) == null, "到期控件消失不点击");
        root.children.add(b);
        b.text = "Skip 3";
        SplashScanner normal = scanner(new SplashSession(APP, 1000, false));
        SplashScanner.Target skip = normal.find(root, 1200);
        b.text = "Skip 2";
        check(normal.recheck(root, 1400, skip) == SplashScanner.Presence.PRESENT, "倒计时仍存在");
        b.y += 80;
        check(normal.recheck(root, 1600, skip) == SplashScanner.Presence.MOVED, "无 ID 位移不记账");
        root.children.clear();
        check(normal.recheck(root, 1800, skip) == SplashScanner.Presence.ABSENT, "确认状态不串轮次");
    }

    private static void sharedSelectors() {
        for (String id : new String[]{APP + ":id/dismiss_button", null}) {
            SplashScanner sc = new SplashScanner(new SplashSession(APP, 1000, false), Arrays.asList(
                    new Rule(APP, Rule.TYPE_TEXT, "dismiss 8", 8000, false),
                    new Rule(APP, Rule.TYPE_TEXT, "dismiss 3", 3000, false)), 1000, 2000, () -> 0L);
            AccessibilityNodeInfo root = new AccessibilityNodeInfo();
            AccessibilityNodeInfo late = new AccessibilityNodeInfo();
            AccessibilityNodeInfo early = new AccessibilityNodeInfo();
            late.id = early.id = id;
            late.w = late.h = early.w = early.h = 60;
            late.text = "dismiss 8";
            early.text = "dismiss 3";
            root.children.add(late);
            root.children.add(early);
            check(sc.find(root, 3100) == null && sc.find(root, 3999) == null, "共享条件不能提前执行 " + id);
            early.x = 500;
            SplashScanner.Target first = sc.find(root, 4000);
            check(first != null && first.x == 530 && root.reads == 2, "共享条件按最早延迟重新查询 " + id);
            root.children.remove(early);
            check(sc.find(root, 8999) == null && sc.find(root, 9000) != null && root.reads == 2,
                    "共享条件的后续延迟保留 " + id);
        }

        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        AccessibilityNodeInfo b = new AccessibilityNodeInfo();
        b.w = b.h = 60;
        b.text = "跳过引导";
        root.children.add(b);
        SplashScanner quick = new SplashScanner(new SplashSession(APP, 1000, false), Arrays.asList(
                new Rule(APP, Rule.TYPE_TEXT, "跳过引导", 5000, false),
                new Rule(APP, Rule.TYPE_XY, "10,10", 100, false)), 1000, 2000, () -> 0L);
        check(quick.find(root, 1500) == null, "延迟文字优先于手工坐标");
        root.children.clear();
        check(quick.find(root, 2000) == null, "文字暂时消失，延迟期间不能改点坐标");
        check(quick.find(root, 6000).coordinate && quick.queries() == 3,
                "到期查过的常用文字不再重复查询");

        b.text = "";
        b.id = APP + ":id/dismiss";
        root.children.add(b);
        long[] clock = {0};
        SplashScanner slow = new SplashScanner(new SplashSession(APP, 1000, false),
                Arrays.asList(new Rule(APP, Rule.TYPE_ID, "dismiss", 3000, false)),
                1000, 2000, () -> clock[0]);
        root.reads = 0;
        check(slow.find(root, 3200) == null && root.reads == 1, "采样发现延迟 ID");
        root.onQuery = () -> clock[0] += SplashScanner.SCAN_NS;
        for (int i = 0; i < 3; i++) {
            check(slow.find(root, 4000 + 500 * i) == null && slow.queries() == 1 && slow.incomplete(),
                    "慢查询时每轮只查一个条件 " + i);
        }
        b.x = 200;
        SplashScanner.Target due = slow.find(root, 5500);
        check(due != null && due.x == 230 && slow.queries() == 1 && root.reads == 1,
                "常用关键词每轮用尽预算也要轮到到期 ID");
    }

    private static void changedIdentity() {
        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        AccessibilityNodeInfo button = new AccessibilityNodeInfo();
        button.w = button.h = 60;
        button.text = "Skip 3";
        root.children.add(button);
        SplashScanner sc = scanner(new SplashSession(APP, 1000, false));
        SplashScanner.Target text = sc.find(root, 1100);
        button.id = APP + ":id/count_down";
        check(sc.verify(root, text) == null && sc.recheck(root, 1400, text) == SplashScanner.Presence.UNKNOWN,
                "突然新增 ID 的按钮不能继承点击");
        SplashScanner.Target original = sc.find(root, 1700);
        button.id = APP + ":id/new_button";
        button.text = "Skip 2";
        button.w = 900;
        check(sc.recheck(root, 2000, original) == SplashScanner.Presence.UNKNOWN, "新 ID 尺寸不安全仍有跳过文字");
        button.w = 60;
        button.y = 100;
        check(sc.recheck(root, 2200, original) == SplashScanner.Presence.MOVED, "改 ID 又移动不能算消失");
        AccessibilityNodeInfo exact = new AccessibilityNodeInfo();
        exact.w = exact.h = 60;
        exact.text = "Skip 1";
        root.children.add(exact);
        check(sc.recheck(root, 2400, text) == SplashScanner.Presence.PRESENT, "前一候选变化不遮挡后面的原按钮");
        root.children.clear();
        check(sc.recheck(root, 2600, original) == SplashScanner.Presence.ABSENT, "复检状态不跨轮次");
    }

    private static void coordinateBudget() {
        for (int step : new int[]{0, 1, 3, 4}) {
            AccessibilityNodeInfo root = new AccessibilityNodeInfo();
            long[] clock = {0};
            SplashScanner sc = new SplashScanner(new SplashSession(APP, 1000, false),
                    RULES, 1000, 2000, () -> clock[0]);
            SplashScanner.Target image = sc.find(root, 3100);
            int[] calls = {0};
            if (step == 0) clock[0] = SplashScanner.SCAN_NS;
            root.onQuery = () -> {
                if (++calls[0] == step) clock[0] += SplashScanner.SCAN_NS;
            };
            check(sc.safeCoordinate(root, image) == (step > 3) && calls[0] == Math.min(step, 3)
                    && sc.incomplete() == (step <= 3), "派发前复查超时不追加查询、不点坐标 " + step);
        }
    }

    private static void budget() {
        SplashSession s = new SplashSession(APP, 1000, false);
        check(s.beginScan(1000) && !s.beginScan(1119) && s.beginScan(1120), "开屏首段节流");
        s.endScan(1700);
        check(!s.beginScan(1819) && s.beginScan(1820), "慢查询后不立即补扫");
        check(s.beginScan(4100) && !s.beginScan(4300), "后段事件降频");
        s.dispatched(4100, false);
        s.completed(true);
        check(s.beginScan(4300), "确认不受后段降频影响");
        s = new SplashSession(Rule.SPECIAL_PKG, 1000, true);
        check(s.nextPollDelay(61000) == -1 && s.beginScan(61000)
                && !s.beginScan(61799) && s.beginScan(61800), "长驻只响应限频事件");
        s.dispatched(61800, false);
        check(s.nextPollDelay(62000) == 300, "长驻确认继续调度");
        check(s.confirmationExpired(64800) && s.nextPollDelay(64800) == -1,
                "确认超时不无限唤醒或补记");

        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        AccessibilityNodeInfo b = new AccessibilityNodeInfo();
        b.w = b.h = 60;
        b.text = "Skip 3";
        root.children.add(b);
        long[] clock = {0};
        SplashScanner sc = new SplashScanner(new SplashSession(APP, 1000, false),
                RULES, 1000, 2000, () -> clock[0] += 70000000L);
        check(sc.find(root, 3100) == null && sc.incomplete() && sc.queries() == 1
                && root.reads == 0, "预算不足不点坐标，也不消耗兜底");
        check(sc.find(root, 3500) != null && sc.queries() == 1, "下一轮从英文关键词继续");
        root.children.clear();
        SplashSession next = new SplashSession(APP, 1000, false);
        sc = new SplashScanner(next, RULES, 1000, 2000, () -> 150000000L);
        check(sc.find(root, 3100, 0) == null && sc.queries() == 0 && sc.incomplete(),
                "窗口和焦点耗尽预算时不追加 IPC");
        check(sc.find(root, 3500).coordinate, "预算恢复后仍可完整采样");
    }

    public static void main(String[] args) {
        isolation();
        changedIdentity();
        coordinateBudget();
        sharedSelectors();
        budget();
        regression117();
        campusCountdown();
        campus();
        SplashSession session = new SplashSession(APP, 1000, false);
        AccessibilityNodeInfo root = new AccessibilityNodeInfo();
        check(scanner(session).find(root, 1900) == null, "没有采样，不点图片");
        SplashScanner.Target image = scanner(session).find(root, 3100);
        check(image.coordinate && image.x == 906 && image.y == 134, "白名单全屏图片");
        session.dispatched(3100, true);
        for (int i = 0; i < 90; i++) {
            root.children.add(new AccessibilityNodeInfo());
        }
        check(scanner(session).find(root, 3800) == null && root.reads == 0, "首页不重复点击");
        session = new SplashSession(APP, 1000, false);
        check(scanner(session).find(root, 3100) == null, "复杂页面不点图片");
        for (int i = 0; i < 70; i++) {
            root.children.add(new AccessibilityNodeInfo());
        }
        session = new SplashSession(APP, 1000, false);
        root.reads = 0;
        check(scanner(session).find(root, 3100) == null && root.reads == 119, "含根最多 120 节点");
        root.children.clear();
        root.h = 1200;
        session = new SplashSession(APP, 1000, false);
        check(scanner(session).find(root, 3100) == null, "非全屏不点");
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
        SplashScanner.Target text = scanner(session).find(root, 1500);
        check(!text.coordinate && text.y == 1790 && root.reads == 0, "底部快速路径");
        check(!scanner(session).safeCoordinate(root, image), "派发前新出现跳过文字");
        button.y = 180;
        check(scanner(session).verify(root, text) == null, "按钮移动后放弃旧位置");
        button.focused = true;
        check(SplashScanner.inputFocused(root), "聚焦输入框");
        button.focused = false;
        button.text = "";
        button.id = APP + ":id/btn_skip";
        SplashScanner.Target icon = scanner(session).find(root, 3100);
        check(!icon.coordinate && root.reads == 1, "兜底命中仅 ID 节点");
        check(scanner(session).verify(root, icon) != null, "完整 ID 可验证");
        check(scanner(session).recheck(root, 3300, icon) == SplashScanner.Presence.PRESENT && root.reads == 1, "图标仍在，无二次遍历");
        root.children.clear();
        check(scanner(session).recheck(root, 3600, icon) == SplashScanner.Presence.ABSENT, "图标消失");
        session = new SplashSession(APP, 1000, false);
        check(session.nextPollDelay(1000) == 130, "首轮不重复调度");
        check(session.nextPollDelay(1523) == 127, "跳过逾期轮次");
        check(session.nextPollDelay(12001) == -1, "普通轮询结束");
        check(!session.expired(13000) && session.expired(13001), "保留事件补扫窗口");
        SplashSession special = new SplashSession(BlockEngine.SPECIAL_PKG, 1000, true);
        check(special.nextPollDelay(23000) == 1500 && special.nextPollDelay(61000) == -1,
                "专属轮询上限");
        root.reads = 0;
        for (int i = 0; i < 50; i++) {
            root.children.add(new AccessibilityNodeInfo());
        }
        long[] clock = {0};
        SplashScanner slow = new SplashScanner(session, RULES, 1000, 2000, () -> clock[0] += 10000000L);
        check(slow.find(root, 3100) == null && slow.incomplete(), "超时页面不触发坐标");
        check(root.reads == 5 && slow.visitedNodes() == 6, "超时停止 IPC");
        root.children.clear();
        button.text = "Skip 3";
        root.children.add(button);
        check(slow.find(root, 3300) != null && slow.visitedNodes() == 0 && !slow.incomplete(),
                "超时后快速查询仍有效");
        root.children.clear();
        check(slow.find(root, 3600) == null && root.reads == 5, "超时后不重复遍历");
        System.out.println("ScannerTest passed: " + checks);
    }
}
