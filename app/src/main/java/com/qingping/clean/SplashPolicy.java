package com.qingping.clean;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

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

    long matchDelay(List<Rule> rules, String pkg, AccessibilityNodeInfo node, float top) {
        return RuleMatcher.earliestDelay(rules, pkg, top, node.getText(), node.getContentDescription(),
                node.getViewIdResourceName());
    }

    int tapX(Rect bounds, String id, CharSequence text, CharSequence desc) {
        return bounds.centerX();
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
