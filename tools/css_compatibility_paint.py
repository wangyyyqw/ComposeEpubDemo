"""基于作者资源颜色和几何关系核对实际 PNG。"""

from collections import Counter
from itertools import groupby
import math

from css_compatibility_geometry import find_line
from css_compatibility_mechanisms import check

PAINT_CASES = {"21", "27", "29", "37", "52", "54", "70", "73", "79", "83", "94", "105"}
SOURCE_BLUE = (51, 102, 204)


def physical_rect(image, config, rect):
    width, height, _, _ = image
    x, y, w, h = rect
    top, _, _, left = config["insets"]
    scale = config["dpr"]
    x0, x1 = (min(width, max(0, int((value + left) * scale))) for value in (x, x + w))
    y0, y1 = (min(height, max(0, int((value + top) * scale))) for value in (y, y + h))
    return x0, y0, x1, y1


def color_counts(image, config, rect):
    _, _, channels, rows = image
    x0, y0, x1, y1 = physical_rect(image, config, rect)
    return Counter(tuple(row[i:i + 3]) for row in rows[y0:y1] for i in range(x0 * channels, x1 * channels, channels))


def color_bounds(image, config, rect, color):
    _, _, channels, rows = image
    x0, y0, x1, y1 = physical_rect(image, config, rect)
    positions = []
    pixel = bytes(color)
    for y in range(y0, y1):
        row = rows[y]
        indexes = [x for x in range(x0, x1) if row[x * channels:x * channels + 3] == pixel]
        if indexes:
            positions.append((indexes[0], y, indexes[-1] + 1))
    if not positions:
        return None
    top, _, _, left = config["insets"]
    dpr = config["dpr"]
    return [min(p[0] for p in positions) / dpr - left, positions[0][1] / dpr - top,
            max(p[2] for p in positions) / dpr - left, (positions[-1][1] + 1) / dpr - top]


def painted_box_width(image, config, lines):
    colors = (("content-box", SOURCE_BLUE, 200 + 2 * 10 * config["overrides"]["fontSize"] / config["baseFontSize"] + 6),
              ("border-box", (204, 51, 102), 200))
    result = []
    for prefix, color, expected in colors:
        line = find_line(lines, prefix)
        limits = color_bounds(image, config, (0, line["rect"][1], config["contentWidth"], 8), color) if line else None
        actual = limits[2] - limits[0] if limits else None
        result.append(check(prefix + "外框颜色跨度", "实绘", expected, actual,
                            actual is not None and math.isclose(actual, expected, abs_tol=1)))
    return result


def filtered_color(image, config, lines):
    # CSS Filter Effects 1 的 sepia 矩阵，先按作者强度插值，再合成到纸色。
    matrix = ((.393, .769, .189), (.349, .686, .168), (.272, .534, .131))
    sepia = [v * .4 + .6 * sum(a * b for a, b in zip(row, SOURCE_BLUE))
             for row, v in zip(matrix, SOURCE_BLUE)]
    paper = [(config["paperArgb"] >> shift) & 255 for shift in (16, 8, 0)]
    gray = sum(a * b for a, b in zip((.2126, .7152, .0722), SOURCE_BLUE))
    result = []
    for label, ink, alpha in (("blur", SOURCE_BLUE, 1), ("grayscale", [gray] * 3, 1), ("sepia", sepia, 1),
                              ("opacity 0.4", SOURCE_BLUE, .4), ("opacity 与 filter", sepia, .7)):
        line = find_line(lines, label)
        swatch = color_counts(image, config, (230, line["rect"][1] + 4, 8, 8)) if line else Counter()
        expected = [round(v * alpha + bg * (1 - alpha)) for v, bg in zip(ink, paper)]
        passed = bool(swatch) and all(abs(a - b) <= 2 for rgb in swatch for a, b in zip(rgb, expected))
        result.append(check(label + " 的背景色", "实绘", expected, swatch.most_common(2), passed))
    blur = find_line(lines, "blur")
    samples = []
    if blur:
        _, y, _, h = blur["rect"]
        edge = y + h + 6 * config["overrides"]["fontSize"] / config["baseFontSize"]
        for delta in (-3, -1, 1, 3):
            colors = color_counts(image, config, (230, edge + delta, 8, 1))
            if colors:
                samples.append(round(sum(rgb[0] * n for rgb, n in colors.items()) / sum(colors.values())))
    result.append(check("模糊边缘的红色通道", "实绘", "从蓝底向白纸连续过渡", samples,
                        len(samples) == 4 and SOURCE_BLUE[0] <= samples[0] < samples[1] < samples[2] < samples[3] <= paper[0]))
    return result


def hidden_ink(image, config, lines):
    topics = ["可见段落对照", "visibility hidden", "隐藏段落之后"]
    targets = [find_line(lines, label) for label in topics]
    if not all(targets):
        return [check("隐藏文本保留版面且无墨迹", "实绘", "三个对照段均可定位", [], False)]
    d, hidden, after = targets
    paper = config["paperArgb"]
    color = ((paper >> 16) & 255, (paper >> 8) & 255, paper & 255)
    # 作者只隐藏中间一段，换行后的后续行必须保留原文且同样不着墨。
    hidden_lines = lines[lines.index(hidden):lines.index(after)]
    text = "".join(line["displayText"] for line in hidden_lines)
    expected = "visibility hidden：应保留占位但不可见。"
    start = d["rect"][1] + d["rect"][3]
    for line in hidden_lines:
        _, y, width, height = line["rect"]
        if width <= 0 or height <= 0 or y < start - 0.5:
            return [check("隐藏段落占位", "布局", "各行具有正面积且行框依次排列", line["rect"], False)]
        start = y + height
    samples = [color_counts(image, config, line["rect"]) for line in [d, *hidden_lines, after]]
    ink = [sum(colors.values()) - colors[color] for colors in samples]
    return [
        check("隐藏段落仍在前后段之间占位", "布局", expected,
              {"原文": text, "行数": len(hidden_lines)}, text == expected and start <= after["rect"][1] + 0.5),
        check("隐藏段落所有行无墨迹且前后段均可见", "实绘", "每个行框可采样，只有首尾两段有非纸色像素",
              ink, all(samples) and ink[0] > 0 and ink[-1] > 0 and not any(ink[1:-1])),
    ]


def background_origin(image, config, lines):
    labels = ("border-box", "padding-box", "content-box")
    starts = []
    for label in labels:
        line = find_line(lines, label)
        if line is None:
            starts.append(None)
            continue
        x, y = line["rect"][:2]
        # 虚线框和背景图恰好同色，只取左边框右侧的窗口，并比较蓝色的顶部相对基线。
        box = color_bounds(image, config, (9, y - 19, max(0, x + 14 - 9), 34), SOURCE_BLUE)
        starts.append(round(box[1] - y, 1) if box else None)
    return [check("三个背景原点的取样高度", "实绘", "边框盒、内边距盒的色块先于内容盒",
                  starts, all(item is not None for item in starts) and starts[0] < starts[2] and starts[1] < starts[2])]


def background_position(image, config, lines):
    labels = ("top center", "center top", "bottom center", "center bottom",
              "center left", "left center", "center right", "right center")
    positions = []
    for label in labels:
        line = find_line(lines, label)
        if line is None:
            positions.append(None)
            continue
        x, y = line["rect"][:2]
        box = color_bounds(image, config, (x, y - 1, 280, 73), SOURCE_BLUE)
        positions.append([box[0] - x, box[1] - y] if box else None)
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    available = 72 * scale - 32
    expected = [(116, 0), (116, 0), (116, available), (116, available), (0, available / 2),
                (0, available / 2), (232, available / 2), (232, available / 2)]
    return [check(label + "的背景图左上角", "实绘", [x, y], actual,
                  actual is not None and all(abs(a - b) <= 1 for a, b in zip(actual, (x, y))))
            for label, actual, (x, y) in zip(labels, positions, expected)]


def author_overflow_ink(image, config, lines):
    # 冻结 #73 的第三行超出作者声明的 44px 内容高度。阅读模式允许 visible 盒增高。
    def dark(rect):
        swatch = color_counts(image, config, rect)
        return sum(count for rgb, count in swatch.items() if max(rgb) < 70) if swatch else None

    counts = []
    for style, after in (("hidden", "被裁区域之后"), ("visible", "可见溢出之后")):
        first = find_line(lines, "overflow-y: " + style)
        following = find_line(lines, after)
        if not first or not following:
            return [check("定高盒外的墨迹", "实绘", "找到两组正文与后继段落", [], None)]
        group = lines[lines.index(first):lines.index(following)]
        if len(group) < 3:
            return [check("溢出内容保留行框", "布局", "至少三行", len(group), False)]
        x, y, width, height = group[2]["rect"]
        # 采样至后继段落之前，两侧使用相同的窄条，防止误把后继正文算成溢出墨迹。
        if y < first["rect"][1] + 44 or y + 8 > following["rect"][1] or height < 8:
            return [check("溢出正文采样区域", "布局", "第三行有独立于后文的盒外区域", group[2]["rect"], False)]
        counts.append([dark(first["rect"]), dark((x, y + 1, width, 7))])
    return [check("定高段落的纵向裁剪对照", "实绘", "两组首行有墨迹，第三行仅 visible 有墨迹",
                  counts, all(first and third is not None for first, third in counts)
                  and counts[0][1] == 0 and counts[1][1] > 0)]


def flex_colors(image, config):
    _, _, channels, rows = image
    target = bytes((216, 229, 235))
    def runs(row):
        hits = [offset // channels for offset in range(0, len(row), channels) if row[offset:offset + 3] == target]
        grouped = [list(group) for _, group in groupby(enumerate(hits), key=lambda entry: entry[1] - entry[0])]
        return tuple(round(len(group) / config["dpr"], 2) for group in grouped if len(group) >= 6)
    groups = [value for value, matches in groupby(rows, key=runs) if value and sum(1 for _ in matches) > 8]
    if len(groups) != 4 or any(len(group) != 3 for group in groups):
        return [check("四组弹性子盒各绘制三块", "实绘", "四组且每组三块", groups, False)]
    grow, shrink, equal, percent = groups
    return [
        check("flex-grow 的 1:2 增量与固定第三项", "实绘", "第二项比第一项宽，第三项约 58px 净绘制宽度",
              grow, grow[1] > grow[0] > grow[2] and abs(grow[2] - 58) <= 1),
        check("flex-shrink 2 与 1 的净绘制宽度", "实绘", "第一项较窄，另两项等宽",
              shrink, shrink[0] < shrink[1] and abs(shrink[1] - shrink[2]) <= 1),
        check("等份及百分比弹性基准", "实绘", "等份组各宽相差至多 1px，百分比组首项约 58px",
              [equal, percent], max(equal) - min(equal) <= 1 and abs(percent[0] - 58) <= 1),
    ]


def tile_and_layers(number, image, config, lines):
    width = config["contentWidth"]
    if number == "27":
        first = lines[0]["rect"]
        bounds = color_bounds(image, config, (0, first[1] + 24, width, 47), SOURCE_BLUE)
        size = [bounds[2] - bounds[0], bounds[3] - bounds[1]] if bounds else None
        return [check("不重复背景的作者尺寸", "实绘", "一个 20px×20px 色块", size,
                      size is not None and all(abs(x - 20) <= 1 for x in size))]
    if number == "29":
        y = lines[0]["rect"][1] + 35
        left = color_counts(image, config, (100, y, 5, 5)).most_common(1)
        right = color_counts(image, config, (230, y, 5, 5)).most_common(1)
        rgb_left = left[0][0] if left else (0, 0, 0)
        rgb_right = right[0][0] if right else (0, 0, 0)
        return [check("左侧前景层与右侧后景层", "实绘", "左侧同时有红蓝且无绿色；右侧只有绿色通道",
                      [rgb_left, rgb_right], rgb_left[0] > 0 and rgb_left[1] == 0 and rgb_left[2] > 0
                      and rgb_right[0] == 0 and rgb_right[1] > 0 and rgb_right[2] == 0)]
    # 两种写法必须有相同输入色的实际着色区域；先核对色块确实存在，变换与滤镜别名继续挂未验证项。
    swatch = color_counts(image, config, (0, 0, width, config["contentHeight"]))
    return [check("别名对照的作者底色确有实绘", "实绘", "至少 100 个作者色像素",
                  swatch[(31, 111, 120)], swatch[(31, 111, 120)] >= 100)]


def border_lighting(image, config, lines):
    result = []
    for name, brighter in (("内嵌边框", False), ("外凸边框", True)):
        target = find_line(lines, name)
        if not target:
            result.append(check(name, "实绘", "存在可定位的边框目标", [], None))
            continue
        x, y, _, h = target["rect"]
        samples = [color_counts(image, config, (x + 50, sample_y, 6, 3)).most_common(1)
                   for sample_y in (y - 17, y + h + 13)]
        values = [sample[0][0] for sample in samples if sample]
        compared = len(values) == 2 and (sum(values[0]) > sum(values[1]) if brighter else sum(values[0]) < sum(values[1]))
        result.append(check(name + "上下侧明暗", "实绘", "上侧更明" if brighter else "上侧更暗", values, compared))
    return result


def backdrop_grayscale(image, config, lines):
    target = find_line(lines, "blur + grayscale")
    if not target:
        return [check("玻璃卡片采样背板", "实绘", "先定位灰度玻璃卡片", [], None)]
    x, y = target["rect"][:2]
    inside = color_counts(image, config, (x + 125, y + 30, 25, 15))
    outside = color_counts(image, config, (290, 5, 30, 9))
    original = ((249, 229, 210), (231, 243, 255))
    muted = sum(count for rgb, count in inside.items() if max(rgb) - min(rgb) < 8 and min(rgb) < 250)
    return [
        check("卡片外保留内嵌背板双色", "实绘", original, {str(rgb): outside[rgb] for rgb in original},
              all(outside[rgb] > 0 for rgb in original)),
        check("卡片内出现灰度滤镜后的低饱和背板", "实绘", "超过半数像素为低饱和且非纸白",
              {"低饱和像素": muted, "全部像素": sum(inside.values())}, muted * 2 > sum(inside.values())),
    ]


def image_checks(number, pages, config, directory, decode):
    if number not in PAINT_CASES:
        return []
    page = pages[0]
    lines = page["lines"]
    image = decode((directory / page["png"]).read_bytes())
    if number == "94":
        return flex_colors(image, config)
    evaluators = {"21": painted_box_width, "37": filtered_color, "52": background_origin,
                  "54": hidden_ink, "70": border_lighting, "73": author_overflow_ink,
                  "83": backdrop_grayscale, "105": background_position}
    if number in evaluators:
        return evaluators[number](image, config, lines)
    return tile_and_layers(number, image, config, lines)
