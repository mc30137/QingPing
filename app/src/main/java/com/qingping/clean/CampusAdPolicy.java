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
        if (!validBounds(bounds) || bounds.width() < 2L * bounds.height()) return -1;
        String label = RuleMatcher.label(text);
        if (text != null && label == null) return -1;
        if (label == null || label.isEmpty()) label = RuleMatcher.label(desc);
        if (!RuleMatcher.strong(label)) return -1;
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
        String name = BlockEngine.classText(cls);
        return Rule.SPECIAL_PKG.equals(pkg) && name != null
                && name.toLowerCase(Locale.ROOT).contains("loginactivity");
    }

    static boolean needsSettle(String id) {
        return AD_CLOSE.equals(id);
    }

    @Override
    long matchDelay(List<Rule> rules, String pkg, AccessibilityNodeInfo node, float top, Nodes nodes,
                    RuleMatcher.Labels labels) {
        if (!(top >= 0 && top <= 1) || !Rule.SPECIAL_PKG.equals(pkg) || labels.unsafe) {
            return Long.MAX_VALUE;
        }
        String id = labels.id;
        if (id != null && !id.isEmpty() && (campusId(id) == null || isAdBody(id))) {
            return Long.MAX_VALUE;
        }
        String text = labels.text;
        String desc = labels.desc;
        if (isCloseId(id)) {
            return 0;
        }
        if (closeLabel(text) || closeLabel(desc)) {
            boolean explicit = String.valueOf(text).contains("广告") || String.valueOf(desc).contains("广告")
                    || "close ad".equalsIgnoreCase(String.valueOf(text))
                    || "close ad".equalsIgnoreCase(String.valueOf(desc));
            return explicit || adContext(node, nodes) ? 0 : Long.MAX_VALUE;
        }
        if (RuleMatcher.strong(text) || RuleMatcher.strong(desc)) {
            return 0;
        }
        return RuleMatcher.ruleDelay(rules, pkg, labels, false);
    }

    @Override
    int tapX(Rect bounds, String id, CharSequence text, CharSequence desc) {
        // 校园 7.3.30 的「4S | 跳过」共用一个节点，整块中心在分隔线上。
        int center = super.tapX(bounds, id, text, desc);
        if (COUNTDOWN.equals(id) && seconds(bounds, text, desc) >= 0) {
            return center + bounds.width() / 4;
        }
        return center;
    }

    private static final String PREFIX = Rule.SPECIAL_PKG + ":id/";

    private static String campusId(String id) {
        if (id == null || id.length() > 4096) return null;
        String part = id.startsWith(PREFIX) ? id.substring(PREFIX.length()) : id;
        if (part.isEmpty()) return null;
        for (int i = 0; i < part.length(); i++) {
            char c = part.charAt(i);
            if (!(c == '_' || c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z'
                    || c >= '0' && c <= '9')) return null;
        }
        return part;
    }

    static boolean isCloseId(String id) {
        String part = campusId(id);
        return part != null && !RuleMatcher.unsafeId(part) && closeWords(RuleMatcher.words(part));
    }

    private static boolean closeWords(String w) {
        return w.contains("_ad_close_") || w.contains("_close_ad_")
                || w.contains("_banner_close_") || w.contains("_close_banner_")
                || w.contains("_splash_close_") || w.contains("_close_splash_")
                || w.contains("_interstitial_close_") || w.contains("_ad_dismiss_")
                || w.equals("_tianmu_suspend_iv_close_");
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
        String part = campusId(id);
        return "home_banner".equals(part) || "iv_banner".equals(part)
                || "home_ad".equals(part) || "tianmu_suspend_iv_pic".equals(part)
                || "tianmu_suspend_rl_container".equals(part);
    }

    static boolean isAdSource(AccessibilityNodeInfo source) {
        try (Nodes nodes = new Nodes(source)) {
            return isAdSource(source, nodes);
        } catch (RuntimeException | StackOverflowError unreadable) {
            return false;
        }
    }

    private static boolean adLabel(AccessibilityNodeInfo node) {
        return "广告".equals(RuleMatcher.label(node.getText()))
                || "广告".equals(RuleMatcher.label(node.getContentDescription()));
    }

    private static boolean isAdSource(AccessibilityNodeInfo source, Nodes nodes) {
        AccessibilityNodeInfo node = source;
        for (int depth = 0; depth < 4 && node != null; depth++) {
            if (!belongsToCampus(node) || node.getWindowId() != source.getWindowId()) return false;
            String id = node.getViewIdResourceName();
            String part = campusId(id);
            if (RuleMatcher.unsafeId(part)) return false;
            if (part != null && (isAdBody(id) || part.startsWith("tianmu_")
                    || part.startsWith("ad_") || part.endsWith("_ad_container")
                    || part.equals("tt_splash") || part.startsWith("tt_splash_")
                    || part.startsWith("gdt_"))) return true;
            if (adLabel(node)) return true;
            if (depth < 3) node = nodes.own(node.getParent());
        }
        return false;
    }

    private static boolean adContext(AccessibilityNodeInfo node, Nodes nodes) {
        if (isAdSource(node, nodes)) return true;
        AccessibilityNodeInfo parent = nodes.own(node.getParent());
        if (parent == null || parent == node || !belongsToCampus(parent)
                || parent.getWindowId() != node.getWindowId()) return false;
        List<AccessibilityNodeInfo> labels = parent.findAccessibilityNodeInfosByText("广告");
        nodes.collect(labels);
        for (AccessibilityNodeInfo label : labels) {
            if (belongsToCampus(label) && label.getWindowId() == node.getWindowId()
                    && label.isVisibleToUser() && adLabel(label)) return true;
        }
        return false;
    }
}
