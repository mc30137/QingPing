package com.qingping.clean;

import java.io.IOException;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import javax.tools.ToolProvider;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class ServiceBindingTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) throws Exception {
        churn();
        ServiceBinding<Object> binding = new ServiceBinding<>();
        List<Boolean> states = new ArrayList<>();
        Object old = new Object(), fresh = new Object();
        Runnable page = () -> states.add(binding.current() != null);
        binding.observe(page);
        check(states.equals(Arrays.asList(false)), "先开首页时未连接");
        binding.connect(old);
        check(states.equals(Arrays.asList(false, true)), "延迟连接后首页自动刷新");
        binding.connect(fresh);
        binding.disconnect(old);
        check(binding.current() == fresh && states.size() == 2, "旧实例销毁不误报断开");
        binding.disconnect(fresh);
        binding.disconnect(fresh);
        check(binding.current() == null && states.equals(Arrays.asList(false, true, false)),
                "解绑和销毁只通知一次");
        binding.remove(page);
        binding.connect(fresh);
        check(states.size() == 3, "页面暂停后无回调");
        binding.observe(page);
        check(states.size() == 4 && states.get(3), "重新进入时立即获取最新状态");
        System.out.println("ServiceBindingTest passed: " + checks);
        runServiceTests();
    }

    private static void churn() {
        ServiceBinding<Object> binding = new ServiceBinding<>();
        List<Object> seen = new ArrayList<>();
        Runnable page = () -> seen.add(binding.current());
        binding.observe(null);
        binding.observe(page);
        binding.observe(page);
        binding.disconnect(null);
        check(seen.size() == 1 && seen.get(0) == null, "空连接和重复订阅不广播");
        Object previous = null;
        for (int i = 0; i < 256; i++) {
            Object next = new Object();
            binding.connect(next);
            binding.connect(null);
            binding.disconnect(previous);
            check(binding.current() == next && seen.size() == 2, "过期解绑不影响替换 " + i);
            previous = next;
        }
        binding.disconnect(previous);
        binding.remove(page);
        int[] calls = {0};
        for (int i = 0; i < 3; i++) {
            binding.observe(() -> {
                calls[0]++;
                if (binding.current() != null) binding.disconnect(binding.current());
            });
        }
        binding.connect(new Object());
        check(calls[0] == 7 && binding.current() == null, "重入断开终止旧广播");
    }

    // test_behavior.py 的固定清单只编译纯 JVM 类。另开临时类目录补齐 Android 接口，
    // 直接编译生产 ClearScreenService，不复制或重写它的事件分流。
    private static final String ANDROID = """
            package android.os;
            public class Looper {
                public static Looper getMainLooper() { return null; }
                public static boolean worker;
                public static Looper myLooper() { return worker ? new Looper() : null; }
            }
            package android.os;
            public class SystemClock {
                public static Handler tasks;
                public static long sleepMs;
                public static long uptimeMillis() { return tasks.now(); }
                public static long elapsedRealtime() { return uptimeMillis() + sleepMs; }
            }
            package android.os;
            public class PowerManager {
                public static boolean interactive = true;
                public boolean isInteractive() { return interactive; }
            }
            package android.os;
            public class Build {
                public static class VERSION { public static int SDK_INT = 34; }
                public static class VERSION_CODES { public static final int TIRAMISU = 33; }
            }
            package android.app;
            public class KeyguardManager { public static boolean locked; public boolean isKeyguardLocked() { return locked; } }
            package android.content;
            public class Intent {
                public static final String ACTION_SCREEN_OFF="off", ACTION_SCREEN_ON="on", ACTION_USER_PRESENT="present";
                private final String action;
                public Intent(String action) { this.action = action; }
                public String getAction() { return action; }
            }
            package android.content;
            public class IntentFilter { public void addAction(String action) {} }
            package android.content;
            public class BroadcastReceiver { public void onReceive(Context context, Intent intent) {} }
            package android.content;
            public class SharedPreferences {
                public interface OnSharedPreferenceChangeListener {
                    void onSharedPreferenceChanged(SharedPreferences p, String k);
                }
                public final java.util.Map<String,Object> values = new java.util.HashMap<>();
                public boolean getBoolean(String k, boolean d) { return (Boolean) values.getOrDefault(k,d); }
                public int getInt(String k, int d) { return (Integer) values.getOrDefault(k,d); }
                public String getString(String k, String d) { return (String) values.getOrDefault(k,d); }
                public static class Editor {
                    public Editor putBoolean(String k, boolean v) { return this; }
                    public Editor putString(String k, String v) { return this; }
                    public Editor putInt(String k, int v) { return this; }
                    public void apply() { throw new AssertionError("意外写入"); }
                }
                public Editor edit() { return new Editor(); }
                public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
                public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
            }
            package android.content;
            public class Context {
                public static final int MODE_PRIVATE = 0;
                private final SharedPreferences prefs = new SharedPreferences();
                public SharedPreferences getSharedPreferences(String name, int mode) { return prefs; }
                public static final int RECEIVER_NOT_EXPORTED = 4;
                public BroadcastReceiver receiver;
                public void registerReceiver(BroadcastReceiver r, IntentFilter f, int... flags) { receiver = r; }
                public void unregisterReceiver(BroadcastReceiver r) { if (r == receiver) receiver = null; }
                public static final String WINDOW_SERVICE="display", INPUT_METHOD_SERVICE="ime";
                public Context getApplicationContext() { return this; }
                public Object getSystemService(String key) { return null; }
                public <T> T getSystemService(Class<T> type) {
                    try { return type.getConstructor().newInstance(); }
                    catch (Exception e) { throw new AssertionError(e); }
                }
                public String getString(int id, Object... args) { return ""; }
            }
            package android.graphics;
            public class Path { public void moveTo(float x, float y) {} }
            package android.util;
            public class DisplayMetrics { public int widthPixels, heightPixels; }
            package android.view;
            public class WindowManager {
                public WindowManager getDefaultDisplay() { return this; }
                public void getRealMetrics(android.util.DisplayMetrics metrics) {}
            }
            package android.view.inputmethod;
            public class InputMethodInfo { public String getPackageName() { return ""; } }
            package android.view.inputmethod;
            public class InputMethodManager {
                public java.util.List<InputMethodInfo> getEnabledInputMethodList() { return java.util.List.of(); }
            }
            package android.widget;
            public class Toast {
                public static final int LENGTH_SHORT=0;
                public static Toast makeText(Object c, String s, int n) { return new Toast(); }
                public void show() {}
            }
            package android.view.accessibility;
            public class AccessibilityEvent {
                public static final int TYPE_VIEW_CLICKED=1, TYPE_WINDOW_STATE_CHANGED=32,
                        TYPE_WINDOW_CONTENT_CHANGED=2048, TYPE_WINDOWS_CHANGED=4194304;
                public int type, window;
                public long time = android.os.SystemClock.uptimeMillis();
                public long getEventTime() { return time; }
                public String pkg, cls;
                public AccessibilityNodeInfo source;
                public int getEventType() { return type; }
                public String getPackageName() { return pkg; }
                public String getClassName() { return cls; }
                public int getWindowId() { return window; }
                public AccessibilityNodeInfo getSource() { return source; }
            }
            package android.view.accessibility;
            public class AccessibilityWindowInfo {
                public static final int TYPE_APPLICATION=1;
                public int id, type=1;
                public int display;
                public int getDisplayId() { return display; }
                public boolean active=true, focused=true;
                public int getId() { return id; }
                public int getType() { return type; }
                public boolean isActive() { return active; }
                public boolean isFocused() { return focused; }
                public void recycle() {}
            }
            package android.accessibilityservice;
            public class GestureDescription {
                public static class Builder {
                    public Builder addStroke(StrokeDescription s) { return this; }
                    public GestureDescription build() { return new GestureDescription(); }
                }
                public static class StrokeDescription {
                    public StrokeDescription(android.graphics.Path p, int start, int duration) {}
                }
            }
            package android.accessibilityservice;
            import android.view.accessibility.*;
            import android.os.Handler;
            public class AccessibilityService extends android.content.Context {
                public static final int GLOBAL_ACTION_BACK=1;
                public static class GestureResultCallback {
                    public void onCompleted(GestureDescription g) {}
                    public void onCancelled(GestureDescription g) {}
                }
                protected void onServiceConnected() {}
                public boolean onUnbind(android.content.Intent i) { return false; }
                public void onDestroy() {}
                public void onInterrupt() {}
                public void onAccessibilityEvent(AccessibilityEvent e) {}
                public AccessibilityNodeInfo getRootInActiveWindow() { throw new AssertionError(); }
                public java.util.List<AccessibilityWindowInfo> getWindows() { throw new AssertionError(); }
                public boolean performGlobalAction(int action) { throw new AssertionError(); }
                public boolean dispatchGesture(GestureDescription g, GestureResultCallback cb, Handler h) {
                    throw new AssertionError();
                }
            }
            """;

    private static void runServiceTests() throws Exception {
        Path out = Files.createTempDirectory("qingping-events");
        try {
            List<String> args = new ArrayList<>(List.of("-encoding", "UTF-8", "-d", out.toString(),
                    "app/src/main/java/com/qingping/clean/Prefs.java",
                    "app/src/main/java/com/qingping/clean/ClearScreenService.java",
                    "app/src/main/java/com/qingping/clean/ScreenReceiver.java",
                    "tools/ServiceEventTest.java", "tools/StormTest.java"));
            String handler = Files.readString(Path.of("tools/stubs/android/os/Handler.java"))
                    .replace("public final class Handler {", """
                            public final class Handler {
                                public Handler() {}
                                public Handler(Looper looper) {}
                                public void removeCallbacksAndMessages(Object token) { tasks.clear(); }
                                public Runnable next() { return tasks.element().action; }
                            """);
            stub(out, args, "Handler", handler);
            stub(out, args, "Log", Files.readString(Path.of("tools/stubs/android/util/Log.java"))
                    .replace("public static int warnings;", """
                            public static int warnings;
                            public static int i(String tag, String text) { return 0; }
                            """));
            // 每段独立声明一个 Android 类型。其余依赖由 ServiceEventTest 的包内替身提供。
            for (String source : ANDROID.split("(?m)(?=^package )")) {
                String name = source.split("public (?:class|interface) ")[1].split(" ")[0];
                stub(out, args, name, source);
            }
            if (ToolProvider.getSystemJavaCompiler().run(null, null, null, args.toArray(String[]::new)) != 0)
                throw new AssertionError("服务入口编译失败");
            URL classes = ServiceBindingTest.class.getProtectionDomain().getCodeSource().getLocation();
            try (URLClassLoader loader = new URLClassLoader(new URL[]{out.toUri().toURL(), classes},
                    ClassLoader.getPlatformClassLoader())) {
                loader.loadClass("com.qingping.clean.ServiceEventTest").getMethod("run").invoke(null);
                loader.loadClass("com.qingping.clean.StormTest").getMethod("run").invoke(null);
            }
        } finally {
            try (var paths = Files.walk(out)) {
                for (Path p : paths.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(p);
            }
        }
    }

    private static void stub(Path out, List<String> args, String name, String source) throws IOException {
        Path file = out.resolve(name + ".java");
        Files.writeString(file, source);
        args.add(file.toString());
    }
}
