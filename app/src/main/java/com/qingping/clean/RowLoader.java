package com.qingping.clean;

import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;

import java.util.IdentityHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** 一页一个后台队列。按控件实例替换任务，所有绑定和取消操作均在主线程。 */
class RowLoader {
    private final Handler main = new Handler(Looper.getMainLooper());
    private final HandlerThread thread;
    private final Handler worker;
    private final Map<Object, Runnable> pending = new IdentityHashMap<>();
    private boolean closed;

    RowLoader(String name) {
        thread = new HandlerThread(name);
        thread.start();
        worker = new Handler(thread.getLooper());
    }

    final <T> void submit(Object target, boolean priority, Supplier<T> read, Consumer<T> display) {
        if (closed) return;
        cancel(target);
        Runnable task = new Runnable() {
            @Override public void run() {
                T result = read.get();
                main.post(() -> {
                    // 已经开始的后台操作可能在行复用、刷新或关闭后才返回。
                    if (pending.get(target) != this) return;
                    pending.remove(target);
                    display.accept(result);
                });
            }
        };
        pending.put(target, task);
        if (priority) {
            worker.postAtFrontOfQueue(task);
        } else {
            worker.post(task);
        }
    }

    final void cancel(Object target) {
        Runnable task = pending.remove(target);
        if (task != null) worker.removeCallbacks(task);
    }

    void reset() {
        pending.clear();
        worker.removeCallbacksAndMessages(null);
        main.removeCallbacksAndMessages(null);
    }

    final void close() {
        closed = true;
        reset();
        thread.quit();
    }
}
