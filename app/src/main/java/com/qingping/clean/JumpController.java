package com.qingping.clean;

/** 短时跟踪一次返回。仅在派发成功且重新观察到来源包时确认。 */
final class JumpController {
    enum Step { WAIT, BACK, CONFIRM, CANCEL }
    final String from;
    final String target;
    final String reason;
    final long start;
    private int remnantWindow = -1;
    ShotFiles.Request shot;
    private int attempts;
    private long lastAttempt;
    private boolean sent;
    private boolean done;
    private final boolean campusRetry;
    private final boolean campusDouyin;
    private int secondWindow = -1;
    private final int landingWindow;
    private int repeatWindow = -1;

    boolean repeat() {
        return repeatWindow >= 0;
    }

    boolean matchesRepeat(int id) {
        return repeatWindow == id;
    }

    void setRepeatWindow(int id) {
        if (!repeat() || sent) repeatWindow = id;
    }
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
        campusDouyin = campusRetry && window < 0 && "com.ss.android.ugc.aweme".equals(target);
        landingWindow = window;
    }

    boolean internal() {
        return landingWindow >= 0;
    }

    boolean campusSource() {
        return BlockEngine.SPECIAL_PKG.equals(from);
    }

    boolean campusOnly() {
        return internal() || campusRetry || repeat();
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
        long limit = campusDouyin ? 3000 : BlockEngine.BLOCK_COOLDOWN_MS;
        return now < start ? 0 : Math.max(0, limit - (now - start));
    }

    void targetEvent(boolean targetVisible) {
        targetEvent(targetVisible, -1);
    }

    void targetEvent(boolean targetVisible, int window) {
        // 首次派发前的重复窗口事件不能作为 BACK 后仍停留在目标页的证据。
        remnantWindow = targetVisible && sent ? window : -1;
        // 已收到过换窗，即使下次轮询前又回原窗口，也不得重新授予第三次 BACK。
        if (targetVisible) noteTargetWindow(window);
    }

    void noteTargetWindow(int window) {
        if (campusDouyin && attempts == 2 && window >= 0 && window != secondWindow) {
            secondWindow = -1;
            retainedWindow = -1;
        }
    }

    Step observe(long now, String active) {
        return observe(now, active, -1);
    }

    Step observe(long now, String active, int window) {
        if (done || remaining(now) == 0) {
            done = true;
            return Step.CANCEL;
        }
        // 首页事件只能与本次读取的活动根配对，不能留给稍后复用编号的其他页面。
        if (internal() && (!from.equals(active) || window != returnWindow)) returnWindow = -1;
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
            if (repeat()) return Step.CANCEL;
            if (attempts == 0 && now - start <= (BlockEngine.SPECIAL_PKG.equals(from) ? 900 : 220)) {
                return Step.WAIT;
            }
        } else if (target.equals(active)) {
            if (repeat() && window != repeatWindow) return sent ? Step.WAIT : Step.CANCEL;
            if (window != remnantWindow) remnantWindow = -1;
            if (attempts == 0 || (attempts == 1 && (!sent || remnantWindow >= 0)
                    && now - lastAttempt >= (sent ? 450 : 150))) {
                return Step.BACK;
            }
            // 抖音广告详情返回后可能留在抖音主窗口。只允许在第二次派发的原窗口再补一次。
            boolean finalRetry = campusDouyin && attempts == 2 && window == secondWindow;
            if (campusRetry && sent && (attempts == 1 || finalRetry) && window >= 0) {
                if (retainedWindow != window) {
                    retainedWindow = window;
                    retainedAt = now;
                } else if (now - lastAttempt >= (finalRetry ? 800 : 650)
                        && now - retainedAt >= (finalRetry ? 500 : 300)) {
                    return Step.BACK;
                }
            } else if (attempts == 2 && window >= 0 && window != secondWindow) {
                secondWindow = -1;
            }
            return Step.WAIT;
        }
        done = true;
        return Step.CANCEL;
    }

    void dispatched(long now, boolean ok) {
        dispatched(now, ok, -1);
    }

    void dispatched(long now, boolean ok, int window) {
        attempts++;
        retainedWindow = -1;
        if (campusDouyin && attempts == 2 && ok && sent) secondWindow = window;
        lastAttempt = now;
        remnantWindow = -1;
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
