"""核对背景定位和渐变断言对像素反例的响应。"""

import unittest

import css_compatibility_backgrounds as backgrounds


class CssCompatibilityBackgroundsTest(unittest.TestCase):
    def test_position_rejects_one_pixel_past_the_authored_edge(self):
        config = {"contentWidth": 320, "insets": [0, 0, 0, 0], "dpr": 1}
        rows = [bytearray(b"\xff" * (320 * 3)) for _ in range(640)]
        blue = bytes(backgrounds.TILE)
        positions = ((128, 8), (128, 88), (128, 208), (128, 288),
                     (12, 348), (12, 428), (244, 508), (244, 588))
        for x, y in positions:
            for row in rows[y:y + 32]:
                row[3 * x:3 * (x + 48)] = blue * 48
        image = (320, 640, 3, rows)
        self.assertEqual(["通过"] * 8,
                         [item["status"] for item in backgrounds.background_position_checks(image, config, 1)])
        rows[10][126 * 3:127 * 3] = blue
        self.assertEqual(["失败"] + ["通过"] * 7,
                         [item["status"] for item in backgrounds.background_position_checks(image, config, 1)])

    def test_gradient_color_tolerance_rejects_wrong_layer_color(self):
        config = {"insets": [0, 0, 0, 0], "dpr": 1}
        rows = [bytes((128, 0, 127))]
        image = (1, 1, 3, rows)
        midpoint = backgrounds.rgb_mix(backgrounds.RED, backgrounds.BLUE, .5)
        probes = [(0, 0, midpoint)]
        self.assertEqual("通过", backgrounds.swatch_check("中点", image, config, probes, 2)["status"])
        rows[0] = bytes((0, 128, 0))
        self.assertEqual("失败", backgrounds.swatch_check("中点", image, config, probes, 2)["status"])

    def test_outside_image_samples_fail_without_reading_wrapped_pixels(self):
        config = {"insets": [1, 0, 0, 1], "dpr": 2}
        image = (3, 3, 3, [bytes(backgrounds.RED) * 3] * 3)
        missing = [(-1.25, 0), (0, -1.25), (.5, 0), (0, .5)]
        probes = [(0, 0, backgrounds.RED), *((x, y, backgrounds.RED) for x, y in missing)]
        result = backgrounds.swatch_check("色标", image, config, probes)
        self.assertEqual("失败", result["status"])
        self.assertEqual({"RGB": [backgrounds.RED, None, None, None, None], "缺失采样点": missing},
                         result["observed"])

    def test_missing_scanline_and_truncated_pixel_report_the_coordinates(self):
        config = {"insets": [0, 0, 0, 0], "dpr": 1}
        for rows, point in (([bytes(backgrounds.RED) * 2], (0, 1)), ([b"\xff\x00"], (0, 0))):
            with self.subTest(point=point):
                result = backgrounds.swatch_check("色标", (2, 2, 3, rows), config, [(*point, backgrounds.RED)])
                self.assertEqual("失败", result["status"])
                self.assertEqual({"RGB": [None], "缺失采样点": [point]}, result["observed"])

    def test_pattern_detects_shift_stretch_and_missing_areas(self):
        width = 358
        rows = [bytearray(bytes(backgrounds.PAPER) * width) for _ in range(310)]
        config = dict(contentWidth=width, insets=[0]*4, dpr=1, baseFontSize=16, overrides={"fontSize": 16})
        image = (width, len(rows), 3, rows)
        palette = ((backgrounds.RED, backgrounds.BLUE), (backgrounds.GREEN, (255, 255, 0)))

        def tile(left, top, w, h, paint_height):
            for y in range(min(h, paint_height)):
                for x in range(w):
                    i = (x + left)*3
                    rows[top+y][i:i+3] = bytes(palette[y*3 >= h][x*3 >= w])
        tile(337, 53, 20, 20, 20)
        for x in range(1, width - 12, 12):
            tile(x, 83, 12, 12, 12)
        tile(1, 157, 356, 356, 64)
        tile(147, 231, 64, 64, 64)
        def statuses():
            return [c["status"] for c in backgrounds.background_control_checks("27", image, config)]
        self.assertEqual(["通过"]*4, statuses())
        for row in rows[53:73]:
            row[337*3:357*3] = bytes(backgrounds.PAPER) * 20
        tile(337, 53, 16, 16, 16)
        for x in range(7, width - 12, 12):
            tile(x, 83, 12, 12, 12)
        tile(1, 157, 356, 64, 64)
        tile(147, 231, 64, 160, 64)
        self.assertEqual(["失败"]*4, statuses())

    def test_vertical_repeat_rejects_stretch_and_phase_shift(self):
        width = 160
        config = dict(contentWidth=width, insets=[0]*4, dpr=1, baseFontSize=16, overrides={"fontSize": 16})
        for period, phase, status in ((40, 0, "通过"), (80, 0, "失败"), (40, 10, "失败")):
            rows = [bytes(backgrounds.PAPER)*width for _ in range(10)]
            for y in range(80):
                red = round(255*y/80)
                front = bytes((red, 0, 255-red))
                back = bytes((0, round(255*(1-((y-phase) % period)/period)), 0))
                rows.append(front*80 + back*80)
            checks = backgrounds.background_control_checks("29", (width, 90, 3, rows), config)
            self.assertEqual([status, "通过"], [c["status"] for c in checks])
