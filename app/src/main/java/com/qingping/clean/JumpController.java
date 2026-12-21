package com.qingping.clean;

/** 短时跟踪一次返回。仅在派发成功且重新观察到来源包时确认。 */
final class JumpController {
    enum Step { WAIT, BACK, CONFIRM, CANCEL }
    final String from;
    final String target;
    final String reason;
    final long start;
    private boolean remnant;
    ShotFiles.Request shot;
    private int attempts;
    private long lastAttempt;
    private boolean sent;
    private boolean done;
    private final boolean campusRetry;
    private final int landingWindow;
    private int returnWindow = -1;
    private int retainedWindow = -1;
    private long retainedAt;

    JumpController(String from, String target, String reason, long now) {
        this(from, target, reason, now, false, -1);
    }

    JumpController(String from, String target, String reason, long now, boolean retry, int window) {
        this.from = from;
        this.target = target;
        this.reason = reason;
        start = now;
        campusRetry = retry && BlockEngine.SPECIAL_PKG.equals(from) && BlockEngine.isSplashAdTarget(target);
        landingWindow = window;
    }

    boolean internal() {
        return landingWindow >= 0;
    }

    boolean campusOnly() {
        return internal() || campusRetry;
    }

    boolean onCampusWindow(CharSequence cls, int windowId) {
        if (CampusGuard.named(cls, CampusGuard.LANDING) && windowId == landingWindow) {
            returnWindow = -1;
            return true;
        }
        if (sent && CampusGuard.source(cls) && windowId >= 0 && windowId != landingWindow) {
            returnWindow = windowId;
            return true;
        }
        if (cls != null && (windowId == landingWindow || (returnWindow >= 0 && windowId == returnWindow))) {
            String type = cls.toString();
            return type.startsWith("android.widget.") || type.startsWith("android.view.");
        }
        return false;
    }

    long remaining(long now) {
        return now < start ? 0 : Math.max(0, BlockEngine.BLOCK_COOLDOWN_MS - (now - start));
    }

    void targetEvent(boolean targetVisible) {
        // 首次派发前的重复窗口事件不能作为 BACK 后仍停留在目标页的证据。
        remnant = targetVisible && sent;
    }

    Step observe(long now, String active) {
        return observe(now, active, -1);
    }

    Step observe(long now, String active, int window) {
        if (done || remaining(now) == 0) {
            done = true;
            return Step.CANCEL;
        }
        if (active == null || active.isEmpty()) {
            retainedWindow = -1;
            return Step.WAIT;
        }
        if (internal()) {
            if (from.equals(active)) {
                if (!sent && window == landingWindow) return Step.BACK;
                if (!sent || returnWindow < 0 || window != returnWindow) return Step.WAIT;
                done = true;
                return Step.CONFIRM;
            }
            done = true;
            return Step.CANCEL;
        }
        if (from.equals(active)) {
            if (sent) {
                done = true;
                return Step.CONFIRM;
            }
            if (attempts == 0 && now - start <= (BlockEngine.SPECIAL_PKG.equals(from) ? 900 : 220)) {
                return Step.WAIT;
            }
        } else if (target.equals(active)) {
            if (attempts == 0 || (attempts == 1 && (!sent || remnant)
                    && now - lastAttempt >= (sent ? 450 : 150))) {
                return Step.BACK;
            }
            // 部分落地页吞掉 BACK 后不再发状态事件。限校园广告目标，同一窗口持续可见才补一次。
            if (campusRetry && sent && attempts == 1 && window >= 0) {
                if (retainedWindow != window) {
                    retainedWindow = window;
                    retainedAt = now;
                } else if (now - lastAttempt >= 650 && now - retainedAt >= 300) {
                    return Step.BACK;
                }
            }
            return Step.WAIT;
        }
        done = true;
        return Step.CANCEL;
    }

    void dispatched(long now, boolean ok) {
        attempts++;
        lastAttempt = now;
        remnant = false;
        sent |= ok;
        if (!sent && (internal() || attempts >= 2)) {
            done = true;
        }
    }

    boolean isDone() {
        return done;
    }

    boolean wasSent() {
        return sent;
    }

}
