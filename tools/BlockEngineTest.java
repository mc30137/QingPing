package com.qingping.clean;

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

    private static void resetState() {
        BlockEngine.shakeUntilMs = 0;
        BlockEngine.lastUserClickMs = 0;
        BlockEngine.lastAutoClickMs = 0;
    }

    public static void main(String[] args) {
        System.out.println("=== BlockEngine Unit Tests ===");
        long now = 1000000L;

        // 用例 1: 百度网盘开屏期 gap=2925 手持微动跳淘宝 -> 拦截
        resetState();
        BlockEngine.Decision d1 = BlockEngine.onWindowSwitch(
                "com.baidu.netdisk", "com.taobao.taobao", 2925, now,
                true, false, true, false, true
        );
        assertEquals("用例1: 百度网盘开屏期(gap=2925)跳淘宝拦截", true, d1.block);
        assertEquals("用例1原因", "开屏期广告跳转", d1.reason);

        // 用例 2: 运动世界校园开屏期 gap=4311 专属增强 -> 拦截
        resetState();
        BlockEngine.Decision d2 = BlockEngine.onWindowSwitch(
                "com.yundong.another", "com.taobao.taobao", 4311, now,
                true, false, true, true, true
        );
        assertEquals("用例2: 运动世界校园专属开屏期(gap=4311)拦截", true, d2.block);
        assertEquals("用例2原因", "专属严格拦截", d2.reason);

        // 用例 3: 跳过热区误触拦截（刚自动点击跳过按钮 200ms 内跳淘宝） -> 拦截
        resetState();
        BlockEngine.lastAutoClickMs = now - 200;
        BlockEngine.Decision d3 = BlockEngine.onWindowSwitch(
                "com.baidu.netdisk", "com.taobao.taobao", 500, now,
                true, false, true, false, true
        );
        assertEquals("用例3: 自动点击跳过后误触热区跳转拦截", true, d3.block);
        assertEquals("用例3原因", "跳过误触热区", d3.reason);

        // 用例 4: 防误伤 1 - 开屏期全面屏横滑切 B 站 (非广告目标) -> 放行
        resetState();
        BlockEngine.Decision d4 = BlockEngine.onWindowSwitch(
                "com.tencent.mm", "tv.danmaku.bili", 1500, now,
                true, false, true, false, true
        );
        assertEquals("用例4: 开屏期切非广告应用放行", false, d4.block);
        assertEquals("用例4原因", "开屏期非广告目标", d4.reason);

        // 用例 5: 防误伤 2 - 日常非开屏期用户在微信内跳淘宝 (无点击, 正常意图) -> 放行
        resetState();
        BlockEngine.Decision d5 = BlockEngine.onWindowSwitch(
                "com.tencent.mm", "com.taobao.taobao", 1500, now,
                true, false, true, false, false
        );
        assertEquals("用例5: 日常非开屏期跳淘宝不拦截", false, d5.block);
        assertEquals("用例5原因", "切换过慢", d5.reason);

        // 用例 6: 开屏期用户主动点击微信登录 (recentUserClick) -> 放行
        resetState();
        BlockEngine.lastUserClickMs = now - 500;
        BlockEngine.Decision d6 = BlockEngine.onWindowSwitch(
                "com.example.app", "com.tencent.mm", 800, now,
                true, false, true, false, true
        );
        assertEquals("用例6: 开屏期用户主动点击放行", false, d6.block);
        assertEquals("用例6原因", "开屏期用户主动点击", d6.reason);

        // 用例 7: 权限弹窗判定
        boolean auth1 = BlockEngine.isAuthPrompt("com.android.permissioncontroller", "GrantPermissionsActivity");
        boolean auth2 = BlockEngine.isAuthPrompt("com.miui.securitycenter", null);
        boolean auth3 = BlockEngine.isAuthPrompt("com.baidu.netdisk", "MainActivity");
        assertEquals("用例7a: 系统权限弹窗识别", true, auth1);
        assertEquals("用例7b: MIUI安全中心授权弹窗识别", true, auth2);
        assertEquals("用例7c: 普通应用界面不识别为授权弹窗", false, auth3);

        System.out.println("\n测试结果: " + passed + " 通过, " + failed + " 失败");
        if (failed > 0) {
            System.exit(1);
        }
    }
}
