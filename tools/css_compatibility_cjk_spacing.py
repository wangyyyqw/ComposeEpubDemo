"""由作者文本和像素证据核对标点挤压、制表位与断行。"""

from itertools import groupby
import math

from css_compatibility_mechanisms import check
from css_compatibility_paint import color_bounds, physical_rect

CASES = {"56", "71"}


def effective_spacing(line, index):
    values = (span["style"].get("letterSpacing") for span in line["layoutSpans"]
              if span["displayRange"][0] <= index < span["displayRange"][1])
    return next((value for value in reversed(list(values)) if value is not None), 0)


def ink_mask(image, config, rect):
    _, _, channels, rows = image
    x0, y0, x1, y1 = physical_rect(image, config, rect)
    return {(x - x0, y - y0) for y in range(y0, y1) for x in range(x0, x1)
            if max(rows[y][x * channels:x * channels + 3]) <= 90}


def similarity(first, second):
    union = first | second
    return len(first & second) / len(union) if union else 0


def trim_checks(image, config, chapter):
    lines = chapter["pages"][0]["lines"]
    line = next((item for item in lines if item["displayText"].startswith("号」、括号")), None)
    if line is None:
        return [check("定位重复基字与相邻闭标点", "布局", "找到号」、括号", None, False)]
    em = 17 * config["overrides"]["fontSize"] / config["baseFontSize"]
    closing = effective_spacing(line, 1)
    # 两个「号」之间四个全角字，闭标点应少半个 em，其余附加量由采集的两端对齐 span 给出。
    normal = 4 * em + sum(effective_spacing(line, i) for i in (0, 2, 3))
    trimmed = normal - em / 2
    left = line["rect"][0] + 1
    y = line["baseline"] - em
    first = ink_mask(image, config, (left, y, em - 2, em * 1.17))
    trimmed_ink = ink_mask(image, config, (left + trimmed, y, em - 2, em * 1.17))
    normal_ink = ink_mask(image, config, (left + normal, y, em - 2, em * 1.17))
    after, before = similarity(first, trimmed_ink), similarity(first, normal_ink)
    return [
        check("相邻闭标点只压缩先出现的右引号", "布局", [-em / 2, "后一个闭标点无负字距"],
              [closing, effective_spacing(line, 2)],
              math.isclose(closing, -em / 2, rel_tol=0, abs_tol=.02) and effective_spacing(line, 2) >= 0),
        check("重复基字的实绘位移符合半字宽压缩", "实绘", {"位移": trimmed, "未压缩位移": normal},
              {"压缩位置掩模交并比": after, "未压缩位置掩模交并比": before},
              after >= .65 and after - before >= .25),
        check("中西文自动间距及其与标点压缩的叠加", "布局", "需无遮挡的汉字与西文连续边界",
              "作者例文在相关边界使用显式空格或标点，无法量出自动插入字距", None),
        check("行首尾标点压缩", "布局", "需触发紧贴行界且能与保留全角宽度区分的对照",
              "本例证实相邻标点压缩", None),
    ]


def ink_starts(image, config, line):
    x, _, width, _ = line["rect"]
    _, _, _, inset = config["insets"]
    font = line["style"]["fontSize"]
    band = (x, line["baseline"] - font, width, font * 1.17)
    x0 = physical_rect(image, config, band)[0]
    ink = sorted({a for a, _ in ink_mask(image, config, band)})
    return [(x0 + next(group)[1]) / config["dpr"] - inset
            for _, group in groupby(enumerate(ink), lambda pair: pair[1] - pair[0])]


def tab_checks(image, config, chapter):
    lines = chapter["pages"][0]["lines"]
    tabs = [line for line in lines if "".join(line["displayText"].split()) == "abc"]
    if len(tabs) != 2:
        return [check("定位两个制表对照行", "布局", "两行 abc", len(tabs), False)]
    starts = [ink_starts(image, config, line) for line in tabs]
    widths = [line["rect"][2] for line in tabs]
    source = chapter["sourceText"]
    spans = [line["sourceRanges"] for line in tabs]
    original = ["".join(source[a:b] for a, b in ranges) for ranges in spans]
    result = [check("制表扩展保留原文制表符", "原文", ["a	b	c"] * 2, original, original == ["a	b	c"] * 2)]
    if any(len(row) != 3 for row in starts):
        return result + [check("定位三个拉丁字符的可见字形", "实绘", "每行三个独立字形", starts, False)]
    a, b, c = (right - left for left, right in zip(*starts))
    delta = widths[1] - widths[0]
    tolerance = 1 / config["dpr"] + 1e-3
    result.append(check("制表间隔增量在两个制表符处依次累加", "实绘",
                        {"a": 0, "b": delta / 2, "c": delta}, {"a": a, "b": b, "c": c},
                        delta > 0 and abs(a) <= tolerance and abs(b - delta / 2) <= tolerance and abs(c - delta) <= tolerance))
    return result


def line_break_checks(lines):
    first = next((i for i, line in enumerate(lines) if line["displayText"].startswith("严格断行")), -1)
    second = next((i for i, line in enumerate(lines) if line["displayText"].startswith("任意断行")), -1)
    last = next((i for i, line in enumerate(lines) if line["displayText"].startswith("multiply")), -1)
    if not 0 <= first < second < last:
        return [check("定位两种断行样例", "布局", "严格与任意断行的段落", None, False)]
    strict = [line["displayText"][:1] for line in lines[first:second]]
    fragments = [line["displayText"].replace("​", "") for line in lines[second:last]]
    fragments[0] = fragments[0].removeprefix("任意断行：")
    token = "abcdefghijklmnopqrstuvwxyz0123456789"
    return [
        check("严格断行的换行后行首无禁排标点", "布局", "续行以非禁排标点开头", strict,
              len(strict) >= 2 and all(char and char not in "、。，；：？！）］｝〉》」』】" for char in strict[1:])),
        check("任意断行在完整不可分词内部发生", "布局", token, fragments,
              len(fragments) >= 2 and all(fragments) and "".join(fragments) == token),
        check("严格断行比常规断行更严格的边界", "布局", "需在相同宽度出现分歧的行首禁则对照",
              "本例常规断行也可能避开同一行首标点", None),
    ]


def blend_checks(image, config, lines):
    line = next((item for item in lines if item["displayText"].startswith("multiply")), None)
    if line is None:
        return [check("定位混合盒", "布局", "作者背景色及绘制位置", None, False)]
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    padding = 8 * scale
    x = padding
    y = line["rect"][1] - padding
    width, height = 200 + 2 * padding, line["rect"][3] + 2 * padding
    rect = (0, max(0, y - padding), config["contentWidth"], height + 2 * padding)
    bounds = color_bounds(image, config, rect, (255, 0, 0))
    expected = [x, y, x + width, y + height]
    return [
        check("混合盒在白纸上绘制作者红色及声明尺寸", "实绘", expected, bounds,
              bounds is not None and all(abs(a - b) <= 1 / config["dpr"] + 1e-3 for a, b in zip(bounds, expected))),
        check("multiply 的实际颜色混合", "实绘", "需与非白底色重叠并和 normal 对照",
              "白底上的纯红在两种模式下同色", None),
    ]


def authored_cjk_spacing_checks(number, image, config, chapter):
    if number == "56":
        return trim_checks(image, config, chapter)
    lines = chapter["pages"][0]["lines"]
    return tab_checks(image, config, chapter) + line_break_checks(lines) + blend_checks(image, config, lines)
