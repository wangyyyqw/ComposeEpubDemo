"""生成普通块与跨页行内装饰的可重放组合夹具。"""

from itertools import combinations, product
from random import Random


WIDTH_FACTORS = {
    "宽度": ("72px", "50%", "9em", "9rem", "calc(100% - 2em)"),
    "字号来源": ("inherit", "24px"),
    "父宽": ("190px", "290px"),
    "内边距": ("0", "9px"),
    "左右外边距": ("auto", "4px"),
    "盒模型": ("content-box", "border-box"),
    "层数": (1, 2),
    "阅读预设": ("default", "snapshot"),
}
PAINT_FACTORS = {
    "跨页": (False, True),
    "行内底色": (False, True),
    "变换": (False, True),
}
WIDTH_INTERACTION = ("宽度", "字号来源", "左右外边距")


def coverage_plan(factors, additional, seed):
    names = tuple(factors)
    axes = tuple(combinations(names, 2)) + (additional,)
    indexes = [tuple(names.index(key) for key in group) for group in axes]
    possibilities = list(product(*factors.values()))
    Random(seed).shuffle(possibilities)
    candidates = [(values, {(group, tuple(values[index] for index in group)) for group in indexes})
                  for values in possibilities]
    remaining = set().union(*(coverage for _, coverage in candidates))
    required = len(remaining)
    chosen = []
    while remaining:
        values, coverage = max(candidates, key=lambda candidate: len(candidate[1] & remaining))
        remaining.difference_update(coverage)
        chosen.append(dict(zip(names, values)))
    return chosen, {"seed": seed, "possible": len(possibilities), "selected": len(chosen),
                    "required": required, "covered": required - len(remaining), "missing": len(remaining),
                    "factors": factors, "interactions": axes}


def width_fixture(index, values):
    width, size, parent, padding, margin, sizing, depth, preset = values.values()
    target = '<div class="target">固定含 emoji 📖 的中英混排内容与窄列换行。</div>'
    inner = target if depth == 1 else f'<section>{target}</section>'
    return {
        "name": f"{200 + index}-width-combination", "tags": ["width", "combination"],
        "css": (
            "html {font-size: 17px} .parent {font-size: 19px; "
            f"width: {parent}}} .target {{font-size: {size}; width: {width}; padding: {padding}; "
            f"margin: 0 {margin}; box-sizing: {sizing}; background: #e8edf0}}"
        ),
        "html": f'<p>前置段。</p><div class="parent">{inner}</div><p>后续段。</p>',
        "combination": values, "presets": [preset],
    }


def paint_fixture(index, values):
    across, background, transform = values.values()
    text = "行内背景基线与原文区间。"
    style = "background: #f6dc7d;" if background else ""
    style += "transform: translateX(4px);" if transform else ""
    return {
        "name": f"{300 + index}-inline-paint-combination", "tags": ["inline-paint", "combination"],
        "css": f".target {{{style}}}",
        "html": f'<p>前置段。</p><p>前 <span class="target">{text * (130 if across else 1)}</span> 后</p><p>后续段。</p>',
        "multipage": across, "combination": values, "presets": ["default"],
    }


def generate_combinations(seed):
    width, width_plan = coverage_plan(WIDTH_FACTORS, WIDTH_INTERACTION, seed)
    paint, paint_plan = coverage_plan(PAINT_FACTORS, tuple(PAINT_FACTORS), seed)
    samples = [width_fixture(i, values) for i, values in enumerate(width)]
    samples.extend(paint_fixture(i, values) for i, values in enumerate(paint))
    return samples, {"width": width_plan, "inlinePaint": paint_plan}
