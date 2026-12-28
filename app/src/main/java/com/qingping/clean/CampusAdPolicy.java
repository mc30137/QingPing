package com.qingping.clean;

import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 运动世界校园的节点特征和长驻扫描参数。广告主体只提供上下文，不能作为点击目标。 */
final class CampusAdPolicy extends SplashPolicy {
    static final CampusAdPolicy INSTANCE = new CampusAdPolicy();
    static final String COUNTDOWN = Rule.SPECIAL_PKG + ":id/tev_countdown";
    static final String AD_CLOSE = Rule.SPECIAL_PKG + ":id/ad_close";
    static final long SETTLE_MS = 650;
    private static final Pattern TIMER = Pattern.compile("([0-9]{1,2})\\s*[sS秒]?\\s*\\|\\s*跳过");

    static int seconds(Rect bounds, CharSequence text, CharSequence desc) {
        CharSequence label = text != null && text.length() > 0 ? text : desc;
        if (bounds.width() < 2 * bounds.height() || !splitSkip(label)) return -1;
        Matcher m = TIMER.matcher(label);
        return m.matches() ? Integer.parseInt(m.group(1)) : -1;
    }
    private static final long ACTIVE_POLL_MS = 60_000;

    private CampusAdPolicy() {
        super(Arrays.asList("跳过", "skip", "关闭", "×", "✕", "close"),
                Arrays.asList(Rule.SPECIAL_PKG + ":id/tianmu_suspend_iv_close",
                        AD_CLOSE), true);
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

    static boolean needsSettle(String id) {
        return AD_CLOSE.equals(id);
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

    @Override
    int tapX(Rect bounds, String id, CharSequence text, CharSequence desc) {
        // 校园 7.3.30 的「4S | 跳过」共用一个节点，整块中心在分隔线上。
        if (COUNTDOWN.equals(id)
                && bounds.width() >= 2 * bounds.height()
                && splitSkip(text != null && text.length() > 0 ? text : desc)) {
            return bounds.centerX() + bounds.width() / 4;
        }
        return bounds.centerX();
    }

    private static boolean splitSkip(CharSequence label) {
        if (!RuleMatcher.strong(label)) return false;
        String value = label.toString();
        return value.indexOf('|') > 0 && value.endsWith("跳过");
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
