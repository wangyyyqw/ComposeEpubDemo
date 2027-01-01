#!/usr/bin/env python3
"""重复执行第30项桌面确定性样本并汇总输入身份、校验值、耗时与分配量。"""

import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import statistics
import subprocess

ROOT = Path(__file__).resolve().parents[1]
TEST = "dev.composeepub.demo.performance.StageFiveDeterministicBenchmarkTest.collect"
SCENARIOS = (
    "longChapterBatchDelivery",
    "sameLineScrollWithContentRevision",
    "search500Chapters",
    "layoutModeRoundTrip",
    "reverseCrossChapter",
)


def source_identity():
    modules = ("epubflux-engine", "epub-compose", "composeApp")
    paths = [p for module in modules for p in (ROOT / module / "src").rglob("*") if p.is_file()]
    paths += [ROOT / module / "build.gradle.kts" for module in modules]
    paths += [ROOT / name for name in (
        "build.gradle.kts", "settings.gradle.kts", "gradle.properties",
        "composeApp/reader-fonts.tsv", "tools/run_stage5_benchmark.py",
    )]
    return {str(p.relative_to(ROOT)): hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(paths)}


def distribution(values):
    ordered = sorted(values)
    return {
        "count": len(ordered),
        "raw": ordered,
        "min": ordered[0],
        "median": statistics.median(ordered),
        "p95": ordered[max(0, int(len(ordered) * .95 + .999999) - 1)],
        "max": ordered[-1],
    }


def summarize(reports):
    if not reports:
        raise ValueError("缺少运行报告")
    if any(report.get("schema") != 2 for report in reports):
        raise ValueError("基准计量版本不一致，请用当前版本重新采集")
    pids = [report.get("pid") for report in reports]
    if any(pid is None for pid in pids) or len(set(pids)) != len(pids):
        raise ValueError("每轮基准必须来自独立进程")
    first = reports[0].get("scenarios", {})
    if tuple(first.keys()) != SCENARIOS:
        raise ValueError("场景集合不完整或顺序变化")
    scenarios = {}
    for name in SCENARIOS:
        entry = {}
        for report in reports:
            scenario = report.get("scenarios", {}).get(name)
            if not isinstance(scenario, dict):
                raise ValueError(f"缺少场景 {name}")
            if not scenario.get("checksum"):
                raise ValueError(f"{name} 缺少结果校验值")
            if not scenario.get("input"):
                raise ValueError(f"{name} 缺少输入身份")
            samples = scenario.get("samples") or []
            if not samples:
                raise ValueError(f"{name} 缺少样本")
            for sample in samples:
                if not isinstance(sample.get("wallNs"), int) or sample["wallNs"] <= 0:
                    raise ValueError(f"{name} 耗时无效")
                if not isinstance(sample.get("allocatedBytes"), int) or sample["allocatedBytes"] < 0:
                    raise ValueError(f"{name} 分配量无效")
                if not isinstance(sample.get("jvmAllocatedBytes"), int) or sample["jvmAllocatedBytes"] <= 0:
                    raise ValueError(f"{name} 全线程分配量无效")
            entry.setdefault("input", scenario["input"])
            entry.setdefault("checksum", scenario["checksum"])
            entry.setdefault("details", scenario.get("details", {}))
            if scenario["input"] != entry["input"]:
                raise ValueError(f"{name} 输入身份不一致")
            if scenario["checksum"] != entry["checksum"]:
                raise ValueError(f"{name} 结果校验值不一致")
            entry.setdefault("samples", []).extend(samples)
        scenarios[name] = {
            "input": entry["input"],
            "checksum": entry["checksum"],
            "details": entry["details"],
            "timeNs": distribution([sample["wallNs"] for sample in entry["samples"]]),
            "allocatedBytes": distribution([sample["allocatedBytes"] for sample in entry["samples"]]),
            "jvmAllocatedBytes": distribution([sample["jvmAllocatedBytes"] for sample in entry["samples"]]),
        }
    hosts = [json.dumps(report.get("host", {}), sort_keys=True, ensure_ascii=False) for report in reports]
    if len(set(hosts)) != 1:
        raise ValueError("各轮主机环境不一致")
    return {
        "schema": 2,
        "definition": reports[0].get("definition", ""),
        "runs": len(reports),
        "processes": sorted(pids),
        "host": reports[0].get("host", {}),
        "scenarios": scenarios,
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path, help="仓外尚不存在的报告目录")
    parser.add_argument("--runs", type=int, default=5, help="独立测试worker进程数")
    args = parser.parse_args()
    out = args.out.resolve()
    if args.runs < 1 or out.exists() or out.is_relative_to(ROOT):
        parser.error("须指定正轮数和仓外新目录")
    if not os.environ.get("EPUB_READER_FONTS_DIR"):
        parser.error("须通过EPUB_READER_FONTS_DIR指定现有正式离线字体")
    before = source_identity()
    out.mkdir(parents=True)
    source_path = out / "source-inputs.json"
    source_path.write_text(json.dumps(before, ensure_ascii=False, indent=2) + "\n")
    command = [
        str(ROOT / "gradlew"), "--offline", "--no-parallel", "--max-workers=2", "--console=plain",
        "-PportableDesktopTests=true", ":composeApp:desktopTest", "--rerun", "--tests", TEST,
    ]
    reports = []
    for index in range(args.runs):
        directory = out / f"run-{index + 1}"
        directory.mkdir()
        env = dict(os.environ, COMPOSE_EPUB_STAGE5_BENCHMARK_OUT=str(directory / "report.json"))
        (directory / "command.json").write_text(json.dumps({
            "command": command, "cwd": str(ROOT), "runs": args.runs,
            "os": platform.platform(), "fonts": env["EPUB_READER_FONTS_DIR"],
        }, ensure_ascii=False, indent=2) + "\n")
        with (directory / "run.log").open("x") as log:
            subprocess.run(command, cwd=ROOT, env=env, stdout=log, stderr=subprocess.STDOUT, check=True)
        report = json.loads((directory / "report.json").read_text())
        if source_identity() != before:
            raise ValueError("测量过程中源码或基准输入改变")
        reports.append(report)
    try:
        summary = summarize(reports)
    except ValueError as error:
        parser.error(str(error))
    summary["sourceInputsSha256"] = hashlib.sha256(source_path.read_bytes()).hexdigest()
    (out / "summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2) + "\n")
    print(out / "summary.json")


if __name__ == "__main__":
    main()
