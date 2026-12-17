# 跳转判定与返回

遵守 [全局约束](../../AGENTS.md) 第 1、7、9 条。联动 [解锁](unlock.md) 与 [开屏](splash.md)。

## 状态归属

- ClearScreenService.onAccessibilityEvent 拦下授权事件，窗口状态交给 WindowTracker.onState。只有有效状态事件能提交 lastPkg、lastWindowAt。被拦目标不得提前成为来源。
- BlockEngine.onWindowSwitch 负责判定。点击由 ClearScreenService 写入 lastUserClickMs、lastAutoClickMs，摇动由 KeepAliveService 写入 shakeUntilMs。markBackAttempt 和 markJumpBlocked 更新冷却。它们目前是进程级时间戳，重构前先列读写方，避免跨包错误继承。
- ClearScreenService.checkJump 反复核对活动包、窗口、交互状态和输入法。JumpController.observe 返回 WAIT、BACK、CONFIRM 或 CANCEL。系统接受 BACK 后还要重新观察到来源包才记账。派发失败、仅残留事件或转入第三包均不能单独作为成功证据。
- 现有校园严格策略只允许白名单来源。层级补查只能复核前台，不得借机提交跨包状态。保持授权、支付、正常返回原调用方的豁免。

## 下一轮回归建议

1. A 中用户点击或自动手势后，很快进入 B 再跳 C。验证各个时间窗的来源归属，覆盖冷却临界值。
2. 目标根节点延迟出现、第一次 BACK 失败、两次失败、超时、用户介入、真实返回。检查后续有效窗口是否恢复正确来源，不能凭空改写 lastPkg。
3. 桌面正常打开校园、关闭增强、微信支付回跳和系统权限框必须保留。不要使用真实支付操作测试。

参考 [窗口测试](../../tools/WindowTest.java)、[判定测试](../../tools/BlockEngineTest.java)、[行为测试](../../tools/BehaviorTest.java)。
