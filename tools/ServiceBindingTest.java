package com.qingping.clean;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class ServiceBindingTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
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
    }
}
