package com.qingping.clean;

import android.graphics.Rect;
import android.os.Handler;
import android.util.Log;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Collections;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.LongSupplier;

/** 在无障碍主线程管理开屏生命周期。只有当前轮可以派发触摸、确认和记账。 */
final class SplashController {
    private static final String TAG = "QingPing";
    private static final long FIRST_CHECK_MS = 150;
    private static final long RECHECK_MS = 160;

    interface Host {
        boolean isSpecial(String pkg);
        boolean canScan();
        AccessibilityNodeInfo getRootInActiveWindow();
        boolean stillActive(String pkg, int windowId);
        ShotFiles.Request testShot(String pkg);
        boolean dispatchTap(String pkg, int x, int y, Consumer<Boolean> result);
        void onSkipped(String pkg, ShotFiles.Request shot);
    }

    private final Host host;
    private final Handler handler;
    private final LongSupplier clock;
    private List<Rule> rules = Collections.emptyList();
    private Run active;

    SplashController(Host host, Handler handler, LongSupplier clock) {
        this.host = host;
        this.handler = handler;
        this.clock = clock;
    }

    // 窗口状态机只读取当前轮的包名、有效期和确认时间。
    SplashSession session() {
        return active == null ? null : active.current;
    }

    void setRules(List<Rule> rules) {
        this.rules = rules;
        if (active == null) {
            return;
        }
        SplashSession current = active.current;
        if (current.policy != SplashPolicy.forPackage(current.pkg, host.isSpecial(current.pkg))) {
            stop();
        } else {
            active.reloadScanner();
        }
    }

    void start(String pkg, long enterMs, int width, int height) {
        stop();
        active = new Run(new SplashSession(pkg, enterMs, host.isSpecial(pkg)), width, height);
        Log.d(TAG, "poll start " + pkg + " enter=" + enterMs);
        handler.post(active);
    }

    void stop() {
        if (active != null) {
            handler.removeCallbacks(active);
            handler.removeCallbacks(active.confirmProbe);
            handler.removeCallbacks(active.settleProbe);
            active = null;
        }
    }

    void onEvent(String pkg, long now) {
        if (active != null && active.current.pkg.equals(pkg)) {
            active.scan(now);
        }
    }

    private static boolean usable(AccessibilityNodeInfo root, String pkg) {
        return root != null && root.getPackageName() != null
                && BlockEngine.canAct(pkg, root.getPackageName().toString(), root.getClassName())
                && !BlockEngine.isNoSplashPkg(pkg) && !SplashScanner.inputFocused(root);
    }

    private final class Run implements Runnable {
        private final SplashSession current;
        private final int screenW, screenH;
        private SplashScanner scanner;
        private SplashScanner.Target pending;
        private int tappedWindow;
        private SplashScanner.Target settling;
        private int settlingWindow;
        private final Runnable settleProbe = this::afterSettle;
        private final Runnable confirmProbe = this::confirm;

        Run(SplashSession session, int width, int height) {
            current = session;
            screenW = width;
            screenH = height;
            reloadScanner();
        }

        void reloadScanner() {
            scanner = new SplashScanner(current, rules, screenW, screenH);
        }

        @Override
        public void run() {
            if (active != this) {
                return;
            }
            scan(clock.getAsLong());
            if (active == this) {
                long delay = current.nextPollDelay(clock.getAsLong());
                if (delay >= 0) {
                    handler.postDelayed(this, delay);
                }
            }
        }

        private void confirm() {
            if (active != this || !current.pending()) {
                return;
            }
            scan(clock.getAsLong());
            // 动画未结束、窗口暂不可读或与内容事件撞上节流时，不能依赖下一次外部事件。
            if (active == this && current.pending() && !current.busy()) {
                scheduleCheck(RECHECK_MS);
            }
        }

        private void scheduleCheck(long delay) {
            handler.removeCallbacks(confirmProbe);
            handler.postDelayed(confirmProbe, Math.min(delay, current.remainingConfirmation(clock.getAsLong())));
        }

        private void scan(long now) {
            if (current.confirmationExpired(now)) {
                cancelTap(pending);
            }
            if (current.expired(now) && !current.pending()) {
                stop();
                return;
            }
            if (settling != null || current.busy() || (current.confirmedAt != 0
                    && now - current.confirmedAt < current.policy.cooldown()) || !current.beginScan(now)) {
                return;
            }
            if (!host.canScan()) {
                current.observe(now, false, false);
                return;
            }
            scanWindow(now);
        }

        private void scanWindow(long now) {
            String pkg = current.pkg;
            long startNs = System.nanoTime();
            long rootNs = startNs, focusNs = startNs, resultNs = 0;
            boolean queried = false;
            boolean found = false;
            AccessibilityNodeInfo root = null;
            try {
                root = host.getRootInActiveWindow();
                rootNs = focusNs = System.nanoTime();
                if (!current.pending() && rootNs - startNs >= SplashScanner.SCAN_NS) {
                    return;
                }
                boolean ready = usable(root, pkg);
                focusNs = System.nanoTime();
                if (!ready || active != this) {
                    current.observe(now, false, false);
                    return;
                }
                SplashScanner.Target hit;
                queried = true;
                if (pending == null) {
                    hit = scanner.find(root, now, startNs);
                } else {
                    SplashScanner.Presence status = scanner.recheck(root, now, pending);
                    if (status == SplashScanner.Presence.PRESENT && root.getWindowId() != tappedWindow) {
                        // 新窗口可用于确认旧按钮消失，但同名控件不能继承原窗口的重试。
                        cancelTap(pending);
                        return;
                    }
                    if (status == SplashScanner.Presence.MOVED || status == SplashScanner.Presence.UNKNOWN) {
                        Log.d(TAG, "button changed " + pkg + " status=" + status);
                        cancelTap(pending);
                        return;
                    }
                    hit = status == SplashScanner.Presence.PRESENT ? pending : null;
                }
                found = hit != null;
                resultNs = System.nanoTime();
                if (active != this) {
                    return;
                }
                long observedAt = clock.getAsLong();
                if (current.confirmationExpired(observedAt)) {
                    cancelTap(pending);
                    return;
                }
                applyResult(root, observedAt, hit);
            } catch (RuntimeException e) {
                current.observe(now, false, false);
                Log.w(TAG, "scan unavailable", e);
            } finally {
                if (root != null) {
                    root.recycle();
                }
                long endNs = System.nanoTime();
                if (resultNs == 0) {
                    resultNs = endNs;
                }
                current.endScan(clock.getAsLong());
                Log.d(TAG, "scan " + pkg + " hit=" + found + " cost=" + (resultNs - startNs) / 1000000
                        + "ms rootMs=" + (rootNs - startNs) / 1000000
                        + " focusMs=" + (focusNs - rootNs) / 1000000
                        + " searchMs=" + (resultNs - focusNs) / 1000000
                        + " totalMs=" + (endNs - startNs) / 1000000
                        + (queried ? " queries=" + scanner.queries()
                        + " nodes=" + scanner.visitedNodes() + " fallbackMs=" + scanner.fallbackMs()
                        + " incomplete=" + scanner.incomplete() : " skipped=true"));
            }
        }

        private void applyResult(AccessibilityNodeInfo root, long now, SplashScanner.Target hit) {
            if (hit != null && hit.coordinate) {
                tap(root, hit);
                return;
            }
            switch (current.observe(now, true, hit != null, root.getWindowId())) {
                case TAP:
                    if (pending == null && current.policy == CampusAdPolicy.INSTANCE
                            && CampusAdPolicy.needsSettle(hit.id)) {
                        if (root.getWindowId() < 0) return;
                        settlingWindow = root.getWindowId();
                        settling = hit;
                        Log.d(TAG, "campus settle " + hit.id + " window=" + settlingWindow);
                        handler.postDelayed(settleProbe, CampusAdPolicy.SETTLE_MS);
                        return;
                    }
                    tap(root, hit);
                    break;
                case CONFIRM:
                    handler.removeCallbacks(confirmProbe);
                    pending = null;
                    ShotFiles.Request shot = current.shot;
                    current.shot = null;
                    Log.d(TAG, "SKIPPED " + current.pkg + " confirmed");
                    host.onSkipped(current.pkg, shot);
                    break;
                case STOP:
                    handler.removeCallbacks(confirmProbe);
                    current.suppress(pending);
                    pending = null;
                    break;
                case WAIT:
                    break;
            }
        }

        // 校园开屏和首页浮层刚出现时可能仍在接管触摸。只保留候选描述，原窗口内重新查证。
        private void afterSettle() {
            if (active != this || settling == null) return;
            SplashScanner.Target candidate = settling;
            settling = null;
            AccessibilityNodeInfo root = null;
            try {
                if (!host.canScan() || !host.isSpecial(current.pkg)) return;
                root = host.getRootInActiveWindow();
                if (root != null && root.getWindowId() == settlingWindow && usable(root, current.pkg)) {
                    tap(root, candidate);
                }
            } catch (RuntimeException e) {
                Log.w(TAG, "campus recheck failed", e);
            } finally {
                if (root != null) root.recycle();
            }
        }

        /** 兜底遍历可能跨越窗口切换，最后一刻重新验证包名、窗口、焦点与坐标。 */
        private void tap(AccessibilityNodeInfo scanned, SplashScanner.Target hit) {
            if (!current.canDispatch(clock.getAsLong(), hit.coordinate)) {
                return;
            }
            int windowId = scanned.getWindowId();
            int children = scanned.getChildCount();
            Rect original = new Rect();
            scanned.getBoundsInScreen(original);
            AccessibilityNodeInfo fresh = host.getRootInActiveWindow();
            if (fresh == null) {
                return;
            }
            try {
                if (active != this || fresh.getWindowId() != windowId || !fresh.refresh()
                        || !usable(fresh, current.pkg) || !host.canScan()) {
                    return;
                }
                Rect bounds = new Rect();
                fresh.getBoundsInScreen(bounds);
                boolean verifiable = !hit.coordinate;
                if (verifiable) {
                    SplashScanner.Target originalHit = hit;
                    hit = scanner.verify(fresh, hit);
                    if (hit == null) {
                        return;
                    }
                    if (current.policy == CampusAdPolicy.INSTANCE && CampusAdPolicy.AD_CLOSE.equals(hit.id)
                            && (Math.abs(originalHit.x - hit.x) > 8 || Math.abs(originalHit.y - hit.y) > 8)) {
                        return;
                    }
                } else if (children != fresh.getChildCount() || !original.equals(bounds)
                        || !scanner.safeCoordinate(fresh, hit)) {
                    return;
                }
                if (active != this || !current.canDispatch(clock.getAsLong(), hit.coordinate)
                        || !bounds.contains(hit.x, hit.y) || hit.x < 0 || hit.x >= screenW
                        || hit.y < 0 || hit.y >= screenH) {
                    return;
                }
                ShotFiles.Request shot = current.shot;
                if (shot == null && verifiable) {
                    shot = host.testShot(current.pkg);
                }
                if (!host.stillActive(current.pkg, windowId) || !host.canScan() || active != this) {
                    return;
                }
                long now = clock.getAsLong();
                if (current.canDispatch(now, hit.coordinate)) {
                    current.shot = shot;
                    tappedWindow = windowId;
                    dispatch(hit, now);
                }
            } finally {
                fresh.recycle();
            }
        }

        private void dispatch(SplashScanner.Target target, long now) {
            current.dispatched(now, target.coordinate);
            pending = target.coordinate ? null : target;
            if (pending != null) {
                // 即便系统未回调，也能在静态页面释放等待中的手势。
                scheduleCheck(SplashSession.CONFIRM_TIMEOUT_MS);
            }
            try {
                if (!host.dispatchTap(current.pkg, target.x, target.y, ok -> complete(target, ok))) {
                    cancelTap(target);
                    return;
                }
            } catch (RuntimeException failure) {
                cancelTap(target);
                throw failure;
            }
            Log.d(TAG, "gesture " + current.pkg + " at " + target.x + "," + target.y
                    + (current.policy.continuous ? " campusId=" + target.id : "")
                    + " coordinate=" + target.coordinate + " verify=" + !target.coordinate);
        }

        private void complete(SplashScanner.Target target, boolean success) {
            // 同包重开或同一轮已换目标时，旧回调也不能触发复查。
            if (active != this || pending != target || !current.busy()) {
                return;
            }
            if (!success || current.confirmationExpired(clock.getAsLong())) {
                cancelTap(target);
                return;
            }
            current.completed(true);
            scheduleCheck(FIRST_CHECK_MS);
        }

        private void cancelTap(SplashScanner.Target target) {
            current.cancelButton(target);
            handler.removeCallbacks(confirmProbe);
            pending = null;
        }
    }
}
