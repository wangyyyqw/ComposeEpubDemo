"""基于作者资源颜色和几何关系核对实际 PNG。"""

from collections import Counter
from itertools import groupby
import math

from css_compatibility_geometry import find_line
from css_compatibility_mechanisms import check

PAINT_CASES = {"13", "14", "21", "27", "29", "37", "52", "54", "70", "73", "79", "83", "94", "96", "105"}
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


def combined_glyph_check(image, config, first, last):
    # 两行使用同字体的 translate 前缀。首行只平移，可作为组合变换后仍可见笔画的对照。
    width = config["contentWidth"]
    prefix = first.get("typographyDiagnostics", {}).get("wordCenters", [])
    if not prefix or prefix[0].get("layoutRange") != [0, 9]:
        return check("组合变换共享字形配准", "实绘", "存在 translate 的词内位置", [], None)
    center = width / 2
    end = center + (prefix[0]["lastX"] - center) * 1.2 - 10
    if end <= 0:
        return check("组合变换共享字形配准", "实绘", "至少部分前缀未被裁掉", end, None)
    dpr = config["dpr"]
    inset_y, _, _, inset_x = config["insets"]
    _, _, channels, rows = image

    def ink(x, y):
        i = int((x + inset_x) * dpr) * channels
        return max(rows[int((y + inset_y) * dpr)][i:i + 3]) < 110

    _, top, _, height = last["rect"]

    def similarity(scale, dx):
        both = either = 0
        for iy in range(math.ceil(top * dpr), int((top + height) * dpr)):
            y = (iy + .5) / dpr
            for ix in range(int(end * dpr)):
                x = (ix + .5) / dpr
                u = center + (x - dx - center) / scale
                ref = ink(first["rect"][0] + 20 + u, y - last["baseline"] + first["baseline"] + 10)
                seen = ink(x, y)
                both += ref and seen
                either += ref or seen
        return round(both / max(either, 1), 3)

    scores = {name: similarity(scale, dx) for name, scale, dx in
              (("作者顺序", 1.2, -10), ("倒序", 1.2, -12), ("仅缩放", 1.2, 0), ("仅平移", 1, -10))}
    match = scores["作者顺序"]
    return check("组合变换可见前缀笔画按作者顺序配准", "实绘", "共享前缀墨迹交并比过半，且优于倒序及单项",
                 scores, match > .5 and all(match > score for key, score in scores.items() if key != "作者顺序"))


def rotated_box_check(image, config, rect, next_top):
    angle = math.radians(15)
    width, dpr = config["contentWidth"], config["dpr"]
    cy = rect[1] + rect[3] / 2
    slices = []
    matches = True
    for fraction in (.22, .35, .5):
        x = math.floor(width * fraction * dpr) / dpr
        mid = cy + (x + .5 / dpr - width / 2) * math.tan(angle)
        half = rect[3] / (2 * math.cos(angle))
        # 仅选未受后画黄色块遮挡的截面，比较旋转后上下边而非整张图的外接矩形。
        if mid + half >= next_top:
            continue
        observed = color_bounds(image, config, (x, 0, 1.01 / dpr, next_top), (224, 255, 224))
        expected = [mid - half, mid + half]
        edges = [observed[1], observed[3]] if observed else []
        slices.append([x, expected, edges])
        matches = matches and len(edges) == 2 and all(abs(a - b) <= 1 / dpr + .1 for a, b in zip(edges, expected))
    return check("绕盒中心顺时针旋转 15 度的上下边", "实绘", "至少两处截面同时符合角度、中心及厚度",
                 slices, len(slices) >= 2 and matches)


def transform_checks(image, config, lines):
    labels = ("translate 位移", "scale 0.8", "rotate 15deg", "translateX 与 scaleX")
    targets = [find_line(lines, label) for label in labels]
    if not all(targets):
        return [check("四个作者变换块", "布局", labels, [line["displayText"] for line in lines], False)]
    first, _, _, last = targets
    width, dpr = config["contentWidth"], config["dpr"]
    factor = config["overrides"]["fontSize"] / config["baseFontSize"]
    margin, padding = 8 * factor, 4 * factor
    rects = [line["rect"] for line in targets]
    flow = [margin + padding]
    for index, rect in enumerate(rects[:-1]):
        flow.append(flow[-1] + rect[3] + (padding if index == 0 else 0) + margin)
    result = [check("变换前的四段行框保留正常流间距", "布局", flow, [r[:2] for r in rects],
                    all(abs(r[1] - y) < .1 and abs(r[0] - (padding if i == 0 else 0)) < .1
                        for i, (r, y) in enumerate(zip(rects, flow))))]
    colors = ((204, 229, 255), (255, 224, 224), (224, 255, 224), (255, 240, 204))
    full = (0, 0, width, min(config["contentHeight"], flow[-1] + rects[-1][3] + width / 2))

    def box(label, rgb, expected):
        measured = color_bounds(image, config, full, rgb)
        return check(label, "实绘", expected, measured, measured is not None and
                     all(abs(actual - want) <= 1 / dpr + .02 for actual, want in zip(measured, expected)))

    top = flow[0] - padding + 10
    result.append(box("平移 20/10 后的可见四边", colors[0],
                      [20, top, width, top + rects[0][3] + 2 * padding]))
    result.append(box("左上原点保持位置且宽高各缩至 0.8", colors[1],
                      [0, flow[1], width * .8, flow[1] + rects[1][3] * .8]))
    result.append(rotated_box_check(image, config, rects[2], flow[3]))
    result.append(box("组合变换的裁后可见黄底", colors[3], [0, flow[3], width, flow[3] + rects[3][3]]))
    result.append(combined_glyph_check(image, config, first, last))
    result.append(check("变换逆向命中", "命中", "独立输入坐标及交互结果", "冻结输入仅提供行框和截图", None))
    return result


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


def sepia_color(source, strength):
    matrix = ((.393, .769, .189), (.349, .686, .168), (.272, .534, .131))
    return [min(255, v * (1 - strength) + strength * sum(a * b for a, b in zip(row, source)))
            for row, v in zip(matrix, source)]


def filtered_color(image, config, lines):
    # CSS Filter Effects 1 的 sepia 矩阵，先按作者强度插值，再合成到纸色。
    sepia = sepia_color(SOURCE_BLUE, .6)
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


def glyph_shadow(image, config, line, offset, blurred):
    x0, y0, x1, y1 = physical_rect(image, config, line["rect"])
    width, height, channels, rows = image
    def pixel(x, y):
        return rows[y][x * channels:x * channels + 3]

    step = round(config["dpr"] * offset)
    core = {(x, y) for y in range(max(step, y0), min(height-step-round(config["dpr"]), y1))
            for x in range(max(step, x0), min(width-step-round(config["dpr"]), x1)) if max(pixel(x, y)) < 32}
    def shade(x, y):
        r, g, b = pixel(x, y)
        if blurred:
            return 255-r if 153 <= r < 255 and r == g == b else 0
        return 255-g if r == 255 and g == b else 0

    scores = [round(sum(shade(x + dx, y + dy) for x, y in core) / max(1, len(core)), 2)
              for dx, dy in ((step, step), (-step, step), (step, -step), (-step, -step), (0, step), (step, 0),
                                 (max(0, step-round(config["dpr"])),)*2, (step+round(config["dpr"]),)*2)]
    ok = scores[0] > 0 and scores[0] > 1.25 * max(scores[1:])
    result = [check(line["displayText"] + "阴影方向和位移", "实绘",
                    f"字形向右下平移 {offset}px 后，阴影匹配度高于镜像及单轴对照", scores, ok)]
    if blurred:
        shifted = {(x + step, y + step) for x, y in core}
        # 避开正文和实心投影的抗锯齿边缘，检查外围是否还有多级灰阶。
        near = core | shifted
        for _ in range(max(1, round(config["dpr"] * .5))):
            near |= {(x + dx, y + dy) for x, y in near for dx, dy in ((1,0), (-1,0), (0,1), (0,-1))}
        halo = Counter(shade(x, y) for x, y in
                       {(x + dx, y + dy) for x, y in shifted for dx, dy in
                        ((step, 0), (-step, 0), (0, step), (0, -step))} - near
                       if 0 <= x < width and 0 <= y < height)
        levels = sum(k > 0 for k in halo)
        result.append(check("灰色文字阴影有模糊外缘", "实绘", "实心笔画和投影之外有多级灰阶",
                            levels, levels >= 4))
    else:
        # 去掉字形抗锯齿的一物理像素，零模糊阴影在预测轮廓外应无红色晕染。
        silhouette = {(x + step, y + step) for y in range(y0, y1) for x in range(x0, x1)
                      if pixel(x, y)[0] < 245}
        outside = {(x, y) for y in range(y0, y1) for x in range(x0, x1)
                   if pixel(x, y)[0] - pixel(x, y)[1] > 15}
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                outside.difference_update((x + dx, y + dy) for x, y in silhouette)
        result.append(check("零模糊红影在投影轮廓外无色晕", "实绘", 0, len(outside), ok and not outside))
    return result


def box_shadow(image, config, line):
    x, y, _, h = line["rect"]
    width = config["contentWidth"]
    bottom = y + h + line["style"]["padding"][2]
    # 在盒子下方取样，避开底色、正文和左右内容裁边。
    def value(x, y):
        colors = color_counts(image, config, (x, y, 1/config["dpr"], 1/config["dpr"]))
        return next((r for r, g, b in colors if r == g == b), None)
    cx = width / 2
    vertical = [value(cx, bottom + delta) for delta in (1, 3, 6, 9, 12)]
    horizontal = [value(delta, bottom + 1) for delta in (0, 3, 9)]
    mid = (153 + 255) / 2
    vok = None not in vertical and all(a < b for a, b in zip(vertical[:3], vertical[1:4]))
    hok = None not in horizontal and horizontal[0] > horizontal[1] > horizontal[2]
    return [check("盒阴影向下偏移并逐渐淡出", "实绘", "3px 处接近半强度，之后渐变至纸白",
                  vertical, vok and abs(vertical[1] - mid) < 12 and vertical[4] >= 254),
            check("盒阴影向右偏移", "实绘", "左下水平渐变的半强度位置在距左边约 3px 处",
                  horizontal, hok and vertical[0] is not None and abs(horizontal[1] - (255 + vertical[0])/2) < 10)]


def dot_emphasis(image, config, line):
    x, y, w, _ = line["rect"]
    em = line["style"]["fontSize"]
    dpr = config["dpr"]
    x0, y0, x1, y1 = physical_rect(image, config, (x, y - em / 2, w, em / 2))
    _, _, channels, rows = image
    dark = [(xx, yy) for xx in range(x0, x1) for yy in range(y0, y1)
            if max(rows[yy][xx*channels:xx*channels+3]) < 90]
    dots = []
    for _, group in groupby(enumerate(sorted({xx for xx, _ in dark})), lambda pair: pair[1] - pair[0]):
        xs = [v for _, v in group]
        ys = [yy for xx, yy in dark if xs[0] <= xx <= xs[-1]]
        dots.append([round(((xs[0] + xs[-1] + 1)/2 - x0)/dpr, 2),
                     (len(xs)/dpr), (max(ys) - min(ys) + 1)/dpr])
    positions = all(abs(center - (i + .5)*em) <= 1.5 for i, (center, _, _) in enumerate(dots[:3]))
    count = sum(not c.isspace() for c in line["displayText"])
    ok = len(dots) == count and positions and all(0 < w <= em/4 and abs(w-h) <= 1/dpr+.01 for _, w, h in dots)
    return check("着重号位于字形上方且每个非空白字符各有一圆点", "实绘", count, dots, ok)


def half_opacity(image, config, line):
    colors = color_counts(image, config, line["rect"])
    grey = {r: count for (r, g, b), count in colors.items() if r == g == b}
    darkest = min(grey, default=None)
    coverage = sum(count for tone, count in grey.items() if abs(tone - 127.5) <= 2)
    ok = darkest is not None and abs(darkest - 127.5) <= 2 and coverage > sum(colors.values()) * .01
    return check("黑色正文以半透明叠加白纸", "实绘", "最深笔画约为 RGB(127,127,127)，覆盖至少 1% 行框",
                 {"最深": darkest, "半透明笔画像素": coverage}, ok)


def shadow_opacity(image, config, lines):
    targets = [find_line(lines, text) for text in ("文字阴影", "半透明", "盒子阴影", "着重号", "红色描边")]
    if not all(targets):
        return [check("阴影、透明度和着重号原文", "布局", "五个作者样段", [], False)]
    grey, alpha, box, dot, red = targets
    result = glyph_shadow(image, config, grey, 2, True) + glyph_shadow(image, config, red, 1, False)
    result.append(half_opacity(image, config, alpha))
    return result + box_shadow(image, config, box) + [dot_emphasis(image, config, dot)]


def float_wrap(lines, bottom, edge, width, left):
    during = [line["rect"] for line in lines if line["rect"][1] < bottom]
    after = [line["rect"] for line in lines if line["rect"][1] >= bottom]
    active = all(abs(x - edge) < .5 and x + w <= width + .5 if left
                 else abs(x) < .5 and x + w <= edge + .5 for x, _, w, _ in during)
    recovered = all(abs(x) < .5 and x + w <= width + .5 for x, _, w, _ in after)
    extended = any(x < edge - .5 if left else x + w > edge + .5 for x, _, w, _ in after)
    return check(("左" if left else "右") + "浮动旁避让并在下方恢复栏宽", "布局",
                 {"避让边": edge, "正文宽": width}, {"避让行": during, "恢复行": after},
                 bool(during and after and active and recovered and extended))


def float_clip(image, config, overflow, bottom, following, available_width):
    crossing = next((line["rect"] for line in overflow
                     if line["rect"][1] < bottom < line["rect"][1] + line["rect"][3]), None)
    counts = []
    if crossing:
        x, y, w, h = crossing
        guard = 1 / config["dpr"]
        width = min(x + w, available_width) - x
        # 取跨过裁边的同一行；下方只看后续正文尚未开始、右浮动也未覆盖的空白。
        for top, end in ((y, bottom - guard), (bottom + guard, min(following, y + h) - guard)):
            colors = color_counts(image, config, (x, top, width, end - top))
            counts.append(sum(n for rgb, n in colors.items() if max(rgb) < 100) if colors else None)
    return check("40px 溢出框在跨界文字行中裁墨", "实绘",
                 "裁边内有文字墨迹，裁边外与后续正文之间无墨迹", counts,
                 len(counts) == 2 and counts[0] is not None and counts[0] > 0 and counts[1] == 0)


def float_overflow(image, config, lines):
    labels = [line["displayText"] for line in lines]
    middle = next((i for i, label in enumerate(labels) if label.startswith("overflow hidden")), -1)
    if "左浮动" not in labels or "右浮动" not in labels:
        return [check("左右浮动原文", "布局", "两处作者标签", labels, False)]
    left, right = labels.index("左浮动"), labels.index("右浮动")
    if not left + 1 < middle < right < len(lines) - 1:
        return [check("浮动与裁剪原文顺序", "布局", "左浮动、绕排、裁剪、右浮动、绕排", labels, False)]
    width = config["contentWidth"]
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    ly, oy = lines[left]["rect"][1], lines[middle]["rect"][1]
    _, ry, _, rh = lines[right]["rect"]
    boxes = [("左浮动", (204, 229, 255), [0, ly, 120, ly + 60 * scale]),
             ("溢出框", (255, 224, 224), [0, oy, width, oy + 40]),
             ("右浮动", (224, 255, 224), [width - 100, ry, width, ry + rh])]
    result = []
    for label, color, expected in boxes:
        actual = color_bounds(image, config, (0, 0, width, config["contentHeight"]), color)
        result.append(check(label + "实绘色块四边", "实绘", expected, actual,
                            actual is not None and all(abs(a - b) <= 1 / config["dpr"] + .01
                                                       for a, b in zip(actual, expected))))
    result.append(float_wrap(lines[left + 1:middle], ly + 60 * scale, 120 + 10 * scale, width, True))
    result.append(float_wrap(lines[right + 1:], ry + rh, width - 100, width, False))
    result.append(float_clip(image, config, lines[middle:right], oy + 40,
                             lines[right + 1]["rect"][1], width - 100))
    return result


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
    raise ValueError(f"未知平铺样例 {number}")


def vendor_effects(image, config, lines):
    # 冻结 #79 的块宽和位移以作者像素计，内边距及普通块高度随阅读字号缩放。
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    pad = 6 * scale
    width = 150 + 2 * pad
    teal = (31, 111, 120)
    gray = round(sum(v * k for v, k in zip(teal, (.2126, .7152, .0722))))
    results = []
    for label, shift, color in (("标准名后声明", 8, teal), ("前缀名后声明", 24, teal),
                                ("标准滤镜覆盖", 0, teal), ("前缀灰度覆盖", 0, (gray,) * 3)):
        line = find_line(lines, label)
        expected = [10 * scale + shift, 10 * scale + shift + width]
        area = (0, line["rect"][1], config["contentWidth"], 5) if line else None
        bounds = color_bounds(image, config, area, color) if area else None
        actual = bounds[::2] if bounds else None
        results.append(check(label + "的色块位置与颜色", "实绘", {"左右边": expected, "颜色": color},
                             actual, actual is not None and all(abs(a - b) <= .5 for a, b in zip(actual, expected))))
    line = find_line(lines, "前缀变换原点")
    if not line:
        return results + [check("左上角旋转原点", "实绘", "原点对照行", None, False)]
    angle = math.radians(8)
    height = 54 * scale
    x, y = 10 * scale, line["rect"][1] - pad
    expected = [x - height * math.sin(angle), y, x + width * math.cos(angle),
                y + height * math.cos(angle) + width * math.sin(angle)]
    bounds = color_bounds(image, config, (0, y - 12, config["contentWidth"], height + 55), teal)
    results.append(check("以盒左上角为原点旋转 8 度", "实绘", expected, bounds,
                         bounds is not None and all(abs(a - b) <= .5 for a, b in zip(bounds, expected))))
    return results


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


def backdrop_cards(image, config, lines):
    glass = find_line(lines, "blur + grayscale")
    dark = find_line(lines, "sepia + brightness")
    if not glass or not dark:
        return [check("背板滤镜卡片", "实绘", "两张卡片及其正文", [], False)]
    original = ((249, 229, 210), (231, 243, 255))
    outside = color_counts(image, config, (290, 5, 30, 9))
    x, y = glass["rect"][:2]
    muted = color_counts(image, config, (x + 125, y + 30, 25, 15))
    # 原图两种底色的亮度约为 232 和 241。模糊后应比两者单独去色并叠白更均匀。
    levels = [sum(rgb) / 3 for rgb in muted]
    smooth = bool(levels) and min(levels) >= 236 and max(levels) <= 248 and max(levels) - min(levels) < 4
    x, y = dark["rect"][:2]
    tinted = color_counts(image, config, (x + 125, y + 30, 25, 15))
    targets = [tuple(round(.65 * min(255, v * 1.1) + .35 * fg)
                     for v, fg in zip(sepia_color(rgb, .65), (20, 70, 90))) for rgb in original]
    hits = [sum(n for rgb, n in tinted.items() if all(abs(a - b) <= 2 for a, b in zip(rgb, target)))
            for target in targets]
    ink = [color_counts(image, config, line["rect"])[rgb]
           for line, rgb in ((glass, (22, 33, 42)), (dark, (255, 255, 255)))]
    return [
        check("卡片外保留内嵌背板双色", "实绘", original, [outside[rgb] for rgb in original],
              all(outside[rgb] > 0 for rgb in original)),
        check("玻璃卡片内部模糊并降低饱和度", "实绘", "底纹亮度趋同且通道差小于 8", muted.most_common(4),
              smooth and all(max(rgb) - min(rgb) < 8 for rgb in muted)),
        check("深色卡片先执行怀旧与提亮再叠加半透明填充", "实绘", targets, hits,
              bool(tinted) and min(hits) > sum(tinted.values()) * .15),
        check("两张卡片各自的正文保留作者前景色", "实绘", ["#16212a", "#ffffff"], ink, min(ink) > 8),
    ]


def clip_shapes(image, config, lines):
    # 冻结样例的 180px 宽盒子中，纵向行高与内边距跟随阅读字号缩放。
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    height = 90 * scale
    top, _, _, left = config["insets"]
    dpr = config["dpr"]
    _, _, channels, rows = image
    palette = {"inset": "d94a3d", "circle": "2f7f78", "ellipse": "d7a83f", "polygon": "4569a8"}
    checks = [check("四个裁剪盒原文", "布局", list(palette), [line["displayText"] for line in lines],
                    [line["displayText"] for line in lines] == list(palette))]
    for index, (name, color) in enumerate(palette.items()):
        origin_y = 16 * scale + index * (16 * scale + height)
        mismatches = []
        counts = Counter()
        for y in range(2, int(height), 4):
            for x in range(2, 180, 4):
                inside = {clip_contains(name, x + dx, y + dy, height)
                          for dx in (-1, 0, 1) for dy in (-1, 0, 1)}
                if len(inside) != 1:
                    continue
                visible = inside.pop()
                counts[str(visible)] += 1
                offset = int((left + 16 * scale + x) * dpr) * channels
                row = rows[int((top + origin_y + y) * dpr)]
                if row[offset:offset+3] != bytes.fromhex(color if visible else "ffffff"):
                    mismatches.append((x, y))
        checks.append(check(name + " 裁剪轮廓内外像素", "实绘", "内部为作者色，外部为纸色",
                            {"采样": dict(counts), "不符": len(mismatches), "示例": mismatches[:3]},
                            len(counts) == 2 and not mismatches))
    return checks


def clip_contains(name, x, y, height):
    if name == "inset":
        return math.hypot(max(abs(x - 90) - 54, 0), max(abs(y - height/2) - (height/2 - 30), 0)) <= 18
    if name == "circle":
        return math.hypot(x - 72, y - .55 * height) <= .45 * math.hypot(180, height) / math.sqrt(2)
    if name == "ellipse":
        return math.hypot((x - 108) / 68.4, (y / height - .5) / .32) <= 1
    vertices = [(0, 0), (180, 0), (.72 * 180, height), (.18 * 180, .82 * height)]
    return all((b - a) * (y - c) >= (d - c) * (x - a)
               for (a, c), (b, d) in zip(vertices, vertices[1:] + vertices[:1]))


def image_checks(number, pages, config, directory, decode):
    if number not in PAINT_CASES:
        return []
    page = pages[0]
    lines = page["lines"]
    image = decode((directory / page["png"]).read_bytes())
    if number == "94":
        return flex_colors(image, config)
    evaluators = {"13": shadow_opacity, "14": float_overflow, "21": painted_box_width, "37": filtered_color, "52": background_origin,
                  "54": hidden_ink, "70": border_lighting, "73": author_overflow_ink,
                  "79": vendor_effects, "83": backdrop_cards, "96": clip_shapes, "105": background_position}
    if number in evaluators:
        return evaluators[number](image, config, lines)
    return tile_and_layers(number, image, config, lines)
