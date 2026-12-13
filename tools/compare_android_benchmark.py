"""对照同设备两份采集结果，分别报告开书、重排、翻页及滚动样本。"""
import argparse
import json
import math
import statistics
from pathlib import Path

BOOKS = ("mixed", "notes", "plain")
ACTIONS = ("turn", "hit", "miss", "scroll")


def percentiles(values):
    if not values:
        return {"count": 0}
    ordered = sorted(values)
    return {"count": len(values), "p50Ms": statistics.median(values) / 1e6,
            "p95Ms": ordered[math.ceil(len(values) * .95) - 1] / 1e6}


def frame_stats(frames, action):
    rows = [row for row in frames if row[1] == action]
    valid = [(total, budget) for _, _, total, budget, first, _ in rows
             if first == 0 and total > 0 and budget > 0]
    lost = sum(row[-1] for row in rows)
    return dict(percentiles([total for total, _ in valid]), droppedReports=lost,
                excluded=len(rows) - len(valid),
                overBudget=sum(total > budget for total, budget in valid),
                overBudgetRatio=sum(total > budget for total, budget in valid) / len(valid) if valid else None)


def summarize(data):
    samples = data["samples"]
    timed = {}
    warmup = {}
    for book in BOOKS:
        for phase in ("open", "reflow"):
            key = f"{book}/{phase}"
            rounds = {label: ns for label, action, ns in samples if action == phase and label.startswith(book + "-")}
            if set(rounds) != {f"{book}-{i}" for i in range(21)} or min(rounds.values()) <= 0:
                raise ValueError(f"{key} 缺少完整测量轮次")
            warmup[key] = rounds.pop(book + "-0") / 1e6
            timed[key] = percentiles(list(rounds.values()))
    return dict(source=data["source"], revision=data["revision"], warmupMs=warmup, timed=timed,
                peakPssKiB=data["peakPssKiB"],
                actions={a: percentiles([ns for _, phase, ns in samples if phase == a]) for a in ACTIONS},
                frames={a: frame_stats(data["frames"], a) for a in ACTIONS})


def compare(before, after, tail_limit=.05, memory_limit=.10):
    for key in ("model", "os", "hz", "viewport", "density", "probe", "books"):
        if not before.get(key) or before[key] != after.get(key):
            raise ValueError(f"采集条件不一致或缺失 {key}")
    for report in (before, after):
        if report.get("error") or report["peakPssKiB"] <= 0:
            raise ValueError(report.get("error") or "缺少内存读数")
    a, b = summarize(before), summarize(after)
    failed, missing = [], []
    for name, base in a["timed"].items():
        measured = b["timed"][name]
        if measured["p50Ms"] > base["p50Ms"] * .8:
            failed.append(f"{name} 中位数降幅不足 20%")
        if measured["p95Ms"] > base["p95Ms"] * (1 + tail_limit):
            failed.append(f"{name} P95 回退超限")
    if b["peakPssKiB"] > a["peakPssKiB"] * (1 + memory_limit):
        failed.append("采样峰值 PSS 回退超限")
    for name in ACTIONS:
        pair = [run["frames"][name] for run in (a, b)]
        if any(f["count"] < 300 or f["droppedReports"] for f in pair):
            missing.append(name)
        elif pair[1]["p95Ms"] > pair[0]["p95Ms"] * (1 + tail_limit):
            failed.append(f"{name} 帧耗时 P95 回退超限")
    status = "未达标" if failed else "证据不足" if missing else "达标"
    return dict(status=status, failed=failed, insufficientFrames=missing, before=a, after=b,
                model=before["model"], hz=before["hz"], tailLimit=tail_limit, memoryLimit=memory_limit)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--tail-limit", type=float, default=.05, help="P95 最大回退比例")
    parser.add_argument("--memory-limit", type=float, default=.10, help="采样峰值 PSS 最大回退比例")
    args = parser.parse_args()
    try:
        reports = [json.loads(p.read_text()) for p in (args.before, args.after)]
        result = compare(*reports, args.tail_limit, args.memory_limit)
    except (KeyError, OSError, ValueError) as error:
        parser.error(str(error))
    print(json.dumps(result, ensure_ascii=False, indent=2))
    return {"达标": 0, "未达标": 1, "证据不足": 2}[result["status"]]


if __name__ == "__main__":
    raise SystemExit(main())
