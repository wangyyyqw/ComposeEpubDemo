"""验证标点挤压和制表定位拒绝独立的像素反例。"""

import unittest

import css_compatibility_cjk_spacing as spacing


class CssCompatibilityCjkSpacingTest(unittest.TestCase):
    def test_trim_rejects_unchanged_span_when_second_glyph_keeps_full_width(self):
        config = {"insets": [0, 0, 0, 0], "dpr": 1, "baseFontSize": 17, "overrides": {"fontSize": 20}}
        line = {
            "displayText": "号」、括号", "baseline": 20, "rect": [0, 0, 100, 26],
            "layoutSpans": [{"displayRange": [1, 2], "style": {"letterSpacing": -10}}],
        }
        chapter = {"pages": [{"lines": [line]}]}
        rows = [bytearray(bytes((255,)) * 300) for _ in range(30)]
        for offset in (0, 70):
            for x, y in ((4, 7), (5, 7), (5, 8), (7, 8)):
                rows[y][3 * (x + offset):3 * (x + offset) + 3] = bytes(3)
        image = (100, 30, 3, rows)
        self.assertEqual(["通过", "通过", "未验证", "未验证"],
                         [item["status"] for item in spacing.trim_checks(image, config, chapter)])
        for x, y in ((4, 7), (5, 7), (5, 8), (7, 8)):
            rows[y][3 * (x + 70):3 * (x + 70) + 3] = bytes((255,)) * 3
            rows[y][3 * (x + 80):3 * (x + 80) + 3] = bytes(3)
        self.assertEqual(["通过", "失败", "未验证", "未验证"],
                         [item["status"] for item in spacing.trim_checks(image, config, chapter)])

    def test_tab_rejects_moved_middle_glyph_despite_correct_line_width(self):
        config = {"insets": [0, 0, 0, 0], "dpr": 1}
        lines = [{"displayText": "a b c" if index == 0 else "a     b     c", "baseline": y + 10,
                  "rect": [0, y, width, 15], "style": {"fontSize": 10},
                  "sourceRanges": [[5 * index, 5 * (index + 1)]]}
                 for index, (y, width) in enumerate(((0, 24), (17, 40)))]
        chapter = {"sourceText": "a	b	c" * 2, "pages": [{"lines": lines}]}
        rows = [bytearray(bytes((255,)) * 150) for _ in range(40)]
        for y, positions in ((5, (1, 8, 16)), (22, (1, 16, 32))):
            for x in positions:
                rows[y][3 * x:3 * (x + 2)] = bytes(6)
        image = (50, 40, 3, rows)
        self.assertEqual(["通过", "通过"], [item["status"] for item in spacing.tab_checks(image, config, chapter)])
        rows[22][3 * 16:3 * 18] = bytes((255,)) * 6
        rows[22][3 * 18:3 * 20] = bytes(6)
        self.assertEqual(["通过", "失败"], [item["status"] for item in spacing.tab_checks(image, config, chapter)])
