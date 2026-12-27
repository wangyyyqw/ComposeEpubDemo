import unittest

from css_compatibility_paint import author_overflow_ink, filtered_color, hidden_ink


class VisibilityPaintTest(unittest.TestCase):
    def evaluate(self, ink, missing=False):
        text = ["可见段落对照。", "visibility hidden：应保留占位但不可", "见。", "隐藏段落之后的位置观察。"]
        lines = [{"rect": [0, y, 1, 1], "displayText": value} for y, value in enumerate(text)]
        if missing:
            del lines[2]
        rows = [bytes([0 if y in ink else 255] * 3) for y in range(4)]
        config = {"paperArgb": 0xffffffff, "dpr": 1, "insets": [0] * 4}
        return [item["status"] for item in hidden_ink((1, 4, 3, rows), config, lines)]

    def test_hidden_continuation(self):
        self.assertEqual(["通过", "通过"], self.evaluate({0, 3}))
        self.assertEqual(["通过", "失败"], self.evaluate({0, 2, 3}))
        self.assertEqual(["通过", "失败"], self.evaluate({0}))
        self.assertEqual("失败", self.evaluate({0, 3}, missing=True)[0])


class OverflowPaintTest(unittest.TestCase):
    def evaluate(self, ink):
        lines = [{"rect": [0, y, 1, 24], "displayText": text} for y, text in enumerate(
            ["overflow-y: hidden", "第二行", "第三行", "被裁区域之后",
             "overflow-y: visible", "第二行", "第三行", "可见溢出之后"])]
        for line in lines:
            line["rect"][1] *= 24
        rows = [bytes([0 if y in ink else 255] * 3) for y in range(192)]
        config = {"dpr": 1, "insets": [0] * 4}
        return author_overflow_ink((1, 192, 3, rows), config, lines)[0]["status"]

    def test_overflow_controls(self):
        self.assertEqual("通过", self.evaluate({1, 97, 145}))
        self.assertEqual("失败", self.evaluate({1, 50, 97, 145}))
        self.assertEqual("失败", self.evaluate({1, 97, 169}))
        self.assertEqual("失败", self.evaluate({97, 145}))


class FilterPaintTest(unittest.TestCase):
    def evaluate(self, combined, edge):
        labels = ["blur", "grayscale", "sepia", "opacity 0.4", "opacity 与 filter"]
        lines = [{"displayText": name, "rect": [0, i * 30, 100, 16]} for i, name in enumerate(labels)]
        colors = [(51, 102, 204), (99, 99, 99), (103, 114, 139), (172, 193, 234), combined]
        rows = [bytes(color) * 240 for color in colors for _ in range(30)]
        for y, red in zip((19, 21, 23, 25), edge):
            rows[y] = bytes((red, 200, 240)) * 240
        config = {"paperArgb": 0xffffffff, "dpr": 1, "insets": [0] * 4,
                  "baseFontSize": 16, "overrides": {"fontSize": 16}}
        return [item["status"] for item in filtered_color((240, 150, 3, rows), config, lines)]

    def test_sepia_opacity_and_blur(self):
        self.assertEqual(["通过"] * 6, self.evaluate((148, 155, 173), (63, 116, 197, 245)))
        self.assertEqual(["失败", "失败"], self.evaluate((103, 114, 139), (51, 51, 255, 255))[-2:])
