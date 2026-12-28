# 清屏当前交接

2026-12-28，主仓 `main`（已整合 12/26 校园防中转/二跳补救与 T8 全量 10 项安全状态机修复），应用仍为 v1.21（22）。接手先核对 `git status -sb -uall` 和 `git log -3 --oneline`。

## 2026-12-28 · 独立审查修复候选 `fix/audit-interaction-20261228`（未合并、未发版）

- 基于 `a374847`，抖音正式版第二次 BACK 后的短暂换窗事件即时撤销第三按；已确认校园开屏即便未读出按钮，人工接管也记入原窗口禁触；作者命名不再被当作身份认证；默认关闭的测试截图增加派发前焦点复核。
- 新增真实服务入口边界覆盖（瞬态 A-B-A、人工接管前无可读节点、新窗正例、焦点与认证分类）。不改超时、权限、SQLite、资源或版本。实际设备与外跳未复验，不代用户操作授权窗口。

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
