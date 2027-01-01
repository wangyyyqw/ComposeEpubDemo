#!/usr/bin/env python3
"""构建隔离的 Android 采集包，在真机采集 EpubFlux 的排版数据与渲染页面。"""

import argparse
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import tempfile
from xml.etree import ElementTree

from capture_presets import PRESETS
from capture_validation import page_pngs, validate_capture
from compare_layout import read_layout


TOOLS = Path(__file__).resolve().parent
ROOT = TOOLS.parent
APP = "dev.composeepub.demo.capture"
RUNNER = APP + ".AndroidLayoutCapture"
REMOTE = "cache/epub-capture"
FONTS = tuple(f"SourceHan{family}SC-{weight}.otf" for family in ("Serif", "Sans") for weight in ("Regular", "Bold"))
TEST_SOURCE = "kotlin/dev/composeepub/demo/capture"
SHARED_SOURCES = ("CaptureJson.kt", "CaptureLayout.kt", "CaptureStyles.kt", "CaptureMargins.kt", "CaptureFontNames.kt")
MODULE = "composeApp"
MODULES = ("epubflux-engine", "epub-compose", MODULE)
BUILD_INPUTS = ("gradlew", "gradle", "gradle.properties", "settings.gradle.kts", "build.gradle.kts", "sdk/version.txt",
                *(f"{module}/build.gradle.kts" for module in MODULES), f"{MODULE}/reader-fonts.tsv")
PRODUCTION = tuple(f"{module}/src/{part}" for module in MODULES for part in ("commonMain", "androidMain"))
ANDROID_NS = "{http://schemas.android.com/apk/res/android}"


def digest(root, paths):
    result = sha256()
    for path in sorted(paths):
        result.update(path.relative_to(root).as_posix().encode() + b"\0")
        result.update(sha256(path.read_bytes()).digest())
    return result.hexdigest()


def copy_project(project):
    for name in (*BUILD_INPUTS, *PRODUCTION):
        source, target = ROOT / name, project / name
        target.parent.mkdir(parents=True, exist_ok=True)
        if source.is_dir():
            shutil.copytree(source, target)
        else:
            shutil.copy2(source, target)


def add_probe(project):
    sources_dir = project / MODULE / "src/androidMain"
    shared = ROOT / MODULE / "src/desktopTest" / TEST_SOURCE
    sources = [*(shared / name for name in SHARED_SOURCES), *sorted((TOOLS / "android_capture").glob("*.kt"))]
    capture_sources = {path.relative_to(ROOT): path.read_bytes() for path in sources}
    target = sources_dir / TEST_SOURCE
    target.mkdir(parents=True, exist_ok=True)
    for path, contents in capture_sources.items():
        with (target / path.name).open("xb") as source:
            source.write(contents)
    for path in (Path(__file__).resolve(), *(TOOLS / name for name in ("capture_presets.py", "capture_validation.py", "compare_layout.py"))):
        capture_sources[path.relative_to(ROOT)] = path.read_bytes()
    manifest_path = sources_dir / "AndroidManifest.xml"
    manifest = ElementTree.parse(manifest_path)
    ElementTree.register_namespace("android", ANDROID_NS[1:-1])
    ElementTree.SubElement(manifest.getroot(), "instrumentation", {
        ANDROID_NS + "name": RUNNER,
        ANDROID_NS + "targetPackage": APP,
    })
    manifest.write(manifest_path, encoding="utf-8", xml_declaration=True)
    with (project / MODULE / "build.gradle.kts").open("a", encoding="utf-8") as build:
        build.write('\nandroid { buildTypes.named("debug") { applicationIdSuffix = ".capture" } }\n')
        build.write("""
// 只允许隔离采集包的探针访问内部测量数据。
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    if (name != "compileDebugKotlinAndroid") return@configureEach
    val modules = listOf("epubflux-engine", "epub-compose").map { rootProject.file("$it/build") }
    friendPaths.from(libraries.filter { file -> modules.any { file.startsWith(it) } })
}
""")
    result = sha256()
    for path, contents in sorted(capture_sources.items()):
        result.update(path.as_posix().encode() + b"\0" + sha256(contents).digest())
    return result.hexdigest()


def capture_request(args, production_digest, capture_digest):
    width, height, size = PRESETS[args.preset]
    head = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    return dict(name=args.epub.name, width=width, height=height, fontSize=size, checkoutHead=head,
                productionSourceSha256=production_digest, captureSourceSha256=capture_digest)


def build_apk(project, online):
    gradle = [project / "gradlew", "--console=plain", "--project-dir", project]
    if not online:
        gradle.append("--offline")
    subprocess.run([*gradle, ":composeApp:assembleDebug"], cwd=ROOT, check=True)
    return project / MODULE / "build/outputs/apk/debug/composeApp-debug.apk"


def install_probe(adb, apk, manual):
    installed = subprocess.check_output([*adb, "shell", "pm", "list", "packages", APP], text=True)
    if f"package:{APP}" in installed.splitlines():
        raise ValueError(f"设备上已有 {APP}，请先确认并移除旧采集包")
    if not manual:
        subprocess.run([*adb, "install", "-R", apk], check=True)
    else:
        print(f"请将此 APK 传到手机并用系统安装器安装\n{apk}")
        input("安装成功后按回车继续采集 ")
    packages = subprocess.check_output([*adb, "shell", "pm", "path", APP], text=True).splitlines()
    installed_apk = next((line.removeprefix("package:") for line in packages if line.startswith("package:")), None)
    if installed_apk is None:
        raise ValueError(f"设备上找不到采集包 {APP}")
    verify_installed_apk(adb, apk, installed_apk)


def verify_installed_apk(adb, apk, installed_apk):
    sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT", ""))
    signers = sorted((sdk / "build-tools").glob("*/apksigner"), reverse=True)
    apksigner = shutil.which("apksigner") or (signers[0] if signers else None)
    if apksigner is None:
        raise ValueError("找不到 Android SDK 的 apksigner，无法核对安装签名")
    with tempfile.TemporaryDirectory(prefix="compose-installed-apk-") as directory:
        installed_copy = Path(directory) / "installed.apk"
        subprocess.run([*adb, "pull", installed_apk, installed_copy], check=True, stdout=subprocess.DEVNULL)
        expected = apk_signers(apksigner, apk)
        actual = apk_signers(apksigner, installed_copy)
        if expected != actual:
            raise ValueError("设备上安装的采集 APK 签名与本次构建不一致")
        if sha256(apk.read_bytes()).digest() != sha256(installed_copy.read_bytes()).digest():
            raise ValueError("设备上安装的采集 APK 内容 SHA-256 与本次构建不一致")


def apk_signers(apksigner, apk):
    output = subprocess.check_output([apksigner, "verify", "--print-certs", apk], text=True)
    signers = tuple(value.lower() for value in re.findall(
        r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})$", output, re.MULTILINE))
    if not signers:
        raise ValueError(f"无法读取 APK 的 SHA-256 签名证书：{apk}")
    return signers


def device_capture(adb, apk, args, request, staged):
    install_probe(adb, apk, args.manual_install)
    try:
        app = [*adb, "shell", "-T", "run-as", APP]
        subprocess.run([*app, "mkdir", "-p", REMOTE], check=True)
        upload(app, "request.json", json.dumps(request, ensure_ascii=False).encode())
        upload(app, "input.epub", args.epub.read_bytes())
        for name in FONTS:
            upload(app, name, (args.fonts / name).read_bytes())
        result = subprocess.check_output([*adb, "shell", "am", "instrument", "-w", "-r", f"{APP}/{RUNNER}"],
                                         text=True, timeout=args.capture_timeout)
        print(result.strip())
        if "INSTRUMENTATION_CODE: -1" not in result.splitlines():
            raise ValueError("Android 采集测试未成功结束")
        pull_layout(adb, args.epub, staged)
    except BaseException:
        uninstall_probe(adb, required=False)
        raise
    uninstall_probe(adb, required=True)


def uninstall_probe(adb, required):
    try:
        subprocess.run([*adb, "uninstall", APP], check=True, timeout=60)
    except (OSError, subprocess.SubprocessError) as exc:
        message = f"未能卸载本次安装的采集包 {APP}：{exc}"
        if required:
            raise ValueError(message) from exc
        print(message, file=sys.stderr)


def upload(app, name, data):
    subprocess.run([*app, "sh", "-c", f"'cat > {REMOTE}/{name}'"], input=data, check=True)


def pull_layout(adb, epub, staged):
    command = [*adb, "exec-out", "run-as", APP, "cat"]
    path = staged / "layout.json"
    path.write_bytes(subprocess.check_output([*command, f"{REMOTE}/layout.json"], timeout=60))
    layout = read_layout(path, details=False)
    for name in page_pngs(layout):
        (staged / name).write_bytes(subprocess.check_output([*command, f"{REMOTE}/{name}"], timeout=60))
    validate_capture(staged, epub)


def capture(args):
    out = args.out.resolve()
    if out.is_relative_to(ROOT) or out.exists():
        raise ValueError("--out 须为工程外尚不存在的目录")
    if not args.epub.is_file() or args.epub.suffix.lower() != ".epub":
        raise ValueError("--epub 须为本地 EPUB 文件")
    for name in FONTS:
        if not (args.fonts / name).is_file():
            raise ValueError(f"缺少冻结基线字体 {name}")
    adb = [args.adb, "-s", args.serial]
    subprocess.run([*adb, "get-state"], check=True)
    if not subprocess.check_output([*adb, "shell", "getprop", "ro.build.version.sdk"], text=True).strip().isdigit():
        raise ValueError("--serial 须指向可用的 Android 设备")
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix="compose-android-build-") as build, \
            tempfile.TemporaryDirectory(prefix=".android-capture-", dir=out.parent) as output:
        project = Path(build)
        copy_project(project)
        paths = [path for name in PRODUCTION for path in (project / name).rglob("*") if path.is_file()]
        request = capture_request(args, digest(project, paths), add_probe(project))
        staged = Path(output) / "capture"
        staged.mkdir()
        device_capture(adb, build_apk(project, args.online), args, request, staged)
        staged.rename(out)
    print(f"已生成 {out / 'layout.json'} 和页面 PNG")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="adb devices 列出的 Android 真机序列号")
    parser.add_argument("--adb", default="adb", help="adb 可执行文件")
    parser.add_argument("--epub", type=Path, required=True, help="与 Flutter 对照相同的本地 EPUB")
    parser.add_argument("--fonts", type=Path, required=True, help="冻结基线四个 SourceHan OTF 所在目录")
    parser.add_argument("--preset", choices=PRESETS, default="snapshot", help="正文区视口与阅读字号，默认 snapshot")
    parser.add_argument("--out", type=Path, required=True, help="工程外尚不存在的输出目录")
    parser.add_argument("--manual-install", action="store_true", help="用系统安装器安装采集 APK，适用于 USB 安装受限的真机")
    parser.add_argument("--capture-timeout", type=int, default=600, help="设备排版与绘制的超时秒数，默认 600")
    parser.add_argument("--online", action="store_true", help="Gradle 缓存缺少依赖时允许联网补齐")
    try:
        args = parser.parse_args()
        if args.capture_timeout <= 0:
            raise ValueError("--capture-timeout 须为正整数")
        capture(args)
    except (OSError, EOFError, KeyError, ValueError, subprocess.SubprocessError) as exc:
        print(f"采集失败：{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
