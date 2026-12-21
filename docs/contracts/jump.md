# 跳转判定与返回

遵守 [全局约束](../../AGENTS.md) 第 1、7、9 条。联动 [解锁](unlock.md) 与 [开屏](splash.md)。

## 状态归属

- `ClearScreenService.onAccessibilityEvent` 拦下授权事件，窗口状态交给 `WindowTracker.onState`。只有有效状态事件能提交 `lastPkg`、`lastWindowAt`。被拦目标不得提前成为来源。
- `JumpState` 持有包级交互、冷却与放弃状态：`userClick`、`autoClick`、`shake`、`cooldown` 与 `abandoned(from, target)`，均带单调时间保护，提交新包时自动清理旧包交互状态。`BlockEngine.onWindowSwitch` 保持无状态纯判定。
- `ClearScreenService` 通过 `onUserClick`、`onAutoClick`、`onShakeDetected` 写入 `JumpState`，不再使用进程级静态可变时间戳。
- `JumpCoordinator` 负责 BACK 派发、轮询、人工介入/桌面/第三方打断取消及失败恢复：两次 BACK 失败或已派发 BACK 后超时均标记 `abandoned(from, target)` 并立即停止轮询；不凭空改写 `lastPkg`，等后续有效窗口事件恢复来源归属（且不误开开屏扫描）。
- 仅瞬时 `systemui` 浮层保留当前跳转监控；桌面、授权框、输入法与第三方包均取消监控。
- 返回监控上限 1500 ms。读取前台及派发前重新检查时限，重试间隔从实际派发计时。已发出 BACK 后即使到期时根窗口不可读也要放弃该目标，层级补查不能重新启动该目标的扫描。未派发时不推断返回成功。
- 现有校园严格策略只允许白名单来源。层级补查只能复核前台，不得借机提交跨包状态。保持授权、支付、正常返回原调用方的豁免。
- [校园专属](campus.md)在开屏、广告或微动防护期间跳到已知商业目标，若首次 BACK 后没有新状态事件，且同一目标窗口连续可读至少 300 ms，首次派发至少 650 ms 后可补一次。窗口丢失重置连续性。总计仍最多两次，1500 ms 截止，不能仅凭派发成功记账。
- 站内广告按精确窗口返回一次，独立于跨包冷却和放弃状态。派发前被系统窗口覆盖不消耗这次机会，必须再收到广告页事件才重试。小米 securitycore 分身选择器与授权弹窗同样豁免。

## 验证与暂缓事项

- 覆盖安装或改动跳转状态机后，按 [测试契约](testing.md) 核对冷启动跳过、跳转返回及跨应用切换日志；暂缓事项见 [当前交接](../../NOW.md)。
- 参考 [窗口测试](../../tools/WindowTest.java)、[判定测试](../../tools/BlockEngineTest.java)、[行为测试](../../tools/BehaviorTest.java)、[跳转协调测试](../../tools/JumpCoordinatorTest.java)。
