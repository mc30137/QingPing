package com.qingping.clean;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Queue;
import java.util.Random;
import java.util.concurrent.RejectedExecutionException;

/** 分别推进统计队列与 UI 队列，稳定复现页面切换时的回调顺序。 */
public final class PageQueryTest {
    private static int checks;

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
        checks++;
    }

    private static void rejected() {
        List<RuntimeException> errors = new ArrayList<>();
        List<String> shown = new ArrayList<>();
        for (boolean workerFailure : new boolean[]{false, true}) {
            Queue<Runnable> worker = new ArrayDeque<>();
            Queue<Runnable> main = new ArrayDeque<>();
            Queue<Runnable> stale = new ArrayDeque<>();
            PageQuery<String> page = new PageQuery<>(task -> {
                if (workerFailure && stale.isEmpty()) {
                    stale.add(task);
                    throw new RejectedExecutionException();
                }
                worker.add(task);
            }, task -> {
                if (!workerFailure && stale.isEmpty()) {
                    stale.add(task);
                    throw new RejectedExecutionException();
                }
                main.add(task);
            }, errors::add);
            page.load(() -> "lost", shown::add);
            if (!workerFailure) worker.remove().run();
            stale.peek().run();
            check(main.isEmpty() && shown.isEmpty() && errors.size() == 1, "拒绝后旧回调不能复活");
            page.load(() -> "retry", shown::add);
            worker.remove().run();
            main.remove().run();
            check(shown.equals(Arrays.asList("retry")), "队列恢复后可重新请求");
            errors.clear();
            shown.clear();
        }
        Queue<Runnable> main = new ArrayDeque<>();
        Queue<Runnable> duringSubmit = new ArrayDeque<>();
        PageQuery<String> page = new PageQuery<>(Runnable::run, task -> {
            Runnable replace = duringSubmit.poll();
            if (replace != null) {
                replace.run();
                throw new RejectedExecutionException();
            }
            main.add(task);
        }, errors::add);
        duringSubmit.add(() -> page.load(() -> "new", shown::add));
        page.load(() -> "old", shown::add);
        main.remove().run();
        check(errors.size() == 1 && shown.equals(Arrays.asList("new")), "拒绝旧任务不取消更新的查询");
    }

    private static void scheduleFuzz() {
        Random random = new Random(0x7aa9eL);
        List<Runnable> pending = new ArrayList<>();
        List<Integer> shown = new ArrayList<>();
        PageQuery<Integer> page = new PageQuery<>(pending::add, pending::add, e -> { throw e; });
        for (int round = 0; round < 256; round++) {
            int[] latest = {-1};
            int[] expected = {0};
            shown.clear();
            for (int i = 0; i < 32; i++) {
                int operation = random.nextInt(5);
                if (operation <= 1) {
                    int id = i;
                    latest[0] = id;
                    page.load(() -> {
                        if (id != latest[0]) throw new AssertionError("执行了过时读取");
                        return id;
                    }, value -> {
                        if (id != latest[0] || value != id) throw new AssertionError("回填串页");
                        latest[0] = -1;
                        expected[0]++;
                        shown.add(value);
                    });
                } else if (operation == 2) {
                    page.cancel();
                    latest[0] = -1;
                } else if (!pending.isEmpty()) {
                    pending.remove(random.nextInt(pending.size())).run();
                }
            }
            int last = latest[0];
            int count = expected[0] + (last < 0 ? 0 : 1);
            while (!pending.isEmpty()) pending.remove(random.nextInt(pending.size())).run();
            check(shown.size() == count && (last < 0 || shown.get(count - 1) == last), "乱序与取消 " + round);
        }
    }

    public static void main(String[] args) {
        rejected();
        scheduleFuzz();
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
