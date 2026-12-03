#!/usr/bin/env python3
"""比较同一 EPUB 和排版配置的布局 JSON，定位首处差异。"""

import argparse
import json
import math
from pathlib import Path
import re
import sys


SCHEMA = """布局 JSON v1 的核心字段
  根对象  schemaVersion = 1, sourceCoordinates = "chapter-anchor-utf16",
          input.sha256, config, chapters[]。
  章节    index, path（ZIP 内完整路径）, sourceText, utf16Length, pageCount, pages[]。
  页      index, startCfi, endCfi, lines[]。
  行      sourceRanges, startCfi, endCfi, hardBreak, rect, generated[]。
  章节、章内页、页内行均以 0 为起点。章节按 spine 顺序排列。
  sourceText 是可见原文的章节锚点串。sourceRanges 是该串中的 UTF-16
  半开区间数组，保留原文间隙。图片占位可在锚点串中保留 U+FFFC，图叶另有对象位置。
  generated 记录 {at, text, kind}，at 为行内显示串 UTF-16 偏移。
  页首尾 CFI 取页内首个和最后一个可定位边界。文本终点为排他端点，图片叶自身可充当两端。
  CFI 使用 epubcfi(...) 字符串，无可定位边界时为 null。
  rect 为正文区原点下的 [x, y, width, height]，单位为 CSS px。
  config 记录实际视口、内缩、DPR、字体、回退顺序和阅读覆盖。
  --compare-config diagnose 列出全部配置差异，再报告首处布局差异。
  输入 SHA-256 必须一致。配置不符时，诊断结果仍返回配置不符。
  --details 追加显示串、方向、基线、计算样式及样式区间、对象与解码和告警数据。
  退出码 0 为一致，1 为布局差异，2 为输入或 schema 错误，3 为配置不符。"""

CONFIG_FIELDS = (
    "pageWidth", "pageHeight", "contentWidth", "contentHeight", "insets", "dpr",
    "textScale", "locale", "orientation", "trimTextEdges", "baseFontSize",
    "baseFontFamilies", "overrides", "fonts", "defaultFallback", "sansFallback", "paperArgb",
)
LINE_FIELDS = ("sourceRanges", "startCfi", "endCfi", "hardBreak", "rect", "generated")
LINE_DETAILS = ("displayText", "baseline", "writingMode", "rtl", "style", "runs")
PAGE_DETAILS = ("objects", "images", "warnings")
GEOMETRY_FIELDS = {"rect", "baseLineRect", "baseline", "baselineShift"}


class Difference(Exception):
    pass


def require(condition, message):
    if not condition:
        raise ValueError(message)


def validate_cfis(record):
    for field in ("startCfi", "endCfi"):
        value = record[field]
        require(value is None or isinstance(value, str) and re.fullmatch(r"epubcfi\(.+\)", value),
                f"{field} 须为 EPUB CFI 或 null")


def validate_line(line, text):
    validate_cfis(line)
    require(type(line["hardBreak"]) is bool, "hardBreak 须为布尔值")
    rect = line["rect"]
    require(isinstance(rect, list) and len(rect) == 4 and all(
        type(number) in (int, float) and math.isfinite(number) for number in rect
    ), "rect 须含四个有限数值")
    require(isinstance(line["generated"], list), "generated 须为数组")
    ranges = line["sourceRanges"]
    require(isinstance(ranges, list), "sourceRanges 须为数组")
    for bounds in ranges:
        require(isinstance(bounds, list) and len(bounds) == 2 and
                all(type(offset) is int for offset in bounds), "原文区间须为两个整数")
        start, end = bounds
        length = len(text) // 2
        require(0 <= start < end <= length, f"UTF-16 半开区间越界或为空 {bounds}")
        require(all(index == length or not 0xDC <= text[2 * index + 1] <= 0xDF
                    for index in bounds), f"UTF-16 区间切开代理对 {bounds}")


def validate_chapter(chapter, details):
    label = chapter["path"]
    require(isinstance(label, str) and bool(label), "章节 path 须为非空 ZIP 路径")
    utf16 = chapter["sourceText"].encode("utf-16-le")
    length = chapter["utf16Length"]
    require(type(length) is int and length * 2 == len(utf16), f"{label} 的 utf16Length 与原文不符")
    pages = chapter["pages"]
    count = chapter["pageCount"]
    require(isinstance(pages, list) and type(count) is int and count == len(pages), f"{label} 的 pageCount 与实际页数不符")
    if details:
        chapter["warnings"]
    for page_index, page in enumerate(pages):
        try:
            require(type(page["index"]) is int and page["index"] == page_index, "页 index 须从 0 起连续")
            validate_cfis(page)
            require(isinstance(page["lines"], list), "lines 须为数组")
            if details:
                for field in PAGE_DETAILS:
                    require(isinstance(page[field], list), f"{field} 须为数组")
            for line_index, line in enumerate(page["lines"]):
                try:
                    validate_line(line, utf16)
                    if details:
                        for field in LINE_DETAILS:
                            require(field in line, f"缺少 {field}")
                except (KeyError, TypeError, ValueError) as exc:
                    raise ValueError(f"行 {line_index} {exc}") from exc
        except (KeyError, TypeError, ValueError) as exc:
            raise ValueError(f"{label} 页 {page_index} {exc}") from exc


def read_layout(path, details):
    try:
        layout = json.loads(path.read_text(encoding="utf-8"))
        require(type(layout["schemaVersion"]) is int and layout["schemaVersion"] == 1, "只支持 schemaVersion 1")
        require(layout["sourceCoordinates"] == "chapter-anchor-utf16", "sourceCoordinates 须为 chapter-anchor-utf16")
        require(re.fullmatch(r"[0-9a-f]{64}", layout["input"]["sha256"]), "input.sha256 须为小写十六进制 SHA-256")
        config = layout["config"]
        require(isinstance(config, dict) and all(field in config for field in CONFIG_FIELDS), "config 缺少排版配置字段，见 --help")
        chapters = layout["chapters"]
        require(isinstance(chapters, list), "chapters 须为数组")
        if details:
            require(isinstance(layout["book"], dict), "book 须为对象")
        previous = -1
        for chapter in chapters:
            index = chapter["index"]
            require(type(index) is int and index > previous, "章节 index 须按 spine 递增")
            validate_chapter(chapter, details)
            previous = index
        return layout
    except (KeyError, TypeError, ValueError, AttributeError, OSError, OverflowError) as exc:
        raise ValueError(f"{path} {exc}") from exc


def short(value):
    text = repr(value)
    return text if len(text) <= 120 else text[:117] + "…"


def compare_value(expected, actual, location, tolerance=0.0, geometry=False):
    if geometry and type(expected) in (int, float) and type(actual) in (int, float):
        if abs(expected - actual) <= tolerance:
            return
    elif isinstance(expected, dict) and isinstance(actual, dict):
        for key in expected:
            child = f"{location}.{key}"
            if key not in actual:
                raise Difference(f"{child} 缺字段")
            compare_value(expected[key], actual[key], child, tolerance, key in GEOMETRY_FIELDS)
        if extra := next(iter(sorted(actual.keys() - expected.keys())), None):
            raise Difference(f"{location}.{extra} 多出字段")
        return
    elif isinstance(expected, list) and isinstance(actual, list):
        for index, (left, right) in enumerate(zip(expected, actual)):
            compare_value(left, right, f"{location}[{index}]", tolerance, geometry)
        if len(expected) == len(actual):
            return
    elif expected == actual and isinstance(expected, bool) == isinstance(actual, bool):
        return
    raise Difference(f"{location} 基线 {short(expected)}，对照 {short(actual)}")


def compare_fields(expected, actual, fields, location, tolerance):
    for field in fields:
        compare_value(expected[field], actual[field], f"{location} {field}", tolerance, field in GEOMETRY_FIELDS)


def compare_source(expected, actual, location):
    if expected["sourceText"] == actual["sourceText"]:
        return
    left = expected["sourceText"].encode("utf-16-le")
    right = actual["sourceText"].encode("utf-16-le")
    offset = next((i // 2 for i, pair in enumerate(zip(left, right)) if pair[0] != pair[1]), min(len(left), len(right)) // 2)
    for page in expected["pages"]:
        ranges = [bounds for line in page["lines"] for bounds in line["sourceRanges"]]
        if ranges and min(start for start, _ in ranges) <= offset < max(end for _, end in ranges):
            location += f" 页 {page['index']}"
            break
    index = 2 * offset
    old, new = (text[index:index + 2].decode("utf-16-le", errors="surrogatepass") for text in (left, right))
    raise Difference(f"{location} sourceText 原文 UTF-16 偏移 {offset}，基线 {short(old)}，对照 {short(new)}")


def compare_page(expected, actual, location, tolerance, details):
    left, right = expected["lines"], actual["lines"]
    for index, (old, new) in enumerate(zip(left, right)):
        context = f"{location} 行 {index} 原文 {old['sourceRanges']}"
        fields = LINE_FIELDS + (LINE_DETAILS if details else ())
        compare_fields(old, new, fields, context, tolerance)
    if len(left) != len(right):
        raise Difference(f"{location} 行 {min(len(left), len(right))} 行数基线 {len(left)}，对照 {len(right)}")
    compare_fields(expected, actual, ("startCfi", "endCfi"), location, 0)
    if details:
        compare_fields(expected, actual, PAGE_DETAILS, location, tolerance)


def compare_layout(expected, actual, tolerance, details):
    left, right = expected["chapters"], actual["chapters"]
    for old, new in zip(left, right):
        location = f"章节 {old['index']} {old['path']}"
        compare_fields(old, new, ("index", "path"), location, 0)
        compare_source(old, new, location)
        for o, n in zip(old["pages"], new["pages"]):
            compare_page(o, n, f"{location} 页 {o['index']}", tolerance, details)
        a, b = old["pageCount"], new["pageCount"]
        if a != b:
            raise Difference(f"{location} 页 {min(a, b)} 页数基线 {a}，对照 {b}")
        if details:
            compare_fields(old, new, ("warnings",), location, 0)
    if len(left) != len(right):
        missing = (left if len(left) > len(right) else right)[min(len(left), len(right))]
        raise Difference(f"章节 {missing['index']} {missing['path']} 章节数基线 {len(left)}，对照 {len(right)}")
    if details:
        compare_value(expected["book"], actual["book"], "book")


def config_differences(expected, actual, path="config"):
    if isinstance(expected, dict) and isinstance(actual, dict):
        for key in sorted(expected.keys() | actual.keys()):
            child = f"{path}.{key}"
            if key not in expected or key not in actual:
                missing = "基线" if key not in expected else "对照"
                value = (actual if key not in expected else expected)[key]
                yield f"{child}，{missing}缺字段，已有值 {short(value)}"
            else:
                yield from config_differences(expected[key], actual[key], child)
        return
    if isinstance(expected, list) and isinstance(actual, list) and len(expected) == len(actual):
        for index, (left, right) in enumerate(zip(expected, actual)):
            yield from config_differences(left, right, f"{path}[{index}]")
        return
    try:
        compare_value(expected, actual, path)
    except Difference as exc:
        yield str(exc)


def parse_args():
    parser = argparse.ArgumentParser(description=__doc__, epilog=SCHEMA, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("baseline", type=Path, help="Flutter 基线 layout.json")
    parser.add_argument("candidate", type=Path, help="对照 layout.json")
    parser.add_argument("--tolerance", type=float, default=0.5, help="几何的绝对容差，单位为 CSS px，默认 0.5")
    parser.add_argument("--details", action="store_true", help="同时比较样式、对象、资源、目录和告警等字段")
    parser.add_argument("--compare-config", choices=("strict", "diagnose"), default="strict",
                        help="默认严格检查。diagnose 在配置不符时继续诊断布局")
    parser.add_argument("--cross-engine", dest="compare_config", action="store_const", const="diagnose", help=argparse.SUPPRESS)
    return parser.parse_args()


def main():
    args = parse_args()
    try:
        require(math.isfinite(args.tolerance) and args.tolerance >= 0, "--tolerance 须为非负有限数值")
        expected = read_layout(args.baseline, args.details)
        actual = read_layout(args.candidate, args.details)
        require(expected["input"]["sha256"] == actual["input"]["sha256"], "两份布局的 input.sha256 不同")
    except ValueError as exc:
        print(f"无法比较：{exc}", file=sys.stderr)
        return 2
    settings = list(config_differences(expected["config"], actual["config"]))
    if settings:
        print(f"配置不符，共 {len(settings)} 项")
        for difference in settings:
            print(f"  {difference}")
        if args.compare_config == "strict":
            return 3
    try:
        compare_layout(expected, actual, args.tolerance, args.details)
    except Difference as exc:
        print(f"{'诊断首处差异' if settings else '首处差异'}：{exc}")
        return 3 if settings else 1
    pages = sum(chapter["pageCount"] for chapter in expected["chapters"])
    scope = "布局及扩展字段" if args.details else "核心布局字段"
    prefix = "诊断范围内" if settings else ""
    print(f"{prefix}{scope}一致，{len(expected['chapters'])} 章 {pages} 页，几何容差 {args.tolerance:g} CSS px")
    return 3 if settings else 0


if __name__ == "__main__":
    sys.exit(main())
