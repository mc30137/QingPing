package com.qingping.clean;

/** 单次开屏的扫描、派发和确认状态。所有回调只操作发起手势的会话。 */
final class SplashSession {
    enum Step { WAIT, TAP, CONFIRM, STOP }
    final String pkg;
    final long enter;
    final boolean special;
    long lastScan;
    long confirmedAt;
    // 首轮由事件或 poll() 立即执行。慢查询返回时跳过已过去的轮次，避免排队补扫。
    private static final long[] POLL_MS = {130, 280, 450, 650, 900, 1200, 1600, 2100, 2800,
            3700, 4700, 5600, 6800, 8000, 9500, 11000};
    private int pollIndex;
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

    boolean expired(long now) {
        return !special && now - enter > WindowTracker.SPLASH_MS;
    }

    long nextPollDelay(long now) {
        if (finished || expired(now)) {
            return -1;
        }
        long elapsed = now - enter;
        while (pollIndex < POLL_MS.length && POLL_MS[pollIndex] <= elapsed) {
            pollIndex++;
        }
        if (pollIndex < POLL_MS.length) {
            return POLL_MS[pollIndex++] - elapsed;
        }
        // 五分钟后转为内容事件驱动，不让后台长时间轮询。
        return special && elapsed < WindowTracker.SPECIAL_MS ? 1000 : -1;
    }

    boolean takeFallback(long now) {
        if (special ? fallbackAt != 0 && now - fallbackAt < 1500
                : fallbackAt != 0 || now - enter < 2000) {
            return false;
        }
        fallbackAt = now;
        return true;
    }

    void abandonButton() {
        attempts = 0;
        firstMissing = 0;
        inFlight = false;
        shot = null;
        finished = !special;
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
                abandonButton();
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
