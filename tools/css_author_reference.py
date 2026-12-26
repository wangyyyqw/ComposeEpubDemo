#!/usr/bin/env python3
"""以固定 Chrome 作者样式采集对照 Compose 的作者级联与普通块横向几何。"""

import argparse
from collections import Counter
from functools import lru_cache
from hashlib import sha256
import json
import math
from pathlib import Path
import re
import sys
from tempfile import NamedTemporaryFile
from urllib.parse import unquote, urlsplit

from capture_compose import ROOT


TOKENS = ("direction", "writingMode", "whiteSpace", "textAlign", "display", "boxSizing", "fontStyle")
LENGTHS = ("fontSize", "lineHeight")
SIDES = ("padding", "border")
COLORS = (("colorArgb", "color"), ("backgroundArgb", "backgroundColor"))
CSS_PX = re.compile(r"[+-]?(?:\d+(?:\.\d*)?|\.\d+)px")
RGB = re.compile(r"rgba?\(([^()]*)\)")
HOST_BACKDROP = re.compile(r"html,\s*body\s*\{\s*background:\s*#ffffff;\s*\}")
HOST_FONT = re.compile(r"@font-face\s*\{[^{}]*?src:\s*url\(\"(file:[^\"]+)\"\)")


def read(path):
    return json.loads(path.read_text(encoding="utf-8"))


def normalized(text):
    return " ".join(text.split())


def css_px(value):
    return float(value[:-2]) if isinstance(value, str) and CSS_PX.fullmatch(value) else None


def css_sides(value):
    values = [css_px(length) for length in value.split()] if isinstance(value, str) else []
    return values if len(values) == 4 and None not in values else None


def css_color(value):
    match = RGB.fullmatch(value) if isinstance(value, str) else None
    if match is None:
        return None
    try:
        values = [float(component.strip()) for component in match[1].split(",")]
    except ValueError:
        return None
    if len(values) not in (3, 4) or any(not math.isfinite(component) for component in values):
        return None
    red, green, blue = (math.floor(channel + .5) for channel in values[:3])
    alpha = math.floor(values[3] * 255 + .5) if len(values) == 4 else 255
    return alpha << 24 | red << 16 | green << 8 | blue


def css_families(value):
    if not isinstance(value, str):
        return None
    return [name.strip().strip("\"'").casefold() for name in value.split(",")]


def equal(left, right, tolerance):
    if isinstance(left, list) and isinstance(right, list):
        return len(left) == len(right) and all(equal(a, b, tolerance) for a, b in zip(left, right))
    if type(left) in (int, float) and type(right) in (int, float):
        return abs(left - right) <= tolerance
    return left == right


def metric(name, compose, chrome, layer, tolerance=0):
    unavailable = compose is None or chrome is None or isinstance(compose, list) and None in compose
    state = "未验证" if unavailable else "一致" if equal(compose, chrome, tolerance) else "有差异"
    return {"metric": name, "layer": layer, "compose": compose, "chrome": chrome, "state": state}


def unverified(name, compose, chrome, layer, reason):
    return {**metric(name, compose, chrome, layer), "state": "未验证", "reason": reason}


def computed_properties(compose, chrome, white_backdrop):
    a, b = compose["css"], chrome["style"]
    metrics = []
    for key in TOKENS:
        measured, reference = a.get(key), b.get(key)
        if key == "whiteSpace" and measured == "no-wrap":
            measured = "nowrap"
        if key == "textAlign" and chrome["tag"] == "caption" and reference == "-webkit-center":
            reference = "center"
        row = metric(key, measured, reference, "作者计算值")
        if a.get(key) != measured or b.get(key) != reference:
            row["serialized"] = {"compose": a.get(key), "chrome": b.get(key)}
        metrics.append(row)
    metrics.extend(metric(key, a.get(key), css_px(b.get(key)), "作者计算值", .05) for key in LENGTHS)
    weight = b.get("fontWeight")
    metrics.append(metric("fontWeight", a.get("fontWeight"), int(weight) if str(weight).isdigit() else None, "作者计算值"))
    families = a.get("fontFamilies") or None
    metrics.append(metric("fontFamilies", [name.casefold() for name in families] if families else None,
                          css_families(b.get("fontFamily")), "字体请求"))
    metrics.extend(metric(key, a.get(key), css_sides(b.get(key)), "物理盒边", .05) for key in SIDES)
    for key, css in COLORS:
        measured, reference = a.get(key), css_color(b.get(css))
        if key == "backgroundArgb" and compose["path"] == "body" and white_backdrop and measured == 0 and reference == 0xFFFFFFFF:
            metrics.append(unverified(key, measured, reference, "作者计算值", "Chrome 采集宿主注入 html/body 白底"))
        else:
            metrics.append(metric(key, measured, reference, "作者计算值"))
    return metrics


def horizontal_geometry(compose, chrome):
    box, rect = compose.get("horizontalBox"), chrome.get("rect")
    if not box or not rect or chrome["style"].get("display") != "block":
        return []
    return [metric("borderBoxWidth", box["borderWidth"], rect["w"], "普通块尺寸求解", .05),
            metric("borderBoxLeft", box["left"], rect["x"], "普通块尺寸求解", .05),
            metric("usedMargin", box["usedMargin"], css_sides(chrome["style"].get("margin")), "普通块尺寸求解", .05)]


def first_line_left(compose, chrome, pages, transformed):
    line = compose.get("firstTextLine")
    if not (line and line["page"] == 0 and chrome.get("lines") and compose["css"].get("direction") == "ltr" and
            compose["css"].get("textAlign") in ("start", "left") and chrome["style"].get("textAlign") in ("start", "left")):
        return []
    browser_line = chrome["lines"][0]
    if browser_line.get("generatedText") or not browser_line.get("sourceRanges"):
        return []
    observed = [row for row in pages[0]["lines"] if all(equal(a, b, .01) for a, b in
                zip(row["rect"], (line["x"], line["y"], line["width"], line["height"])))]
    original = "".join(part["text"] for part in browser_line["sourceRanges"] if part["element"] == chrome["path"])
    if len(observed) != 1 or not original or normalized(observed[0].get("displayText", "")) != normalized(original):
        return []
    if transformed or chrome["style"].get("display") == "list-item":
        reason = "Chrome 记录变换后的矩形，Compose 采集行框使用绘制变换前的坐标" if transformed else "列表标记的字体度量没有配对"
        return [unverified("firstTextLineLeft", line["x"], browser_line["x"], "实际首行横向位置", reason)]
    return [metric("firstTextLineLeft", line["x"], browser_line["x"], "实际首行横向位置", .5)]


@lru_cache(maxsize=32)
def font_digest(path):
    digest = sha256()
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def chrome_setup(path, allowed_fonts):
    if not path.is_file():
        return {"whiteBackdrop": False, "fonts": []}
    document = path.read_text(encoding="utf-8")
    allowed_fonts = allowed_fonts.resolve()
    backdrop = HOST_BACKDROP.search(document)
    fonts = []
    if backdrop:
        for url in HOST_FONT.findall(document[:backdrop.start()]):
            parsed = urlsplit(url)
            if parsed.netloc:
                continue
            font = Path(unquote(parsed.path)).resolve()
            if (font.is_relative_to(allowed_fonts) and font.suffix.lower() in (".otf", ".ttf") and font.is_file() and
                    font.stat().st_size <= 64 * 1024 * 1024):
                fonts.append({"file": font.name, "sha256": font_digest(font)})
    return {"whiteBackdrop": backdrop is not None, "fonts": fonts}


def configuration(case, compose, chrome, setup):
    a, b = compose["config"], chrome["viewport"]
    blockers = []
    if compose["input"]["sha256"] != case["epubSha256"] or chrome.get("inputSha256") != case["sourceSha256"]:
        blockers.append("样例输入摘要不符")
    if a.get("styleMode") != "author-css" or a.get("overrides") != {} or chrome.get("comparisonMode") != "author-css":
        blockers.append("两侧须使用作者样式模式")
    if (a["contentWidth"], a["contentHeight"]) != (b["w"], b["h"]):
        blockers.append("CSS 正文视口不同")
    observed = {"compose": {"width": a["contentWidth"], "height": a["contentHeight"], "dpr": a["dpr"],
                            "baseLineHeight": a.get("baseLineHeight"), "fonts": a.get("fonts", []),
                            "productionSourceSha256": compose["engine"].get("productionSourceSha256")},
                "chrome": {**b, "version": chrome.get("browserVersion"), "configuredFonts": setup["fonts"],
                           "whiteBackdrop": setup["whiteBackdrop"]}}
    limits = ["缺少 Chrome 已用字体逐字映射，无法裁决文字宽高、基线、行数或实绘",
              "Chrome 是连续文档，无法裁决 Compose 页界、CFI 和交互", "逐像素结果未验证"]
    if a["dpr"] != b["dpr"]:
        limits.append("设备像素密度不同，横向尺寸仅按 CSS px 对照")
    if setup["fonts"] and not {font["sha256"] for font in setup["fonts"]} <= {font["sha256"] for font in a.get("fonts", [])}:
        limits.append("两侧配置的字体文件摘要不同")
    return observed, blockers, limits


def pair_nodes(compose_nodes, chrome):
    observed = {row["path"]: row for row in compose_nodes}
    expected = {row["path"]: row for row in [chrome["body"], *chrome["elements"]]}
    for path in sorted(observed.keys() | expected.keys()):
        a, b = observed.get(path), expected.get(path)
        if a is not None and b is not None and (a["tag"], normalized(a["text"])) == (b["tag"], normalized(b["directText"])):
            yield path, a, b
        else:
            yield path, None, None


def inspect(case, compose_dir, chrome_dir, font_root):
    label, name = case["id"], case["name"]
    if case.get("engine_only"):
        return {"case": name, "id": label, "state": "不适用"}
    compose_path = compose_dir / name / "layout.json"
    chrome_path = chrome_dir / f"browser_{name}.json"
    case_report = {"case": name, "id": label, "compose": str(compose_path.resolve()), "chrome": str(chrome_path.resolve())}
    try:
        compose, chrome = read(compose_path), read(chrome_path)
        setup = chrome_setup(chrome_dir / f"{name}.html", font_root)
        config, blockers, limits = configuration(case, compose, chrome, setup)
        case_report.update(config=config, blockers=blockers, limits=limits)
        if blockers:
            return {**case_report, "state": "配置不符"}
        if len(compose["chapters"]) != 1:
            return {**case_report, "state": "不适用", "limits": limits + ["Chrome 采集未与多章节匹配"]}
        chapter = compose["chapters"][0]
        nodes = []
        transformed = {node["path"] for node in [chrome["body"], *chrome["elements"]]
                       if node["style"].get("transform") not in (None, "none")}
        for path, a, b in pair_nodes(chapter["authorNodes"], chrome):
            if a is None:
                nodes.append({"path": path, "state": "未配对"})
                continue
            under_transform = any(path == parent or path.startswith(parent + "/") for parent in transformed)
            metrics = computed_properties(a, b, setup["whiteBackdrop"])
            if not under_transform:
                metrics += horizontal_geometry(a, b)
            metrics += first_line_left(a, b, chapter["pages"], under_transform)
            nodes.append({"path": path, "class": a["class"], "state": "已配对", "metrics": metrics})
        return {**case_report, "state": "已对照", "nodes": nodes}
    except (OSError, KeyError, ValueError, TypeError, IndexError) as exc:
        return {**case_report, "state": "证据缺失", "error": str(exc)}


def summarize(cases):
    layers = {}
    for case in cases:
        for node in case.get("nodes", []):
            for row in node.get("metrics", []):
                layers.setdefault(row["layer"], Counter())[row["state"]] += 1
    return {"cases": Counter(case["state"] for case in cases), "metrics": layers,
            "nodes": Counter(node["state"] for case in cases for node in case.get("nodes", []))}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", type=Path, required=True)
    parser.add_argument("--chrome", type=Path, required=True)
    parser.add_argument("--compose", type=Path, required=True)
    parser.add_argument("--font-root", type=Path, help="允许读取的 Chrome 参考字体根目录，默认同级 ref")
    parser.add_argument("--case", action="append", default=[], help="按样例编号或名称筛选，可重复")
    parser.add_argument("--out", type=Path, required=True, help="工程外尚不存在的证据 JSON")
    args = parser.parse_args()
    try:
        manifest_path = args.suite / "manifest.json"
        manifest = read(manifest_path)
        requested = set(args.case)
        cases = [case for case in manifest["cases"] if not requested or {case["id"], case["name"]} & requested]
        if requested - {key for case in cases for key in (case["id"], case["name"])} or not cases:
            raise ValueError("样例编号或名称不在清单内")
        output = args.out.resolve()
        if output.is_relative_to(ROOT) or output.exists():
            raise ValueError("--out 须为工程外尚不存在的文件")
        font_root = (args.font_root or args.chrome.parent / "ref").resolve()
        results = [inspect(case, args.compose, args.chrome, font_root) for case in cases]
        report = {"schemaVersion": 1, "suiteManifestSha256": sha256(manifest_path.read_bytes()).hexdigest(),
                  "summary": summarize(results), "cases": results}
        output.parent.mkdir(parents=True, exist_ok=True)
        with NamedTemporaryFile(dir=output.parent, encoding="utf-8", mode="w", delete=False) as temporary:
            json.dump(report, temporary, ensure_ascii=False, indent=2)
            temporary.write("\n")
        Path(temporary.name).rename(output)
    except (OSError, ValueError, KeyError) as exc:
        print(f"作者样式对照失败：{exc}", file=sys.stderr)
        return 1
    print(f"已导出 {len(results)} 个样例的作者样式对照至 {output}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
