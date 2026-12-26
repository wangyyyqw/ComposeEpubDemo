"""用作者盒几何推导圆角边界，逐角核对桌面页图。"""

from collections import Counter
from dataclasses import dataclass
import math

from css_compatibility_mechanisms import check
from css_compatibility_paint import color_bounds

CASES = {"24", "50", "51", "69"}
CORNERS = ("左上", "右上", "右下", "左下")
BLUE = (51, 102, 204)
RED = (204, 51, 102)


@dataclass(frozen=True)
class RoundedBox:
    label: str
    rect: tuple
    radii: tuple
    fill: tuple
    stroke: tuple = BLUE
    border: float = 2


def circle_radii(values):
    return tuple((value, value) for value in values)


def case_boxes(number, config, lines):
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    width = config["contentWidth"]
    if number == "69":
        avatar_size = 100
        # 用作者头像尺寸及标题行高推导卡片位置。正外边距折叠时取较大值。
        line_height = 17 * scale * config["overrides"]["lineHeight"]
        margin, padding = 10 * scale, 8 * scale
        card_width = width - 2 * margin
        caption = next((i for i, line in enumerate(lines) if line["displayText"].startswith("四角百分比圆角")), None)
        if caption is None or caption == 0:
            return []
        card_height = (len(lines) - caption) * line_height + 2 * (padding + 2)
        card_top = avatar_size + 6 * scale + caption * line_height + max(6 * scale, margin)
        radius = (card_width / 4, card_height / 4)
        return [
            RoundedBox("50% 头像", (0, 0, avatar_size, avatar_size), ((avatar_size / 2, avatar_size / 2),) * 4,
                       RED, border=0),
            RoundedBox("25% 卡片", (margin, card_top, card_width, card_height),
                       (radius, (0, 0), radius, (0, 0)), (238, 243, 255)),
        ]
    if number == "24":
        margin, height = 8 * scale, 44 + 4
        cases = (("两值简写", circle_radii((4, 12, 4, 12))), ("四值简写", circle_radii((2, 8, 14, 20))),
                 ("斜杠椭圆", ((30, 10),) * 4))
        boxes = [RoundedBox(label, (0, margin + i * (height + margin), width, height), radii, (204, 229, 255))
                 for i, (label, radii) in enumerate(cases)]
        circle_top = margin + len(boxes) * (height + margin)
        return [*boxes, RoundedBox("50% 定宽高盒", (0, circle_top, 64, 64), ((32, 32),) * 4, BLUE)]
    corners = ((14, 0, 0, 0), (0, 24, 0, 0), (6, 18, 0, 0)) if number == "50" else (
        (0, 0, 20, 0), (0, 0, 0, 30), (0, 0, 8, 16))
    fill, stroke = ((204, 229, 255), BLUE) if number == "50" else ((255, 224, 224), RED)
    margin, height = 10 * scale, 56 + 4
    return [RoundedBox(f"第 {i + 1} 盒", (0, margin + i * (height + margin), width, height),
                       circle_radii(radii), fill, stroke) for i, radii in enumerate(corners)]


def in_rounded_corner(x, y, rx, ry, inset):
    if x < inset or y < inset:
        return False
    return rx <= inset or ry <= inset or x >= rx or y >= ry or (
        ((rx - x) / (rx - inset)) ** 2 + ((ry - y) / (ry - inset)) ** 2 <= 1
    )


def corner_layer(x, y, rx, ry, inset):
    if not in_rounded_corner(x, y, rx, ry, 0):
        return "纸色"
    return "背景" if in_rounded_corner(x, y, rx, ry, inset) else "边框"


def corner_axis(span, extent, flipped, inset, dpr):
    origin, limit = span
    edge = origin + limit if flipped else origin
    end = edge - extent if flipped else edge + extent
    start_px, end_px = sorted((math.floor((edge + inset) * dpr), math.floor((end + inset) * dpr)))
    for pixel in range(start_px, end_px + 1):
        position = (pixel + 0.5) / dpr - inset
        local = edge - position if flipped else position - edge
        if 0 <= local < extent:
            yield pixel, position, local


def corner_pixels(image, config, box, corner, lines):
    _, _, channels, rows = image
    x, y, width, height = box.rect
    rx, ry = box.radii[corner]
    top, _, _, left = config["insets"]
    dpr = config["dpr"]
    guard = 1 / dpr
    paper = tuple(config["paperArgb"] >> shift & 255 for shift in (16, 8, 0))
    colors = {"纸色": paper, "边框": box.stroke, "背景": box.fill}
    x_axis = list(corner_axis((x, width), min(width / 2, rx + box.border + 4), corner in (1, 2), left, dpr))
    y_axis = corner_axis((y, height), min(height / 2, ry + box.border + 4), corner in (2, 3), top, dpr)
    counts, errors = Counter(), Counter()
    for py, point_y, local_y in y_axis:
        row = rows[py]
        for px, point_x, local_x in x_axis:
            low = corner_layer(local_x - guard, local_y - guard, rx, ry, box.border)
            high = corner_layer(local_x + guard, local_y + guard, rx, ry, box.border)
            if low != high:
                continue
            actual = tuple(row[px * channels:px * channels + 3])
            # 无 overflow 裁切时文字可越过圆弧。只跳过行框内无法归属到三个底层色的像素。
            if actual not in colors.values() and any(a <= point_x < a + w and b <= point_y < b + h
                                                     for a, b, w, h in lines):
                continue
            counts[low] += 1
            if actual != colors[low]:
                errors[low] += 1
    required = {"背景"}
    if rx and ry:
        required.add("纸色")
    if box.border:
        required.add("边框")
    return check(f"{box.label}{CORNERS[corner]}角", "实绘", {"半径": [rx, ry], "匹配类别": sorted(required)},
                 {"可判定像素": dict(counts), "不符": dict(errors)}, required <= counts.keys() and not errors)


def rounded_box_checks(number, image, config, lines):
    boxes = case_boxes(number, config, lines)
    if not boxes:
        return [check("定位百分比圆角对照", "布局", "头像说明及卡片正文", None, False)]
    rects = [line["rect"] for line in lines]
    result = [corner_pixels(image, config, box, corner, rects) for box in boxes for corner in range(4)]
    if number in {"24", "69"}:
        circle = boxes[-1] if number == "24" else boxes[0]
        # 整张页图内取对应色的极值。#24 已知前一个盒的底边以上使用了同一边框色。
        region_top = boxes[-2].rect[1] + boxes[-2].rect[3] + 1 / config["dpr"] if number == "24" else 0
        result.append(circle_bounds_check(image, config, circle, region_top))
    return result


def circle_bounds_check(image, config, circle, region_top):
    rect = (0, region_top, config["contentWidth"], config["contentHeight"] - region_top)
    actual = color_bounds(image, config, rect, circle.fill)
    x, y, width, height = circle.rect
    expected = [x, y, x + width, y + height]
    tolerance = 1 / config["dpr"] + 1e-6
    return check(circle.label + "正圆外框边缘", "实绘", expected, actual, actual is not None and
                 all(math.isclose(a, b, rel_tol=0, abs_tol=tolerance) for a, b in zip(actual, expected)))
