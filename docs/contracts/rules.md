# 规则与安全点击

- [全局约束](../../AGENTS.md) 第 2–6 条优先。RulesActivity 将表单交给 RuleInput，Rule.validScope 限定包名，RuleStore 保存自定义规则。新规则是不可变对象。延迟留空视为 0，非整数、溢出或超出 0–10000 ms 都拒绝保存，旧数据仍按原字段读取。
- RuleStore.ensureDefaults 同批保存默认规则和两个独立标记。已初始化的默认规则删除后不能恢复，已有同包同类型的用户配置优先。[RuleInputTest](../../tools/RuleInputTest.java) 在 JVM 上验证表单边界。[RuleStoreTest](../../tools/RuleStoreTest.java) 随 Android 隔离回归运行，用内存偏好设置验证新装、部分初始化、已有自定义值和删除。
- 内置 ID 按下划线与驼峰词段识别，用户 ID 规则保留片段匹配。通用弱特征使用 RuleMatcher 中的实际位置阈值。测试底部 Skip 3、count_down 和反例 download_close、搜索建议。
- 文字和 ID 的延迟从开屏进入时间计算。共用查询条件取最早到期时间，到期重新查节点与位置并逐条验证。只保存查询条件。普通关键词与延迟查询轮转，预算耗尽下轮续查。派发前的坐标复核也计入本轮 120 ms 预算。
- 图片广告只用指定包名的 TYPE_IMG_AD_XY 千分比规则。全屏、极简树、无跳过文字、完整采样和派发前复查缺一不可。TYPE_XY 是独立的指定包名手工规则。坐标均不重试、不计数。
- 验收 [ScannerTest](../../tools/ScannerTest.java) 的延迟消失、采样超时、输入焦点、底部按钮、坐标负例。校园规则见 [校园契约](campus.md)。
