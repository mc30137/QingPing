package com.qingping.clean;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/**
 * 纯 Java 判定逻辑（不依赖 Android API），方便单独推演与测试。
 * 误触跳转的判据是「窗口在开屏期或极短时间内跨包切换，且没有用户点击事件，且目标是广告落地页」。
 */
public final class BlockEngine {
    static final String SPECIAL_PKG = "com.zjwh.android_wh_physicalfitness";

    private BlockEngine() {
    }

    public static final long JUMP_WINDOW_MS = 1200;         // 非开屏期瞬时跳转时间窗
    public static final long SPECIAL_JUMP_WINDOW_MS = 3500; // 专属增强应用兼容窗口
    public static final long SPLASH_JUMP_GUARD_MS = 7000;   // 开屏会话级跳转防护窗（覆盖 5s 广告+渲染延迟）
    public static final long POST_SKIP_GRACE_MS = 1500;     // 跳过广告后短暂保留防点偏热区跳转
    public static final long USER_CLICK_GRACE_MS = 1300;    // 用户主动点击宽限（兼容目标 App 冷启动）
    public static final long AUTO_CLICK_IGNORE_MS = 400;    // 清屏自身手势触发的 CLICK 事件过滤窗
    public static final long AUTO_CLICK_JUMP_MS = 1500;     // 清屏刚点跳过后立刻跨包 = 误触热区
    public static final long SHAKE_WINDOW_MS = 2500;        // 摇一摇后的加强窗口
    public static final long BLOCK_COOLDOWN_MS = 1500;      // 连续 BACK 之间的冷却

    /** 系统界面 / 桌面 / 输入法 / 谷歌服务 / 账号与权限组件 / 本应用：这些窗口切换绝不参与跳转拦截，也不做开屏扫描 */
    private static final Set<String> EXCLUDED = new HashSet<>(Arrays.asList(
            "android", "com.android.systemui", "com.qingping.clean",
            "com.android.launcher", "com.android.launcher3",
            "com.google.android.apps.nexuslauncher", "com.miui.home",
            "com.huawei.android.launcher", "com.oppo.launcher", "com.vivo.launcher",
            "com.bbk.launcher", "com.oneplus.launcher", "com.sec.android.app.launcher",
            "com.android.inputmethod.latin", "com.google.android.inputmethod.latin",
            "com.sohu.inputmethod.sogou", "com.baidu.input", "com.iflytek.inputmethod",
            "com.tencent.qqpinyin", "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.miui.securitycenter", "com.miui.securitycore", "com.miui.systemadsolution",
            "com.huawei.systemmanager",
            "com.android.permissioncontroller", "com.google.android.permissioncontroller",
            "com.miui.permcenter", "com.android.permissionsmodule",
            "com.samsung.android.permissioncontroller", "com.coloros.permcenter",
            "com.vivo.permissionmanager", "com.huawei.permissionmanager",
            // 谷歌移动服务（GMS / Play 服务 / Play 商店凭据与内购弹窗 / 谷歌搜索与语音助手 / WebView）
            "com.google.android.gms", "com.google.android.gsf", "com.google.android.gsf.login",
            "com.android.vending", "com.google.android.googlequicksearchbox",
            "com.google.android.webview", "com.android.webview",
            "com.google.android.ext.services", "com.google.android.ext.shared",
            "com.google.android.onetimeinitializer", "com.google.android.configupdater",
            "com.google.android.captiveportallogin", "com.android.captiveportallogin",
            "com.google.android.documentsui", "com.android.documentsui",
            "com.google.android.apps.authenticator2", "com.google.android.marvin.talkback",
            // 系统凭据管理、分享选择器、通话界面、健康连接与各厂商账号系统弹窗
            "com.android.credentialmanager", "com.android.intentresolver",
            "com.android.healthconnect.controller", "com.google.android.healthconnect.controller",
            "com.android.incallui", "com.android.server.telecom", "com.android.phone",
            "com.android.settings", "com.android.deskclock", "com.android.vpndialogs",
            "com.android.certinstaller", "com.android.wifi.dialog",
            "com.android.companiondevicemanager", "com.android.photopicker",
            "com.android.htmlviewer",
            "com.huawei.hwid", "com.huawei.hms",
            "com.xiaomi.account", "com.miui.cloudservice", "com.miui.guardprovider",
            "com.miui.screenshot", "com.miui.screenrecorder",
            "com.miui.tsmclient", "com.mipay.wallet"
    ));

    /**
     * 支付与社交授权核心应用：
     * 1) 普通/购物应用跳向它们（如淘宝跳微信支付、支付宝收银台、云闪付、QQ/微信登录）绝不拦截；
     * 2) 从它们跳回商户应用（如微信支付完成自动返回淘宝/美团）或聊天内点链接，绝不按广告跳转拦截。
     */
    private static final Set<String> PAYMENT_AND_SOCIAL_PKGS = new HashSet<>(Arrays.asList(
            "com.tencent.mm", "com.tencent.mobileqq",
            "com.eg.android.alipaygphone", "com.unionpay",
            "com.mipay.wallet", "com.miui.tsmclient",
            "com.huawei.wallet", "com.finshell.wallet",
            "com.heytap.wallet", "com.vivo.wallet",
            "cn.gov.pbc.dcep"
    ));

    /** 全时段强广告落地目标：国内各家应用商店、独立浏览器、各厂商快应用服务框架（不含 Google Play） */
    private static final Set<String> ALWAYS_JUMP_TARGETS = new HashSet<>(Arrays.asList(
            "com.tencent.android.qqdownloader",
            "com.xiaomi.market", "com.huawei.appmarket", "com.hihonor.appmarket",
            "com.oppo.market", "com.heytap.market", "com.vivo.appstore", "com.bbk.appstore",
            "com.sec.android.app.samsungapps", "com.meizu.mstore", "com.oneplus.market",
            "com.android.browser", "com.tencent.mtt", "com.baidu.browser",
            "com.UCMobile", "com.UCMobile.intl", "com.quark.browser", "com.uc.browser",
            "com.qihoo.browser", "com.sogou.browser", "org.mozilla.firefox",
            "com.android.chrome",
            // 各厂商快应用服务框架
            "com.miui.hybrid", "com.nearme.instant.platform", "com.heytap.instant.platform",
            "com.huawei.fastapp", "com.hihonor.fastapp", "com.vivo.hybrid",
            "com.bbk.hybrid", "com.oplus.instant"
    ));

    /** 开屏期高频商业落地目标：仅在开屏防护窗或摇一摇窗口内触发，不影响日常主动跳转 */
    private static final Set<String> SPLASH_AD_TARGETS = new HashSet<>(Arrays.asList(
            "com.taobao.taobao", "com.tmall.wireless", "com.taobao.idlefish",
            "com.jingdong.app.mall", "com.xunmeng.pinduoduo",
            "com.sankuai.meituan", "me.ele",
            "com.ss.android.ugc.aweme", "com.ss.android.ugc.aweme.lite",
            "com.smile.gifmaker", "com.kuaishou.nebula",
            "com.xingin.xhs", "com.shizhuang.duapp",
            "com.achievo.vipshop", "ctrip.android.view"
    ));

    static boolean validPackage(String pkg) {
        return pkg != null && pkg.length() <= 255 && validName(pkg, false);
    }

    // 不修剪、折叠或替换可疑标识符，避免使近似包名获得白名单资格。
    private static boolean validName(String s, boolean cls) {
        if (s.isEmpty() || "null".equalsIgnoreCase(s)) return false;
        boolean start = true;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '.' && !start) {
                start = true;
            } else if (c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
                    || (!start || cls) && (c == '_' || c >= '0' && c <= '9') || cls && c == '$') {
                start = false;
            } else {
                return false;
            }
        }
        return !start;
    }

    static String classText(CharSequence cls) {
        if (cls == null) return null;
        try {
            int length = cls.length();
            if (length <= 0 || length > 1024) return null;
            String value = cls.toString();
            return value != null && value.length() == length && validName(value, true) ? value : null;
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    public static boolean isExcluded(String pkg) {
        if (!validPackage(pkg)) return true;
        String p = pkg.toLowerCase(Locale.ROOT);
        return EXCLUDED.contains(p) || authPackage(p)
                || p.contains("systemui") || p.startsWith("miui.") || p.contains("launcher")
                || p.contains("incallui");
    }

    /** 无开屏广告的常驻沟通/支付工具（如微信），跳过开屏扫描以避免小程序/聊天文字误触 */
    public static boolean isNoSplashPkg(String pkg) {
        return "com.tencent.mm".equalsIgnoreCase(pkg);
    }

    /** 桌面是一次新的启动入口。系统组件和支付回跳仍沿用原来的保护。 */
    static boolean isLauncher(String pkg) {
        if (!validPackage(pkg)) return false;
        String p = pkg.toLowerCase(Locale.ROOT);
        return !authPackage(p) && (p.equals("com.miui.home") || p.endsWith(".launcher")
                || p.endsWith(".launcher3") || p.equals("com.google.android.apps.nexuslauncher"));
    }

    static boolean isCallerReturn(String from, String to, String previous, long elapsed) {
        return validPackage(from) && validPackage(to) && !from.equals(to) && to.equals(previous)
                && elapsed >= 0 && elapsed < 180_000 && !isLauncher(from);
    }

    static boolean suppressReturnScan(String from, boolean callerReturn, boolean paymentWindow) {
        return paymentWindow || (callerReturn && !isLauncher(from)
                && (isPaymentOrSocialPkg(from) || isExcluded(from)));
    }

    public static boolean isPaymentOrSocialPkg(String pkg) {
        return validPackage(pkg) && PAYMENT_AND_SOCIAL_PKGS.contains(pkg.toLowerCase(Locale.ROOT));
    }

    private static boolean hasAuthClassMeaning(String lower) {
        // author（作者）路径/类名本身不表示身份认证；保留 authorization /
        // authorisation 以及其余原有 auth、oauth、authenticate 等保护。
        return lower.contains("authoriz") || lower.contains("authoris")
                || lower.replace("author", "").contains("auth");
    }

    /** 识别微信支付/登录回调页、支付宝收银台、系统生物识别或凭据弹窗 Activity */
    public static boolean isPaymentOrAuthWindow(String pkg, CharSequence className) {
        if (className == null || "".equals(className)) {
            return false;
        }
        String c = classText(className);
        if (c == null) return true;
        // 包名 AlipayGphone 自身含 pay，只在类名末段匹配这个短词。
        String lower = c.toLowerCase(Locale.ROOT).replace("_", "");
        String simple = lower.substring(lower.lastIndexOf('.') + 1);
        return simple.contains("pay") || lower.contains(".pay.") || lower.contains(".payment.")
                || lower.contains("signin") || lower.contains("login")
                || hasAuthClassMeaning(lower) || lower.contains("cashier") || lower.contains("password")
                || lower.contains("verify") || lower.contains("biometric") || lower.contains("permission")
                || lower.contains("wxpayentry") || lower.contains("wxentry")
                || lower.contains("wxcustomschemeentry") || lower.contains("wxbizentry")
                || lower.contains("walletpay") || lower.contains("walletiap")
                || lower.contains("orderhandlerui") || lower.contains("walletbrandui")
                || lower.contains("walletcheckpwd") || lower.contains("h5payactivity")
                || lower.contains("payresultactivity") || lower.contains("mspcontaineractivity")
                || lower.contains("flybirdwindowactivity") || lower.contains("accountpicker")
                || lower.contains("credential") || lower.contains("verification");
    }

    public static boolean isAuthPrompt(String pkg, CharSequence className) {
        if (pkg != null && pkg.length() <= 255 && authPackage(pkg.toLowerCase(Locale.ROOT))) return true;
        if (className == null || "".equals(className)) return false;
        String value = classText(className);
        if (value == null) return true;
        String c = value.toLowerCase(Locale.ROOT).replace("_", "");
        return c.contains("grantpermissions") || c.contains("permissiondialog")
                || c.contains("requestpermissions") || c.contains("appops")
                || c.contains("accountpicker") || c.contains("signinhubactivity")
                || c.contains("biometricprompt") || c.contains("credential")
                || c.contains("xspaceresolveactivity") || c.contains("systemdialog")
                || c.startsWith("android.") && (c.endsWith("dialog") || c.endsWith("resolveractivity")
                || c.endsWith("chooseractivity"));
    }

    private static boolean authPackage(String pkg) {
        return pkg.equals("android") || pkg.contains("permissioncontroller")
                || pkg.contains("permcenter") || pkg.contains("permissionmanager")
                || pkg.contains("permissionsmodule")
                || pkg.contains("packageinstaller")
                || pkg.contains("credentialmanager")
                || pkg.contains("intentresolver")
                || pkg.contains("healthconnect")
                || pkg.startsWith("com.miui.securitycenter")
                || pkg.equals("com.miui.securitycore")
                || pkg.startsWith("com.google.android.gms")
                || pkg.startsWith("com.google.android.gsf")
                || pkg.equals("com.huawei.hwid")
                || pkg.equals("com.xiaomi.account");
    }

    static boolean canAct(String expected, String active, CharSequence cls) {
        String name = classText(cls);
        // 层级和解锁探测允许普通包暂缺类名，实际扫描须再次验证活动根。
        return (name != null || cls == null && !isPaymentOrSocialPkg(active))
                && expected != null && expected.equals(active) && !isExcluded(active)
                && !isAuthPrompt(active, name) && !isPaymentOrAuthWindow(active, name);
    }

    public static boolean isAlwaysJumpTarget(String pkg) {
        if (pkg == null || isExcluded(pkg)) {
            return false;
        }
        if (ALWAYS_JUMP_TARGETS.contains(pkg)) {
            return true;
        }
        String p = pkg.toLowerCase(Locale.ROOT);
        return p.endsWith(".appmarket") || p.endsWith(".appstore")
                || p.endsWith(".market") || p.endsWith(".downloader") || p.endsWith(".fastapp");
    }

    public static boolean isJumpTarget(String pkg) {
        return isAlwaysJumpTarget(pkg);
    }

    public static boolean isSplashAdTarget(String pkg) {
        return pkg != null && !isExcluded(pkg)
                && (isAlwaysJumpTarget(pkg) || SPLASH_AD_TARGETS.contains(pkg));
    }

    public static class Decision {
        static final Decision COOLDOWN = new Decision(false, "冷却中");
        static final Decision CAMPUS_REPEAT = new Decision(true, "校园广告再次外跳");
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
        return onWindowSwitch(from, to, gapMs, now, jumpEnabled, strict, shakeGuard, special,
                false, false);
    }

    public static Decision onWindowSwitch(String from, String to, long gapMs, long now,
                                          boolean jumpEnabled, boolean strict,
                                          boolean shakeGuard, boolean special,
                                          boolean inSplashGuard) {
        return onWindowSwitch(from, to, gapMs, now, jumpEnabled, strict, shakeGuard, special,
                inSplashGuard, false);
    }

    public static Decision onWindowSwitch(String from, String to, long gapMs, long now,
                                          boolean jumpEnabled, boolean strict,
                                          boolean shakeGuard, boolean special,
                                          boolean inSplashGuard, boolean isCallerReturn) {
        return onWindowSwitch(from, to, gapMs, now, jumpEnabled, strict, shakeGuard, special,
                inSplashGuard, isCallerReturn, null);
    }

    static Decision onWindowSwitch(String from, String to, long gapMs, long now,
                                   boolean jumpEnabled, boolean strict,
                                   boolean shakeGuard, boolean special,
                                   boolean inSplashGuard, boolean isCallerReturn,
                                   JumpState state) {
        special = special && SPECIAL_PKG.equals(from);
        if (!jumpEnabled) {
            return new Decision(false, "已关闭");
        }
        if (gapMs < 0 || now < 0 || gapMs > now) {
            return new Decision(false, "时间异常");
        }
        if (from == null || to == null || from.equals(to)) {
            return new Decision(false, "同一应用");
        }
        if (isExcluded(from) || isExcluded(to)) {
            return new Decision(false, "系统窗口");
        }
        if (isCallerReturn) {
            return new Decision(false, "返回原应用");
        }
        if (isPaymentOrSocialPkg(from) || (!special && isPaymentOrSocialPkg(to))) {
            return new Decision(false, "支付或社交应用");
        }
        if (state != null && state.isAbandoned(from, to)) {
            return new Decision(false, "已放弃拦截");
        }
        if (state != null && state.inCooldown(from, now)) {
            return Decision.COOLDOWN;
        }

        boolean recentUserClick = state != null
                && (state.hasRecentUserClick(from, now) || state.hasAbandonedUserClick(from, now));
        if (recentUserClick || (special && state != null && state.hasRecentUserClick(to, now))) {
            return new Decision(false, "用户主动点击");
        }

        // ① 刚刚由清屏自动点击跳过按钮后 1.5s 内跨包跳向广告目标 = 点偏热区，直接拦截
        boolean recentAutoClick = state != null && state.hasRecentAutoClick(from, now);
        if (inSplashGuard && recentAutoClick && (isSplashAdTarget(to) || special)) {
            return new Decision(true, "跳过误触热区");
        }

        // 首页横幅可能在数分钟之后才触发，且广告 SDK 也会发出点击事件。
        if (special && isSplashAdTarget(to) && !inSplashGuard) {
            return new Decision(true, "校园广告落地页");
        }

        // ② 专属增强应用：开屏期或 3.5s 瞬时窗口内直接拦截
        if (special && (inSplashGuard || gapMs <= SPECIAL_JUMP_WINDOW_MS)) {
            return new Decision(true, "专属严格拦截");
        }

        // ③ 摇一摇窗口
        boolean activeShake = state != null && state.hasActiveShake(from, now);
        if (shakeGuard && activeShake
                && (isSplashAdTarget(to) || strict)) {
            return new Decision(true, "摇一摇窗口");
        }

        // ④ 开屏会话级拦截（核心：取代 gapMs<=1200，覆盖 2~6s 手持微动/摇一摇跳淘宝京东）
        if (inSplashGuard) {
            if (isSplashAdTarget(to)) {
                return new Decision(true, "开屏期广告跳转");
            }
            if (strict) {
                return new Decision(true, "开屏严格模式");
            }
            return new Decision(false, "开屏期非广告目标");
        }

        // ⑤ 日常非开屏期：沿用 1.2s 瞬时切换 + 强落地目标 / 严格模式
        if (gapMs > JUMP_WINDOW_MS) {
            return new Decision(false, "切换过慢");
        }
        if (isAlwaysJumpTarget(to)) {
            return new Decision(true, "广告落地页");
        }
        if (strict) {
            return new Decision(true, "严格模式");
        }
        return new Decision(false, "不匹配");
    }
}
