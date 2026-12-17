# 验证与交接

构建命令、工具链和权限边界见 [AGENTS.md](../../AGENTS.md)。每次记录实际结果，旧版本测试数量仅供对照。

1. 改代码后跑工程自检、`py tools/test_behavior.py` 和 Debug 构建。JVM 用例使用模拟节点和虚拟时间，无法证明真实 ROM 上已生效。按需运行 `.\gradlew lintDebug --no-daemon --console=plain`。
2. 真机操作前确认目标设备并弹窗提醒用户解锁，说明安装、冷启动和可能增加的统计。保留自动熄屏，若再次锁屏再提醒。没有弹窗工具时在对话中提示并等用户确认。不点真实广告，不代用户登录或授权。
3. 安装前记下已启用服务与相关统计。按根文件安装后核对 APK 哈希、版本、Bound services 和原有其他服务。无障碍能力变更按根文件重绑。不要直接覆盖整个服务列表。
4. 按本次时间段筛选 QingPing 日志，核对 poll start、scan、gesture、SKIPPED 或 BACK confirmed 和统计明细。无命中只说明本轮未观察到目标。拆分 rootMs、focusMs、searchMs、totalMs，单次冷启动不可推断稳定提速。
5. 只把脱敏结论写入 [.workbuddy/memory](../../.workbuddy/memory/)，当前交接写 [NOW.md](../../NOW.md)。记录设备最后停留状态及未验证项。
