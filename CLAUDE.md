# 清屏 (QingPing) - Claude Code 指南

本项目采用多 Agent（Antigravity、WorkBuddy、Claude Code、Cursor 等）协同管理机制。
工程核心规则、不可违反的真机约束与架构设计以根目录的 `AGENTS.md` 为唯一事实来源 (Single Source of Truth)。

## 常用命令
```bash
# 1. 编译前一致性自检（修改任何代码后必须通过 106/106 项）
py tools/verify_project.py

# 2. 编译 Debug APK
.\gradlew assembleDebug --no-daemon --console=plain

# 3. 安装到真机测试
powershell -ExecutionPolicy Bypass -File .\install-apk.ps1

# 4. 查看核心日志
adb logcat -s QingPing:V
```

## 核心开发准则
- 详细约束请全文查阅 `AGENTS.md`。
- **严禁擅自修改**开屏扫描时机、手势点击派发、返回拦截与白名单防护等核心逻辑。
- 零第三方依赖，严禁声明 `INTERNET` 权限。
- 提交前必须确认 `verify_project.py` 与 `assembleDebug` 双通过。
