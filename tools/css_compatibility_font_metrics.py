"""用作者声明、阅读设置及实际字体文件核对样例 #39 和 #80 的字号证据。"""

import hashlib
from itertools import groupby
import math
import re
import struct

from css_compatibility_mechanisms import check
from css_compatibility_paint import physical_rect

CASES = {"39", "80"}
SIZE_TOLERANCE = .01
CSS_BLOCK = re.compile(r"([^{}]+)\{([^{}]+)\}")
SIZE = re.compile(r"(\d+(?:\.\d+)?|\.\d+)(rem|em|px|pt|%)")
FONT = "builtin_song"


def author_rules(css):
    """两例作者表只使用元素和类选择器，由实际表取声明。"""
    rules = {}
    for selectors, body in CSS_BLOCK.findall(re.sub(r"/\*.*?\*/", "", css, flags=re.S)):
        declarations = dict((key.strip(), value.strip()) for key, value in
                            (item.split(":", 1) for item in body.split(";") if ":" in item))
        for selector in selectors.split(","):
            rules.setdefault(selector.strip(), {}).update(declarations)
    return rules


def fontsize(value, scale, parent, root):
    match = SIZE.fullmatch(value)
    if match is None:
        raise ValueError(f"字号样例出现无法验证的单位：{value}")
    number, unit = match.groups()
    factors = {"px": scale, "pt": 96 / 72 * scale, "em": parent, "%": parent / 100, "rem": root}
    return float(number) * factors[unit]


def author_paragraphs(document, pages, start=0):
    """按作者节点的 UTF-16 区间找到首行和全部续行，跨页时保留每行的页身份。"""
    records = [(page, index, line) for page in pages for index, line in enumerate(page["lines"])]
    for node in document.iter():
        if node.tag.rsplit("}", 1)[-1] != "p":
            continue
        text = "".join(node.itertext())
        end = start + len(text.encode("utf-16-le")) // 2
        lines = [(page, index, line) for page, index, line in records
                 if any(left < end and right > start for left, right in line["sourceRanges"])]
        ranges = [interval for _, _, line in lines for interval in line["sourceRanges"]]
        visible = "".join(line["displayText"] for _, _, line in lines)
        continuous = (bool(ranges) and ranges[0][0] == start and ranges[-1][1] == end
                      and all(left < right for left, right in ranges)
                      and all(before[1] == after[0] for before, after in zip(ranges, ranges[1:])))
        label = "." + node.attrib["class"] if node.attrib.get("class") else "p"
        coverage = check(label + " 作者段落与所有续行", "原文", {"范围": [start, end], "文字": text},
                         {"范围": ranges, "文字": visible}, continuous and visible == text)
        yield label, lines, coverage
        start = end


def close_size(actual, expected):
    return actual is None if expected is None else (
        isinstance(actual, (int, float)) and math.isclose(actual, expected, rel_tol=0, abs_tol=SIZE_TOLERANCE))


def metric_check(label, records, key, expected):
    styles = [(line["style"], [run["style"] for run in line["runs"]]) for _, _, line in records]
    observed = [{"行": style.get(key), "字形来源": [run.get(key) for run in runs]} for style, runs in styles]
    passed = bool(styles) and all(runs and all(
        key in item and close_size(item[key], expected) for item in [style, *runs]) for style, runs in styles)
    return check(f"{label} {key}", "布局与级联", expected, observed, passed)


def line_height_check(label, lines, config, expected):
    interior = [line["rect"][3] for page, index, line in lines
                if not config["trimTextEdges"] or 0 < index < len(page["lines"]) - 1]
    if not interior or expected is None:
        return check(label + " 未裁减行盒高度", "布局", expected, interior, None)
    return check(label + " 未裁减行盒高度", "布局", expected, interior,
                 all(close_size(height, expected) for height in interior))


def units_checks(paragraphs, rules, config, controlled_edges=False, guarded=False):
    override = config["overrides"]
    base = config["baseFontSize"]
    scale = (override.get("fontSize") or base) / base
    root = fontsize(rules.get("html", {}).get("font-size", f"{base}px"), scale, base * scale, base * scale)
    body = fontsize(rules["body"]["font-size"], scale, root, root)
    results = []
    for selector, lines, coverage in paragraphs:
        rule = rules[selector]
        size = fontsize(rule["font-size"], scale, body, root) if "font-size" in rule else body
        results.extend((coverage, metric_check(selector, lines, "fontSize", size),
                        metric_check(selector, lines, "usedFontSize", size)))
        height = rule.get("line-height")
        if (multiplier := override.get("lineHeight")) is not None:
            height = size * multiplier
        elif height is not None:
            height = None if height == "normal" else fontsize(height, scale, size, root)
        elif (multiplier := config.get("baseLineHeight")) is not None:
            height = size * multiplier
        else:
            continue
        results.append(metric_check(selector, lines, "lineHeight", height))
        if guarded and height is None:
            heights = [line["rect"][3] for _, _, line in lines]
            results.append(check(selector + " 自然行高", "布局", "无指定行高且行盒为正", heights,
                                 bool(heights) and all(value > 0 for value in heights)))
        elif not (controlled_edges and selector in (".px", ".lhpct")):
            results.append(line_height_check(selector, lines, config, height))
    if override.get("lineHeight") is not None and not controlled_edges and not guarded:
        results.append(check("normal、28px 与 150% 的作者行高", "布局与级联", "无阅读行高覆盖的对照",
                             "当前使用阅读行高", None))
    return results


def units_control_checks(document, rules, config, reader_pages, author_pages):
    """原书的八个正文段整体后移四个 UTF-16 单位，再按同一套作者规则逐行核对。"""
    results = []
    author_config = dict(config, overrides={}, baseLineHeight=1.6)
    for mode, pages, settings in (("阅读", reader_pages, config), ("作者", author_pages, author_config)):
        lines = [line for page in pages for line in page["lines"]]
        guards = [lines[0]["displayText"], lines[-1]["displayText"]] if lines else []
        results.append(check(mode + "首尾守卫", "原文", ["首部守卫", "尾部守卫"], guards,
                             guards == ["首部守卫", "尾部守卫"]))
        paragraphs = author_paragraphs(document, pages, start=len("首部守卫"))
        for item in units_checks(paragraphs, rules, settings, guarded=True):
            item["name"] = mode + "对照 " + item["name"]
            results.append(item)
    return results


def opentype_x_height(font):
    """从 SFNT 表目录读取 head.unitsPerEm 和 OS/2.sxHeight，并限定在表声明范围内。"""
    if len(font) < 12 or font[:4] not in (b"OTTO", b"\0\1\0\0", b"true"):
        return None
    count, = struct.unpack_from(">H", font, 4)
    if 12 + 16 * count > len(font):
        return None
    tables = {}
    for tag, _, offset, length in struct.iter_unpack(">4sIII", font[12:12 + 16 * count]):
        if tag in (b"head", b"OS/2") and offset + length <= len(font):
            tables[tag] = font[offset:offset + length]
    head, os2 = (tables.get(tag, b"") for tag in (b"head", b"OS/2"))
    if len(head) < 54 or len(os2) < 88 or struct.unpack_from(">H", os2)[0] < 2:
        return None
    units, = struct.unpack_from(">H", head, 18)
    xheight, = struct.unpack_from(">h", os2, 86)
    return (xheight, units) if 0 < xheight <= units else None


def raster_height(image, config, line, font_size):
    # 三段都以 xyz 结束，在正文右缘取末尾小写字。上行溢出的残边按主要连续墨迹带排除。
    x, y, width, height = line["rect"]
    sample_width = .55 * font_size
    height = min(height, line["baseline"] - y + 2 / config["dpr"])
    x0, y0, x1, y1 = physical_rect(image, config, (x + width - sample_width, y, sample_width, height))
    channels, rows = image[2:]
    # 作者墨色 #111 和白纸的半覆盖阈值。
    ink = [sum(max(rows[py][px * channels:px * channels + 3]) <= 136 for px in range(x0, x1))
           for py in range(y0, y1)]
    bands = [list(run) for dark, run in groupby(ink, key=bool) if dark]
    return len(max(bands, key=sum)) if bands else None


def adjustment_checks(paragraphs, rules, config, assets):
    base = config["baseFontSize"]
    scale = (config["overrides"].get("fontSize") or base) / base
    size = fontsize(rules["body"]["font-size"], scale, base * scale, base * scale)
    font = assets.get("font")
    expected_sha = next((item["sha256"] for item in config.get("fonts", [])
                         if (item["family"], item["weight"]) == (FONT, 400)), None)
    observed_sha = hashlib.sha256(font).hexdigest() if font is not None else None
    identity = observed_sha == expected_sha if observed_sha and expected_sha else None
    metrics = opentype_x_height(font) if identity else None
    results = [check("思源宋体常规体身份", "资源", expected_sha, observed_sha, identity),
               check("字体文件提供 x-height/em", "资源", "同一字体的 OS/2.sxHeight 和 head.unitsPerEm",
                     list(metrics) if metrics else None, bool(metrics) if identity else None)]
    for selector, lines, coverage in paragraphs:
        adjust = rules.get(selector, {}).get("font-size-adjust")
        used = size
        if adjust is not None:
            used = size * float(adjust) * metrics[1] / metrics[0] if metrics else None
        results.extend((coverage, metric_check(selector, lines, "fontSize", size)))
        if used is None:
            results.append(check(selector + " usedFontSize", "布局与级联", "用独立字体纵横比计算", None, None))
        else:
            results.append(metric_check(selector, lines, "usedFontSize", used))
        if not lines or metrics is None:
            continue
        page, _, line = lines[-1]
        image = assets.get("pages", {}).get(page["png"])
        expected = used * metrics[0] / metrics[1] * config["dpr"]
        observed = raster_height(image, config, line, used) if image and line["displayText"].endswith("xyz") else None
        # 栅格上、下沿各允许一设备像素。
        passed = abs(observed - expected) <= 2 if observed is not None else (False if image else None)
        results.append(check(selector + " xyz 尾字墨迹高度", "实绘", expected, observed, passed))
    return results


def authored_font_metric_checks(number, pages, config, author, assets=None):
    """author 为 (XHTML 根节点, 作者 CSS)。assets 可传字体字节及按 PNG 名索引的解码图。"""
    if number not in CASES:
        return []
    document, css = author
    paragraphs = list(author_paragraphs(document, pages))
    expected = {"39": [".px", ".em", ".pct", ".pt", ".rem", ".lhn", ".lhpx", ".lhpct"],
                "80": ["p", ".large-x", ".small-x"]}[number]
    actual = [selector for selector, _, _ in paragraphs]
    if actual != expected:
        return [check("找到作者字号对照段", "原文", expected, actual, False)]
    rules = author_rules(css)
    if number == "39":
        controls = (assets or {}).get("readerPages"), (assets or {}).get("authorPages")
        if all(controls):
            return units_checks(paragraphs, rules, config, controlled_edges=True) + \
                units_control_checks(document, rules, config, *controls)
        return units_checks(paragraphs, rules, config)
    return adjustment_checks(paragraphs, rules, config, assets or {})
