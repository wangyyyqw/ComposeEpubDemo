"""从作者的盒模型、分栏和定位声明推导几何断言。"""

import math
import re

from css_compatibility_mechanisms import check


def find_line(lines, prefix):
    return next((line for line in lines if line["displayText"].startswith(prefix)), None)


def x_coordinate(lines, prefix, expected):
    line = find_line(lines, prefix)
    actual = line["rect"][0] if line else None
    return check(prefix + "的正文起点", "布局", expected, actual,
                 actual is not None and math.isclose(actual, expected, abs_tol=0.5))


def size_checks(number, lines, config):
    width = config["contentWidth"]
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    if number == "14":
        return [x_coordinate(lines, "浮动右侧的文字", 120 + 10 * scale)]
    if number == "23":
        return [x_coordinate(lines, "百分比 padding", width * 0.15),
                x_coordinate(lines, "左右百分比外边距", width * 0.10),
                x_coordinate(lines, "负外边距", -10 * scale)]
    return []


def fixed_positions(number, lines, config):
    width, height = config["contentWidth"], config["contentHeight"]
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    if number == "75":
        expected = {"inset 两值": (30, 12), "inset 四值": (150, 70), "right 生效": (width - 30 - 104, 140),
                    "top/left 优先": (160, 220), "bottom 生效": (40, height - 34 - 48 * scale)}
    else:
        # 绝对定位偏移使用 CSS px，阅读设置缩放普通内外边距及作者固定高度。
        inner = 5 * scale + 3
        expected = {
            "border-box ": (24 + inner, 18 + inner),
            "right 含外": (width - 20 - 112 - 6 * scale + inner, 94 + 4 * scale + inner),
            "bottom 含外": (42 + 4 * scale + inner, height - 28 - 54 * scale - 8 * scale + inner),
        }
    result = []
    for prefix, (x, y) in expected.items():
        line = find_line(lines, prefix)
        observed = line["rect"][:2] if line else None
        result.append(check(prefix + " 绝对定位起点", "布局", [x, y], observed,
                            observed is not None and all(math.isclose(a, b, abs_tol=0.5) for a, b in zip(observed, (x, y)))))
    return result


def table_geometry(number, pages, config):
    cells = [item["rect"] for page in pages for item in page["objects"] if item["kind"] == "cell"]
    if len(cells) < 5:
        return [check("单元格几何", "布局", "至少记录五个相关单元格边界", len(cells), False)]
    first, second, third, fourth, fifth = cells[:5]
    if number == "32":
        colspan = math.isclose(first[2], third[2] + fourth[2], abs_tol=0.5)
        rowspan = math.isclose(third[3], 2 * fourth[3], abs_tol=0.5)
        return [check("跨两列表头覆盖相邻两列", "布局", third[2] + fourth[2], first[2], colspan),
                check("跨两行与单行相邻高度", "布局", fourth[3] * 2, third[3], rowspan)]
    deviation = second[0] - first[0] - first[2]
    proportion = first[2] / config["contentWidth"]
    # 指定的列宽另外受到各单元格内边距与独立边框的影响，允许约 3% 正偏差。
    return [check("固定表格独立列间隔", "布局", "列间隔至少 4px", deviation, deviation >= 4),
            check("40% 固定列比另一列窄", "布局", "列宽比例在 0.37 到 0.43，且两行一致",
                  proportion, 0.37 <= proportion <= 0.43 and math.isclose(first[2], third[2], abs_tol=0.5))]


def columns_geometry(lines):
    labels = ("两列布局：", "三列布局：", "带分隔线的两列：")
    groups = {}
    for line in lines:
        text = line["displayText"]
        label = next((label for label in labels if text.startswith(label)), "")
        if label:
            positions = groups.setdefault(label, set())
        if groups:
            positions.add(round(line["rect"][0], 1))
    actual = [len(groups.get(label, [])) for label in labels[:2]]
    return [check("作者指定两列及三列", "布局", [2, 3], actual, actual == [2, 3])]


def punctuation_geometry(lines, width):
    control = next((index for index, item in enumerate(lines)
                    if item["displayText"].startswith("默认不悬挂对照")), None)
    if control is None:
        return [check("悬挂及普通段落边界", "布局", "定位对照段", None, False)]
    extends = [item for item in lines[:control] if item["rect"][0] + item["rect"][2] > width + 0.5]
    clipped = [item for item in lines[control:] if item["rect"][0] + item["rect"][2] > width + 0.5]
    return [check("只有允许悬挂的段落可越过右边界", "布局", "至少一处标点越过正文边界；对照段 0 处",
                  {"悬挂行": [item["displayText"] for item in extends], "普通行": len(clipped)},
                  bool(extends) and not clipped and all(item["displayText"].endswith(("。", "」")) for item in extends))]


def dropped_initial(lines):
    first = find_line(lines, "首")
    after = next((index for index, line in enumerate(lines) if line["displayText"].startswith("字下沉")), None)
    if first is None or after is None or after + 3 >= len(lines):
        return [check("下沉首字单独占据三行", "布局", "首字与后三行可测", None, False)]
    block = lines[after:after + 4]
    right = first["rect"][0] + first["rect"][2]
    shifts = [line["rect"][0] for line in block]
    return [check("下沉首字及三行绕排", "布局", "首字高度约三行，第四行回到左边界",
                  {"首字高度": first["rect"][3], "后四行起点": shifts},
                  math.isclose(first["rect"][3], 3 * block[0]["rect"][3], abs_tol=1)
                  and all(x >= right for x in shifts[:3]) and shifts[3] < shifts[2])]


def text_geometry(number, lines):
    if number == "71":
        widths = [line["rect"][2] for line in lines if re.sub(r"\s+", "", line["displayText"]) == "abc"]
        return [check("tab-size 8 的制表结果更宽", "布局", "第二行更宽", widths,
                      len(widths) == 2 and widths[1] > widths[0])]
    if number == "89":
        widths = [line["rect"][2] for line in lines if line["displayText"] == "AVATAR To."]
        return [check("同文案正常与关闭字偶距对照", "布局", "正常字偶布局更紧", widths,
                      len(widths) == 2 and widths[0] < widths[1])]
    if number == "95":
        first, second = (find_line(lines, prefix) for prefix in ("默认字偶距", "关闭字偶距"))
        same = [line["displayText"][5:] for line in (first, second) if line]
        return [check("同字号和同长度前缀下关闭 kern 影响拟合文本", "布局", "开启默认字偶距时首行容纳更多",
                      same, len(same) == 2 and len(same[0]) > len(same[1]))]
    return []


def font_and_spacing(number, lines, config):
    if number == "56":
        trimmed = [
            {"text": line["displayText"][start:end], "spacing": span["style"]["letterSpacing"]}
            for line in lines
            for span in line["layoutSpans"] if (span["style"].get("letterSpacing") or 0) < 0
            for start, end in [span["displayRange"]]
        ]
        return [check("相邻标点在实际测量跨度应用压缩", "布局", "至少一个右引号带负间距",
                      trimmed, any(item["text"] == "」" for item in trimmed))]
    if number == "80":
        large, small = (next((line for line in lines if label in line["displayText"]), None) for label in ("放大", "缩小"))
        sizes = [line["style"].get("usedFontSize") if line else None for line in (large, small)]
        return [check("font-size-adjust 的 1 与 0.5 维持字号倍率", "布局", "大/小有效字号比为 2",
                      sizes, all(sizes) and math.isclose(sizes[0], 2 * sizes[1], abs_tol=0.25))]
    if number == "81":
        line = find_line(lines, "行内字号")
        actual = [run["style"].get("usedFontSize") for run in line["runs"]] if line else []
        scale = config["overrides"]["fontSize"] / config["baseFontSize"]
        sizes = [22 * scale, 18 * scale]
        return [check("大小写对照中作者行内字号仍可区分", "布局", sizes, actual,
                      all(any(size is not None and math.isclose(expected, size, abs_tol=0.25) for size in actual)
                          for expected in sizes))]
    return []


def geometry_checks(number, pages, config):
    lines = [line for page in pages for line in page["lines"]]
    if number in {"75", "76"}:
        return fixed_positions(number, lines, config)
    if number in {"32", "33"}:
        return table_geometry(number, pages, config)
    if number == "34":
        return columns_geometry(lines)
    if number == "44":
        return punctuation_geometry(lines, config["contentWidth"])
    if number == "45":
        return dropped_initial(lines)
    return size_checks(number, lines, config) + text_geometry(number, lines) + font_and_spacing(number, lines, config)
