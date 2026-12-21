# 运动世界校园

## 点击

- 校园 7.3.30 的 `tev_countdown` 是组合控件。仅精确资源 ID、宽至少为高两倍、强匹配且含竖线并以「跳过」结尾时，CampusAdPolicy.tapX 取节点右半中心。派发前按新 bounds 复算，仍按节点消失确认。不得用固定坐标或仅凭倒计时 ID 触发。
- 首页启动后仍可能出现广告 SDK 的 TransparentActivity、站内 AdxWebViewActivity 或跨包跳转。跳过计数只确认按钮消失，不能证明后续未跳转。见[真机记录](../../.workbuddy/memory/2026-12-21.md)。

- [全局约束](../../AGENTS.md) 第 9 条限定包名。RuleStore.specialPkgs 与 SplashPolicy.forPackage 双重限制。白名单关闭、近似包名、QQ 和微信均不得得到校园增强。
- CampusAdPolicy 集中定义专属文字、关闭 ID、上下文、登录保护和长驻频率。普通关闭符号需要同包广告证据。home_banner、iv_banner、home_ad、tianmu_suspend_iv_pic、tianmu_suspend_rl_container 只能提示广告来源，不可作为点击目标。tianmu_suspend_iv_close 是已观察到的关闭按钮，不能复用真机坐标。
- 首分钟主动轮询，之后依靠限频内容事件，已派发手势单独确认。只允许一轮受限遍历。单个按钮失败不能阻塞其他广告。
- 用户优先快速跳过，若外跳再尝试返回。仅限校园白名单的 `tev_countdown` 和 `ad_close`，首次命中等 650 ms，再通过原窗口、节点和前台复核。首页关闭按钮任一轴移动超过 8 px 时放弃此次触摸。取消会话时撤销等待，不缓存系统节点。
- [ScannerTest](../../tools/ScannerTest.java) 覆盖同包标签、广告主体、白名单隔离。[SplashControllerTest](../../tools/SplashControllerTest.java) 覆盖开关、连续广告和长驻确认。

## 微动和强制跳转

- `CampusGuard` 由 WindowTracker 按前台会话持有。进入校园后 12 秒内或已识别的广告交互后 8 秒内，开启摇动增强时采纳较小的扭动或加速度变化，独立限频 700 ms，微动信号保留 4 秒。信号自身不触发 BACK，不写入通用摇动窗口，也不延长采样期。普通校园点击、切包、熄屏、关闭跳转或移除增强清理专属记录。
- 保留原 4 秒广告交互判据。其后的延迟外跳和微动只补充开屏防护条件，仍经 BlockEngine 判断。输入、授权和支付窗口受保护。小米分身选择器由用户自行处理，不自动取消或代选。
- 精确匹配的 `com.yfanads.android.adx.core.TransparentActivity` 只提示广告中转。系统深链中转也不能按 BACK。只对已在校园前台且受保护时段内的 `com.yfanads.android.adx.webview.AdxWebViewActivity` 按事件窗口 ID 复查，最多返回一次。不得推广到通用 WebView、校园其他页面或其他应用。
- 同包返回须在监控期限内收到另一个窗口的校园 HomeActivity 或 SplashActivity 事件，且活动根窗口编号相符才能记账。跨包重试和总时限见[跳转契约](jump.md)。回归用 [WindowTest](../../tools/WindowTest.java) 和 [JumpCoordinatorTest](../../tools/JumpCoordinatorTest.java)。
