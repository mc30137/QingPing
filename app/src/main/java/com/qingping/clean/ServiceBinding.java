package com.qingping.clean;

import java.util.HashSet;
import java.util.Set;

/** 主线程提交连接和断开。旧服务销毁时不能清除新绑定或向页面报告断线。 */
final class ServiceBinding<T> {
    private volatile T current;
    private final Set<Runnable> observers = new HashSet<>();
    private long revision;

    T current() {
        return current;
    }

    void connect(T service) {
        if (service == null) return;
        boolean wasDisconnected = current == null;
        current = service;
        if (wasDisconnected) notifyObservers();
    }

    void disconnect(T service) {
        if (service == null || current != service) return;
        current = null;
        notifyObservers();
    }

    void observe(Runnable observer) {
        if (observer != null && observers.add(observer)) observer.run();
    }

    void remove(Runnable observer) {
        observers.remove(observer);
    }

    private void notifyObservers() {
        long batch = ++revision;
        for (Runnable observer : new HashSet<>(observers)) {
            // 回调可以同步解绑或移除其他页面，旧批次不能重复广播新状态。
            if (revision != batch) break;
            if (observers.contains(observer)) observer.run();
        }
    }
}
