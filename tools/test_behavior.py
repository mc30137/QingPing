"""Run the JVM regression tests with JDK 17. No Android SDK required."""
import os
from pathlib import Path
import subprocess
import tempfile

TOOLS = Path(__file__).resolve().parent
SRC = TOOLS.parent / "app/src/main/java/com/qingping/clean"
BIN = Path(os.environ["JAVA_HOME"]) / "bin" if os.getenv("JAVA_HOME") else Path()
CLASSES = ["BlockEngine", "Rule", "RuleInput", "RuleMatcher", "SplashPolicy", "CampusAdPolicy", "CampusGuard",
           "SplashSession", "SplashScanner", "SplashController", "JumpState",
           "JumpController", "JumpCoordinator", "WindowTracker", "UnlockController", "PageQuery", "ShotFiles", "ServiceBinding"]
TESTS = ["BlockEngineTest", "BehaviorTest", "ScannerTest", "WindowTest",
         "SplashControllerTest", "JumpCoordinatorTest", "PageQueryTest", "ShotFilesTest", "RuleInputTest", "ServiceBindingTest"]


def main():
    sources = [SRC / (name + ".java") for name in CLASSES]
    sources.extend(TOOLS / (name + ".java") for name in TESTS)
    sources.extend((TOOLS / "stubs").rglob("*.java"))
    with tempfile.TemporaryDirectory() as out:
        subprocess.run([BIN / "javac", "-encoding", "UTF-8", "-d", out, *sources], check=True)
        for test in TESTS:
            subprocess.run([BIN / "java", "-Dfile.encoding=UTF-8", "-cp", out,
                            "com.qingping.clean." + test], check=True)


if __name__ == "__main__":
    main()
