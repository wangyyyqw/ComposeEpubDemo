from copy import deepcopy
import unittest
from xml.etree import ElementTree

from css_compatibility_table_layout import authored_table_layout_checks


CONFIG = {"baseFontSize": 16, "contentWidth": 358, "overrides": {"fontSize": 18, "lineHeight": 1.6}}
AUTHOR_32 = """<html><head/><body><table>
<tr><th colspan="2">跨两列</th><th>三</th></tr>
<tr><td rowspan="2">跨两行</td><td>A</td><td>B</td></tr>
<tr><td>C</td><td>D</td></tr><tr><td>甲</td><td>乙</td><td>丙</td></tr>
</table></body></html>"""
AUTHOR_33 = """<html><head/><body><table class="fixed">
<tr><td class="w">固定宽40%</td><td>剩余宽度自动分配，文字较长时会换行</td></tr>
<tr><td>后续一</td><td>后续二</td></tr></table><table class="auto">
<tr><td class="w">自动</td><td>按内容分配</td></tr><tr><td>短</td><td>更长</td></tr>
</table></body></html>"""


def captured_page(entries, *, center):
    page = {"objects": [], "lines": []}
    source = 0
    for path, rect, parts in entries:
        prefix = f"epubcfi(/6/2!/4/{path}"
        page["objects"].append({"kind": "cell", "cfi": prefix + ")", "rect": list(rect)})
        left, top, width, height = rect
        start = 0
        for i, part in enumerate(parts):
            end = start + len(part.encode("utf-16-le")) // 2
            ink_width = min(width - 12, 14 * len(part))
            x = left + ((width - ink_width) / 2 if center else 5.5)
            y = top + (height - 23.4 * len(parts)) / 2 + i * 23.4
            page["lines"].append({"rect": [x, y, ink_width, 23.4], "displayText": part,
                                  "startCfi": f"{prefix}/1:{start})", "endCfi": f"{prefix}/1:{end})",
                                  "sourceRanges": [[source + start, source + end]]})
            start = end
        source += start
    return page


def merged_page():
    # 自动列宽特意使用与真实采集不同的比例。
    return captured_page([
        ("2/2/2", (0, 9, 220, 31.15), ["跨两列"]), ("2/2/4", (220, 9, 138, 31.15), ["三"]),
        ("2/4/2", (0, 40.15, 100, 62.3), ["跨两行"]), ("2/4/4", (100, 40.15, 120, 31.15), ["A"]),
        ("2/4/6", (220, 40.15, 138, 31.15), ["B"]), ("2/6/2", (100, 71.3, 120, 31.15), ["C"]),
        ("2/6/4", (220, 71.3, 138, 31.15), ["D"]), ("2/8/2", (0, 102.45, 100, 31.15), ["甲"]),
        ("2/8/4", (100, 102.45, 120, 31.15), ["乙"]), ("2/8/6", (220, 102.45, 138, 31.15), ["丙"]),
    ], center=True)


def fixed_page():
    return captured_page([
        ("2/2/2", (4.5, 15.75, 148.8, 53.3), ["固定宽40%"]),
        ("2/2/4", (157.8, 15.75, 195.7, 53.3), ["剩余宽度自动分配，文字较", "长时会换行"]),
        ("2/4/2", (4.5, 75.8, 148.8, 29.9), ["后续一"]), ("2/4/4", (157.8, 75.8, 195.7, 29.9), ["后续二"]),
        ("4/2/2", (0, 121.45, 140, 28.9), ["自动"]), ("4/2/4", (140, 121.45, 218, 28.9), ["按内容分配"]),
        ("4/4/2", (0, 150.35, 140, 28.9), ["短"]), ("4/4/4", (140, 150.35, 218, 28.9), ["更长"]),
    ], center=False)


def results(number, page):
    root = ElementTree.fromstring(AUTHOR_32 if number == "32" else AUTHOR_33)
    return {item["name"]: item["status"] for item in authored_table_layout_checks(number, [page], CONFIG, root)}


class TableLayoutTests(unittest.TestCase):
    def test_author_grids_and_text_pass(self):
        for number, page, passed in (("32", merged_page(), 3), ("33", fixed_page(), 4)):
            with self.subTest(number=number):
                states = results(number, page)
                self.assertNotIn("失败", states.values())
                self.assertEqual(sum(status == "通过" for status in states.values()), passed)
                self.assertEqual(states["精确自动列宽"], "未验证")
        self.assertEqual(results("33", fixed_page())["后续行宽度声明对照"], "未验证")

    def test_shifted_spans_of_same_size_fail(self):
        for index, axis in ((0, 0), (2, 1)):
            with self.subTest(index=index):
                page = merged_page()
                page["objects"][index]["rect"][axis] += 8
                self.assertEqual(results("32", page)["三列四行及横纵跨格"], "失败")

    def test_wrong_fixed_width_fails_with_constant_total_width_and_gaps(self):
        page = fixed_page()
        for left, right in ((0, 1), (2, 3)):
            page["objects"][left]["rect"][2] -= 9
            page["objects"][right]["rect"][0] -= 9
            page["objects"][right]["rect"][2] += 9
        states = results("33", page)
        self.assertEqual(states["固定布局首行分配、双向间距和行高"], "失败")
        self.assertEqual(states["自动布局对照网格"], "通过")

    def test_missing_wrongly_placed_or_misattributed_text_fails(self):
        missing = fixed_page()
        missing["lines"][2]["displayText"] = "时会换行"
        shifted = merged_page()
        shifted["lines"][2]["rect"][1] += 9
        moved = merged_page()
        left, right = moved["lines"][3:5]
        left["startCfi"], right["startCfi"] = right["startCfi"], left["startCfi"]
        left["endCfi"], right["endCfi"] = right["endCfi"], left["endCfi"]
        for number, page in (("33", missing), ("32", shifted), ("32", moved)):
            with self.subTest(number=number, page_type=id(page)):
                self.assertEqual(results(number, page)["逐格文字、换行、来源与位置"], "失败")

    def test_duplicate_cell_fails_despite_identical_geometry(self):
        page = merged_page()
        page["objects"].append(deepcopy(page["objects"][0]))
        self.assertEqual(results("32", page)["作者单元格逐一对应"], "失败")


if __name__ == "__main__":
    unittest.main()


class NaturalWidthTests(unittest.TestCase):
    def verify(self, number, page, control):
        root = ElementTree.fromstring(AUTHOR_32 if number == "32" else AUTHOR_33)
        checks = authored_table_layout_checks(number, [page], CONFIG, root, [control])
        return {item["name"]: item["status"] for item in checks}

    def line(self, text, width, weight=400):
        return {"displayText": text, "rect": [0, 0, width, 23.4], "startCfi": "epubcfi(/6/2!/4/6/1:0)",
                "style": {"fontFamily": "builtin_song", "fontSize": 14.625,
                          "usedFontSize": 14.625, "fontWeight": weight}}

    def test_merged_grid_can_pass_relative_checks_with_wrong_column_ratio(self):
        page = merged_page()
        lines = [self.line(line["displayText"], 28, 700 if i < 2 else 400)
                 for i, line in enumerate(page["lines"])]
        control = {"objects": [], "lines": lines}
        result = self.verify("32", page, control)
        self.assertEqual("通过", result["三列四行及横纵跨格"])
        self.assertEqual("失败", result["精确自动列宽"])
        lines[0]["rect"][2] = 100
        self.assertEqual("失败", self.verify("32", page, control)["跨格自然宽"])

    def test_fixed_override_and_auto_width_fail_independently(self):
        page = fixed_page()
        control = {"objects": deepcopy(page["objects"][:4]), "lines": page["lines"][:5] +
                   [self.line(line["displayText"], 28) for line in page["lines"][5:]]}
        result = self.verify("33", page, control)
        self.assertEqual("通过", result["后续行宽度声明对照"])
        self.assertEqual("失败", result["精确自动列宽"])
        for obj, width in zip(page["objects"][4:], [143.2, 214.8]*2):
            obj["rect"][2] = width
        control["objects"][2]["rect"][2] += 1
        result = self.verify("33", page, control)
        self.assertEqual("失败", result["后续行宽度声明对照"])
        self.assertEqual("通过", result["精确自动列宽"])
        control["lines"][-1]["style"]["fontWeight"] = 700
        self.assertEqual("失败", self.verify("33", page, control)["精确自动列宽"])
