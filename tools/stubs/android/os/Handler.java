package android.os;

import java.util.Comparator;
import java.util.PriorityQueue;

/** 只用于 JVM 回归。用虚拟时钟按到期时间、入队顺序执行主线程回调。 */
public final class Handler {
    private static final class Task {
        final Runnable action;
        final long at, order;

        Task(Runnable action, long at, long order) {
            this.action = action;
            this.at = at;
            this.order = order;
        }
    }

    private final PriorityQueue<Task> tasks = new PriorityQueue<>(
            Comparator.comparingLong((Task t) -> t.at).thenComparingLong(t -> t.order));
    private long now = 1000;
    private long sequence;

    public long now() { return now; }
    // 模拟同步系统调用占用主线程，期间不运行已到期的回调。
    public void block(long delta) { now += delta; }
    public int size() { return tasks.size(); }
    public boolean post(Runnable task) { return postDelayed(task, 0); }

    public boolean postDelayed(Runnable task, long delay) {
        return tasks.add(new Task(task, now + Math.max(0, delay), sequence++));
    }

    public void removeCallbacks(Runnable task) {
        tasks.removeIf(t -> t.action == task);
    }

    public void advance(long delta) {
        long end = now + delta;
        int steps = 0;
        while (!tasks.isEmpty() && tasks.peek().at <= end) {
            if (++steps > 10000) {
                throw new AssertionError("疑似回调无限循环");
            }
            Task task = tasks.remove();
            now = Math.max(now, task.at);
            task.action.run();
        }
        now = Math.max(now, end);
    }
}
