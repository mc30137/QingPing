package com.qingping.clean;

import java.util.ArrayList;
import java.util.List;

/** 单次开屏的扫描、派发和确认状态。所有回调只操作发起手势的会话。 */
final class SplashSession {
    static final long CONFIRM_TIMEOUT_MS = 3000;
    enum Step { WAIT, TAP, CONFIRM, STOP }
    final String pkg;
    final long enter;
    final SplashPolicy policy;
    private long lastScan = -1;
    private long retryAfter;
    long confirmedAt;
    // 首轮由事件或控制器立即执行。慢查询返回时跳过已过去的轮次，避免排队补扫。
    private static final long[] POLL_MS = {130, 280, 450, 650, 900, 1200, 1600, 2100, 2800,
            3700, 4700, 5600, 6800, 8000, 9500, 11000};
    private int pollIndex;
    private boolean traversed;
    private long lastCloseQuery = -1;
    private long lastTap;
    private long firstMissing = -1;
    private int missingWindow;
    private int attempts;
    private boolean inFlight;
    private boolean finished;
    private boolean sawButton;
    ShotFiles.Request shot;
    private final List<SplashScanner.Target> failed = new ArrayList<>();

    boolean suppressed(SplashScanner.Target target) {
        for (SplashScanner.Target old : failed) {
            if (old.id != null ? old.id.equals(target.id) : old.sameButton(target)) {
                return true;
            }
        }
        return false;
    }

    void suppress(SplashScanner.Target target) {
        if (target == null || target.coordinate || suppressed(target)) {
            return;
        }
        // 长驻会话中异常控件过多时停止操作，不能淘汰旧记录后重新点击。
        if (failed.size() >= 32) {
            finished = true;
            return;
        }
        failed.add(target);
    }

    void cancelButton(SplashScanner.Target target) {
        abandonButton();
        suppress(target);
    }

    SplashSession(String pkg, long enter, boolean special) {
        this.pkg = pkg;
        this.enter = enter;
        this.policy = SplashPolicy.forPackage(pkg, special);
    }

    boolean expired(long now) {
        return !policy.continuous && now - enter > WindowTracker.SPLASH_MS;
    }

    // 12 秒后可继续确认原手势，不能用确认时间延长点击窗口。
    boolean canDispatch(long now, boolean coordinate) {
        return now >= enter && !busy() && !confirmationExpired(now)
                && (now - enter <= WindowTracker.SPLASH_MS || (policy.continuous && !coordinate));
    }

    // 事件与主动轮询共用节流。按钮确认不受长驻降频或慢查询退避影响。
    boolean beginScan(long now) {
        long age = now - enter;
        long interval = pending() ? 120 : policy.scanInterval(age);
        if ((lastScan >= 0 && now - lastScan < interval) || (!pending() && now < retryAfter)) {
            return false;
        }
        lastScan = now;
        return true;
    }

    void endScan(long now) {
        if (now - lastScan >= 120 && !pending()) {
            retryAfter = now + 120;
        }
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
        if (policy.continuous && pending() && !confirmationExpired(now)) {
            return 300;
        }
        return policy.nextLatePoll(elapsed);
    }

    boolean confirmationExpired(long now) {
        return pending() && remainingConfirmation(now) == 0;
    }

    long remainingConfirmation(long now) {
        return now < lastTap ? 0 : Math.max(0, CONFIRM_TIMEOUT_MS - (now - lastTap));
    }

    boolean takeFallback(long now) {
        if (traversed || now - enter < 2000) {
            return false;
        }
        traversed = true;
        return true;
    }

    boolean takeCloseQuery(long now) {
        if (policy.closeIds.isEmpty() || (lastCloseQuery >= 0 && now - lastCloseQuery < policy.closeQueryInterval())) {
            return false;
        }
        lastCloseQuery = now;
        return true;
    }

    private void abandonButton() {
        attempts = 0;
        firstMissing = -1;
        inFlight = false;
        shot = null;
        finished = finished || !policy.continuous;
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

    Step observe(long now, boolean reliable, boolean present) {
        return observe(now, reliable, present, 0);
    }

    // 开屏进入主页可能换窗口。两个不同窗口的缺失不能合在一起记账。
    Step observe(long now, boolean reliable, boolean present, int windowId) {
        if (finished) {
            return Step.STOP;
        }
        if (inFlight || !reliable) {
            firstMissing = -1;
            return Step.WAIT;
        }
        if (present) {
            sawButton = true;
            firstMissing = -1;
            if (canDispatch(now, false) && (attempts == 0 || (attempts < 4 && now - lastTap >= 300))) {
                return Step.TAP;
            }
            if (attempts >= 4 && now - lastTap >= 600) {
                abandonButton();
                return Step.STOP;
            }
        } else if (pending()) {
            if (firstMissing < 0 || missingWindow != windowId) {
                firstMissing = now;
                missingWindow = windowId;
            } else if (now - firstMissing >= 120) {
                confirmedAt = now;
                finished = !policy.continuous;
                attempts = 0;
                firstMissing = -1;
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
