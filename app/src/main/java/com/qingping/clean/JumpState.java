package com.qingping.clean;

/**
 * 跳转判定与返回的包级交互状态。
 * 所有时间戳均按包名归属并使用 -1 表示未设置，避免跨包污染与时间回退误判。
 */
final class JumpState {
    private String userClickPkg;
    private long userClickAt = -1;
    private String autoClickPkg;
    private long autoClickAt = -1;
    private String shakePkg;
    private long shakeAt = -1;
    private String cooldownPkg;
    private long cooldownAt = -1;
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

    void recordAutoClick(String pkg, long now) {
        if (!validText(pkg)) {
            return;
        }
        autoClickPkg = pkg;
        autoClickAt = now;
    }

    boolean isAutoClickEcho(String pkg, long now) {
        return within(pkg, autoClickPkg, autoClickAt, now, BlockEngine.AUTO_CLICK_IGNORE_MS);
    }

    boolean recordUserClick(String pkg, long now) {
        if (!validText(pkg) || isAutoClickEcho(pkg, now)) {
            return false;
        }
        userClickPkg = pkg;
        userClickAt = now;
        return true;
    }

    boolean hasRecentAutoClick(String from, long now) {
        return within(from, autoClickPkg, autoClickAt, now, BlockEngine.AUTO_CLICK_JUMP_MS);
    }

    boolean hasRecentUserClick(String from, long now) {
        return within(from, userClickPkg, userClickAt, now, BlockEngine.USER_CLICK_GRACE_MS);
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
        cooldownPkg = from;
        cooldownAt = now;
    }

    void markJumpBlocked(String from, long now) {
        markBackAttempt(from, now);
        clearShake(from);
        clearAbandoned();
    }

    boolean inCooldown(String from, long now) {
        return within(from, cooldownPkg, cooldownAt, now, BlockEngine.BLOCK_COOLDOWN_MS);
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

    void clearAbandoned() {
        abandonedFrom = null;
        abandonedTarget = null;
        abandonedAt = -1;
    }

    long abandonedAt() {
        return abandonedAt;
    }

    void onWindowCommitted(String pkg) {
        clearAbandoned();
        if (pkg == null) {
            return;
        }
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
