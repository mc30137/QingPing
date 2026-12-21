#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""清屏 Android 工程编译前一致性自检（只依赖 Python 标准库）。

用法: python tools/verify_project.py
检查: XML 合法性、Java 括号配对、资源引用、Manifest 组件类、
      findViewById 的 id、跨类常量引用、Gradle 骨架完整性。
不能替代真实 Gradle 编译，但能在离线环境里抓出绝大多数低级错误。
"""
import re
import sys
import xml.etree.ElementTree as ET
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
MAIN = ROOT / "app" / "src" / "main"
RES = MAIN / "res"
JAVA = MAIN / "java" / "com" / "qingping" / "clean"
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"

errors = []
checks = []


def check(label, ok, detail=""):
    checks.append((label, bool(ok), detail))
    if not ok:
        errors.append(f"{label}: {detail}")


def read(p):
    return p.read_text(encoding="utf-8")


# ---------- 1. 所有 XML 可解析 ----------
xml_files = [MAIN / "AndroidManifest.xml"] + sorted(RES.rglob("*.xml"))
for p in xml_files:
    try:
        ET.parse(str(p))
        check(f"XML 可解析 {p.relative_to(ROOT)}", True)
    except Exception as e:
        check(f"XML 可解析 {p.relative_to(ROOT)}", False, str(e))

manifest_root = ET.parse(str(MAIN / "AndroidManifest.xml")).getroot()

# ---------- 2. 收集资源定义 ----------
defs = {"id": set(), "layout": set(), "drawable": set(), "string": set(),
        "array": set(), "color": set(), "style": set(), "xml": set()}

for p in (RES / "layout").glob("*.xml"):
    defs["layout"].add(p.stem)
for p in (RES / "drawable").glob("*.xml"):
    defs["drawable"].add(p.stem)
for p in (RES / "xml").glob("*.xml"):
    defs["xml"].add(p.stem)

for p in (RES / "layout").glob("*.xml"):
    for m in re.finditer(r'@\+id/([A-Za-z0-9_]+)', read(p)):
        defs["id"].add(m.group(1))

values_tag = {"string": "string", "string-array": "array", "color": "color", "style": "style"}
for p in (RES / "values").glob("*.xml"):
    try:
        root = ET.parse(str(p)).getroot()
    except Exception:
        continue
    for child in root:
        if child.tag in values_tag:
            name = child.get("name")
            if name:
                defs[values_tag[child.tag]].add(name)

check("资源定义非空", all(defs[k] for k in ("layout", "drawable", "string", "id")),
      str({k: len(v) for k, v in defs.items()}))

# ---------- 3. XML 中的资源引用 ----------
attr_refs = re.compile(r'"@(?!\+|android:)([a-z]+)/([A-Za-z0-9_.]+)"')
for p in xml_files:
    for kind, name in attr_refs.findall(read(p)):
        if kind not in defs:
            continue
        if name not in defs[kind]:
            check(f"资源引用 @{kind}/{name}", False,
                  f"在 {p.relative_to(ROOT)} 中引用但未定义")

# ---------- 4. Java 中的 R.xxx 引用 ----------
# XML 中父子样式以点号分隔，生成的 R.style 字段才改成下划线。
java_defs = {kind: {name.replace(".", "_") for name in names} for kind, names in defs.items()}
java_files = sorted(JAVA.glob("*.java"))
check("Java 源文件数量", len(java_files) >= 15, f"找到 {len(java_files)} 个")
for p in java_files:
    src = read(p)
    # 只匹配本项目的 R；android.R.* 是系统资源，不在本工程资源表中
    for kind, name in re.findall(r'(?<![A-Za-z0-9_.])R\.([a-z]+)\.([A-Za-z0-9_]+)', src):
        if kind in java_defs and name not in java_defs[kind]:
            check(f"Java 资源引用 R.{kind}.{name}", False, f"在 {p.name} 中引用但未定义")
    for name in re.findall(r'findViewById\(R\.id\.([A-Za-z0-9_]+)\)', src):
        if name not in defs["id"]:
            check(f"findViewById id {name}", False, f"在 {p.name} 中引用但布局未定义")

# ---------- 5. Java 括号 / 引号配对 ----------
def bracket_balance(src):
    stack = []
    i, n = 0, len(src)
    pairs = {')': '(', ']': '[', '}': '{'}
    while i < n:
        ch = src[i]
        nxt = src[i + 1] if i + 1 < n else ""
        if ch == "/" and nxt == "/":
            j = src.find("\n", i)
            i = n if j < 0 else j
            continue
        if ch == "/" and nxt == "*":
            j = src.find("*/", i + 2)
            i = n if j < 0 else j + 2
            continue
        if ch in "\"'":
            quote = ch
            i += 1
            while i < n:
                if src[i] == "\\":
                    i += 2
                    continue
                if src[i] == quote:
                    break
                i += 1
            i += 1
            continue
        if ch in "([{":
            stack.append(ch)
        elif ch in ")]}":
            if not stack or stack[-1] != pairs[ch]:
                return f"括号不匹配 @{i} 字符 {ch}"
            stack.pop()
        i += 1
    return "ok" if not stack else "存在未闭合括号"


for p in java_files:
    r = bracket_balance(read(p))
    check(f"Java 括号配对 {p.name}", r == "ok", r)

# ---------- 6. package 声明与路径一致 ----------
for p in java_files:
    m = re.search(r'^package\s+([A-Za-z0-9_.]+)\s*;', read(p), re.M)
    check(f"package 声明 {p.name}", bool(m) and m.group(1) == "com.qingping.clean",
          m.group(1) if m else "缺失")

# ---------- 7. Manifest 组件类都存在 ----------
components = []
for elem in manifest_root.iter():
    name = elem.get(ANDROID_NS + "name")
    if name and name.startswith("."):
        components.append(name[1:])
check("Manifest 声明了核心组件", len(components) >= 6, str(components))
for cls in components:
    check(f"组件类存在 {cls}", (JAVA / (cls + ".java")).exists(),
          f"app/src/main/java/com/qingping/clean/{cls}.java 缺失")

# ---------- 8. Manifest 关键权限 / 配置 ----------
manifest_src = read(MAIN / "AndroidManifest.xml")
required_perm = ["RECEIVE_BOOT_COMPLETED", "FOREGROUND_SERVICE",
                 "FOREGROUND_SERVICE_SPECIAL_USE", "POST_NOTIFICATIONS"]
for perm in required_perm:
    check(f"权限 {perm}", perm in manifest_src)
check("未声明 INTERNET（隐私要求）", "android.permission.INTERNET" not in manifest_src)
application = manifest_root.find("application")
check("禁止自动备份", application.get(ANDROID_NS + "allowBackup") == "false")
check("声明本机数据排除规则", application.get(ANDROID_NS + "dataExtractionRules") == "@xml/data_extraction_rules")
extraction = RES / "xml" / "data_extraction_rules.xml"
if extraction.exists():
    for target in ("cloud-backup", "device-transfer"):
        excluded = {item.get("domain") for item in ET.parse(extraction).findall(f"{target}/exclude")
                    if item.get("path") == "."}
        check(f"{target} 排除本机数据", {"database", "sharedpref", "external", "file", "root"} == excluded)
check("无障碍服务 meta-data", "@xml/accessibility_config" in manifest_src)
check("前台服务类型 specialUse", 'android:foregroundServiceType="specialUse"' in manifest_src)
check("开机广播", "android.intent.action.BOOT_COMPLETED" in manifest_src)

acc = read(RES / "xml" / "accessibility_config.xml")
for key in ("canRetrieveWindowContent=\"true\"", "canPerformGestures=\"true\"",
            "typeWindowStateChanged", "typeWindowContentChanged", "typeViewClicked"):
    check(f"无障碍配置 {key}", key in acc)

# ---------- 9. 跨类常量引用 ----------
java_all = "\n".join(read(p) for p in java_files)
for cls in ("Prefs", "StatsDb", "Rule", "BlockEngine", "RuleStore", "Notify", "BootReceiver"):
    src = read(JAVA / (cls + ".java"))
    defined = set(re.findall(r'\b(?:public\s+)?static\s+final\s+\w+\s+(\w+)', src))
    used = set(re.findall(r'\b' + cls + r'\.([A-Z][A-Z0-9_]+)', java_all))
    missing = used - defined
    check(f"{cls} 常量引用", not missing, f"未定义: {sorted(missing)}")

# ---------- 10. Gradle 骨架 ----------
for rel in ("settings.gradle", "build.gradle", "gradle.properties",
            "gradle/wrapper/gradle-wrapper.properties", "app/build.gradle",
            "app/proguard-rules.pro"):
    check(f"Gradle 文件 {rel}", (ROOT / rel).exists())
check("AGP 版本", "com.android.application" in read(ROOT / "build.gradle"))
check("namespace", "namespace 'com.qingping.clean'" in read(ROOT / "app" / "build.gradle"))

# ---------- 11. Java 语法解析（可选，需 pip install javalang） ----------
try:
    import javalang
    for p in java_files:
        try:
            javalang.parse.parse(read(p))
            check(f"Java 语法解析 {p.name}", True)
        except Exception as e:
            check(f"Java 语法解析 {p.name}", False, f"{type(e).__name__}: {e}")
except ImportError:
    print("提示: 未安装 javalang，跳过 Java 语法解析（pip install javalang 可开启）")

# ---------- 汇总 ----------
passed = sum(1 for _, ok, _ in checks if ok)
print(f"\n清屏工程自检: {passed}/{len(checks)} 项通过")
if errors:
    print("\n未通过项:")
    for e in errors:
        print("  - " + e)
    sys.exit(1)
print("全部通过。可使用 Android Studio 打开 qingping/ 目录进行 Gradle Sync 与构建。\n")
