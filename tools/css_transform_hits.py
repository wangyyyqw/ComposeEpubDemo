"""冻结样例 36 的作者坐标、分页与滚动命中交叉验证。"""

import math

from css_compatibility_mechanisms import check
from css_hit_probe import MODES, validate_result


def projected_center(index, bounds, half_width):
    left, top, right, bottom = bounds
    x, y = (left + right) / 2, (top + bottom) / 2
    if index == 0:
        return x + 20, y + 10
    if index == 1:
        return .8 * x, top + .8 * (y - top)
    if index == 2:
        # 单行无内边距，盒中心和字框中心具有相同纵坐标。
        angle = math.radians(15)
        return half_width + (x - half_width) * math.cos(angle), y + (x - half_width) * math.sin(angle)
    return half_width + (x - half_width) * 1.2 - 10, y


def matching_samples(report, case, preset, layout):
    config = layout["config"]
    expected = dict(width=config["contentWidth"], height=config["contentHeight"], fonts=config["fonts"],
                    fontSize=config["overrides"]["fontSize"], lineHeight=config["overrides"]["lineHeight"])
    if (report["schemaVersion"] != 1 or report["unit"] != "css-px / dom-utf16" or report["preset"] != preset
            or report["config"] != expected or any(report[key] != layout["engine"][key]
                                                   for key in ("productionSourceSha256", "captureSourceSha256"))):
        raise ValueError("命中报告和页面采集的源码、探针、字体或视口不一致")
    entry, = [item for item in report["inputs"] if item["name"] == case["name"]]
    book, = [item for item in report["cases"] if item["name"] == case["name"]]
    chapter, = book["chapters"]
    page, = chapter["pages"]
    if (entry["epubSha256"] != case["epubSha256"] or chapter["path"] != layout["chapters"][0]["path"]
            or chapter["index"] != 0 or page["page"] != 0):
        raise ValueError("命中报告与冻结原书或章节不一致")
    return page["samples"]


def visible_hit(sample, mode, index, half_width):
    hit = sample[mode]
    target = projected_center(index, hit["localBounds"], half_width)
    return (validate_result(sample, mode) == "hit" and sample["rangeRoundTrip"] and hit["cfiPage"] == 0
            and hit["localCenterHitsSameRange"] is False and math.dist(hit["point"], target) < .05
            and (mode == "paged" or hit["anchor"]["page"] == 0))


def overlap_hit(hit, half_width, rotated):
    # 后画的旋转块覆盖 scale 的数字 0。触点逆旋转后应在该行内，且命中 rotate 的第二个 t。
    actual = hit.get("actual") or {}
    if actual.get("source") != [1, 2, 0] or actual.get("offset") != 4:
        return False
    x, y = hit["point"]
    left, top, right, bottom = actual["bounds"]
    x0, y0, width, height = rotated
    angle = math.radians(15)
    dx, dy = x - half_width, y - (y0 + height / 2)
    u = half_width + dx * math.cos(angle) + dy * math.sin(angle)
    v = height / 2 - dx * math.sin(angle) + dy * math.cos(angle)
    return (hit["status"] == "mismatch" and hit["reason"] == "different-source" and hit["cfiRoundTrip"]
            and hit["cfiPage"] == 0 and actual["cfi"] and x0 <= u < x0 + width and 0 <= v < height
            and math.dist(hit["point"], projected_center(1, hit["localBounds"], half_width)) < .05
            and left <= x < right and top <= y < bottom)


def transform_hit_checks(report, case, preset, layout):
    samples = matching_samples(report, case, preset, layout)
    half_width = layout["config"]["contentWidth"] / 2
    results = []
    # 选取变换前后位置明确分离的可见字，避开首字被裁切和后绘制块遮挡的位置。
    for index, offset in enumerate((7, 13, 5, 13)):
        sample, = [s for s in samples if s["source"] == [1, index, 0] and s["domStart"] == offset]
        points = {mode: sample[mode].get("point") for mode in MODES}
        passed = sample["domEnd"] == offset + 1 and all(visible_hit(sample, mode, index, half_width) for mode in MODES)
        results.append(check(f"变换段 {index + 1} 逆向命中", "命中",
                             f"原坐标未命中同一字，变换后两模式均命中原文偏移 {offset} 且 CFI 可回环", points, passed))
    covered, = [s for s in samples if s["source"] == [1, 1, 0] and s["domStart"] == 6]
    lines = layout["chapters"][0]["pages"][0]["lines"]
    rotated, = [line["rect"] for line in lines if line["displayText"] == "rotate 15deg"]
    results.append(check("缩放与旋转重叠处", "命中", "后绘制的旋转段原文偏移 4 优先",
                         {m: covered[m].get("actual") for m in MODES}, all(overlap_hit(covered[m], half_width, rotated) for m in MODES)))
    # 检查其余取样，唯一不可见的点是第四段被裁去的首字。
    clipped, = [s for s in samples if s["source"] == [1, 3, 0] and s["domStart"] == 0]
    extras = [s for s in samples if s is not covered]
    bad = [(s["source"], s["domStart"], mode) for s in extras for mode in MODES
           if validate_result(s, mode) != ("uncovered" if s is clipped else "hit")]
    results.append(check("其余字符与裁切区域", "命中", "除裁掉的首字外均命中预期原文", bad, not bad))
    return results
