# 跳转判定与返回

遵守 [全局约束](../../AGENTS.md) 第 1、7、9 条。联动 [解锁](unlock.md) 与 [开屏](splash.md)。

## 状态归属

- `ClearScreenService.onAccessibilityEvent` 拦下授权事件，窗口状态交给 `WindowTracker.onState`。只有有效状态事件能提交 `lastPkg`、`lastWindowAt`。被拦目标不得提前成为来源。
- `JumpState` 持有包级交互、冷却与放弃状态：`userClick`、`autoClick`、`shake`、`cooldown` 与 `abandoned(from, target)`，均带单调时间保护，提交新包时自动清理旧包交互状态。`BlockEngine.onWindowSwitch` 保持无状态纯判定。
- `ClearScreenService` 通过 `onUserClick`、`onAutoClick`、`onShakeDetected` 写入 `JumpState`，不再使用进程级静态可变时间戳。
- `JumpCoordinator` 负责 BACK 派发、轮询、人工介入/桌面/第三方打断取消及失败恢复：两次 BACK 失败或已派发 BACK 后超时均标记 `abandoned(from, target)` 并立即停止轮询；不凭空改写 `lastPkg`，等后续有效窗口事件恢复来源归属（且不误开开屏扫描）。
- 仅瞬时 `systemui` 浮层保留当前跳转监控；桌面、授权框、输入法与第三方包均取消监控。
- 现有校园严格策略只允许白名单来源。层级补查只能复核前台，不得借机提交跨包状态。保持授权、支付、正常返回原调用方的豁免。

## 下一轮回归建议

1. 真机安装 v1.20 后，按 [测试契约](testing.md) 弹窗提醒解锁并核对冷启动跳过、跳转返回及跨应用切换日志。
2. 运动世界校园随机强制跳转仍暂缓处理，等真实复现后再采样分析。

参考 [窗口测试](../../tools/WindowTest.java)、[判定测试](../../tools/BlockEngineTest.java)、[行为测试](../../tools/BehaviorTest.java)、[跳转协调测试](../../tools/JumpCoordinatorTest.java)。
