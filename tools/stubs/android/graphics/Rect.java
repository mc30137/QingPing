package android.graphics;

/** 仅供 JVM 扫描测试使用，不打入 APK。 */
public final class Rect {
    public int left, top, right, bottom;

    public int width() { return right - left; }
    public int height() { return bottom - top; }
    public boolean isEmpty() { return width() <= 0 || height() <= 0; }
    public int centerX() { return (left + right) / 2; }
    public int centerY() { return (top + bottom) / 2; }
    public boolean contains(int x, int y) {
        return x >= left && y >= top && x < right && y < bottom;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Rect)) return false;
        Rect r = (Rect) other;
        return r.left == left && r.top == top && r.right == right && r.bottom == bottom;
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(left, top, right, bottom);
    }
}
