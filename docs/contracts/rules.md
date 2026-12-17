# 规则与安全点击

- [全局约束](../../AGENTS.md) 第 2–6 条优先。RulesActivity 校验输入，Rule.validScope 限定包名，RuleStore 保存自定义规则。默认规则只初始化一次，删除后不能自行恢复。
- 内置 ID 按下划线与驼峰词段识别，用户 ID 规则保留片段匹配。通用弱特征使用 RuleMatcher 中的实际位置阈值。测试底部 Skip 3、count_down 和反例 download_close、搜索建议。
- 文字和 ID 的延迟从开屏进入时间计算，多规则独立。延迟时只保留查询条件，到期重新查节点与位置，不能保存节点或复用旧坐标。
- 图片广告只用指定包名的 TYPE_IMG_AD_XY 千分比规则。全屏、极简树、无跳过文字、完整采样和派发前复查缺一不可。TYPE_XY 是独立的指定包名手工规则。坐标均不重试、不计数。
- 验收 [ScannerTest](../../tools/ScannerTest.java) 的延迟消失、采样超时、输入焦点、底部按钮、坐标负例。校园规则见 [校园契约](campus.md)。
