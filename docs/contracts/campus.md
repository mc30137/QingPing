# 运动世界校园

## 点击

- 校园 7.3.30 的 `tev_countdown` 是组合控件。仅精确资源 ID、宽至少为高两倍、强匹配且含竖线并以「跳过」结尾时，CampusAdPolicy.tapX 取节点右半中心。派发前按新 bounds 复算，仍按节点消失确认。不得用固定坐标或仅凭倒计时 ID 触发。
- 首页启动后仍可能出现广告 SDK 的 TransparentActivity、站内 AdxWebViewActivity 或跨包跳转。跳过计数只确认按钮消失，不能证明后续未跳转。见[真机记录](../../.workbuddy/memory/2026-12-21.md)。

- [全局约束](../../AGENTS.md) 第 9 条限定包名。RuleStore.specialPkgs 与 SplashPolicy.forPackage 双重限制。白名单关闭、近似包名、QQ 和微信均不得得到校园增强。
- CampusAdPolicy 集中定义专属文字、关闭 ID、上下文、登录保护和长驻频率。普通关闭符号需要同包广告证据。home_banner、iv_banner、home_ad、tianmu_suspend_iv_pic、tianmu_suspend_rl_container 只能提示广告来源，不可作为点击目标。tianmu_suspend_iv_close 是已观察到的关闭按钮，不能复用真机坐标。
- 首分钟主动轮询，之后依靠限频内容事件，已派发手势单独确认。只允许一轮受限遍历。单个按钮失败不能阻塞其他广告。
- 仅限校园白名单。SplashScanner 传递组合按钮的可读秒数，首次大于 3 秒时每 500 ms 复查，3 秒时每 200 ms 复查。同一窗口首次命中时固定 5 秒截止时间，后续轮询与重建 Run 不续期。SplashController 只在原窗口重新读到 2 秒时点一次，错过、读不到或非横向分隔控件均不点。同窗口重开扫描不能重发，确认仍看节点消失。首页 `ad_close` 仍等 650 ms，任一轴移动超过 8 px 时放弃此次触摸。取消会话时撤销等待，不缓存系统节点。
- `SplashController` 由校园 SplashActivity、AdActivity 或精确倒计时命中记录原窗口。识别广告中转、站内广告页或触发跨包拦截后撤销仍在等待的校园手势和确认。保留最近 8 个已中转开屏的窗口编号，返回同一窗口、重建会话、刷新规则都不再点击，新的首页窗口仍按原策略处理。未知原窗口时，扫描期间中转后 12 秒内识别的首个开屏受保护。只记录编号与时间，不持有节点。
- 校园增强点击、所有校园来源 BACK 与返回确认前，`ClearScreenService.focusedApplication` 还需在交互窗口列表中核实活动和输入焦点均属于同一目标应用窗口。根节点仍指向校园但窗口失焦、列表不可用、其他窗口已激活时放弃本次操作。首次跨包、层级补查、商业补按、二跳及抖音第三次都须复核。
- [ScannerTest](../../tools/ScannerTest.java) 覆盖同包标签、广告主体、白名单隔离。[SplashControllerTest](../../tools/SplashControllerTest.java) 覆盖开关、连续广告、长驻确认及[先中转再返回](../../.workbuddy/memory/2026-12-26.md)。

## 前台会话与人工操作

- 站内已尝试返回的窗口、倒计时窗口及其原截止时间分开记录，各最多 32 个。达到上限后不再接收新编号，避免淘汰旧编号导致重复操作。11→12→11 不重复。确认切出校园或重置服务会话后允许编号复用。开屏中转保护仍独立保存最近 8 个窗口。
- 人工点击立即撤销等待、确认、返回及层级补查，已确认的原开屏窗口即使倒计时节点尚未可读，也在本次会话中不再触摸；只记有效同包同窗口编号，沿用 32 个上限。人工点击宽限优先于校园严格拦截。支付、登录、授权、分身由用户处理，[跳转契约](jump.md)规定恢复条件。
- [服务入口回归](../../tools/ServiceEventTest.java)用真实服务分流验证抢焦、用户接管、窗口复用、过期和重连。JVM 替身不模拟真实系统窗口栈。

## 微动和强制跳转

- [再次外跳补救](jump.md)仅针对首次返回已确认、又出现精确站内广告页、冷却内再去同一目标的情况。一次确认不代表最终停留，真机验收须核对后续前台。

- `CampusGuard` 由 WindowTracker 按前台会话持有。进入校园后 12 秒内或已识别的广告交互后 8 秒内，开启摇动增强时采纳较小的扭动或加速度变化，独立限频 700 ms，微动信号保留 4 秒。信号自身不触发 BACK，不写入通用摇动窗口，也不延长采样期。普通校园点击、切包、熄屏、关闭跳转或移除增强清理专属记录。
- 保留原 4 秒广告交互判据。其后的延迟外跳和微动只补充开屏防护条件，仍经 BlockEngine 判断。输入、授权和支付窗口受保护。小米分身选择器由用户自行处理，不自动取消或代选。
- 精确匹配的 `com.yfanads.android.adx.core.TransparentActivity` 只提示广告中转。系统深链中转也不能按 BACK。只对已在校园前台且受保护时段内的 `com.yfanads.android.adx.webview.AdxWebViewActivity` 按事件窗口 ID 复查。活动根、输入焦点和事件一致时，每窗口最多返回一次。不得推广到通用 WebView、校园其他页面或其他应用。
- 同包返回须在监控期限内收到另一个窗口的校园 HomeActivity 或 SplashActivity 事件，且活动根窗口编号相符才能记账。跨包重试和总时限见[跳转契约](jump.md)。回归用 [WindowTest](../../tools/WindowTest.java) 和 [JumpCoordinatorTest](../../tools/JumpCoordinatorTest.java)。
