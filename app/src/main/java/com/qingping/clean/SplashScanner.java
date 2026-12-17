package com.qingping.clean;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/** 每个会话复用规则与坐标解析结果。页面信息仅限当前轮，绝不缓存系统节点。 */
final class SplashScanner {
    private static final String[] QUICK = {"跳过", "skip", "关闭"};
    private static final String[] EXTRA = {"跳过", "skip", "关闭", "×", "✕", "close"};

    private static final String[] CAMPUS_CLOSE_IDS = {
            Rule.SPECIAL_PKG + ":id/tianmu_suspend_iv_close",
            Rule.SPECIAL_PKG + ":id/ad_close"
    };

    static final class Target {
        final int x, y;
        final String id;
        final String keyword;
        final boolean coordinate;

        Target(int x, int y, String id, String keyword, boolean coordinate) {
            this.x = x;
            this.y = y;
            this.id = id;
            this.keyword = keyword;
            this.coordinate = coordinate;
        }

        boolean sameButton(Target other) {
            boolean same = id != null ? id.equals(other.id)
                    : keyword != null && keyword.equals(other.keyword);
            return same && Math.abs(x - other.x) < 48 && Math.abs(y - other.y) < 48;
        }
    }

    private final SplashSession session;
    // 只能在 IPC 之间检查时间，无法中断已在执行的系统调用。
    static final long SCAN_NS = 120_000_000L;
    private long scanStart;
    private int nextKey;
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
    private Target verifying;
    private long elapsed;
    private boolean uncertain, moved;
    private final List<Deferred> deferred = new ArrayList<>();

    private static final class Deferred {
        final String id, keyword;
        final long delay;

        Deferred(String id, String keyword, long delay) {
            this.id = id;
            this.keyword = keyword;
            this.delay = delay;
        }
    }

    // 只保存查询条件。到期重新读取控件和坐标，不能重放之前的点击。
    private void defer(String id, String keyword, long delay) {
        if (id == null && (keyword == null || keyword.isEmpty())) {
            return;
        }
        for (Deferred d : deferred) {
            if (id != null ? id.equals(d.id) : keyword.equals(d.keyword)) {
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

    static boolean campusAdSource(AccessibilityNodeInfo source) {
        AccessibilityNodeInfo node = source;
        try {
            for (int depth = 0; depth < 4 && node != null; depth++) {
                if (!Rule.SPECIAL_PKG.equals(String.valueOf(node.getPackageName()))) {
                    return false;
                }
                String id = node.getViewIdResourceName();
                if (id != null && (id.endsWith("/home_banner") || id.endsWith("/iv_banner")
                        || id.endsWith("/home_ad") || id.contains("/tianmu_")
                        || id.contains("/ad_") || id.contains("_ad_container")
                        || id.contains("/tt_splash") || id.contains("/gdt_"))) {
                    return true;
                }
                if ("广告".contentEquals(String.valueOf(node.getText()))
                        || "广告".contentEquals(String.valueOf(node.getContentDescription()))) {
                    return true;
                }
                AccessibilityNodeInfo parent = node.getParent();
                if (node != source) {
                    node.recycle();
                }
                node = parent;
            }
            return false;
        } finally {
            if (node != null && node != source) {
                node.recycle();
            }
        }
    }

    private static boolean adContext(AccessibilityNodeInfo node) {
        if (campusAdSource(node)) {
            return true;
        }
        AccessibilityNodeInfo parent = node.getParent();
        if (parent == null) {
            return false;
        }
        try {
            List<AccessibilityNodeInfo> labels = parent.findAccessibilityNodeInfosByText("广告");
            if (labels == null) {
                return false;
            }
            try {
                for (AccessibilityNodeInfo label : labels) {
                    if (label.isVisibleToUser() && ("广告".equals(String.valueOf(label.getText()))
                            || "广告".equals(String.valueOf(label.getContentDescription())))) {
                        return true;
                    }
                }
            } finally {
                for (AccessibilityNodeInfo label : labels) {
                    label.recycle();
                }
            }
            return false;
        } finally {
            parent.recycle();
        }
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

    Presence recheck(AccessibilityNodeInfo root, long now, Target pending) {
        reset(now);
        if (pending.coordinate || (pending.id == null && (pending.keyword == null || pending.keyword.isEmpty()))) {
            return Presence.UNKNOWN;
        }
        if (verify(root, pending) != null) {
            return Presence.PRESENT;
        }
        if (moved) {
            return Presence.MOVED;
        }
        return uncertain ? Presence.UNKNOWN : Presence.ABSENT;
    }

    Target find(AccessibilityNodeInfo root, long now) {
        return find(root, now, clock.getAsLong());
    }

    Target find(AccessibilityNodeInfo root, long now, long startNs) {
        reset(now);
        scanStart = startNs;
        Target hit;
        String[] keys = session.special ? EXTRA : QUICK;
        for (int i = 0; i < keys.length; i++) {
            if (exhausted()) {
                return null;
            }
            String key = keys[nextKey];
            nextKey = (nextKey + 1) % keys.length;
            queries++;
            hit = first(root.findAccessibilityNodeInfosByText(key), key);
            if (hit != null) {
                nextKey = 0;
                return hit;
            }
        }
        nextKey = 0;
        hit = dueTarget(root);
        if (hit != null || exhausted()) {
            return hit;
        }
        // 迟到的悬浮广告继续按 ID 定向查询，不重复遍历整棵树。
        if (session.takeCampusQuery(now)) {
            for (String id : CAMPUS_CLOSE_IDS) {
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
        if (points.isEmpty() || !deferred.isEmpty() || !session.allowsCoordinate() || skipText || incomplete
                || now - session.enter > WindowTracker.SPLASH_MS) {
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
        moved = uncertain = false;
        verifying = target;
        try {
            return lookup(root, target);
        } finally {
            verifying = null;
        }
    }

    private Target lookup(AccessibilityNodeInfo root, Target target) {
        if (target.id != null) {
            queries++;
            Target byId = first(root.findAccessibilityNodeInfosByViewId(target.id), null);
            if (byId != null && target.sameButton(byId)) {
                return new Target(byId.x, byId.y, byId.id, target.keyword, false);
            }
        }
        if (target.keyword != null && !target.keyword.isEmpty()) {
            queries++;
            Target byText = first(root.findAccessibilityNodeInfosByText(target.keyword), target.keyword);
            return byText != null && target.sameButton(byText) ? byText : null;
        }
        return null;
    }

    boolean safeCoordinate(AccessibilityNodeInfo root, Target target) {
        if (!target.coordinate || !session.allowsCoordinate()) {
            return false;
        }
        for (String key : session.special ? EXTRA : QUICK) {
            if (first(root.findAccessibilityNodeInfosByText(key), key) != null || skipText) {
                return false;
            }
        }
        return true;
    }

    private Target first(List<AccessibilityNodeInfo> found, String keyword) {
        if (found == null) {
            throw new IllegalStateException("missing query result");
        }
        try {
            for (AccessibilityNodeInfo node : found) {
                if (node.isVisibleToUser() && keyword != null && !"关闭".equals(keyword)) {
                    skipText = true;
                }
                Target hit = match(node, keyword);
                if (hit != null && (verifying == null || verifying.sameButton(hit))) {
                    return hit;
                }
                // 直查能看到原 ID，或无 ID 按钮的原文字，但已不能安全按原位置操作。
                if (verifying != null && node.isVisibleToUser()
                        && (verifying.id == null || verifying.id.equals(node.getViewIdResourceName()))) {
                    uncertain = true;
                    if (hit != null) {
                        moved = true;
                    }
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
        if (session.special && (RuleMatcher.campusClose(text) || RuleMatcher.campusClose(desc))) {
            boolean explicit = String.valueOf(text).contains("广告") || String.valueOf(desc).contains("广告")
                    || "close ad".equalsIgnoreCase(String.valueOf(text))
                    || "close ad".equalsIgnoreCase(String.valueOf(desc))
                    || RuleMatcher.campusCloseId(id);
            if (!explicit && !adContext(node)) {
                return null;
            }
        }
        long delay = RuleMatcher.earliestDelay(rules, session.pkg, session.special, r.top / (float) height,
                text, desc, id);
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
        Target match = new Target(r.centerX(), r.centerY(), id, keyword, false);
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
