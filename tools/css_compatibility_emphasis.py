"""按作者的字形、位置和行内范围核对着重号实际墨迹。"""

from itertools import groupby
import unicodedata

from css_compatibility_mechanisms import check
from css_compatibility_paint import physical_rect

CASES = {"19", "57", "100", "102"}
RED, BLUE, GREEN, BLACK = (204, 0, 0), (0, 102, 204), (0, 128, 0), (0, 0, 0)


def ink_matches(rgb, color):
    # 同时识别抗锯齿覆盖和纯色墨点，以白纸上的前景混色排除异色正文。
    component = color.index(min(color))
    opacity = (255 - rgb[component]) / (255 - color[component])
    return opacity >= .45 and all(abs(actual - (255 - opacity * (255 - expected))) <= 3
                                  for actual, expected in zip(rgb, color))


def ink_groups(image, config, line, color, size=None, band=(-1.60, -.95)):
    _, _, channels, rows = image
    size = size or line["style"]["fontSize"]
    x, _, width, _ = line["rect"]
    top = line["baseline"] + band[0] * size
    x0, y0, x1, y1 = physical_rect(image, config, (x, top, width, (band[1] - band[0]) * size))
    columns = [[] for _ in range(x0, x1)]
    for py in range(y0, y1):
        for px in range(x0, x1):
            if ink_matches(rows[py][px * channels:px * channels + 3], color):
                columns[px - x0].append((px, py))
    # 同一个标记的横向投影连续，多个标记以完整的纸色列分开。
    groups = [set(pixel for column in run for pixel in column) for ink, run in groupby(columns, key=bool) if ink]
    return [group for group in groups if len(group) >= 2]


def mask_box(mask):
    xs, ys = zip(*mask)
    return min(xs), min(ys), max(xs) + 1, max(ys) + 1


def is_hollow(mask):
    left, top, right, bottom = mask_box(mask)
    # 连通到边界的纸色属于外部；未连通的纸色是实绘留出的内孔。
    remaining = {(x, y) for x in range(left - 1, right + 1) for y in range(top - 1, bottom + 1)} - mask
    visit = [(left - 1, top - 1)]
    remaining.remove(visit[0])
    while visit:
        x, y = visit.pop()
        for point in ((x - 1, y), (x + 1, y), (x, y - 1), (x, y + 1)):
            if point in remaining:
                remaining.remove(point)
                visit.append(point)
    return bool(remaining)


def shape_checks(name, masks, expected_count, hollow):
    shapes = [is_hollow(mask) for mask in masks]
    expected = {"空心": hollow}
    if expected_count is not None:
        expected["个数"] = expected_count
    result = [check(name + "可见标记实/空心", "实绘", expected, {"个数": len(masks), "空心": shapes},
                    bool(shapes) and (expected_count is None or len(masks) == expected_count) and
                    all(shape == hollow for shape in shapes))]
    if "芝麻" in name:
        slips = []
        for mask in masks:
            _, top, _, bottom = mask_box(mask)
            middle = (top + bottom) / 2
            before = [x for x, y in mask if y < middle]
            after = [x for x, y in mask if y >= middle]
            slips.append(abs(sum(before) / len(before) - sum(after) / len(after)) if before and after else 0)
        result.append(check(name + "倾斜字形", "实绘", "墨迹上下半部横向重心不同",
                            [round(value, 2) for value in slips], bool(slips) and all(value >= 1 for value in slips)))
    return result


def should_mark(char):
    return char in "#%&@" or (not char.isspace() and not unicodedata.category(char).startswith("P"))


def built_in_checks(image, config, lines):
    labels = ("实心点", "空心点", "实心圆", "空心圆", "实心芝麻", "空心芝麻", "下方着重号")
    result = []
    sizes = {}
    for label in labels:
        line = next((line for line in lines if line["displayText"].startswith(label)), None)
        under = label == "下方着重号"
        if line is None:
            result.append(check(label, "实绘", "找到对应作者段落", None, False))
            continue
        masks = ink_groups(image, config, line, BLUE if under else RED,
                           band=(.15, .80) if under else (-1.60, -.95))
        name = "下方实心芝麻" if under else label
        result.extend(shape_checks(name, masks, sum(map(should_mark, line["displayText"])), label.startswith("空心")))
        if label in ("实心点", "空心点", "下方着重号"):
            center = cjk_centers(line, should_mark)
            result.append(marks_at(name + "标点不加标记", image, config, line, BLUE if under else RED, center,
                                   band=(.15, .80) if under else (-1.60, -.95)))
        if masks:
            left, top, right, bottom = mask_box(masks[0])
            sizes[label] = (right - left, bottom - top)
    for style in ("实心", "空心"):
        dot, circle = sizes.get(style + "点"), sizes.get(style + "圆")
        result.append(check(style + "小点与较大圆面积区分", "实绘", "圆的包围盒在两轴都大于点",
                            [dot, circle], bool(dot and circle) and all(a < b for a, b in zip(dot, circle))))
    return result


def marks_at(label, image, config, line, color, centers, size=None, band=(-1.60, -.95)):
    top, _, _, left = config["insets"]
    dpr = config["dpr"]
    size = size or line["style"]["fontSize"]
    groups = ink_groups(image, config, line, color, size, band)
    boxes = [mask_box(group) for group in groups]
    positions = [(a + b) / (2 * dpr) - left for a, _, b, _ in boxes]
    actual = {"横向中心": positions, "页坐标纵向范围": [(a / dpr - top, b / dpr - top) for _, a, _, b in boxes]}
    return check(label, "实绘", centers, actual, len(centers) == len(positions) and
                 all(abs(a - b) <= .27 * size for a, b in zip(centers, positions)))


def cjk_centers(line, include):
    font = line["style"]["fontSize"]
    return [line["rect"][0] + (index + .5) * font for index, char in enumerate(line["displayText"]) if include(char)]


def inline_checks(image, config, lines, objects):
    result = []
    author = (
        ("普通前", RED, (3, 4, 5, 6), "红色只落在作者标记的四个字上"),
        ("继承取消", RED, (0, 1, 6, 7), "继承着重号且 none 不绘制"),
        ("上方与", RED, (0, 1), "行内红色上方标记"),
        ("上方与", BLUE, (3, 4), "行内蓝色下方标记"),
        ("跟随绿色", GREEN, (0, 1, 2, 3), "着重号继承 currentcolor"),
        ("前跨行", RED, (1, 2, 3, 4, 5), "跨行首行保留局部范围"),
        ("续标记", RED, (0, 1, 2, 3, 4, 5), "续行保留全段着重范围"),
        ("尾后", RED, (0,), "跨行末字后恢复普通正文"),
        ("盒前盒后", RED, (0, 1, 2, 3), "行内对象无标记且后文恢复"),
        ("小号大号", RED, (0, 1), "小字号红色上方标记"),
        ("小号大号", BLUE, (2, 3), "大字号蓝色上方标记"),
    )
    for prefix, color, indices, label in author:
        line = next((line for line in lines if line["displayText"].startswith(prefix)), None)
        if line is None:
            result.append(check(label, "实绘", "找到作者目标行", None, False))
            continue
        x, _, width, _ = line["rect"]
        font = line["style"]["fontSize"]
        step = (width - font) / (len(line["displayText"]) - 1) if prefix in ("前跨行", "续标记") else font
        centers = [x + font / 2 + index * step for index in indices]
        size = font
        if prefix == "小号大号" and color == BLUE:
            size = font * 36 / 24
            centers = [x + 2 * font + (index - 1.5) * size for index in indices]
        if prefix == "盒前盒后":
            inline = next((box["rect"][2] for box in objects if box["kind"] == "inlineBox"), None)
            if inline is None or abs(inline - 36) > .25:
                result.append(check(label, "布局", "作者行内对象宽 36px", inline, False))
                continue
            centers[2:] = [value + 36 for value in centers[2:]]
        band = (.15, .80) if prefix == "上方与" and color == BLUE else (-1.60, -.95)
        result.append(marks_at(label, image, config, line, color, centers, size, band))
    return result


def basic_checks(number, image, config, lines):
    author = (
        (("着重号实心点", BLACK, (-1.43, -1.21), False), ("排小圆点", BLACK, (-1.43, -1.21), False),
         ("空心圆红色", RED, (-1.60, -.95), True), ("否生效", BLACK, (.35, .75), False))
        if number == "19" else
        (("text-emphasis-style: filled", BLACK, (-1.43, -1.21), False), ("没有简写", BLACK, (-1.43, -1.21), False),
         ("text-emphasis-style: open", BLACK, (-1.51, -1.12), True),
         ("text-emphasis-style: circle", BLUE, (-1.60, -.95), False))
    )
    result = []
    for prefix, color, band, hollow in author:
        line = next((line for line in lines if line["displayText"].startswith(prefix)), None)
        if line is None:
            result.append(check(prefix, "实绘", "找到作者目标行", None, False))
            continue
        name = "下方实心芝麻" if prefix == "否生效" else "空心芝麻长属性" if prefix.endswith("open") else prefix
        masks = ink_groups(image, config, line, color, band=band)
        count = sum(map(should_mark, line["displayText"]))
        dpr = config["dpr"]
        left = config["insets"][3]
        if prefix == "空心圆红色":
            # 拉丁字母的间距比空心圆直径窄，重叠墨迹只能断言轮廓仍留孔。
            count = None
        if prefix == "没有简写":
            cells = cjk_centers(line, lambda _: True)
            tolerance = .18 * line["style"]["fontSize"]
            masks = [mask for mask in masks if any(
                abs((mask_box(mask)[0] + mask_box(mask)[2]) / (2 * dpr) - left - x) < tolerance for x in cells)]
        if prefix == "text-emphasis-style: circle":
            # 混排前缀有重叠，后四个全角格的三个汉字是独立可辨识的实心圆。
            start = line["rect"][0] + line["rect"][2] - 4 * line["style"]["fontSize"]
            masks = [mask for mask in masks if mask_box(mask)[0] / dpr - left >= start]
            count = 3
        result.extend(shape_checks(name, masks, count, hollow))
    return result


def authored_emphasis_checks(number, image, config, page):
    lines = page["lines"]
    if number == "100":
        return built_in_checks(image, config, lines)
    if number == "102":
        return inline_checks(image, config, lines, page["objects"])
    return basic_checks(number, image, config, lines)
