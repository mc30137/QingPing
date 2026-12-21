package com.qingping.clean;

import java.util.concurrent.Executor;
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
        latest = request;
        this.display = display;
        worker.execute(() -> {
            if (request != latest) return;
            T result = fetch(read);
            if (request == latest) {
                main.execute(() -> deliver(request, result));
            }
        });
    }

    private T fetch(Supplier<T> read) {
        try {
            return read.get();
        } catch (RuntimeException e) {
            log.accept(e);
            return null;
        }
    }

    private void deliver(Object request, T result) {
        if (request != latest) return;
        Consumer<T> done = display;
        cancel();
        done.accept(result);
    }

    void cancel() {
        latest = null;
        display = null;
    }
}
