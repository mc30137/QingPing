package com.qingping.clean;

import java.util.HashMap;
import java.util.Map;

/**
 * 跳转判定与返回的包级交互状态。
 * 所有时间戳均按包名归属并使用 -1 表示未设置，避免跨包污染与时间回退误判。
 */
final class JumpState {
    private String userClickPkg, userChainPkg;
    private long userClickAt = -1;
    private String autoClickPkg;
    private int autoWindow = -1;
    private String autoId;
    private long autoClickAt = -1;
    private String shakePkg;
    private long shakeAt = -1;
    // 其他来源也可能在 1500 ms 内尝试 BACK，不能覆盖前一个来源的冷却。
    private final Map<String, Long> cooldowns = new HashMap<>();
    private String campusReturnedTarget;
    private boolean campusLandingSeen;

    void clearCampusReturn() {
        campusReturnedTarget = null;
        campusLandingSeen = false;
    }

    // 仅在跨包返回已确认后，允许同一目标随后的站内广告链获得一次补救。
    void rememberCampusReturn(String target) {
        if (BlockEngine.isSplashAdTarget(target) || "com.eg.android.AlipayGphone".equals(target)) {
            campusReturnedTarget = target;
        }
    }

    void sawCampusLanding() {
        if (campusReturnedTarget != null) campusLandingSeen = true;
    }

    boolean takeCampusReturn(String target, long now) {
        String campus = BlockEngine.SPECIAL_PKG;
        if (!campusLandingSeen || !target.equals(campusReturnedTarget)
                || !inCooldown(campus, now) || hasRecentUserClick(campus, now)
                || hasRecentUserClick(target, now) || isAbandoned(campus, target)) return false;
        clearCampusReturn();
        return true;
    }
    private String abandonedFrom;
    private String abandonedTarget;
    private long abandonedAt = -1;

    private static boolean validText(String pkg) {
        return pkg != null && !pkg.isEmpty();
    }

    private static boolean within(String expected, String owner, long ts, long now, long windowMs) {
        return expected != null && expected.equals(owner)
                && ts >= 0 && now >= ts && now - ts < windowMs;
    }

    void recordAutoClick(String pkg, long now, int window, String id) {
        if (!validText(pkg)) return;
        autoClickPkg = pkg;
        autoClickAt = now;
        autoWindow = window;
        autoId = id;
    }

    boolean consumeEcho(String pkg, long now, int window, String id) {
        if (window < 0 || window != autoWindow || !validText(id) || !id.equals(autoId)
                || !within(pkg, autoClickPkg, autoClickAt, now, BlockEngine.AUTO_CLICK_IGNORE_MS)) {
            return false;
        }
        autoId = null;
        return true;
    }

    boolean recordUserClick(String pkg, long now) {
        if (!validText(pkg)) return false;
        userChainPkg = null;
        userClickPkg = pkg;
        clearCampusReturn();
        autoClickPkg = autoId = null;
        userClickAt = now;
        return true;
    }

    void clearAutomation() {
        clearCampusReturn();
        clearShake(null);
        autoClickPkg = autoId = null;
        autoClickAt = autoWindow = -1;
    }

    void resetSession() {
        clearAutomation();
        userChainPkg = userClickPkg = null;
    }

    boolean hasRecentAutoClick(String from, long now) {
        return within(from, autoClickPkg, autoClickAt, now, BlockEngine.AUTO_CLICK_JUMP_MS);
    }

    void associateClick(String source) {
        userChainPkg = source;
    }

    boolean hasRecentUserClick(String from, long now) {
        return within(from, userClickPkg, userClickAt, now, BlockEngine.USER_CLICK_GRACE_MS)
                || within(from, userChainPkg, userClickAt, now, BlockEngine.USER_CLICK_GRACE_MS);
    }

    void recordShake(String pkg, long now) {
        if (!validText(pkg) || BlockEngine.isExcluded(pkg) || BlockEngine.isPaymentOrSocialPkg(pkg)) {
            return;
        }
        shakePkg = pkg;
        shakeAt = now;
    }

    boolean hasActiveShake(String from, long now) {
        return within(from, shakePkg, shakeAt, now, BlockEngine.SHAKE_WINDOW_MS);
    }

    void clearShake(String pkg) {
        if (pkg == null || pkg.equals(shakePkg)) {
            shakePkg = null;
            shakeAt = -1;
        }
    }

    void markBackAttempt(String from, long now) {
        if (!validText(from)) {
            return;
        }
        cooldowns.values().removeIf(at -> now - at >= BlockEngine.BLOCK_COOLDOWN_MS);
        cooldowns.put(from, now);
        clearCampusReturn();
    }

    void markJumpBlocked(String from, long now) {
        markBackAttempt(from, now);
        clearShake(from);
        clearAbandoned();
    }

    boolean inCooldown(String from, long now) {
        Long at = cooldowns.get(from);
        return at != null && at >= 0 && now >= at && now - at < BlockEngine.BLOCK_COOLDOWN_MS;
    }

    void markAbandoned(String from, String target, long now) {
        if (!validText(from) || !validText(target)) {
            return;
        }
        abandonedFrom = from;
        abandonedTarget = target;
        abandonedAt = now;
    }

    boolean isAbandoned(String from, String target) {
        return from != null && target != null
                && from.equals(abandonedFrom) && target.equals(abandonedTarget);
    }

    boolean hasAbandonedUserClick(String from, long now) {
        return from != null && from.equals(abandonedFrom)
                && abandonedTarget != null && hasRecentUserClick(abandonedTarget, now);
    }

    boolean abandonedFrom(String pkg) {
        return pkg != null && pkg.equals(abandonedFrom);
    }

    void clearAbandoned() {
        abandonedFrom = null;
        abandonedTarget = null;
        abandonedAt = -1;
    }

    long abandonedAt() {
        return abandonedAt;
    }

    void onWindowCommitted(String pkg) {
        clearCampusReturn();
        clearAbandoned();
        if (pkg == null) {
            return;
        }
        userChainPkg = null;
        if (!pkg.equals(userClickPkg)) {
            userClickPkg = null;
            userClickAt = -1;
        }
        if (!pkg.equals(autoClickPkg)) {
            autoClickPkg = null;
            autoClickAt = -1;
        }
        if (!pkg.equals(shakePkg)) {
            shakePkg = null;
            shakeAt = -1;
        }
    }
}
