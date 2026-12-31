package com.qingping.clean;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.function.Consumer;

/** 只读扫描策略。每轮的计时、失败记录和手势状态由 SplashSession 独占。 */
class SplashPolicy {
    private static final SplashPolicy DEFAULT = new SplashPolicy(
            Arrays.asList("跳过", "skip", "关闭"), Collections.emptyList(), false);

    final List<String> keywords;
    final List<String> closeIds;
    final boolean continuous;

    SplashPolicy(List<String> keywords, List<String> closeIds, boolean continuous) {
        this.keywords = Collections.unmodifiableList(keywords);
        this.closeIds = Collections.unmodifiableList(closeIds);
        this.continuous = continuous;
    }

    static SplashPolicy forPackage(String pkg, boolean enhanced) {
        return enhanced && Rule.SPECIAL_PKG.equals(pkg) ? CampusAdPolicy.INSTANCE : DEFAULT;
    }

    // 一次同步查询持有一份所有权表。根/事件源由调用方管理，别名只释放一次。
    static final class Nodes implements AutoCloseable {
        static final int LIMIT = 120;
        private final AccessibilityNodeInfo borrowed;
        private final Consumer<AccessibilityNodeInfo> release;
        private final IdentityHashMap<AccessibilityNodeInfo, Boolean> owned = new IdentityHashMap<>();
        private int results;

        Nodes(AccessibilityNodeInfo borrowed) {
            this(borrowed, AccessibilityNodeInfo::recycle);
        }

        Nodes(AccessibilityNodeInfo borrowed, Consumer<AccessibilityNodeInfo> release) {
            this.borrowed = borrowed;
            this.release = release;
        }

        AccessibilityNodeInfo own(AccessibilityNodeInfo node) {
            if (node != null && node != borrowed) owned.put(node, Boolean.TRUE);
            return node;
        }

        void collect(List<AccessibilityNodeInfo> list) {
            if (list == null) throw new IllegalStateException("missing query result");
            // 即使查询超限也要接管并释放系统已经返回的整批节点。
            boolean invalid = false;
            for (AccessibilityNodeInfo node : list) {
                if (own(node) == null || ++results > LIMIT) invalid = true;
            }
            if (invalid) throw new IllegalStateException("invalid or oversized query result");
        }

        @Override
        public void close() {
            for (AccessibilityNodeInfo node : owned.keySet()) {
                try {
                    release.accept(node);
                } catch (RuntimeException ignored) {
                    // 个别 ROM 节点已失效，仍须清理其余节点。
                }
            }
            owned.clear();
        }
    }

    final long matchDelay(List<Rule> rules, String pkg, AccessibilityNodeInfo node, float top) {
        if (node == null) return Long.MAX_VALUE;
        try (Nodes nodes = new Nodes(node)) {
            if (pkg == null || !pkg.equals(String.valueOf(node.getPackageName()))) return Long.MAX_VALUE;
            return matchDelay(rules, pkg, node, top, nodes, new RuleMatcher.Labels(
                    node.getText(), node.getContentDescription(), node.getViewIdResourceName()));
        } catch (RuntimeException | StackOverflowError unreadable) {
            return Long.MAX_VALUE;
        }
    }

    long matchDelay(List<Rule> rules, String pkg, AccessibilityNodeInfo node, float top, Nodes nodes,
                    RuleMatcher.Labels labels) {
        return RuleMatcher.earliestDelay(rules, pkg, top, labels);
    }

    int tapX(Rect bounds, String id, CharSequence text, CharSequence desc) {
        return validBounds(bounds) ? bounds.left + bounds.width() / 2 : -1;
    }

    static boolean validBounds(Rect bounds) {
        return bounds != null && bounds.left >= 0 && bounds.top >= 0
                && bounds.right > bounds.left && bounds.bottom > bounds.top;
    }

    long scanInterval(long age) {
        return age < 3000 ? 120 : 240;
    }

    long nextLatePoll(long age) {
        return -1;
    }

    long closeQueryInterval() {
        return 0;
    }

    long cooldown() {
        return 3000;
    }
}
