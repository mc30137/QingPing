# 清屏项目导航

接手先读 [AGENTS.md](AGENTS.md) 的全局约束和 [NOW.md](NOW.md) 的当前交接。运行 `git status -sb -uall` 和 `git log -3 --oneline` 核实本地状态。若与交接不一致，先看差异，保留未提交工作。

## 按任务选读

[Java 源码目录](app/src/main/java/com/qingping/clean/) 下的类与文件同名。先查表定位契约和相关方法，再用 `rg -n` 查调用方。测试位于 [tools](tools/)，由 [test_behavior.py](tools/test_behavior.py) 启动。

| 需求 | 先读 | 入口 | 回归 |
|---|---|---|---|
| 漏跳、重复点击、误记账 | [开屏](docs/contracts/splash.md) | ClearScreenService.openSplash → SplashController.Run → SplashScanner.recheck → SplashSession.observe | SplashControllerTest、ScannerTest |
| 跨包误返回、摇动、支付 | [跳转](docs/contracts/jump.md) | WindowTracker.onState → BlockEngine.onWindowSwitch → JumpCoordinator.start | WindowTest、BlockEngineTest、BehaviorTest、JumpCoordinatorTest、ServiceEventTest |
| 熄屏、热启动、重复补扫 | [解锁](docs/contracts/unlock.md) | ScreenReceiver → UnlockController → probeForeground | WindowTest、SplashControllerTest |
| 校园悬浮广告、白名单隔离 | [校园](docs/contracts/campus.md) | SplashPolicy.forPackage → CampusAdPolicy.matchDelay | ScannerTest、SplashControllerTest |
| 校园倒计时、先外跳后误点 | [校园](docs/contracts/campus.md)、[开屏](docs/contracts/splash.md) | SplashController.onCampusWindow / campusRedirect → Run.tap → ClearScreenService.focusedApplication | SplashControllerTest |
| 校园微动、站内广告页与后续外跳 | [校园](docs/contracts/campus.md)、[跳转](docs/contracts/jump.md) | CampusGuard → WindowTracker.campusWindow / onState → JumpState.takeCampusReturn → JumpCoordinator.startRepeat / dispatch | WindowTest、JumpCoordinatorTest、BlockEngineTest、ServiceEventTest |
| 自定义规则、位置、延迟、坐标 | [规则](docs/contracts/rules.md) | RulesActivity → RuleInput → RuleStore → SplashScanner → RuleMatcher | RuleInputTest、RuleStoreTest、BehaviorTest、ScannerTest |
| 统计、通知、导出 | [存储](docs/contracts/storage.md) | MainActivity / StatsActivity → PageQuery → StatsDb.summary / snapshot，StatsRecorder → StatsCsv.write | PageQueryTest、StorageHostTest、StorageTest、真机核账 |
| 截图、日志、列表复用 | [存储](docs/contracts/storage.md) | ShotCapture → ShotFiles，TestLogActivity → ShotLoader / RowLoader，StatsActivity → AppLabel | ShotFilesTest、StorageTest、控制器回归 |
| 编译、安装、真机、守护 | [测试](docs/contracts/testing.md) | install-apk.ps1、ServiceBinding、KeepAliveService、BootReceiver、AccessibilityUtil | ServiceBindingTest、工程自检、构建、设备日志 |

界面入口为 MainActivity 和 [布局目录](app/src/main/res/layout/)。权限在 [Manifest](app/src/main/AndroidManifest.xml) 和 [无障碍配置](app/src/main/res/xml/accessibility_config.xml)，版本以 [app/build.gradle](app/build.gradle) 为准。

## 需要历史证据时

- 查决策先看 [架构沿革](docs/archive/architecture_history.md) 或 [已否决方案](docs/archive/rejected_approaches.md)，再定位 [README](README.md) 的具体版本；换机参考见 [迁移归档](docs/archive/migration_to_antigravity.md)。
- 查真机记录按 [日期索引](.workbuddy/README.md) 跳转。旧日志中的数字仅描述当时版本。
- 交接时更新 [NOW.md](NOW.md)，文件职责变化时同步本表。避免在多个工具入口维护副本。
