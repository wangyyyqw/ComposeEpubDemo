"""用作者样例的特征和明确对照定义独立断言。"""

import math
import re


STYLE_RULES = {
    "01": [("字号与行高对照", "lineHeight", "字号乘以 1.6", "height_ratio", 1.6)],
    "02": [("字距", "letterSpacing", "作者 2px", "scale", 2), ("词距", "wordSpacing", "作者 8px", "scale", 8)],
    "03": [("居中一行", "textAlign", "center", "equals", "center"), ("右对齐一行", "textAlign", "right", "equals", "right")],
    "04": [("下划线", "textDecoration", "underline", "contains", "underline"),
           ("删除线", "textDecoration", "line-through", "contains", "lineThrough"),
           ("上划线", "textDecoration", "overline", "contains", "overline")],
    "06": [("pre    ", "whiteSpace", "保留 pre", "equals", "pre"), ("nowrap ", "whiteSpace", "nowrap", "equals", "nowrap"),
           ("pre-wrap    ", "whiteSpace", "保留 pre-wrap", "equals", "preWrap")],
    "07": [("字重 300", "fontWeight", "300", "equals", 300), ("字重 700", "fontWeight", "700", "equals", 700),
           ("字重 900", "fontWeight", "900", "equals", 900), ("斜体", "fontStyle", "italic", "equals", "italic")],
    "09": [("盒模型", "padding", "左右 16px、上下 8px", "vector", [16, 8, 16, 8])],
    "16": [("三字符缩进", "textIndent", "三个有效 em", "height_ratio", 3)],
    "18": [("inter-word", "textJustify", "采用词间分配", "equals", "interWord"),
           ("inter-character", "textJustify", "采用字符间分配", "equals", "interCharacter")],
    "22": [("max-width 180", "rect", "文字行宽度不超过作者 max-width", "line_limit", 180)],
    "35": [("竖排从右向左", "writingMode", "vertical-rl", "equals", "verticalRl"),
           ("竖排从左向右", "writingMode", "vertical-lr", "equals", "verticalLr"),
           ("横排对照", "writingMode", "horizontal-tb", "equals", "horizontalTb")],
    "39": [("15px", "fontSize", "作者 15px", "scale", 15),
           ("11pt", "fontSize", "11pt 等于 44/3px", "scale", 44 / 3),
           ("line-height: 150%", "lineHeight", "当前采集启用的阅读行高作用于该段", "reader_height", None)],
    "46": [("margin-top 24px", "margin", "作者上边距 24px", "side", (1, 24)),
           ("margin-bottom 30px", "margin", "作者下边距 30px", "side", (3, 30)),
           ("margin-top -8px", "margin", "作者负上边距 -8px", "side", (1, -8))],
    "47": [("padding-right 40px", "padding", "作者右内边距 40px", "side", (2, 40)),
           ("padding-bottom 26px", "padding", "作者下内边距 26px", "side", (3, 26))],
    "55": [("下划线", "textDecoration", "underline", "contains", "underline")],
    "58": [("font 简写：700", "fontWeight", "简写写入字重 700", "equals", 700),
           ("font 简写：italic", "fontStyle", "简写写入斜体", "equals", "italic")],
    "98": [("唯一段", "backgroundArgb", "仅匹配子节点底色 #f1dfb5", "equals", 0xFFF1DFB5),
           ("第四段", "fontSize", "section 前的倒数第二个元素采用 22px", "scale", 22)],
    "99": [("不带属性", "backgroundArgb", "命中属性否定背景 #e9dfba", "equals", 0xFFE9DFBA),
           ("带跳过属性", "backgroundArgb", "未命中否定选择器", "equals", 0)],
    "113": [("（作者在祖先", "textAlign", "继承作者左对齐", "equals", "left"),
            ("（关闭挤压", "textAlign", "保留作者右对齐", "equals", "right")],
    "114": [("背景当前色", "backgroundArgb", "背景简写采用当前颜色 #234567", "equals", 0xFF234567),
            ("背景简写清除", "backgroundArgb", "背景简写采用 #cceebb", "equals", 0xFFCCEEBB),
            ("装饰简写重置", "textDecoration", "重置后仅有 underline", "equals", "underline")],
    "116": [("text-decoration-line", "textDecoration", "underline", "contains", "underline"),
            ("overline", "textDecoration", "overline", "contains", "overline")],
}

OBJECT_RULES = {
    "53": ("inlineBox", 1, "行内块以独立盒参与行测量"),
    "77": ("ruby", 4, "四个作者注音标签各产生注音对象"),
    "103": ("inlineBox", 2, "多组嵌套行内盒生成独立对象"),
    "104": ("inlineBox", 2, "两个着重号对照生成行内承载对象"),
    "106": ("inlineBox", 3, "三个行内块均参与布局"),
    "107": ("inlineBox", 3, "不同长度的评级各生成可定位的行内盒"),
    "108": ("inlineBox", 4, "保留四个外层行内盒的定位对象"),
}

FIRST_LINE_PAIRS = {
    "38": [("clear: both", "两侧都有浮动", "清除双向浮动后正文回到更靠左起点", "left_y")],
    "86": [("底部标题", "甲", "底部标题位于数据行之后", "later_y"),
           ("顶部标题", "一", "顶部标题位于数据行之前", "earlier_y")],
    "97": [("普通正文位于", "position: sticky", "静态布局中后续段仍排在 sticky 元素后", "later_y")],
    "112": [("右对齐的小字号", "左对齐的小字号", "右对齐图注起点靠右", "later_x")],
}

IMAGE_RULES = {
    "72": (1, "object-fit 对照位图已解码，裁切方向另需几何检查"),
    "88": (1, "比例对照位图已解码，实际框宽高另需检查"),
    "109": (1, "浮动图注依赖的位图已解码"),
    "110": (1, "参与行基线的内嵌图片已解码"),
}

PENDING = {
    "10": ("实绘", "纯底色与各渐变色标的取样坐标"),
    "13": ("实绘", "阴影偏移、模糊边缘和叠加透明度"),
    "14": ("布局", "浮动外框、溢出裁剪和绕排同时对齐"),
    "15": ("布局", "小型大写字形映射及拉伸前后的自然字宽"),
    "19": ("实绘", "着重号形态、颜色及位于行上或行下"),
    "20": ("布局", "自动断词词典及软连字符来源另需验证"),
    "21": ("布局", "外框、内容框和边框应分别验证"),
    "23": ("布局", "百分比垂直边距按包含块宽度折算"),
    "24": ("实绘", "四角圆角裁剪路径"),
    "25": ("实绘", "实线、点线、虚线、双线边框拓扑"),
    "26": ("实绘", "渐变方向与色标相对位置"),
    "27": ("实绘", "背景重复间距、目标平铺尺寸和相位"),
    "28": ("实绘", "背景裁剪及原点所选的不同盒"),
    "29": ("实绘", "多层背景绘制次序及遮挡区域"),
    "32": ("布局", "跨行和跨列网格的准确列边界"),
    "33": ("布局", "定宽和自动列的宽度分配"),
    "34": ("布局", "分栏数量、自动填充与列间距"),
    "36": ("实绘与命中", "变换前后边界及逆向命中"),
    "39": ("布局", "另用无阅读覆盖的配置核对作者 150% 行高"),
    "37": ("实绘", "滤镜取样值和滤镜后透明度"),
    "48": ("实绘", "只在上、右两侧绘制对应颜色和线型"),
    "49": ("实绘", "只在下、左两侧绘制对应颜色和线型"),
    "50": ("实绘", "上侧两个角的各自圆角裁剪"),
    "51": ("实绘", "下侧两个角的各自圆角裁剪"),
    "52": ("实绘", "背景原点相对于不同盒边界"),
    "54": ("实绘", "隐藏占位仍参与布局且对应区域无墨迹"),
    "56": ("布局", "全角标点及中西文自动间距的字符框"),
    "57": ("实绘", "着重号长属性的各标记形状"),
    "60": ("实绘", "出血边界超出正文区但仍受纸面裁剪"),
    "63": ("实绘", "分栏间分隔线的数量、颜色和线型"),
    "68": ("命中", "叠放区域的前景对象命中"),
    "69": ("实绘", "百分比圆角分别依赖盒宽和盒高"),
    "70": ("实绘", "立体边框不同侧的明暗关系"),
    "71": ("布局与实绘", "制表位、严格行首规则和混合色"),
    "73": ("实绘", "仅纵向裁剪与显式纵向可见的像素差"),
    "74": ("实绘", "轮廓在元素边框外且不占布局空间"),
    "76": ("布局", "边框外框最终宽度仍需实测"),
    "79": ("实绘", "私有滤镜与变换别名的实际画序"),
    "80": ("布局", "字面大小调整后的 x-height 和实际行宽"),
    "81": ("布局", "小型大写与常规字体的字形投影"),
    "82": ("实绘", "纯色固定背景不可区分位置，需滚动或翻页对照"),
    "83": ("实绘", "背景滤镜只处理已绘制的背板"),
    "89": ("布局", "字偶调整需要测量相同字体的字形间距"),
    "94": ("布局", "无正文的弹性子盒最终宽度和比例"),
    "95": ("布局", "字体特性配置传给字形布局及其宽度影响"),
    "96": ("实绘与命中", "裁剪内外的像素可见性和命中区域"),
    "100": ("实绘", "内置着重号标记字形与默认位置逐类取样"),
    "102": ("实绘", "同一行的着重号颜色和位置随行内范围变化"),
    "105": ("实绘", "背景定位关键字选取的对齐边和偏移"),
    "111": ("实绘", "分隔线各组的线型、颜色和无边框对照"),
    "117": ("布局与实绘", "逻辑尺寸与四侧边框分别对应作者声明"),
}


def check(name, layer, expected, observed, passed):
    return {"name": name, "layer": layer, "expected": expected, "observed": observed,
            "status": "通过" if passed is True else "失败" if passed is False else "未验证"}


def line_style_assertion(rule, lines, config):
    prefix, key, expectation, operator, value = rule
    line = next((item for item in lines if item["displayText"].startswith(prefix)), None)
    actual = line.get(key, line["style"].get(key)) if line else None
    if actual is None:
        return check(prefix + " " + key, "布局与级联", expectation, None, None)
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    if operator == "height_ratio":
        passed = math.isclose(actual, line["style"]["fontSize"] * value, abs_tol=0.45)
    elif operator == "reader_height":
        ratio = config["overrides"]["lineHeight"]
        passed = math.isclose(actual, line["style"]["fontSize"] * ratio, abs_tol=0.45) if ratio else None
    elif operator == "scale":
        passed = math.isclose(actual, value * scale, abs_tol=0.45)
    elif operator == "vector":
        passed = len(actual) == len(value) and all(math.isclose(a, b * scale, abs_tol=0.45) for a, b in zip(actual, value))
    elif operator == "side":
        passed = math.isclose(actual[value[0]], value[1] * scale, abs_tol=0.45)
    elif operator == "line_limit":
        passed = actual[2] <= value + 0.5
    elif operator == "contains":
        passed = str(value).lower().replace("-", "") in str(actual).lower().replace("-", "")
    else:
        passed = actual == value
    return check(prefix + " " + key, "布局与级联", expectation, actual, passed)


def line_relation(rule, lines):
    left, right, expected, direction = rule
    a, b = (next((line["rect"] for line in lines if line["displayText"].startswith(prefix)), None)
            for prefix in (left, right))
    if a is None or b is None:
        return check(left + " / " + right, "布局", expected, [a, b], None)
    relations = {"later_y": a[1] > b[1], "earlier_y": a[1] < b[1], "later_x": a[0] > b[0],
                 "left_y": a[0] < b[0] and a[1] > b[1], "right_edge": a[0] + a[2] > b[0] + b[2]}
    return check(left + " / " + right, "布局", expected, [a, b], relations[direction])


def rendered_text(pages):
    return "".join(re.sub(r"\s+", "", line["displayText"]) for page in pages for line in page["lines"])


def text_mechanism(number, pages):
    text = rendered_text(pages)
    lines = [line for page in pages for line in page["lines"]]
    generated = [item["text"] for line in lines for item in line["generated"]]
    if number == "05":
        offsets = [span["style"].get("baselineShiftMultiplier") for line in lines for span in line["layoutSpans"]]
        return [check("上下标同时改动基线", "布局", "至少有正偏移、负偏移各一处", offsets,
                      any(value and value > 0 for value in offsets) and any(value and value < 0 for value in offsets))]
    if number == "08":
        letters = ("UPPERCASEHELLOWORLD", "lowercasehelloworld", "CapitalizeHelloWorld")
        return [check("大小写转换进入显示串", "布局", phrase, phrase in text, phrase in text) for phrase in letters]
    if number in {"11", "30", "31"}:
        return [check("列表生成独立标记", "布局", "至少两个作者列表条目产生标记记录",
                      generated, len(generated) >= 2)]
    if number == "20":
        expected = "外层引用「内层引用『第三层』结束」继续正文"
        start = text.find("外层引用")
        quote = text[start:start + len(expected)] if start >= 0 else ""
        return [check("嵌套 q 呈现两级作者引号", "布局", expected, quote, quote == expected)]
    if number in {"62", "78"}:
        return [check("伪元素生成字串并独立记录", "布局", "页面行含有 CSS 生成内容",
                      generated, bool(generated))]
    return []


def last_line_alignment(lines, config):
    # 后两句各在其段尾，作者分别指定末行居中与靠右。
    matches = [next((line["rect"] for line in lines if line["displayText"].endswith(suffix)), None)
               for suffix in ("贴着左边界。", "末行对齐。")]
    center, right = matches
    width = config["contentWidth"]
    passed = None if not center or not right else (abs(center[0] * 2 + center[2] - width) <= 0.5
                                                    and abs(right[0] + right[2] - width) <= 0.5)
    return check("比较两段真实末行", "布局", "第一段末行居中、第二段末行右端靠正文边缘", matches, passed)


def table_mechanism(number, lines):
    if number != "12":
        return []
    row = [line["rect"][0] for label in ("名称", "数量", "说明")
           for line in lines if line["displayText"] == label]
    return [check("三表头单元格按列分布", "布局", "三个表头 x 坐标分别递增",
                  row, len(row) == 3 and row[0] < row[1] < row[2])]


def flex_mechanism(number, lines):
    if number not in {"90", "91", "92"}:
        return []
    first, second = ("甲乙", "丙丁") if number == "90" else ("甲", "乙")
    a, b = (next((line["rect"] for line in lines if line["displayText"] == text), None) for text in (first, second))
    if number == "90":
        return [check("两行不同的弹性主轴位置", "布局", "flex-end 后一行文字比 space-between 行更靠右",
                      [a, b], None if a is None or b is None else b[0] > a[0] and b[1] > a[1])]
    return [check("弹性子项按行顺序布局", "布局", "第二项 x 在第一项右侧且二者属于同一行",
                  [a, b], None if a is None or b is None else b[0] > a[0] and abs(a[1] - b[1]) < 2)]


def checks_for_case(number, pages, config):
    lines = [line for page in pages for line in page["lines"]]
    results = [line_style_assertion(rule, lines, config) for rule in STYLE_RULES.get(number, [])]
    results.extend(line_relation(rule, lines) for rule in FIRST_LINE_PAIRS.get(number, []))
    if number in OBJECT_RULES:
        kind, count, expectation = OBJECT_RULES[number]
        objects = [item for page in pages for item in page["objects"] if item["kind"] == kind and item.get("cfi")]
        results.append(check("对象独立布局与定位字段", "布局", expectation, len(objects), len(objects) >= count))
    if number in IMAGE_RULES:
        count, expectation = IMAGE_RULES[number]
        decoded = sum(image.get("decoded") is True for page in pages for image in page["images"])
        results.append(check("位图解码", "资源", expectation, decoded, decoded >= count))
    if number == "17":
        results.append(last_line_alignment(lines, config))
    results.extend(text_mechanism(number, pages))
    results.extend(table_mechanism(number, lines))
    results.extend(flex_mechanism(number, lines))
    if number in PENDING:
        layer, expectation = PENDING[number]
        results.append(check("专属行为证据", layer, expectation, None, None))
    return results


# 颜色来自各作者样例的 CSS。只验证页面上有相应颜色，额外的边界、线型和画序通过单列断言。
PAINT_SWATCHES = {
    "10": ("ffeeaa",), "19": ("cc0000",), "57": ("0066cc",), "13": ("f5f5f5", "ff0000"), "24": ("cce5ff", "3366cc"),
    "25": ("3366cc",), "26": ("ff0000", "0000ff"), "28": ("ff0000", "00aa00", "0000aa"),
    "36": ("cce5ff", "ffe0e0", "e0ffe0"), "48": ("3366cc", "cc3366"), "49": ("3366cc", "cc3366"),
    "50": ("3366cc",), "51": ("cc3366",), "63": ("cc0000", "3366cc", "009900"), "69": ("cc3366",),
    "74": ("c0392b", "145c3a"), "96": ("d94a3d", "2f7f78", "d7a83f", "4569a8"),
    "100": ("cc0000", "0066cc"), "102": ("cc0000", "0066cc", "008000"), "111": ("304598", "008000", "cc0000"),
    "117": ("336699", "996633"),
}


def screenshot_color_count(image, color, limit=8):
    _, _, channels, rows = image
    color = bytes.fromhex(color)
    if channels not in (3, 4):
        return 0
    if channels == 4:
        color += b"\xff"
    total = 0
    for row in rows:
        start = 0
        while (index := row.find(color, start)) != -1:
            start = index + 1
            if index % channels == 0:
                total += 1
                if total >= limit:
                    return total
    return total


def paint_swatches(number, pages, directory, decode):
    colors = PAINT_SWATCHES[number]
    counts = dict.fromkeys(colors, 0)
    for page in pages:
        image = decode((directory / page["png"]).read_bytes())
        for color in colors:
            if counts[color] < 8:
                counts[color] += screenshot_color_count(image, color)
        if all(count >= 8 for count in counts.values()):
            break
    return [check("页面出现作者指定色 #" + color, "实绘", "至少 8 个真实绘制像素",
                  counts[color], counts[color] >= 8) for color in colors]
