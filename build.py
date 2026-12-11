# -*- coding: utf-8 -*-
"""Build and verify the plugin with the project's Maven configuration.

Requirements: Maven 3.9+ and JDK 25 (set JAVA_HOME if it is not on PATH).
Run: python build.py
"""
import hashlib
import os
import shutil
import subprocess
import sys
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent
POM = ROOT / "pom.xml"
VERSION = "1.5.13"
JAR = ROOT / "target" / f"MineKUCasino-{VERSION}.jar"


def find_maven():
    candidates = [os.environ.get("MAVEN_HOME"), os.environ.get("M2_HOME")]
    for root in candidates:
        if root:
            for name in ("mvn.cmd", "mvn"):
                path = Path(root) / "bin" / name
                if path.is_file():
                    return str(path)
    return shutil.which("mvn") or shutil.which("mvn.cmd") or shutil.which("mvn.bat")


def main():
    maven = find_maven()
    if not maven:
        sys.exit("找不到 Maven；请安装 Maven 3.9+，或设置 MAVEN_HOME。")
    args = [maven, "-f", str(POM), "clean", "package"]
    if os.name == "nt" and maven.lower().endswith((".cmd", ".bat")):
        args = [os.environ.get("COMSPEC", "cmd.exe"), "/d", "/c", subprocess.list2cmdline(args)]
    result = subprocess.run(args, cwd=ROOT)
    if result.returncode:
        sys.exit(result.returncode)
    if not JAR.is_file():
        sys.exit(f"Maven 没有生成预期产物：{JAR}")

    with zipfile.ZipFile(JAR) as archive:
        bad_entry = archive.testzip()
        if bad_entry:
            sys.exit(f"jar 内容损坏：{bad_entry}")
        names = set(archive.namelist())
        required = {
            "plugin.yml",
            "com/minevegascasino/plugin/MineKUCasinoPlugin.class",
            "com/minevegascasino/plugin/SlotMachineGame.class",
        }
        missing = sorted(required - names)
        if missing:
            sys.exit(f"jar 缺少必要文件：{missing}")
        major = int.from_bytes(
            archive.read("com/minevegascasino/plugin/MineKUCasinoPlugin.class")[6:8], "big"
        )
        if major != 69:
            sys.exit(f"class 主版本为 {major}，预期 Java 25 的 69")

    digest = hashlib.sha256(JAR.read_bytes()).hexdigest()
    print(f"[OK] {JAR.name} · {JAR.stat().st_size} bytes · sha256={digest}")


if __name__ == "__main__":
    main()
