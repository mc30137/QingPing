package com.qingping.clean;

import java.util.HashSet;
import java.util.Set;

/** 主线程提交连接和断开。旧服务销毁时不能清除新绑定或向页面报告断线。 */
final class ServiceBinding<T> {
    private volatile T current;
    private final Set<Runnable> observers = new HashSet<>();

    T current() {
        return current;
    }

    void connect(T service) {
        boolean wasDisconnected = current == null;
        current = service;
        if (wasDisconnected) notifyObservers();
    }

    void disconnect(T service) {
        if (current != service) return;
        current = null;
        notifyObservers();
    }

    void observe(Runnable observer) {
        observers.add(observer);
        observer.run();
    }

    void remove(Runnable observer) {
        observers.remove(observer);
    }

    private void notifyObservers() {
        for (Runnable observer : new HashSet<>(observers)) {
            observer.run();
        }
    }
}
