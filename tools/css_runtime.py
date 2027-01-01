#!/usr/bin/env python3
"""在本机盘点 EPUB 实际装入的样式、匹配规则与资源候选。"""

import argparse
from base64 import b64decode
from collections import Counter, defaultdict
from dataclasses import dataclass
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory

from capture_compose import ROOT, source_digest
from css_probe import encode


TEST = "dev.composeepub.demo.css.CssRuntimeProbeTest"
SCHEMAS = {
    "publication": ("opf", "chapterCount"), "chapter": ("path", "spineIndex"),
    "sheet": ("path", "state", "parent", "media", "textSha256"),
    "condition": ("path", "kind", "expression", "matched"),
    "rule": ("id", "path", "selector", "state", "selectors", "media", "properties"),
    "archive": ("scope", "code", "path", "severity"), "font-face": ("path", "family", "style", "weight"),
    "resource": ("kind", "path", "state", "source"), "requested-font": ("family", "state"),
    "media-style": ("domPath", "colorArgb", "backgroundArgb"), "hits": ("id", "matches", "elements"),
    "inline": ("domPath", "properties"),
}
MAX_BOOK_BYTES = 128 * 1024 * 1024


@dataclass(frozen=True)
class Job:
    path: Path
    digest: str
    chapter: int
    width: int
    height: int
    dark: bool
    case: str | None = None
    preset: str | None = None

    def request(self, index, checkpoints, events):
        return "\t".join(map(str, (index, encode(str(self.path)), self.chapter, self.width, self.height,
                                   int(self.dark), int(self.case is not None), checkpoints, events))) + "\n"

    def metadata(self):
        return {"bookSha256": self.digest, "chapter": self.chapter, "case": self.case, "preset": self.preset,
                "view": {"width": self.width, "height": self.height, "dark": self.dark}}


def book_digest(path):
    if not path.is_file() or path.suffix.lower() != ".epub" or path.stat().st_size > MAX_BOOK_BYTES:
        raise ValueError("EPUB 须为本地文件且不超过 128 MiB")
    digest = sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def suite_jobs(suite, names, presets, dark):
    manifest = json.loads((suite / "manifest.json").read_text(encoding="utf-8"))
    remaining = set(names)
    for case in manifest["cases"]:
        found = {case["id"], case["name"]}.intersection(names)
        if names and not found:
            continue
        remaining -= found
        path = (suite / case["epub"]).resolve(strict=True)
        if not path.is_relative_to(suite.resolve()):
            raise ValueError(f"样例 {case['id']} 的 EPUB 路径越界")
        digest = book_digest(path)
        if digest != case["epubSha256"]:
            raise ValueError(f"样例 {case['id']} 的 EPUB 摘要与清单不同")
        for preset in presets or case["presets"]:
            view = manifest["presets"][preset]
            yield Job(path, digest, 0, view["contentWidth"], view["contentHeight"], dark, case["name"], preset)
    if remaining:
        raise ValueError("未找到样例 " + "、".join(sorted(remaining)))


def plan(args, chapter_counts=None, book_digests=None):
    all_chapters = getattr(args, "all_chapters", False)
    if not args.suite and not args.book:
        raise ValueError("请提供 --suite 或 --book")
    if all_chapters and args.chapter:
        raise ValueError("--all-chapters 与 --chapter 互斥")
    if all_chapters and not args.book:
        raise ValueError("--all-chapters 需要至少一个 --book")
    if args.book and not args.chapter and not all_chapters:
        raise ValueError("真书需用 --chapter 或 --all-chapters 选择章节")
    if (args.case or args.preset) and not args.suite:
        raise ValueError("--case 和 --preset 需要 --suite")
    jobs = list(suite_jobs(args.suite, args.case, args.preset, args.dark)) if args.suite else []
    books = list(dict.fromkeys(book.resolve(strict=True) for book in args.book))
    widths = list(dict.fromkeys(args.width or [358]))
    chapters = list(dict.fromkeys(args.chapter or []))
    if all_chapters and any(path not in (chapter_counts or {}) for path in books):
        raise ValueError("--all-chapters 需要 EpubBook.open 返回的实际章节数")
    # 无法开书时也保留一次首章采集，确保失败进入报告。
    per_book = {path: range(chapter_counts[path] or 1) if all_chapters else chapters for path in books}
    jobs = list(dict.fromkeys(jobs))
    planned = len(jobs) + sum(map(len, per_book.values())) * len(widths)
    if not planned or planned > args.max_jobs:
        raise ValueError(f"计划有 {planned} 个采集作业，上限 {args.max_jobs}")
    for path, indices in per_book.items():
        digest = (book_digests or {}).get(path) or book_digest(path)
        jobs.extend(Job(path, digest, chapter, width, args.height, args.dark)
                    for chapter in indices for width in widths)
    return jobs


def read_response(path, jobs):
    records = [{**job.metadata(), "events": defaultdict(list)} for job in jobs]
    for line in path.read_text(encoding="ascii").splitlines():
        raw_id, *encoded = line.split("\t")
        ordinal = int(raw_id)
        if not 0 <= ordinal < len(records):
            raise ValueError("探针返回未知作业")
        record = records[ordinal]
        if "status" in record:
            raise ValueError("探针在作业结束后返回额外记录")
        kind, *values = [b64decode(value, validate=True).decode() for value in encoded]
        if kind == "status":
            record["checkpoints"] = int(values[0])
            record["status"] = {"complete": "已采集", "limited": "超出预算", "failed": "执行失败"}[values[1]]
            record["detail"] = values[2] if len(values) > 2 else None
        else:
            record["events"][kind].append(dict(zip(SCHEMAS[kind], values, strict=True)))
    for record in records:
        if "status" not in record:
            raise ValueError("探针没有返回全部作业状态")
        resolve_counts(record)
    return records


def resolve_counts(record):
    events = record["events"]
    hits = {row["id"]: row for row in events.pop("hits", [])}
    for rule in events.get("rule", []):
        count = hits.get(rule["id"], {"matches": "0", "elements": "0"})
        rule.update(selectors=int(rule["selectors"]), matches=int(count["matches"]), elements=int(count["elements"]),
                    properties=rule["properties"].split(",") if rule["properties"] else [])
        if rule["state"] == "parsed":
            rule["matchStatus"] = "命中" if rule["matches"] else ("未命中" if record["status"] == "已采集" else "未验证")
        else:
            rule["matchStatus"] = "未进入匹配"
    for condition in events.get("condition", []):
        condition["matched"] = condition["matched"] == "true"
    for element in events.get("inline", []):
        element["properties"] = element["properties"].split(",") if element["properties"] else []
    if record["case"] and record["case"].startswith("115-"):
        record["mediaBoundary"] = media_boundary(record)


def media_boundary(record):
    width = record["view"]["width"]
    expected = {"colorArgb": "ffff0000" if width >= 400 else "ff008800",
                "backgroundArgb": "ffddeeff" if width <= 400 else ""}
    styles = record["events"].get("media-style", [])
    observed = {field: styles[0][field] for field in expected} if len(styles) == 1 else None
    return {"layer": "级联", "expected": expected, "observed": observed,
            "passed": observed == expected if record["status"] == "已采集" else None}


def summarize(records):
    properties = defaultdict(lambda: {"books": set(), "chapters": set(), "matchingSelectorCount": 0})
    for record in records:
        book = record["bookSha256"]
        for row in record["events"].get("rule", []):
            if not row["matches"]:
                continue
            for property_name in set(row["properties"]):
                entry = properties[property_name]
                entry["books"].add(book)
                entry["chapters"].add((book, record["chapter"]))
                entry["matchingSelectorCount"] += row["matches"]
    return {"jobs": dict(Counter(record["status"] for record in records)),
            "conditions": dict(Counter("成立" if row["matched"] else "不成立" for record in records
                                       for row in record["events"].get("condition", []))),
            "rules": dict(Counter(row["matchStatus"] for record in records for row in record["events"].get("rule", []))),
            "inlineElements": sum(len(record["events"].get("inline", [])) for record in records),
            "matchedProperties": {key: {"books": len(value["books"]), "chapters": len(value["chapters"]),
                                        "matchingSelectorCount": value["matchingSelectorCount"]}
                                  for key, value in sorted(properties.items())}}


def fingerprints():
    engine = ROOT / "epubflux-engine/src"
    sources = [file for target in ("commonMain", "desktopMain") for file in (engine / target).rglob("*.kt")]
    probe = [engine / "desktopTest/kotlin/dev/composeepub/demo/css/CssRuntimeProbeTest.kt", Path(__file__).resolve()]
    return {"composeSourceSha256": source_digest(sources), "probeSha256": source_digest(probe)}


def capture(args):
    output = args.out.resolve()
    if output.is_relative_to(ROOT) or output.exists():
        raise ValueError("--out 须为工程外尚不存在的文件")
    output.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix=".css-runtime-", dir=output.parent) as directory:
        temporary = Path(directory)
        chapter_counts, book_digests = (count_book_chapters(args.book, temporary, args.timeout)
                                        if getattr(args, "all_chapters", False) else (None, None))
        jobs = plan(args, chapter_counts, book_digests)
        hashes = fingerprints()
        request, response = temporary / "request.tsv", temporary / "response.tsv"
        request.write_text("".join(job.request(index, args.checkpoints, args.events) for index, job in enumerate(jobs)), encoding="ascii")
        env = dict(os.environ, COMPOSE_EPUB_CSS_RUNTIME_INPUT=str(request), COMPOSE_EPUB_CSS_RUNTIME_OUTPUT=str(response))
        subprocess.run([str(ROOT / "gradlew"), "--offline", "--console=plain", ":epubflux-engine:desktopTest", "--rerun", "--tests", TEST],
                       cwd=ROOT, env=env, check=True, timeout=args.timeout)
        if fingerprints() != hashes:
            raise ValueError("探针运行期间源码发生变化")
        records = read_response(response, jobs)
        report = {"schemaVersion": 1, **hashes, "summary": summarize(records), "sessions": records,
                  "scope": {"styles": "作者样式与引擎初始值", "matched": "实际 selector 命中，含隐藏元素和伪元素规则",
                            "resources": "候选指向的归档条目，实际解码、注册与回退未验证",
                            "unverified": ["非专属断言的级联胜出", "布局", "分页", "实绘", "交互命中"]}}
        staged = temporary / "report.json"
        staged.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        staged.rename(output)
    return report


def count_book_chapters(books, temporary, timeout):
    request, response = temporary / "chapter-count-request.tsv", temporary / "chapter-count-response.tsv"
    paths = list(dict.fromkeys(path.resolve(strict=True) for path in books))
    if not paths:
        return {}, {}
    digests = {path: book_digest(path) for path in paths}
    request.write_text("".join(f"{index}\t{encode(str(path))}\n" for index, path in enumerate(paths)),
                       encoding="ascii")
    env = dict(os.environ, COMPOSE_EPUB_CSS_CHAPTERS_INPUT=str(request),
               COMPOSE_EPUB_CSS_CHAPTERS_OUTPUT=str(response))
    subprocess.run([str(ROOT / "gradlew"), "--offline", "--console=plain", ":epubflux-engine:desktopTest",
                    "--rerun", "--tests", TEST], cwd=ROOT, env=env, check=True, timeout=timeout)
    counts = {}
    for line in response.read_text(encoding="ascii").splitlines():
        fields = line.split("\t")
        if len(fields) != 2:
            raise ValueError("章节探针返回格式无效")
        index, count = map(int, fields)
        if index in counts or not 0 <= index < len(paths) or count < 0:
            raise ValueError("章节探针返回无效章节数")
        counts[index] = count
    if set(counts) != set(range(len(paths))):
        raise ValueError("章节探针没有返回全部真书")
    return {paths[index]: count for index, count in counts.items()}, digests


def bounded(value, low, high):
    number = int(value)
    if low <= number <= high:
        return number
    raise argparse.ArgumentTypeError(f"请输入 {low} 至 {high} 的整数")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", type=Path, help="css_compatibility.py 生成的样例目录")
    parser.add_argument("--case", action="append", default=[], help="清单中的样例编号或名称，可重复")
    parser.add_argument("--preset", action="append", help="覆盖样例清单中的视口预设")
    parser.add_argument("--book", action="append", type=Path, default=[], help="本机 EPUB，可重复")
    chapter_group = parser.add_mutually_exclusive_group()
    chapter_group.add_argument("--chapter", action="append", type=lambda value: bounded(value, 0, 100000), help="真书章节的零基下标，可重复")
    chapter_group.add_argument("--all-chapters", action="store_true", help="按 EpubBook.open 实际章节数采集所有真书章节")
    parser.add_argument("--width", action="append", type=lambda value: bounded(value, 1, 4096), help="真书正文宽度，可重复")
    parser.add_argument("--height", type=lambda value: bounded(value, 1, 4096), default=812)
    parser.add_argument("--dark", action="store_true", help="使用深色媒体偏好")
    parser.add_argument("--max-jobs", type=lambda value: bounded(value, 1, 512), default=32)
    parser.add_argument("--checkpoints", type=lambda value: bounded(value, 1000, 10000000), default=2000000)
    parser.add_argument("--events", type=lambda value: bounded(value, 50, 50000), default=10000)
    parser.add_argument("--timeout", type=lambda value: bounded(value, 5, 3600), default=600)
    parser.add_argument("--out", type=Path, required=True, help="工程外证据 JSON")
    args = parser.parse_args()
    try:
        report = capture(args)
    except (OSError, ValueError, KeyError, IndexError, subprocess.SubprocessError) as error:
        print(f"运行时采集失败：{error}", file=sys.stderr)
        return 1
    print(f"已导出 {len(report['sessions'])} 个作业至 {args.out}")
    return int(any(session["status"] != "已采集" or not session.get("mediaBoundary", {}).get("passed", True)
                   for session in report["sessions"]))


if __name__ == "__main__":
    sys.exit(main())
