"""用小型像素图验证着重号的空心形状和抑制断言。"""

import unittest

import css_compatibility_emphasis as emphasis


class CssCompatibilityEmphasisTest(unittest.TestCase):
    def test_hollow_outline_rejects_filled_center_with_same_extent(self):
        outline = {(x, y) for y in range(5) for x in range(5) if x in (0, 4) or y in (0, 4)}
        filled = {(x, y) for y in range(5) for x in range(5)}
        self.assertEqual("通过", emphasis.shape_checks("空心点", [outline], 1, True)[0]["status"])
        self.assertEqual("失败", emphasis.shape_checks("空心点", [filled], 1, True)[0]["status"])

    def test_local_emphasis_rejects_extra_mark_on_plain_character(self):
        config = {"insets": [0, 0, 0, 0], "dpr": 1}
        rows = [bytearray(bytes((255,)) * 90) for _ in range(32)]
        line = {"rect": [0, 20, 30, 10], "baseline": 28, "style": {"fontSize": 10}}
        red = bytes(emphasis.RED)
        rows[14][13 * 3:16 * 3] = red * 3
        rows[15][13 * 3:16 * 3] = red * 3
        image = (30, 32, 3, rows)
        self.assertEqual("通过", emphasis.marks_at("行内着重号", image, config, line, emphasis.RED, [15])["status"])
        rows[14][4 * 3:6 * 3] = red * 2
        result = emphasis.marks_at("行内着重号", image, config, line, emphasis.RED, [15])
        self.assertEqual("失败", result["status"])
        self.assertEqual([5, 14.5], result["observed"]["横向中心"])
