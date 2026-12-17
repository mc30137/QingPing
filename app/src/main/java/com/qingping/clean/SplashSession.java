package com.qingping.clean;

/** 单次开屏的扫描、派发和确认状态。所有回调只操作发起手势的会话。 */
final class SplashSession {
    enum Step { WAIT, TAP, CONFIRM, STOP }
    final String pkg;
    final long enter;
    final boolean special;
    long lastScan;
    long confirmedAt;
    private long fallbackAt;
    private long lastTap;
    private long firstMissing;
    private int attempts;
    private boolean inFlight;
    private boolean finished;
    private boolean sawButton;
    String shot;

    SplashSession(String pkg, long enter, boolean special) {
        this.pkg = pkg;
        this.enter = enter;
        this.special = special && Rule.SPECIAL_PKG.equals(pkg);
    }

    boolean finished() {
        return finished;
    }

    boolean takeFallback(long now) {
        if (special ? fallbackAt != 0 && now - fallbackAt < 1500
                : fallbackAt != 0 || now - enter < 2000) {
            return false;
        }
        fallbackAt = now;
        return true;
    }

    boolean allowsCoordinate() {
        return !finished && !sawButton && !inFlight;
    }

    boolean busy() {
        return finished || inFlight;
    }

    boolean pending() {
        return attempts > 0;
    }

    // 未完成的查询或窗口变化不能充当节点消失的证据。
    Step observe(long now, boolean reliable, boolean present) {
        if (finished) {
            return Step.STOP;
        }
        if (inFlight || !reliable) {
            firstMissing = 0;
            return Step.WAIT;
        }
        if (present) {
            sawButton = true;
            firstMissing = 0;
            if (attempts == 0 || (attempts < 4 && now - lastTap >= 300)) {
                return Step.TAP;
            }
            if (attempts >= 4 && now - lastTap >= 600) {
                finished = true;
                return Step.STOP;
            }
        } else if (pending()) {
            if (firstMissing == 0) {
                firstMissing = now;
            } else if (now - firstMissing >= 120) {
                confirmedAt = now;
                finished = !special;
                attempts = 0;
                firstMissing = 0;
                return Step.CONFIRM;
            }
        }
        return Step.WAIT;
    }

    void dispatched(long now, boolean oneShot) {
        if (oneShot) {
            // 没有可复查的跳过节点，禁止重试或推断成功。
            finished = true;
            return;
        }
        inFlight = true;
        attempts++;
        lastTap = now;
    }

    void completed(boolean ok) {
        inFlight = false;
        if (!ok) {
            finished = true;
        }
    }
}
