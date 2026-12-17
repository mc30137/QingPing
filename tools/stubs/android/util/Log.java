package android.util;

/** JVM 测试保留异常计数，避免服务吞掉意外错误后用例仍然通过。 */
public final class Log {
    public static int warnings;
    public static int d(String tag, String message) { return 0; }
    public static int w(String tag, String message, Throwable failure) {
        warnings++;
        return 0;
    }
}
