#!/usr/bin/env python3
"""构建独立交互采集包、准备输入及复验系统文件选择器导出的结果。"""

import argparse
import importlib.util
import json
import os
from pathlib import Path
import re
import shutil
import stat
import subprocess
import sys
import tempfile
from xml.etree import ElementTree as ET
from zipfile import BadZipFile, ZIP_DEFLATED, ZipFile
from hashlib import sha256


HERE = Path(__file__).resolve().parent
FONTS = tuple(f"SourceHan{family}SC-{weight}.otf" for family in ("Serif", "Sans") for weight in ("Regular", "Bold"))
INPUT_NAMES = frozenset(("request.json", "input.epub", *FONTS))
RESULT_NAMES = frozenset(("request.json", "build-identity.json", "interactive-result.json", "system-start-attempt.json", "layout.json",
                          "installed-formal-apk.json", "installed-formal-base.apk"))
ANDROID = "{http://schemas.android.com/apk/res/android}"
APP = "dev.composeepub.demo.interactivecapture"
RUNNER = "dev.composeepub.demo.capture.interactive.InteractiveLayoutCapture"
ACTIVITY = "dev.composeepub.demo.capture.interactive.InteractiveCaptureActivity"
DECLARATION = "class AndroidLayoutCapture : Instrumentation() {"


def json_bytes(value):
    return (json.dumps(value, ensure_ascii=False, sort_keys=True, indent=2) + "\n").encode()


def file_sha(path):
    result = sha256()
    with Path(path).open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def member_limit(name, result=False, probe_pngs=()):
    if result:
        probe_member = name in probe_pngs and re.fullmatch(r"paragraph-generic-probe/[qg]-(0|[1-9][0-9]{0,2})\.png", name)
        if name not in RESULT_NAMES and not re.fullmatch(r"s[0-9]{3,}-p[0-9]{3,}\.png", name) and not probe_member:
            raise ValueError(f"不允许的结果 ZIP 条目：{name!r}")
        return 256 * 1024**2 if name.endswith((".png", ".apk")) else 64 * 1024**2
    if name not in INPUT_NAMES:
        raise ValueError(f"不允许的输入 ZIP 条目：{name!r}")
    return 64 * 1024 if name == "request.json" else (256 if name == "input.epub" else 64) * 1024**2


def check_zip(archive, result=False, probe_pngs=()):
    """只接受原根白名单及布局明示的固定探针 PNG；保留解压边界。"""
    names, total = set(), 0
    for entry in archive.infolist():
        limit = member_limit(entry.filename, result, probe_pngs)
        mode = entry.external_attr >> 16
        if entry.filename in names or entry.is_dir() or stat.S_ISLNK(mode) or entry.flag_bits & 1:
            raise ValueError(f"重复、目录、链接或加密 ZIP 条目：{entry.filename!r}")
        if not 0 < entry.file_size <= limit:
            raise ValueError(f"ZIP 条目大小不合法：{entry.filename!r}")
        names.add(entry.filename)
        total += entry.file_size
    if total > (2048 if result else 512) * 1024**2:
        raise ValueError("ZIP 展开总体积超过限制")
    if not result and names != INPUT_NAMES:
        raise ValueError(f"输入 ZIP 必须恰含六个根目录文件，缺少：{sorted(INPUT_NAMES - names)}")
    if result and not set(probe_pngs) <= names:
        raise ValueError("结果 ZIP 缺少布局记录的真实段落探针 PNG")
    return names


def paragraph_probe_pngs(layout):
    """只提取新探针既定 132×2 文件矩阵；不裁定诊断差异或 glyph。"""
    if not isinstance(layout, dict) or not isinstance(layout.get("engine", {}), dict):
        raise ValueError("布局或 engine 不是对象")
    probe = layout.get("engine", {}).get("productionParagraphGenericProbe")
    if probe is None:
        return {}
    if not isinstance(probe, dict):
        raise ValueError("真实段落探针记录不是对象")
    if probe.get("status") in ("error", "unsupported"):
        return {}
    rows = probe.get("records")
    if probe.get("status") != "recorded" or probe.get("sampleCount") != 132 or not isinstance(rows, list) or len(rows) != 132:
        raise ValueError("真实段落探针的 132 条记录不完整")
    result = {}
    try:
        for index, row in enumerate(rows):
            if type(row["index"]) is not int or row["index"] != index:
                raise ValueError("真实段落探针记录下标重复或不连续")
            for branch, prefix in (("production", "q"), ("independentGeneric", "g")):
                pixels = row[branch]["pixels"]
                name, digest = pixels["png"], pixels["pngSha256"]
                if name != f"paragraph-generic-probe/{prefix}-{index}.png" or name in result:
                    raise ValueError("真实段落探针 PNG 路径越界、重复或与矩阵不符")
                if not isinstance(digest, str) or not re.fullmatch(r"[0-9a-f]{64}", digest):
                    raise ValueError("真实段落探针 PNG 缺少有效 SHA-256")
                result[name] = digest
    except (KeyError, TypeError) as error:
        raise ValueError("真实段落探针的 PNG 记录结构不完整") from error
    return result


def result_probe_pngs(archive):
    entries = [entry for entry in archive.infolist() if entry.filename == "layout.json"]
    if not entries:
        return {}
    if len(entries) != 1:
        raise ValueError("结果 ZIP 重复 layout.json")
    entry = entries[0]
    if entry.is_dir() or stat.S_ISLNK(entry.external_attr >> 16) or entry.flag_bits & 1:
        raise ValueError("结果 layout.json 是目录、链接或加密条目")
    if not 0 < entry.file_size <= member_limit("layout.json", result=True):
        raise ValueError("结果 layout.json 为空或超限")
    return paragraph_probe_pngs(json.loads(archive.read(entry)))


def validate_request(request, identity):
    fields = {"name", "width", "height", "fontSize", "checkoutHead", "productionSourceSha256", "captureSourceSha256"}
    if not isinstance(request, dict) or set(request) != fields:
        raise ValueError("request.json 字段须与标准采集请求一致")
    name = request["name"]
    if not isinstance(name, str) or not 1 <= len(name.encode("utf-16-le")) // 2 <= 200 or any(c in name for c in "/\\\x00") or not name.lower().endswith(".epub"):
        raise ValueError("name 须为不含路径的 EPUB 文件名")
    if any(type(request[key]) is not int or not 1 <= request[key] <= 2048 for key in ("width", "height")):
        raise ValueError("width/height 须为 1–2048 的整数")
    if type(request["fontSize"]) not in (int, float) or not 1 <= request["fontSize"] <= 128:
        raise ValueError("fontSize 须为 1–128 的有限数值")
    for key in ("checkoutHead", "productionSourceSha256", "captureSourceSha256"):
        if request[key] != identity[key]:
            raise ValueError(f"输入 {key} 与当前构建身份不符，须重新打包输入")


def load_capture(project, capture_tools=None):
    tools = project / "tools"
    overlay = capture_tools.resolve() if capture_tools else tools
    sys.path.insert(0, str(tools))
    sys.path.insert(0, str(overlay))
    script = overlay / "capture_android.py"
    if not script.is_file():
        script = tools / "capture_android.py"
    spec = importlib.util.spec_from_file_location("_interactive_capture_base", script)
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    module.ROOT, module.TOOLS, module._interactive_overlay = project, tools, overlay
    return module


def capture_sources(capture):
    result = {Path(name): capture.TOOLS / name for name in (
        "capture_android.py", "capture_presets.py", "capture_validation.py", "compare_layout.py")}
    result.update({Path("android_capture") / path.name: path for path in (capture.TOOLS / "android_capture").glob("*.kt")})
    overlay = capture._interactive_overlay
    for relative in list(result):
        if (overlay / relative).is_file():
            result[relative] = overlay / relative
    result.update({Path("android_capture") / path.name: path for path in (overlay / "android_capture").glob("*.kt")})
    return result


def open_runner(source):
    """仅在临时工程将原 final 类开放继承；任何其他源码均逐字保留。"""
    if source.count(DECLARATION) != 1:
        raise ValueError("原 runner 类声明发生变化，拒绝猜测桥接补丁")
    if source.count("open " + DECLARATION) == 1:
        return source, False
    return source.replace(DECLARATION, "open " + DECLARATION, 1), True


def wire_manifest(path, package):
    ET.register_namespace("android", ANDROID[1:-1])
    tree = ET.parse(path)
    root, app = tree.getroot(), tree.getroot().find("application")
    if app is None:
        raise ValueError("原 AndroidManifest 缺少 application")
    queries = root.find("queries")
    if queries is None:
        queries = ET.SubElement(root, "queries")
    if not any(item.get(ANDROID + "name") == "dev.composeepub.demo" for item in queries.findall("package")):
        ET.SubElement(queries, "package", {ANDROID + "name": "dev.composeepub.demo"})
    app.set(ANDROID + "label", "EPUB 隔离交互采集")
    app.set(ANDROID + "allowBackup", "false")
    for activity in app.findall("activity"):
        activity.set(ANDROID + "exported", "false")
        for intent in list(activity.findall("intent-filter")):
            if any(x.get(ANDROID + "name") == "android.intent.category.LAUNCHER" for x in intent.findall("category")):
                activity.remove(intent)
    activity = ET.SubElement(app, "activity", {
        ANDROID + "name": ACTIVITY, ANDROID + "exported": "true",
        ANDROID + "theme": "@android:style/Theme.Material.Light.NoActionBar",
        ANDROID + "configChanges": "orientation|screenSize|smallestScreenSize|keyboardHidden",
    })
    intent = ET.SubElement(activity, "intent-filter")
    ET.SubElement(intent, "action", {ANDROID + "name": "android.intent.action.MAIN"})
    ET.SubElement(intent, "category", {ANDROID + "name": "android.intent.category.LAUNCHER"})
    for instrumentation in list(root.findall("instrumentation")):
        root.remove(instrumentation)
    ET.SubElement(root, "instrumentation", {ANDROID + "name": RUNNER, ANDROID + "targetPackage": package})
    tree.write(path, encoding="utf-8", xml_declaration=True)


def stage_project(capture, project, package):
    """复用原复制/探针入口，工具覆盖只写临时工程，不改源 checkout。"""
    source = capture.ROOT
    tools = capture_sources(capture)
    capture.copy_project(project)
    production = {p.relative_to(project).as_posix(): file_sha(p) for part in capture.PRODUCTION for p in (project / part).rglob("*") if p.is_file()}
    production_digest = capture.digest(project, [project / name for name in production])
    shared = source / capture.MODULE / "src/desktopTest" / capture.TEST_SOURCE
    for name in ("CaptureJson.kt", "CaptureLayout.kt"):
        target = project / shared.relative_to(source) / name
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copy2(shared / name, target)
    mirror = project / "tools"
    mirror.mkdir()
    for relative, path in tools.items():
        destination = mirror / relative
        destination.parent.mkdir(exist_ok=True)
        shutil.copy2(path, destination)
    capture.ROOT, capture.TOOLS, capture.__file__ = project, mirror, str(mirror / "capture_android.py")
    original_capture_digest = capture.add_probe(project)
    target = project / capture.MODULE / "src/androidMain" / capture.TEST_SOURCE
    runner = target / "AndroidLayoutCapture.kt"
    original = runner.read_bytes()
    changed, converted = open_runner(original.decode())
    runner.write_bytes(changed.encode())
    for path in sorted((HERE / "android_interactive_capture").glob("*.kt")):
        with (target / path.name).open("xb") as bridge:
            bridge.write(path.read_bytes())
    shutil.copy2(Path(__file__), mirror / Path(__file__).name)
    wire_manifest(project / capture.MODULE / "src/androidMain/AndroidManifest.xml", package)
    suffix = package.removeprefix("dev.composeepub.demo")
    with (project / capture.MODULE / "build.gradle.kts").open("a") as build:
        build.write(f'\n// 仅限临时交互采集工程，使用指定独立包名。\nandroid {{ buildTypes.named("debug") {{ applicationIdSuffix = "{suffix}" }} }}\n')
    sources = [*target.glob("*.kt"), *mirror.glob("*.py")]
    return dict(productionSourceSha256=production_digest,
                captureSourceSha256=capture.digest(project, sources),
                originalCaptureSourceSha256=original_capture_digest,
                sourceFiles={p.relative_to(project).as_posix(): file_sha(p) for p in sorted(sources)},
                runnerBridge=dict(finalClassOpened=converted, originalSha256=sha256(original).hexdigest(),
                                  compiledSha256=file_sha(runner), change="只在临时副本的类声明前添加 open；onStart/测量/字体/断言逐字保留"),
                productionFiles=production,
                generatedBuildFiles={name: file_sha(project / name) for name in (
                    f"{capture.MODULE}/build.gradle.kts", f"{capture.MODULE}/src/androidMain/AndroidManifest.xml")})


def source_inputs(capture):
    paths = {Path(__file__).resolve(), *(HERE / "android_interactive_capture").glob("*.kt")}
    for name in (*capture.BUILD_INPUTS, *capture.PRODUCTION):
        path = capture.ROOT / name
        if path.is_dir():
            paths.update(p for p in path.rglob("*") if p.is_file())
        else:
            paths.add(path)
    paths.update((capture.ROOT / capture.MODULE / "src/desktopTest" / capture.TEST_SOURCE / name)
                 for name in ("CaptureJson.kt", "CaptureLayout.kt"))
    paths.update(capture_sources(capture).values())
    return {str(path): file_sha(path) for path in sorted(paths)}


def build(args):
    project, out = args.project.resolve(), args.out.resolve()
    if out.exists() or out.is_relative_to(project):
        raise ValueError("--out 须为源工程外尚不存在的目录")
    checkout = (args.identity_checkout or project).resolve()
    head = subprocess.check_output(["git", "--no-optional-locks", "-C", str(checkout), "rev-parse", "HEAD"], text=True).strip()
    status = subprocess.check_output(["git", "--no-optional-locks", "-C", str(checkout), "status", "--porcelain"], text=True)
    capture = load_capture(project, args.capture_tools)
    original_root, original_tools = capture.ROOT, capture.TOOLS
    inputs = source_inputs(capture)
    package = APP
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".interactive-build-", dir=out.parent) as temporary:
        root = Path(temporary)
        source = root / "project"
        source.mkdir()
        identity = stage_project(capture, source, package)
        identity.update(schemaVersion=1, packageName=package, checkoutHead=head,
                        identityCheckout=str(checkout), checkoutStatusPorcelain=status,
                        sourceProject=str(project), captureTools=str((args.capture_tools or project / "tools").resolve()),
                        sourceInputFiles=inputs,
                        systemRunner=RUNNER, hostedExecutionMode="hosted-original-instrumentation-onStart",
                        captureDigestScope="编译的全部采集 Kotlin + 原 Python 工具 + 本构建脚本；不含身份 JSON（避免自引用）")
        assets = source / capture.MODULE / "src/androidMain/assets"
        assets.mkdir(exist_ok=True)
        identity_data = json_bytes(identity)
        (assets / "interactive-capture-build.json").write_bytes(identity_data)
        apk = capture.build_apk(source, args.online)
        sdk = Path(os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT", ""))
        candidates = sorted((sdk / "build-tools").glob("*/apksigner"), reverse=True)
        signer = shutil.which("apksigner") or (str(candidates[0]) if candidates else None)
        if not signer:
            raise ValueError("缺少 apksigner，不能生成可复验的构建产物")
        certificates = capture.apk_signers(signer, apk)
        capture.ROOT, capture.TOOLS = original_root, original_tools
        if source_inputs(capture) != inputs:
            raise ValueError("构建期间源工程、工具或桥接源码改变，拒绝发布")
        ready = root / "ready"
        ready.mkdir()
        shutil.copy2(apk, ready / "interactive-capture.apk")
        (ready / "build-identity.json").write_bytes(identity_data)
        (ready / "artifact.json").write_bytes(json_bytes(dict(
            packageName=package, apkSha256=file_sha(apk), signingCertificateSha256=list(certificates),
            buildIdentitySha256=sha256(identity_data).hexdigest())))
        ready.rename(out)
    print(f"已生成独立交互采集包：{out / 'interactive-capture.apk'}\n包名：{package}")


def read_identity(directory):
    raw = (directory / "build-identity.json").read_bytes()
    artifact = json.loads((directory / "artifact.json").read_bytes())
    if sha256(raw).hexdigest() != artifact["buildIdentitySha256"]:
        raise ValueError("构建身份文件 SHA-256 与 artifact.json 不符")
    return json.loads(raw), artifact


def pack_input(args):
    identity, _ = read_identity(args.build.resolve())
    if args.out.exists() or not args.epub.is_file() or args.epub.suffix.lower() != ".epub":
        raise ValueError("输入须为 EPUB 文件，--out 须尚不存在")
    capture = load_capture(args.project.resolve())
    width, height, size = capture.PRESETS[args.preset]
    request = dict(name=args.epub.name, width=width, height=height, fontSize=size,
                   **{key: identity[key] for key in ("checkoutHead", "productionSourceSha256", "captureSourceSha256")})
    validate_request(request, identity)
    files = {"input.epub": args.epub, **{name: args.fonts / name for name in FONTS}}
    for name, path in files.items():
        if not path.is_file() or not 0 < path.stat().st_size <= member_limit(name):
            raise ValueError(f"输入文件缺失、为空或超限：{path}")
    args.out.parent.mkdir(parents=True, exist_ok=True)
    with ZipFile(args.out, "x", compression=ZIP_DEFLATED) as archive:
        archive.writestr("request.json", json_bytes(request))
        for name, path in files.items():
            archive.write(path, name)
    with ZipFile(args.out) as archive:
        check_zip(archive)
    print(f"已生成六文件输入 ZIP：{args.out}")


def validate_installed(evidence, artifact):
    installed = evidence["installedPackage"]
    if (installed["packageName"] != artifact["packageName"] or installed["baseApkSha256"] != artifact["apkSha256"]
            or installed["splitApks"] or sorted(installed["signingCertificateSha256"]) != sorted(artifact["signingCertificateSha256"])):
        raise ValueError("应用实际读取的已安装 APK/签名/包名与本次构建不符")


def validate_formal_snapshot(directory):
    """正式包快照是单独证据；不可用状态不改变布局/glyph 的成败。"""
    record, snapshot = directory / "installed-formal-apk.json", directory / "installed-formal-base.apk"
    if not record.exists():
        if snapshot.exists():
            raise ValueError("正式包 APK 快照缺少独立来源记录")
        return "not-recorded"
    formal = json.loads(record.read_bytes())
    if formal.get("requestedPackageName") != "dev.composeepub.demo":
        raise ValueError("正式包证据不属于唯一允许读取的固定包")
    if formal.get("status") == "available":
        if not snapshot.is_file() or file_sha(snapshot) != formal.get("baseApkSha256"):
            raise ValueError("正式包安装快照与设备实际读取记录的 SHA-256 不符")
        certificates = formal.get("signingCertificateSha256")
        if not isinstance(certificates, list) or not certificates or not all(isinstance(value, str) and re.fullmatch(r"[0-9a-f]{64}", value) for value in certificates):
            raise ValueError("正式包安装签名证据缺失或不正确")
    elif formal.get("status") not in ("unsupported", "error") or snapshot.exists():
        raise ValueError("正式包不可用状态或快照不一致")
    return formal["status"]


def collect(args):
    out = args.out.resolve()
    if out.exists() or out.is_relative_to(args.project.resolve()):
        raise ValueError("--out 须为工程外尚不存在的目录")
    identity, artifact = read_identity(args.build.resolve())
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(prefix=".interactive-result-", dir=out.parent) as temporary:
        staged = Path(temporary) / "capture"
        staged.mkdir()
        with ZipFile(args.zip) as archive:
            probe_pngs = result_probe_pngs(archive)
            names = check_zip(archive, result=True, probe_pngs=probe_pngs)
            if not {"layout.json", "request.json", "build-identity.json", "interactive-result.json"} <= names:
                raise ValueError("结果缺少布局或身份/执行证据")
            for name in names:
                target = staged / name
                target.parent.mkdir(exist_ok=True)
                with archive.open(name) as source, target.open("xb") as destination:
                    shutil.copyfileobj(source, destination, 64 * 1024)
        if file_sha(staged / "build-identity.json") != artifact["buildIdentitySha256"]:
            raise ValueError("设备导出的构建身份与构建产物不符")
        request = json.loads((staged / "request.json").read_bytes())
        validate_request(request, identity)
        evidence = json.loads((staged / "interactive-result.json").read_bytes())
        if evidence.get("status") != "runner-finished" or evidence.get("resultCode") != -1:
            raise ValueError("原采集器未成功结束；保留原 ZIP 检查异常证据")
        mode = evidence.get("executionMode")
        if mode != "system-instrumentation" and not (args.allow_hosted_runner and mode == "hosted-original-instrumentation-onStart"):
            raise ValueError("该结果不是系统 Instrumentation；接受原 onStart 托管结果须显式 --allow-hosted-runner")
        validate_installed(evidence, artifact)
        formal_status = validate_formal_snapshot(staged)
        if set(evidence["inputs"]) != INPUT_NAMES or evidence["inputs"]["request.json"] != file_sha(staged / "request.json"):
            raise ValueError("导出请求与设备实际导入记录不符")
        if evidence["inputs"]["input.epub"] != file_sha(args.epub):
            raise ValueError("设备导入的 EPUB 与本地复验输入不符")
        capture = load_capture(args.project.resolve())
        layout = capture.validate_capture(staged, args.epub)
        for key in ("checkoutHead", "productionSourceSha256", "captureSourceSha256"):
            if layout["engine"][key] != identity[key]:
                raise ValueError(f"布局身份 {key} 与当前构建不符")
        faces = layout["config"]["fonts"]
        if not isinstance(faces, list) or sorted(face["file"] for face in faces) != sorted(FONTS):
            raise ValueError("布局须含四个原始字体记录")
        for face in faces:
            if face["sha256"] != evidence["inputs"][face["file"]]:
                raise ValueError("布局字体摘要与导入资产不符")
        for name, digest in probe_pngs.items():
            if file_sha(staged / name) != digest:
                raise ValueError(f"真实段落探针 PNG 文件 SHA-256 不符：{name}")
        staged.rename(out)
    print(f"已复验布局/完整 spine/PNG、来源身份及已安装 APK：{out}\n执行方式：{mode}\n独立正式包读取状态：{formal_status}")
    if probe_pngs:
        print("已完整回收 264 张布局明示的真实段落 PNG；诊断像素及 glyph 结论须独立复算，不在此改判。")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    builder = commands.add_parser("build", help="仅构建 APK，不连接或控制手机")
    builder.add_argument("--project", type=Path, required=True)
    builder.add_argument("--capture-tools", type=Path, help="原采集工具的只读覆盖目录；允许只含修改/新增的 android_capture/*.kt")
    builder.add_argument("--identity-checkout", type=Path, help="来源 checkout；源为无 .git 的暂存目录时显式指定")
    builder.add_argument("--out", type=Path, required=True)
    builder.add_argument("--online", action="store_true")
    builder.set_defaults(action=build)
    pack = commands.add_parser("pack-input", help="生成系统文件选择器导入的六文件 ZIP")
    pack.add_argument("--project", type=Path, required=True)
    pack.add_argument("--build", type=Path, required=True)
    pack.add_argument("--epub", type=Path, required=True)
    pack.add_argument("--fonts", type=Path, required=True)
    pack.add_argument("--preset", choices=("snapshot", "default", "portrait", "landscape"), default="snapshot")
    pack.add_argument("--out", type=Path, required=True)
    pack.set_defaults(action=pack_input)
    result = commands.add_parser("collect", help="复验系统创建文档选择器导出的 ZIP")
    result.add_argument("--project", type=Path, required=True)
    result.add_argument("--build", type=Path, required=True)
    result.add_argument("--epub", type=Path, required=True)
    result.add_argument("--zip", type=Path, required=True)
    result.add_argument("--out", type=Path, required=True)
    result.add_argument("--allow-hosted-runner", action="store_true")
    result.set_defaults(action=collect)
    args = parser.parse_args()
    try:
        args.action(args)
    except (OSError, ValueError, KeyError, TypeError, BadZipFile, subprocess.SubprocessError) as error:
        print(f"交互采集失败：{error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
