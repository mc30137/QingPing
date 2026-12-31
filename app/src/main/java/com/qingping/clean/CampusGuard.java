package com.qingping.clean;

/** 一次校园前台期间的广告证据。微动只在开屏或已识别广告附近采纳，不能自行触发返回。 */
final class CampusGuard {
    private static final String PKG = BlockEngine.SPECIAL_PKG;
    static final String SPLASH = PKG + ".mvi.splash.SplashActivity";
    static final String AD_SPLASH = PKG + ".mvi.splash.AdActivity";
    static final String HOME = PKG + ".mvi.home.HomeActivity";
    static final String RELAY = "com.yfanads.android.adx.core.TransparentActivity";
    static final String LANDING = "com.yfanads.android.adx.webview.AdxWebViewActivity";
    private static final long AFTER_AD_MS = 8000;
    private static final long MOTION_MS = 4000;
    private long entry = -1, ad = -1, motion = -1;

    static boolean named(CharSequence cls, String name) {
        return name != null && name.equals(BlockEngine.classText(cls));
    }

    static boolean source(CharSequence cls) {
        return named(cls, HOME) || named(cls, SPLASH);
    }

    static boolean repeatWindow(String pkg, CharSequence cls) {
        if (!BlockEngine.isSplashAdTarget(pkg) && !"com.eg.android.AlipayGphone".equals(pkg)) return false;
        String name = BlockEngine.classText(cls);
        return name != null && !name.regionMatches(true, 0, "android.", 0, 8)
                && BlockEngine.canAct(pkg, pkg, name);
    }

    static boolean systemRelay(String pkg, CharSequence cls) {
        return "com.miui.systemAdSolution".equals(pkg)
                && named(cls, "com.miui.app.deeplink.DeepLinkActivity");
    }

    static boolean lightMotion(boolean gyro, double magnitude) {
        return Double.isFinite(magnitude) && magnitude >= 0
                && (gyro ? magnitude >= 0.55 : Math.abs(magnitude - 9.81) >= 1.5);
    }

    private boolean ordered(long now) {
        return now >= 0 && now >= entry && now >= ad && now >= motion;
    }

    private boolean recent(long at, long now, long duration) {
        return at >= 0 && ordered(now) && now - at <= duration;
    }

    void enter(long now) {
        entry = now < 0 ? -1 : now;
        ad = motion = -1;
    }

    void clear() {
        enter(-1);
    }

    void adInteraction(long now) {
        if (ordered(now)) ad = now;
    }

    boolean recentAd(long now) {
        return recent(ad, now, 4000);
    }

    boolean acceptsMotion(long now) {
        return recent(entry, now, WindowTracker.SPLASH_MS) || afterAd(now);
    }

    boolean recordMotion(long now) {
        if (!acceptsMotion(now)) return false;
        motion = now;
        return true;
    }

    void clearMotion() {
        motion = -1;
    }

    boolean afterMotion(long now, boolean enabled) {
        return enabled && recent(motion, now, MOTION_MS);
    }

    boolean afterAd(long now) {
        return recent(ad, now, AFTER_AD_MS);
    }

    boolean watching(long now, boolean shakeEnabled) {
        return acceptsMotion(now) || afterMotion(now, shakeEnabled);
    }

}
