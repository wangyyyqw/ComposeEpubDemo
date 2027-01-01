#!/usr/bin/env python3
"""按样例核对独立的原文、版式、分页和像素断言，汇总已取得的证据。"""

import argparse
import base64
from collections import Counter
from itertools import groupby
import html
import math
from pathlib import Path
import re
import sys
from tempfile import TemporaryDirectory
from xml.etree import ElementTree
from zipfile import ZipFile

from css_compatibility import CSS, choose_cases, dump, epub_input, load_sample, output_directory, planned, read_json
from css_compatibility_backgrounds import CASES as BACKGROUND_CASES, authored_background_checks, background_control_checks, pixel
from css_compatibility_borders import CASES as BORDER_CASES, authored_border_checks
from css_compatibility_cjk_spacing import (CASES as CJK_SPACING_CASES, authored_cjk_spacing_checks,
                                          control_56_checks, control_71_checks, hyphen_control_checks)
from css_compatibility_controls import control_pages
from css_compatibility_emphasis import CASES as EMPHASIS_CASES, authored_emphasis_checks
from css_compatibility_font_metrics import CASES as FONT_CASES, author_paragraphs, authored_font_metric_checks
from css_compatibility_geometry import find_line, geometry_checks, x_coordinate
from css_compatibility_mechanisms import PAINT_SWATCHES, check, checks_for_case, paint_swatches
from css_compatibility_paint import color_bounds, color_counts, image_checks, physical_rect, transform_checks
from css_compatibility_rounding import CASES as ROUNDING_CASES, rounded_box_checks
from css_compatibility_table_layout import CASES as TABLE_CASES, authored_table_layout_checks
from css_clip_hits import clip_hit_checks
from css_hit_probe import fixed_background_identity, font_variant_identity, matching_page, z_index_identity
from css_transform_hits import transform_hit_checks
from epub_adapt import png_decode

ROOT = Path(__file__).resolve().parents[1]
CJK = re.compile(r"[\u3400-\u9fff\U00020000-\U000323af]+")
RUNTIME_RULES = {
    "15": {".sc": {"FontVariantCaps"}, ".st": {"FontStretch"},
           ".lig": {"FontVariantLigatures", "FontFeatureSettings"}},
    "60": {".bleed": {"DuokanBleed"}, ".bleed-r": {"DuokanBleed"}},
    "82": {"body": {"BackgroundImage", "BackgroundAttachment", "BackgroundRepeat", "BackgroundSize"}},
}
FEATURE = re.compile(r"""['"]?([a-zA-Z0-9_]{4})['"]?(?:\s+(on|off|\d+))?""")
KOTLIN_CASES = """
CaptureFontSizeTest: 01
WordSpacingLayoutTest: 02
TextJustifyProductTest: 03 17 18 62
TextDecorationPropagationTest: 04 104
InlineAtomicLineHeightTest: 05 106 108
TextSpacingTrimLayoutTest: 06 40 57 71
CssFontPropertiesTest: 07 15
TextTransformPublicationTest: 08
BoxModelPaginationTest: 09 21 22 23 39 46 47 58 99 113 117
GradientPaintTest: 10 26 29
CaptureListMarkerTest: 11 12 30 31
OverlapPaintTest: 13 68 70 74
ZIndexLinkHitTest: 68
FloatPaginationTest: 14 38
BlockFloatPaginationTest: 93 112
FontFeatureSettingsLayoutTest: 16 89 95
TextEmphasisLayoutTest: 19 55
HyphensStyleTest: 20
UniformBorderPaintTest: 24 25 48 49 50 51 69
BackgroundImagePaintTest: 27 28 52 60 82 105
AuthorBackgroundLayersTest: 82
TableGridTest: 32 33 86
VerticalColumnFlowTest: 34 63 64 66 67
CaptureVerticalTest: 35 56
TransformPaginationTest: 36 79
FilterPaginationTest: 37
PageSliceCompatibilityTest: 41 42 59
TablePaginationTest: 43
PunctuationFontMetricsTest: 44
InitialLetterCssTest: 45
CssPositionTest: 53 75 76 97 115
StyleChapterTest: 54 61
InlineImageMiddleAlignmentTest: 110
HorizontalRubyLayoutTest: 77
CssQuotesTest: 78
FontSizeAdjustLayoutTest: 80
CssFontShapingStyleTest: 81
FontVariantPaintControlTest: 15 81
BorderImagePaginationTest: 82
BackdropFilterPaginationTest: 83
CssTextCombineUprightTest: 84
BlockAspectRatioTest: 88
FlexPaginationTest: 90 91 92 94
ClipPathCssTest: 96
CssStructuralSelectorTest: 98
TextEmphasisCssTest: 100 101 102
AtomicInlineBoxPaginationTest: 103
NarrowFloatPaginationTest: 107 109
UniformBorderPaintTest: 111
ReaderBackgroundSyntaxPaintTest: 114
TextSpacingTrimLayoutTest: 116
CssCalculationPaginationTest: 118
ObjectFitPaintTest: 72
PageBleedTest: 60 73
"""


def kotlin_sources():
    files = {path.stem: str(path.relative_to(ROOT)) for module in ("composeApp", "epubflux-engine", "epub-compose")
             for test in ("commonTest", "desktopTest") for path in (ROOT / module / "src" / test).rglob("*Test.kt")}
    cases = {}
    for row in KOTLIN_CASES.strip().splitlines():
        name, numbers = row.split(":", 1)
        if name not in files:
            continue
        for number in numbers.split():
            cases.setdefault(number, []).append(files[name])
    return cases, files


def author_document(epub, path):
    with ZipFile(epub) as archive:
        return ElementTree.fromstring(archive.read(path))


def text_without_markup(node, chunks):
    local = node.tag.rsplit("}", maxsplit=1)[-1]
    if local in {"head", "style", "script", "rt", "rp"} or "hidden" in node.attrib:
        return
    if node.text:
        chunks.append(node.text)
    for child in node:
        text_without_markup(child, chunks)
        if child.tail:
            chunks.append(child.tail)


def uncovered_source(chapter):
    source = chapter["sourceText"].encode("utf-16-le")
    gaps, last = [], 0
    ranges = sorted(bounds for page in chapter["pages"] for line in page["lines"] for bounds in line["sourceRanges"])
    for start, end in [*ranges, (chapter["utf16Length"], chapter["utf16Length"])]:
        if start > last:
            text = source[2 * last:2 * start].decode("utf-16-le")
            if text.replace("\ufffc", "").strip():
                gaps.append({"range": [last, start], "text": text[:40]})
        last = max(last, end)
    return gaps


def chapter_checks(epub, chapter, directory):
    xml = author_document(epub, chapter["path"])
    chunks = []
    text_without_markup(xml, chunks)
    actual = re.sub(r"\s+", "", chapter["sourceText"])
    # 作者正文的连续汉字用于跨空白、空元素和同章注音的粗筛。
    needles = dict.fromkeys(word for chunk in chunks for word in CJK.findall(chunk) if len(word) >= 4)
    missing = [word for word in needles if word not in actual]
    pages = chapter["pages"]
    lines = [line for page in pages for line in page["lines"]]
    cfis = [(page["startCfi"], page["endCfi"]) for page in pages if any(line["sourceRanges"] for line in page["lines"])]
    links = [node.get("href") for node in xml.iter() if node.tag.endswith("}a") and node.get("href")]
    gaps = uncovered_source(chapter)
    optional = (any(item["kind"] == "inlineBox" for page in pages for item in page["objects"])
                or any(item["text"] == "…" for line in lines for item in line["generated"]))
    return [
        check("作者正文汉字片段", "原文", "作者 XHTML 正文的连续汉字片段在章原文可见",
              {"片段数": len(needles), "缺片段": missing[:12]}, not missing if needles else None),
        check("UTF-16 可见范围", "原文", "章原文除空白和对象标记外均可定位到行",
              {"缺区间数": len(gaps), "样本": gaps[:8], "行外对象或省略标记": optional},
              None if gaps and optional else not gaps),
        check("页首尾 CFI", "分页", "含有带来源行的页面均包含两个 CFI",
              {"有来源页": len(cfis), "有效页界": sum(bool(first and last) for first, last in cfis)},
              all(first and last for first, last in cfis) if cfis else None),
        check("行框尺寸与页图", "采集完整性", "行框尺寸非负，逐页 PNG 通过校验",
              {"行数": len(lines), "页图": [str(directory / page["png"]) for page in pages]},
              all(min(line["rect"][2:]) >= 0 for line in lines)),
        check("链接点击", "命中", "点击应返回同一 href 或 CFI",
              {"作者链接": links, "捕获定位字段": "页、行 CFI"}, None),
    ]


def logical_sides(lines):
    ltr = next((line for line in lines if line["displayText"].startswith("逻辑属性")), None)
    rtl = next((line for line in lines if line["displayText"].startswith("RTL 对照")), None)
    if ltr is None or rtl is None:
        return [check("LTR / RTL 盒侧镜像", "级联和布局", "找到 LTR 与 RTL 目标行", [], False)]
    a, b = ltr["style"], rtl["style"]
    mirrored = a["margin"][::2] == b["margin"][::2][::-1] and a["padding"][::2] == b["padding"][::2][::-1]
    return [
        check("LTR / RTL 盒侧镜像", "级联和布局", "内外边距镜像且左右有区分",
              [a["margin"], b["margin"], a["padding"], b["padding"]],
              mirrored and a["margin"][0] != a["margin"][2] and a["padding"][0] != a["padding"][2]),
        check("RTL 方向已作用", "布局", [False, True], [ltr["rtl"], rtl["rtl"]], not ltr["rtl"] and rtl["rtl"]),
    ]


def border_pixels(png, cfg, lines):
    if len(lines) < 2:
        return [check("边框图与 fill", "实绘", "存在两个作者边框目标", len(lines), False)]
    upper, lower = lines[:2]
    red, backdrop = (230, 40, 40), (244, 242, 236)
    first = color_counts(png, cfg, (26, upper["rect"][1] - 20, 4, 4))
    empty = color_counts(png, cfg, (185, upper["rect"][1] + 21, 4, 4))
    filled = color_counts(png, cfg, (160, lower["rect"][1] + 28, 40, 4))
    return [
        check("边框资源红色上角", "实绘", "上角可见内嵌资源的红色",
              first[red], first[red] > 0),
        check("无 fill 中央保有底色", "实绘", "中心仍是源图定义的底色",
              empty[backdrop], bool(empty) and empty[backdrop] == sum(empty.values())),
        check("fill 覆盖中央底色", "实绘", "中心存在边框图原色且无底色",
              {"填充色像素": filled[red], "固定背景像素": filled[backdrop]}, filled[red] > 0 and filled[backdrop] == 0),
    ]


def emphasis_pixels(png, cfg, lines):
    tests = {"简写颜色": (204, 0, 0), "默认空心": (0, 102, 204), "简写重置": (0, 128, 0),
             "后写长属性": (0, 102, 204), "无效值": (0, 102, 204), "继承当前色": (0, 128, 0), "重置为无": None}
    result = []
    for phrase, color in tests.items():
        line = next((item for item in lines if item["displayText"].startswith(phrase)), None)
        if line is None:
            result.append(check(phrase, "实绘", "存在作者对照行", [], False))
            continue
        x, y, w, h = line["rect"]
        colors = color_counts(png, cfg, (x, y - 18, w, 18))
        if color:
            observed = colors[color]
        else:
            below = color_counts(png, cfg, (x, y, w, h + 12))
            # 前例继承的下侧芝麻标记为蓝色，正文是黑色，包含下侧绘制区一并判定。
            blue_pixels = sum(count for (r, g, b), count in below.items() if g > r + 20 and b > g + 20)
            observed = sum(count for rgb, count in colors.items() if rgb != (255, 255, 255)) + blue_pixels
        result.append(check(phrase, "实绘", {"标记 RGB": color}, observed, observed > 0 if color else observed == 0))
    return result


def media_checks(lines, width):
    by_text = {line["displayText"]: line for line in lines}
    media = by_text.get("嵌套媒体逐层合取", {}).get("style", {})
    foreground = 0xFFFF0000 if width >= 400 else 0xFF008800
    background = 0xFFDDEEFF if width <= 400 else 0
    expected = [foreground, background]
    actual = [media.get("colorArgb"), media.get("backgroundArgb")]
    auto = by_text.get("偏移默认 auto", {}).get("rect", [None])[0]
    inherited = by_text.get("显式继承左偏移", {}).get("rect", [None])[0]
    texts = ("甲  乙", "丙 丁 戊 己  庚")
    return [
        check("嵌套媒体条件与阈值", "级联", expected, actual, expected == actual),
        check("相对左移默认值和继承值", "布局", [0, 30], [auto, inherited],
              auto is not None and inherited is not None and
              math.isclose(auto, 0, abs_tol=0.25) and math.isclose(inherited, 30, abs_tol=0.25)),
        check("段落保留空白且子节点归一空白", "布局", texts, list(by_text), all(text in by_text for text in texts)),
    ]


def relative_width(lines, config):
    # 来自样例中的两个字号及 width: calc(100% - 2em); margin: 0 auto。
    # 左侧余额为一个当前有效 em，只能由本采集断言起点位置，盒宽本身仍待验证。
    positions = {item["displayText"]: item["rect"][0] for item in lines}
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    return [check(label + "的自动左边距", "布局", size * scale, positions.get(label),
                  label in positions and math.isclose(positions[label], size * scale, abs_tol=0.25))
            for label, size in (("窄框小字", 18), ("窄框大字", 24), ("宽框小字", 18), ("宽框大字", 24))]


def measured_edges(name, layer, expected, actual, tolerance):
    return check(name, layer, expected, actual, actual is not None and len(actual) == len(expected) and
                 all(math.isclose(a, b, rel_tol=0, abs_tol=tolerance) for a, b in zip(actual, expected)))


def box_sizing_checks(image, lines, config, region, scale):
    # 宽度与边框按 CSS px，普通 padding 随阅读字号缩放。
    cases = (
        ("content-box", (51, 102, 204), (238, 243, 255), 200, 10 * scale, 3),
        ("border-box", (204, 51, 102), (255, 238, 243), 200 - 2 * (10 * scale + 3), 10 * scale, 3),
        ("auto 宽度", (51, 51, 51), None, config["contentWidth"] - 2 * (20 * scale + 2), 20 * scale, 2),
    )
    result = []
    tolerance = 1 / config["dpr"] + 1e-6
    for label, border, background, content, padding, stroke in cases:
        outer = content + 2 * (padding + stroke)
        border_box = color_bounds(image, config, region, border)
        result.append(measured_edges(label + "外框左右边缘", "实绘", [0, outer],
                                     border_box[::2] if border_box else None, tolerance))
        if background:
            padding_box = color_bounds(image, config, region, background)
            result.append(measured_edges(label + "两侧边框内缘", "实绘", [stroke, outer - stroke],
                                         padding_box[::2] if padding_box else None, tolerance))
        result.append(x_coordinate(lines, label, stroke + padding))
    return result


def percentage_box_checks(image, lines, config, region, scale):
    width = config["contentWidth"]
    line_height = 17 * scale * config["overrides"]["lineHeight"]
    paragraph_margin = 6 * scale
    first_margin = 0.02 * width
    # 前两段的相邻正外边距折叠，取较大值。负左边距独立于垂直折叠。
    cases = (
        ("百分比 padding", (238, 255, 238), 0.05 * width, 0.95 * width, first_margin,
         0.05 * width, 0.05 * width),
        ("左右百分比外边距", (255, 238, 238), 0.10 * width, 0.95 * width, max(first_margin, paragraph_margin),
         0.10 * width, 0),
        ("负外边距", (238, 238, 255), -10 * scale, width, paragraph_margin, 0, 0),
    )
    bottom = 0
    result = []
    tolerance = 1 / config["dpr"] + 1e-6
    for label, rgb, left, right, margin, before, after in cases:
        argb = int.from_bytes(bytes((255, *rgb)), "big")
        count = sum(line["style"].get("backgroundArgb") == argb for line in lines)
        top = bottom + margin
        bottom = top + before + count * line_height + after
        actual = color_bounds(image, config, region, rgb) if count else None
        result.append(measured_edges(label + "背景外缘和相邻外边距", "实绘",
                                     [left, top, right, bottom], actual, tolerance))
        line = find_line(lines, label)
        result.append(measured_edges(label + "正文与背景顶边间距", "布局", [top + before],
                                     [line["rect"][1]] if line else None, 0.25))
    return result


def absolute_box_checks(image, config, region, scale):
    width, height = config["contentWidth"], config["contentHeight"]
    cases = (
        ("left/top", (51, 102, 153), 24, 18, 118, 52 * scale),
        ("right/top", (122, 79, 53), width - 20 - 112 - 6 * scale, 94 + 4 * scale, 112, 50 * scale),
        ("left/bottom", (71, 107, 63), 42 + 4 * scale, height - 28 - (54 + 8) * scale, 126, 54 * scale),
    )
    stroke = 3
    tolerance = 1 / config["dpr"] + 1e-6
    # 三个盒的边框同色，在由各盒声明间距分开的纵向区域中分别测量。
    cuts = [region[1], *((a[3] + a[5] + b[3]) / 2 for a, b in zip(cases, cases[1:])),
            region[1] + region[3]]
    results = []
    for (label, color, x, y, w, h), top, bottom in zip(cases, cuts, cuts[1:]):
        band = (region[0], top, region[2], bottom - top)
        results.extend([
            measured_edges(label + "定位外框边缘", "实绘", [x, y, x + w, y + h],
                           color_bounds(image, config, band, (38, 56, 74)), tolerance),
            measured_edges(label + "定位边框内的背景边缘", "实绘",
                           [x + stroke, y + stroke, x + w - stroke, y + h - stroke],
                           color_bounds(image, config, band, color), tolerance),
        ])
    return results


def box_model_checks(number, image, lines, config):
    top, right, bottom, left = config["insets"]
    region = (-left, -top, config["contentWidth"] + left + right, config["contentHeight"] + top + bottom)
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    if number == "21":
        return box_sizing_checks(image, lines, config, region, scale)
    if number == "23":
        return percentage_box_checks(image, lines, config, region, scale)
    return absolute_box_checks(image, config, region, scale)


def dashed_edges(image, config, y, line_height, width):
    brown = (153, 102, 51)
    dash_width = 2
    step = 1 / config["dpr"]
    result = []
    for label, center in (("块首", y - dash_width / 2), ("块尾", y + line_height + dash_width / 2)):
        pixels = color_counts(image, config, (width / 4, center, width / 2, step))
        total = sum(pixels.values())
        result.append(check("固定宽盒" + label + "虚线", "实绘", "横向中段同时存在棕色线段和间隙",
                            {"棕色": pixels[brown], "全部": total}, 0 < pixels[brown] < total))
    return result


def minimum_block_edges(image, config, y, viewport, tolerance):
    # 自然行高小于 60px。块高从块首边框的内缘计至块尾边框的内缘。
    min_height = 60
    top = y - 2 - tolerance
    region = (0, top, viewport, config["contentHeight"] - top)
    borders = (("块首蓝色边框", (51, 102, 153), [y - 2, y]),
               ("块尾棕色边框", (153, 102, 51), [y + min_height, y + min_height + 4]))
    results = []
    for label, color, edges in borders:
        bounds = color_bounds(image, config, region, color)
        results.append(measured_edges(label, "实绘", edges, bounds[1::2] if bounds else None, tolerance))
    return results


def logical_box_checks(image, config, lines):
    labels = ("注释边框与固定行宽", "标题左右双色边框", "上下边框与最小高度")
    selected = [find_line(lines, label) for label in labels]
    if any(line is None for line in selected):
        return [check("定位三个逻辑盒", "布局", labels, [line["displayText"] if line else None for line in selected],
                      False)]
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    viewport = config["contentWidth"]
    padding = 8 * scale
    # 内容盒宽 + 两侧内边距。左右边框另外占空间。
    widths = (210 + 2 * padding, min(240 + 2 * padding, viewport - 3 - 7), 0.80 * viewport + 2 * padding)
    left_borders = (6, 3, 0)
    right_borders = (1, 7, 0)
    background, blue, brown = (238, 243, 255), (51, 102, 153), (153, 102, 51)
    tolerance = 1 / config["dpr"] + 1e-6
    results = []
    for index, (label, line, width, left, right) in enumerate(zip(labels, selected, widths, left_borders, right_borders)):
        _, y, _, height = line["rect"]
        center = (0, y + height / 2, viewport, tolerance)
        bounds = color_bounds(image, config, center, background)
        results.extend([
            measured_edges(label + "背景横向边缘", "实绘", [left, left + width],
                           bounds[::2] if bounds else None, tolerance),
            x_coordinate(lines, label, left + padding),
        ])
        if index < 2:
            for side, color, expected in (("行首", blue, [0, left]),
                                          ("行尾", (170, 170, 170) if index == 0 else brown,
                                           [left + width, left + width + right])):
                edges = color_bounds(image, config, center, color)
                results.append(measured_edges(label + side + "边框", "实绘", expected,
                                              edges[::2] if edges else None, tolerance))
    _, y, _, height = selected[0]["rect"]
    results.extend(dashed_edges(image, config, y, height, widths[0]))
    results.extend(minimum_block_edges(image, config, selected[2]["rect"][1], viewport, tolerance))
    return results


def relative_font_checks(lines, config):
    base = config["baseFontSize"]
    scale = config["overrides"]["fontSize"] / base
    sizes = (("1.4em", 17 * 1.4), ("120%", 17 * 1.2), ("1.2rem", base * 1.2))
    results = []
    for prefix, size in sizes:
        line = find_line(lines, prefix)
        actual = [line["style"].get(key) for key in ("fontSize", "usedFontSize")] if line else None
        results.append(measured_edges(prefix + " 相对字号的计算值及布局用值", "布局与级联",
                                      [size * scale] * 2, actual if actual and None not in actual else None, 0.25))
    return results


def flex_distribution_checks(paint_results, config):
    if len(paint_results) != 3:
        return []
    grow, shrink, paired = (item["observed"] for item in paint_results)
    if len(paired) != 2:
        return []
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    width, gap, stroke = 300, 10 * scale, 1
    available = width - 2 * gap
    cases = (
        ("正剩余空间按 1:2 分配", (40, 40, 60), (1, 2, 0)),
        ("负剩余空间按缩减因子与基准宽分配", (180, 180, 180), (2 * 180, 180, 180)),
        ("零基准三等分", (0, 0, 0), (1, 1, 1)),
        ("百分比基准按容器宽解析后分配", (0.20 * width, 0.40 * width, 0.20 * width), (0, 1, 2)),
    )
    # 两侧抗锯齿各容许一个物理像素，另计实测保留两位小数的取整。
    tolerance = 2 / config["dpr"] + 0.005
    results = []
    for (name, bases, weights), observed in zip(cases, (grow, shrink, *paired)):
        free = available - sum(bases)
        inner = [base + free * weight / sum(weights) - 2 * stroke for base, weight in zip(bases, weights)]
        results.append(measured_edges(name, "实绘", inner, observed, tolerance))
    return results


def vertical_groups(pages):
    groups = []
    for page in pages:
        columns = (line for line in page["lines"] if line["writingMode"] == "verticalRl")
        for _, group in groupby(columns, key=lambda line: round(line["rect"][1], 2)):
            groups.append([line["rect"][0] for line in group])
    return groups


def width_combination(values, chapter, lines, config):
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    font = (19 if values["字号来源"] == "inherit" else 24) * scale
    parent = float(values["父宽"][:-2])
    padding = float(values["内边距"].removesuffix("px")) * scale
    declared_width = {
        "72px": 72, "50%": parent / 2, "9em": 9 * font, "9rem": 9 * 17 * scale,
        "calc(100% - 2em)": parent - 2 * font,
    }[values["宽度"]]
    outer = declared_width + (2 * padding if values["盒模型"] == "content-box" else 0)
    margin = max(0, (parent - outer) / 2) if values["左右外边距"] == "auto" else 4 * scale
    prefix, marker, _ = chapter["sourceText"].partition("固定含")
    offset = len(prefix.encode("utf-16-le")) // 2
    target = next((line for line in lines if any(a <= offset < b for a, b in line["sourceRanges"])), None) if marker else None
    actual_font = target["style"].get("fontSize") if target else None
    actual_x = target["rect"][0] if target else None
    return [
        check("目标字号来源", "级联", font, actual_font,
              actual_font is not None and math.isclose(font, actual_font, abs_tol=0.25)),
        check("盒模型、父宽和左右外边距的起点", "布局", margin + padding, actual_x,
              actual_x is not None and math.isclose(margin + padding, actual_x, abs_tol=0.25)),
    ]


def paint_combination(values, pages, config, directory):
    color = 0xFFF6DC7D
    has_color = ["行内背景基线" in "".join(line["displayText"] for line in page["lines"]) for page in pages]
    painted = [any(run["style"].get("backgroundArgb") == color for line in page["lines"] for run in line["runs"])
               for page in pages]
    expects = values["行内底色"]
    page = pages[0]
    line = next((item for item in page["lines"] if "行内背景" in item["displayText"]), None)
    pixels = 0
    if line:
        decoded = png_decode((directory / page["png"]).read_bytes())
        pixels = color_counts(decoded, config, line["rect"])[(246, 220, 125)]
    return [
        check("跨页行内底色样式区间", "级联", expects, painted,
              any(has_color) and all(actual == expects for actual, marker in zip(painted, has_color) if marker)),
        check("首页目标行底色像素", "实绘", "应有底色像素" if expects else "底色像素为 0", pixels,
              line is not None and (pixels > 0 if expects else pixels == 0)),
        check("行内变换最终几何及命中", "命中", "采集命中并与归属片段配对", {"作者声明": values["变换"]}, None),
    ]


def runtime_samples(path):
    if path is None:
        return {}
    runtime = read_json(path)
    if runtime["schemaVersion"] != 1:
        raise ValueError("运行时规则证据的版本必须为 1")
    samples = {}
    for session in runtime["sessions"]:
        if not session["case"] or not session["preset"]:
            continue
        key = session["case"], session["preset"], session["chapter"]
        if key in samples:
            raise ValueError(f"运行时规则证据中样例重复：{key}")
        samples[key] = {**session, "evidenceFile": str(path.resolve()),
                        "composeSourceSha256": runtime["composeSourceSha256"]}
    return samples


def runtime_rule_checks(case, preset, chapter, config, session):
    specs = RUNTIME_RULES.get(case["id"], {})
    comparable = bool(session and session["status"] == "已采集"
                      and session["bookSha256"] == case["epubSha256"]
                      and (session["case"], session["preset"], session["chapter"]) == (
                          case["name"], preset, chapter["index"])
                      and (session["view"]["width"], session["view"]["height"]) == (
                          config["contentWidth"], config["contentHeight"])
                      and any(event["path"] == chapter["path"] for event in session["events"].get("chapter", []))
                      and any(event["path"] == CSS and event["state"] == "loaded"
                              and event["textSha256"] == case["entries"][CSS]
                              for event in session["events"].get("sheet", [])))
    results = []
    for selector, declarations in specs.items():
        records = [rule for rule in session["events"].get("rule", []) if rule["selector"] == selector
                   and rule["path"] == CSS] if comparable else []
        expected = {"元素数": 1, "解析声明": sorted(declarations)}
        passed = (len(records) == 1 and records[0]["state"] == "parsed" and records[0]["elements"] == 1
                  and declarations <= set(records[0]["properties"])) if comparable else None
        result = check(selector + " 作者规则命中", "选择器命中", expected, records if comparable else None, passed)
        if session:
            result["evidence"] = {"path": session["evidenceFile"], "composeSourceSha256": session["composeSourceSha256"]}
        results.append(result)
    return results


def features_at(diagnostic, offset):
    effective = diagnostic.get("fontFeatureSettings")
    for span in diagnostic.get("featureSpans", []):
        start, end = span["layoutRange"]
        if start <= offset < end:
            effective = span["fontFeatureSettings"]
    features = {}
    for token in (effective or "").split(","):
        if feature := FEATURE.fullmatch(token.strip()):
            tag, setting = feature.groups()
            features[tag] = int(setting) if setting and setting.isdecimal() else int(setting != "off")
    return features


def word_spacing_sample(records, word):
    # 冻结 #89/#95 为横排 BMP 字符，使用实际布局串的 UTF-16 范围，不比较整行两端对齐后的宽度。
    for _, _, line in reversed(records):
        text = line["displayText"]
        for item in line["typographyDiagnostics"].get("wordCenters", []):
            start, end = item["layoutRange"]
            if text[start:end] == word:
                style = line["style"]
                key = tuple(style[k] for k in ("fontFamily", "usedFontSize", "fontWeight", "fontStyle", "letterSpacing"))
                return key, item["lastX"] - item["firstX"]
    return None


def kerning_geometry(number, paragraphs):
    pairs = ((0, 1, "Ya"), (0, 1, "LT"), (2, 3, "AVATAR")) if number == "89" else (
        (0, 1, "To"), (2, 1, "To"), (0, 1, "AVATAR"), (2, 1, "AVATAR"))
    checks = []
    for on, off, word in pairs:
        samples = [word_spacing_sample(paragraphs[index][1], word) for index in (on, off)]
        valid = None
        if all(samples):
            (first, active), (second, disabled) = samples
            valid = (first == second and first[0] == "builtin_song" and first[1] > 0
                     and 0 < active < disabled - .1)
        checks.append(check(f"{word} 第 {on + 1}、{off + 1} 段字偶距", "布局",
                            "同字体字号下，开启字偶距的首尾字形中心距离更小", samples, valid))
    return checks


def kerning_checks(number, paragraphs):
    expected = ([(".normal", {}), (".none", {"kern": 0})] * 2 if number == "89" else [
        (".normal", {}), (".kern-off", {"kern": 0}), (".kern-on", {"kern": 1}),
        (".multi", {"liga": 1, "clig": 0, "kern": 0, "ss01": 1}), (".palt", {"palt": 1})])
    labels = [label for label, _, _ in paragraphs]
    if labels != [label for label, _ in expected]:
        return [check("字偶距段落对应关系", "原文", expected, labels, False)]
    results = []
    for (label, records, coverage), (_, settings) in zip(paragraphs, expected):
        results.append(coverage)
        observed = []
        wanted = {"kern": None, **settings}
        for _, _, line in records:
            diag = line.get("typographyDiagnostics")
            if not diag or "fontFeatureSettings" not in diag:
                return results + [check("字体特性采集", "布局", "全部段落和续行", None, None)]
            for i, char in enumerate(line["displayText"]):
                if not char.isalpha():
                    continue
                features = features_at(diag, i)
                # 对齐间隙可临时关闭连字，只核对作者指定的特性与 kern 的默认状态。
                values = {key: features.get(key) for key in wanted}
                if values not in observed:
                    observed.append(values)
        results.append(check(label + " 排版输入与跨度覆盖", "布局", wanted, observed, observed == [wanted]))
    return results + kerning_geometry(number, paragraphs)


def caps_checks(lines):
    # 原书均为 BMP 字符。检查声明作用的实际字母，含行内 normal 覆盖及两种字号。
    small, all_caps = {"smcp"}, {"smcp", "c2sc"}
    specs = (("Small-caps Abc", "Abc DEF", small), ("All-small-caps", "Abc DEF", all_caps),
             ("Small-caps normal", "Small-caps", small), ("Small-caps normal", "normal 覆盖 Abc", set()),
             ("行内字号", "Abc", small), ("行内字号", "Def", all_caps))
    results = []
    for prefix, target, expected in specs:
        line, = [item for item in lines if item["displayText"].startswith(prefix)]
        start = line["displayText"].index(target)
        diagnostic = line.get("typographyDiagnostics") or {}
        actual = [sorted(tag for tag in all_caps if features_at(diagnostic, start + i).get(tag))
                  for i, char in enumerate(target) if char.isascii() and char.isalpha()]
        passed = all(tags == sorted(expected) for tags in actual) if diagnostic else None
        results.append(check(prefix + " 中 " + target + " 的小型大写特性", "布局", sorted(expected), actual, passed))
    return results


def typography_checks(lines):
    results = []
    specs = (("Small Caps", "Abc", {"smcp": 1}), ("Ligatures off", "fi fl ffi", {"liga": 0, "clig": 0}))
    for prefix, text, expected in specs:
        line = next((line for line in lines if line["displayText"].startswith(prefix)), {})
        diagnostics = line.get("typographyDiagnostics")
        start = line.get("displayText", "").find(text)
        features = []
        if diagnostics is not None and start >= 0:
            offset = len(line["displayText"][:start].encode("utf-16-le")) // 2
            features = [features_at(diagnostics, offset + index) for index, character in enumerate(text)
                        if character.isascii() and character.isalpha()]
        passed = all(expected.items() <= values.items() for values in features) if features else None
        results.append(check(prefix + " 排版输入的 OpenType 特性", "布局", expected, features, passed))
    narrow = next((line for line in lines if line["displayText"].startswith("Condensed")), {})
    width = (narrow.get("typographyDiagnostics") or {}).get("fontStretch")
    results.append(check("Condensed 计算字宽百分比", "级联", 75, width, width == 75 if width is not None else None))
    return results


def bleed_checks(image, config, lines):
    labels = ("duokan-bleed: left", "-duokan-bleed: right", "普通段落对照")
    starts = [next((index for index, line in enumerate(lines) if line["displayText"].startswith(label)), None)
              for label in labels]
    if any(index is None for index in starts) or starts != sorted(set(starts)):
        return [check("定位三个纯文字段落", "布局", labels, starts, False)]
    width = config["contentWidth"]
    _, right, _, left = config["insets"]
    paper = tuple(config["paperArgb"] >> bit & 255 for bit in (16, 8, 0))
    results = []
    for label, start, end in zip(labels, starts, [*starts[1:], len(lines)]):
        batch = [line["rect"] for line in lines[start:end]]
        edges = min(rect[0] for rect in batch), max(rect[0] + rect[2] for rect in batch)
        results.append(check(label + " 的文字行框", "布局", "文字行框保留在正文区", edges,
                             edges[0] >= -0.5 and edges[1] <= width + 0.5))
        top = min(rect[1] for rect in batch)
        height = max(rect[1] + rect[3] for rect in batch) - top
        interior = color_counts(image, config, (0, top, width, height))
        margins = [color_counts(image, config, (x, top, size, height)) for x, size in ((-left, left), (width, right))]
        ink = [sum(sample.values()) - sample[paper] for sample in (*margins, interior)]
        passed = ink[0] == ink[1] == 0 and ink[2] > 0 if all(margins) else None
        results.append(check(label + " 的纸面像素", "实绘", "两侧留白与纸色一致，正文确有墨迹",
                             {"左侧非纸色": ink[0], "右侧非纸色": ink[1], "正文非纸色": ink[2]}, passed))
    return results


def fixed_root_background_pixels(epub, image, config):
    with ZipFile(epub) as archive:
        encoded, = re.findall(rb'background-image:\s*url\("data:image/png;base64,([A-Za-z0-9+/=]+)"\)', archive.read(CSS))
    w, h, channels, rows = png_decode(base64.b64decode(encoded, validate=True))
    if (w, h, channels) != (1, 1, 3):
        raise ValueError("固定根背景应为单像素 RGB 位图")
    source = tuple(rows[0][:3])
    width, height = config["contentWidth"], config["contentHeight"]
    points = [(4, height // 2), (width // 2, height // 2),
              (width - 4, height // 2), (width - 4, height - 4)]
    actual = [pixel(image, config, x, y) for x, y in points]
    passed = all(sample == source for sample in actual)
    return check("固定根背景远端视口采样色", "实绘", {"采样点": points, "1×1 源图 RGB": source}, actual,
                 passed)


def case_checks(case, chapter, config, directory, preset, epub):
    pages = chapter["pages"]
    lines = [line for page in pages for line in page["lines"]]
    number = case["id"]
    results = checks_for_case(number, pages, config) + geometry_checks(number, pages, config)
    if number in CJK_SPACING_CASES and len(pages) == 1:
        results = [item for item in results if item["name"] != "专属行为证据"]
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        results.extend(authored_cjk_spacing_checks(number, png, config, chapter))
    if number in EMPHASIS_CASES and len(pages) == 1:
        results = [item for item in results if item["name"] != "专属行为证据"]
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        results.extend(authored_emphasis_checks(number, png, config, pages[0]))
    if number in BACKGROUND_CASES and len(pages) == 1:
        results = [item for item in results if item["name"] != "专属行为证据"]
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        results.extend(authored_background_checks(number, png, config))
    if number in BORDER_CASES and len(pages) == 1:
        results = [item for item in results if item["name"] != "专属行为证据"]
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        results.extend(authored_border_checks(number, png, config, lines))
    if number in ROUNDING_CASES and len(pages) == 1:
        results = [item for item in results if item["name"] != "专属行为证据"]
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        results.extend(rounded_box_checks(number, png, config, lines))
    if number in {"21", "23", "76"} and len(pages) == 1:
        results = [item for item in results if item["name"] != "专属行为证据"]
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        results.extend(box_model_checks(number, png, lines, config))
    if number == "117" and len(pages) == 1:
        results = [item for item in results if item["name"] != "专属行为证据"]
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        results.extend(logical_box_checks(png, config, lines))
    if number == "36" and len(pages) == 1:
        results = [item for item in results if item["name"] != "专属行为证据"]
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        results.extend(transform_checks(png, config, lines))
    if number == "39":
        results.extend(relative_font_checks(lines, config))
    if number == "15":
        results.extend(typography_checks(lines))
    if number == "81":
        results.extend(caps_checks(lines))
    if number == "60":
        results = [item for item in results if item["name"] != "专属行为证据"]
        results.append(check("装饰实际出血范围", "实绘", "需带背景、边框或图片的独立出血对照",
                             "本样例仅含纯文字", None))
        if len(pages) == 1:
            results.extend(bleed_checks(png_decode((directory / pages[0]["png"]).read_bytes()), config, lines))
    paint_results = image_checks(number, pages, config, directory, png_decode)
    if number == "94" and len(pages) == 1:
        distribution = flex_distribution_checks(paint_results, config)
        if len(distribution) == 4:
            results = [item for item in results if item["name"] != "专属行为证据"]
            results.extend(distribution)
    results.extend(paint_results)
    if number in PAINT_SWATCHES:
        results.extend(paint_swatches(number, pages, directory, png_decode))
    if number == "68":
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        overlap = color_counts(png, config, (100, 80, 4, 4))
        blue_only = color_counts(png, config, (180, 130, 4, 4))
        results.extend([
            check("交叠区前景为更高 z-index 的红盒", "实绘", "重叠区域只含红盒",
                  overlap[(255, 0, 0)], bool(overlap) and overlap[(255, 0, 0)] == sum(overlap.values())),
            check("非重叠区低层蓝盒仍可见", "实绘", "独立蓝盒区域只有蓝色",
                  blue_only[(0, 0, 255)], bool(blue_only) and blue_only[(0, 0, 255)] == sum(blue_only.values())),
        ])
    if number == "61":
        results.extend(logical_sides(lines))
    elif number in {"82", "101"} and preset == "snapshot":
        png = png_decode((directory / pages[0]["png"]).read_bytes())
        verify = border_pixels if number == "82" else emphasis_pixels
        results.extend(verify(png, config, lines))
        if number == "82":
            results.append(fixed_root_background_pixels(epub, png, config))
    elif number == "115":
        results.extend(media_checks(lines, config["contentWidth"]))
    elif number == "118":
        results.extend(relative_width(lines, config))
    if case.get("multipage"):
        results.append(check("跨页样例产生多页", "分页", "至少 2 页", len(pages), len(pages) >= 2))
    if case.get("expect") and case["expect"].get("pages") is not None:
        expected = case["expect"]
        results.append(check("明确预期的页数", "分页",
                             {"页数": expected["pages"], "容差": expected.get("pagesTolerance", 0)}, len(pages),
                             abs(len(pages) - expected["pages"]) <= expected.get("pagesTolerance", 0)))
    if number in {"64", "66", "67", "84"}:
        columns = vertical_groups(pages)
        results.append(check("竖排块内沿右到左推进", "布局", "存在多列组且各组内列位置递减",
                             [len(items) for items in columns],
                             any(len(items) > 1 for items in columns) and
                             all(all(a > b for a, b in zip(items, items[1:])) for items in columns)))
    if number in {"40", "93"}:
        generated = [item["text"] for line in lines for item in line["generated"]]
        results.append(check("省略行生成省略符", "布局", "生成文本包含省略号", generated, "…" in generated))
    if number == "84":
        combined = [glyph["text"] for line in lines for glyph in line.get("glyphs", []) if glyph.get("combined")]
        results.append(check("直排部分数字合并", "布局", ["2024", "12", "3456"], combined,
                             combined == ["2024", "12", "3456"]))
    if values := case.get("combination"):
        if "跨页" in values:
            results.extend(paint_combination(values, pages, config, directory))
            if not values["跨页"]:
                results.append(check("短句组合保留单页", "分页", 1, len(pages), len(pages) == 1))
        else:
            results.extend(width_combination(values, chapter, lines, config))
    return results


def column_geometry_checks(name, block, width, count, gap):
    column_width = (width - (count - 1) * gap) / count
    starts = [i * (column_width + gap) for i in range(count)]
    rows = [[] for _ in starts]
    order = []
    fits = True
    for line in block:
        x, y, w, h = line["rect"]
        column = min(range(count), key=lambda index: abs(x - starts[index]))
        fits = fits and abs(x - starts[column]) <= 0.5 and 0 < w <= column_width + 0.5 and h > 0
        rows[column].append((y, y + h))
        order.append(column)
    counts = [len(column) for column in rows]
    tops = [column[0][0] for column in rows if column]
    balanced = (all(counts) and max(counts) - min(counts) <= 1 and max(tops) - min(tops) <= 0.5
                and order == sorted(order) and all(
                    after[0] >= before[1] - 0.5 for column in rows for before, after in zip(column, column[1:])))
    return [check(f".{name} 列起点、行框与栏间隙", "布局",
                         {"列起点": starts, "列宽": column_width, "间隙": gap},
                         {"行起点": sorted({line["rect"][0] for line in block}), "各列行数": counts},
                         fits and all(counts)),
            check(f".{name} 列内向下、列间向右均衡填充", "布局",
                         "各栏顶齐，行不重叠，按列阅读，等行高段落的栏高相差至多一行",
                         {"各列行数": counts, "首行纵坐标": tops, "阅读顺序": order}, bool(balanced))]


def column_rule_checks(image, config, block, gap):
    name = ".rule 栏间居中的 1px solid #999 分隔线"
    if image is None or not block:
        return [check(name, "实绘", "需要同页 PNG 和 .rule 正文行框", None, None)]
    # 本样例无内边距与边框，两栏等宽，分隔线纵向覆盖最高栏的整段行框。
    center = config["contentWidth"] / 2
    top = min(line["rect"][1] for line in block)
    bottom = max(line["rect"][1] + line["rect"][3] for line in block)
    dpr = config["dpr"]
    inset_y, _, _, inset_x = config["insets"]
    left, right = ((inset_x + center + shift) * dpr for shift in (-0.5, 0.5))
    start, end = (inset_y + top) * dpr, (inset_y + bottom) * dpr
    # 检查栏间空白和上下作者外边距中的保护带，不把邻近文字当成分隔线。
    guard = 4 * config["overrides"]["fontSize"] / config["baseFontSize"]
    region = (center - gap / 4, top - guard, gap / 2, bottom - top + 2 * guard)
    x0, y0, x1, y1 = physical_rect(image, config, region)
    _, _, channels, rows = image
    paper = tuple((config["paperArgb"] >> shift) & 255 for shift in (16, 8, 0))
    ink = (153, 153, 153)
    counts = Counter()
    errors = Counter()
    for y in range(y0, y1):
        height = max(0, min(y + 1, end) - max(y, start))
        for x in range(x0, x1):
            area = height * max(0, min(x + 1, right) - max(x, left))
            rgb = tuple(rows[y][x * channels:x * channels + 3])
            if area >= 0.999:
                kind, valid = "实色", rgb == ink
            elif area <= 0.001:
                kind, valid = "纸色", rgb == paper
            else:
                # Skia 可对裁剪和边缘分别抗锯齿，过渡的强度不强制线性。
                kind = "边缘"
                valid = (min(rgb) == max(rgb) and ink[0] <= rgb[0] <= paper[0]
                         and (area < 0.05 or rgb != paper) and (area > 0.95 or rgb != ink))
            counts[kind] += 1
            if not valid:
                errors[kind] += 1
    expected = {"中心 CSS x": center, "宽度 CSS px": 1, "纵向 CSS 范围": [top, bottom], "实色": "#999999"}
    return [check(name, "实绘", expected, {"分类像素": dict(counts), "不符像素": dict(errors)},
                  counts["实色"] > 0 and counts["纸色"] > 0 and not errors)]


def column_flow_checks(chapter, config, document, image=None):
    # 冻结 #34 的三个直属 div：列数、最小列宽及间隙来自各自的作者声明。
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    width = config["contentWidth"]
    specs = (("c2", 2, 0, 16), ("c3", 3, 60, 8), ("rule", 2, 0, 14))
    body = document.find("{*}body")
    nodes = {node.get("class"): "".join(node.itertext()) for node in body}
    lines = [line for page in chapter["pages"] for line in page["lines"]]
    source = "".join(nodes[name] for name, *_ in specs)
    offset = 0
    ordered = True
    for line in lines:
        first = offset
        for start, end in line["sourceRanges"]:
            ordered = ordered and start == offset and end > start
            offset = end
        text = line["displayText"]
        ordered = ordered and offset - first == len(text.encode("utf-16-le")) // 2
    results = [check("分栏原文及逐行 UTF-16 顺序", "原文", "三个作者段落的字符与连续范围按阅读顺序出现一次",
                     {"作者字符数": len(source), "捕获末偏移": offset, "连续": ordered},
                     ordered and chapter["sourceText"] == source and "".join(line["displayText"] for line in lines) == source)]
    first = 0
    for name, maximum, minimum, gap in specs:
        end = first + len(nodes[name].encode("utf-16-le")) // 2
        block = [line for line in lines if line["sourceRanges"] and first <= line["sourceRanges"][0][0] < end]
        gap *= scale  # .rule 未声明间隙，normal 为该块的 1em，即 14px。
        count = min(maximum, max(1, math.floor((width + gap) / (minimum * scale + gap)))) if minimum else maximum
        results.extend(column_geometry_checks(name, block, width, count, gap))
        if name == "rule":
            results.extend(column_rule_checks(image, config, block, gap))
        first = end
    return results


def author_layout_checks(number, epub, layout, directory, fonts, controls=None):
    chapter = layout["chapters"][0]
    document = author_document(epub, chapter["path"])
    pages, config = chapter["pages"], layout["config"]
    if number in {"89", "95"}:
        return kerning_checks(number, list(author_paragraphs(document, pages)))
    if number == "34":
        image = png_decode((directory / pages[0]["png"]).read_bytes()) if len(pages) == 1 else None
        return column_flow_checks(chapter, config, document, image)
    if number in TABLE_CASES:
        comparison = control_pages(controls, number, epub, layout) if controls and number in {"32", "33"} else None
        return authored_table_layout_checks(number, pages, config, document, comparison)
    with ZipFile(epub) as archive:
        css = archive.read(CSS).decode("utf-8")
    assets = {}
    if number == "80" and fonts:
        font = fonts / "SourceHanSerifSC-Regular.otf"
        if font.is_file():
            assets["font"] = font.read_bytes()
            assets["pages"] = {p["png"]: png_decode((directory / p["png"]).read_bytes()) for p in pages}
    if controls and number == "39":
        assets["readerPages"] = control_pages(controls, number, epub, layout)
        assets["authorPages"] = control_pages(controls, number, epub, layout, "author")
    return authored_font_metric_checks(number, pages, config, (document, css), assets)


def bleed_control_checks(image, config, original, derived, plain_image):
    def geometry(page):
        return [(line["displayText"], line["rect"], line["sourceRanges"]) for line in page["lines"]]

    same = geometry(original) == geometry(derived)
    results = [check("相同背景下切换出血不改变文字与来源行框", "布局", True, same, same)]
    paper = tuple(config["paperArgb"] >> bit & 255 for bit in (16, 8, 0))
    _, right, _, left = config["insets"]
    for label, colors in (("duokan-bleed: left", ((0, 0, 255), paper)),
                          ("-duokan-bleed: right", (paper, (0, 128, 0))), ("普通段落对照", (paper, paper))):
        rect, = [line["rect"] for line in derived["lines"] if line["displayText"].startswith(label)]
        y = rect[1] + rect[3] / 2
        if colors != (paper, paper):
            fill = next(color for color in colors if color != paper)
            interior = (0, y, config["contentWidth"], 1)
            amounts = [color_counts(png, config, interior)[fill] for png in (image, plain_image)]
            results.append(check(label + " 的正文背景", "实绘", "启用和禁用出血的正文均有等量底色",
                                 amounts, amounts[0] == amounts[1] > 0))
        for side, x, size, color in (("左", -left, left, colors[0]), ("右", config["contentWidth"], right, colors[1])):
            counts = color_counts(image, config, (x, y, size, 1))
            total = size * config["dpr"] ** 2
            plain = color_counts(plain_image, config, (x, y, size, 1))
            results.append(check(label + " 的" + side + "侧至纸边", "实绘", {"RGB": color, "像素数": total},
                                 {"目标色": counts[color], "禁用出血时纸色": plain[paper]},
                                 total > 0 and counts[color] == plain[paper] == total))
    return results


def derived_comparison(number, root, epub, layout):
    page, = control_pages(root, number, epub, layout)
    if number == "56":
        return {"中西文自动间距及其与标点压缩的叠加", "行首尾标点压缩"}, control_56_checks(layout["config"], page)
    image = png_decode((root / "capture" / number / page["png"]).read_bytes())
    if number == "20":
        return {"专属行为证据"}, hyphen_control_checks(image, layout["config"], page)
    if number == "71":
        return {"严格断行比常规断行更严格的边界", "multiply 的实际颜色混合"}, control_71_checks(image, layout["config"], page)
    if number == "60":
        # 页首纯文字会回收行距，保持两组背景相同，仅切换出血以隔离行框差异。
        plain, = control_pages(root, "60-none", epub, layout)
        plain_image = png_decode((root / "capture" / "60-none" / plain["png"]).read_bytes())
        return {"装饰实际出血范围"}, bleed_control_checks(image, layout["config"], plain, page, plain_image)
    label = "后层纵向平铺相位" if number == "29" else "纯色位图的平铺相位和 cover 采样范围"
    return {label}, background_control_checks(number, image, layout["config"])


def independent_control_checks(report, case, preset, layout):
    matching_page(report, case, preset, layout)
    if case["id"] == "68":
        control, identity = report.get("zIndexControl"), z_index_identity
        title, layer = "独立叠放链接对照（原书为空色块）", "命中"
        expected = "正反层级点击前景链接，前景禁用指针事件时命中下层链接"
    elif case["id"] in {"15", "81"}:
        control, identity = report.get("fontVariantControl"), font_variant_identity
        title, layer = "独立 SFNS 字形和字宽对照（原书使用思源字体）", "实绘"
        expected = "小型大写保留大写字形、替换小写，全小型大写两者一致，行内重置还原，压缩字体行宽及墨迹缩窄"
    else:
        control, identity = report.get("fixedBackgroundControl"), fixed_background_identity
        title, layer = "独立渐变背景滚动对照（原书为纯色位图）", "实绘"
        expected = "滚动 40px 后，整纸及普通块在相同屏幕位置的 fixed 颜色一致，scroll 颜色改变"
    if control is not None:
        if control != {**identity(), "passed": True} or control["passed"] is not True:
            raise ValueError(f"{title}未通过或与当前测试源码不一致")
    return [check(title, layer, expected, control, True if control is not None else None)]


def inspect_case(suite, roots, case, preset, linked, fonts=None):
    result = {"case": case["name"], "batch": case["batch"], "preset": preset, "kotlinBehaviorTests": linked["regression"],
              "kotlinStatus": "关联源码，执行状态需核对对应 JUnit",
              "verificationScope": "各断言单独判定，未覆盖声明继续标记为未验证"}
    case_path = Path(preset) / case["name"] / "layout.json"
    root = next((root for root in roots if (root / case_path).is_file()), roots[0])
    result["layout"] = str(root / case_path)
    try:
        epub = epub_input(suite, case)
        layout, directory = load_sample(root, preset, epub, case)
        chapter = layout["chapters"][0]
        result["commonChecks"] = chapter_checks(epub, chapter, directory)
        result["independentChecks"] = case_checks(case, chapter, layout["config"], directory, preset, epub)
        if case["id"] in {"34", "89", "95"} or case["id"] in FONT_CASES or case["id"] in TABLE_CASES:
            controls = linked.get("controls") if preset == "snapshot" else None
            checks = author_layout_checks(case["id"], epub, layout, directory, fonts, controls)
            if controls and case["id"] in {"32", "33", "39"}:
                result["controls"] = str(controls)
            if checks:
                result["independentChecks"] = [item for item in result["independentChecks"]
                                               if item["name"] != "专属行为证据"] + checks
        if preset == "snapshot" and linked.get("controls") and case["id"] in {"20", "27", "29", "56", "60", "71"}:
            controls = linked["controls"]
            if (controls / "inputs" / (case["id"] + ".epub")).exists():
                missing, checks = derived_comparison(case["id"], controls, epub, layout)
                result["controls"] = str(controls)
                result["independentChecks"] = [item for item in result["independentChecks"]
                                               if item["name"] not in missing] + checks
        hit_checks = {"15": independent_control_checks, "36": transform_hit_checks, "68": independent_control_checks,
                      "81": independent_control_checks, "82": independent_control_checks, "96": clip_hit_checks}
        if linked.get("hits") and preset == "snapshot" and case["id"] in hit_checks:
            checker = hit_checks[case["id"]]
            missing = "变换逆向命中" if case["id"] == "36" else "专属行为证据"
            checks = checker(linked["hits"], case, preset, layout)
            result["hits"] = str(linked["hitsPath"])
            result["independentChecks"] = [item for item in result["independentChecks"]
                                           if item["name"] != missing] + checks
        result["independentChecks"].extend(runtime_rule_checks(case, preset, chapter, layout["config"], linked["runtime"]))
    except (OSError, ValueError, KeyError, TypeError, ElementTree.ParseError) as exc:
        result["problem"] = str(exc)
        result["status"] = "缺证据"
    else:
        if any(check["status"] == "失败" for key in ("commonChecks", "independentChecks") for check in result[key]):
            result["status"] = "待复核"
        elif any(item["status"] == "通过" for item in result["independentChecks"]):
            result["status"] = "指定行为部分验证" if any(item["status"] == "未验证" for item in
                                                     result["independentChecks"]) else "指定行为已验证"
        elif result["independentChecks"]:
            result["status"] = "专属行为缺证据"
        else:
            result["status"] = "仅核对通用项"
    return result


def make_report(results):
    scope = {"全选": Counter(result["status"] for result in results)}
    metrics = {}
    for result in results:
        label = f'批次 {result["batch"]}' if result["batch"] else "组合"
        scope.setdefault(label, Counter())[result["status"]] += 1
        for key in ("commonChecks", "independentChecks"):
            for item in result.get(key, []):
                metrics.setdefault(item["layer"], Counter())[item["status"]] += 1
    rows = []
    for result in results:
        failures = [check["name"] for key in ("commonChecks", "independentChecks")
                    for check in result.get(key, []) if check["status"] == "失败"]
        summary = result.get("problem") or "、".join(failures)
        cells = [result["case"], result["preset"], result["status"], summary]
        rows.append("<tr>" + "".join(f"<td>{html.escape(str(cell))}</td>" for cell in cells) + "</tr>")
    summary = "".join(f"<li>{html.escape(label)}　"
                      + "、".join(f"{html.escape(status)} {count}" for status, count in counts.items()) + "</li>"
                      for label, counts in scope.items())
    return scope, metrics, (
        '<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>样式逐例证据</title>'
        '<style>body{font:16px system-ui;margin:24px}table{border-collapse:collapse}'
        'td,th{border:1px solid #ccc;padding:8px;text-align:left}</style>'
        '<h1>样式逐例证据</h1><p><a href="evidence.json">查看断言、逐页图、关联 Kotlin 测试和批次汇总</a></p>'
        f'<ul>{summary}</ul><table><thead><tr><th>样例</th><th>预设</th><th>状态</th><th>需复核项</th>'
        '</tr></thead><tbody>'
        + "\n".join(rows) + "</tbody></table></html>\n"
    )


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", type=Path, required=True)
    parser.add_argument("--capture", type=Path, required=True, action="append")
    parser.add_argument("--fonts", type=Path, help="可选采集字体目录，用同摘要字体的 x-height 复核字号调整")
    parser.add_argument("--hits", type=Path, help="可选 css_hit_probe.py 的变换、叠放、固定背景与裁剪对照报告")
    parser.add_argument("--controls", type=Path, help="可选独立断行、间距、背景、出血、列宽和行高对照采集目录")
    parser.add_argument("--runtime", type=Path, help="可选 runtime.json，按原书摘要、章节及视口关联作者规则命中记录")
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--case", action="append", default=[])
    parser.add_argument("--preset", action="append")
    args = parser.parse_args()
    try:
        manifest = read_json(args.suite / "manifest.json")
        cases = choose_cases(manifest, args.case, None)
        runtime = runtime_samples(args.runtime)
        hits = read_json(args.hits) if args.hits else None
        hit_names = {item["name"] for item in hits["inputs"]} if hits else set()
        regression, files = kotlin_sources()
        out = output_directory(args.out)
        results = []
        for case, preset in planned(cases, args.preset):
            related = regression.get(case["id"], [])
            if combination := case.get("combination"):
                name = "ReaderPagePaintSpanOrderTest" if "跨页" in combination else "CssCalculationPaginationTest"
                related = [files[name]]
            linked = {"hits": hits if case["name"] in hit_names else None, "hitsPath": args.hits,
                      "controls": args.controls, "regression": related, "runtime": runtime.get((case["name"], preset, 0))}
            results.append(inspect_case(args.suite, args.capture, case, preset, linked, args.fonts))
        scope, metrics, report = make_report(results)
        with TemporaryDirectory(prefix=".css-evidence-", dir=out.parent) as temp:
            staged = Path(temp)
            dump(staged / "evidence.json", {"schemaVersion": 1, "summary": scope, "layerSummary": metrics, "results": results})
            (staged / "report.html").write_text(report, encoding="utf-8")
            staged.rename(out)
    except (OSError, ValueError, KeyError, TypeError) as exc:
        print(f"核对证据失败：{exc}", file=sys.stderr)
        return 2
    print(f"已核对 {len(results)} 个样例/预设：{out / 'report.html'}")
    return int(any(item["status"] in {"缺证据", "专属行为缺证据", "待复核"} for item in results))


if __name__ == "__main__":
    sys.exit(main())
