#!/usr/bin/env python3
# SPDX-License-Identifier: Apache-2.0
"""Build the Mic Switch APK, call_mic and the KernelSU ZIP.

Needs a JDK and the Android SDK (platform, build-tools and NDK); no Gradle.
Set ANDROID_HOME and JAVA_HOME if they are not in a standard location. The APK is
signed with the Android debug key unless MIDOMIC_KEYSTORE and
MIDOMIC_KEYSTORE_PASSWORD point to another one. Updates need the same key.
"""
from __future__ import annotations

import argparse
import hashlib
import os
from pathlib import Path
import shutil
import stat
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
APP = ROOT / "app"
APK = "midomic.apk"
CALL_MIC = "call_mic"
MIN_SDK = 29
PAYLOAD = (
    "module.prop", "customize.sh", "common.sh", "patch-mixer.awk",
    "patch-platform.awk", "post-fs-data.sh", "service.sh", "apply.sh",
    "uninstall.sh", "skip_mount",
    "LICENSE", "THIRD_PARTY_NOTICES.md", "README.md",
)
EXECUTABLES = {
    "customize.sh", "post-fs-data.sh", "service.sh", "apply.sh", "uninstall.sh",
    CALL_MIC,
}


def properties() -> dict[str, str]:
    return dict(
        line.split("=", 1)
        for line in (ROOT / "module.prop").read_text(encoding="utf-8").splitlines()
        if line and not line.startswith("#")
    )


def newest(directory: Path) -> Path:
    def version(path: Path) -> list[int]:
        return [int(part) for part in path.name.split("-")[-1].split(".") if part.isdigit()]
    found = [path for path in directory.glob("*") if version(path)]
    if not found:
        raise SystemExit(f"Android SDK component missing: {directory}")
    return max(found, key=version)


def sdk_root() -> Path:
    for candidate in (
        os.environ.get("ANDROID_HOME"), os.environ.get("ANDROID_SDK_ROOT"),
        Path(os.environ.get("LOCALAPPDATA", "/nonexistent")) / "Android/Sdk",
        Path.home() / "Android/Sdk",
    ):
        if candidate and Path(candidate).is_dir():
            return Path(candidate)
    raise SystemExit("Android SDK not found; set ANDROID_HOME")


def jdk_tool(name: str) -> str:
    for home in (os.environ.get("JAVA_HOME"), "C:/Program Files/Android/Android Studio/jbr"):
        tool = shutil.which(name, path=str(Path(home) / "bin")) if home else None
        if tool:
            return tool
    tool = shutil.which(name)
    if not tool:
        raise SystemExit(f"{name} not found; set JAVA_HOME")
    return tool


def run(*command: object) -> None:
    subprocess.run([str(part) for part in command], check=True)


def build_apk(destination: Path) -> Path:
    sdk = sdk_root()
    tools = newest(sdk / "build-tools")
    android = newest(sdk / "platforms") / "android.jar"
    exe = ".exe" if os.name == "nt" else ""
    props = properties()
    keystore = Path(os.environ.get("MIDOMIC_KEYSTORE", Path.home() / ".android/debug.keystore"))
    password = os.environ.get("MIDOMIC_KEYSTORE_PASSWORD", "android")
    if not keystore.is_file():
        keystore.parent.mkdir(parents=True, exist_ok=True)
        run(jdk_tool("keytool"), "-genkeypair", "-keystore", keystore, "-storepass", password,
            "-keypass", password, "-alias", "androiddebugkey", "-keyalg", "RSA",
            "-validity", "10000", "-dname", "CN=Android Debug,O=Android,C=US")
    with tempfile.TemporaryDirectory() as temporary:
        work = Path(temporary)
        for name in ("classes", "dex"):
            (work / name).mkdir()
        run(jdk_tool("javac"), "-nowarn", "-Xlint:-options,-deprecation", "--release", "8",
            "-cp", android, "-d", work / "classes", *sorted((APP / "src").rglob("*.java")))
        run(jdk_tool("java"), "-cp", tools / "lib/d8.jar", "com.android.tools.r8.D8", "--release",
            "--min-api", MIN_SDK, "--lib", android,
            "--output", work / "dex", *sorted((work / "classes").rglob("*.class")))
        run(tools / f"aapt2{exe}", "compile", "--dir", APP / "res", "-o", work / "res.zip")
        run(tools / f"aapt2{exe}", "link", "-o", work / "unsigned.apk", "-I", android,
            "--manifest", APP / "AndroidManifest.xml", "--min-sdk-version", MIN_SDK,
            "--target-sdk-version", MIN_SDK, "--version-code", props["versionCode"],
            "--version-name", props["version"], work / "res.zip")
        with zipfile.ZipFile(work / "unsigned.apk", "a", zipfile.ZIP_DEFLATED) as bundle:
            bundle.writestr(zipfile.ZipInfo("classes.dex", (2000, 1, 1, 0, 0, 0)),
                            (work / "dex/classes.dex").read_bytes(), zipfile.ZIP_DEFLATED)
        run(tools / f"zipalign{exe}", "-f", "4", work / "unsigned.apk", work / "aligned.apk")
        destination.mkdir(parents=True, exist_ok=True)
        apk = destination / APK
        run(jdk_tool("java"), "-jar", tools / "lib/apksigner.jar", "sign", "--ks", keystore,
            "--ks-pass", f"pass:{password}", "--v4-signing-enabled", "false",
            "--out", apk, work / "aligned.apk")
    return apk


def build_call_mic(destination: Path) -> Path:
    prebuilt = newest(sdk_root() / "ndk") / "toolchains/llvm/prebuilt"
    clang = next(prebuilt.glob("*/bin/clang.exe" if os.name == "nt" else "*/bin/clang"))
    destination.mkdir(parents=True, exist_ok=True)
    tool = destination / CALL_MIC
    run(clang, f"--target=aarch64-linux-android{MIN_SDK}", "-O2", "-s",
        "-Wall", "-Wextra", "-Werror", "-o", tool, ROOT / "native/call_mic.c")
    return tool


def build(destination: Path, apk: Path, call_mic: Path) -> Path:
    props = properties()
    destination.mkdir(parents=True, exist_ok=True)
    archive = destination / f"mido-internal-mic-fix-{props['version']}.zip"
    with zipfile.ZipFile(archive, "w", compression=zipfile.ZIP_DEFLATED,
                         compresslevel=9) as bundle:
        for name in PAYLOAD:
            data = (ROOT / name).read_bytes().replace(b"\r\n", b"\n")
            add(bundle, name, data)
        add(bundle, APK, apk.read_bytes())
        add(bundle, CALL_MIC, call_mic.read_bytes())
    digest = hashlib.sha256(archive.read_bytes()).hexdigest()
    archive.with_suffix(".zip.sha256").write_text(
        f"{digest}  {archive.name}\n", encoding="ascii", newline="\n"
    )
    return archive


def add(bundle: zipfile.ZipFile, name: str, data: bytes) -> None:
    entry = zipfile.ZipInfo(name, date_time=(2000, 1, 1, 0, 0, 0))
    entry.create_system = 3
    mode = 0o755 if name in EXECUTABLES else 0o644
    entry.external_attr = (stat.S_IFREG | mode) << 16
    entry.compress_type = zipfile.ZIP_DEFLATED
    bundle.writestr(entry, data, compresslevel=9)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", type=Path, default=ROOT / "dist")
    args = parser.parse_args()
    destination = args.out.resolve()
    result = build(destination, build_apk(destination), build_call_mic(destination))
    print(result)
    print(result.with_suffix(".zip.sha256").read_text(encoding="ascii").strip())


if __name__ == "__main__":
    main()
