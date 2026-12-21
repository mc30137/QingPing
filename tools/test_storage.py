"""Android storage regression. Remind the user to unlock before running with --serial."""
import argparse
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
    classes = ["StatsDb", "StatsCsv", "RowLoader", "ShotLoader", "RuleStore", "Rule",
               "Prefs", "RuleMatcher", "BlockEngine", "JumpState"]
    sources = [SRC / (name + ".java") for name in classes]
    sources.extend([TOOLS / "StorageTest.java", TOOLS / "RuleStoreTest.java"])
    subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-d", out, "-cp", ANDROID,
                    *sources], check=True)
    jar = out / "test.jar"
    subprocess.run([BIN / "java", "-cp", SDK / "build-tools/34.0.0/lib/d8.jar",
                    "com.android.tools.r8.D8", "--min-api", "26", "--lib", ANDROID,
                    "--output", jar, *out.rglob("*.class")], check=True)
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
        files = ["qingping_stats.csv", "qingping_stats.csv.tmp", "test.jar", "sample.jpg",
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
