package android.view.accessibility;

import android.graphics.Rect;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** 可控的节点树。用 fresh list 模拟系统查询，保留 getChild 调用次数供预算断言。 */
public final class AccessibilityNodeInfo {
    public static final int FOCUS_INPUT = 1;
    public final List<AccessibilityNodeInfo> children = new ArrayList<>();
    public String pkg = "com.baidu.netdisk", text = "", desc = "", id;
    public boolean focused;
    public boolean visible = true, refreshable = true;
    public int windowId = 1;
    public String className = "android.view.View";
    public int x, y, w = 1000, h = 2000;
    public int reads;
    public Runnable onQuery;
    public AccessibilityNodeInfo parent;
    public AccessibilityNodeInfo getParent() { return parent; }

    public void getBoundsInScreen(Rect r) {
        r.left = x;
        r.top = y;
        r.right = x + w;
        r.bottom = y + h;
    }

    public AccessibilityNodeInfo findFocus(int type) {
        if (focused) {
            return this;
        }
        for (AccessibilityNodeInfo node : children) {
            AccessibilityNodeInfo found = node.findFocus(type);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    public List<AccessibilityNodeInfo> findAccessibilityNodeInfosByViewId(String name) {
        if (onQuery != null) onQuery.run();
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        if (name.equals(id)) {
            found.add(this);
        }
        for (AccessibilityNodeInfo node : children) {
            found.addAll(node.findAccessibilityNodeInfosByViewId(name));
        }
        return found;
    }

    public List<AccessibilityNodeInfo> findAccessibilityNodeInfosByText(String key) {
        if (onQuery != null) onQuery.run();
        List<AccessibilityNodeInfo> found = new ArrayList<>();
        if ((text + " " + desc).toLowerCase(Locale.ROOT).contains(key.toLowerCase(Locale.ROOT))) {
            found.add(this);
        }
        for (AccessibilityNodeInfo node : children) {
            found.addAll(node.findAccessibilityNodeInfosByText(key));
        }
        return found;
    }

    public AccessibilityNodeInfo getChild(int i) { reads++; return children.get(i); }
    public int getChildCount() { return children.size(); }
    public String getText() { return text; }
    public String getPackageName() { return pkg; }
    public String getContentDescription() { return desc; }
    public String getViewIdResourceName() { return id; }
    public String getClassName() { return focused ? "android.widget.EditText" : className; }
    public boolean isVisibleToUser() { return visible; }
    public boolean refresh() { return refreshable; }
    public int getWindowId() { return windowId; }
    public boolean isEditable() { return focused; }
    public boolean isFocused() { return focused; }
    public void recycle() {}
}
