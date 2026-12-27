"""将冻结样例 96 的裁剪前字框取点，与作者轮廓及实际原文命中交叉核对。"""

from collections import Counter

from css_compatibility_mechanisms import check
from css_compatibility_paint import clip_contains
from css_hit_probe import MODES, matching_page


SHAPES = ("inset", "circle", "ellipse", "polygon")


def matches_glyph(glyph, sample):
    actual = sample["actual"]
    return (actual is not None and sample["cfiRoundTrip"] and actual["source"] == glyph["source"]
            and actual["offset"] == glyph["domStart"] and actual["cfi"] == glyph["cfi"] and bool(actual["cfi"]))


def check_shape(name, glyphs, mode, scale):
    height = 90 * scale
    origin_x = 16 * scale
    origin_y = origin_x + SHAPES.index(name) * (origin_x + height)
    counts = Counter()
    errors = []
    if sorted(g["domStart"] for g in glyphs) != list(range(len(name))):
        raise ValueError(f"{name} {mode} 裁剪前原文字形不完整")
    for glyph in glyphs:
        start = glyph["domStart"]
        if glyph["domEnd"] != start + 1 or glyph["text"] != name[start]:
            raise ValueError(f"{name} 字形与原文不符")
        left, top, right, bottom = glyph["localBounds"]
        expected = [origin_x, origin_y, origin_x + 180, origin_y + height]
        if any(abs(a - b) > .01 for a, b in zip(glyph["borderBox"], expected, strict=True)):
            raise ValueError(f"{name} 参照盒与作者位置或尺寸不符")
        if len(glyph["points"]) != 9 or len({tuple(p["point"]) for p in glyph["points"]}) != 9:
            raise ValueError(f"{name} 裁剪取点不完整")
        for sample in glyph["points"]:
            x, y = sample["point"]
            if not (left < x < right and top < y < bottom):
                raise ValueError(f"{name} 取点不在裁剪前字框内")
            # 避开轮廓上的舍入误差，内外分类不能依赖引擎返回的命中状态。
            inside = {clip_contains(name, x - origin_x + dx, y - origin_y + dy, height)
                      for dx in (-.5, 0, .5) for dy in (-.5, 0, .5)}
            if len(inside) != 1:
                continue
            visible = inside.pop()
            counts["内" if visible else "外"] += 1
            if not (matches_glyph(glyph, sample) if visible else sample["actual"] is None):
                errors.append([start, x, y])
    return check(f"{name} {mode} 裁剪内外命中", "命中", "裁内回到原字和 CFI，裁外无命中",
                 {"取点": dict(counts), "不符": len(errors), "示例": errors[:3]}, len(counts) == 2 and not errors)


def clip_hit_checks(report, case, preset, layout):
    probes = matching_page(report, case, preset, layout)["clipProbes"]
    config = layout["config"]
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    return [check_shape(name, [g for g in probes[mode] if g["source"] == [1, i, 0]], mode, scale)
            for i, name in enumerate(SHAPES) for mode in MODES]
