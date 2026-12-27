import unittest

from css_compatibility_paint import (
    author_overflow_ink, backdrop_cards, box_shadow, clip_contains, clip_shapes, dot_emphasis, filtered_color, float_overflow,
    glyph_shadow, half_opacity, hidden_ink, vendor_effects,
)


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


class FloatOverflowPaintTest(unittest.TestCase):
    def setUp(self):
        self.config = {"contentWidth": 300, "contentHeight": 180, "dpr": 1, "insets": [0] * 4,
                       "baseFontSize": 16, "overrides": {"fontSize": 16}}
        self.rows = [bytearray([255] * 900) for _ in range(180)]
        for x, y, w, h, rgb in [(0, 4, 120, 60, (204, 229, 255)), (0, 88, 300, 40, (255, 224, 224)),
                                (200, 128, 100, 20, (224, 255, 224)), (4, 119, 10, 5, (0, 0, 0))]:
            for row in self.rows[y:y+h]:
                row[3*x:3*(x+w)] = bytes(rgb) * w
        self.lines = [{"displayText": text, "rect": [x, y, w, h]} for text, x, y, w, h in [
            ("左浮动", 0, 4, 56, 20), ("避让", 130, 4, 170, 20), ("恢复", 0, 64, 260, 20),
            ("overflow hidden", 0, 88, 280, 24), ("溢出", 0, 112, 260, 24),
            ("右浮动", 200, 128, 56, 20), ("避让", 0, 134, 200, 20), ("恢复", 0, 154, 260, 20)]]

    def statuses(self):
        image = (300, 180, 3, self.rows)
        return [item["status"] for item in float_overflow(image, self.config, self.lines)]

    def test_edges_and_wrap(self):
        self.assertEqual(["通过"] * 6, self.statuses())
        self.rows[4][120*3:121*3] = bytes((204, 229, 255))
        self.rows[4][121*3:122*3] = bytes((204, 229, 255))
        self.lines[1]["rect"][0] = 120
        self.lines[6]["rect"][2] = 205
        self.assertEqual(["失败", "通过", "通过", "失败", "失败", "通过"], self.statuses())

    def test_wrap_must_recover(self):
        self.lines[2]["rect"][0] = 130
        self.lines[7]["rect"][2] = 200
        self.assertEqual(["失败", "失败"], self.statuses()[3:5])

    def test_clip_requires_visible_ink_and_clear_paper(self):
        self.rows[130][30:33] = bytes(3)
        self.assertEqual("失败", self.statuses()[-1])
        self.rows[130][30:33] = bytes([255] * 3)
        for row in self.rows[119:124]:
            row[12:42] = bytes((255, 224, 224)) * 10
        self.assertEqual("失败", self.statuses()[-1])


class VendorEffectsTest(unittest.TestCase):
    def evaluate(self, wrong):
        labels = ["标准名后声明", "前缀名后声明", "标准滤镜覆盖", "前缀灰度覆盖", "前缀变换原点"]
        lines = [{"displayText": label, "rect": [16, 6 + i * 80, 140, 24]} for i, label in enumerate(labels)]
        rows = [bytearray(240 * 3) for _ in range(420)]
        teal = bytes((31, 111, 120))
        for i, left in enumerate([34 if wrong else 18, 34, 10, 10]):
            color = teal if i != 3 or wrong else bytes((95, 95, 95))
            for y in range(i * 80, i * 80 + 54):
                rows[y][3 * left:3 * (left + 162)] = color * 162
        # 8 度旋转后的四角采样，错误对照模拟错误的旋转中心造成整体平移。
        for x, y in ((10, 320), (169, 343), (162, 395), (2, 373)):
            x += 4 if wrong else 0
            rows[y][x * 3:x * 3 + 3] = teal
        config = {"dpr": 1, "insets": [0] * 4, "contentWidth": 240,
                  "baseFontSize": 16, "overrides": {"fontSize": 16}}
        return [item["status"] for item in vendor_effects((240, 420, 3, rows), config, lines)]

    def test_cascade_and_origin(self):
        self.assertEqual(["通过"] * 5, self.evaluate(False))
        self.assertEqual(["失败", "通过", "通过", "失败", "失败"], self.evaluate(True))


class BackdropPaintTest(unittest.TestCase):
    def evaluate(self, wrong):
        lines = [{"displayText": "blur + grayscale", "rect": [0, 20, 30, 10]},
                 {"displayText": "sepia + brightness", "rect": [0, 80, 30, 10]}]
        rows = [bytearray(330 * 3) for _ in range(130)]

        def stripe(y, x, first, second, height=8):
            for row in rows[y:y + height]:
                row[3 * x:3 * (x + 25)] = bytes(first) * 13 + bytes(second) * 12

        stripe(5, 290, (249, 229, 210), (231, 243, 255))
        stripe(20, 0, (22, 33, 42), (22, 33, 42))
        stripe(50, 125, (242, 241, 241), (244, 242, 241), 15)
        stripe(80, 0, (255, 255, 255), (255, 255, 255))
        stripe(110, 125, (173, 190, 186), (173, 190, 197), 15)
        if wrong:
            stripe(50, 125, (237, 237, 237), (246, 246, 246))
            stripe(80, 0, (181, 181, 181), (181, 181, 181))
            stripe(110, 125, (173, 190, 186), (173, 190, 186), 15)
        config = {"dpr": 1, "insets": [0] * 4}
        return [item["status"] for item in backdrop_cards((330, 130, 3, rows), config, lines)]

    def test_backdrop_and_foreground(self):
        self.assertEqual(["通过"] * 4, self.evaluate(False))
        self.assertEqual(["通过", "失败", "失败", "失败"], self.evaluate(True))


class ShadowOpacityPaintTest(unittest.TestCase):
    def setUp(self):
        self.config = {"contentWidth": 80, "dpr": 1, "insets": [0] * 4}
        self.rows = [bytearray([255] * 80 * 3) for _ in range(60)]
        self.image = (80, 60, 3, self.rows)

    def ink(self, x, y, rgb):
        self.rows[y][x * 3:x * 3 + 3] = bytes(rgb)

    def test_red_shadow_offset_and_halo(self):
        line = {"displayText": "红色描边", "rect": [0, 0, 30, 20]}
        for x in (5, 15, 25):
            self.ink(x, 7, (0, 0, 0))
            self.ink(x+1, 8, (255, 0, 0))
        def statuses():
            return [c["status"] for c in glyph_shadow(self.image, self.config, line, 1, False)]
        self.assertEqual(["通过", "通过"], statuses())
        self.ink(8, 12, (255, 190, 190))
        self.assertEqual(["通过", "失败"], statuses())
        for x in (5, 15, 25):
            self.ink(x+1, 8, (255, 255, 255))
            self.ink(x-1, 6, (255, 0, 0))
        self.assertEqual("失败", statuses()[0])

    def test_hard_grey_shadow_lacks_blur(self):
        line = {"displayText": "文字阴影", "rect": [0, 0, 25, 20]}
        self.ink(8, 7, (0, 0, 0))
        self.ink(10, 9, (153, 153, 153))
        def statuses():
            return [c["status"] for c in glyph_shadow(self.image, self.config, line, 2, True)]
        self.assertEqual(["通过", "失败"], statuses())
        for x, y, level in ((12, 9, 190), (8, 9, 204), (10, 11, 218), (10, 7, 230)):
            self.ink(x, y, (level,)*3)
        self.assertEqual(["通过", "通过"], statuses())

    def test_box_gradient_and_offset(self):
        line = {"rect": [3, 8, 30, 9], "style": {"padding": [3]*4}}
        for y, level in ((21, 172), (23, 204), (26, 237), (29, 251)):
            self.ink(40, y, (level,)*3)
        for x, level in ((0, 240), (3, 214), (9, 174)):
            self.ink(x, 21, (level,)*3)
        def statuses():
            return [c["status"] for c in box_shadow(self.image, self.config, line)]
        self.assertEqual(["通过", "通过"], statuses())
        self.ink(40, 26, (204,)*3)
        self.ink(3, 21, (174,)*3)
        self.assertEqual(["失败", "失败"], statuses())

    def test_marks_and_half_opacity(self):
        line = {"displayText": "着重号", "rect": [0, 12, 48, 16], "style": {"fontSize": 16}}
        for x in (8, 24, 40):
            self.ink(x, 9, (0,)*3)
        self.assertEqual("通过", dot_emphasis(self.image, self.config, line)["status"])
        self.ink(24, 9, (255,)*3)
        self.assertEqual("失败", dot_emphasis(self.image, self.config, line)["status"])
        for x in range(10):
            self.ink(x, 21, (127,)*3)
        self.assertEqual("通过", half_opacity(self.image, self.config, line)["status"])
        self.ink(4, 21, (0,)*3)
        self.assertEqual("失败", half_opacity(self.image, self.config, line)["status"])


class ClipPaintTest(unittest.TestCase):
    def test_shape_boundaries(self):
        for name, inside, outside in (
            ("inset", (26, 20), (19, 13)),
            ("circle", (8, 55), (140, 55)),
            ("ellipse", (174, 50), (108, 84)),
            ("polygon", (124, 95), (150, 95)),
        ):
            self.assertTrue(clip_contains(name, *inside, 100), name)
            self.assertFalse(clip_contains(name, *outside, 100), name)

    def test_missing_ink_and_uncut_background(self):
        config = {"overrides": {"fontSize": 18}, "baseFontSize": 16, "dpr": 1, "insets": [0]*4}
        lines = [{"displayText": name} for name in ("inset", "circle", "ellipse", "polygon")]
        for pixel in ("ffffff", "d94a3d"):
            rows = [bytes.fromhex(pixel) * 220] * 500
            checks = clip_shapes((220, 500, 3, rows), config, lines)
            self.assertEqual("失败", checks[1]["status"])
