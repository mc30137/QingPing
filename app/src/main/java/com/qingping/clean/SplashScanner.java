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
    static final long FALLBACK_NS = 120_000_000L;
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
    private Target suppressed;
    private Target verifying;

    void suppress(Target target) {
        // 四次仍未消失的按钮在当前会话内不再重试，其他广告仍可处理。
        suppressed = target;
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

    Target find(AccessibilityNodeInfo root, long now, Target pending) {
        nodes = texts = 0;
        fallbackNs = 0;
        incomplete = skipText = focused = false;
        // 插屏消失后可能立即露出下一条横幅。仅复查原按钮，避免把第二条当成失败。
        if (session.special && pending != null) {
            return verify(root, pending);
        }
        // ID 命中必须复查完整 ID。只查快速关键词会把仍在的图标误判为消失。
        Target hit = null;
        if (pending != null && pending.id != null) {
            hit = first(root.findAccessibilityNodeInfosByViewId(pending.id), null);
        }
        if (hit == null && pending != null && pending.keyword != null) {
            hit = first(root.findAccessibilityNodeInfosByText(pending.keyword), pending.keyword);
        }
        for (String key : session.special ? EXTRA : QUICK) {
            if (hit != null) {
                return hit;
            }
            if (pending == null || !key.equals(pending.keyword)) {
                hit = first(root.findAccessibilityNodeInfosByText(key), key);
            }
        }
        if (hit != null || pending != null) {
            return hit;
        }
        // 只做一遍树遍历。有延迟的图片规则等到可执行时才采样。
        boolean traversed = (imageDelay == Long.MAX_VALUE || now - session.enter >= imageDelay)
                && session.takeFallback(now);
        if (traversed) {
            if (session.special) {
                for (String id : CAMPUS_CLOSE_IDS) {
                    hit = first(root.findAccessibilityNodeInfosByViewId(id), null);
                    if (hit != null) {
                        return hit;
                    }
                }
            }
            started = clock.getAsLong();
            hit = visit(root, 0);
            fallbackNs = clock.getAsLong() - started;
            if (fallbackNs >= FALLBACK_NS) {
                incomplete = true;
            }
            if (focused) {
                return null;
            }
            if (hit != null) {
                return hit;
            }
        }
        if (points.isEmpty() || !session.allowsCoordinate() || skipText || incomplete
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
        verifying = target;
        try {
            return lookup(root, target);
        } finally {
            verifying = null;
        }
    }

    private Target lookup(AccessibilityNodeInfo root, Target target) {
        if (target.id != null) {
            Target byId = first(root.findAccessibilityNodeInfosByViewId(target.id), null);
            if (byId != null && target.sameButton(byId)) {
                return new Target(byId.x, byId.y, byId.id, target.keyword, false);
            }
        }
        if (target.keyword != null && !target.keyword.isEmpty()) {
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
        if (!RuleMatcher.matches(rules, session.pkg, session.special, r.top / (float) height,
                text, desc, id)) {
            return null;
        }
        if (id != null && !id.contains(":id/")) {
            id = null;
        }
        if (keyword == null && id == null) {
            CharSequence label = text == null || text.length() == 0 ? desc : text;
            keyword = label == null ? null : label.toString();
        }
        Target match = new Target(r.centerX(), r.centerY(), id, keyword, false);
        return suppressed != null && suppressed.sameButton(match) ? null : match;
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
            if (depth >= 18 || nodes >= (session.special ? 200 : 120)
                    || clock.getAsLong() - started >= FALLBACK_NS) {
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
