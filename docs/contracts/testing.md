# 验证与交接

构建命令、工具链和权限边界见 [AGENTS.md](../../AGENTS.md)。每次记录实际结果，旧版本测试数量仅供对照。

1. 改代码后跑工程自检、`py tools/test_behavior.py` 和 Debug 构建。JVM 用例使用模拟节点和虚拟时间，无法证明真实 ROM 上已生效。按需运行 `.\gradlew lintDebug --no-daemon --console=plain`。
2. 真机操作前确认目标设备，用当前宿主应用的交互弹窗提醒用户解锁。Codex 中用 `request_user_input_async`，不用 Windows 系统弹窗。说明涉及应用、是否安装、冷启动和可能增加的统计。保留自动熄屏，若再次锁屏再提醒。宿主没有弹窗工具时在对话中提示并等用户确认。不点真实广告，不代用户登录或授权。
3. 安装前记下已启用服务与相关统计。按根文件安装后核对 APK 哈希、版本、Bound services 和原有其他服务。无障碍能力变更按根文件重绑。不要直接覆盖整个服务列表。
4. 按本次时间段筛选 QingPing 日志，核对 poll start、scan、gesture、SKIPPED 或 BACK confirmed 和统计明细。无命中只说明本轮未观察到目标。拆分 rootMs、focusMs、searchMs、totalMs，单次冷启动不可推断稳定提速。
5. 只把脱敏结论写入 [.workbuddy/memory](../../.workbuddy/memory/)，当前交接写 [NOW.md](../../NOW.md)。记录设备最后停留状态及未验证项。

## 无障碍服务重绑

- ClearScreenService 在主线程通过 ServiceBinding 登记实例。MainActivity 在 onResume 订阅并立即读取状态，onPause 取消订阅。解绑和销毁只清理自己的任务，旧实例回调不能清除新连接或触发新操作。[ServiceBindingTest](../../tools/ServiceBindingTest.java) 覆盖首页先打开、延迟连接、旧实例解绑和页面暂停。
- 部分 ROM 运行 uiautomator dump 时会暂时断开再重连无障碍服务。以工具退出后的 Bound services、连接日志和首页实际显示交叉核对。避免仅因抓树期间出现“等待服务连接”就改动系统设置。
- 解绑后的 8 秒告警检查独立于旧服务任务队列。真机覆盖安装后检查服务绑定、主界面运行状态与日志，确认重绑成功时没有误报。
