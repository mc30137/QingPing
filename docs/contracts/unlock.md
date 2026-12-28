# 熄屏与补扫

- [全局约束](../../AGENTS.md) 第 1、7、8 条适用。屏幕广播交给 ScreenReceiver，独立 Handler 只取消解锁任务。熄屏撤销扫描、补查与返回任务，清理自动手势回声、摇动和二跳证据。黑屏或锁屏时不能新排内容补查，锁屏状态事件不能提交新来源。已尝试 BACK 的放弃保护与 1500 ms 冷却保留，瞬解不能提前重按。
- UnlockController 在亮屏时计算熄屏时长，达到 20 秒才补扫。USER_PRESENT 触发多次探测；缺失广播时保留亮屏后 6 秒的 unlockFallback。调度等待时间不可计入熄屏时长。
- probeForeground 核对可交互状态和真实前台。WindowTracker.onUnlock 返回 RETRY、OPEN 或 ALREADY_OPEN。成功后取消本轮其余探测。授权、锁屏和输入法不能成为扫描目标。同包授权保护不能被补扫清掉。
- 用 [WindowTest](../../tools/WindowTest.java) 验证短熄屏、边界、迟到或缺失广播及重复解锁。真机回原应用时可能没有任何窗口事件，按 [测试契约](testing.md) 再次提醒用户解锁，检查同轮只有一次 poll start。
