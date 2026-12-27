"""从样例声明和嵌入位图推导背景实绘的边界与色值。"""

import math

from css_compatibility_mechanisms import check
from css_compatibility_paint import color_bounds

CASES = {"10", "26", "27", "28", "29", "52", "105"}
PAPER = (255, 255, 255)
# #27/#52/#105 的作者 CSS 内嵌的 16×16 RGB PNG 每个像素均为此色。
TILE = (51, 102, 204)
RED, BLUE, GREEN, BLACK = (255, 0, 0), (0, 0, 255), (0, 255, 0), (0, 0, 0)


def pixel(image, config, x, y):
    width, height, channels, rows = image
    top, _, _, left = config["insets"]
    dpr = config["dpr"]
    px, py = (x + left) * dpr, (y + top) * dpr
    if not (0 <= px < width and 0 <= py < min(height, len(rows))):
        return None
    row = rows[math.floor(py)]
    start = math.floor(px) * channels
    if channels < 3 or start + channels > len(row):
        return None
    return tuple(row[start:start + 3])


def swatch_check(name, image, config, probes, tolerance=0):
    positions = [probe[:2] for probe in probes]
    expected = [color for _, _, color in probes]
    actual = [pixel(image, config, x, y) for x, y, _ in probes]
    missing = [position for position, sample in zip(positions, actual) if sample is None]
    observed = {"RGB": actual, "缺失采样点": missing} if missing else actual
    return check(name, "实绘", {"采样点": positions, "RGB": expected}, observed,
                 not missing and all(abs(a - b) <= tolerance
                                     for sample, color in zip(actual, expected) for a, b in zip(sample, color)))


def bounds_check(name, image, config, band, color, expected):
    actual = color_bounds(image, config, band, color)
    tolerance = 1 / config["dpr"] + 1e-6
    return check(name, "实绘", expected, actual, actual is not None and
                 all(abs(a - b) <= tolerance for a, b in zip(actual, expected)))


def rgb_mix(start, end, position):
    weight = min(1, max(0, position))
    return tuple(round(a + weight * (b - a)) for a, b in zip(start, end))


def background_position_checks(image, config, scale):
    # 非替换定宽高盒的高度、外边距随阅读字号缩放，背景图尺寸及盒宽使用作者 CSS px。
    x, margin, width, height = 12 * scale, 8 * scale, 280, 72 * scale
    dx, dy = width - 48, height - 32
    specs = (("top center", dx / 2, 0), ("center top", dx / 2, 0),
             ("bottom center", dx / 2, dy), ("center bottom", dx / 2, dy),
             ("center left", 0, dy / 2), ("left center", 0, dy / 2),
             ("center right", dx, dy / 2), ("right center", dx, dy / 2))
    result = []
    for index, (label, offset_x, offset_y) in enumerate(specs):
        y = margin + index * (height + margin)
        left, top = x + offset_x, y + offset_y
        result.append(bounds_check(label + "完整背景图边界", image, config, (0, y, config["contentWidth"], height),
                                   TILE, [left, top, left + 48, top + 32]))
    return result


def background_image_checks(image, config, scale):
    width = config["contentWidth"]
    margin, border, height = 8 * scale, 1, 64
    step = margin + height + 2 * border
    result = []
    for index, label in enumerate(("no-repeat 右下", "repeat-x 横向覆盖", "cover 可见区域", "contain 居中")):
        y = margin + index * step
        top, right = y + border, width - border
        boxes = ([right - 20, top + height - 20, right, top + height],
                 [border, top, right, top + 12], [border, top, right, top + height],
                 [(width - height) / 2, top, (width + height) / 2, top + height])
        result.append(bounds_check(label + "纯色图可见边界", image, config, (0, y, width, height + 2 * border),
                                   TILE, boxes[index]))
    top = margin + step + border
    result.append(swatch_check("repeat-x 只在横向连续填充", image, config,
                               [(width * f, top + dy, color) for f in (.55, .7, .83, .93)
                                for dy, color in ((4, TILE), (16, PAPER), (42, PAPER))]))
    result.append(check("纯色位图的平铺相位和 cover 采样范围", "实绘",
                        "需有特征点的非纯色源图区分相位、拉伸与裁剪", "作者位图为均匀蓝色", None))
    return result


def background_boxes(number, image, config, scale):
    width = config["contentWidth"]
    padding, border = 14 * scale, 6
    height = 13 * scale * config["overrides"]["lineHeight"] + 2 * (padding + border)
    margin = (10 if number == "28" else 12) * scale
    result = []
    for index, name in enumerate(("content-box", "padding-box", "border-box") if number == "28" else
                                 ("border-box", "padding-box", "content-box")):
        top = margin + index * (height + margin)
        if number == "28":
            inset = (border + padding, border, 0)[index]
            color = (RED, (0, 170, 0), (0, 0, 170))[index]
            result.append(bounds_check(name + "底色四边裁剪", image, config, (0, top, width, height), color,
                                       [inset, top + inset, width - inset, top + height - inset]))
            # 6px 虚线的第一个空段在 12px 后，直接查看边框下方的底色。
            result.append(swatch_check(name + "边框与作者指定底色分区", image, config,
                                       [(15, top + 2, color if index == 2 else PAPER),
                                        (8, top + 2, TILE), (width * .8, top + 10, color if inset < 10 else PAPER),
                                        (width * .8, top + 25, color)]))
        else:
            inset = (0, border, border + padding)[index]
            x, y = inset, top + inset
            # 无法用同为蓝色的边框判定整块边界，使用边框缺口内及其之外的独立点。
            probes = [(x + 10, y + 9, TILE), (x + 16, y + 16, TILE),
                      (x + 20, y + 9, PAPER), (x + 10, y + 20, PAPER)]
            if index == 0:
                probes += [(2, top + 15, TILE), (15, top + 2, TILE)]
            else:
                probes += [(x + 8, y - 2, PAPER), (x - 2, y + 9, PAPER)]
                if index == 1:
                    probes[-2:] = [(15, y - 2, PAPER), (x - 2, top + 15, PAPER)]
            result.append(swatch_check(name + "原点及 18px 图块范围", image, config, probes))
    return result


def simple_background_checks(image, config, scale):
    width = config["contentWidth"]
    margin, padding = 8 * scale, 6 * scale
    height = 17 * scale * config["overrides"]["lineHeight"] + 2 * padding
    color = (255, 238, 170)
    y = 2 * margin + height + 2
    probes = [(x, y, rgb_mix(RED, BLUE, x / width)) for x in (2, width / 4, width / 2, width * 3 / 4, width - 2)]
    return [
        bounds_check("作者纯色背景四边", image, config, (0, 0, width, margin + height + 3), color,
                     [0, margin, width, margin + height]),
        swatch_check("90deg 渐变色标及中间插值", image, config, probes, 2),
    ]


def gradient_checks(image, config, scale):
    width = config["contentWidth"]
    margin, height = 8 * scale, 56
    y1, y2, y3, y4 = margin, 2 * margin + height, 3 * margin + 2 * height, 4 * margin + 2 * height + 32
    linear = [(x, y1 + y, rgb_mix(RED, BLUE, .5 + (x - width / 2 - (y - height / 2)) / (width + height)))
              for x, y in ((.4 * width, 4), (.4 * width, 44), (.75 * width, 28), (.2 * width, 44))]
    cx, cy = width * .3, height * .3
    radius = math.hypot(width - cx, height - cy)
    radial = [(x, y2 + y, rgb_mix(GREEN, BLACK, math.hypot(x - cx, y - cy) / radius))
              for x, y in ((cx, cy), (cx, 45), (.55 * width, cy), (.85 * width, cy))]
    repeat = [(width * .6, y3 + y, BLACK if (32 - y) % 8 < 4 else PAPER) for y in range(2, 32, 4)]
    abrupt = [(width / 2 + distance, y4 + 35, RED if distance < 0 else BLUE) for distance in (-4, -1, 1, 4)]
    return [swatch_check(name, image, config, probes, tolerance) for name, probes, tolerance in (
        ("45deg 线性渐变二维方向", linear, 2), ("径向圆心与最远角的插值", radial, 2),
        ("4px 黑白条纹与 8px 周期", repeat, 0), ("50% 硬边两侧无过渡色", abrupt, 0))]


def multilayer_checks(image, config, scale):
    width, height = config["contentWidth"], 80
    top, tile = 10 * scale, width / 4
    foreground = [(x, top + y, rgb_mix(BLUE, RED, y / height))
                  for x in (width * .1, width / 2 - 2) for y in (3, 34, 65)]
    background = [(x, top + y, rgb_mix(GREEN, BLACK, ((x - (width - tile)) % tile) / tile))
                  for x in (width / 2 + 2, width * .65, width * .75 - 2, width * .75 + 2, width * .94)
                  for y in (31, 65)]
    return [
        swatch_check("不平铺的前层覆盖左半部并遮住后层", image, config, foreground, 2),
        swatch_check("右半部显出后层锚点和 25% 横向色标重复", image, config, background, 2),
        check("后层纵向平铺相位", "实绘", "需有纵向变化的图案区分平铺与伸展",
              "后层颜色仅随横坐标变化", None),
    ]


def authored_background_checks(number, image, config):
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    if number in ("28", "52"):
        return background_boxes(number, image, config, scale)
    verify = {"10": simple_background_checks, "26": gradient_checks, "27": background_image_checks,
              "29": multilayer_checks, "105": background_position_checks}
    return verify[number](image, config, scale)


def background_control_checks(number, image, config):
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    width = config["contentWidth"]
    if number == "29":
        # 背层高 80×50%=40，从顶部开始每 40px 由绿过渡到黑。前层不平铺且仍遮住左半部。
        top = 10 * scale
        back = [(width * .96, top + y, rgb_mix(GREEN, BLACK, (y % 40) / 40))
                for y in (6, 18, 30, 38, 42, 46, 58, 70, 78)]
        front = [(width * .35, top + y, rgb_mix(BLUE, RED, y / 80)) for y in (30, 42, 70)]
        return [swatch_check("纵向特征渐变按 40px 周期重启并保持相位", image, config, back, 2),
                swatch_check("派生后层仍位于不平铺前层之下", image, config, front, 2)]
    if number != "27":
        raise ValueError(f"无背景派生对照 {number}")
    # 原书四盒高度各 64，边框各 1。非对称图在水平、垂直方向均以 1/3 为分界。
    margin = 8 * scale
    step = margin + 66
    top = margin + 1
    right = width - 1
    yellow = (255, 255, 0)
    def pattern(x, y, size):
        return [(x + size * u, y + size * v, color) for u, v, color in
                ((.16, .16, RED), (.67, .16, BLUE), (.16, .67, GREEN), (.67, .67, yellow))]
    placed = pattern(right - 20, top + 44, 20) + [(right - 2, top + 62, yellow), (right - 22, top + 55, PAPER)]
    # 避开左上方原有的文字，取完整的远端瓷砖和相邻周期。
    tiled = []
    col = int((width * .84 - 1) // 12)
    for tile in (col, col + 1):
        tiled.extend(pattern(1 + tile * 12, top + step, 12))
    tiled.append((width * .88, top + step + 19, PAPER))
    # cover 采用内容宽为正方形边长，自左上裁下 64px；中下部依然是源图的上方颜色。
    cover = [(1 + (width-2)*u, top + 2*step + y, color)
             for u, color in ((.18, RED), (.66, BLUE)) for y in (30, 57)]
    contain = pattern((width-64)/2, top + 3*step, 64)
    contain.extend([(width/2 + sign * 36, top + 3*step + 42, PAPER) for sign in (-1, 1)])
    return [swatch_check(name, image, config, points) for name, points in (
        ("非对称图在右下 20px 尺寸内保持方向", placed), ("非对称图横向平铺周期与相位", tiled),
        ("cover 等比放大后裁剪源图上段", cover), ("contain 保留全部四区并在两侧留白", contain))]
