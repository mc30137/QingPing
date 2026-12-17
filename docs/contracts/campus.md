# 运动世界校园

- [全局约束](../../AGENTS.md) 第 9 条限定包名。RuleStore.specialPkgs 与 SplashPolicy.forPackage 双重限制。白名单关闭、近似包名、QQ 和微信均不得得到校园增强。
- CampusAdPolicy 集中定义专属文字、关闭 ID、上下文、登录保护和长驻频率。普通关闭符号需要同包广告证据。home_banner、iv_banner、home_ad、tianmu_suspend_iv_pic、tianmu_suspend_rl_container 只能提示广告来源，不可作为点击目标。tianmu_suspend_iv_close 是已观察到的关闭按钮，不能复用真机坐标。
- 首分钟主动轮询，之后依靠限频内容事件，已派发手势单独确认。只允许一轮受限遍历。单个按钮失败不能阻塞其他广告。
- 控件识别和跨应用返回是两条链路。涉及后者先查 [跳转契约](jump.md) 和 [当前交接](../../NOW.md) 的暂缓事项。未复现不能承诺已拦截。
- [ScannerTest](../../tools/ScannerTest.java) 覆盖同包标签、广告主体、白名单隔离。[SplashControllerTest](../../tools/SplashControllerTest.java) 覆盖开关、连续广告和长驻确认。
