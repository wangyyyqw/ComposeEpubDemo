"""对照同设备两份采集结果，分别报告开书、重排、翻页及滚动样本。"""
import argparse
import json
import math
import statistics
from collections import defaultdict
from pathlib import Path

BOOKS = ("mixed", "notes", "plain")
ACTIONS = ("turn", "hit", "miss", "scroll")
SCROLL_DIRECTIONS = [0, 1, -1, 1, -1]
SCROLL_TOUCH_EVENTS_PER_BATCH = 6 * 25


def percentile_index(count, quantile):
    return math.ceil(count * quantile) - 1


def percentiles(values):
    if not values:
        return {"count": 0}
    ordered = sorted(values)
    return {"count": len(values), "p50Ms": statistics.median(values) / 1e6,
            "p95Ms": ordered[percentile_index(len(values), .95)] / 1e6,
            "p99Ms": ordered[percentile_index(len(values), .99)] / 1e6}


def frame_stats(frames, action):
    rows = [row for row in frames if row[1] == action]
    valid = [(total, budget) for _, _, total, budget, first, _ in rows
             if first == 0 and total > 0 and budget > 0]
    lost = sum(row[-1] for row in rows)
    streak = longest = 0
    for _, phase, total, budget, first, lost_before in frames:
        if lost_before:
            streak = 0
        streak = streak + 1 if phase == action and first == 0 and total > budget > 0 else 0
        longest = max(streak, longest)
    # 与耗时采用同一批有效帧。DEADLINE 是该帧的时间预算，单位为纳秒。
    deadlines = [budget for _, budget in valid]
    return dict(percentiles([total for total, _ in valid]), droppedReports=lost,
                deadline=dict(percentiles(deadlines), atOrBelow14Ms=sum(ns <= 14_000_000 for ns in deadlines)),
                excluded=len(rows) - len(valid), firstDraw=sum(row[4] == 1 for row in rows),
                consecutiveOverBudget=longest,
                overBudget=sum(total > budget for total, budget in valid),
                overBudgetRatio=sum(total > budget for total, budget in valid) / len(valid) if valid else None)


def scroll_protocol(samples, records):
    if records is None:
        return dict(available=False, directions=[], forwardTrips=None, returnTrips=None, settled=None, complete=False, batches=[])
    if not isinstance(records, list) or any(not isinstance(row, dict) for row in records):
        raise ValueError("无效的滚动方向诊断")
    labels = [label for label, phase, _ in samples if phase == "scroll"]
    directions = [row.get("direction") for row in records]
    settled = bool(records) and all(row.get("settled") is True for row in records)
    trips = {1: 0, -1: 0}
    for previous, current in zip(records, records[1:]):
        direction = current.get("direction")
        if direction not in trips or previous.get("label") != current.get("label"):
            continue
        endpoints = (0, 1) if direction == 1 else (1, 0)
        if ((previous.get("chapter"), current.get("chapter")) == endpoints and
                previous.get("settled") is True and current.get("settled") is True and
                current.get("handledTouchEvents") == SCROLL_TOUCH_EVENTS_PER_BATCH):
            trips[direction] += 1
    complete = (directions == SCROLL_DIRECTIONS and settled and len(labels) == 1 and
                all(row.get("label") == labels[0] for row in records) and records[0].get("handledTouchEvents") == 0 and
                trips[1] == trips[-1] == 2)
    return dict(available=True, directions=directions, forwardTrips=trips[1], returnTrips=trips[-1],
                settled=settled, complete=complete, batches=records)


def validate_paper_timing(samples, stages):
    # 配色与录制可能落在等待窗口内，不能与两个连续阶段相加。
    parts = {"readyToFrame", "frameToCommit"}
    required = parts | {"paperPrepare", "paperRecord"}
    if not any(name in required for _, _, _, name, _ in stages):
        return
    expected = {(label, phase) for label, phase, _ in samples if phase in ("open", "reflow")}
    observed = defaultdict(dict)
    for label, phase, index, name, duration in stages:
        if name not in required and name != "readyToPaperCommit":
            continue
        group = observed[label, phase]
        if index != 0 or name in group or type(duration) is not int or duration < 0:
            raise ValueError(f"纸面计时异常 {label}/{phase}/{name}")
        group[name] = duration
    if expected != observed.keys():
        raise ValueError("纸面计时未覆盖完整轮次")
    for (label, phase), group in observed.items():
        if not required.issubset(group) or (
                group["readyToFrame"] + group["frameToCommit"] != group.get("readyToPaperCommit")):
            raise ValueError(f"纸面提交时间不闭合 {label}/{phase}")


def summarize(data):
    samples = data["samples"]
    stages = data.get("stages", [])
    validate_paper_timing(samples, stages)
    first_chapter_stages = {}
    for label, phase, index, name, duration in stages:
        if index == 0 and phase in ("open", "reflow"):
            first_chapter_stages.setdefault((label, phase), []).append({"name": name, "durationMs": duration / 1e6})
    text = {}
    for label, phase, index, calls, wall in data.get("textMeasurements", []):
        if calls < 0 or wall < 0 or (calls == 0 and wall != 0):
            raise ValueError(f"无效的同步文字测量 {label}/{phase}")
        if index == 0 and phase in ("open", "reflow") and not label.endswith("-0"):
            text.setdefault((label, phase), []).append((calls, wall))
    timed = {}
    warmup = {}
    tail = {}
    for book in BOOKS:
        for phase in ("open", "reflow"):
            key = f"{book}/{phase}"
            rounds = {label: ns for label, action, ns in samples if action == phase and label.startswith(book + "-")}
            count = sum(action == phase and label.startswith(book + "-") for label, action, _ in samples)
            if count != 21 or set(rounds) != {f"{book}-{i}" for i in range(21)} or min(rounds.values()) <= 0:
                raise ValueError(f"{key} 缺少完整测量轮次")
            warmup[key] = rounds.pop(book + "-0") / 1e6
            timed[key] = percentiles(list(rounds.values()))
            tail[key] = tail_samples(rounds, phase, first_chapter_stages, text)
    result = dict(source=data["source"], revision=data["revision"], warmupMs=warmup, timed=timed, tailSamples=tail,
                  peakPssKiB=data["peakPssKiB"],
                  actions={a: percentiles([ns for _, phase, ns in samples if phase == a]) for a in (*ACTIONS, "wait")},
                  crossed=any(phase == "crossed" and value == 1 for _, phase, value in samples),
                  scrollDiagnostics=scroll_protocol(samples, data.get("scrollDiagnostics")),
                  resources=resource_stats(data.get("resources", [])), phases=stage_stats(stages),
                  frames={a: frame_stats(data["frames"], a) for a in ACTIONS},
                  pss=pss_stats(data.get("pssSamples")),
                  memoryDiagnostics=memory_diagnostic_stats(data.get("memoryDiagnostics")))
    result["paperLayers"] = paper_layer_stats(data["frames"], data.get("paperLayers"))
    peak_diagnostic = data.get("peakMemoryDiagnostic")
    if peak_diagnostic is not None:
        result["peakMemoryDiagnostic"] = peak_memory_diagnostic_stats(
            peak_diagnostic, data.get("pssSamples"), data["peakPssKiB"])
    if text:
        result["textMeasurements"] = text_measurement_stats(text)
    return result


def paper_frame_index(frames, rows):
    # 相同毫秒发生冲突时显式留下未匹配事件，不把相邻帧当成本帧。
    by_time = defaultdict(list)
    seen = set()
    for index, sequence, millis in rows:
        if not 0 <= index < len(frames) or index in seen:
            raise ValueError("图层帧索引无效或重复")
        label, phase = frames[index][:2]
        if phase not in ("turn", "hit", "miss", "scroll") or sequence < 0 or millis < 0:
            raise ValueError("图层帧标记无效")
        by_time[label, phase, sequence, millis].append(index)
        seen.add(index)
    return by_time


def paper_layer_stats(frames, diagnostics):
    if diagnostics is None:
        return dict(available=False)
    base_phases = ("turn", "hit", "miss")
    events = diagnostics["events"]
    if not isinstance(events, list):
        raise ValueError("图层绘制事件无效")
    has_scroll = "scrollBatches" in diagnostics or any(
        isinstance(row, list) and len(row) == 5 and row[1] == "scroll" for row in events)
    phases = ACTIONS if has_scroll else base_phases
    summary = {phase: dict(hits=0, misses=0, unmatchedEvents=0, matchedFrames=0,
                           framesWithMiss=0, overBudgetWithMiss=0, overBudgetHitOnly=0) for phase in phases}
    recording = {phase: [] for phase in phases}
    slow_frames = {phase: [] for phase in phases}
    by_time = paper_frame_index(frames, diagnostics["frames"])
    by_frame = defaultdict(list)
    for label, phase, sequence, millis, nanos in events:
        if phase not in summary or sequence < 0 or millis < 0 or (nanos is not None and nanos < 0):
            raise ValueError("图层绘制事件无效")
        group = summary[phase]
        group["hits" if nanos is None else "misses"] += 1
        if nanos is not None:
            recording[phase].append(nanos)
        indices = by_time.get((label, phase, sequence, millis), ())
        if len(indices) == 1:
            by_frame[indices[0]].append(nanos)
        else:
            group["unmatchedEvents"] += 1
    for index, event_nanos in by_frame.items():
        _, phase, total, budget, first, _ = frames[index]
        group = summary[phase]
        miss = any(nanos is not None for nanos in event_nanos)
        group["matchedFrames"] += 1
        group["framesWithMiss"] += int(miss)
        if first == 0 and total > budget > 0:
            group["overBudgetWithMiss" if miss else "overBudgetHitOnly"] += 1
            if miss:
                slow_frames[phase].append(sum(nanos for nanos in event_nanos if nanos is not None))
    for phase, group in summary.items():
        group["recording"] = percentiles(recording[phase])
        group["overBudgetFrameRecording"] = percentiles(slow_frames[phase])
    result = dict(available=True, phases=summary)
    if "scrollBatches" in diagnostics:
        result["scrollBatches"] = paper_scroll_batches(events, diagnostics["scrollBatches"])
    if "scrollWindow" in diagnostics:
        result["scrollWindow"] = paper_scroll_window(diagnostics["scrollWindow"])
    return result


def paper_scroll_batches(events, batches):
    if not isinstance(batches, list) or len(batches) != 4:
        raise ValueError("滚动图层批次无效")
    expected_directions = SCROLL_DIRECTIONS[1:]
    result = []
    previous_end = 0
    for expected, batch in zip(expected_directions, batches):
        if (not isinstance(batch, list) or len(batch) != 3 or type(batch[0]) is not int or
                type(batch[1]) is not int or type(batch[2]) is not int or batch[0] != expected or
                not 0 <= batch[1] <= batch[2] <= len(events)):
            raise ValueError("滚动图层批次无效")
        if batch[1] < previous_end:
            raise ValueError("滚动图层批次时间顺序错误")
        previous_end = batch[2]
        rows = events[batch[1]:batch[2]]
        if any(row[1] != "scroll" for row in rows):
            raise ValueError("滚动图层批次跨越非滚动事件")
        hits = sum(row[4] is None for row in rows)
        misses = len(rows) - hits
        result.append(dict(direction=expected, firstEventIndex=batch[1], endEventIndexExclusive=batch[2],
                           count=len(rows), hits=hits, misses=misses,
                           hitRate=hits / len(rows) if rows else None,
                           recording=percentiles([row[4] for row in rows if row[4] is not None])))
    if sum(batch["count"] for batch in result) != sum(row[1] == "scroll" for row in events):
        raise ValueError("滚动图层批次未完整覆盖滚动事件")
    return result


def paper_scroll_window(window):
    fields = ("created", "released", "peakLayers", "peakLeases", "endLayers", "endLeases")
    if (not isinstance(window, dict) or any(type(window.get(key)) is not int or window[key] < 0
                                             for key in fields)):
        raise ValueError("滚动纸面窗口资源无效")
    created, released, peak_layers, peak_leases, end_layers, end_leases = (window[key] for key in fields)
    if (released > created or created - released != end_layers or peak_layers < end_layers or
            peak_layers > created or peak_leases > peak_layers or end_leases > end_layers):
        raise ValueError("滚动纸面窗口资源不守恒")
    return dict(**{key: window[key] for key in fields}, balanced=True,
                endZero=end_layers == 0 and end_leases == 0)


def tail_samples(rounds, phase, stages, text):
    ordered = sorted(rounds.items(), key=lambda sample: sample[1])
    selected = {"p95": ordered[percentile_index(len(ordered), .95)], "slowest": ordered[-1]}
    # 阶段可能重复或包含其他阶段，保留同一轮的原始记录顺序。
    result = {}
    for key, (label, duration) in selected.items():
        sample = {"label": label, "totalMs": duration / 1e6, "stages": stages.get((label, phase), [])}
        if measures := text.get((label, phase)):
            sample["textMeasurements"] = [{"calls": calls, "wallMs": wall / 1e6} for calls, wall in measures]
        result[key] = sample
    return result


def text_measurement_stats(text):
    groups = {}
    for (label, phase), measurements in text.items():
        groups.setdefault(f"{label.split('-')[0]}/{phase}", []).extend(measurements)
    result = {}
    for key, measurements in groups.items():
        calls = sorted(count for count, _ in measurements)
        result[key] = dict(wall=percentiles([wall for _, wall in measurements]), calls=dict(
            count=len(calls), p50=statistics.median(calls), p95=calls[percentile_index(len(calls), .95)],
            p99=calls[percentile_index(len(calls), .99)]))
    return result


def resource_stats(records):
    names = ("chapterBytes", "imageBytes", "tasks", "owners", "fontBytes", "encodedBytes")
    peaks = {name: max((r[i + 2] for r in records), default=0) for i, name in enumerate(names)}
    closed = [r for r in records if r[1] == "closed"]
    # 关书观察点持有最后的只读页面快照，另行报告快照估值，不能将其当成活跃租约。
    return dict(peaks=peaks, closed=len(closed), retainedSnapshots=max((r[2] for r in closed), default=0),
                outstanding=[r[0] for r in closed if any(r[3:])])


def pss_stats(records):
    if records is None:
        return dict(available=False, afterClose=dict(count=0))
    if not isinstance(records, list) or any(
        not isinstance(row, list) or len(row) != 3 or not isinstance(row[0], str) or
        not isinstance(row[1], str) or not isinstance(row[2], int) or row[2] <= 0
        for row in records
    ):
        raise ValueError("无效的 PSS 采样记录")
    if not records:
        return dict(available=True, count=0, peak=None, afterClose=dict(count=0))
    peak = max(records, key=lambda row: row[2])
    closed = [row[2] for row in records if row[1] == "closed"]
    return dict(available=True, count=len(records),
                peak=dict(label=peak[0], phase=peak[1], pssKiB=peak[2]),
                afterClose=dict(count=len(closed), p50KiB=statistics.median(closed) if closed else None,
                                p95KiB=sorted(closed)[percentile_index(len(closed), .95)] if closed else None,
                                maxKiB=max(closed) if closed else None))


def peak_memory_diagnostic_stats(record, pss_samples, peak_pss_kib):
    """保留峰值附近的堆诊断，并核对它指向原始 PSS 峰值样本。"""
    required = ("label", "phase", "sampleIndex", "pssKiB")
    if (not isinstance(record, dict) or any(key not in record for key in required) or
            not isinstance(record["label"], str) or not isinstance(record["phase"], str) or
            type(record["sampleIndex"]) is not int or record["sampleIndex"] < 0 or
            type(record["pssKiB"]) is not int or record["pssKiB"] <= 0):
        raise ValueError("无效的峰值内存诊断")
    optional = ("javaHeapUsedBytes", "nativeHeapAllocatedBytes", "gcCountBefore", "gcCountAfter")
    for key in optional:
        value = record.get(key)
        if value is not None and (type(value) is not int or value < 0):
            raise ValueError("无效的峰值内存诊断")
    index = record["sampleIndex"]
    if (not isinstance(pss_samples, list) or index >= len(pss_samples) or
            pss_samples[index] != [record["label"], record["phase"], record["pssKiB"]]):
        raise ValueError("峰值内存诊断未匹配原始 PSS 样本")
    if (not pss_samples or record["pssKiB"] != max(row[2] for row in pss_samples) or
            record["pssKiB"] != peak_pss_kib):
        raise ValueError("峰值内存诊断未指向全局 PSS 最高值")
    result = {key: record[key] for key in (*required, *optional) if key in record}
    before, after = record.get("gcCountBefore"), record.get("gcCountAfter")
    result["gcChanged"] = before != after if before is not None and after is not None else None
    return result


def memory_diagnostic_stats(records):
    if records is None:
        return dict(available=False, points={})
    if not isinstance(records, list):
        raise ValueError("无效的内存诊断记录")
    groups = {}
    fields = ("pssKiB", "javaHeapUsedBytes", "nativeHeapAllocatedBytes", "gcCount")
    for row in records:
        if (not isinstance(row, dict) or not isinstance(row.get("label"), str) or
                row.get("point") not in ("immediate", "250ms", "1000ms")):
            raise ValueError("无效的内存诊断记录")
        for field in fields:
            value = row.get(field)
            if value is not None and (not isinstance(value, int) or value < 0):
                raise ValueError("无效的内存诊断记录")
        groups.setdefault(row["point"], []).append(row)
    points = {}
    for point, rows in groups.items():
        values = {}
        for field in fields:
            samples = [row[field] for row in rows if row.get(field) is not None]
            if samples:
                ordered = sorted(samples)
                values[field] = dict(count=len(samples), p50=statistics.median(samples),
                                     p95=ordered[percentile_index(len(ordered), .95)], max=max(samples))
        points[point] = dict(count=len(rows), **values)
    return dict(available=True, points=points)


def stage_stats(records):
    groups = {}
    for label, phase, index, name, duration in records:
        if phase in ("open", "reflow") and index == 0 and not label.endswith("-0"):
            key = f"{label.split('-')[0]}/{phase}/{name}"
            groups.setdefault(key, []).append(duration)
    return {k: percentiles(v) for k, v in groups.items()}


def absolute_targets(run):
    """按交接文档逐项报告绝对目标，独立于前后版本的相对门槛。"""
    def target(value, limit):
        return dict(value=value, limit=limit, passed=None if value is None else value <= limit)

    def frame_ratio(action):
        stats = run["frames"][action]
        if stats["count"] < 300 or stats["droppedReports"]:
            return None
        if action == "scroll" and not run["scrollDiagnostics"]["complete"]:
            return None
        return stats["overBudgetRatio"]

    wait = run["actions"]["wait"]
    timed = run["timed"]
    return dict(plainOpenP50Ms=target(timed["plain/open"]["p50Ms"], 120),
                mixedOpenP50Ms=target(timed["mixed/open"]["p50Ms"], 150),
                mixedReflowP50Ms=target(timed["mixed/reflow"]["p50Ms"], 80),
                waitP50Ms=target(wait.get("p50Ms") if wait["count"] >= 20 else None, 300),
                turnOverBudgetRatio=target(frame_ratio("turn"), .03),
                scrollOverBudgetRatio=target(frame_ratio("scroll"), .01),
                peakPssMiB=target(run["peakPssKiB"] / 1024, 220))


def compare(before, after, tail_limit=.05, memory_limit=.05):
    for key in ("model", "os", "hz", "viewport", "density", "probe", "books"):
        if not before.get(key) or before[key] != after.get(key):
            raise ValueError(f"采集条件不一致或缺失 {key}")
    for report in (before, after):
        if report.get("error") or report["peakPssKiB"] <= 0:
            raise ValueError(report.get("error") or "缺少内存读数")
    a, b = summarize(before), summarize(after)
    if ("mixed/open/readyToFrame" in a["phases"]) != ("mixed/open/readyToFrame" in b["phases"]):
        raise ValueError("纸面计时仅在一侧报告中出现")
    failed, missing = [], []
    for name, base in a["timed"].items():
        measured = b["timed"][name]
        if measured["p50Ms"] > base["p50Ms"] * .8:
            failed.append(f"{name} 中位数降幅不足 20%")
        if measured["p95Ms"] > base["p95Ms"] * (1 + tail_limit):
            failed.append(f"{name} P95 回退超限")
    if b["peakPssKiB"] > a["peakPssKiB"] * (1 + memory_limit):
        failed.append("采样峰值 PSS 回退超限")
    close_pss = [run["pss"]["afterClose"] for run in (a, b)]
    if any(sample["count"] < 63 or sample.get("p95KiB") is None for sample in close_pss):
        missing.append("关书后 PSS")
    elif close_pss[1]["p95KiB"] > close_pss[0]["p95KiB"] * (1 + memory_limit):
        failed.append("关书后 PSS P95 回退超限")
    pair_wait = [r["actions"]["wait"] for r in (a, b)]
    if any(w["count"] < 20 for w in pair_wait):
        missing.append("跨章等待")
    elif pair_wait[1]["p50Ms"] > pair_wait[0]["p50Ms"] * .8:
        failed.append("跨章等待中位数降幅不足 20%")
    if any(not r["crossed"] for r in (a, b)):
        missing.append("滚动跨章")
    scroll_protocol_comparable = all(r["scrollDiagnostics"]["complete"] for r in (a, b))
    if not scroll_protocol_comparable:
        missing.append("滚动往返协议")
    if any(r["resources"]["closed"] != 63 for r in (a, b)):
        missing.append("关闭后资源检查")
    window = b["paperLayers"].get("scrollWindow")
    if b["resources"]["outstanding"] or (window is not None and not window["endZero"]):
        failed.append("关闭后资源未释放")
    for name in ACTIONS:
        pair = [run["frames"][name] for run in (a, b)]
        if any(f["count"] < 300 or f["droppedReports"] for f in pair):
            missing.append(name)
        if (name == "turn" or name == "scroll" and scroll_protocol_comparable) and all(f["count"] for f in pair):
            if pair[1]["overBudgetRatio"] > pair[0]["overBudgetRatio"]:
                failed.append(f"{name} 超预算帧率上升")
    status = "未达标" if failed else "证据不足" if missing else "达标"
    return dict(status=status, failed=failed, insufficientFrames=missing, before=a, after=b,
                absoluteTargets=absolute_targets(b),
                scrollProtocolComparable=scroll_protocol_comparable,
                model=before["model"], hz=before["hz"], tailLimit=tail_limit, memoryLimit=memory_limit)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("before", type=Path)
    parser.add_argument("after", type=Path)
    parser.add_argument("--tail-limit", type=float, default=.05, help="P95 最大回退比例")
    parser.add_argument("--memory-limit", type=float, default=.05, help="采样峰值 PSS 最大回退比例")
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
