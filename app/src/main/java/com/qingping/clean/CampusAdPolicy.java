package com.qingping.clean;

import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/** 运动世界校园的节点特征和长驻扫描参数。广告主体只提供上下文，不能作为点击目标。 */
final class CampusAdPolicy extends SplashPolicy {
    static final CampusAdPolicy INSTANCE = new CampusAdPolicy();
    private static final long ACTIVE_POLL_MS = 60_000;

    private CampusAdPolicy() {
        super(Arrays.asList("跳过", "skip", "关闭", "×", "✕", "close"),
                Arrays.asList(Rule.SPECIAL_PKG + ":id/tianmu_suspend_iv_close",
                        Rule.SPECIAL_PKG + ":id/ad_close"), true);
    }

    @Override
    long scanInterval(long age) {
        if (age < WindowTracker.SPLASH_MS) {
            return super.scanInterval(age);
        }
        return age < ACTIVE_POLL_MS ? 500 : 800;
    }

    @Override
    long nextLatePoll(long age) {
        return age < ACTIVE_POLL_MS ? 1500 : -1;
    }

    @Override
    long closeQueryInterval() {
        return 1500;
    }

    @Override
    long cooldown() {
        return 600;
    }

    static boolean isLogin(String pkg, CharSequence cls) {
        return Rule.SPECIAL_PKG.equals(pkg) && cls != null && cls.toString().contains("LoginActivity");
    }

    @Override
    long matchDelay(List<Rule> rules, String pkg, AccessibilityNodeInfo node, float top) {
        if (!Rule.SPECIAL_PKG.equals(pkg) || !belongsToCampus(node)) {
            return Long.MAX_VALUE;
        }
        String id = node.getViewIdResourceName();
        if (isAdBody(id)) {
            return Long.MAX_VALUE;
        }
        CharSequence text = node.getText();
        CharSequence desc = node.getContentDescription();
        if (isCloseId(id)) {
            return 0;
        }
        if (closeLabel(text) || closeLabel(desc)) {
            boolean explicit = String.valueOf(text).contains("广告") || String.valueOf(desc).contains("广告")
                    || "close ad".equalsIgnoreCase(String.valueOf(text))
                    || "close ad".equalsIgnoreCase(String.valueOf(desc));
            return explicit || adContext(node) ? 0 : Long.MAX_VALUE;
        }
        if (RuleMatcher.strong(text) || RuleMatcher.strong(desc)) {
            return 0;
        }
        return RuleMatcher.ruleDelay(rules, pkg, text, desc, id);
    }

    static boolean isCloseId(String id) {
        return id != null && closeWords(RuleMatcher.words(id.substring(id.indexOf('/') + 1)));
    }

    private static boolean closeWords(String w) {
        return w.contains("_ad_close_") || w.contains("_close_ad_")
                || w.contains("_banner_close_") || w.contains("_close_banner_")
                || w.contains("_splash_close_") || w.contains("_close_splash_")
                || w.contains("_interstitial_close_") || w.contains("_ad_dismiss_")
                || (w.startsWith("_tianmu_") && w.endsWith("_close_"));
    }

    private static boolean closeLabel(CharSequence label) {
        if (label == null) {
            return false;
        }
        String value = label.toString().trim().toLowerCase(Locale.ROOT);
        return value.equals("关闭") || value.equals("close") || value.equals("×")
                || value.equals("✕") || value.equals("✖") || value.equals("关闭广告")
                || value.equals("关闭此广告") || value.equals("广告关闭") || value.equals("close ad");
    }

    private static boolean belongsToCampus(AccessibilityNodeInfo node) {
        return Rule.SPECIAL_PKG.equals(String.valueOf(node.getPackageName()));
    }

    private static boolean isAdBody(String id) {
        return id != null && (id.endsWith("/home_banner") || id.endsWith("/iv_banner")
                || id.endsWith("/home_ad") || id.endsWith("/tianmu_suspend_iv_pic")
                || id.endsWith("/tianmu_suspend_rl_container"));
    }

    static boolean isAdSource(AccessibilityNodeInfo source) {
        AccessibilityNodeInfo node = source;
        try {
            for (int depth = 0; depth < 4 && node != null; depth++) {
                if (!belongsToCampus(node)) {
                    return false;
                }
                String id = node.getViewIdResourceName();
                if (id != null && (isAdBody(id) || id.contains("/tianmu_")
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
        if (isAdSource(node)) {
            return true;
        }
        AccessibilityNodeInfo parent = node.getParent();
        if (parent == null) {
            return false;
        }
        try {
            if (!belongsToCampus(parent)) {
                return false;
            }
            List<AccessibilityNodeInfo> labels = parent.findAccessibilityNodeInfosByText("广告");
            if (labels == null) {
                return false;
            }
            try {
                for (AccessibilityNodeInfo label : labels) {
                    if (belongsToCampus(label) && label.isVisibleToUser()
                            && ("广告".equals(String.valueOf(label.getText()))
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
}
