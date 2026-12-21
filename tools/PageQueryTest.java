package com.qingping.clean;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;

/** 分别推进统计队列与 UI 队列，稳定复现页面切换时的回调顺序。 */
public final class PageQueryTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    public static void main(String[] args) {
        Queue<Runnable> worker = new ArrayDeque<>();
        Queue<Runnable> main = new ArrayDeque<>();
        List<RuntimeException> errors = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        PageQuery<String> page = new PageQuery<>(worker::add, main::add, errors::add);

        for (int i = 0; i < 100; i++) {
            page.load(() -> { throw new AssertionError("已替换的查询仍然执行"); }, shown::add);
        }
        page.load(() -> "byCount", shown::add);
        while (!worker.isEmpty()) worker.remove().run();
        check(main.size() == 1 && shown.isEmpty(), "合并未执行的排序，仅回主线程");
        page.load(() -> "byTime", shown::add);
        main.remove().run();
        check(shown.isEmpty(), "旧排序已回主线程时仍可替换");
        worker.remove().run();
        main.remove().run();
        check(shown.equals(Arrays.asList("byTime")), "最后一次排序生效");

        page.load(() -> { page.cancel(); return "old"; }, shown::add);
        worker.remove().run();
        check(main.isEmpty(), "读取时页面已停止");
        page.load(() -> "late", shown::add);
        worker.remove().run();
        page.cancel();
        main.remove().run();
        check(shown.size() == 1, "停止后不回填已完成的查询");

        page.load(() -> { throw new IllegalStateException("synthetic failure"); }, shown::add);
        worker.remove().run();
        main.remove().run();
        check(errors.size() == 1 && shown.size() == 2 && shown.get(1) == null, "失败与空列表可区分");
        page.load(() -> "retry", value -> {
            shown.add(value);
            page.load(() -> "next", shown::add);
        });
        worker.remove().run();
        main.remove().run();
        worker.remove().run();
        main.remove().run();
        check(shown.equals(Arrays.asList("byTime", null, "retry", "next")), "失败后可重试，回填可发起新读取");

        PageQuery<String> other = new PageQuery<>(worker::add, main::add, errors::add);
        page.load(() -> "first", shown::add);
        other.load(() -> "second", shown::add);
        page.cancel();
        while (!worker.isEmpty()) worker.remove().run();
        main.remove().run();
        check(main.isEmpty() && shown.get(4).equals("second"), "页面之间独立取消");
        System.out.println("PageQueryTest passed: " + checks);
    }
}
