package com.qingping.clean;

import java.util.Locale;
import java.util.Random;

/**
 * 针对 BlockEngine 跳转判定升级的纯 Java 单元测试
 */
public class BlockEngineTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void assertEquals(String caseName, Object expected, Object actual) {
        if ((expected == null && actual == null) || (expected != null && expected.equals(actual))) {
            System.out.println("  [PASS] " + caseName + " => " + actual);
            passed++;
        } else {
            System.err.println("  [FAIL] " + caseName + " expected: " + expected + ", actual: " + actual);
            failed++;
        }
    }

    private static JumpState resetState() {
        return new JumpState();
    }

    private static void sensitiveWindows() {
        String campus = BlockEngine.SPECIAL_PKG;
        String wallet = "com.eg.android.AlipayGphone";
        for (String pkg : new String[]{null, "", " ", "android.", "com..test", ".bad", "bad ",
                "com.аndroid", "com.miui.securitycore\u200d", "com.foo\n", "x".repeat(256)}) {
            assertEquals("不可信包名不能自动操作", true, BlockEngine.isExcluded(pkg)
                    && !BlockEngine.canAct(pkg, pkg, "Main") && !CampusGuard.repeatWindow(pkg, "Main")
                    && !BlockEngine.onWindowSwitch(campus, pkg, 1, 5000, true, true, true, true, true).block
                    && !BlockEngine.onWindowSwitch(pkg, wallet, 1, 5000, true, true, true, true, true).block);
        }
        for (String cls : new String[]{null, "", "   ", "Android.Widget.FrameLayout", "LoginActivity.",
                "fake..Main", ".Main", "LоginActivity", "Main\u200d", "x".repeat(1025)}) {
            assertEquals("二跳窗口拒绝缺失、系统或畸形类名", false, CampusGuard.repeatWindow(wallet, cls));
        }
        for (String pkg : new String[]{"Com.MIUI.SecurityCore", "COM.ANDROID.PERMISSIONCONTROLLER",
                "COM.XIAOMI.ACCOUNT", "Com.Google.Android.Gms", "com.vendor.PermissionManager"}) {
            assertEquals("授权组件大小写 " + pkg, true, BlockEngine.isAuthPrompt(pkg, null)
                    && BlockEngine.isExcluded(pkg) && BlockEngine.suppressReturnScan(pkg, true, false)
                    && !BlockEngine.onWindowSwitch(campus, pkg, 10, 100, true, true, true, true, true).block);
        }
        for (String cls : new String[]{"android.app.AlertDialog", "android.app.ChooserActivity",
                "ACCOUNT_PICKER", "biometricprompt", "GrantPermissionsActivity", "permissionDialog",
                "credentialManager", "systemDialog", "XSpaceResolveActivity"}) {
            assertEquals("系统弹窗 " + cls, true, BlockEngine.isAuthPrompt(wallet, cls)
                    && !BlockEngine.canAct(wallet, wallet, cls) && !CampusGuard.repeatWindow(wallet, cls));
        }
        assertEquals("授权类名独立于包名", true, BlockEngine.isAuthPrompt(null, "GrantPermissionsActivity"));
        assertEquals("大小写支付回跳", true, BlockEngine.suppressReturnScan(wallet.toUpperCase(Locale.ROOT), true, false)
                && BlockEngine.suppressReturnScan("COM.TENCENT.MM", true, false)
                && BlockEngine.isNoSplashPkg("COM.TENCENT.MM")
                && !BlockEngine.onWindowSwitch("com.shop", "COM.TENCENT.MM", 1, 100, true, true, true, false).block);
        assertEquals("授权包伪装桌面不能重开", true,
                BlockEngine.suppressReturnScan("com.google.android.gms.launcher", true, false));
        assertEquals("支付宝普通活动与作者页保留", true, CampusGuard.repeatWindow(wallet, wallet + ".AdDetail")
                && BlockEngine.canAct(wallet, wallet, "org.author.ReaderActivity"));
        assertEquals("二跳目标不能借用支付宝或商业包名", false, CampusGuard.repeatWindow(wallet + ".other", "AdDetail")
                || CampusGuard.repeatWindow("xcom.taobao.taobao", "AdDetail"));
        for (String cls : new String[]{"payActivity", "foo.pay.Entry", "org.payment.Entry",
                "app.LOG_IN", "verify", "verification", "WalletCheckPwd", "WXEntryActivity",
                "OrderHandlerUI", "walletiap", "MspContainerActivity", "AuthorizationActivity",
                "OAuth", "Sign_In", "AccountPicker", "loginActivity", "FlyBirdWindowActivity"}) {
            assertEquals("敏感类名 " + cls, true, BlockEngine.isPaymentOrAuthWindow(wallet, cls)
                    && !BlockEngine.canAct(wallet, wallet, cls) && !CampusGuard.repeatWindow(wallet, cls));
        }
        String relay = "com.miui.app.deeplink.DeepLinkActivity";
        String system = "com.miui.systemAdSolution";
        for (String extra : new String[]{".", ".other", "x", " ", "\u200d"}) {
            assertEquals("中转精确匹配 " + extra, false, CampusGuard.systemRelay(system + extra, relay)
                    || CampusGuard.systemRelay(system, extra + relay) || CampusGuard.systemRelay(system, relay + extra)
                    || CampusGuard.source(CampusGuard.HOME + extra) || CampusGuard.source(extra + CampusGuard.SPLASH));
        }
        for (String pkg : new String[]{"com.fakeappmarket", "org.example.downloaderTest",
                "com.fastapp.pay", "com.example.myappstore", "com.taobao.taobao.fake"}) {
            assertEquals("非商业目标 " + pkg, false, BlockEngine.isSplashAdTarget(pkg));
        }
        for (String pkg : new String[]{campus + ".fake", campus.toUpperCase(Locale.ROOT), "x" + campus}) {
            assertEquals("近似校园来源不增强 " + pkg, false, BlockEngine.onWindowSwitch(
                    pkg, "com.example.other", 1, 100, true, false, true, true, true).block);
        }
    }

    private static void campusTimes() {
        String campus = BlockEngine.SPECIAL_PKG;
        String target = "com.taobao.taobao";
        for (long bad : new long[]{Long.MIN_VALUE, -1, Long.MAX_VALUE}) {
            assertEquals("非法时间差不进入强拦截 " + bad, false, BlockEngine.onWindowSwitch(
                    campus, target, bad, 5000, true, true, true, true, true).block);
            assertEquals("异常回跳间隔 " + bad, false, BlockEngine.isCallerReturn(campus, target, target, bad));
            if (bad < 0) assertEquals("负时刻 " + bad, false, BlockEngine.onWindowSwitch(
                    campus, target, 0, bad, true, true, true, true, true).block);
        }
        assertEquals("极大单调时刻不溢出", true, BlockEngine.onWindowSwitch(campus, target, 1,
                Long.MAX_VALUE, true, false, false, true, true).block);
        CampusGuard guard = new CampusGuard();
        guard.enter(100);
        guard.adInteraction(200);
        guard.adInteraction(99);
        assertEquals("回退不能覆盖或借用广告证据", true, !guard.watching(199, true)
                && !guard.recordMotion(199) && guard.afterAd(8200) && !guard.afterAd(8201));
        guard.enter(Long.MAX_VALUE - 12001);
        assertEquals("微动窗口精确边界", true, guard.recordMotion(Long.MAX_VALUE - 4000)
                && guard.afterMotion(Long.MAX_VALUE, true) && !guard.recordMotion(Long.MIN_VALUE)
                && !guard.afterMotion(Long.MIN_VALUE, true) && !guard.watching(Long.MAX_VALUE, false));
        guard.clear();
        guard.adInteraction(Long.MIN_VALUE);
        assertEquals("负时间不建立证据", false, guard.watching(0, true));
        for (double magnitude : new double[]{Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY,
                -Double.MIN_VALUE, -9.81, -Double.MAX_VALUE}) {
            assertEquals("异常传感器值 " + magnitude, false, CampusGuard.lightMotion(false, magnitude)
                    || CampusGuard.lightMotion(true, magnitude));
        }
        assertEquals("正常传感器边界", true, CampusGuard.lightMotion(true, .55)
                && !CampusGuard.lightMotion(true, Math.nextDown(.55)) && CampusGuard.lightMotion(false, 0));
    }

    private static void guardFuzz() {
        Random random = new Random(0x7b10cL);
        String[] sensitive = {"WXCustomSchemeEntry", "WalletBrandUI", "signIn", "GrantCredentials",
                "WXBizEntry", "BiometricPrompt", "LoginActivity", "password", "PermissionDialog", "WalletIap"};
        String target = "com.taobao.taobao";
        int safe = 0;
        for (int i = 0; i < 512; i++) {
            char[] letters = sensitive[random.nextInt(sensitive.length)].toCharArray();
            for (int j = 0; j < letters.length; j++) {
                letters[j] = random.nextBoolean() ? Character.toUpperCase(letters[j]) : Character.toLowerCase(letters[j]);
            }
            String cls = "org.example." + new String(letters) + "$Inner";
            long now = random.nextLong();
            long gap = random.nextLong();
            boolean blocked = BlockEngine.onWindowSwitch(BlockEngine.SPECIAL_PKG, target, gap, now,
                    true, true, true, true, true).block;
            if (!BlockEngine.canAct(target, target, cls) && !CampusGuard.repeatWindow(target, cls)
                    && blocked == (now >= 0 && gap >= 0 && gap <= now)) safe++;
        }
        assertEquals("随机大小写敏感类名与时间组合", 512, safe);
    }

    public static void main(String[] args) {
        System.out.println("=== BlockEngine Unit Tests ===");
        sensitiveWindows();
        campusTimes();
        guardFuzz();
        long now = 1000000L;
        java.util.Locale original = java.util.Locale.getDefault();
        try {
            java.util.Locale.setDefault(java.util.Locale.forLanguageTag("tr-TR"));
            assertEquals("土耳其语环境仍豁免系统界面", true, BlockEngine.isExcluded("com.example.SystemUI"));
            assertEquals("系统安装器不作为市场目标", false,
                    BlockEngine.isAlwaysJumpTarget("com.example.PackageInstaller.market"));
        } finally {
            java.util.Locale.setDefault(original);
        }

        // 用例 1: 百度网盘开屏期 gap=2925 手持微动跳淘宝 -> 拦截
        JumpState state = resetState();
        BlockEngine.Decision d1 = BlockEngine.onWindowSwitch(
                "com.baidu.netdisk", "com.taobao.taobao", 2925, now,
                true, false, true, false, true, false, state
        );
        assertEquals("用例1: 百度网盘开屏期(gap=2925)跳淘宝拦截", true, d1.block);
        assertEquals("用例1原因", "开屏期广告跳转", d1.reason);

        // 用例 2: 运动世界校园开屏期 gap=4311 专属增强 -> 拦截
        state = resetState();
        BlockEngine.Decision d2 = BlockEngine.onWindowSwitch(
                "com.zjwh.android_wh_physicalfitness", "com.taobao.taobao", 4311, now,
                true, false, true, true, true, false, state
        );
        assertEquals("用例2: 运动世界校园专属开屏期(gap=4311)拦截", true, d2.block);
        assertEquals("用例2原因", "专属严格拦截", d2.reason);

        // 用例 3: 跳过热区误触拦截（刚自动点击跳过按钮 200ms 内跳淘宝） -> 拦截
        state = resetState();
        state.recordAutoClick("com.baidu.netdisk", now - 200, 1, "skip");
        BlockEngine.Decision d3 = BlockEngine.onWindowSwitch(
                "com.baidu.netdisk", "com.taobao.taobao", 500, now,
                true, false, true, false, true, false, state
        );
        assertEquals("用例3: 自动点击跳过后误触热区跳转拦截", true, d3.block);
        assertEquals("用例3原因", "跳过误触热区", d3.reason);

        // 用例 4: 防误伤 1 - 开屏期全面屏横滑切 B 站 (非广告目标) -> 放行
        state = resetState();
        BlockEngine.Decision d4 = BlockEngine.onWindowSwitch(
                "com.youdao.dict", "tv.danmaku.bili", 1500, now,
                true, false, true, false, true, false, state
        );
        assertEquals("用例4: 开屏期切非广告应用放行", false, d4.block);
        assertEquals("用例4原因", "开屏期非广告目标", d4.reason);

        // 用例 5: 防误伤 2 - 淘宝/拼多多/美团跳转微信支付（即使处于摇一摇窗口+无点击+开屏期） -> 放行
        state = resetState();
        state.recordShake("com.taobao.taobao", now - 500);
        BlockEngine.Decision d5 = BlockEngine.onWindowSwitch(
                "com.taobao.taobao", "com.tencent.mm", 2100, now,
                true, true, true, false, true, false, state
        );
        assertEquals("用例5: 淘宝拉起微信支付窗口绝不拦截", false, d5.block);
        assertEquals("用例5原因", "支付或社交应用", d5.reason);

        // 用例 6: 防误伤 3 - 微信支付完成自动跳回淘宝（即使处于摇一摇窗口+指纹无点击+7s内） -> 放行
        state = resetState();
        state.recordShake("com.tencent.mm", now - 500);
        BlockEngine.Decision d6 = BlockEngine.onWindowSwitch(
                "com.tencent.mm", "com.taobao.taobao", 3200, now,
                true, false, true, false, true, false, state
        );
        assertEquals("用例6: 微信支付完成返回淘宝绝不拦截", false, d6.block);
        assertEquals("用例6原因", "支付或社交应用", d6.reason);

        // 用例 6b: 第三方银行 App 支付完成返回原购物应用 (isCallerReturn=true) -> 放行
        state = resetState();
        BlockEngine.Decision d6b = BlockEngine.onWindowSwitch(
                "com.icbc", "com.taobao.taobao", 2500, now,
                true, false, true, false, true, true, state
        );
        assertEquals("用例6b: 银行App支付完成返回原应用放行", false, d6b.block);
        assertEquals("用例6b原因", "返回原应用", d6b.reason);

        // 用例 6c: 专属增强应用(运动世界校园)开屏广告跳支付宝活动页(非支付回跳) -> 仍拦截
        state = resetState();
        BlockEngine.Decision d6c = BlockEngine.onWindowSwitch(
                "com.zjwh.android_wh_physicalfitness", "com.eg.android.AlipayGphone", 2800, now,
                true, false, true, true, true, false, state
        );
        assertEquals("用例6c: 运动世界校园开屏广告跳支付宝活动页仍拦截", true, d6c.block);
        assertEquals("用例6c原因", "专属严格拦截", d6c.reason);

        // 用例 7: 防误伤 4 - 谷歌服务弹窗（GMS / Play 商店 / 谷歌搜索）弹出与返回 -> 放行
        state = resetState();
        state.recordShake("com.openai.chatgpt", now - 500);
        BlockEngine.Decision d7a = BlockEngine.onWindowSwitch(
                "com.openai.chatgpt", "com.google.android.gms", 500, now,
                true, true, true, true, true, false, state
        );
        BlockEngine.Decision d7b = BlockEngine.onWindowSwitch(
                "com.google.android.gms", "com.openai.chatgpt", 800, now,
                true, true, true, true, true, false, state
        );
        BlockEngine.Decision d7c = BlockEngine.onWindowSwitch(
                "com.openai.chatgpt", "com.android.vending", 400, now,
                true, false, true, false, true, false, state
        );
        BlockEngine.Decision d7d = BlockEngine.onWindowSwitch(
                "com.google.android.googlequicksearchbox", "com.android.chrome", 600, now,
                true, false, true, false, true, false, state
        );
        assertEquals("用例7a: 应用弹出 Google Play 服务窗口放行", false, d7a.block);
        assertEquals("用例7b: Google Play 服务返回原应用放行", false, d7b.block);
        assertEquals("用例7c: Google Play 商店内购/校验窗口放行", false, d7c.block);
        assertEquals("用例7d: 谷歌搜索打开浏览器放行", false, d7d.block);

        // 用例 8: 防误伤 5 - 摇一摇窗口下切非广告应用（如从知乎横滑切 B 站） -> 放行
        state = resetState();
        state.recordShake("com.zhihu.android", now - 500);
        BlockEngine.Decision d8 = BlockEngine.onWindowSwitch(
                "com.zhihu.android", "tv.danmaku.bili", 2000, now,
                true, false, true, false, false, false, state
        );
        assertEquals("用例8: 摇一摇窗口下切非广告应用放行", false, d8.block);

        // 用例 9: 权限与谷歌授权弹窗识别
        boolean auth1 = BlockEngine.isAuthPrompt("com.android.permissioncontroller", "GrantPermissionsActivity");
        boolean auth2 = BlockEngine.isAuthPrompt("com.google.android.gms", "SignInHubActivity");
        boolean auth3 = BlockEngine.isAuthPrompt("com.baidu.netdisk", "MainActivity");
        assertEquals("用例9a: 系统权限弹窗识别", true, auth1);
        assertEquals("用例9b: 谷歌服务授权弹窗识别", true, auth2);
        assertEquals("用例9c: 普通应用界面不识别为授权弹窗", false, auth3);
        String chooser = "com.miui.securitycore";
        assertEquals("小米分身选择器作为系统窗口保护", true, BlockEngine.isAuthPrompt(
                chooser, "com.miui.xspace.ui.activity.XSpaceResolveActivity"));
        assertEquals("小米分身选择器的普通根控件同样保护", false,
                BlockEngine.canAct(chooser, chooser, "android.widget.FrameLayout"));
        assertEquals("校园增强不能返回小米分身选择器", false, BlockEngine.onWindowSwitch(
                BlockEngine.SPECIAL_PKG, chooser, 127, now, true, true, true, true, true).block);
        assertEquals("系统深链层不接收返回", true, BlockEngine.isExcluded("com.miui.systemAdSolution"));

        // 用例 10: 包级隔离 - 用户点击、自动点击、摇一摇、冷却与放弃状态不跨包污染
        state = resetState();
        state.recordUserClick("com.app.a", now);
        assertEquals("用例10a: A的用户点击不豁免B->C", true,
                BlockEngine.onWindowSwitch("com.app.b", "com.taobao.taobao", 500, now + 200,
                        true, false, true, false, true, false, state).block);
        assertEquals("用例10b: A的用户点击在1299ms内有效", false,
                BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 500, now + 1299,
                        true, false, true, false, true, false, state).block);
        assertEquals("用例10c: A的用户点击在1300ms过期", true,
                BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 500, now + 1300,
                        true, false, true, false, true, false, state).block);

        state = resetState();
        state.recordAutoClick("com.app.a", now, 1, "skip");
        assertEquals("用例10d: A的自动点击不触发B->C热区", false,
                BlockEngine.onWindowSwitch("com.app.b", "tv.danmaku.bili", 500, now + 200,
                        true, false, false, false, true, false, state).block);
        assertEquals("用例10e: A的回声过滤在399ms内生效", true, state.consumeEcho("com.app.a", now + 399, 1, "skip"));
        assertEquals("用例10f: B的点击不被A的自动点击过滤", true, state.recordUserClick("com.app.b", now + 200));
        state.recordAutoClick("com.app.a", now, 1, "skip");
        assertEquals("用例10g: A的回声过滤在400ms解除", false, state.consumeEcho("com.app.a", now + 400, 1, "skip"));
        assertEquals("用例10h: A的自动点击热区在1499ms内生效", "跳过误触热区",
                BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 500, now + 1499,
                        true, false, false, false, true, false, state).reason);
        state = resetState();
        state.recordAutoClick("com.app.a", now, 1, "skip");
        assertEquals("用例10i: A的自动点击热区在1500ms失效", "开屏期广告跳转",
                BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 500, now + 1500,
                        true, false, false, false, true, false, state).reason);

        state = resetState();
        state.recordShake("com.app.a", now);
        assertEquals("用例10j: A的摇动不触发B->C", false,
                BlockEngine.onWindowSwitch("com.app.b", "com.taobao.taobao", 2000, now + 200,
                        true, false, true, false, false, false, state).block);
        assertEquals("用例10k: A的摇动在2499ms内生效", true,
                BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 2000, now + 2499,
                        true, false, true, false, false, false, state).block);
        assertEquals("用例10l: A的摇动在2500ms过期", false,
                BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 2000, now + 2500,
                        true, false, true, false, false, false, state).block);
        state.markJumpBlocked("com.app.a", now + 100);
        assertEquals("用例10m: markJumpBlocked消费A的摇动", false, state.hasActiveShake("com.app.a", now + 200));

        state = resetState();
        state.markBackAttempt("com.app.a", now);
        assertEquals("用例10n: A冷却不影响B->C", true,
                BlockEngine.onWindowSwitch("com.app.b", "com.taobao.taobao", 500, now + 100,
                        true, false, true, false, true, false, state).block);
        assertEquals("用例10o: A在1499ms处于冷却", "冷却中",
                BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 500, now + 1499,
                        true, false, true, false, true, false, state).reason);
        assertEquals("用例10p: A在1500ms冷却结束", true,
                BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 500, now + 1500,
                        true, false, true, false, true, false, state).block);
        assertEquals("用例10q: 时间回退不误判冷却", false, state.inCooldown("com.app.a", now - 1));

        state = resetState();
        state.markAbandoned("com.app.a", "com.taobao.taobao", now);
        BlockEngine.Decision abandoned = BlockEngine.onWindowSwitch("com.app.a", "com.taobao.taobao", 500, now + 2000,
                true, false, true, false, true, false, state);
        assertEquals("用例10r: 已放弃目标不再重拦", false, abandoned.block);
        assertEquals("用例10r原因", "已放弃拦截", abandoned.reason);
        assertEquals("用例10s: 同来源跳其他目标仍拦截", true,
                BlockEngine.onWindowSwitch("com.app.a", "com.jingdong.app.mall", 500, now + 2000,
                        true, false, true, false, true, false, state).block);
        assertEquals("用例10t: 不同来源跳同目标仍拦截", true,
                BlockEngine.onWindowSwitch("com.app.b", "com.taobao.taobao", 500, now + 2000,
                        true, false, true, false, true, false, state).block);

        System.out.println("\n测试结果: " + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }
}
