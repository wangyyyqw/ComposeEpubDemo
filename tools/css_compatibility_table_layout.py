"""校验样例 32、33 的作者表格网格和逐格文字。"""

from collections import defaultdict
from dataclasses import dataclass
import math
import re

from css_compatibility_mechanisms import check


CASES = {"32", "33"}
CELL_CFI = re.compile(r"epubcfi\([^!]+!((?:/\d+)+)\)")
TEXT_CFI = re.compile(r"epubcfi\([^!]+!((?:/\d+)+)/1:(\d+)\)")


@dataclass(frozen=True)
class Cell:
    path: str
    text: str
    row: int
    column: int
    rows: int
    columns: int


def child_paths(element, path=""):
    children = (child for child in element if isinstance(child.tag, str))
    for index, child in enumerate(children, 1):
        yield child.tag.rsplit("}", 1)[-1], child, f"{path}/{2 * index}"


def table_rows(table, path):
    for tag, child, child_path in child_paths(table, path):
        if tag == "tr":
            yield child, child_path
        elif tag in {"thead", "tbody", "tfoot"}:
            yield from table_rows(child, child_path)


def table_cells(table, path):
    occupied = set()
    cells = []
    for row, (element, row_path) in enumerate(table_rows(table, path)):
        column = 0
        for tag, child, cell_path in child_paths(element, row_path):
            if tag not in {"td", "th"}:
                continue
            while (row, column) in occupied:
                column += 1
            rows = int(child.get("rowspan", "1"))
            columns = int(child.get("colspan", "1"))
            cells.append(Cell(cell_path, "".join(child.itertext()).strip(), row, column, rows, columns))
            occupied.update((r, c) for r in range(row, row + rows) for c in range(column, column + columns))
            column += columns
    return cells


def author_tables(root):
    return [table_cells(table, path) for tag, body, body_path in child_paths(root) if tag == "body"
            for table_tag, table, path in child_paths(body, body_path) if table_tag == "table"]


def near(actual, expected):
    return math.isclose(actual, expected, abs_tol=0.05)


def cell_rects(objects):
    rects = defaultdict(list)
    for obj in objects:
        cfi = CELL_CFI.fullmatch(obj.get("cfi") or "")
        rects[cfi[1] if cfi else None].append(obj["rect"])
    return rects


def column_edges(table, rects, width):
    # 自动布局不预定内在列宽；同一根格线须约束所有单元格。
    last = table[-1]
    inner = [rects[cell.path][0] + rects[cell.path][2] for cell in table
             if cell.row == last.row and cell.column + cell.columns <= last.column]
    return [0, *inner, width]


def grid_check(name, table, rects, bounds, gap=(0, 0)):
    x_edges, y_edges = bounds
    dx, dy = gap
    mismatches = []
    for cell in table:
        left, top, width, height = rects[cell.path]
        expected = [x_edges[cell.column], y_edges[cell.row],
                    x_edges[cell.column + cell.columns] - dx, y_edges[cell.row + cell.rows] - dy]
        edges = [left, top, left + width, top + height]
        if width <= 0 or height <= 0 or not all(near(a, b) for a, b in zip(edges, expected)):
            mismatches.append({"单元格": cell.path, "预期边界": expected, "实测边界": edges})
    return check(name, "布局", {"横格线": x_edges, "纵格线": y_edges, "列间距": dx, "行间距": dy},
                 {"偏差": mismatches}, not mismatches)


def geometry_checks(number, tables, rects, config):
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    width = config["contentWidth"]
    # 来自这两份 author.css；一像素边框在当前阅读配置下保持为一像素。
    line = 13 * scale * config["overrides"]["lineHeight"]
    margin = 8 * scale
    if number == "32":
        table = tables[0]
        row = line + 6 * scale + 1
        x = column_edges(table, rects, width)
        y = [margin + i * row for i in range(5)]
        return [grid_check("三列四行及横纵跨格", table, rects, (x, y))]

    fixed, auto = tables
    dx, dy = 4 * scale, 6 * scale
    # 分离边框下，实际作者参考使用可分配宽度的 40% 作为首格内容宽。
    first = (width - 3 * dx) * 0.4 + 2 * (4 * scale + 1)
    row = line + 4 * scale + 2
    y = [margin + dy, margin + 2 * dy + row + line, margin + 3 * dy + 2 * row + line]
    fixed_check = grid_check("固定布局首行分配、双向间距和行高", fixed, rects,
                             ([dx, 2 * dx + first, width], y), (dx, dy))
    x_auto = column_edges(auto, rects, width)
    # 两表的相邻竖直外边距折叠，相邻表的实测位置不能反过来作基准。
    auto_row = row - 1
    auto_top = y[-1] + margin
    auto_check = grid_check("自动布局对照网格", auto, rects,
                            (x_auto, [auto_top + i * auto_row for i in range(3)]))
    return [fixed_check, auto_check]


def text_fragments(lines):
    fragments = defaultdict(list)
    invalid = []
    for line in lines:
        start = TEXT_CFI.fullmatch(line.get("startCfi") or "")
        end = TEXT_CFI.fullmatch(line.get("endCfi") or "")
        if not start or not end or start[1] != end[1]:
            invalid.append(line["displayText"])
            continue
        fragments[start[1]].append((int(start[2]), int(end[2]), line))
    return fragments, invalid


def aligned(rect, fragments, left_inset):
    if not fragments:
        return False
    left, top, width, height = rect
    first_y = fragments[0][2]["rect"][1]
    previous_bottom = first_y
    for _, _, line in fragments:
        x, y, w, h = line["rect"]
        if w <= 0 or h <= 0 or x < left - 0.05 or y < top - 0.05:
            return False
        if x + w > left + width + 0.05 or y + h > top + height + 0.05:
            return False
        expected_x = left + ((width - w) / 2 if left_inset is None else left_inset)
        # 合并边框的网格与文字原点采用不同的边缘口径，最多相差半条作者边框。
        x_tolerance = 0.55 if left_inset is None else 0.05
        if abs(x - expected_x) > x_tolerance or not near(y, previous_bottom):
            return False
        previous_bottom = y + h
    return abs((first_y + previous_bottom) / 2 - (top + height / 2)) <= 0.55


def text_check(number, tables, lines, rects, config):
    fragments, invalid = text_fragments(lines)
    errors = []
    span_offsets = {}
    base = 0
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    left_inset = None if number == "32" else 4 * scale + 1
    for table_index, table in enumerate(tables):
        for cell in table:
            # CFI 和章节 sourceRanges 都以 UTF-16 代码单元计数。
            parts = sorted(fragments.pop(cell.path, []), key=lambda item: item[:2])
            expected_count = 2 if number == "33" and (table_index, cell.row, cell.column) == (0, 0, 1) else 1
            source = cell.text.encode("utf-16-le")
            offset = 0
            valid = len(parts) == expected_count
            for start, end, line in parts:
                valid &= (start == offset and start < end <= len(source) // 2
                          and line["displayText"].encode("utf-16-le") == source[2 * start:2 * end]
                          and line["sourceRanges"] == [[base + start, base + end]])
                offset = end
            if not valid or offset * 2 != len(source) or not aligned(rects[cell.path], parts, left_inset):
                errors.append({"单元格": cell.path, "作者文字": cell.text, "预期行数": expected_count,
                               "实测": [(start, end, line["displayText"], line["rect"]) for start, end, line in parts]})
            if number == "32" and len(parts) == 1 and (cell.rows > 1 or cell.columns > 1):
                x, y, w, h = parts[0][2]["rect"]
                left, top, width, height = rects[cell.path]
                span_offsets[cell.path] = [round(x + w / 2 - left - width / 2, 5),
                                           round(y + h / 2 - top - height / 2, 5)]
            base += len(source) // 2
    observed = {"偏差": errors, "无效来源文字": invalid, "额外单元格来源": sorted(fragments)}
    if number == "32":
        observed["跨格行框中心相对格心偏移（横/纵）"] = span_offsets
        observed["冻结版网格口径"] = "合并网格按半条边框，文字原点按完整边框，允许半个作者边框宽的差异"
    return check("逐格文字、换行、来源与位置", "布局与源映射", "所有作者字符按格归属并完整覆盖", observed,
                 not errors and not invalid and not fragments)


def table_controls(number, tables, rects, config, pages):
    scale = config["overrides"]["fontSize"] / config["baseFontSize"]
    available = config["contentWidth"]
    table = tables[-1]
    controls = cell_rects(obj for page in pages for obj in page["objects"] if obj["kind"] == "cell")
    checks = []
    if number == "33":
        expected = {cell.path: [rects[cell.path]] for cell in tables[0]}
        checks.append(check("后续行宽度声明对照", "布局", expected, dict(controls), controls == expected))
    lines = [line for page in pages for line in page["lines"]]
    if number == "33":
        lines = [line for line in lines if not any(line["startCfi"].split("!")[-1].startswith(path + "/")
                                                  for path in controls if path)]
    observed = [line["displayText"] for line in lines]
    texts = [cell.text for cell in table]
    if observed != texts or len(pages) != 1:
        return checks + [check("独立单行对照", "原文", texts, observed, False)]
    inset = (10 if number == "32" else 8) * scale + 1
    widths = [math.ceil(line["rect"][2]) + inset for line in lines]
    minimum = [max(w for cell, w in zip(table, widths) if cell.column == col and cell.columns == 1)
               for col in range(3 if number == "32" else 2)]
    # 冻结的跨列表头未撑宽前两列，不把这个比例公式外推到需要重新分配的跨格。
    if number == "32" and widths[0] > sum(minimum[:2]):
        return [check("跨格自然宽", "布局", sum(minimum[:2]), widths[0], False)]
    columns = ([available * w / sum(minimum) for w in minimum] if number == "32"
               else [available * .4, available * .6])
    expected = [sum(columns[cell.column:cell.column + cell.columns]) for cell in table]
    measured = [rects[cell.path][2] for cell in table]
    fits = all(width <= target for width, target in zip(widths, expected))
    matches = all(near(a, b) for a, b in zip(expected, measured))
    valid = all(valid_control_line(line, scale, number == "32" and cell.row == 0)
                for cell, line in zip(table, lines))
    return checks + [check("精确自动列宽", "独立单行测量", expected,
                           {"实测": measured, "单格自然宽": widths, "字体匹配": valid}, valid and fits and matches)]


def valid_control_line(line, scale, bold):
    style = line["style"]
    return (line["rect"][2] > 0 and style["fontFamily"] == "builtin_song" and
            style["fontWeight"] == (700 if bold else 400) and near(style["fontSize"], 13 * scale)
            and near(style["usedFontSize"], 13 * scale))


def authored_table_layout_checks(number, pages, config, author_root, control_pages=None):
    if number not in CASES:
        return []
    tables = author_tables(author_root) if author_root is not None else []
    expected_counts = [10] if number == "32" else [4, 4]
    if [len(table) for table in tables] != expected_counts or not pages:
        return [check("作者表格输入", "布局", "取得样例作者网格和页面", None, None)]
    if len(pages) != 1:
        return [check("作者表格输入", "布局", "单页采集以共用页面坐标", len(pages), None)]
    page = pages[0]
    measured = cell_rects(obj for obj in page["objects"] if obj["kind"] == "cell")
    expected = {cell.path for table in tables for cell in table}
    exact = measured.keys() == expected and all(len(rects) == 1 for rects in measured.values())
    ownership = check("作者单元格逐一对应", "布局与源映射", sorted(expected),
                      {path or "无效 CFI": len(rects) for path, rects in measured.items()}, exact)
    if not exact:
        return [ownership]
    rects = {path: measured[path][0] for path in expected}
    checks = [ownership, *geometry_checks(number, tables, rects, config),
              text_check(number, tables, page["lines"], rects, config)]
    if control_pages is not None:
        return checks + table_controls(number, tables, rects, config, control_pages)
    checks.append(check("精确自动列宽", "布局", "独立内在宽度参照", "样例只验证作者网格的相对约束", None))
    if number == "33":
        checks.append(check("后续行宽度声明对照", "布局", "变更后续行宽度声明并保持首行布局", None, None))
    return checks
