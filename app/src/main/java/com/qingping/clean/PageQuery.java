package com.qingping.clean;

import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 一个页面一个查询。提交和取消都在主线程，取消后后台队列不再持有页面回调。
 * 后台读取只捕获应用上下文与查询参数，不捕获 Activity。
 */
final class PageQuery<T> {
    private final Executor worker;
    private final Executor main;
    private final Consumer<RuntimeException> log;
    private volatile Object latest;
    private Consumer<T> display;

    PageQuery(Executor worker, Executor main, Consumer<RuntimeException> log) {
        this.worker = worker;
        this.main = main;
        this.log = log;
    }

    void load(Supplier<T> read, Consumer<T> display) {
        Object request = new Object();
        synchronized (this) {
            this.display = display;
            latest = request;
        }
        submit(worker, request, () -> {
            if (request != latest) return;
            T result = fetch(read);
            if (request == latest) {
                submit(main, request, () -> deliver(request, result));
            }
        });
    }

    private void submit(Executor queue, Object request, Runnable task) {
        try {
            queue.execute(task);
        } catch (RejectedExecutionException e) {
            // 主线程队列也可能在后台提交时拒绝任务，不能清掉此后发起的查询。
            take(request);
            log.accept(e);
        }
    }

    private T fetch(Supplier<T> read) {
        try {
            return read.get();
        } catch (RuntimeException e) {
            log.accept(e);
            return null;
        }
    }

    private synchronized Consumer<T> take(Object request) {
        if (request != latest) return null;
        Consumer<T> done = display;
        cancel();
        return done;
    }

    private void deliver(Object request, T result) {
        Consumer<T> done = take(request);
        if (done != null) done.accept(result);
    }

    synchronized void cancel() {
        latest = null;
        display = null;
    }
}
