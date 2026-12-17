# 把「清屏」从 WorkBuddy 迁到 Google Antigravity（反重力）

> [!NOTE]
> 该迁移已完成，仅作换机或复现参考。当前交接与约束请直接读 [AGENTS.md](../../AGENTS.md)、[PROJECT_INDEX.md](../../PROJECT_INDEX.md) 与 [NOW.md](../../NOW.md)。

## 先说结论

WorkBuddy 的工作区本质上就是一个普通文件夹，`qingping/` 是完整 Gradle 工程，**直接把整个目录搬到新位置、用 Antigravity 打开那个目录即可**。不需要重新建工程、也不需要手动逐个复制源码。

完整会话历史不随代码迁移。接手时读 [AGENTS.md](../../AGENTS.md)、[PROJECT_INDEX.md](../../PROJECT_INDEX.md) 和 [NOW.md](../../NOW.md)，再按索引读取对应模块契约。历史诊断按需查 [.workbuddy/README.md](../../.workbuddy/README.md)。

## 第 1 步：选定同一份代码

同机切换 Agent 可直接打开当前仓库根目录。若需独立副本，先核对 `git status -sb -uall`，再从包含交接文档的本地 Git 仓库克隆。只克隆远端可能漏掉尚未推送的提交。不要把旧版工程、APK 或打包快照当作最新源码。

## 第 2 步：确认环境依赖

**同一台电脑**（推荐）：什么都不用改。JDK 17、Android SDK 34、Gradle 8.2、用户级环境变量都在，`local.properties` 的 `sdk.dir` 指向本机 SDK 仍然有效。工程现在已经带 `gradlew.bat` + `gradle-wrapper.jar`，可以直接编译。

**换电脑**：需要补齐

| 依赖 | 说明 |
| --- | --- |
| JDK 17 | AGP 8.1.4 硬性要求，设 `JAVA_HOME` |
| Android SDK | `platforms;android-34`、`build-tools;34.0.0` **和 `33.0.1`**（AGP 默认要 33.0.1）、`platform-tools` |
| `local.properties` | 新建一行 `sdk.dir=<你的 SDK 绝对路径>`，Windows 路径冒号要转义（`C\:\\...`） |
| 网络 | `dl.google.com` 被墙时需代理；用户级 `%USERPROFILE%\.gradle\gradle.properties` 里的 `127.0.0.1:7897` 是本机 Clash 端口，换机改成自己的或删掉 |
| Gradle | wrapper 会自动下载 8.2；国内可改 `gradle-wrapper.properties` 的 `distributionUrl` 为腾讯云镜像 |

## 第 3 步：在 Antigravity 里打开

Antigravity 是 agent-first IDE，有 Manager View（派任务给 agent）和 Editor View（像 VS Code 直接编辑）。两种打开方式：

1. **Manager View** → `Create New Project` → 选择上一步确认的 `qingping` 文件夹（**选工程根目录，不要选父目录**）
2. 或 **Editor View** → `Open Folder` → 同一个目录

等 agent 索引完文件再下任务，否则回答容易跑偏。

第一条对话建议直接贴：

```
请先读 AGENTS.md、PROJECT_INDEX.md 和 NOW.md，核对 Git 状态与代码基线。
先简述已完成项、建议下一步和暂缓事项，等我指定任务后再改代码。
```

## 第 4 步：验证迁移成功

在 Antigravity 内置终端执行：

```
python tools/verify_project.py                       # 期望全部通过
.\gradlew assembleDebug --no-daemon --console=plain   # 期望 BUILD SUCCESSFUL
```

真机安装和重绑按 [测试契约](../contracts/testing.md) 与 [AGENTS.md](../../AGENTS.md) 操作。测试前弹窗提醒用户解锁，保留其他无障碍服务及自动熄屏设置。
