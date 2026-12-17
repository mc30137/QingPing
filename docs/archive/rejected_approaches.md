# 已否决方案与回归证据

按 [全局约束](../../AGENTS.md) 执行。历史章节只提供证据；复查时在 [README](../../README.md) 搜对应版本。

| 曾尝试的做法 | 已知后果 | 回归入口 |
|---|---|---|
| 只信 ACTION_CLICK 成功或触摸派发成功 | v1.1 腾讯广告仍在，数字先涨 | 控制器两次消失确认 |
| 全局右上角盲点 | v1.2 微信、QQ 误触 | 指定包名、完整采样和坐标负例 |
| 按 v1.7 的错误诊断恢复旧方案 | v1.8 确认真机遍历过慢 | 系统查询优先，检查遍历次数和预算 |
| 一律禁止下半屏 | v1.9 B 站右下角 Skip 3 漏检 | 底部文字和 count_down |
| 在层级或解锁探测提交跨包来源 | 随后的真实切换被当成同包 | WindowTest 检查来源及时间差 |
| 只等窗口事件识别解锁 | v1.12 回原应用可能无事件 | 屏幕广播及缺失 USER_PRESENT 的兜底 |
| 内置 ID 无边界包含 ad_close | v1.17 前 download_close 被误判 | ScannerTest 的 ID 碰撞负例 |
| 把移动当消失，或刷新规则时清空失败历史 | 误记账或重复手势 | 位移、重读规则、旧回调隔离 |
| 依赖下一次外部事件复查已派发手势 | 长驻页面动画结束后可能漏记 | SplashControllerTest.delayedConfirmation |
| 进程级静态可变时间戳维护跳转点击/摇动/冷却 | 跨包状态串扰（v1.20 已移除） | BlockEngineTest、WindowTest |
| BACK 失败或超时后直接改写 `lastPkg` 或无限轮询 | 破坏跨包来源归属或死循环；改为记录 `abandoned(from, target)` 并停轮询，待后续有效事件恢复 | JumpCoordinatorTest |
| 依赖最近 500 条明细汇总当日总数，或用累计数补差 | 单日超 500 次截断失真、补差伪造日期；改为 SQLite v3 `daily_stats` 独立按本地日期计数 | StorageTest |
| 主线程同步解码截图，或服务解绑旧回调直接清理全局连接态 | 列表卡顿或覆盖新实例绑定；改为 `ShotLoader` 后台解码与按当前实例隔离清理 | StorageTest、重绑验证 |

历史实测与本地模拟分别标注在 [验证记录](../../.workbuddy/README.md)。
