#!/usr/bin/env python3
"""在临时目录从指定 Git 提交运行 Flutter EPUB 采集。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

from capture_presets import PRESETS
from capture_validation import validate_capture


TOOLS = Path(__file__).resolve().parent
BASELINE = "9da4dc26870cc849df83b3e770aa829e7a96ba65"
CORE = "packages/reader_core"
CAPTURE_FILES = ("flutter_capture_test.dart", "flutter_layout.dart")


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--flutter-checkout", required=True, type=Path, help="只读 Flutter 项目 Git 根目录")
    parser.add_argument("--baseline", default=BASELINE, help="从指定检出目录读取的提交，默认使用冻结基线")
    parser.add_argument("--epub", required=True, type=Path, help="本地 EPUB 文件")
    parser.add_argument("--out", required=True, type=Path, help="仓库外尚不存在的输出目录")
    parser.add_argument("--preset", choices=PRESETS, default="snapshot", help="视口和字号，默认 snapshot")
    parser.add_argument("--chapter", type=int, action="append", help="spine 下标从 0 起，可重复指定，默认采集整书")
    parser.add_argument("--flutter", default="flutter", help="Flutter SDK 可执行文件，默认使用 PATH")
    parser.add_argument("--pub-lock", type=Path, help="沿用之前采集输出的 pubspec.lock")
    parser.add_argument("--allow-pub-network", action="store_true", help="本地缓存解析失败后允许 pub 联网重试")
    return parser.parse_args()


def git(checkout, *args):
    return subprocess.check_output(["git", "-C", checkout, *args])


def export_engine(checkout, commit, scratch):
    # 新版墨屿将夜间着色器列入资源清单，旧基线中没有该目录。
    shaders = git(checkout, "ls-tree", "-d", "--name-only", commit, f"{CORE}/shaders").decode().splitlines()
    archive = git(checkout, "archive", commit, f"{CORE}/lib", f"{CORE}/pubspec.yaml", *shaders, "test_fonts")
    subprocess.run(["tar", "-xf", "-", "-C", scratch], input=archive, check=True)
    core = scratch / CORE
    (core / "test").mkdir()
    for name in CAPTURE_FILES:
        shutil.copyfile(TOOLS / name, core / "test" / name)
    return core


def resolve_dependencies(args, core, run_flutter, checkout, commit):
    lock = core / "pubspec.lock"
    if args.pub_lock:
        shutil.copyfile(args.pub_lock, lock)
    else:
        lock.write_bytes(git(checkout, "show", f"{commit}:apps/reader_mobile/pubspec.lock"))
    flags = ["--enforce-lockfile"] if args.pub_lock else []
    try:
        run_flutter("pub", "get", "--offline", *flags)
    except subprocess.CalledProcessError:
        if not args.allow_pub_network:
            raise
        run_flutter("pub", "get", *flags)
    graph = json.loads((core / ".dart_tool/package_graph.json").read_text())
    return {
        "pubLockSha256": hashlib.sha256(lock.read_bytes()).hexdigest(),
        "packages": dict(sorted((item["name"], item["version"]) for item in graph["packages"])),
    }


def run_capture(args, checkout, out, scratch):
    tool_digest = capture_digest()
    commit = git(checkout, "rev-parse", "--verify", "--end-of-options", f"{args.baseline}^{{commit}}").decode().strip()
    head = git(checkout, "rev-parse", "--verify", "HEAD").decode().strip()
    flutter = shutil.which(args.flutter)
    if flutter is None:
        raise ValueError("找不到 Flutter SDK，请传入 --flutter")
    flutter = Path(flutter).resolve()
    core = export_engine(checkout, commit, scratch)
    request_path = scratch / "request.json"
    env = dict(os.environ, CI="true", FLUTTER_SUPPRESS_ANALYTICS="true", COMPOSE_EPUB_REQUEST=str(request_path))

    def run_flutter(*command):
        if command[:2] == ("pub", "get"):
            return subprocess.run([flutter, *command], cwd=core, env=env, check=True, stdout=subprocess.DEVNULL)
        return subprocess.run([flutter, *command], cwd=core, env=env, check=True)

    version = json.loads(subprocess.check_output([flutter, "--version", "--machine"], cwd=core, env=env))
    dependencies = resolve_dependencies(args, core, run_flutter, checkout, commit)
    input_file = scratch / "input.epub"
    shutil.copyfile(args.epub, input_file)
    width, height, size = PRESETS[args.preset]
    output = scratch / "capture"
    output.mkdir()
    request = {
        "epubPath": str(input_file), "epubName": args.epub.name, "outputPath": str(output),
        "fontsPath": str(scratch / "test_fonts"), "chapters": sorted(set(args.chapter or [])),
        "contentWidth": width, "contentHeight": height, "fontSize": size,
        "engine": {
            "baselineCommit": commit, "flutterCheckoutHead": head,
            "captureSourceSha256": tool_digest,
            **{key: version[key] for key in ("frameworkVersion", "frameworkRevision", "engineRevision", "dartSdkVersion")},
            **dependencies,
        },
    }
    request_path.write_text(json.dumps(request, ensure_ascii=False), encoding="utf-8")
    run_flutter("test", "--no-pub", "--reporter", "expanded", f"test/{CAPTURE_FILES[0]}")
    if capture_digest() != tool_digest:
        raise ValueError("采集期间采集工具源码发生变化，请在源码稳定后复采")
    validate_capture(output, args.epub, complete_spine=not args.chapter)
    shutil.copyfile(core / "pubspec.lock", output / "pubspec.lock")
    shutil.copytree(output, out)


def capture_digest():
    result = hashlib.sha256()
    for name in sorted((*CAPTURE_FILES, "capture_flutter.py", "capture_presets.py", "capture_validation.py", "compare_layout.py")):
        result.update(name.encode() + b"\0" + hashlib.sha256((TOOLS / name).read_bytes()).digest())
    return result.hexdigest()


def main():
    args = parse_args()
    try:
        flutter_root = args.flutter_checkout.resolve(strict=True)
        repo_root = Path(os.fsdecode(git(flutter_root, "rev-parse", "--show-toplevel").strip())).resolve()
        if repo_root != flutter_root:
            raise ValueError("--flutter-checkout 须指向 Flutter 项目 Git 根目录")
        out = args.out.resolve()
        if out.exists() or any(out.is_relative_to(root) for root in (flutter_root, TOOLS.parent)):
            raise ValueError("--out 须为两个工程外尚不存在的目录，建议位于临时目录")
        if any(index < 0 for index in args.chapter or []):
            raise ValueError("--chapter 须为非负整数")
        with tempfile.TemporaryDirectory(prefix="compose-epub-flutter-") as scratch:
            run_capture(args, flutter_root, out, Path(scratch))
        print(f"已生成 {out / 'layout.json'}、页面 PNG 和 pubspec.lock")
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        print(f"采集失败：{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
