#!/usr/bin/env python3
"""用 Compose 正式桌面排版和绘制入口采集 snapshot 配置。"""

import argparse
from hashlib import sha256
import os
from pathlib import Path
import subprocess
import sys
import tempfile


ROOT = Path(__file__).resolve().parents[1]
TEST = "dev.composeepub.demo.capture.DesktopLayoutCaptureTest"


def source_digest():
    sources = sorted((ROOT / "composeApp/src/commonMain").rglob("*.kt"))
    digest = sha256()
    for source in sources:
        digest.update(source.relative_to(ROOT).as_posix().encode("utf-8") + b"\0")
        digest.update(sha256(source.read_bytes()).digest())
    return digest.hexdigest()


def capture(args):
    inputs = [path.resolve(strict=True) for path in args.epub]
    if any(not path.is_file() or path.suffix.lower() != ".epub" or "\n" in str(path) for path in inputs):
        raise ValueError("--epub 须为可读的 EPUB 文件，路径中不含换行")
    if len({path.stem for path in inputs}) != len(inputs):
        raise ValueError("每个输入须有不同的 EPUB 文件名")
    out = args.out.resolve()
    if out.is_relative_to(ROOT) or out.exists():
        raise ValueError("--out 须为工程外尚不存在的目录")
    fonts = args.fonts.resolve(strict=True)
    head = subprocess.check_output(["git", "--no-optional-locks", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
    digest = source_digest()
    out.parent.mkdir(parents=True, exist_ok=True)
    env = dict(
        os.environ,
        COMPOSE_EPUB_CAPTURE_INPUTS="\n".join(map(str, inputs)),
        COMPOSE_EPUB_CAPTURE_FONTS=str(fonts),
        COMPOSE_EPUB_CAPTURE_HEAD=head,
        COMPOSE_EPUB_CAPTURE_SOURCE_SHA256=digest,
    )
    gradle = [str(ROOT / "gradlew"), "--console=plain"]
    if not args.online:
        gradle.append("--offline")
    with tempfile.TemporaryDirectory(prefix=".compose-capture-", dir=out.parent) as scratch:
        staged = Path(scratch) / "capture"
        staged.mkdir()
        env["COMPOSE_EPUB_CAPTURE_OUT"] = str(staged)
        subprocess.run([*gradle, ":composeApp:desktopTest", "--rerun", "--tests", TEST], cwd=ROOT, env=env, check=True)
        if source_digest() != digest:
            raise ValueError("采集期间公共源码发生变化，请在源码稳定后复采")
        for path in inputs:
            if not (staged / path.stem / "layout.json").is_file():
                raise ValueError(f"采集未生成 {path.stem}/layout.json")
        staged.rename(out)
    for path in inputs:
        print(f"已生成 {out / path.stem / 'layout.json'} 和页面 PNG")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--epub", type=Path, action="append", required=True, help="本地 EPUB，可重复指定")
    parser.add_argument("--fonts", type=Path, required=True, help="冻结基线的四个 SourceHan OTF 所在目录")
    parser.add_argument("--out", type=Path, required=True, help="工程外尚不存在的证据目录")
    parser.add_argument("--online", action="store_true", help="本地 Gradle 缓存缺少依赖时允许联网获取")
    try:
        capture(parser.parse_args())
    except (OSError, ValueError, subprocess.CalledProcessError) as exc:
        print(f"采集失败：{exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
