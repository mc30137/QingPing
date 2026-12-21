# 清屏当前交接

2026-12-21，main 本轮起点 9eb6b39，应用仍为 v1.21（22）。接手先核对 git status -sb -uall 和 git log -3 --oneline。

## 12 月 21 日校园专项

- SplashPolicy、CampusAdPolicy、SplashScanner、SplashController。用户授权校园 tev_countdown 分隔式组合按钮点右半文字中心。优先快速跳过，外跳后尝试返回。组合按钮与 ad_close 初次命中等待 650 ms 再复核。
- 新增 CampusGuard。KeepAliveService、ClearScreenService、WindowTracker、JumpController、JumpCoordinator、BlockEngine 增加校园微动、延迟外跳、站内广告页和商业落地页补救。小米应用分身选择器按用户要求留给本人处理，不能代选或取消。
- tools 下 test_behavior.py、BlockEngineTest、WindowTest、JumpCoordinatorTest、ScannerTest、SplashControllerTest 已更新。同改 AGENTS、README、导航、开屏/跳转/校园契约与真机记录索引。
- 自检 176/176、JVM 10 套 651 项，Debug、Release、lintDebug、存储回归编译成功。Lint 0 错误、3 条既有警告。Debug 签名通过，无 INTERNET。已装 Debug ac60d5fa…dc57，清屏与钱包均绑定。
- [真机记录](.workbuddy/memory/2026-12-21.md)。拿起手机观察到微动，无法确认触发原因。最终包三轮两轮回到首页，一轮站内广告返回后超时未记账并出现小米分身选择器，已按用户要求保留。商业目标持续停留后补按仅离线验证，后续关注真实样例。真机操作前重新弹窗。

## 12 月 20 日工作

- 统计与通知。StatsActivity、MainActivity、TestLogActivity、StatsDb、StatsRecorder、Notify、KeepAliveService、AppLabel，新增 PageQuery、RowLoader、StatsCsv。后台查询，过期回填失效，CSV 独立写入并原子替换。
- 截图。ShotCapture、ShotLoader、新增 ShotFiles，控制器和 ClearScreenService 改传截图请求。清空使旧请求失效。无障碍能力与 SQLite v3 保持原样。
- 开屏与返回。SplashController、SplashSession、SplashScanner、ClearScreenService、JumpController、JumpCoordinator、WindowTracker，区分点击期与确认期，隔离窗口和回调，轮转延迟查询，限制坐标复核和 BACK 超时。更新 BehaviorTest、ScannerTest、SplashControllerTest、JumpCoordinatorTest、Handler 与 AccessibilityNodeInfo 测试替身及开屏、跳转、规则契约。
- 规则与连接。Rule、RuleStore、RulesActivity、新增 RuleInput、ServiceBinding。拒绝溢出延迟，默认规则同批初始化，首页订阅服务状态。
- Manifest、备份排除 XML、首页/规则/统计/日志布局和资源。更新 tools 下的工程自检、JVM 及存储测试，新增 PageQueryTest、RuleInputTest、RuleStoreTest、ServiceBindingTest、ShotFilesTest。同步 README、PROJECT_INDEX、存储/规则/测试契约、.workbuddy 索引和当天记录。

## 12 月 20 日验证与设备

- 自检 173/173，JVM 10 套 520 项通过，Android 隔离回归 70 项通过。assembleDebug、assembleRelease 和 lintDebug 成功，Lint 0 错误、3 警告。Debug 签名通过，APK 无 INTERNET。
- [本轮真机记录](.workbuddy/memory/2026-12-20.md)。已覆盖安装 Debug 2c8b60bc…e4db，哈希一致。清屏启动成功，清屏和钱包均绑定，通知正常，数据库和偏好校验值不变。复核时清屏不在前台，保留用户当前页面，未核对首页文字。自动熄屏仍为 300000 ms。隔离目录已清理，无遗留任务。
- 上轮 UI、导出与日志预览验证见 [12 月 18 日记录](.workbuddy/memory/2026-12-18.md)。

## 后续边界

- 12 月 20 日未启动其他应用。系统截屏未在最终包复测，长列表使用合成数据。后续真机验证遵循[测试契约](docs/contracts/testing.md)，保留自动熄屏和其他服务。
