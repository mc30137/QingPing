# 清屏当前交接

## 2027-01-01 · 敏感资源 ID 边界精确化（独立分支）

- `fix/sensitive-id-boundary-20270101` 基于 W7 `64008d7`。未合并 `main`、未发版、未改动主工作区未提交文档。
- 修复 `RuleMatcher.java`：`SENSITIVE` 中 `log_in`/`sign_in` 增加 ASCII 字母边界，并新增 `ACRONYM` 友好的 `idTokens()` 供 `unsafeId()` 使用；避免误拦 `design_intro_skip`、`DesignIntroSkip` 等普通资源 ID，同时保持 `sign_in_skip`、`btnSignIn`、`SSOSignIn`、`ad_close_login`、`alipay_skip`、`oauth_skip`、`btn_skip_password` 等敏感保护不降级。
- `tools/ScannerTest.java` 新增 7 个普通放行正例 + 14 个敏感拦截反例。
- 离线验证通过：`verify_project.py` **176/176**（Python 3.8.2 与 3.13.18 均通过）；`test_behavior.py` 全量通过（含 `ScannerTest` 2,391 项）；`test_storage.py --compile-only` 通过（32 MiB 主机万行 CSV / 2,000 条规则）；`gradlew.bat assembleDebug --no-daemon --console=plain` **BUILD SUCCESSFUL**（20s）。
- **未验证项**：未进行真机覆盖安装与手机端中性页测试（本次无设备连接）。

## 2026-12-29 · W3-5 / T9 独立分支

- `feat/w3-t9-adversarial-matrix-20261229` 基于 `main@ec0f911`。v1.21（22）、SQLite v3、权限不变。此前 12/28 独立审查修复已在本基线。
- 真实服务入口新增 8 组，合计 22 组及边界。跨包来源、手势、BACK 及确认加强焦点核实，熄屏清理自动交互，保留已派发 BACK 的冷却和放弃保护。
- 统计 64 位读取、CSV 防公式和换行注入。没有文件导入，规则 JSON 异常或超限仅加载内置规则，禁止增删和默认初始化覆盖原数据。详见 [规则](docs/contracts/rules.md) 和 [存储](docs/contracts/storage.md)。
- 离线验证通过。工程 138/138（INTERNET 权限 0，缺 javalang 跳过可选语法解析），行为 11 套 3177/3177，存储 --compile-only 含 32 MiB 主机万行与 2000 条表单测试。
- 待主控统一执行 assembleDebug assembleRelease lintDebug、USB 覆盖安装及真机核验。重点观察 ROM 焦点列表滞后导致漏扫、分屏和瞬解、多跳、旧规则读取和 SQLite 事务。Android JSON、SQLite 隔离回归仅编译。未操作手机，授权、支付和分身由用户处理。

## 2026-12-28 · T8 全量修复已合入主仓并完成 USB 覆盖安装

- 已整合 `fix/t8-safety-hardening-20261228@9a17ba0`（含 `91617ad` 全修 2 P0 + 4 P1 + 3 P2 + 1 P3 及新增 `tools/ServiceEventTest.java` 13 组真实服务入口对抗测试 + 毫秒边界/BACK 组合），保留 12/26 其余改动与当天记忆。
- **本机离线门禁**：`verify_project.py` **138/138**；`test_behavior.py` 11 套 **2,576/2,576**；`test_storage.py --compile-only` **PASS**；`gradlew assembleDebug assembleRelease lintDebug` **BUILD SUCCESSFUL（25s）**，Lint **0 errors / 3 既有警告**，无 `INTERNET` 权限。
- **真机覆盖安装验收（2026-12-28）**：旧 Debug `1545ccd5…2c23` → 新 Debug `4ec20838…fbe7`（设备哈希一致、`INTERNET` 0 匹配）；已安全重绑无障碍并保留小米钱包等原有服务（双服务均 `Bound`）；`qingping_prefs.xml` 与 `qingping_stats.db` 校验值不变、`screen_off_timeout=300000`；连接日志正常（`accessibility service connected, screen 1440x3200`）。
- **待验边界**：本轮未主动点击真实广告，也未测真实支付宝/抖音/闲鱼二跳、分屏、熄屏解锁；后续真机测试按[测试契约](docs/contracts/testing.md)重新弹窗，授权/支付/分身选择始终由用户本人处理。

## 12 月 26 日及更早历史摘要

- **12/26**（[记录](.workbuddy/memory/2026-12-26.md)）：此前装机包 `1545ccd5…2c23` 验证校园提前中转原开屏 0 手势，另 15 轮出现二次拉起支付宝；随后新增二跳补救并由 T8 审计加固。
- **12/25**（[记录](.workbuddy/memory/2026-12-25.md)）：`tev_countdown` 剩 2 秒单击、抖音正式版 3 秒监控；16 轮美团 + 23 轮冷启动无外跳。
- **12/21**（[记录](.workbuddy/memory/2026-12-21.md)）：校园白名单 `tev_countdown` 右半文字中心点击、小米分身选择器留给本人处理。
- **12/20**（[记录](.workbuddy/memory/2026-12-20.md)）：异步统计/CSV、截图请求失效、规则输入校验与 `ServiceBinding` 重绑隔离；SQLite v3 不变。
