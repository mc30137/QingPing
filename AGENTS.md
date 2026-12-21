# 清屏（QingPing）— Android 无障碍开屏广告拦截应用

## 新会话与交接

- 本文件是全局约束的唯一来源。接手先看 [项目导航](PROJECT_INDEX.md) 和 [当前交接](NOW.md)，用 `git status -sb -uall`、`git log -3 --oneline` 核对。用户最新指令优先，交接建议不代表授权。
- 按任务选读 `docs/contracts/` 对应条目。先用 `rg -n` 定位，再读相关方法。仅在追溯原因时查版本历史、`docs/archive/` 或 `.workbuddy/memory/`。历史文件不覆盖现行规则。
- 同一任务由负责整合的一方更新交接。改动前检查其他人的修改，避免覆盖。变更模块职责时同步导航与契约。只读审查不改状态文件。
- 在可验证的阶段结束或换窗前覆盖更新 NOW，保留代码基线、验证、下一步、阻塞和残留操作。未完成时标明未提交文件与失败命令。历史移到对应记录，禁止追加对话全文。
- 建议本文件控制在 12 KiB 内，索引 150 行内，单份契约 200 行内，NOW 不超过 60 行。跨模块切换或上下文过长时，在当前验证闭环后换窗。

## 项目概览

包名 `com.qingping.clean`，当前版本 v1.21（versionCode 22）。用无障碍服务自动点击开屏广告的「跳过」按钮、拦截误触跳转，并按包名用 SQLite 统计。零第三方依赖，**不声明 INTERNET 权限**。minSdk 26 / targetSdk 34 / AGP 8.1.4 / Gradle 8.2 / JDK 17。

## 环境与命令（Windows）

本机工具链路径（迁移到别的机器时按实际改）：

- JDK 17：`%LOCALAPPDATA%\Android\Toolchain\jdk-17`（用户级 `JAVA_HOME` 已设）
- Android SDK：`%LOCALAPPDATA%\Android\Sdk`（`ANDROID_HOME` / `ANDROID_SDK_ROOT` 已设，`local.properties` 的 `sdk.dir` 指向它）
- Gradle 8.2：`%LOCALAPPDATA%\Android\Toolchain\gradle-dist\gradle-8.2`，工程已带 `gradlew.bat` + wrapper jar

必跑命令（改完代码后）：

```
python tools/verify_project.py                       # 工程一致性 + Java 语法自检
.\gradlew assembleDebug --no-daemon --console=plain   # 编译 debug APK
```

可用 `py tools/test_behavior.py` 在本机运行纯 Java 行为回归与模拟控件树测试。

安装到手机（需 USB 调试 + RSA 授权）：

```
powershell -ExecutionPolicy Bypass -File .\install-apk.ps1
```

脚本内含小米 HyperOS 的 `INSTALL_FAILED_USER_RESTRICTED` 回退：`adb push` 到 `/data/local/tmp/` 再 `pm install -r`（`/sdcard` 会因 SELinux 读不到）。

改了 `accessibility_config.xml` 的能力（如 `canTakeScreenshot`）后，必须把无障碍开关关掉再打开重新绑定，否则新能力不生效。覆盖安装后也建议 `settings delete` + `settings put secure enabled_accessibility_services com.qingping.clean/com.qingping.clean.ClearScreenService` 彻底重绑，并保留用户已有的其它无障碍服务（用 `:` 分隔，不要覆盖列表）。

## 代码地图

| 文件 | 职责 |
| --- | --- |
| `ClearScreenService.java` | Android 事件入口、窗口协调、手势与返回执行、统计入口 |
| `SplashController.java` | 每次开屏的轮询、手势派发前复核、回调隔离、消失确认与取消 |
| `SplashPolicy.java` / `CampusAdPolicy.java` | 通用与运动世界校园的查询条件、关闭控件上下文、限频和长驻参数 |
| `CampusGuard.java` | 运动世界校园前台期间的广告和微动记录、已核实的广告页与来源页类名 |
| `WindowTracker.java` | 跨包状态、开屏防护、层级变化和解锁开窗判定 |
| `ScreenReceiver.java` / `UnlockController.java` | 屏幕广播、熄屏计时、解锁探测与去重 |
| `SplashSession.java` / `SplashScanner.java` | 每次开屏的状态和确认、快速查询与受限兜底遍历 |
| `RuleMatcher.java` / `JumpController.java` / `JumpCoordinator.java` | 控件强弱特征、BACK 派发、返回轮询协调与失败/超时/人工介入恢复 |
| `BlockEngine.java` / `JumpState.java` | 纯 Java 无状态跳转判定逻辑与包级交互/冷却/放弃状态（可单独编译做单元验证） |
| `RuleStore.java` / `Rule.java` | 内置规则 + 自定义规则 + 两类包名白名单（图片广告坐标、应用专属增强） |
| `StatsDb.java` | SQLite v3，按包汇总、按日计数、最近 500 条明细 |
| `StatsRecorder.java` | 串行处理统计写入、清空和守护通知刷新 |
| `ShotCapture.java` / `ShotLoader.java` / `TestLogActivity.java` | 测试模式截屏、后台解码与日志页 |
| `KeepAliveService.java` / `BootReceiver.java` | 前台守护、电池白名单、厂商自启动、开机广播、每分钟巡检 |
| `MainActivity.java` / `StatsActivity.java` / `RulesActivity.java` | 主界面、统计、规则管理 |

详细迭代历史见 `README.md` 的版本记录。**v1.7 章节标注为「错误诊断、改动已全部回退」，不要照着它改。**

## 不可违反的约束（都是真机踩出来的）

1. **不要在 `onWindowsChanged` / 解锁探测里更新 `lastPkg` 或 `lastWindowAt`。** 这两个字段属于跨包跳转状态机；抢先更新会把随后的 `WINDOW_STATE_CHANGED` 算成「同一应用」，广告跳转拦不住。只能刷新 `windowEnter` 并启动轮询。

2. **不要恢复全局「右上角坐标兜底」。** 它曾导致微信 68 次、QQ 12 次误触，已彻底删除。纯图片广告只能在「管理规则」里按**指定包名**加 `TYPE_IMG_AD_XY` 千分比坐标规则，且必须同时满足全屏、控件树极简、无跳过文字。

3. **不要恢复「命中节点必须在屏幕上半部」的一刀切约束。** B 站开屏跳过按钮是 `text="Skip 3"`, `id=count_down`，位于右下角（y≈2911）。现行做法：强特征（极短完全匹配的 `跳过 N` / `Skip N`，或 ID 含 `skip`/`close_ad`/`count_down`）任意位置放行，其余仍要求上半部。

4. **扫描优先用系统侧查询，不要回到逐节点 `getChild()` 两遍递归。** 实测 146 节点一遍递归要 1.5–2.4 秒（v1.7 的慢就是这么来的）。现行：`findFocus` 探输入框 + `findAccessibilityNodeInfosByText` 找文字 + 每开屏最多一次 120 节点兜底遍历（推迟到 2 秒后）。命中那次的 `cost=` 应在几十毫秒。

5. **点击必须用 `dispatchGesture` 真实触摸。** 腾讯广告 SDK 的跳过按钮对 `ACTION_CLICK` 返回 true 却不响应；必须点节点 bounds 中心。唯一例外是用户确认的校园白名单 `tev_countdown` 横向「倒计时 | 跳过」组合控件，点右半「跳过」文字区域中心，详见[校园契约](docs/contracts/campus.md)。

6. **统计必须等「跳过」节点从控件树消失才记账。** 把「手势派发成功」当成功是假阳性（数字涨、广告还在）。

7. **系统权限授权窗口全程豁免。** `BlockEngine.isAuthPrompt()` + `EXCLUDED` 双保险：不扫描、不点击、不返回、不改状态机。用户的「仅本次允许获取位置」必须能手动勾选。用户指定小米应用分身选择器也留给本人处理，即使由校园广告唤起也不能代选或取消。

8. **熄屏解锁链路靠屏幕广播。** 熄屏→解锁回到原 App 不发任何窗口事件，只能靠 `SCREEN_OFF/SCREEN_ON/USER_PRESENT` 补开扫描窗口；阈值 20 秒、多次探测、同次解锁去重。不要删掉 `unlockFallback`（部分 ROM 不发 `USER_PRESENT`）。

9. **专属增强只对该白名单包名生效**：`com.zjwh.android_wh_physicalfitness`（运动世界校园）。别的应用必须走通用规则，否则 QQ/微信会被误点。它的严格跳转拦截只在 `from` 是白名单包时生效，否则用户正常打开它也会被弹回。

10. **不要引入第三方依赖或 INTERNET 权限。** 这是隐私承诺，也是工程自检项。

## 调试

真机测试前用当前 Agent 宿主应用自带的交互弹窗提醒用户解锁，说明将操作哪些应用。在 Codex 中使用 Codex 弹窗，勿调用 Windows 系统弹窗。保留手机自动熄屏，重新锁屏后再提醒。详见 [测试契约](docs/contracts/testing.md)。

```
adb logcat -s QingPing:V                                  # 扫描/命中/跳转/解锁链路日志
adb shell uiautomator dump /sdcard/ui.xml                 # 控件树，判断「跳过」节点是否可读
adb shell settings get secure enabled_accessibility_services
adb shell run-as com.qingping.clean cat shared_prefs/qingping_prefs.xml
```

统计库用 Python `adb exec-out run-as com.qingping.clean cat databases/qingping_stats.db` 拉出来再用 `sqlite3` 解析。

## 已知边界（不要承诺能修）

- 无障碍开关无法静默开启（普通应用拿不到 `WRITE_SECURE_SETTINGS`）；Android 13+ 侧载需先「允许受限设置」。
- 无法 100% 保活；国产 ROM 清后台会断服务，只能巡检提醒。
- 无法阻止另一个 App 后台定位/自启：那需要 `FORCE_STOP_PACKAGES`（签名级）/ shell 权限；可用 `pm suspend` + Shizuku，但清屏本身做不到。
- `FLAG_SECURE` 窗口截屏会被系统拒绝；纯图片/H5 跳过按钮需人工配坐标规则。
- Google Play 政策禁止把无障碍用于广告拦截，仅可侧载自用。

## 多 Agent 共同管理规范 (Multi-Agent Co-Management)

本项目由 Google Antigravity、WorkBuddy、Claude Code、Cursor 等 Agent 与人类开发者共同协作开发。所有 Agent 必须遵守：

1. **唯一事实来源 (SSOT)**：所有架构约束、命令与真机踩坑边界以本文件 (`AGENTS.md`) 为准。适配其他工具的配置文件（如 `CLAUDE.md`、`.cursorrules`、`.github/copilot-instructions.md`、`.workbuddy/`）均对齐本文件，严禁产生规则分歧。
2. **提交前双重验证**：任何代码改动提交前，必须运行：
   - `py tools/verify_project.py`（所有检查必须通过）
   - `.\gradlew assembleDebug --no-daemon --console=plain`（必须编译成功）
3. **Git 提交规范**：提交信息清晰表达变更动机与模块，不提交任何生成产物（APK、build/、.gradle/、local.properties 等）。
4. **历史记忆传承**：重大迭代结论同步至 `README.md`，真机测试历史与诊断数据同步至 `.workbuddy/memory/`，确保跨工具、跨 Agent 会话不丢失工程背景。

