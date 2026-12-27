"""由作者文本和像素证据核对标点挤压、制表位与断行。"""

from itertools import groupby
import math

from css_compatibility_backgrounds import swatch_check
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


def hyphen_control_checks(image, config, page):
    lines = page["lines"]
    texts = [line["displayText"] for line in lines]
    expected = ["hy", "phen", "ation", "hy\u00ad", "phen\u00ad", "ation", "hyphenation\u00ad", "hyphenation"]
    if texts != expected:
        return [check("英文自动断词与显式软连字符的断点", "布局", expected, texts, False)]
    # 独立按四个文本节点累加 UTF-16，自动补尾不消耗原文，显式软连字符占一个码元。
    positions = []
    chapter_start = 0
    for node, boundaries in ((2, [0, 2, 6, 11]), (4, [0, 3, 8, 13]), (6, [0, 12]), (8, [0, 11])):
        prefix = f"epubcfi(/6/2!/4/{node}/1:"
        for start, end in zip(boundaries, boundaries[1:]):
            positions.append(([[chapter_start + start, chapter_start + end]], f"{prefix}{start})", f"{prefix}{end})"))
        chapter_start += boundaries[-1]
    actual = [(line["sourceRanges"], line["startCfi"], line["endCfi"]) for line in lines]
    widths = [line["rect"][2] for line in lines]
    same = all(abs(widths[a] - widths[b]) < .02 for a, b in ((0, 3), (1, 4), (2, 5), (6, 7)))
    em = 17 * config["overrides"]["fontSize"] / config["baseFontSize"]
    tails = []
    for index in (0, 1, 3, 4):
        region = (widths[index] - .8 * em, lines[index]["baseline"] - em, .6 * em, em)
        mask = ink_mask(image, config, region)
        tails.append((len({x for x, _ in mask}), len({y for _, y in mask})))
    return [
        check("英文词典断点 2、6 与手动断词的行宽及段尾软连字符", "布局", expected, texts,
              same and [line["hardBreak"] for line in lines[:3]] == [True, True, False]),
        check("显式软连字符占用来源，自动补尾不改 CFI", "原文", positions, actual, positions == actual),
        check("自动与手动四处断词尾部均绘制横线", "实绘", "墨迹宽大于高度的三倍", tails,
              all(w > h * 3 > 0 for w, h in tails)),
    ]


def control_56_checks(config, page):
    lines = page["lines"]
    texts = [line["displayText"] for line in lines]
    expected = ["中A文1字」、甲"] * 3 + ["「甲乙」、"] * 2
    if texts != expected:
        return [check("定位三种间距组合与两组行界标点", "布局", expected, texts, False)]
    em = 17 * config["overrides"]["fontSize"] / config["baseFontSize"]
    widths = [line["rect"][2] for line in lines]
    # 组合样例在四个中西文边界各增加 1/8 em，闭标点对减去半个 em。
    spans = [[effective_spacing(line, i) for i in range(len(text))]
             for line, text in zip(lines, texts)]
    plain = [0] * 8
    trim = [0] * 5 + [-em / 2, 0, 0]
    auto = [em / 8] * 4 + plain[4:]
    expected_mixed = [trim, auto, auto[:4] + trim[4:]]
    delta = [widths[2] - widths[0], widths[1] - widths[2]]
    edge = [[0] * 5, [0, 0, 0, -em / 2, 0]]
    return [
        check("无空格中西文边界与相邻闭标点叠加", "布局", expected_mixed, spans[:3], spans[:3] == expected_mixed),
        check("组合行宽相对单独挤压和自动间距的增减", "布局", [em / 2] * 2, delta,
              all(abs(d - em / 2) < .02 for d in delta)),
        check("行首孤立开标点保留全宽，行尾闭标点对压缩半字", "布局", edge, spans[3:],
              spans[3:] == edge and abs(widths[3] - 5 * em) < .02 and abs(widths[4] - 4.5 * em) < .02),
    ]


def control_71(body, css):
    # CSS Text 3 §5.3：中日文 normal 可在 U+301C 前断行，strict 禁止。
    if body.count('class="strict"') != 1 or body.count('class="blend"') != 1:
        raise ValueError("缺少冻结样例的严格断行段或混合盒")
    panels = "".join(f'<p>禁则对照{label}</p><p lang="zh" class="wrap71 {mode}">甲乙〜丁</p>'
                     for label, mode in (("常规", "normal71"), ("严格", "strict")))
    panels += ('<div class="back71"><div class="blend normal71">常规色块</div>'
               '<div class="blend">相乘色块</div></div>')
    return body + panels, css + (
        " .wrap71 { width:42px; margin:0; font-size:17px; text-align:left; }"
        " .wrap71.normal71 { line-break:normal; } .back71 { background:#c08040; }"
        " .blend.normal71 { mix-blend-mode:normal; }")


def control_71_checks(image, config, page):
    lines = page["lines"]
    labels = ["禁则对照常规", "禁则对照严格", "常规色块", "相乘色块"]
    indexes = [[i for i, line in enumerate(lines) if line["displayText"] == label] for label in labels]
    if not all(len(found) == 1 for found in indexes):
        return [check("定位同宽断行与非白背景对照", "布局", labels, indexes, False)]
    normal, strict, plain, mixed = [found[0] for found in indexes]
    conventional = [line["displayText"] for line in lines[normal+1:strict]]
    protected = [line["displayText"] for line in lines[strict+1:plain]]
    source = "甲乙〜丁"
    different = (len(conventional) >= 2 and conventional[0] == "甲乙" and conventional[1].startswith("〜")
                 and len(protected) >= 2 and protected[0] == "甲" and protected[1].startswith("乙〜"))
    result = [check("同宽中文在 U+301C 前的 normal 与 strict 断点", "布局",
                    "两段原文完整，常规第二行以波浪线开头，严格将乙和波浪线一同后移",
                    {"常规": conventional, "严格": protected},
                    "".join(conventional) == "".join(protected) == source and different)]
    # 两个派生盒都复用作者的 200px 红色前景；同时在同高度、盒外读取共同底色。
    base = (192, 128, 64)
    probes = []
    for index, color in ((plain, (255, 0, 0)), (mixed, (base[0], 0, 0))):
        x, y, _, h = lines[index]["rect"]
        probes.extend([(x + 150, y + h/2, color), (config["contentWidth"] - 3, y + h/2, base)])
    result.append(swatch_check("有色底上的纯红 multiply 与 normal", image, config, probes))
    return result
