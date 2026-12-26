"""用作者盒位置及边框线型预测可确定的实绘像素。"""

from dataclasses import dataclass
from itertools import groupby
import math
from statistics import median

from css_compatibility_mechanisms import check
from css_compatibility_paint import color_bounds, color_counts, physical_rect

CASES = {"25", "48", "49", "63", "70", "74", "111"}
SIDES = ("上", "右", "下", "左")
BLUE, RED = (51, 102, 204), (204, 51, 102)
PAPER = (255, 255, 255)
TINTS = ("groove", "ridge", "inset", "outset")


@dataclass(frozen=True)
class Edge:
    style: str = "none"
    width: float = 0
    color: tuple = BLUE


@dataclass(frozen=True)
class BorderBox:
    label: str
    rect: tuple
    edges: tuple
    fill: tuple = PAPER


def single_edge_boxes(number, config, lines, scale):
    width = config["contentWidth"]
    margin = 8 * scale
    height = 15 * scale * config["overrides"]["lineHeight"]
    specs = ((0, Edge("solid", 5), 3), (1, Edge("dashed", 7, RED), 9)) if number == "48" else (
        (2, Edge("double", 6), 4), (3, Edge("solid", 8, RED), 10))
    # 每条正文行有独立字号与行高。两块的起点用前一块的正文行数和作者内外边距推导。
    start = next((i for i, line in enumerate(lines) if line["displayText"].startswith(
        "border-right" if number == "48" else "border-left")), 0)
    counts = (start, len(lines) - start)
    if not all(counts):
        return []
    result = []
    y = margin
    for (index, edge, padding), count, fill in zip(specs, counts, ((238, 243, 255), (255, 238, 243))):
        outer = count * height + (edge.width + padding * scale if index in (0, 2) else 0)
        edges = tuple(edge if side == index else Edge() for side in range(4))
        result.append(BorderBox("border-" + ("top", "right", "bottom", "left")[index], (0, y, width, outer),
                                edges, fill))
        y += outer + margin
    return result


def border_boxes(number, config, lines):
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    lh = config["overrides"]["lineHeight"]
    if number in ("48", "49"):
        return single_edge_boxes(number, config, lines, scale)
    if number == "70":
        margin, padding = 10 * scale, 10 * scale
        outer = 17 * scale * lh + 2 * (8 + padding)
        return [BorderBox(style, (margin, margin + i * (outer + margin), config["contentWidth"] - 2 * margin, outer),
                          (Edge(style, 8, (136, 136, 136)),) * 4) for i, style in enumerate(TINTS)]
    margin, padding = 5 * scale, 2 * scale
    # 16px 固定高小于自然行高，文字撑开盒高。
    inner = max(16 * scale, 14 * scale * lh) + 2 * padding
    boxes = []
    styles = ("solid", "dashed", "dotted", "double", *TINTS, "mixed", "hidden")
    for i, style in enumerate(styles):
        edges = tuple(Edge(other, 4) for other in ("solid", "dashed", "dotted", "double")) if style == "mixed" else (
            Edge(style, 0, (204, 0, 0)) if style == "hidden" else Edge(style, 4),) * 4
        width = edges[0].width
        y = margin + i * (inner + 8 + margin)
        boxes.append(BorderBox(style, (0, y, 160 + 2 * (padding + width), inner + 2 * width), edges))
    return boxes


def pixel(image, config, box, side, along, depth):
    x, y, w, h = box.rect
    pos = ((x + along, y + depth), (x + w - depth, y + along),
           (x + along, y + h - depth), (x + depth, y + along))[side]
    top, _, _, left = config["insets"]
    dpr = config["dpr"]
    _, _, channels, rows = image
    px, py = math.floor((pos[0] + left) * dpr), math.floor((pos[1] + top) * dpr)
    return tuple(rows[py][px * channels:px * channels + 3])


def side_span(box, side, dpr):
    length = box.rect[2 + side % 2]
    a, b = (3, 1) if side % 2 == 0 else (0, 2)
    return box.edges[a].width + 1 / dpr, length - box.edges[b].width - 1 / dpr


def color_bands(image, config, box, side):
    edge = box.edges[side]
    start, end = side_span(box, side, config["dpr"])
    # 刻意避开斜接角和短行文本，垂直截面仍须覆盖完整边宽。
    samples = [(start + end) / 2, start + (end - start) * 0.7]
    if edge.style == "double":
        depths = (edge.width / 6, edge.width / 2, edge.width * 5 / 6)
    elif edge.style in TINTS:
        depths = (edge.width / 4, edge.width * 3 / 4)
    else:
        guard = 1 / config["dpr"]
        depths = (guard, edge.width / 2, edge.width - guard)
    return [[pixel(image, config, box, side, along, d) for d in depths] for along in samples]


def shade_matches(rgb, base, dark):
    # 三维线型需保持作者色相；明暗的数值幅度由绘制器选择。
    scale = max(rgb) / max(base)
    return (0 < scale < 1 if dark else scale > 1) and all(abs(a - b * scale) <= 1 for a, b in zip(rgb, base))


def band_check(image, config, box, side):
    edge = box.edges[side]
    observed = color_bands(image, config, box, side)
    title = f"{box.label}{SIDES[side]}侧 {edge.style} 明暗/横截面"
    if edge.style in TINTS:
        top_left = side in (0, 3)
        outer_dark = top_left == (edge.style in ("groove", "inset"))
        inner_dark = outer_dark if edge.style in ("inset", "outset") else not outer_dark
        expected = [outer_dark, inner_dark]
        passed = all(all(rgb != box.fill and shade_matches(rgb, edge.color, dark)
                         for rgb, dark in zip(row, expected)) for row in observed)
        return check(title, "实绘", ["暗" if dark else "亮" for dark in expected], observed, passed)
    expected = [edge.color, box.fill, edge.color] if edge.style == "double" else [edge.color] * 3
    return check(title, "实绘", expected, observed, all(row == expected for row in observed))


def edge_limits(image, config, box, side, along):
    edge = box.edges[side]
    guard = 1 / config["dpr"]
    depths = (-guard, guard, edge.width - guard, edge.width + guard)
    border = [pixel(image, config, box, side, along, depth) for depth in depths]
    title = f"{box.label}{SIDES[side]}侧 {edge.width:g}px 边框内外边缘"
    if edge.style in TINTS:
        is_ink = [rgb != box.fill and any(shade_matches(rgb, edge.color, dark) for dark in (True, False))
                  for rgb in border]
    else:
        is_ink = [rgb == edge.color for rgb in border]
    return check(title, "实绘", [False, True, True, False], {"边框色": is_ink, "RGB": border},
                 is_ink == [False, True, True, False])


def pattern_check(image, config, box, side):
    edge = box.edges[side]
    dpr = config["dpr"]
    start, end = side_span(box, side, dpr)
    center = edge.width / 2
    axis = [(i + 0.5) / dpr for i in range(math.ceil(start * dpr), math.floor(end * dpr))]
    all_runs = [(ink, list(group)) for ink, group in groupby(axis, key=lambda a:
                pixel(image, config, box, side, a, center) == edge.color)]
    runs = all_runs[1:-1]
    ink = [run for state, run in runs if state]
    gaps = [len(run) / dpr for state, run in runs if not state]
    sizes = [len(run) / dpr for run in ink]
    title = f"{box.label}{SIDES[side]}侧 {edge.style} 线段和间隙"
    passing = bool(sizes) and sum(state for state, _ in all_runs) >= 2 and len(gaps) >= 2
    if edge.style == "dashed":
        expected = "至少两段及两个间隙，典型墨段长于边宽、间隙为背景"
        passing = passing and median(sizes) > edge.width + 1 / dpr
    else:
        expected = "至少两点及两个间隙，墨点直径约为边宽、间隙为背景"
        passing = passing and abs(median(sizes) - edge.width) <= 2 / dpr
    gap_colors = {pixel(image, config, box, side, run[len(run) // 2], center)
                  for state, run in runs if not state}
    results = [check(title, "实绘", expected, {"墨段": sizes, "间隙": gaps, "间隙色": sorted(gap_colors)},
                     passing and gap_colors == {box.fill})]
    if edge.style == "dashed" and ink:
        results.append(edge_limits(image, config, box, side, ink[0][len(ink[0]) // 2]))
        caps = [pixel(image, config, box, side, end, depth)
                for run in ink for end in (run[0], run[-1]) for depth in (1 / dpr, edge.width - 1 / dpr)]
        results.append(check(f"{box.label}{SIDES[side]}侧虚线方端", "实绘", "完整墨段的四个角保持作者边框色",
                             {"着色": caps.count(edge.color), "取样": len(caps)}, all(rgb == edge.color for rgb in caps)))
    if edge.style == "dotted" and ink:
        errors, sampled = round_dot_pixels(image, config, box, side, ink)
        results.append(check(f"{box.label}{SIDES[side]}侧圆点轮廓", "实绘", "方角区域为背景，内圆为边框色",
                             {"不符": errors, "取样": sampled}, sampled > 0 and errors == 0))
    return results


def round_dot_pixels(image, config, box, side, ink):
    edge = box.edges[side]
    radius = edge.width / 2
    dpr = config["dpr"]
    x, y, width, height = box.rect
    top, _, _, left = config["insets"]
    origin = (y + top, x + width + left, y + height + top, x + left)[side]
    direction = -1 if side in (1, 2) else 1
    errors = sampled = 0
    for run in ink:
        center = (run[0] + run[-1]) / 2
        for along in run:
            for i in range(math.floor(edge.width * dpr)):
                depth = (i + 0.5) / dpr
                row = math.floor((origin + direction * depth) * dpr)
                actual_depth = direction * ((row + 0.5) / dpr - origin)
                delta = math.hypot(along - center, actual_depth - radius) - radius
                if abs(delta) <= 1 / dpr:
                    continue
                expected = edge.color if delta < 0 else box.fill
                sampled += 1
                errors += pixel(image, config, box, side, along, depth) != expected
    return errors, sampled


def missing_edges_check(image, config, box):
    absent = [side for side, edge in enumerate(box.edges) if edge.width == 0]
    if not absent:
        return []
    color = (204, 0, 0) if box.label == "hidden" else BLUE if box.label in ("border-top", "border-bottom") else RED
    counts = {}
    for side in absent:
        start, end = side_span(box, side, config["dpr"])
        dpr = config["dpr"]
        counts[SIDES[side]] = sum(
            pixel(image, config, box, side, (i + 0.5) / dpr, (j + 0.5) / dpr) == color
            for i in range(math.ceil(start * dpr), math.floor(end * dpr)) for j in range(math.ceil(8 * dpr))
        )
    return [check(box.label + " 未声明或隐藏边无边框色", "实绘", "各缺边的边框色像素均为零",
                  counts, not any(counts.values()))]


def authored_border_checks(number, image, config, lines):
    if number == "63":
        return column_rule_checks(image, config, lines)
    if number == "111":
        return horizontal_rule_checks(image, config, lines)
    if number == "74":
        return outline_checks(image, config, lines)
    boxes = border_boxes(number, config, lines)
    if not boxes:
        return [check("定位单侧边框的两个正文盒", "布局", "两个作者盒均有正文行", None, False)]
    results = []
    for box in boxes:
        results.extend(missing_edges_check(image, config, box))
        for side, edge in enumerate(box.edges):
            if edge.style in ("dotted", "dashed"):
                results.extend(pattern_check(image, config, box, side))
            elif edge.width > 0:
                results.append(band_check(image, config, box, side))
                start, end = side_span(box, side, config["dpr"])
                results.append(edge_limits(image, config, box, side, (start + end) / 2))
    return results


def sampled_dot_ratio(image, config, center, width, color, vertical):
    # 亚像素圆无法从纯色方角判定，用积分覆盖和最宽截面的面积比。
    _, _, channels, rows = image
    dpr = config["dpr"]
    top, _, _, left = config["insets"]
    cx, cy = (center[0] + left) * dpr, (center[1] + top) * dpr
    diameter = width * dpr
    channel = color.index(min(color))
    coverage = [[(255 - rows[y][x * channels + channel]) / (255 - color[channel])
                 for x in range(math.floor(cx - diameter), math.ceil(cx + diameter))]
                for y in range(math.floor(cy - diameter), math.ceil(cy + diameter))]
    cross_sections = list(map(sum, coverage if vertical else zip(*coverage)))
    denominator = max(cross_sections, default=0) * diameter
    return sum(cross_sections) / denominator if denominator else None


def thin_dot_check(image, config, box, side):
    x, y, w, h = box.rect
    edge = box.edges[side]
    vertical = side % 2 == 1
    available = h if vertical else w
    centers = [edge.width * (2 * i + 0.5) for i in range(1, int(available / (2 * edge.width)) - 1)]
    ratios = [sampled_dot_ratio(image, config, (x + w / 2, y + along) if vertical else (x + along, y + h / 2),
                                edge.width, edge.color, vertical) for along in centers]
    gaps = [pixel(image, config, box, side, along + edge.width, edge.width / 2) for along in centers]
    # 理想圆面积比 π/4，方点为 1。以两者中点区分低分辨率圆点，单看峰值会漏掉实心方角。
    midpoint = (1 + math.pi / 4) / 2
    passed = len(ratios) >= 2 and all(ratio is not None and 0.5 < ratio < midpoint for ratio in ratios)
    return check(box.label + "低分辨率圆点和间隙", "实绘", "覆盖比分辨圆点与方点，且点间为纸色",
                 {"点数": len(ratios), "有效覆盖比": sorted(set(round(ratio, 4) for ratio in ratios if ratio is not None)),
                  "空隙数": gaps.count(PAPER)}, passed and all(color == PAPER for color in gaps))


def extra_column_rules(image, config, kind, spec, boxes):
    y, height = boxes[0].rect[1], boxes[0].rect[3]
    ends = [0]
    guard = 1 / config["dpr"]
    for box in boxes:
        x, _, width, _ = box.rect
        ends.extend((x - guard, x + width + guard))
    ends.append(config["contentWidth"])
    surplus = sum(color_counts(image, config, (a, y, b - a, height))[spec.color]
                  for a, b in zip(ends[::2], ends[1::2]))
    return check(kind + "预期分隔线数量以外无同色实绘", "实绘", 0, surplus, surplus == 0)


def column_rule_checks(image, config, lines):
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    font = 14 * scale
    height = font * config["overrides"]["lineHeight"]
    width = config["contentWidth"]
    margin = 8 * scale
    specs = (("两列 + 列间距", 2, 18 * scale, Edge("solid", 2, (204, 0, 0))),
             ("三列 + 1px 蓝", 3, font, Edge("dotted", 1)),
             ("两列 + 3px 绿色", 2, font, Edge("double", 3, (0, 153, 0))))
    starts = [next((i for i, line in enumerate(lines) if line["displayText"].startswith(label)), -1)
              for label, *_ in specs]
    if starts[0] != 0 or starts != sorted(set(starts)):
        return [check("定位三个分栏组", "布局", [spec[0] for spec in specs], starts, False)]
    y = margin
    results = []
    for (label, count, gap, edge), start, end in zip(specs, starts, (*starts[1:], len(lines))):
        column = (width - gap * (count - 1)) / count
        step = column + gap
        positions = sorted({line["rect"][0] for line in lines[start:end]})
        expected = [index * step for index in range(count)]
        passed = len(positions) == count and all(abs(a - b) <= 0.25 for a, b in zip(positions, expected))
        results.append(check(label + "栏位和栏距", "布局", expected, positions, passed))
        rows = max(sum(abs(line["rect"][0] - position) <= 0.25 for line in lines[start:end]) for position in expected)
        if rows == 0:
            continue
        rules = []
        for index in range(1, count):
            center = index * step - gap / 2
            box = BorderBox(f"{label}第 {index} 条分隔线", (center - edge.width / 2, y, edge.width, rows * height),
                            (Edge(), Edge(), Edge(), edge))
            rules.append(box)
            if edge.style == "dotted":
                results.append(thin_dot_check(image, config, box, 3))
            else:
                results.extend([band_check(image, config, box, 3), edge_limits(image, config, box, 3, rows * height / 2)])
        results.append(extra_column_rules(image, config, label, edge, rules))
        y += rows * height + margin
    return results


def horizontal_rule_checks(image, config, lines):
    specs = (("默认字号后文", 17 * 1.5, 17, 1, Edge("dashed", 1, (48, 69, 152))),
             ("大字号后文", 22 * 1.5, 22, 1, Edge("dashed", 1, (48, 69, 152))),
             ("绿色实线后文", 16, 20, 2, Edge("solid", 2, (0, 128, 0))),
             ("红色点线后文", 16, 20, 0, Edge("dotted", 2, (204, 0, 0))),
             ("无边框后文", 16, 20, 2, Edge()))
    indices = [next((i for i, line in enumerate(lines) if line["displayText"].startswith(label)), -1)
               for label, *_ in specs]
    if indices[0] <= 0 or indices != sorted(set(indices)):
        return [check("定位无文字分隔线", "布局", [spec[0] for spec in specs], indices, False)]
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    width = config["contentWidth"]
    result = []
    for (label, margin_y, margin_x, body_height, edge), index in zip(specs, indices):
        previous = lines[index - 1]["rect"]
        x, y = margin_x * scale, previous[1] + previous[3] + margin_y * scale
        side = 2 if edge.style == "solid" else 0
        w, h = width - 2 * x, body_height + edge.width
        edges = tuple(edge if index == side else Edge() for index in range(4))
        box = BorderBox(label, (x, y, w, h), edges)
        if edge.style == "dotted":
            result.append(thin_dot_check(image, config, box, side))
        elif edge.style == "dashed":
            result.extend(pattern_check(image, config, box, side))
        elif edge.style == "solid":
            result.extend([band_check(image, config, box, side), edge_limits(image, config, box, side, w / 2)])
        else:
            colors = color_counts(image, config, (x, y, w, h))
            ink = sum(colors.values()) - colors[PAPER]
            result.append(check(label + "分隔盒", "实绘", "分隔盒只含纸色", ink, bool(colors) and ink == 0))
    return result


def outline_checks(image, config, lines):
    split = next((i for i, line in enumerate(lines) if line["displayText"].startswith("outline 虚线")), 0)
    if not split:
        return [check("定位两段轮廓正文", "布局", "实线段与虚线段", None, False)]
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    font_height = 16 * scale * config["overrides"]["lineHeight"]
    padding_x, padding_y = 8 * scale, 6 * scale
    x, width = 24 * scale, 220 + 2 * (padding_x + 2)
    y = 0
    results = []
    specs = (("outline 实线", 28, 7, Edge("solid", 4, (192, 57, 43)), (139, 107, 61)),
             ("outline 虚线", 42, 3, Edge("dashed", 3, (20, 92, 58)), (55, 106, 159)))
    for (label, margin, offset, edge, border), group in zip(specs, (lines[:split], lines[split:])):
        y += margin * scale
        height = len(group) * font_height + 2 * (padding_y + 2)
        expected = [[x + padding_x + 2, y + padding_y + 2 + i * font_height] for i in range(len(group))]
        actual = [line["rect"][:2] for line in group]
        results.append(check(label + "不改变正文占位", "布局", expected, actual,
                             all(abs(a - b) <= 0.25 for pair, positions in zip(expected, actual)
                                 for a, b in zip(pair, positions))))
        box = BorderBox(label, (x, y, width, height), (Edge("solid", 2, border),) * 4)
        results.extend(outline_pixels(image, config, box, edge, offset))
        y += height
    return results


def outline_pixels(image, config, box, edge, offset):
    x, y, width, height = box.rect
    extra = offset + edge.width
    outer = (x - extra, y - extra, width + 2 * extra, height + 2 * extra)
    actual = color_bounds(image, config, (0, 0, config["contentWidth"], config["contentHeight"]), edge.color)
    expected = [outer[0], outer[1], outer[0] + outer[2], outer[1] + outer[3]]
    guard = 1 / config["dpr"]
    title = box.label
    results = [check(title + "外缘宽度及颜色", "实绘", expected, actual, actual is not None and
                     all(abs(a - b) <= guard + 1e-6 for a, b in zip(actual, expected)))]
    outline = BorderBox(title, outer, (edge,) * 4)
    for side, length in enumerate((width, height, width, height)):
        along = length / 2
        observed = [pixel(image, config, box, side, along, d) for d in
                    (-offset + guard, -offset / 2, -guard, guard)]
        colors = [PAPER] * 3 + [box.edges[side].color]
        results.append(check(title + SIDES[side] + "侧轮廓偏移留白及内边框", "实绘", colors, observed,
                             observed == colors))
        if edge.style == "solid":
            results.extend([band_check(image, config, outline, side),
                            edge_limits(image, config, outline, side, along + extra)])
        else:
            # 线型取样沿直边并留出两端圆角，四角另外核对径向像素。
            radius = 10 + extra
            flat = (outer[0] + radius, outer[1], outer[2] - 2 * radius, outer[3]) if side % 2 == 0 else (
                    outer[0], outer[1] + radius, outer[2], outer[3] - 2 * radius)
            results.extend(pattern_check(image, config, BorderBox(title, flat, (edge,) * 4), side))
    if edge.style == "dashed":
        results.extend(outline_arcs(image, config, outline, 10 + extra))
        fallback = color_counts(image, config, outer)[(31, 111, 74)]
        results.append(check(title + "长属性覆盖简写颜色", "实绘", 0, fallback, fallback == 0))
    return results


def outline_arcs(image, config, box, radius):
    x, y, w, h = box.rect
    _, _, channels, rows = image
    top, _, _, left = config["insets"]
    dpr = config["dpr"]
    edge = box.edges[0]
    results = []
    for index, (dx, dy) in enumerate(((0, 0), (w - radius, 0), (w - radius, h - radius), (0, h - radius))):
        x0, y0, x1, y1 = physical_rect(image, config, (x + dx, y + dy, radius, radius))
        cx = x + (radius if dx == 0 else w - radius)
        cy = y + (radius if dy == 0 else h - radius)
        ink = invalid = 0
        for py in range(y0, y1):
            for px in range(x0, x1):
                if tuple(rows[py][px * channels:px * channels + 3]) == edge.color:
                    distance = math.hypot((px + 0.5) / dpr - left - cx, (py + 0.5) / dpr - top - cy)
                    ink += 1
                    invalid += not radius - edge.width - 1 / dpr <= distance <= radius + 1 / dpr
        results.append(check(f"{box.label}第 {index + 1} 个圆角", "实绘", "作者覆盖色仅出现在圆角轮廓的圆环内",
                             {"轮廓像素": ink, "圆环外像素": invalid}, ink > 0 and invalid == 0))
    return results
