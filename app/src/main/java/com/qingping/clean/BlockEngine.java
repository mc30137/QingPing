package com.qingping.clean;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/**
 * 纯 Java 判定逻辑（不依赖 Android API），方便单独推演与测试。
 * 误触跳转的判据是「窗口在极短时间内跨包切换，且没有用户点击事件，且目标是广告落地页」。
 */
public final class BlockEngine {
    private BlockEngine() {
    }

    public static final long JUMP_WINDOW_MS = 1200;       // 判定为「瞬时跳转」的时间窗
    public static final long SPECIAL_JUMP_WINDOW_MS = 3500; // 专属增强应用：广告跳转常延迟 1–3 秒
    public static final long USER_CLICK_GRACE_MS = 900;   // 刚发生过点击 = 视为用户主动操作
    public static final long SHAKE_WINDOW_MS = 2500;      // 摇一摇后的加强窗口
    public static final long BLOCK_COOLDOWN_MS = 1500;    // 连续 BACK 之间的冷却

    /** 由前台服务的加速度传感器写入：摇动发生时刻 + 窗口时长 */
    public static volatile long shakeUntilMs = 0;
    /** 由无障碍服务的 TYPE_VIEW_CLICKED 写入 */
    public static volatile long lastUserClickMs = 0;
    private static volatile long lastJumpBlockMs = 0;

    /** 系统界面 / 桌面 / 输入法 / 本应用：这些窗口切换不参与跳转判定 */
    private static final Set<String> EXCLUDED = new HashSet<>(Arrays.asList(
            "android", "com.android.systemui", "com.qingping.clean",
            "com.android.launcher", "com.android.launcher3",
            "com.google.android.apps.nexuslauncher", "com.miui.home",
            "com.huawei.android.launcher", "com.oppo.launcher", "com.vivo.launcher",
            "com.bbk.launcher", "com.oneplus.launcher", "com.sec.android.app.launcher",
            "com.android.inputmethod.latin", "com.google.android.inputmethod.latin",
            "com.sohu.inputmethod.sogou", "com.baidu.input", "com.iflytek.inputmethod",
            "com.tencent.qqpinyin", "com.android.packageinstaller",
            "com.miui.securitycenter", "com.huawei.systemmanager",
            // 系统运行时权限授权对话框。它属于独立包，跨包切换时会被「专属严格拦截」
            // 误判成广告跳转而执行 GLOBAL_ACTION_BACK，直接关掉用户要手动勾选的
            // 「仅本次允许」弹窗。这里做第二层保险（第一层在 ClearScreenService 事件入口）。
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.miui.permcenter", "com.android.permissionsmodule",
            "com.samsung.android.permissioncontroller", "com.coloros.permcenter",
            "com.vivo.permissionmanager", "com.huawei.permissionmanager"
    ));

    /** 开屏广告最常见的落地目标：各家应用商店与浏览器 */
    private static final Set<String> JUMP_TARGETS = new HashSet<>(Arrays.asList(
            "com.android.vending", "com.tencent.android.qqdownloader",
            "com.xiaomi.market", "com.huawei.appmarket", "com.hihonor.appmarket",
            "com.oppo.market", "com.heytap.market", "com.vivo.appstore", "com.bbk.appstore",
            "com.sec.android.app.samsungapps", "com.meizu.mstore", "com.oneplus.market",
            "com.android.browser", "com.tencent.mtt", "com.baidu.browser",
            "com.UCMobile", "com.UCMobile.intl", "com.quark.browser", "com.uc.browser",
            "com.qihoo.browser", "com.sogou.browser", "org.mozilla.firefox",
            "com.android.chrome"
    ));

    public static boolean isExcluded(String pkg) {
        if (pkg == null || pkg.isEmpty() || EXCLUDED.contains(pkg)
                || "com.qingping.clean".equals(pkg)) {
            return true;
        }
        String p = pkg.toLowerCase();
        return p.contains("systemui") || p.startsWith("miui.") || p.contains("launcher");
    }

    /**
     * 系统权限授权 / 确认对话框。用户必须亲自做选择（例如「仅本次允许获取位置」），
     * 绝不能被自动返回或自动点击。放在纯 Java 类里便于单独编译推演。
     * 各 ROM 包名不同：AOSP 用 com.android.permissioncontroller，小米用
     * com.miui.permcenter / com.miui.securitycenter，其余厂商各有变体，
     * 因此按包名片段 + 明确类名一起判定。
     */
    public static boolean isAuthPrompt(String pkg, CharSequence className) {
        if (pkg == null) {
            return false;
        }
        if (pkg.equals("android") || pkg.contains("permissioncontroller")
                || pkg.contains("permcenter") || pkg.contains("permissionmanager")
                || pkg.contains("permissionsmodule")
                || pkg.equals("com.android.packageinstaller")
                || pkg.startsWith("com.miui.securitycenter")) {
            return true;
        }
        if (className != null) {
            String c = className.toString();
            if (c.contains("GrantPermissions") || c.contains("PermissionDialog")
                    || c.contains("RequestPermissions") || c.contains("AppOps")) {
                return true;
            }
        }
        return false;
    }

    public static boolean isJumpTarget(String pkg) {
        if (pkg == null) {
            return false;
        }
        if (JUMP_TARGETS.contains(pkg)) {
            return true;
        }
        String p = pkg.toLowerCase();
        return p.contains("appmarket") || p.contains("appstore")
                || p.endsWith(".market") || p.contains("downloader");
    }

    public static class Decision {
        public final boolean block;
        public final String reason;

        Decision(boolean block, String reason) {
            this.block = block;
            this.reason = reason;
        }
    }

    public static Decision onWindowSwitch(String from, String to, long gapMs, long now,
                                          boolean jumpEnabled, boolean strict,
                                          boolean shakeGuard, boolean special) {
        if (!jumpEnabled) {
            return new Decision(false, "已关闭");
        }
        if (from == null || to == null || from.equals(to)) {
            return new Decision(false, "同一应用");
        }
        if (isExcluded(from) || isExcluded(to)) {
            return new Decision(false, "系统窗口");
        }
        if (now - lastJumpBlockMs < BLOCK_COOLDOWN_MS) {
            return new Decision(false, "冷却中");
        }
        if (gapMs < 0 || gapMs > (special ? SPECIAL_JUMP_WINDOW_MS : JUMP_WINDOW_MS)) {
            return new Decision(false, "切换过慢");
        }
        if (special) {
            // 专属增强应用：互动广告（扭动 / 点击了解更多）会跳美团、京东等普通 App，
            // 既不在「应用商店 / 浏览器」名单里，又会先产生 TYPE_VIEW_CLICKED 被当成
            // 用户主动操作。限定白名单包名 + 使用窗口期后，直接按瞬时跨包切换拦下。
            return new Decision(true, "专属严格拦截");
        }
        if (now - lastUserClickMs < USER_CLICK_GRACE_MS) {
            return new Decision(false, "用户主动点击");
        }
        if (isJumpTarget(to)) {
            return new Decision(true, "广告落地页");
        }
        if (shakeGuard && now < shakeUntilMs) {
            return new Decision(true, "摇一摇窗口");
        }
        if (strict) {
            return new Decision(true, "严格模式");
        }
        return new Decision(false, "不匹配");
    }

    public static void markJumpBlocked() {
        lastJumpBlockMs = System.currentTimeMillis();
        shakeUntilMs = 0;   // 一次摇动只消费一次，避免连按返回
    }
}
