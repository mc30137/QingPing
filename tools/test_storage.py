"""Android storage regression. Remind the user to unlock before running with --serial."""
import argparse
import csv
import os
from pathlib import Path
import subprocess
import tempfile
import uuid

TOOLS = Path(__file__).resolve().parent
SRC = TOOLS.parent / "app/src/main/java/com/qingping/clean"
SDK = Path(os.environ["ANDROID_HOME"])
BIN = Path(os.environ["JAVA_HOME"]) / "bin"
ANDROID = SDK / "platforms/android-34/android.jar"


def compile_test(out):
    classes = ["StatsDb", "StatsCsv", "RowLoader", "ShotLoader", "ShotFiles", "RuleStore", "Rule", "RuleInput",
               "Prefs", "RuleMatcher", "BlockEngine", "JumpState"]
    sources = [SRC / (name + ".java") for name in classes]
    sources.extend([TOOLS / "StorageTest.java", TOOLS / "RuleStoreTest.java"])
    subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-d", out, "-cp", ANDROID,
                    *sources], check=True)
    jar = out / "test.jar"
    subprocess.run([BIN / "java", "-cp", SDK / "build-tools/34.0.0/lib/d8.jar",
                    "com.android.tools.r8.D8", "--min-api", "26", "--lib", ANDROID,
                    "--output", jar, *out.rglob("*.class")], check=True)
    # JVM 独立编译，避免把主机专用 API 打进设备测试 dex。
    cp = os.pathsep.join(map(str, [out, ANDROID]))
    subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-cp", cp, "-d", out,
                    TOOLS / "StorageHostTest.java"], check=True)
    subprocess.run([BIN / "java", "-Xmx32m", "-cp", cp,
                    "com.qingping.clean.StorageHostTest", out], check=True)
    with (out / "qingping_stats.csv").open(encoding="utf-8-sig", newline="") as stream:
        rows = csv.reader(stream, strict=True)
        assert next(rows) == ["时间", "应用", "包名", "类型", "方式"]
        for i in range(10000):
            row = next(rows)
            assert row[1:] == ["'\ufeff =-名,\"称", f"'@pkg{i % 10}", "跳过开屏", f"'  +1,\"x\"{i}"]
        assert next(rows, None) is None and rows.line_num == 10001
    print("StorageHostTest passed: 10000 CSV rows, 2000 rules, 32 MiB heap")
    return jar


def run_test(serial, jar):
    adb = [SDK / "platform-tools/adb", "-s", serial]
    remote = "/data/local/tmp/qingping-" + uuid.uuid4().hex
    subprocess.run([*adb, "shell", "mkdir", remote], check=True)
    try:
        subprocess.run([*adb, "push", jar, remote + "/test.jar"], check=True)
        subprocess.run([*adb, "shell", "chmod", "400", remote + "/test.jar"], check=True)
        subprocess.run([*adb, "shell", "CLASSPATH=" + remote + "/test.jar",
                        "app_process", "/system/bin", "com.qingping.clean.StorageTest", remote],
                       timeout=60, check=True)
    finally:
        files = ["qingping_stats.csv", "qingping_stats.csv.tmp", "test.jar", "QP_sample.jpg",
                 "test.db", "test.db-journal", "test.db-wal", "test.db-shm"]
        subprocess.run([*adb, "shell", "rm", "-f", *[remote + "/" + f for f in files]], check=True)
        subprocess.run([*adb, "shell", "rmdir", remote], check=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--serial", help="ADB serial of the confirmed, unlocked device")
    mode.add_argument("--compile-only", action="store_true")
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as folder:
        artifact = compile_test(Path(folder))
        if args.serial:
            run_test(args.serial, artifact)
