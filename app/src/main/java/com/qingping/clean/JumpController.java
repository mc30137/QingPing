package com.qingping.clean;

/** 短时跟踪一次返回。仅在派发成功且重新观察到来源包时确认。 */
final class JumpController {
    enum Step { WAIT, BACK, CONFIRM, CANCEL }
    final String from;
    final String target;
    final String reason;
    final long start;
    boolean remnant;
    String shot;
    private int attempts;
    private long lastAttempt;
    private boolean sent;
    private boolean done;

    JumpController(String from, String target, String reason, long now) {
        this.from = from;
        this.target = target;
        this.reason = reason;
        start = now;
    }

    Step observe(long now, String active) {
        if (done || now < start || now - start >= BlockEngine.BLOCK_COOLDOWN_MS) {
            done = true;
            return Step.CANCEL;
        }
        if (active == null || active.isEmpty()) {
            return Step.WAIT;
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
                lastAttempt = now;
                attempts++;
                return Step.BACK;
            }
            return Step.WAIT;
        }
        done = true;
        return Step.CANCEL;
    }

    void dispatched(boolean ok) {
        sent |= ok;
        if (!sent && attempts >= 2) {
            done = true;
        }
    }

    boolean isDone() {
        return done;
    }

    boolean wasSent() {
        return sent;
    }

    int attempts() {
        return attempts;
    }
}
