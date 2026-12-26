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
