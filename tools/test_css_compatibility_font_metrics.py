"""字号证据以作者值和字体文件作为预期，记录本身的反例须失败。"""

import hashlib
import struct
import unittest
from xml.etree import ElementTree

import css_compatibility_font_metrics as metrics


UNITS_CSS = """
body { font-size: 17px; }
.px { font-size: 15px; } .em { font-size: 1.4em; }
.pct { font-size: 120%; } .pt { font-size: 11pt; } .rem { font-size: 1.2rem; }
.lhn { line-height: normal; } .lhpx { line-height: 28px; } .lhpct { line-height: 150%; }
"""
UNIT_CLASSES = ("px", "em", "pct", "pt", "rem", "lhn", "lhpx", "lhpct")
ADJUST_CSS = "body{font-size:18px} .large-x{font-size-adjust:1} .small-x{font-size-adjust:.5}"


def font_sample(xheight=514, version=4):
    font = bytearray(186)
    struct.pack_into(">4sH", font, 0, b"OTTO", 2)
    struct.pack_into(">4sIII", font, 12, b"head", 0, 44, 54)
    struct.pack_into(">4sIII", font, 28, b"OS/2", 0, 98, 88)
    struct.pack_into(">H", font, 44 + 18, 1000)
    struct.pack_into(">H", font, 98, version)
    struct.pack_into(">h", font, 98 + 86, xheight)
    return bytes(font)


def layout_fixture(classes, contents, sizes, heights, used=None):
    document = ElementTree.Element("body")
    lines = []
    offset = 0
    for selector, parts, size, height, used_size in zip(classes, contents, sizes, heights, used or sizes):
        paragraph = ElementTree.SubElement(document, "p", {"class": selector} if selector else {})
        paragraph.text = "".join(parts)
        for part in parts:
            end = offset + len(part.encode("utf-16-le")) // 2
            style = {"fontSize": size, "usedFontSize": used_size, "lineHeight": height}
            lines.append({"style": dict(style), "runs": [{"style": dict(style)}], "displayText": part,
                          "sourceRanges": [[offset, end]], "rect": [0, 0, 90, height or 20]})
            offset = end
    return document, [{"lines": lines, "png": "page.png"}]


def statuses(checks):
    return {item["name"]: item["status"] for item in checks}


class CssCompatibilityFontMetricsTest(unittest.TestCase):
    def test_guarded_units_reject_wrong_edges_and_author_override(self):
        sizes = [15, 23.8, 20.4, 44 / 3, 19.2, 17, 17, 17]
        reader_sizes = [value * 1.125 for value in sizes]
        reader_heights = [value * 1.6 for value in reader_sizes]
        contents = [("正文",)] * 8
        document, pages = layout_fixture(UNIT_CLASSES, contents, reader_sizes, reader_heights)
        config = {"baseFontSize": 16, "overrides": {"fontSize": 18, "lineHeight": 1.6}, "trimTextEdges": True}

        def guarded(fonts, heights):
            return layout_fixture(("", *UNIT_CLASSES, ""), [("首部守卫",), *contents, ("尾部守卫",)],
                                  [17, *fonts, 17], [27, *heights, 27])[1]

        reader = guarded(reader_sizes, reader_heights)
        author = guarded(sizes, [24, 38.08, 32.64, 23.466667, 30.72, None, 28, 25.5])

        def verify():
            assets = {"readerPages": reader, "authorPages": author}
            return statuses(metrics.authored_font_metric_checks("39", pages, config, (document, UNITS_CSS), assets))

        self.assertEqual({"通过"}, set(verify().values()))
        reader[0]["lines"][1]["rect"][3] = 23
        author[0]["lines"][-2]["rect"][3] = 27.2
        author[0]["lines"][6]["style"]["lineHeight"] = 27.2
        self.assertEqual("失败", verify()["阅读对照 .px 未裁减行盒高度"])
        self.assertEqual("失败", verify()["作者对照 .lhpct 未裁减行盒高度"])
        self.assertEqual("失败", verify()["作者对照 .lhn lineHeight"])

    def test_font_units_reject_wrong_relative_reference_point_conversion_and_run_size(self):
        size = [16.875, 26.775, 22.95, 16.5, 21.6, 19.125, 19.125, 19.125]
        heights = [27, 42.84, 36.72, 26.4, 34.56, 30.6, 30.6, 30.6]
        document, pages = layout_fixture(UNIT_CLASSES, [("字号",)] * 8, size, heights)
        config = {"baseFontSize": 16, "overrides": {"fontSize": 18, "lineHeight": 1.6}, "trimTextEdges": False}

        def verify():
            return statuses(metrics.authored_font_metric_checks("39", pages, config, (document, UNITS_CSS)))

        self.assertEqual({"通过", "未验证"}, set(verify().values()))
        for index, wrong in ((1, 25.2), (2, 21.6), (3, 12.375), (4, 22.95)):
            with self.subTest(selector=UNIT_CLASSES[index]):
                style = pages[0]["lines"][index]["style"]
                style["fontSize"] = wrong
                self.assertEqual("失败", verify()[f".{UNIT_CLASSES[index]} fontSize"])
                style["fontSize"] = size[index]
        pages[0]["lines"][0]["runs"][0]["style"]["usedFontSize"] = 16
        self.assertEqual("失败", verify()[".px usedFontSize"])

    def test_author_line_height_rejects_reader_replacement_and_wrong_physical_height(self):
        sizes = [15, 23.8, 20.4, 44 / 3, 19.2, 17, 17, 17]
        heights = [24, 38.08, 32.64, 23.466667, 30.72, None, 28, 25.5]
        document, pages = layout_fixture(UNIT_CLASSES, [("文字",)] * 8, sizes, heights)
        config = {"baseFontSize": 16, "baseLineHeight": 1.6, "overrides": {}, "trimTextEdges": False}

        def verify():
            return statuses(metrics.authored_font_metric_checks("39", pages, config, (document, UNITS_CSS)))

        matched = verify()
        for selector in (".lhn", ".lhpx", ".lhpct"):
            self.assertEqual("通过", matched[selector + " lineHeight"])
        pages[0]["lines"][5]["style"]["lineHeight"] = 27.2
        pages[0]["lines"][6]["style"]["lineHeight"] = 27.2
        pages[0]["lines"][7]["rect"][3] = 25
        self.assertEqual("失败", verify()[".lhn lineHeight"])
        self.assertEqual("失败", verify()[".lhpx lineHeight"])
        self.assertEqual("失败", verify()[".lhpct 未裁减行盒高度"])

    def test_adjustment_rejects_a_preserved_ratio_with_wrong_absolute_sizes_and_missing_wrap(self):
        font = font_sample()
        self.assertEqual((514, 1000), metrics.opentype_x_height(font))
        document, pages = layout_fixture(["", "large-x", "small-x"], [("基准 xyz",), ("放大 ", "xyz"), ("缩小 xyz",)],
                                         [20.25] * 3, [32.4] * 3, [20.25, 39.39689, 19.698444])
        config = {"baseFontSize": 16, "dpr": 3, "overrides": {"fontSize": 18},
                  "fonts": [{"family": metrics.FONT, "weight": 400, "sha256": hashlib.sha256(font).hexdigest()}]}

        def verify(assets):
            return statuses(metrics.authored_font_metric_checks("80", pages, config, (document, ADJUST_CSS), assets))

        self.assertEqual("通过", verify({"font": font})[".large-x usedFontSize"])
        self.assertEqual("未验证", verify({})[".large-x usedFontSize"])
        self.assertEqual("失败", verify({"font": font_sample(500)})["思源宋体常规体身份"])
        for index, wrong in ((1, 40.5), (2, 40.5), (3, 20.25)):
            pages[0]["lines"][index]["style"]["usedFontSize"] = wrong
            pages[0]["lines"][index]["runs"][0]["style"]["usedFontSize"] = wrong
        self.assertEqual("失败", verify({"font": font})[".large-x usedFontSize"])
        self.assertEqual("失败", verify({"font": font})[".small-x usedFontSize"])
        del pages[0]["lines"][2]
        self.assertEqual("失败", verify({"font": font})[".large-x 作者段落与所有续行"])

    def test_x_height_table_rejects_bad_version_short_table_and_invalid_metric(self):
        for font in (font_sample(version=1), font_sample()[:-1], font_sample(1001), font_sample(0)):
            with self.subTest(font=font[-8:]):
                self.assertIsNone(metrics.opentype_x_height(font))

    def test_suffix_raster_excludes_previous_line_spill_and_requires_ink(self):
        config = {"insets": [0, 0, 0, 0], "dpr": 1}
        rows = [bytearray(b"\xff" * 3 * 40) for _ in range(40)]
        line = {"rect": [0, 5, 36, 30], "baseline": 33}
        for y in (5, *range(20, 32)):
            rows[y][28 * 3:35 * 3] = b"\x11" * 21
        image = (40, 40, 3, rows)
        self.assertEqual(12, metrics.raster_height(image, config, line, 20))
        for y in (5, *range(20, 32)):
            rows[y][28 * 3:35 * 3] = b"\xff" * 21
        self.assertIsNone(metrics.raster_height(image, config, line, 20))
