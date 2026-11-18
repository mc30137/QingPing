# 把「清屏」从 WorkBuddy 迁到 Google Antigravity（反重力）

## 先说结论

WorkBuddy 的工作区本质上就是一个普通文件夹，`qingping/` 是完整 Gradle 工程，**直接把整个目录搬到新位置、用 Antigravity 打开那个目录即可**。不需要重新建工程、也不需要手动逐个复制源码。

唯一真正会丢的是 **WorkBuddy 的会话历史**（Antigravity 没有会话迁移工具）。但项目结论已经落在两个地方，Antigravity 能直接读到：

- `qingping/README.md`：v1.1–v1.12 每次迭代的根因、验证数据、边界
- `qingping/AGENTS.md`：Antigravity 会自动加载的项目规则（构建命令、不可违反的约束、调试命令）——**这是防止新 agent 重蹈覆辙的关键，别删**

工作区的 `.workbuddy/memory/2026-11-05.md` 是 WorkBuddy 私有记忆，Antigravity 不读；里面的有效信息已并入 README 和 AGENTS.md。

## 第 1 步：复制工程到新目录

建议放到 WorkBuddy 工作区之外，避免两个 IDE 盯着同一目录产生混淆。例如放到 `C:\Users\30603\Projects\qingping`：

```powershell
New-Item -ItemType Directory -Force "C:\Users\30603\Projects"
Copy-Item -Recurse -Force "C:\Users\30603\WorkBuddy\2026-11-05-00-14-14\qingping" "C:\Users\30603\Projects\qingping"
```

复制后可以删掉构建缓存和 APK（不影响源码，首次编译会重建）：

```powershell
Remove-Item -Recurse -Force "C:\Users\30603\Projects\qingping\app\build" -ErrorAction SilentlyContinue
Remove-Item -Recurse -Force "C:\Users\30603\Projects\qingping\.gradle" -ErrorAction SilentlyContinue
```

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

1. **Manager View** → `Create New Project` → 选择上一步的 `C:\Users\30603\Projects\qingping` 文件夹（**选工程根目录，不要选父目录**）
2. 或 **Editor View** → `Open Folder` → 同一个目录

等 agent 索引完文件再下任务，否则回答容易跑偏。

第一条对话建议直接贴：

```
请先读 AGENTS.md 和 README.md 的 v1.7、v1.11、v1.12 章节，然后运行
python tools/verify_project.py 和 .\gradlew assembleDebug --no-daemon --console=plain，
确认工程状态。之后等我提需求，不要主动改扫描时机和防误触逻辑。
```

## 第 4 步：验证迁移成功

在 Antigravity 内置终端执行：

```
python tools/verify_project.py                       # 期望 106/106 全部通过
.\gradlew assembleDebug --no-daemon --console=plain   # 期望 BUILD SUCCESSFUL
```

手机仍可用 `powershell -ExecutionPolicy Bypass -File .\install-apk.ps1` 安装（含小米 USB 安装拦截的回退通道）。覆盖安装后记得把无障碍开关关掉再打开，让服务重新绑定。

## 建议的工作流

Antigravity 偏 Web/前端生态，**Android 原生不是它的主场**。比较稳的分工：

- **Antigravity**：改代码、加规则、写测试、解释报错、重构（多 agent 并行时让它们各改不同文件）
- **Android Studio**：Gradle Sync、布局预览、真机调试、性能分析——和 Antigravity 打开**同一个目录**，文件改动会双向自动感知

如果 agent 给出的修改建议涉及 `AGENTS.md` 里列的 10 条约束，先别让它直接改，把建议发回来，我这边有真机回归环境可以验证。

## 小提醒

- 工作区根目录的 `qingping-source-bundle.md` / `qingping-src-review.zip` 已重新生成，包含 `AGENTS.md` 和 Gradle wrapper，可直接发给 Gemini 审查；`gradle-wrapper.jar` 是二进制，只在 zip 里。
- Antigravity 的项目级规则文件可以是 `AGENTS.md` 或 `GEMINI.md`，放在工程根目录；本工程用 `AGENTS.md`，Antigravity 会自动注入到 agent 上下文，不需要额外配置。
