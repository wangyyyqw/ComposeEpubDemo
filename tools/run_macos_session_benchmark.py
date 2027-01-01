#!/usr/bin/env python3
"""独立测试JVM采集正式macOS Session主机数据；不判定发布窗口帧率。"""

import argparse
import hashlib
import json
import math
import os
from pathlib import Path
import platform
import statistics
import subprocess

ROOT = Path(__file__).resolve().parents[1]
TEST = "dev.composeepub.demo.performance.MacosSessionBenchmarkTest"


def source_identity():
    modules = ("epubflux-engine", "epub-compose", "composeApp")
    paths = [p for module in modules for p in (ROOT / module / "src").rglob("*") if p.is_file()]
    paths += [ROOT / module / "build.gradle.kts" for module in modules]
    paths += [ROOT / name for name in ("build.gradle.kts", "settings.gradle.kts", "gradle.properties", "composeApp/reader-fonts.tsv", "tools/run_macos_session_benchmark.py")]
    return {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(paths)}


def summarize(reports, pids, out):
    values = {}
    for report in reports:
        if "openWallNs" in report:
            values.setdefault("bookOpen.wallNs", []).append(report["openWallNs"])
        for sample in report["samples"]:
            for field in ("wallNs", "threadCpuNs"):
                if sample.get(field) is not None:
                    values.setdefault(sample["name"] + "." + field, []).append(sample[field])
    summary = {key: {"rawNs": rows, "medianNs": statistics.median(rows), "p95Ns": sorted(rows)[math.ceil(len(rows) * .95) - 1]} for key, rows in values.items()}
    source_sha = hashlib.sha256((out / "source-inputs.json").read_bytes()).hexdigest()
    (out / "summary.json").write_text(json.dumps({"definition": "各样本来自独立测试worker；P95为nearest-rank。无性能通过阈值，非发布GUI帧率或OS缓存冷。", "sourceInputsSha256": source_sha, "processes": sorted(pids), "metrics": summary}, ensure_ascii=False, indent=2) + "\n")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path, help="仓外尚不存在的报告目录")
    parser.add_argument("--epub", type=Path, help="省略则用既有ZIP helper的五章确定性控制")
    parser.add_argument("--runs", type=int, default=5, help="独立测试worker进程数")
    parser.add_argument("--chapter", type=int, default=1, help="待测长章索引")
    args = parser.parse_args()
    out = args.out.resolve()
    if platform.system() != "Darwin" or args.runs < 1 or args.chapter < 0 or out.exists() or out.is_relative_to(ROOT):
        parser.error("须在macOS指定正轮数、非负章索引和仓外新目录")
    if not os.environ.get("EPUB_READER_FONTS_DIR"):
        parser.error("须通过EPUB_READER_FONTS_DIR指定现有正式离线字体")
    epub = args.epub.resolve(strict=True) if args.epub else None
    before = source_identity()
    out.mkdir(parents=True)
    (out / "source-inputs.json").write_text(json.dumps(before, ensure_ascii=False, indent=2) + "\n")
    init = out / "benchmark.init.gradle"
    init.write_text('''allprojects {
    tasks.withType(org.gradle.api.tasks.testing.Test).configureEach {
        if (name == "desktopTest") {
            doFirst { systemProperty "compose.epub.benchmark.classpath", classpath.asPath }
        }
    }
}
''')
    reports, pids = [], set()
    command = [str(ROOT / "gradlew"), "--offline", "--no-parallel", "--max-workers=2", "--console=plain", "--init-script", str(init), ":composeApp:desktopTest", "--rerun", "--tests", TEST]
    for index in range(args.runs):
        directory = out / f"run-{index + 1}"
        directory.mkdir()
        env = dict(os.environ, COMPOSE_EPUB_BENCHMARK_OUT=str(directory / "report.json"), COMPOSE_EPUB_BENCHMARK_CHAPTER=str(args.chapter))
        env.pop("COMPOSE_EPUB_BENCHMARK_INPUT", None)
        if epub:
            env["COMPOSE_EPUB_BENCHMARK_INPUT"] = str(epub)
        (directory / "command.json").write_text(json.dumps({"command": command, "cwd": str(ROOT), "input": str(epub) if epub else None, "fonts": env["EPUB_READER_FONTS_DIR"]}, ensure_ascii=False, indent=2) + "\n")
        with (directory / "run.log").open("x") as log:
            subprocess.run(command, cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
        report = json.loads((directory / "report.json").read_text())
        assert report["pid"] not in pids, "测试worker必须每轮独立"
        pids.add(report["pid"])
        assert source_identity() == before, "测量过程中源码或测试输入改变"
        if reports:
            for key in ("input", "config", "loadedFontBytesBySha256", "runtimeClasspath", *[k for k in report if k.startswith("chapter")]):
                assert report[key] == reports[0][key], f"输入/执行身份/页数/CFI不稳定：{key}"
        reports.append(report)
    summarize(reports, pids, out)
    print(out / "summary.json")


if __name__ == "__main__":
    main()
