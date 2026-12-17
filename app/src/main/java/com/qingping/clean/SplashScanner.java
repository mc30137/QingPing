package com.qingping.clean;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/** 每轮扫描只返回候选位置，不执行手势，不跨轮缓存页面复杂度。 */
final class SplashScanner {
    private static final String[] QUICK = {"跳过", "skip", "关闭"};
    private static final String[] EXTRA = {"跳过", "skip", "关闭", "×", "✕", "close"};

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
    private final List<Rule> rules;
    private final int width, height;
    private int nodes, texts;
    private boolean incomplete;
    private boolean skipText;
    private boolean focused;

    SplashScanner(SplashSession session, List<Rule> rules, int width, int height) {
        this.session = session;
        this.rules = rules;
        this.width = width;
        this.height = height;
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
        long earliestImage = Long.MAX_VALUE;
        for (Rule rule : rules) {
            if (rule.type == Rule.TYPE_IMG_AD_XY && rule.matchesPkg(session.pkg)) {
                earliestImage = Math.min(earliestImage, rule.delayMs);
            }
        }
        boolean traversed = (earliestImage == Long.MAX_VALUE || now - session.enter >= earliestImage)
                && session.takeFallback(now);
        if (traversed) {
            hit = visit(root, 0);
            if (focused) {
                return null;
            }
            if (hit != null) {
                return hit;
            }
        }
        if (!session.allowsCoordinate() || skipText || incomplete) {
            return null;
        }
        Rect bounds = new Rect();
        root.getBoundsInScreen(bounds);
        boolean imagePage = traversed && nodes <= 60 && texts <= 8
                && bounds.width() >= width * 0.85f && bounds.height() >= height * 0.85f;
        for (Rule rule : rules) {
            if (!Rule.isCoordinate(rule.type) || !rule.matchesPkg(session.pkg)
                    || now - session.enter < rule.delayMs) {
                continue;
            }
            int[] xy = Rule.parseXy(rule.value);
            if (xy == null) {
                continue;
            }
            if (rule.type == Rule.TYPE_IMG_AD_XY) {
                if (!imagePage || xy[0] > 1000 || xy[1] > 1000) {
                    continue;
                }
                xy[0] = Math.min(width - 1, width * xy[0] / 1000);
                xy[1] = Math.min(height - 1, height * xy[1] / 1000);
            }
            if (bounds.contains(xy[0], xy[1])) {
                return new Target(xy[0], xy[1], null, null, true);
            }
        }
        return null;
    }

    // 复查失败时放弃本轮。用最新中心点，避免倒计时或布局变化后点到旧位置。
    Target verify(AccessibilityNodeInfo root, Target target) {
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
                if (hit != null) {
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
        Rect r = new Rect();
        node.getBoundsInScreen(r);
        if (r.isEmpty() || r.width() > width * 0.6f || r.height() > height * 0.3f) {
            return null;
        }
        String id = node.getViewIdResourceName();
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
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
        return new Target(r.centerX(), r.centerY(), id, keyword, false);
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
            if (depth >= 18 || nodes >= (session.special ? 200 : 120)) {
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
