# 清屏 · Android 开屏广告与误触跳转拦截器

一个**无需 root、无需联网、零第三方依赖**的 Android 工程。基于系统「无障碍服务」识别并点击开屏广告的跳过按钮，在检测到误触跳转到应用商店 / 浏览器时自动返回，并按应用包名把拦截次数记入本机数据库。

- 包名：`com.qingping.clean`
- 最低系统：Android 8.0（API 26）；编译 / 目标版本：API 34
- 语言：Java（只用 Android 平台 API，无 AndroidX / Room / Gson 等依赖）
- 交付形态：完整 Gradle 工程源码，用 Android Studio 打开即可构建安装

---

开发交接从 [AGENTS.md](AGENTS.md)、[项目导航](PROJECT_INDEX.md) 和 [当前交接](NOW.md) 开始。历史章节保留当时的诊断与限制。

## 一、实现拦截需要的权限

| 权限 / 声明 | 作用 | 能否由代码自动获得 |
| --- | --- | --- |
| `BIND_ACCESSIBILITY_SERVICE`（服务声明上的 `android:permission`） | 让系统把窗口事件与控件树交给本应用，是整个方案的地基 | 服务本身随 APK 安装，但**开关必须由用户在「设置 → 无障碍」手动打开** |
| `canRetrieveWindowContent=true`、`flagReportViewIds` | 读取当前窗口的控件文字、contentDescription、resource-id，用来找「跳过」 | 随无障碍服务配置生效 |
| `canPerformGestures=true`（`dispatchGesture`） | 对命中的跳过按钮发送**真实触摸事件**（广告 SDK 常不响应 `ACTION_CLICK` 虚拟点击） | 随无障碍服务配置生效 |
| `canTakeScreenshot=true`（`takeScreenshot`，API 30+） | 仅「测试模式」开启时，在拦截动作前截一张图存到本机，用于排查漏拦 | 随无障碍服务配置生效；升级版本后需把无障碍开关关掉再打开一次 |
| `RECEIVE_BOOT_COMPLETED` | 开机后拉起守护前台服务 | 安装即获得 |
| `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_SPECIAL_USE` + `foregroundServiceType="specialUse"` | 常驻前台服务（Android 14 强制要求类型与对应权限） | 安装即获得；`specialUse` 上 Play 需审核，侧载不受此限 |
| `POST_NOTIFICATIONS` | 显示常驻通知与服务断开提醒 | Android 13+ 需运行时弹窗请求，用户可拒绝 |
| `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` | 申请加入电池优化白名单 | 只能跳转系统对话框，**不能静默加入** |
| `VIBRATE` | 预留的拦截反馈（当前版本用 Toast，未启用） | 安装即获得 |
| `<queries>`（LAUNCHER intent） | Android 11+ 包可见性：把包名显示成应用名和图标 | 声明即生效 |
| **刻意不声明 `INTERNET`** | 应用没有网络能力，规则与统计只存本机 | — |
| `WRITE_SECURE_SETTINGS` | 唯一能静默开启无障碍开关的途径 | **普通应用拿不到**，只能由 `adb shell pm grant` / root / Shizuku 授予；本工程不使用 |

> 结论：**核心能力只依赖一个用户手动开启的无障碍开关**。其余权限都是保活与展示辅助。

### 为什么不用 VPN / DNS 屏蔽或 Xposed

- `VpnService` + 本地 DNS 过滤能掐断部分广告请求，但开屏素材常被缓存或与业务接口共用 CDN 域名，HTTPS 下无法按内容精确区分；Android 7+ 用户 CA 证书默认不被系统信任，做 TLS 解密需要 root。更关键的是普通应用**拿不到「某条连接属于哪个 App」的可靠映射**（`getConnectionOwnerUid` 需系统权限），因此做不到可靠的按 APP 统计。
- Xposed / LSPosed Hook 广告 SDK 或 `SensorEventListener` 效果更强，但需要解锁 Bootloader + root + 框架，普适性和风险都不适合作为主方案。
- 无障碍服务是**唯一在普通安卓上、无需 root 就能同时做到「识别并点击跳过 + 按包名统计」**的路径，李跳跳 / GKD / 一指禅等均采用此路线。

---

## 二、必须接受的系统限制

1. **无障碍开关无法静默开启。** 代码只能检查状态（`Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES`）和跳转设置页。想自动开启必须借助 adb / root / Shizuku 授予 `WRITE_SECURE_SETTINGS`。
2. **Android 13+ 侧载应用遇到「受限设置」。** 手动安装的 APK 开启无障碍时可能提示「出于安全考虑，此设置目前不可用」。需先：系统设置 → 应用 → 清屏 → 右上角 ⋮ → **允许受限设置**（若菜单不出现，先去无障碍里尝试打开一次触发该流程），再回来开启。Android 15 的增强确认模式可能多一次确认。
3. **Android 10+ 限制后台启动 Activity。** 所以拦截动作只能是「点击控件 / 全局返回 / 发通知」，不能在广告出现时弹出自己的界面。本工程的提醒一律走通知。
4. **Android 12+ 限制后台启动前台服务。** `BOOT_COMPLETED` 属于豁免场景，其余后台路径可能抛 `ForegroundServiceStartNotAllowedException`，代码已捕获并优雅退出。
5. **100% 保活做不到。** 系统、省电策略、内存回收、国产 ROM 的「清理后台」都可能断开无障碍服务或杀掉进程。工程用了 `START_STICKY` + 常驻前台服务 + 开机广播 + 电池白名单 + 厂商自启动引导 + `onTaskRemoved` 延时闹钟，但都是「尽力而为」；断开后只能发通知请用户重开。
6. **无障碍服务能读到屏幕上的文字。** 这是高敏感权限。本工程不申请联网、不申请存储、`allowBackup=false`，所有匹配与统计只在本机完成，且在系统的无障碍说明里写明用途。
7. **Google Play 不让上架。** Play 政策要求无障碍服务仅用于辅助残障用户，广告拦截用途会被拒，只能自行签名侧载 / 自建分发。
8. **误伤风险客观存在。** 系统无法区分「用户主动点开应用商店」和「广告模拟点击跳转」，工程用 `TYPE_VIEW_CLICKED` 时间窗、跳转目标名单、冷却时间来近似，仍可能漏判或误判；「严格模式」误伤概率更高。
9. **窗口事件会被合并。** 为降低负载配置了 `notificationTimeout=60`，极快（几十毫秒内）的连续切换可能被合并而漏判。
10. **部分应用会规避。** 银行 / 支付 / 游戏类应用可能检测无障碍并拒绝运行，或使用 `FLAG_SECURE`、自绘 SurfaceView / Flutter / Compose 无文字节点，这些场景拦截会失效。工程已排除系统界面、输入法和本应用，**建议也不要对金融支付类应用启用**。

---

## 三、实现方案（工程结构）

```
系统窗口事件 (AccessibilityEvent)
        │
        ▼
ClearScreenService ── WindowTracker + ScreenReceiver / UnlockController
        │
        ├─ SplashController → SplashSession + SplashScanner
        │    ├─ SplashPolicy / CampusAdPolicy → RuleMatcher
        │    ├─ 文字 / ID → 复核 → dispatchGesture → 连续两次确认消失
        │    └─ 指定包名坐标 → 单次手势，结果无法核实，不计数
        └─ BlockEngine + JumpState + JumpCoordinator / JumpController → BACK → 确认来源包

确认成功 → StatsRecorder → StatsDb → 主界面、统计页、守护通知

KeepAliveService：常驻通知 + 每 60s 巡检无障碍状态 + 加速度传感器（摇一摇窗口）
BootReceiver：BOOT_COMPLETED / QUICKBOOT / MY_PACKAGE_REPLACED 拉起守护服务
```

关键文件：

| 文件 | 职责 |
| --- | --- |
| `ClearScreenService.java` | 窗口事件、前台探测、Android 操作和统计入口 |
| `SplashController.java` | 每轮开屏任务、窗口复核、回调隔离、确认和取消 |
| `SplashPolicy.java` / `CampusAdPolicy.java` | 查询条件、扫描频率、校园关闭特征和广告上下文 |
| `CampusGuard.java` | 校园开屏、广告交互和微动的有效期，以及站内广告页的识别条件 |
| `WindowTracker.java` | 跨包窗口状态、来源判断和开屏防护 |
| `UnlockController.java` / `ScreenReceiver.java` | 熄屏计时、解锁探测和屏幕广播 |
| `SplashSession.java` / `SplashScanner.java` | 开屏状态、节点查询、重试和成功确认 |
| `RuleMatcher.java` / `JumpController.java` / `JumpCoordinator.java` | 控件匹配、跨包返回协调、失败/超时恢复与结果确认 |
| `BlockEngine.java` / `JumpState.java` | 纯 Java 无状态跳转判定与包级交互/冷却/放弃状态（排除用户主动点击、系统窗口、冷却） |
| `Rule.java` / `RuleInput.java` / `RuleStore.java` | 规则校验和存储，支持文字、ID、绝对坐标、图片广告千分比坐标和应用专属增强白名单 |
| `StatsRecorder.java` / `StatsDb.java` | 后台队列、按包累计、按日计数与最近 500 条明细，事务写入 |
| `ShotCapture.java` / `ShotFiles.java` | 测试模式截屏、异步保存 JPEG、最多保留 60 张、清空时取消旧请求 |
| `PageQuery.java` / `RowLoader.java` | 页面后台查询、可见行的图标与图片加载、取消过期回调 |
| `KeepAliveService.java` | 前台服务、传感器、状态巡检、划掉任务后的重启尝试 |
| `BootReceiver.java` | 开机 / 更新自启 |
| `MainActivity.java` / `ServiceBinding.java` | 服务连接状态订阅、拦截与诊断开关、权限引导 |
| `StatsActivity.java` / `StatsCsv.java` | 统计页后台加载、排序、清空与 CSV 导出，写入完成后原子替换旧文件 |
| `RulesActivity.java` | 规则查看 / 添加 / 删除 |
| `TestLogActivity.java` / `ShotLoader.java` | 测试日志、后台解码、缩略图缓存、大图查看、清空 |
| `AccessibilityUtil.java` / `VendorSettings.java` | 无障碍状态检查、厂商自启动页跳转 |
| `tools/verify_project.py` | 离线一致性自检脚本 |

普通应用的扫描窗口为 12 秒。优先用系统查询，进入 2 秒后最多补一次 120 节点的遍历。只有强特征文字或明确的跳过 ID 可以出现在屏幕下方。权限窗口、聚焦输入框及锁屏期间禁止点击。运动世界校园启用专属增强后，首分钟内主动轮询，之后由内容事件触发。每轮同样至多遍历一次，已派发的手势单独复查。

---

## 四、功能边界（哪些能实现，哪些受系统限制）

| 需求 | 状态 | 说明 |
| --- | --- | --- |
| 自动点击开屏「跳过」按钮 | ✅ 可实现 | 文字 / contentDescription / 控件 ID 命中后，用真实触摸手势点节点中心；**不会全局猜测坐标**，仅白名单规则在严格条件下补一次（见 v1.3） |
| 纯图片 / 自绘跳过按钮 | ⚠️ 白名单限定 | v1.3 起用「图片广告坐标」规则：指定包名 + 全屏窗口 + 控件树极简 + 无跳过文字，四重限定后点千分比坐标；默认仅内置百度网盘一条，可在规则页删除 |
| 误触跳转到应用商店 / 浏览器后自动返回 | ✅ 可实现（事后） | 广告页会短暂闪现，返回动作在约百毫秒级完成；无法做到「完全不打开」 |
| 摇一摇跳转 | ⚠️ 近似实现 | 清屏无法禁止其他应用读取传感器。通用摇动防护持续 2.5 秒。校园白名单额外识别开屏和广告附近的微动，发生跳转后尝试返回 |
| 从源头阻止广告加载 | ❌ 受限 | 需 VPN + 本地 DNS / 用户 CA，或 root + Xposed；HTTPS 与 CDN 共用域名下效果有限，本工程未采用 |
| 按 APP 统计拦截次数并在应用内查看 | ✅ 可实现 | SQLite 按包名汇总，含应用图标与名称、跳过 / 跳转分项、今日 / 累计、排序、CSV 导出 |
| 拦截时自动截屏留证（测试模式） | ✅ 可实现 | 可勾选开关；截图存应用私有目录、最多 60 张，日志页可看大图或清空；`FLAG_SECURE` 窗口系统拒绝截屏 |
| 开机后自动运行 | ✅ 大部分可实现 | `BOOT_COMPLETED` 拉起前台服务；无障碍服务通常由系统按已保存设置自动重绑，个别 ROM 需手动重开 |
| 清理后台后不失效 | ⚠️ 尽力而为 | 前台服务 + `START_STICKY` + 电池白名单 + 厂商自启动 + 最近任务锁定 + `onTaskRemoved` 闹钟；**无法保证 100%**，被强杀后只能提醒重开 |
| 静默开启无障碍 / 静默加入白名单 | ❌ 系统禁止 | 必须用户手动操作；adb / root / Shizuku 是唯一例外 |
| 隐藏常驻通知 | ❌ 系统禁止 | 前台服务通知由系统强制展示，用户只能降级其重要性或拒绝通知权限（服务仍在） |
| 拦截通知栏广告、锁屏广告、系统级广告 | ❌ 受限 | 无障碍服务只作用于窗口内容，且锁屏 / 安全窗口不提供控件树 |
| 拦截自绘 / FLAG_SECURE / 银行类应用 | ❌ 受限 | 拿不到节点或被应用主动规避，出于安全也不建议处理 |
| 统计「广告实际展示次数」 | ❌ 无法直接观测 | v1.14 仅累计已确认的按钮消失或回到来源应用，历史记录不重算 |
| 上架 Google Play | ❌ 政策禁止 | 无障碍服务非辅助用途会被拒 |

---

## 五、编译与运行

### 本机环境（2026-11-05 已搭建完成，APK 已产出）

| 组件 | 本机路径 / 值 |
| --- | --- |
| platform-tools（adb） | `%LOCALAPPDATA%\Android\Sdk\platform-tools\adb.exe`（1.0.41 / 37.0.1） |
| Android SDK 根 | `%LOCALAPPDATA%\Android\Sdk`，已写入用户级 `ANDROID_HOME` / `ANDROID_SDK_ROOT` 与 PATH |
| JDK | `%LOCALAPPDATA%\Android\Toolchain\jdk-17`（Temurin 17.0.20.1），已写入用户级 `JAVA_HOME` |
| SDK 组件 | `platforms\android-34`、`build-tools\34.0.0`、`build-tools\33.0.1`、`cmdline-tools\latest` |
| Gradle | `%LOCALAPPDATA%\Android\Toolchain\gradle-dist\gradle-8.2`（腾讯镜像下载） |
| 网络 | 直连可用：`services.gradle.org`、腾讯云、清华镜像；`dl.google.com` 需走 Clash 代理 `http://127.0.0.1:7897`，已写入用户级 `%USERPROFILE%\.gradle\gradle.properties` |
| 构建产物 | `app/build/outputs/apk/debug/app-debug.apk` |

**构建与安装**（仅最后一步需要连接已授权的手机）

```
py tools/verify_project.py
py tools/test_behavior.py
.\gradlew assembleDebug --no-daemon --console=plain
.\gradlew :app:lintDebug --no-daemon --console=plain
powershell -ExecutionPolicy Bypass -File .\install-apk.ps1
```

脚本先执行 `adb install -r`；若被小米 HyperOS / MIUI 的「USB 安装管理」拦截（`INSTALL_FAILED_USER_RESTRICTED`），会自动回退到 `adb push` 到 `/data/local/tmp/` + `adb shell pm install -r`——这条通道不经过 USB 安装确认（`/sdcard` 不行，system_server 因 SELinux 读不到 fuse 文件）。手机端需先开启开发者选项 → USB 调试，并接受 RSA 授权弹窗。若要在 Windows 本机直接运行 APK 而不接手机，还需要安卓模拟器 / WSA，本机未安装。

### 真机验证（2026-11-05，小米 23117RK66C / Android 16 / SDK 36）

已实际装到手机并跑通，验证结果：

| 检查项 | 结果 |
| --- | --- |
| 应用安装 | `package:com.qingping.clean`，versionName 1.12，targetSdk 34 |
| 无障碍服务 | `enabled_accessibility_services` 含 `ClearScreenService`；`dumpsys accessibility` 显示 Bound services 已绑定，三种事件类型与 `notificationTimeout=60` 生效 |
| 前台守护服务 | `KeepAliveService` `isForeground=true`，`types=0x40000000`（`specialUse`），常驻通知 `qingping_guard` 已显示 |
| 权限与白名单 | `POST_NOTIFICATIONS` granted；`dumpsys deviceidle whitelist` 已含本应用 |
| 拦截功能 | 主界面显示「运行中」；SQLite `stats` 表实际写入跳过记录，`events` 明细同步落库；腾讯体育开屏广告约 0.75 秒被跳过（详见下节） |

Android 13+ 侧载应用开启无障碍时若遇到「受限设置」：设置 → 应用管理 → 清屏 → 右上角 ⋮ → 允许受限设置，再回无障碍页开启。小米还需要在开发者选项里允许 USB 安装，或直接用脚本的回退通道。

### v1.1 修复：腾讯体育开屏广告「统计涨了但广告还在」

真机复现后抓取 `uiautomator dump` 与 `adb logcat -s QingPing:V`，定位到三个叠加问题：

1. **漏扫**：开屏页的「跳过」由广告 SDK 异步渲染。窗口建立时控件树只有 1 个节点，约 600–900ms 后才出现 `text="跳过"` 的 `TextView`（`clickable=true`，`bounds=[1223,180][1398,292]`）；此后不再产生 `TYPE_WINDOW_CONTENT_CHANGED`。旧版只在事件回调里被动扫描，必然错过。
   → 新增**开屏期主动轮询**（0/130/280/450/650/900/1200/1600/2100/2800/3700/4700/5600ms），并稳定「窗口进入时间」避免被连续窗口事件重置。
2. **点击无效（真正的关键）**：`AccessibilityNodeInfo.ACTION_CLICK` 对这个自绘跳过按钮**返回 `true` 却不关闭广告**——广告 SDK 只处理真实 `MotionEvent`。旧版一旦 `performAction` 成功就不再尝试手势，于是永远点不动。
   → 改为**以 `dispatchGesture` 真实触摸手势为主**（点击节点 bounds 中心），`performAction` 仅作补充。
3. **统计假阳性**：旧版把「手势派发成功」当成「广告已跳过」，所以数字在涨、广告还在。
   → 改为**命中后继续轮询，直到「跳过」节点从控件树消失才记账**；节点仍在则最多重试 4 次。

修复后日志（`adb logcat -s QingPing:V`）：

```
scan result hit=false scanned=1 textNodes=0      # 0~480ms，广告还没渲染
match text=跳过 clickable=true bounds=Rect(1223, 180 - 1398, 292)
gesture 1310.0,236.0 -> true                    # 612ms，真实触摸
scan result hit=false scanned=140 textNodes=125 # 746ms，已切到内容页
SKIPPED com.tencent.qqsports via 跳过按钮        # 节点消失，确认成功
```

同期还加入**陀螺仪检测**（覆盖「转动手机 / 翻转手机」类互动广告的跳转防护）。日志保留在服务中，便于用 `adb logcat -s QingPing:V` 排查漏拦。

### v1.2 移除「右上角兜底点击」

v1.1 曾提供「找不到跳过按钮时点击右上角」开关，用于纯图片 / H5 广告。实机使用发现它在 QQ、微信等常规界面**频繁误触**，而真正命中的场景屈指可数，收益远小于代价，因此 v1.2 已彻底移除：设置开关、`K_FALLBACK` 配置常量、判定方法、坐标常量、触发记录 Map 与统计入口全部删除，服务在找不到「跳过」节点时**不再做任何坐标猜测**。

手动按包名添加绝对坐标规则始终可用。v1.3 又补了一种更安全的白名单条件规则（见下节），但**没有恢复全局兜底**。文字 / 控件 ID 规则、主动轮询、真实触摸手势、节点消失才记账不受影响。

### v1.3 白名单条件坐标规则（百度网盘自绘圆环广告）

百度网盘实测存在**两种开屏广告**：兰蔻那类右上角是原生 `TextView`「跳过 N」，v1.2 就能秒跳；另一类（SanDisk 存储卡素材、蓝色圆环「跳过」、底部「转动手机」、右下「AM广告」）的跳过按钮是自绘圆环，**控件树里没有可读文字节点**，文字 / ID 规则命中不了。数据库可佐证：该广告出现的时刻没有任何拦截记录，而前后其它应用的拦截记录正常，说明服务是活的，只是读不到按钮。

新增 `TYPE_IMG_AD_XY`（「图片广告坐标」）规则，value 用 **0–1000 千分比**（`906,67` → 屏幕宽 90.6%、高 6.7%），换分辨率仍落在右上角。触发需要**同时满足**：

1. 规则自带包名精确匹配（默认只有 `com.baidu.netdisk`，QQ / 微信等一概不匹配）；
2. 处于进入窗口后的开屏期（v1.5 起为 12 秒），且已过规则设定的延迟（默认 900ms，等广告素材渲染完，避免把启动白屏误判为纯图片广告）；
3. 本次及之前都**没有命中任何文字 / ID 跳过规则**（即确实读不到「跳过」）；
4. 根窗口是**全屏**（宽高 ≥ 屏幕 90%），排除更新弹窗 / Dialog；
5. 控件树**极简**（扫描节点 ≤ 60、含文字节点 ≤ 8），排除主界面（实测 113+ 节点 / 49+ 文字）；
6. 同一窗口最多点 2 次（应对广告渲染稍晚），**不会立即记账**；只有后续扫描发现页面节点/文字明显变多（已切到主界面）才确认成功并记一次统计。点了两次页面仍没变化就放弃，不产生假阳性。

默认规则在**首次启动时写入自定义规则列表**（用 `default_img_rule_added` 标记保证只写一次），所以在「管理拦截规则」里能看到、**长按可删，删了不会自己长回来**。用户也可以为其它 App 按包名添加同类规则，或改千分比适配不同机型。

这与被移除的全局兜底有本质区别：后者对任何应用、任何「看起来节点少」的页面都点右上角，才会在 QQ / 微信频繁误触；v1.3 是**包名白名单 + 全屏 + 极简 + 无跳过文字**四重限定，主界面和普通应用完全不触发。

### v1.4 修复 B 站搜索框误触

**现象**：在 B 站搜索框打字时偶尔自动「跳过」，统计里 `tv.danmaku.bili` 在几分钟内密集增加几十次。

**根因**（`adb logcat -s QingPing:V` 实证）：

```
match text=跳过开屏广告 clickable=false bounds=Rect(560,1216 - 952,1321)   # 屏幕中部的搜索建议
match text=Skip 3 clickable=true  bounds=Rect(1028,2911 - 1384,3089)       # 屏幕底部的按钮
```

两者都不是开屏右上角跳过按钮。叠加两个缺陷：

1. 旧版对**任何** `TYPE_WINDOW_STATE_CHANGED` 都重启 6 秒轮询。搜索框打字时输入法（`com.baidu.input_mi`）与应用窗口交替切换，轮询被反复重启，服务一直在扫描。
2. 内置文字规则是裸的 `跳过|...|skip`，配合 `find()` 包含匹配，于是「跳过开屏广告」、底部按钮「Skip 3」都被命中。

**四层修复**：

1. **轮询只在跨应用进入新应用时启动**：应用内切 Activity、输入法弹出/收起都不算开屏；用 `InputMethodManager.getEnabledInputMethodList()` 动态识别输入法包名（不硬编码），输入法窗口出现时直接停止当前轮询。`maybeSkip()` 也加 `polling && pkg.equals(pollPkg)` 守卫，事件回调不再单独触发扫描。
2. **输入框场景整棵树不点**：扫描分两遍，第一遍只探测不点击，发现聚焦的 `EditText` 就放弃整个窗口。
3. **文字规则完全匹配**：改成带 `^...$` 的正则，只接受 `跳过`、`跳过 4`、`Skip 3`、`5s 跳过`、`关闭广告` 这类短文本；「跳过开屏广告」「自动跳过片头片尾」不再命中。
4. **位置约束**：命中节点必须在屏幕上方 30%（`r.top <= screenH*0.3`）。真实开屏跳过按钮实测 top 约 157–292，误触节点 top 1216 / 2911 均被排除。**v1.6 起改为分层判定**（下半部一律拒绝，30%–60% 需强特征文字 / skip ID），见 v1.6 章节。

腾讯体育「跳过 4」、百度网盘「跳过 5」等真实开屏广告仍正常命中。

### v1.5 修复后台切回（热启动）广告拦不到

**现象**：B 站切到其它应用、过一段时间再切回时也会弹开屏广告，v1.4 拦不到。

**根因**：v1.4 为修搜索框误触给 `maybeSkip()` 加了 `polling` 守卫，同时轮询只跑 6 秒，等于把「事件驱动扫描」也一起关掉了——轮询结束后，即使广告窗口出现、控件树变化，服务也不再扫。日志实证：切回时 `window enter` / `poll start` 都正常、扫描满 6 秒，但控件树一直是主界面（92–96 节点 / 76 文字）；若广告比这 6 秒晚出现，就完全没有后续扫描。v1.3 每次 `TYPE_WINDOW_CONTENT_CHANGED` 都能触发扫描，所以能拦。

**修复（不回退 v1.4 的防误触）**：

1. `SPLASH_WINDOW_MS` 6 秒 → **12 秒**，主动轮询时间表延长到 11 秒（新增 6.8 / 8 / 9.5 / 11 秒）。
2. `maybeSkip()` 守卫放宽为「仍在本次进入应用的窗口期内，内容变化事件即可扫描」，不再要求轮询必须活跃。防误触改由 v1.4 的四层防护承担：聚焦 `EditText` 探测（两遍扫描，第一遍不点击）、`^...$` 完全匹配文字规则、命中节点必须在屏幕上方 30%、输入法窗口出现即停轮询。
3. 无障碍配置增加订阅 **`typeWindowsChanged`**，覆盖 Activity 只 resume、不发 `WINDOW_STATE_CHANGED` 的热启动场景。
4. `windowEnter` 仍只在跨应用进入时设置一次，因此最多 12 秒后自动停止，不会常驻扫描。

实测：B 站搜索框打字期间 skip 计数不变、日志无 `match text`；腾讯体育开屏广告仍正常跳过。

**改代码后重新编译**：

```
& "$env:LOCALAPPDATA\Android\Toolchain\gradle-dist\gradle-8.2\bin\gradle.bat" -p . assembleDebug --no-daemon
```

### v1.6 测试模式（自动截屏日志）与热启动拦截再修复

**① 可勾选的测试模式**

主界面「诊断」区新增开关 **「测试模式（拦截前自动截屏）」**，默认关闭；旁边是 **「查看测试日志 / 截图」** 入口。

- 开启后，服务在**执行点击 / 全局返回之前**调用 `AccessibilityService.takeScreenshot()`（API 30+）截一张 JPEG —— 必须截在动作之前，否则拍到的已经是主界面，没有诊断价值。
- 截图存到应用私有外部目录 `…/Android/data/com.qingping.clean/files/Pictures/qingping/`，**不需要存储权限、不需要 MediaProjection 授权**，其它应用读不到，可用 `adb pull` 取出。最多保留最近 60 张，旧的自动删除。
- `events` 明细表新增 `how`（拦截方式）与 `shot`（截图绝对路径）两列（DB v2，`ALTER TABLE` 升级，旧统计与明细全部保留）；测试日志页列出时间、应用名、方式、包名和缩略图，点击可看大图，「清空截图与日志」只删图片与截图关联、不动按应用统计。
- 服务配置必须声明 **`android:canTakeScreenshot="true"`**（API 30+ 起 `takeScreenshot()` 的硬性要求，否则抛 `SecurityException`）。因此**升级到 v1.6 后请把无障碍开关关闭再打开一次**让新能力生效；`dumpsys accessibility` 里 `capabilities` 从 33 变为 161 即表示已生效。系统无障碍说明里也写明了截屏用途。
- `FLAG_SECURE` 窗口（银行 / 支付类）系统会拒绝截屏，回调返回 `ERROR_TAKE_SCREENSHOT_SECURE_WINDOW`，日志记 `SHOT failed code=2`，不影响拦截本身。关闭开关后完全不截屏。

真机验证：腾讯体育开屏广告触发 `SHOT request` → `SHOT saved`（约 328 KB 的 JPEG），DB 明细写入 `how=跳过按钮` 与截图路径；拉出的截图正是完整广告页（右上角「跳过」、底部「翻转手机」互动广告）；测试日志页显示该条记录并能弹出大图。

**② 关于「v1.3 能稳定拦住 B 站切回去的广告」**

这条反馈指出 v1.4/v1.5 仍有回归。对比 v1.3，有两个差异会挡住热启动广告：

| v1.3 | v1.4–v1.5 | v1.6 的修法 |
| --- | --- | --- |
| 没有任何位置限制，任何位置的「跳过」文字都可能命中 | 一刀切要求命中节点在屏幕**上方 30%** | 改为**分层**：下半部（top > 60%）一律不点；30%–60% 中部只允许极短且完全匹配的「跳过 N」类文字，或 ID 明确含 `skip` / `close_ad` 的节点；「跳过开屏广告」这类搜索建议仍被完全匹配规则挡住 |
| 任何窗口事件都会刷新「进入时间」并重启轮询 | `windowEnter` 只在跨应用进入时设置；`TYPE_WINDOWS_CHANGED` 虽已订阅却未在代码里处理 | 新增 `onWindowsChanged()`：用 `getRootInActiveWindow()` 识别前台包名，跨应用变化、或静置超过 15 秒后再次出现窗口变化时，重新开一个 12 秒开屏窗口并启动轮询；带 250ms 节流、1.5 秒去重，并排除输入法、SystemUI、Launcher |

防误触的其余三层（聚焦 `EditText` 整棵树不点、`^…$` 完全匹配文字规则、输入法窗口出现即停轮询）全部保留；`onWindowStateChanged` 也补了 SystemUI / Launcher 过滤，避免下拉通知栏把轮询指向系统界面。

真机回归：B 站搜索框输入期间 skip 计数 **42 → 42 → 42 → 42**，6 次 `skip scan: focused input box`，无 `match text` / `SKIPPED`；腾讯体育 `match text=跳过 bounds=Rect(1223,180-1398,292)` → 正常 SKIPPED，计数 **15 → 16**；工程自检 **106/106**。

**如实说明**：B 站热启动广告的投放是随机的，本轮用 18 秒 / 70 秒间隔复现仍只回到信息流，没能现场拍到热启动广告被点掉的那一帧；验证到的是「位置约束恢复 + 窗口重新进入路径补齐 + 防误触不退化 + 正常广告不误伤」这套机制。开启测试模式后，下次再遇到漏拦，测试日志里会留下**广告出现瞬间的真实截图**，配合 `adb logcat -s QingPing:V` 就能精确判断是读不到文字、位置被拦还是根本没扫描。

### v1.7 的错误诊断（改动已全部回退，见 v1.8）

> ⚠️ 本节是一次**判断错误**的记录，保留用于说明为什么 v1.7 无效。v1.7 围绕「扫描时机」做了一堆改动（同包重新进入判定、输入法不再停轮询、无包名窗口事件补包名、控件树不可用时 150ms 重试、重进阈值缩短），**全部已回退**。用户实测没有任何改善。
>
> 错在把 `match text=跳过 03` 解读成「广告 SDK 异步渲染按钮、按钮出现得晚」。实际上用户手动可以在广告出现瞬间点掉，按钮一直都在；真正的原因是**清屏自己的控件树遍历太慢**（见 v1.8）。v1.7 去优化「什么时候扫」，而瓶颈是「一次扫描要花几秒」。

**现象**：百度网盘开屏广告要等约 3 秒才被点掉，比早期版本明显慢。

**诊断**（`adb logcat -v threadtime -s QingPing:V`，连续冷启动多轮取时间线）得到两层结论：

1. **广告本身是异步渲染的，这部分清屏改不了。** 命中日志里的文字是 `跳过 05` / `跳过 4` / `跳过 03`——倒计时还剩好几秒，说明按钮刚出现不久；而且 `match text` 与 `gesture` 只差 2–3ms，即**按钮一出现就被点掉了**。更早的一轮日志也显示：启动后 386ms 控件树已可读（74 节点 / 34 文字），但 `hit=false`，因为那时广告页还没有「跳过」节点。清屏无法点一个不存在的按钮，广告 SDK 什么时候渲染它，决定了等待时间的下限。
2. **但 v1.4 修搜索框误触时确实引入了几个放大等待的回归**，这才是"以前没这么慢"的原因：

| 回归点 | 表现 | v1.7 修法 |
| --- | --- | --- |
| `sameApp` 只看上一个窗口包名，重复冷启动同一个 App 被当成「应用内切 Activity」 | 不开新的开屏窗口，沿用上一轮快过期的 12 秒窗口；日志出现 `scan … elapsed=11049`，只剩稀疏的事件驱动扫描 | 距上次为该包开窗口超过 `FRESH_WINDOW_MS=5000` 时，同包窗口事件也算重新进入，日志标记 `(restart)`；有 `pendingSkip` 等待确认时不刷新 `enter`，避免记账 key 失效 |
| 输入法窗口事件无条件 `stopSplashPoll()` | 启动过程中输入法短暂闪现就把整轮主动轮询废掉，实测空转 2.3 秒 | 输入法事件不再刷新窗口、也不打断轮询；保留 `lastPkg` / `lastWindowAt` 更新与跳转判定。聚焦输入框探测 + 完全匹配 + 位置约束已足以防误触 |
| `TYPE_WINDOWS_CHANGED` 大多不带包名，代码在 `p == null` 处直接 `return` | 开屏过渡期最密集的这类事件被整个丢弃，主动轮询一旦被打断就长时间不扫描 | 无包名时用当前 `pollPkg` 补上，继续走 `maybeSkip()` 做事件驱动扫描 |
| 启动动画期间 `getRootInActiveWindow()` 返回 SystemUI 过渡层或 null（诊断日志里连续 11 次） | 轮询时间表的点位被当作「扫过了」消耗掉，开屏前几秒形成扫描盲区 | `maybeSkip()` 改为返回「是否真正完成扫描」；控件树不可用时**不推进时间表**，150ms 后重试；窗口过期 / 冷却 / 节流属于正常状态，不重试 |
| `onWindowsChanged()` 重进阈值 15 秒偏长 | 只发 `TYPE_WINDOWS_CHANGED` 的冷启动 / 切回要等 15 秒才重开窗口 | 降到 6 秒，并把「刚开窗口」的去重从 1.5 秒提到 5 秒，保证广告期内 `enter` 稳定 |

**真机验证**（versionCode 8 / versionName 1.7）：冷启动百度网盘 4 轮，文字规则都能命中并 SKIPPED（其中一轮是自绘圆环广告，走 `图片广告坐标` 规则成功）；B 站搜索框 skip 计数 **42 → 42 → 42**；腾讯体育 **21 → 22** 正常跳过；自检 **106/106**。

**边界说明**：日志里 `跳过 05`→`跳过 03` 的倒计时说明广告 SDK 通常在开屏后 1–3 秒才把「跳过」节点放进控件树，这段时间没有任何可点的目标。v1.7 消除了清屏自身造成的额外等待，但**无法让广告提前渲染出按钮**。若想在这段空窗期就点右上角，只能加坐标规则（会像 v1.2 之前那样在 QQ / 微信误触，用户已明确否决），或在「管理拦截规则」里为百度网盘单独配一条带延迟的坐标规则——代价是某次启动没有广告时可能误点主界面右上角，需自行权衡。

**排查提示**：覆盖安装后若系统显示已绑定却没有扫描日志，检查清屏主界面运行状态和 `accessibility service connected` 日志。必要时在系统设置中只关闭再开启清屏的无障碍服务，保留其他服务和自动熄屏设置。

### v1.8 重做：真正的根因是控件树遍历太慢

用户开启测试模式自测并保留截图与 logcat，明确指出「手动点可以在广告出现的瞬间关掉」——这否定了 v1.7 的「按钮异步渲染」结论。**v1.7 围绕扫描时机的改动已全部回退**（同包重新进入判定、输入法不停轮询、无包名事件补包名、150ms 重试、重进阈值缩短），回到 v1.6 的清晰逻辑后重新实现扫描。

**真因**（用户自测的 logcat 时间线）：

```
02:06:43.318  window enter com.baidu.netdisk
02:06:43.828  scan … elapsed=299
02:06:46.188  scan result hit=false scanned=91 textNodes=39   ← 这一遍遍历花了 2.36 秒
02:06:46.196  scan … elapsed=2873
02:06:47.732  match text=跳过 5                              ← 又过了 1.5 秒才命中
```

`AccessibilityNodeInfo.getChild(i)` 是**逐节点跨进程调用**，146 个节点的一次完整递归实测 1.5–2.4 秒（极端情况 5 秒）。而 v1.4 为防 B 站搜索框误触引入「两遍遍历」（第一遍只探测输入框、第二遍才点击），耗时直接翻倍。清屏不是等广告按钮出现，是**卡在自己的扫描里**；用户手动点当然瞬间就关掉。

**修复：把查询交给系统侧一次做完，绝不按常规全树递归**

| 步骤 | 做法 | IPC 次数 |
| --- | --- | --- |
| 输入框探测 | `root.findFocus(FOCUS_INPUT)` 一次取回聚焦节点，检查是否 `EditText` | 1（取代整棵树的 probe 遍历） |
| 找跳过按钮 | `root.findAccessibilityNodeInfosByText("跳过" / "skip" / "关闭")` | 3（系统侧同时匹配 text 与 contentDescription） |
| 防误触 | 对返回节点在本地跑 `matches()`：完全匹配正则、文本长度、控件面积、屏幕位置、聚焦输入框 | 0 |
| 兜底 | 每个开屏窗口**最多一次**、限 120 节点的树遍历，用于覆盖控件 ID / 自定义正则规则并给白名单图片广告规则提供页面复杂度统计；**推迟到开屏 2 秒后**执行，把按钮最高频出现的前 2 秒全部留给快速路径 | ≤1 次 |

`scan result … cost=NNms` 日志用于观测每次扫描耗时。返回的候选节点仍需过原有的完全匹配与位置约束，所以搜索建议「跳过开屏广告」不会被点。

**真机验证**（versionCode 9 / versionName 1.8，用户授权测试期间关闭自动熄屏，测完已恢复 5 分钟原值）：

| 指标 | v1.7（用户自测） | v1.8 |
| --- | --- | --- |
| 启动 → 命中 | 4.41s / 4.67s | **平均 2.56s**（6 轮：2.19 / 2.45 / 2.63 / 2.83 / 2.69s） |
| 命中那次扫描耗时 | 1.5–2.4 秒 | **44–281ms**（cost 平均 194–422ms） |
| 命中时按钮倒计时 | `跳过 03` | `跳过 5` / `跳过 04`（截图确认） |

剩余约 2.5 秒是**应用冷启动 + 广告页渲染**：截图显示清屏在「跳过 5」（广告刚开始）就点了，与用户手动点的时机一致；广告页还没显示时不存在可点的按钮，任何方案都点不了。

回归：B 站搜索框输入「跳过开屏广告」→ `findFocus` 拦截 **14 次**，skip 计数 **42 → 42**，零 `match text`；腾讯体育 **24 → 25** 正常跳过（`quick match`）；工程自检 **106/106**。

### v1.9 修复 B 站开屏广告拦不住（v1.4 的历史误判）

**现象**：B 站开屏广告无法跳过。日志显示进入 B 站后扫描 3 秒、每次 `cost` 只有几十毫秒，但全部 `hit=false`——不是性能问题，是根本没匹配上。

**根因**（`adb shell uiautomator dump` 抓开屏页控件树，185 节点，含 `splash_layout`、`label_ad="Ad"`、`上滑进入京东`）：

```
text="Skip 3"  resource-id="tv.danmaku.bili:id/count_down"  clickable=true
bounds=[1050,2873][1384,3040]      ← 屏幕右下角，top/屏高 ≈ 0.90
```

**B 站把开屏跳过按钮放在右下角**。而 v1.4 修 B 站搜索框误触时，把当时日志里的「底部 `Skip 3` (y≈2911)」误判成误触按钮，加了「命中节点必须在屏幕上方」的位置约束（后来放宽成下半部一律拒绝）。于是从 v1.4 起，B 站真正的开屏跳过按钮就一直被排除——这是历史遗留误判，不是 v1.8 引入的。搜索框误触的元凶其实是搜索建议「跳过开屏广告」（不完全匹配），与这个 `count_down` 节点无关。

**修复**（`matches()` 的位置约束改为白名单式）：

- 引入「高置信度信号」`strong`：**极短且完全匹配**的 `跳过 N` / `Skip N` 文字，或 ID 含 `skip` / `close_ad` / **`count_down`** 的节点。这类节点无论位于屏幕何处都放行。
- 其余节点仍要求位于屏幕上半部（<60%），中部需强特征；搜索建议「跳过开屏广告」既不匹配完全匹配正则、ID 也不含跳过字样，继续被排除。
- 内置的 `^…$` 文字正则本身大小写不敏感，`Skip 3` / `Skip 5` 能正常命中；快速路径的 `findAccessibilityNodeInfosByText("skip")` 也查得到它。

**真机验证**（versionCode 10 / versionName 1.9）：

| 检查项 | 结果 |
| --- | --- |
| B 站开屏广告 | 冷启动 **5/5 轮**全部 `quick match text=Skip 5/Skip 3` → `gesture 1217,2956` → SKIPPED，计数 **42 → 47** |
| 搜索框防误触 | 广告跳过后输入「跳过开屏广告」，B 站计数 **49 → 49**（零变化），零 `match text` |
| 百度网盘 / 腾讯体育 | 分别 **57→59**、**25→26**，正常跳过，未退化 |
| 工程 | 自检 **106/106**，BUILD SUCCESSFUL |

自动熄屏保持用户的 5 分钟原值，测试模式保持用户开启状态。

### v1.10 运动世界校园：按包名白名单的「应用专属增强」

**需求**：运动世界校园（`com.zjwh.android_wh_physicalfitness`）广告形态多变，且互动广告（「扭动或点击了解更多」）会跳第三方应用，现有规则拦不住。要求只对这一个应用启用特殊规则，其它应用不受影响。

**诊断证据**：

| 来源 | 发现 |
| --- | --- |
| 用户截图 | 左上角胶囊 `2S \| 跳过`（带竖线分隔符，内置 `^…$` 正则不命中）；顶部横幅有灰色圆形 × 关闭按钮 +「广告」标识；底部「扭动或点击了解更多内容 / 跳转详情或第三方应用」 |
| 真机控件树（185/81 节点） | 另一形态是 `content-desc="关闭"`、`id=…/ad_close`、`clickable=true`、`bounds=[1306,2324][1359,2377]`（右下角）——既没有「跳过」文字，ID 也不含 `skip`/`close_ad`，还被位置约束排除 |
| 日志 | 扫得很快（`cost` 几十毫秒）但全 `hit=false`，属于「匹配不上」而非性能问题 |
| 跳转侧 | `BlockEngine` 只把应用商店 / 浏览器当落地页，美团 / 京东等普通 App 不匹配；广告点击先产生 `TYPE_VIEW_CLICKED` 又被当成「用户主动操作」放行 |

**实现**：新增规则类型 `TYPE_SPECIAL_PKG`（规则页显示「应用专属增强」），首次启动写入一条**可长按删除的自定义规则**，默认包名 `com.zjwh.android_wh_physicalfitness`。用户也可在规则页给其它应用添加同类规则（填具体包名，内容填 `special`）。仅对白名单包名生效：

| 维度 | 专属增强行为 | 其它应用 |
| --- | --- | --- |
| 文字 / ID | text 或 contentDescription 含「跳过 / skip / 关闭 / close / × / ✕」且长度 ≤ 24；或 ID 含 `skip` / `close` / `count_down` / `splash` | 原完全匹配正则 + 内置 ID 片段 |
| 位置 | **完全不限**（覆盖左上角跳过、右下角 ad_close、横幅 ×） | 上半部，中部/底部需强特征 |
| 快速查询关键词 | 增加 `×`、`✕`、`close` | `跳过` / `skip` / `关闭` |
| 扫描窗口 | 启动后 **5 分钟**；时间表跑完后每秒扫一次；成功后不停轮询 | 12 秒，成功后停轮询 |
| 兜底树遍历 | 每 1.5 秒一次、预算 200 节点，覆盖纯图片 / 纯 ID 关闭按钮 | 每开屏一次、预算 120、推迟到 2 秒后 |
| 跳转拦截 | **3.5 秒窗口内任何跨包切换都返回**（忽略「用户主动点击」例外、不在乎目标是不是应用商店），仅当 `from` 是白名单包 | 原 `JUMP_WINDOW_MS=1200` + 落地页名单 + 主动点击例外 |

同时修掉一个通用 bug：`onWindowsChanged()` 先前会抢在 `TYPE_WINDOW_STATE_CHANGED` 之前更新 `lastPkg` / `lastWindowAt`，把跨包切换抹平成「同一应用」，**这才是跳转拦截时灵时不灵的根因**；现在它只刷新开屏窗口，不碰跳转状态机。另外新增 `jump decision … reason=…` 日志便于排查。

**真机验证**（versionCode 11 / versionName 1.10）：

| 检查项 | 结果 |
| --- | --- |
| 开屏广告 | 冷启动 3/3 轮 `quick match text=5S \| 跳过 / 4S \| 跳过` → 手势 → SKIPPED，该包 skip **8 → 11** |
| 跳出拦截 | `jump decision com.zjwh… -> com.sankuai.meituan gap=3197 special=true block=true reason=专属严格拦截`，前台返回原应用 |
| 进入不误伤 | 从腾讯体育切进专属应用：`special=false`，前台正常停留，不会被弹回 |
| 隔离性 | B 站 **62→63**（搜索框输入后 63→63 零误触）、百度网盘 **63→64**、腾讯体育 **27→28**；回归期间「专属严格拦截」触发 0 次 |
| 规则页 | 可见 `自定义 · 应用专属增强 · com.zjwh.android_wh_physicalfitness`，长按可删 |
| 工程 | 自检 **106/106**，BUILD SUCCESSFUL |

**副作用（需知悉）**：专属应用启动后的 5 分钟窗口内，**你主动从它跳到别的应用也会被自动返回**（例如分享到微信）。系统无法区分「广告跳转」和「主动跳转」。不想要时：到「管理拦截规则」长按删掉这条专属规则，或临时关掉主界面的「误触跳转自动返回」。

**边界**：广告 SDK 形态仍在变（同一 App 已实测到 `2S | 跳过`、`4S | 跳过`、`ad_close` 关闭按钮三种），无法保证 100% 覆盖。遇到新的漏拦样式，开启测试模式留一张截图 + `adb logcat -s QingPing:V`，按节点文字 / ID 补一条规则即可。

### v1.11 不碰位置权限授权窗口 + 后台定位问题的调查结论

**用户诉求**：运动世界校园每次跑步都要手动勾选「仅本次允许获取我的位置」。不给「始终允许」是因为该 App 会在没运行时继续定位，手动终止后过一会又自启。清屏不能把这个授权窗口拦掉；除非能解决后台定位 / 自启，否则弹窗必须留给人工选择。

**根因**：位置授权对话框属于独立系统包 `com.android.permissioncontroller`（小米可能是 `com.miui.permcenter` / `com.miui.securitycenter`），它既不在 `BlockEngine.EXCLUDED` 系统窗口白名单里，也不被 v1.10 的 `isSystemUi()` 识别。弹窗出现时是一次跨包窗口切换，而专属应用正处于 5 分钟严格拦截窗口内 → `onWindowSwitch` 返回 `专属严格拦截` → 一条 `GLOBAL_ACTION_BACK` 把弹窗关掉，用户根本来不及勾选。

**修复（四层，最小改动、不影响广告拦截）**：

| 层 | 改动 |
| --- | --- |
| 事件入口 | `onAccessibilityEvent` 拿到包名后先判 `BlockEngine.isAuthPrompt(pkg, className)`；命中即 `return`：不扫描、不点击、不返回、**不更新 `lastPkg` / `lastWindowAt`**，弹窗前后状态连续，勾完权限回到 App 不会被误判成跳转 |
| 窗口层级事件 | `onWindowsChanged()` 遇到授权窗口直接返回，不刷新 `windowEnter`、不把轮询切到系统包 |
| 轮询 / 扫描 | `onWindowStateChanged` 与 `maybeSkip` 各加一道授权窗口判断，确保 Handler 驱动的轮询也不会在弹窗上找「跳过」 |
| 跳转白名单 | `BlockEngine.EXCLUDED` 补 AOSP / Pixel / 小米 / 三星 / ColorOS / vivo / 华为的权限控制器包名，作为第二层保险 |

判定收敛到**纯 Java** 的 `BlockEngine.isAuthPrompt()`，可脱离 Android 单独编译推演。覆盖 AOSP `com.android.permissioncontroller`、`com.google.android.permissioncontroller`、`com.miui.permcenter`、`com.miui.securitycenter`、`com.android.packageinstaller`，以及类名含 `GrantPermissions` / `PermissionDialog` / `RequestPermissions` / `AppOps` 的窗口；普通应用包名不误判。

**验证**（versionCode 12 / versionName 1.11）：

- 用 JDK 17 单独编译运行 `BlockEngine` 的单元验证 **15/15 通过**：授权窗口识别 10 项、`EXCLUDED` 2 项、以及 `专属应用 → 权限弹窗 = 不返回（系统窗口）` / `专属应用 → 美团 = 仍严格拦截` 3 项。
- 真机：v1.11 已覆盖安装、服务彻底重绑、`accessibility service connected`；广告拦截仍 `quick match text=跳过` → `gesture` → 按钮从控件树消失。
- **如实说明**：该 App 只在进入「校园跑」功能时请求位置，启动时只弹广告，主界面没有可直接触发的入口，因此这轮没能现场拍到真实的位置授权弹窗。单元验证覆盖了判定与跳转链路，事件入口是「直接 return、根本不走 `onWindowSwitch`」，下次跑步时可直接确认弹窗能停留。
- 工程自检 **106/106**，BUILD SUCCESSFUL，v2 签名有效。

**关于「后台持续定位 / 终止后自启」能不能由清屏解决——结论是不能**，这是系统权限边界，不是实现缺陷：

- 本机实测状态：`ACCESS_FINE_LOCATION granted=false, flags=[…ONE_TIME…]`（用户勾的「仅本次允许」已按系统规则失效）、`ACCESS_BACKGROUND_LOCATION granted=false`、AppOps `FINE_LOCATION: foreground`。**系统已经拒绝纯后台定位**，但该 App 持有 `FOREGROUND_SERVICE_LOCATION`，用前台服务持续拿位置（`MONITOR_LOCATION: allow (running)`），对系统而言前台服务算「前台」。
- 普通应用（包括无障碍服务）没有 `FORCE_STOP_PACKAGES`（签名级）、`MANAGE_APP_OPS_MODES`、shell UID 或设备管理器权限，**无法强停、冻结、撤销或修改另一个 App 的权限，也无法禁止它的 `BOOT_COMPLETED` / 推送 / JobScheduler 自启**。清屏最多能做到「检测到它在后台时发通知提醒」，不能从源头掐断。
- 真正可行、本机已验证可用的手段（都需要 adb / Shizuku / root 之一）：

  | 手段 | 命令 / 方式 | 实测结果 |
  | --- | --- | --- |
  | 系统级暂停包 | `adb shell pm suspend com.zjwh.android_wh_physicalfitness`（跑步前 `pm unsuspend`） | 成功，`dumpsys package` 显示 `suspended=true`，状态持久；配合 `am force-stop` 结束现存进程效果最好。已用 `pm unsuspend` 还原 |
  | 限制后台运行 | `adb shell appops set <包名> RUN_ANY_IN_BACKGROUND ignore` | 可设置并生效（`ignore`），已还原为 `allow`；但前台定位服务不受它约束，单独用不够 |
  | 不连电脑 | Shizuku + 小黑屋 / 冰箱 / App Manager，在手机上一键冻结 / 解冻 | 本质是让手机端 App 以 shell 权限执行上面的 `pm suspend`，无需 root |
  | 系统设置（较弱） | HyperOS「自启动管理」关掉 + 省电策略限制 + 位置权限「仅在使用中允许」 | 能显著减少自启，但推送 / 闹钟仍可能拉起，不保证 |

  若以后要让清屏自己提供「一键冻结」，需要集成 Shizuku（会引入第三方依赖，且要求用户先装 Shizuku 并授权），当前工程保持零第三方依赖，未擅自加入。

**顺带发现（未改动）**：专属应用点击「跳过」后若恰好发生 `windows changed -> reenter`，`windowEnter` 被刷新，`pendingSkip` 的 `pkg@enter` key 失效，这一次拦截可能**不记入统计**（广告本身已被点掉）。只影响计数，不影响拦截；因为涉及扫描时机，本版没有顺手动它。

### v1.12 修复「熄屏一段时间后解锁弹广告拦不住」

**现象**：B 站有时会在熄屏一段时间、再解锁时弹开屏广告，清屏拦不到。

**两个叠加原因**：

1. **无障碍服务被挤掉了**。排查时 `enabled_accessibility_services` 里只剩小米钱包的「随选朗读 / 钱包AI记账」，清屏进程和日志都是 0。多无障碍服务共存时，某些 ROM 的设置页会覆盖整个列表。`KeepAliveService` 每分钟都在用 `AccessibilityUtil.isEnabled()` 巡检并发提醒，但这台手机**开着勿扰模式（DND）**，通知被静音，所以不容易察觉。已在恢复时把两个服务都写进列表（`:` 分隔），不再覆盖用户已有的开关。
2. **熄屏→解锁不发任何窗口事件**。「从桌面切回应用」至少会触发 `TYPE_WINDOWS_CHANGED`，但熄屏再解锁回到原来那个 App 时，前台包名、Activity 栈、窗口层级全都没变，只是屏幕状态变了，`onWindowStateChanged` / `onWindowsChanged` 都不会被调用 → 永远不开扫描窗口。v1.11 及之前只依赖窗口事件，这条路径是盲区。

**修复**：动态注册屏幕广播，补齐这条链路（不改任何扫描时机与规则）：

| 环节 | 做法 |
| --- | --- |
| `ACTION_SCREEN_OFF` | 记下熄屏时刻 |
| `ACTION_USER_PRESENT` | 真正解锁时触发 `triggerUnlockScan()`；熄屏不足 **20 秒**忽略，避免频繁亮屏误触 |
| `ACTION_SCREEN_ON` | 个别 ROM 不发 `USER_PRESENT`，6 秒后兜底触发一次 |
| 探测 | 解锁后 Keyguard 消失 / Activity resume 需要时间，按 400 / 1000 / 1800 / 2800 / 4200ms 多次读取前台包名；SystemUI、输入法、授权窗口、桌面、本应用全部排除 |
| 去重 | 同一次解锁 10 秒内只处理一次；若窗口事件已经先开了窗口，`unlock probe already armed` 直接跳过，不重复启动轮询 |
| 状态机 | 只刷新 `windowEnter` 并 `startSplashPoll`，**绝不改 `lastPkg` / `lastWindowAt`**，避免把后续跨包跳转判成「同一应用」 |
| 边界 | `screenOffAt == 0`（服务在熄屏期间被回收后重连）时仍然扫描，因为收到 `USER_PRESENT` 本身就是刚解锁的可靠信号 |

v1.4 的四层防误触（聚焦输入框探测、完全匹配文字正则、位置约束、SystemUI 过滤）全部保留，没有新增任何坐标猜测。

**真机验证**（versionCode 13 / versionName 1.12，小米 23117RK66C / Android 16）：用真实熄屏 + PIN 解锁复现，**3/3 轮**都弹出了 B 站热启动广告并被点掉。一次完整时间线：

```
01:00:20.040  screen off                          ← 熄屏
01:00:44.977  screen on                           ← 点亮
01:00:48.230  windows changed -> reenter tv.danmaku.bili idle=300478
01:00:48.230  poll start tv.danmaku.bili
01:00:48.259  quick match text=Skip 5             ← 解锁后 21ms 扫到右下角跳过按钮
01:00:48.259  gesture 1206.0,3000.0 -> true
01:00:48.472  SKIPPED tv.danmaku.bili via 跳过按钮
01:00:48.482  user present / unlock scan start offFor=28442
01:00:48.886  unlock probe already armed tv.danmaku.bili delta=677   ← 正确去重
```

说明：这一轮窗口事件比广播早 252ms 先开了窗口，广播探测检测到已开启便跳过；两条路径互补，任一路径到达都能拦。另外两轮同样是 `unlock scan start` / `quick match` / `SKIPPED` 各 1 次。

**回归**：B 站搜索框输入「跳过开屏广告」→ 计数 **118 → 118**（零误触）、`focused input` 拦截生效；百度网盘 **64 → 65**、腾讯体育 **28 → 29** 正常跳过；工程自检 **106/106**，BUILD SUCCESSFUL，v2 签名有效。

**使用提醒**：如果以后又发现「完全不拦了」，先看主界面是否显示「运行中」，或执行 `adb shell settings get secure enabled_accessibility_services` 确认清屏还在列表里。勿扰模式会静音巡检通知，建议在系统「勿扰模式 → 通知」里给清屏的告警加豁免。

### v1.14（versionCode 15）开屏会话与动作确认

- 每轮开屏单独管理兜底遍历、点击次数、手势回调和截图。普通应用在 2 秒后最多遍历一次。配置较长的图片广告延迟时，推迟到规则可用时采样，不沿用旧页面的节点数。
- 执行手势前复查窗口、包名、输入焦点和候选控件。只用 `dispatchGesture`，移除并行 `ACTION_CLICK`。手势完成后，两次有效扫描都找不到跳过节点才计数。只靠控件 ID 命中的按钮按完整 ID 复查。四次尝试后仍可见、取消、复查失败均不直接记成功。
- 绝对坐标与图片坐标都要求具体包名。历史通配规则仍在列表中，但已停用。每次开屏最多派发一次坐标手势，无法核实的坐标点击不计成功，也不关联测试截图。旧版累计数据保留。
- `BACK` 仅针对当前可确认的目标包。重试有时间和次数上限，确认已回到来源包才统计。重新从桌面打开同一个应用会开启扫描，支付与授权回跳仍受保护。
- `tools/test_behavior.py` 用 JDK 17 运行跳转、会话和控件树测试。`tools/stubs` 仅在本机测试时参与编译。模拟节点不能替代厂商 ROM 的真机验证。

### v1.15（versionCode 16）窗口状态、解锁补扫与扫描预算

- `WindowTracker` 只在窗口状态事件通过跳转判定后更新来源和时间。窗口层级变化、解锁探测只能开扫描窗口。支付回跳、桌面重开、系统授权和被拦目标分别有事件序列回归测试。
- `ScreenReceiver` 监听熄屏、亮屏和解锁广播。`UnlockController` 按熄屏周期去重，在亮屏时固定熄屏时长，等待解锁的时间不计入 20 秒门槛。保留 6 秒兜底和五个探测时点，首个有效前台已开窗后取消余下探测。
- 每次开屏复用包名筛选结果和已解析坐标。慢查询后跳过已错过的轮询时点。先系统侧查询，普通应用至少 2 秒后才允许一次最多 120 节点的遍历。兜底遍历在节点之间检查 120 毫秒预算，未完成采样时禁止坐标点击。正在进行的系统调用仍可能超过预算。
- 日志中 `cost` 是当轮扫描总耗时，`nodes` 和 `fallbackMs` 分别是兜底访问节点数与遍历耗时。`incomplete=true` 表示采样不完整。

### v1.16（versionCode 17）运动世界校园专属增强

- 仅在启用运动世界校园专属增强时生效。首页悬浮广告按 `tianmu_suspend_iv_close` 等关闭控件 ID 查询，派发前复查位置。无关闭按钮的轮播图不点击。普通“关闭”需要广告上下文，排除“关闭验证”。
- 前五分钟轮询，之后由内容变化触发限频扫描。坐标规则限于前 12 秒。连续广告逐个复查原按钮，确认消失后才记账。
- 从运动世界校园跳到已知广告目标时，开屏期结束后仍尝试返回。缺少窗口状态事件时延迟复核前台。主动打开同类外链也可能被返回，可在管理规则中关闭该应用的专属增强。
- 真机已观察到悬浮广告和首页横幅。最新关闭规则仅本地验证，尚未复现用户报告的随机强制跳转。

### v1.17（versionCode 18）控件匹配、点击确认与失败重试

- 内置 ID 按下划线和驼峰词段匹配，排除 `download_close` 等碰撞。自定义 ID 保留片段匹配。文字和 ID 规则的延迟从本次开屏开始计算，多条规则独立生效。发现延迟目标后，到期重新查询并验证当前位置。
- 派发后区分仍在、移位、无法判断和消失。移位或无法判断时停止本次点击，连续两次确认消失才记账。手势取消和重试耗尽都保留本次会话的失败记录，重新加载规则不会清空。
- 规则变更时通知服务刷新。每次开屏只在两秒后做至多一次 120 节点兜底遍历。后续继续按文字和已知校园关闭 ID 查询，迟到且只有未知 ID 的按钮可能漏检。校园跳转策略不变。
- SQLite 明细插入失败时回滚汇总变更。使用 `py tools/test_behavior.py` 运行 JVM 回归。

### v1.18（versionCode 19）扫描预算与异步统计

- 开屏前三秒最短扫描间隔 120 ms，随后 240 ms。专属长驻页面在 12 秒后降低主动轮询频率，一分钟后主要由内容变化触发。手势确认单独保留短间隔。
- 新目标查询使用 120 ms 软预算，包含活动窗口、输入焦点、快速查询和兜底遍历。已进入的系统调用无法中断，实际耗时可能超过预算。慢查询结束后留出 120 ms，未查完的关键词下一轮优先。采样不完整时禁止坐标点击。
- 日志中 `cost` 表示本次扫描至结果返回的时间，`rootMs`、`focusMs`、`searchMs` 分别记录窗口读取、可用性检查和搜索，`totalMs` 包含本轮同步处理，不含异步回调和数据库执行时间。
- 统计写入、清空和守护通知刷新使用同一后台队列。事件时间取确认时刻，250 ms 内的通知刷新请求合并。异常终止进程时尚未写入的事件可能丢失。

### v1.19（versionCode 20）开屏控制器与专属广告策略

- `SplashController` 为每次开屏分配独立任务，持有本轮扫描器和待确认目标。熄屏、受保护窗口、切换应用或停用跳过时撤销相关任务，旧手势的回调不能影响新会话。系统手势和统计仍通过 `ClearScreenService` 执行。
- 主动轮询结束后，已完成的手势仍可在本次派发后的 3 秒内复查。关闭动画未结束或暂时取不到窗口时继续等待，确认、取消或超时后停止。不可验证的坐标手势不重试、不统计。
- `SplashPolicy` 默认使用通用规则。仅白名单开启且包名准确匹配时使用 `CampusAdPolicy`，集中维护关闭控件 ID、广告上下文和长驻频率。跨包标签不能作为关闭证据，已知广告图片、容器和横幅本身不可点。跨应用跳转判定保持 v1.18 行为。
- `py tools/test_behavior.py` 包含虚拟时钟下的开屏控制器联测，覆盖同包重开、旧回调、授权和锁屏、手势拒绝、确认超时、规则重载和解锁去重。

### v1.20（versionCode 21）通用跳转状态机重构

- 新增 `JumpState` 按包名独立持有 `userClick`、`autoClick`、`shake`、`cooldown` 与 `abandoned(from, target)` 状态（带单调时间保护），并在切换提交新包时自动清理旧包交互状态，消除进程级静态可变时间戳造成的跨包串扰。
- `BlockEngine.onWindowSwitch` 保持无状态纯判定；`KeepAliveService` 通过 `ClearScreenService.onShakeDetected` 写入前景包摇动状态。
- 新增 `JumpCoordinator` 负责 BACK 派发、轮询、人工介入/桌面/第三方打断取消及失败恢复：两次 BACK 失败或已派发 BACK 后超时均标记 `abandoned` 并立即停止轮询，不改写 `lastPkg`，等待后续有效窗口事件恢复来源归属。

### v1.21（versionCode 22）今日计数与测试日志

- SQLite v3 单独记录每日拦截总数。一天内超过 500 次时，今日计数仍继续增长。明细和 CSV 仍限最近 500 条。清空统计会同时清除按应用汇总、每日计数与明细。只清空测试截图和日志时保留拦截计数。
- 新记录按确认时手机所在时区的日期归账。升级时保留原有汇总与明细，从现有明细回填昨天和今天。旧版本已裁掉的明细无法恢复日期，升级当天可能仍有少计。
- 缩略图和大图在后台读取和解码。列表复用行时取消旧请求，刷新列表会清空缩略图缓存并重新读取文件。缺失或无法解码的截图会标为不可用。
- [存储回归](docs/contracts/storage.md)使用隔离数据库和合成图片，可在 Android 设备上验证升级、裁剪、回滚和图片加载，无需覆盖安装。

### v1.21 后续重构（版本号不变）

- 首页、统计和测试日志改为后台查询。统计列表与汇总同步更新，快速切换排序或退到后台后旧结果失效。守护通知先显示状态，再加载计数。
- 统计页后台加载应用图标和名称。测试日志复用行时取消旧任务，清空截图后迟到的保存或记账回调不会恢复原图和路径。
- 导出 CSV 时先读取最近 500 条明细，再在独立线程写入应用外部文件目录的 `qingping_stats.csv`。成功后替换旧导出，失败保留原件。清空统计不会删除已导出的文件。
- 规则延迟留空仍按 0 毫秒处理，越界和溢出值拒绝保存。首次写入默认规则时一并保存初始化标记，删除后不会重新添加。首页可见时随服务连接状态更新，无需离开再返回。
- 沿用 SQLite v3 和现有拦截策略。补充 Android 12 及以上的备份和设备迁移排除规则，保留零第三方依赖和无联网权限。

- 跳过按钮更换 ID 或跨窗口时停止重试。已完成的手势需在同一窗口两次确认按钮消失才计数。普通开屏的 12 秒点击期结束后，只能完成原手势的确认。
- 共用查询条件的延迟规则按最早到期时间复查。慢查询中断后依次续查，坐标复查超时即放弃。已发送返回操作但前台持续不可读时，超时后停止对该目标的操作。

### v1.21 运动世界校园专属拦截（版本号不变）

- 校园 7.3.30 的「倒计时 | 跳过」组合控件按右半文字区域定位。只在重新读到剩余 2 秒时点击一次，错过就让广告自然结束。首页 `ad_close` 仍等待 650 毫秒。其他应用沿用原有点击时机。
- 如果广告提前打开中转页或触发外跳拦截，清屏会撤销等待，返回原开屏后不再触摸该窗口。校园增强模式在点击和退出校园站内广告页前，还会核对目标窗口是否仍然处于前台并获得焦点。广告自身发起的跳转仍可能发生。
- 校园广告外跳抖音时，若两次返回后仍稳定停留在第二次返回时的原窗口，在 3 秒监控期内最多再试一次。用户操作、输入框和受保护窗口会中止补按。
- 运动世界校园从广告目标返回后，如果又出现已识别的校园站内广告页，并在 1.5 秒内再次唤起同一目标，清屏会短暂等待并复核窗口，最多再尝试一轮返回。支付、授权和分身选择器仍受保护。该补救仅通过离线测试。
- “误触跳转自动返回”打开时，校园专属增强会识别已观察到的站内广告网页，并跟踪广告交互后最多 8 秒出现的延迟外跳。摇动加强开关还可在开屏和广告附近捕捉较小的扭动。普通操作、系统授权、支付页和小米应用分身选择器都应由用户控制。
- 清屏无法保证广告完全不打开，短时间内主动切到其他应用仍可能被误拦。要停用校园专属增强，可在规则页删除该包的专属规则。详见[校园规则与验证](docs/contracts/campus.md)。

### 在别的机器上手动搭建

> `local.properties`（`sdk.dir` 指向本机 SDK）与用户级 `.gradle\gradle.properties`（代理设置）是本机专用配置，换机器时删除或改写即可。

1. 环境：Android Studio Hedgehog（2023.1.1）或更高、JDK 17、Android SDK Platform 34、Build Tools 34。
2. 用 Android Studio 打开 `qingping/` 目录（不是 `app/`），等待 Gradle Sync。工程零第三方依赖，只需解析 AGP 8.1.4。
3. `local.properties` 中的 `sdk.dir` 由 Android Studio 自动写入。
4. 连接手机（开启 USB 调试）→ Run；或 `./gradlew assembleDebug`，产物在 `app/build/outputs/apk/debug/app-debug.apk`。
   - 仓库未附带二进制 `gradle-wrapper.jar`。若执行 `./gradlew` 提示缺 jar，用 Android Studio 打开项目让它生成，或先运行一次本地 `gradle wrapper`。
5. 离线自检（不需要 Android SDK）：
   ```
   python tools/verify_project.py
   ```
   当前结果：**97/97 项通过**（XML 合法性、Java 括号配对与 `javalang` 语法解析、资源引用、Manifest 组件类、常量引用、Gradle 骨架）。若未安装 `javalang`，基础检查为 82/82，脚本会提示可 `pip install javalang` 开启 15 个 Java 文件的语法解析。

## 六、首次配置（决定能不能用起来）

1. 安装 `app-debug.apk`，打开「清屏」。
2. 点「① 开启无障碍服务」→ 在「已下载的服务 / 已安装的应用」里找到「清屏 · 开屏广告拦截」并开启。
   - 若 Android 13+ 提示「受限设置」：先按弹窗里的「应用详情」→ 右上角 ⋮ → **允许受限设置**，再回到无障碍开启。
3. 允许通知权限（Android 13+），这样服务断开时能收到提醒。
4. 点「② 忽略电池优化」→ 选择「允许」。
5. 点「③ 允许自启动」→ 在厂商页面把「清屏」加入白名单；部分 ROM 需再到「电池 → 后台设置」设为「无限制」。
6. 在最近任务里把「清屏」下拉锁定。
7. 回到主界面确认状态显示「运行中」，然后打开几个带开屏广告的应用验证，去「查看按 APP 统计」看数字是否增长。

服务被清理后台后若不工作：打开清屏主界面，或到无障碍设置里把开关关掉再打开一次，让系统重新绑定服务。

## 七、规则维护

- 内置规则是通用的：`跳过|关闭广告|skip` 等文字正则，以及 `skip` / `splash_skip` / `tt_splash_skip` / `ad_skip` / `btn_skip` / `iv_close_ad` 等 ID 片段。**刻意不写死某 App 的精确控件 ID**，那些 ID 会随版本变化，写死反而失效。
- 纯图片 / 自绘跳过按钮：优先用「图片广告坐标 x‰,y‰」，填 0–1000 的千分比（默认百度网盘为 `906,67`，延迟 900ms）。它按屏幕比例换算，换分辨率不用重校，且只在全屏、极简、无跳过文字的广告页生效。
- 「点击坐标 x,y」是绝对像素，适合固定机型的特殊场景，可在「开发者选项 → 指针位置」里量出按钮中心。它与屏幕分辨率绑定，换机型 / 分屏 / 旋转后要重新校准，且不像千分比规则那样带页面条件，请只对确定会出广告的包名使用。
- 服务在下次扫描时检查缓存，规则缓存有效期为 10 秒；长按可删除，内置规则不可删。
- 「严格模式」会扩大跨应用拦截范围，可能误伤主动切换，建议临时使用。系统和支付豁免仍适用。

## 八、隐私与免责

- 不申请 `INTERNET`、`READ_EXTERNAL_STORAGE` 等权限；统计数据库与规则都在应用私有目录，`allowBackup=false`。
- 窗口文字用于本机匹配。可选测试模式会在尝试拦截时截屏，最多保留 60 张，可在测试日志页清空。
- 仅供个人设备自用。启用无障碍服务意味着授予应用读取屏幕与模拟点击的能力，请只从自己构建的可信安装包安装，并自行评估是否违反目标应用的使用条款。误拦截造成的后果由使用者承担。
