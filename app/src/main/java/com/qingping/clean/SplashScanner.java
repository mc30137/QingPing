package com.qingping.clean;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/** 每个会话复用规则与坐标解析结果。页面信息仅限当前轮，绝不缓存系统节点。 */
final class SplashScanner {
    static final class Target {
        final int x, y;
        final String id;
        final String keyword;
        final boolean coordinate;
        final int seconds;

        Target(int x, int y, String id, String keyword, boolean coordinate) {
            this(x, y, id, keyword, coordinate, -1);
        }

        Target(int x, int y, String id, String keyword, boolean coordinate, int seconds) {
            this.seconds = seconds;
            this.x = x;
            this.y = y;
            this.id = id;
            this.keyword = keyword;
            this.coordinate = coordinate;
        }

        boolean sameButton(Target other) {
            boolean same = id != null ? id.equals(other.id)
                    : keyword != null && keyword.equals(other.keyword);
            return same && near(other);
        }

        boolean near(Target other) {
            return Math.abs(x - other.x) < 48 && Math.abs(y - other.y) < 48;
        }
    }

    private final SplashSession session;
    // 只能在 IPC 之间检查时间，无法中断已在执行的系统调用。
    static final long SCAN_NS = 120_000_000L;
    private long scanStart;
    private int nextQuery;
    private int queries;

    int queries() {
        return queries;
    }

    private boolean exhausted() {
        if (clock.getAsLong() - scanStart >= SCAN_NS) {
            incomplete = true;
            return true;
        }
        return false;
    }
    private final LongSupplier clock;
    private long started;
    private long fallbackNs;

    long fallbackMs() {
        return fallbackNs / 1_000_000;
    }
    private final List<Rule> rules = new ArrayList<>();
    private final List<PointRule> points = new ArrayList<>();
    private long imageDelay = Long.MAX_VALUE;
    private final Rect nodeBounds = new Rect();

    private static final class PointRule {
        final boolean image;
        final long delay;
        final Target target;

        PointRule(boolean image, long delay, int x, int y) {
            this.image = image;
            this.delay = delay;
            this.target = new Target(x, y, null, null, true);
        }
    }
    private final int width, height;
    private int nodes, texts;
    private boolean incomplete;
    private boolean skipText;
    private boolean focused;
    private long elapsed;
    private long waitForKeywordUntil;
    private final List<Deferred> deferred = new ArrayList<>();

    private static final class Deferred {
        final String id, keyword;
        long delay;

        Deferred(String id, String keyword, long delay) {
            this.id = id;
            this.keyword = id == null ? keyword : null;
            this.delay = delay;
        }
    }

    // 只保存查询条件。到期重新读取控件和坐标，不能重放之前的点击。
    private void defer(String id, String keyword, long delay) {
        if (id == null) {
            if (keyword == null || keyword.isEmpty()) {
                return;
            }
            if (session.policy.keywords.contains(keyword)) {
                // 常用关键词本来就会重新查询。等待期间即使文字短暂消失，也不能改点坐标。
                waitForKeywordUntil = Math.max(waitForKeywordUntil, delay);
                return;
            }
        }
        for (Deferred d : deferred) {
            if (id != null ? id.equals(d.id) : keyword.equals(d.keyword)) {
                // 同一查询可能对应多个节点。先到期的规则不能被控件树的顺序推迟。
                d.delay = Math.min(d.delay, delay);
                return;
            }
        }
        if (deferred.size() < 12) {
            deferred.add(new Deferred(id, keyword, delay));
        }
    }

    private Target dueTarget(AccessibilityNodeInfo root) {
        for (int i = deferred.size() - 1; i >= 0; i--) {
            Deferred d = deferred.get(i);
            if (elapsed < d.delay) {
                continue;
            }
            if (exhausted()) {
                return null;
            }
            queries++;
            deferred.remove(i);
            Target hit = d.id != null ? first(root.findAccessibilityNodeInfosByViewId(d.id), null)
                    : first(root.findAccessibilityNodeInfosByText(d.keyword), d.keyword);
            if (hit != null) {
                return hit;
            }
        }
        return null;
    }

    SplashScanner(SplashSession session, List<Rule> rules, int width, int height) {
        this(session, rules, width, height, System::nanoTime);
    }

    SplashScanner(SplashSession session, List<Rule> source, int width, int height, LongSupplier clock) {
        this.session = session;
        this.width = width;
        this.height = height;
        this.clock = clock;
        for (Rule rule : source) {
            if (!rule.matchesPkg(session.pkg)) {
                continue;
            }
            if (rule.type == Rule.TYPE_TEXT || rule.type == Rule.TYPE_ID) {
                rules.add(rule);
            } else if (Rule.isCoordinate(rule.type)) {
                addPoint(rule);
            }
        }
    }

    private void addPoint(Rule rule) {
        int[] xy = Rule.parseXy(rule.value);
        if (xy == null) {
            return;
        }
        boolean image = rule.type == Rule.TYPE_IMG_AD_XY;
        if (image) {
            if (xy[0] > 1000 || xy[1] > 1000) {
                return;
            }
            imageDelay = Math.min(imageDelay, rule.delayMs);
            xy[0] = Math.min(width - 1, width * xy[0] / 1000);
            xy[1] = Math.min(height - 1, height * xy[1] / 1000);
        }
        points.add(new PointRule(image, rule.delayMs, xy[0], xy[1]));
    }

    int visitedNodes() {
        return nodes;
    }

    boolean incomplete() {
        return incomplete;
    }

    static boolean inputFocused(AccessibilityNodeInfo root) {
        AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
        if (focus == null) {
            return false;
        }
        try {
            return editable(focus);
        } finally {
            focus.recycle();
        }
    }

    private static boolean editable(AccessibilityNodeInfo node) {
        return node.isEditable() || String.valueOf(node.getClassName()).contains("EditText");
    }

    private void reset(long now) {
        elapsed = now - session.enter;
        nodes = texts = queries = 0;
        fallbackNs = 0;
        incomplete = skipText = focused = false;
    }

    enum Presence { PRESENT, MOVED, UNKNOWN, ABSENT }

    // 一次复查可能先按 ID、再按文字查询。两次查询的证据只在本轮有效。
    private static final class Verification {
        final Target expected;
        final int window;
        Presence missing = Presence.ABSENT;

        Verification(Target expected, int window) {
            this.expected = expected;
            this.window = window;
        }

        boolean matches(Target hit) {
            // 原本没有 ID 的控件突然获得 ID，也不能直接继承旧手势。
            return (expected.id != null || hit.id == null) && expected.sameButton(hit);
        }

        void note(AccessibilityNodeInfo node, Target hit) {
            if (!node.isVisibleToUser()) {
                return;
            }
            if (hit != null && !expected.near(hit)) {
                missing = Presence.MOVED;
            } else if (missing == Presence.ABSENT && (hit != null || expected.id == null
                    || expected.id.equals(node.getViewIdResourceName())
                    || RuleMatcher.strong(node.getText()) || RuleMatcher.strong(node.getContentDescription()))) {
                // 原 ID 仍在但控件不可点，或原文字仍在但 ID 已换，均不能当作消失。
                missing = Presence.UNKNOWN;
            }
        }
    }

    Presence recheck(AccessibilityNodeInfo root, long now, Target pending) {
        reset(now);
        if (pending.coordinate || (pending.id == null && (pending.keyword == null || pending.keyword.isEmpty()))) {
            return Presence.UNKNOWN;
        }
        Verification check = new Verification(pending, root.getWindowId());
        return lookup(root, check) != null ? Presence.PRESENT : check.missing;
    }

    Target find(AccessibilityNodeInfo root, long now) {
        return find(root, now, clock.getAsLong());
    }

    Target find(AccessibilityNodeInfo root, long now, long startNs) {
        reset(now);
        scanStart = startNs;
        Target hit;
        List<String> keys = session.policy.keywords;
        // 延迟条件和关键词一起轮转。慢查询耗尽预算后，下一轮从被中断的位置继续。
        for (int i = 0; i <= keys.size(); i++) {
            if (nextQuery == keys.size()) {
                hit = dueTarget(root);
                if (incomplete) {
                    return null;
                }
                nextQuery = 0;
            } else {
                if (exhausted()) {
                    return null;
                }
                String key = keys.get(nextQuery++);
                queries++;
                hit = first(root.findAccessibilityNodeInfosByText(key), key);
            }
            if (hit != null) {
                nextQuery = 0;
                return hit;
            }
        }
        nextQuery = 0;
        if (exhausted()) {
            return null;
        }
        // 迟到的悬浮广告继续按 ID 定向查询，不重复遍历整棵树。
        if (session.takeCloseQuery(now)) {
            for (String id : session.policy.closeIds) {
                if (exhausted()) {
                    return null;
                }
                queries++;
                hit = first(root.findAccessibilityNodeInfosByViewId(id), null);
                if (hit != null) {
                    return hit;
                }
            }
        }
        // 只做一遍树遍历。有延迟的图片规则等到可执行时才采样。
        if (exhausted()) {
            return null;
        }
        boolean traversed = (imageDelay == Long.MAX_VALUE || now - session.enter >= imageDelay)
                && session.takeFallback(now);
        if (traversed) {
            started = clock.getAsLong();
            hit = visit(root, 0);
            fallbackNs = clock.getAsLong() - started;
            if (started + fallbackNs - scanStart >= SCAN_NS) {
                incomplete = true;
            }
            if (focused) {
                return null;
            }
            if (hit != null) {
                return hit;
            }
        }
        if (!allowsCoordinate()) {
            return null;
        }
        Rect bounds = new Rect();
        root.getBoundsInScreen(bounds);
        boolean imagePage = traversed && nodes <= 60 && texts <= 8
                && bounds.width() >= width * 0.85f && bounds.height() >= height * 0.85f;
        for (PointRule point : points) {
            if (now - session.enter >= point.delay && (!point.image || imagePage)
                    && bounds.contains(point.target.x, point.target.y)) {
                return point.target;
            }
        }
        return null;
    }

    // 复查失败时放弃本轮。用最新中心点，避免倒计时或布局变化后点到旧位置。
    Target verify(AccessibilityNodeInfo root, Target target) {
        return lookup(root, new Verification(target, root.getWindowId()));
    }

    private Target lookup(AccessibilityNodeInfo root, Verification check) {
        Target target = check.expected;
        if (target.id != null) {
            queries++;
            Target byId = first(root.findAccessibilityNodeInfosByViewId(target.id), null, check);
            if (byId != null) {
                return new Target(byId.x, byId.y, byId.id, target.keyword, false, byId.seconds);
            }
        }
        if (target.keyword != null && !target.keyword.isEmpty()) {
            queries++;
            return first(root.findAccessibilityNodeInfosByText(target.keyword), target.keyword, check);
        }
        return null;
    }

    private boolean allowsCoordinate() {
        return !points.isEmpty() && deferred.isEmpty() && elapsed >= waitForKeywordUntil
                && session.allowsCoordinate() && !skipText && !focused && !incomplete
                && elapsed <= WindowTracker.SPLASH_MS;
    }

    boolean safeCoordinate(AccessibilityNodeInfo root, Target target) {
        if (!target.coordinate || !allowsCoordinate()) {
            return false;
        }
        for (String key : session.policy.keywords) {
            if (exhausted()) {
                return false;
            }
            queries++;
            if (first(root.findAccessibilityNodeInfosByText(key), key) != null || skipText) {
                return false;
            }
        }
        return !exhausted();
    }

    private Target first(List<AccessibilityNodeInfo> found, String keyword) {
        return first(found, keyword, null);
    }

    private Target first(List<AccessibilityNodeInfo> found, String keyword, Verification check) {
        if (found == null) {
            throw new IllegalStateException("missing query result");
        }
        try {
            for (AccessibilityNodeInfo node : found) {
                if (check != null && (check.window < 0 || node.getWindowId() != check.window)) {
                    check.missing = Presence.UNKNOWN;
                    continue;
                }
                if (node.isVisibleToUser() && keyword != null && !"关闭".equals(keyword)) {
                    skipText = true;
                }
                Target hit = match(node, keyword);
                if (hit != null && (check == null || check.matches(hit))) {
                    return hit;
                }
                if (check != null) {
                    check.note(node, hit);
                }
            }
            return null;
        } finally {
            for (AccessibilityNodeInfo node : found) {
                node.recycle();
            }
        }
    }

    private Target match(AccessibilityNodeInfo node, String keyword) {
        if (!node.isVisibleToUser() || !session.pkg.equals(String.valueOf(node.getPackageName()))) {
            return null;
        }
        Rect r = nodeBounds;
        node.getBoundsInScreen(r);
        if (r.isEmpty() || r.width() > width * 0.6f || r.height() > height * 0.3f) {
            return null;
        }
        String id = node.getViewIdResourceName();
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        long delay = session.policy.matchDelay(rules, session.pkg, node, r.top / (float) height);
        if (delay == Long.MAX_VALUE) {
            return null;
        }
        if (id != null && !id.contains(":id/")) {
            id = null;
        }
        if (keyword == null && id == null) {
            CharSequence label = text == null || text.length() == 0 ? desc : text;
            keyword = label == null ? null : label.toString();
            // 自定义倒计时只用稳定前缀定位，仍需完整规则验证。
            if (keyword != null) {
                int end = keyword.length();
                while (end > 0 && Character.isDigit(keyword.charAt(end - 1))) {
                    end--;
                }
                if (end >= 2 && end < keyword.length()) {
                    keyword = keyword.substring(0, end).trim();
                }
            }
        }
        if (elapsed < delay) {
            defer(id, keyword, delay);
            skipText = true;
            return null;
        }
        int x = session.policy.tapX(r, id, text, desc);
        int seconds = session.policy == CampusAdPolicy.INSTANCE && CampusAdPolicy.COUNTDOWN.equals(id)
                ? CampusAdPolicy.seconds(r, text, desc) : -1;
        Target match = new Target(x, r.centerY(), id, keyword, false, seconds);
        return session.suppressed(match) ? null : match;
    }

    private Target visit(AccessibilityNodeInfo node, int depth) {
        nodes++;
        if (node.isFocused() && editable(node)) {
            focused = true;
            return null;
        }
        if ((node.getText() != null && node.getText().length() > 0)
                || (node.getContentDescription() != null && node.getContentDescription().length() > 0)) {
            texts++;
        }
        Target hit = match(node, null);
        if (hit != null) {
            return hit;
        }
        int count = node.getChildCount();
        for (int i = 0; i < count && !focused; i++) {
            if (depth >= 18 || nodes >= 120 || exhausted()) {
                incomplete = true;
                return null;
            }
            AccessibilityNodeInfo child = node.getChild(i);
            if (child == null) {
                incomplete = true;
                continue;
            }
            try {
                hit = visit(child, depth + 1);
                if (hit != null) {
                    return hit;
                }
            } finally {
                child.recycle();
            }
        }
        return null;
    }
}
