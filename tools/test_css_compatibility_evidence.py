"""验证证据脚本的独立阈值、坐标及像素反例。"""

import unittest
from unittest.mock import patch
from xml.etree import ElementTree

import css_compatibility_evidence as evidence
import css_compatibility_borders as borders
import css_compatibility_geometry as geometry
import css_compatibility_paint as paint
import css_compatibility_mechanisms as mechanisms
import css_compatibility_rounding as rounding
import compare_layout


class CssCompatibilityEvidenceTest(unittest.TestCase):
    def test_caps_reset_and_inline_all_small_caps_require_effective_features(self):
        def line(text, feature, overrides=()):
            spans = [dict(layoutRange=[lo, hi], fontFeatureSettings=settings) for lo, hi, settings in overrides]
            return dict(displayText=text, typographyDiagnostics=dict(fontFeatureSettings=feature, featureSpans=spans))

        lines = [line("Small-caps Abc DEF", "smcp"), line("All-small-caps Abc DEF", "smcp,c2sc"),
                 line("Small-caps normal 覆盖 Abc", "smcp", [(11, 24, "")]),
                 line("行内字号 Abc Def", "", [(5, 8, "smcp"), (9, 12, "smcp,c2sc")])]
        self.assertTrue(all(c["status"] == "通过" for c in evidence.caps_checks(lines)))
        lines[2]["typographyDiagnostics"]["featureSpans"].clear()
        lines[3]["typographyDiagnostics"]["featureSpans"][-1]["fontFeatureSettings"] = "smcp"
        self.assertEqual([3, 5], [i for i, c in enumerate(evidence.caps_checks(lines)) if c["status"] == "失败"])

    def test_bleed_requires_full_margin_and_matching_plain_layout(self):
        paper, blue, green = bytes([255] * 3), bytes([0, 0, 255]), bytes([0, 128, 0])
        config = dict(insets=[0, 2, 0, 2], paperArgb=0xffffffff, dpr=1, contentWidth=4)
        page = {"lines": [dict(displayText=label, rect=[0, i, 4, 1], sourceRanges=[[i, i+1]])
                          for i, label in enumerate(("duokan-bleed: left", "-duokan-bleed: right", "普通段落对照"))]}
        plain = (8, 3, 3, [paper*2 + color*4 + paper*2 for color in (blue, green, paper)])
        rows = [blue*6 + paper*2, paper*2 + green*6, paper*8]

        def statuses(control, layout):
            return {r["status"] for r in evidence.bleed_control_checks((8, 3, 3, rows), config, layout, page, control)}

        self.assertEqual({"通过"}, statuses(plain, page))
        self.assertIn("失败", statuses(plain, {"lines": []}))
        self.assertIn("失败", statuses((8, 3, 3, rows), page))
        rows[0] = paper + blue*5 + paper*2
        self.assertIn("失败", statuses(plain, page))

    def test_fixed_background_requires_its_own_control(self):
        report = {"zIndexControl": {**evidence.z_index_identity(), "passed": True}}
        with patch.object(evidence, "matching_page"):
            def status():
                return evidence.independent_control_checks(report, {"id": "82"}, "snapshot", {})[0]["status"]

            self.assertEqual("未验证", status())
            report["fixedBackgroundControl"] = report["zIndexControl"]
            with self.assertRaises(ValueError):
                status()
            report["fixedBackgroundControl"] = {**evidence.fixed_background_identity(), "passed": True}
            self.assertEqual("通过", status())

    def test_stacking_requires_current_successful_control(self):
        report = {}
        with patch.object(evidence, "matching_page") as match:
            def status():
                return evidence.independent_control_checks(report, {"id": "68"}, "snapshot", {})[0]["status"]

            self.assertEqual("未验证", status())
            match.assert_called_once()
            control = {**evidence.z_index_identity(), "passed": True}
            report["zIndexControl"] = control
            self.assertEqual("通过", status())
            for change in ({"passed": False}, {"passed": 1}, {"testSourceSha256": "旧版"}):
                report["zIndexControl"] = {**control, **change}
                with self.assertRaises(ValueError):
                    status()

    def test_kerning_geometry_requires_the_same_font_and_effective_features(self):
        def paragraph(label, settings, width):
            style = {"fontFamily": "builtin_song", "usedFontSize": 27, "fontWeight": 400,
                     "fontStyle": "normal", "letterSpacing": 0}
            diag = {"fontFeatureSettings": settings, "wordCenters": [
                {"layoutRange": [0, 2], "firstX": 10, "lastX": 10 + width},
                {"layoutRange": [3, 9], "firstX": 50, "lastX": 50 + 5 * width}]}
            line = {"displayText": "To AVATAR", "style": style, "typographyDiagnostics": diag}
            return label, [(None, 0, line)], {"status": "通过"}

        rows = [paragraph(".normal", "", 15), paragraph(".kern-off", "kern 0", 17),
                paragraph(".kern-on", "kern", 15), paragraph(".multi", "liga, clig 0, kern 0, ss01", 17),
                paragraph(".palt", "palt", 15)]

        def statuses():
            return {item["status"] for item in evidence.kerning_checks("95", rows)}

        self.assertEqual({"通过"}, statuses())
        line = rows[2][1][0][2]
        line["style"]["usedFontSize"] = 26
        self.assertIn("失败", statuses())
        line["style"]["usedFontSize"] = 27
        diag = line["typographyDiagnostics"]
        diag["featureSpans"] = [{"layoutRange": [1, 2], "fontFeatureSettings": "kern 0"}]
        self.assertIn("失败", statuses())
        diag["featureSpans"] = []
        diag["wordCenters"][0]["lastX"] = 27
        self.assertIn("失败", statuses())
        diag.pop("wordCenters")
        self.assertEqual({"通过", "未验证"}, statuses())

    def test_authored_columns_check_gaps_order_and_source_independently(self):
        document = ElementTree.fromstring("<html><body><div class='c2'>甲乙丙丁</div>"
                                          "<div class='c3'>戊己庚辛壬癸</div><div class='rule'>子丑</div></body></html>")
        config = {"contentWidth": 208, "baseFontSize": 16, "overrides": {"fontSize": 16}}

        def evaluate(change=None):
            lines = []
            for text, x, y in (("甲", 0, 0), ("乙", 0, 14), ("丙", 112, 0), ("丁", 112, 14),
                               ("戊", 0, 40), ("己", 0, 54), ("庚", 72, 40), ("辛", 72, 54),
                               ("壬", 144, 40), ("癸", 144, 54), ("子", 0, 80), ("丑", 111, 80)):
                lines.append({"displayText": text, "rect": [x, y, 14, 14],
                              "sourceRanges": [[len(lines), len(lines) + 1]]})
            chapter = {"sourceText": "甲乙丙丁戊己庚辛壬癸子丑", "pages": [{"lines": lines}]}
            if change:
                change(lines)
            return {item["name"]: item["status"] for item in evidence.column_flow_checks(chapter, config, document)}

        baseline = evaluate()
        self.assertEqual(["未验证"], [status for status in baseline.values() if status != "通过"])
        # 列数仍为三，但把中栏整体平移 3px，原文和逻辑顺序仍然正确。
        def shift_middle(rows):
            for i in (6, 7):
                rows[i]["rect"][0] = 75

        shifted = evaluate(shift_middle)
        self.assertEqual("失败", shifted[".c3 列起点、行框与栏间隙"])
        self.assertEqual("通过", shifted["分栏原文及逐行 UTF-16 顺序"])
        reversed_y = evaluate(lambda rows: rows[1].update(rect=[0, -14, 14, 14]))
        self.assertEqual("失败", reversed_y[".c2 列内向下、列间向右均衡填充"])
        wrong_text = evaluate(lambda rows: rows[3].update(displayText="丙"))
        self.assertEqual("失败", wrong_text["分栏原文及逐行 UTF-16 顺序"])
        duplicate = evaluate(lambda rows: rows[3].update(sourceRanges=[[2, 3]]))
        self.assertEqual("失败", duplicate["分栏原文及逐行 UTF-16 顺序"])

    def test_column_rule_rejects_wrong_color_width_position_ends_and_holes(self):
        config = {"contentWidth": 36, "baseFontSize": 16, "overrides": {"fontSize": 18},
                  "dpr": 3, "insets": [2, 1, 1, 1], "paperArgb": 0xFFFFFFFF}
        block = [{"rect": [0, 5.25, 12, 4]}, {"rect": [0, 9.25, 12, 4]}, {"rect": [25, 5.25, 8, 4]}]

        def draw(color=153, width=1, center=18, top=5.25, bottom=13.25, hole=False):
            rows = []
            for y in range(60):
                row = bytearray()
                dy = max(0, min(y + 1, (2 + bottom) * 3) - max(y, (2 + top) * 3))
                for x in range(114):
                    dx = max(0, min(x + 1, (1 + center + width / 2) * 3) - max(x, (1 + center - width / 2) * 3))
                    value = 255 if hole and y == 31 else round(255 + (color - 255) * dx * dy)
                    row.extend([value] * 3)
                rows.append(row)
            return evidence.column_rule_checks((114, 60, 3, rows), config, block, 15.75)[0]

        self.assertEqual("通过", draw()["status"])
        for change in ({"color": 154}, {"width": 0.5}, {"width": 2}, {"center": 19},
                       {"top": 6.25}, {"bottom": 12.25}, {"bottom": 14.25}, {"hole": True}):
            with self.subTest(change=change):
                self.assertEqual("失败", draw(**change)["status"])

    def test_dotted_border_rejects_square_marks_with_the_same_centerline(self):
        config = {"insets": [0, 0, 0, 0], "dpr": 3}
        rect = (2, 2, 48, 8)
        box = borders.BorderBox("对照盒", rect, (borders.Edge("dotted", 4), *[borders.Edge()] * 3))
        white, blue = b"\xff\xff\xff", bytes(borders.BLUE)
        statuses = []
        for square in (False, True):
            rows = []
            for py in range(36):
                dy = (py + 0.5) / 3 - 4
                row = bytearray()
                for px in range(156):
                    x = (px + 0.5) / 3
                    dx = (x - 2) % 8 - 2
                    painted = 2 <= x < 50 and (
                        abs(dx) <= 2 and abs(dy) <= 2 if square else dx**2 + dy**2 <= 4
                    )
                    row.extend(blue if painted else white)
                rows.append(row)
            results = borders.pattern_check((156, 36, 3, rows), config, box, 0)
            statuses.append([item["status"] for item in results])
        self.assertEqual([["通过", "通过"], ["通过", "失败"]], statuses)

    def test_thin_dotted_rule_separates_circle_coverage_from_square(self):
        edge = borders.Edge("dotted", 1)
        box = borders.BorderBox("1px 点线", (2, 2, 28, 1), (edge, *[borders.Edge()] * 3))
        config = {"insets": [0, 0, 0, 0], "dpr": 3}
        statuses = []
        for square in (False, True):
            rows = []
            for y in range(18):
                row = bytearray()
                for x in range(96):
                    samples = [((x + (i + 0.5) / 4 - 6) % 6 - 1.5, y + (j + 0.5) / 4 - 7.5)
                               for j in range(4) for i in range(4)]
                    alpha = sum(abs(dx) <= 1.5 and abs(dy) <= 1.5 if square else dx**2 + dy**2 <= 2.25
                                for dx, dy in samples) / 16 if 6 <= x < 90 else 0
                    row.extend(round(255 + alpha * (component - 255)) for component in edge.color)
                rows.append(row)
            statuses.append(borders.thin_dot_check((96, 18, 3, rows), config, box, 0)["status"])
        self.assertEqual(["通过", "失败"], statuses)

    def test_outline_arc_rejects_single_pixel_in_the_square_corner(self):
        color = (20, 92, 58)
        edge = borders.Edge("dashed", 3, color)
        box = borders.BorderBox("虚线轮廓", (6, 7, 30, 24), (edge,) * 4)
        rows = [bytearray(b"\xff" * 150) for _ in range(40)]
        for x, y in ((10, 11), (32, 11), (32, 27), (10, 27)):
            rows[y][3 * x:3 * x + 3] = bytes(color)
        image = (50, 40, 3, rows)
        config = {"insets": [0, 0, 0, 0], "dpr": 1}
        self.assertEqual(["通过"] * 4, [item["status"] for item in borders.outline_arcs(image, config, box, 8)])
        rows[7][18:21] = bytes(color)
        self.assertEqual(["失败", "通过", "通过", "通过"],
                         [item["status"] for item in borders.outline_arcs(image, config, box, 8)])

    def test_media_exact_boundary_requires_both_conditions(self):
        near = {"displayText": "偏移默认 auto", "rect": [0, 0, 80, 22]}
        inherited = {"displayText": "显式继承左偏移", "rect": [30, 0, 80, 22]}
        whitespace = [{"displayText": "甲  乙"}, {"displayText": "丙 丁 戊 己  庚"}]
        green, red, blue = 0xFF008800, 0xFFFF0000, 0xFFDDEEFF
        for width, foreground, background in ((399, green, blue), (400, red, blue), (401, red, 0)):
            with self.subTest(width=width):
                target = {"displayText": "嵌套媒体逐层合取",
                          "style": {"colorArgb": foreground, "backgroundArgb": background}}
                checks = evidence.media_checks([near, inherited, *whitespace, target], width)
                self.assertEqual(["通过"] * 3, [check["status"] for check in checks])
        target["style"]["backgroundArgb"] = blue
        checks = evidence.media_checks([near, inherited, *whitespace, target], 401)
        self.assertEqual("失败", checks[0]["status"])

    def test_coverage_preserves_utf16_ranges_and_ignores_object_placeholder(self):
        chapter = {
            "sourceText": "甲📖乙\ufffc 丙", "utf16Length": 7,
            "pages": [{"lines": [{"sourceRanges": [[0, 1], [3, 4], [6, 7]]}]}],
        }
        self.assertEqual([{"range": [1, 3], "text": "📖"}], evidence.uncovered_source(chapter))

    def test_pixel_color_match_cannot_cross_pixel_boundary(self):
        bad = (2, 1, 3, [bytes.fromhex("00aabbcc0000")])
        good = (2, 1, 3, [bytes.fromhex("aabbcc000000")])
        self.assertEqual(0, mechanisms.screenshot_color_count(bad, "aabbcc"))
        self.assertEqual(1, mechanisms.screenshot_color_count(good, "aabbcc"))

    def test_actual_last_line_must_be_centered_or_right_aligned(self):
        center = {"displayText": "而不是贴着左边界。", "rect": [20, 20, 60, 20]}
        right = {"displayText": "正确处理末行对齐。", "rect": [30, 60, 70, 20]}
        config = {"contentWidth": 100}
        self.assertEqual("通过", mechanisms.last_line_alignment([center, right], config)["status"])
        right["rect"][0] = 20
        self.assertEqual("失败", mechanisms.last_line_alignment([center, right], config)["status"])

    def test_wrong_pixel_color_does_not_pass_even_if_text_matches(self):
        red = bytes((204, 0, 0))
        white = bytes((255, 255, 255))
        config = {"insets": [1, 1, 1, 1], "dpr": 1}
        line = {"displayText": "简写颜色：空心红圆。", "rect": [1, 20, 10, 4]}
        blank = [white * 20 for _ in range(30)]
        painted = blank.copy()
        painted[9] = white * 4 + red + white * 15
        self.assertEqual("通过", evidence.emphasis_pixels((20, 30, 3, painted), config, [line])[0]["status"])
        self.assertEqual("失败", evidence.emphasis_pixels((20, 30, 3, blank), config, [line])[0]["status"])

    def test_bottom_inset_uses_scaled_fixed_height(self):
        line = {"displayText": "bottom 生效", "rect": [40, 724, 106, 28]}
        config = {"contentWidth": 358, "contentHeight": 812, "baseFontSize": 16,
                  "overrides": {"fontSize": 18}}
        self.assertEqual("通过", geometry.fixed_positions("75", [line], config)[-1]["status"])
        line["rect"][1] = 730
        self.assertEqual("失败", geometry.fixed_positions("75", [line], config)[-1]["status"])

    def test_nested_q_requires_author_quote_pairs(self):
        line = {"displayText": "外层引用内层引用第三层结束继续正文", "generated": []}
        page = {"lines": [line]}
        self.assertEqual("失败", mechanisms.text_mechanism("20", [page])[0]["status"])
        line["displayText"] = "外层引用「内层引用『第三层』结束」继续正文"
        self.assertEqual("通过", mechanisms.text_mechanism("20", [page])[0]["status"])
        line["displayText"] = "前段外层引用「内层引用『第三层』结束」继"
        pages = [page, {"lines": [{"displayText": "续正文后段", "generated": []}]}]
        self.assertEqual("通过", mechanisms.text_mechanism("20", pages)[0]["status"])

    def test_pixel_bounds_respect_capture_insets(self):
        white, blue = bytes((255, 255, 255)), bytes(paint.SOURCE_BLUE)
        rows = [white * 8, white * 2 + blue * 3 + white * 3, white * 8]
        config = {"insets": [1, 0, 0, 1], "dpr": 1}
        self.assertEqual([1, 0, 4, 1], paint.color_bounds((8, 3, 3, rows), config, (0, 0, 5, 2), paint.SOURCE_BLUE))
        self.assertIsNone(paint.color_bounds((8, 3, 3, rows), config, (4, 0, 3, 2), paint.SOURCE_BLUE))

    def test_elliptical_corner_and_square_corner_reject_wrong_pixels(self):
        width, height = 40, 32
        paper, fill, stroke = (255, 255, 255), (204, 229, 255), rounding.BLUE
        rows = []
        for y in range(height):
            row = bytearray()
            dy = max(0, 12 - (y + 0.5))
            outer = 8 - 8 * (1 - (dy / 12) ** 2) ** 0.5
            inner = 8 - 5 * max(0, 1 - (dy / 9) ** 2) ** 0.5
            for x in range(width):
                if x + 0.5 < outer:
                    row.extend(paper)
                elif x + 0.5 < inner or x >= width - 3 or y < 3 or y >= height - 3:
                    row.extend(stroke)
                else:
                    row.extend(fill)
            rows.append(row)
        box = rounding.RoundedBox("椭圆对照", (0, 0, width, height), ((8, 12), (0, 0), (0, 0), (0, 0)),
                                  fill, border=3)
        config = {"insets": [0, 0, 0, 0], "dpr": 1, "paperArgb": 0xFFFFFFFF}
        image = (width, height, 3, rows)
        self.assertEqual(["通过"] * 4, [rounding.corner_pixels(image, config, box, i, [])["status"] for i in range(4)])
        rows[1][3:6] = bytes(stroke)
        rows[1][-6:-3] = bytes(paper)
        self.assertEqual(["失败", "失败", "通过", "通过"],
                         [rounding.corner_pixels(image, config, box, i, [])["status"] for i in range(4)])

    def test_authored_circles_keep_both_dimensions_at_larger_reader_font_size(self):
        config = {"baseFontSize": 16, "overrides": {"fontSize": 18, "lineHeight": 1.6}, "contentWidth": 358}
        lines = [{"displayText": "圆形头像", "rect": [0, 0, 100, 20]},
                 {"displayText": "四角百分比圆角", "rect": [0, 0, 200, 20]}]
        bordered = rounding.case_boxes("24", config, [])[-1]
        avatar, card = rounding.case_boxes("69", config, lines)
        self.assertEqual((64, 64), bordered.rect[2:])
        self.assertEqual(((32, 32),) * 4, bordered.radii)
        self.assertEqual((100, 100), avatar.rect[2:])
        self.assertEqual(((50, 50),) * 4, avatar.radii)
        self.assertAlmostEqual(148.6, card.rect[1])

    def test_circle_silhouette_rejects_ink_beyond_authored_edge(self):
        config = {"insets": [0, 0, 0, 0], "contentWidth": 90, "contentHeight": 90, "dpr": 1}
        circle = rounding.RoundedBox("圆形", (0, 0, 64, 64), ((32, 32),) * 4, rounding.BLUE)
        statuses = []
        for radius_y in (32, 36):
            rows = [b"".join(bytes(rounding.BLUE) if ((x + 0.5 - 32) / 32) ** 2 +
                             ((y + 0.5 - radius_y) / radius_y) ** 2 <= 1 else b"\xff\xff\xff"
                             for x in range(90)) for y in range(90)]
            statuses.append(rounding.circle_bounds_check((90, 90, 3, rows), config, circle, 0)["status"])
        self.assertEqual(["通过", "失败"], statuses)

    def test_width_combination_uses_author_units_and_box_sizing(self):
        values = {"字号来源": "inherit", "父宽": "190px", "宽度": "50%", "内边距": "9px",
                  "盒模型": "border-box", "左右外边距": "auto"}
        chapter = {"sourceText": "前置段。固定含"}
        config = {"overrides": {"fontSize": 18}, "baseFontSize": 16}
        line = {"rect": [57.625, 20, 90, 40], "style": {"fontSize": 21.375}, "sourceRanges": [[4, 7]]}
        checks = evidence.width_combination(values, chapter, [line], config)
        self.assertEqual(["通过", "通过"], [check["status"] for check in checks])
        line["rect"][0] = 58
        self.assertEqual("失败", evidence.width_combination(values, chapter, [line], config)[1]["status"])

    def test_percentage_box_checks_reject_wrong_vertical_layout_and_paint(self):
        config = {"contentWidth": 200, "contentHeight": 150, "dpr": 1, "insets": [0, 0, 0, 12],
                  "baseFontSize": 16, "overrides": {"fontSize": 16, "lineHeight": 1}}
        green, pink, purple = b"\xee\xff\xee", b"\xff\xee\xee", b"\xee\xee\xff"
        rows = [b"\xff" * (212 * 3)] * 150
        for x, y, right, bottom, color in ((10, 4, 190, 58, green), (20, 64, 190, 101, pink),
                                           (-10, 107, 200, 124, purple)):
            row = b"\xff" * ((x + 12) * 3) + color * (right - x) + b"\xff" * ((200 - right) * 3)
            rows[y:bottom] = [row] * (bottom - y)
        lines = [
            {"displayText": "百分比 padding", "style": {"backgroundArgb": 0xFFEEFFEE}, "rect": [30, 14, 140, 17]},
            {"displayText": "续行", "style": {"backgroundArgb": 0xFFEEFFEE}, "rect": [30, 31, 140, 17]},
            {"displayText": "左右百分比外边距", "style": {"backgroundArgb": 0xFFFFEEEE}, "rect": [20, 84, 170, 17]},
            {"displayText": "负外边距", "style": {"backgroundArgb": 0xFFEEEEFF}, "rect": [-10, 107, 210, 17]},
        ]
        image = (212, 150, 3, rows)
        self.assertEqual(["通过"] * 6, [item["status"] for item in evidence.box_model_checks("23", image, lines, config)])
        lines[2]["rect"][1] += 2
        rows[4:6] = [rows[0]] * 2
        self.assertEqual(["失败", "通过", "通过", "失败", "通过", "通过"],
                         [item["status"] for item in evidence.box_model_checks("23", image, lines, config)])

    def test_minimum_logical_block_size_rejects_moved_bottom_border(self):
        blue = bytes((51, 102, 153)) * 20
        brown = bytes((153, 102, 51)) * 20
        blank = b"\xff" * 60
        rows = [blank] * 80
        rows[2:4] = [blue] * 2
        rows[64:68] = [brown] * 4
        config = {"contentHeight": 80, "insets": [0, 0, 0, 0], "dpr": 1}
        image = (20, 80, 3, rows)
        self.assertEqual(["通过", "通过"], [item["status"] for item in
                                         evidence.minimum_block_edges(image, config, 4, 20, 1)])
        rows[64:72] = [blank] * 4 + [brown] * 4
        self.assertEqual(["通过", "失败"], [item["status"] for item in
                                         evidence.minimum_block_edges(image, config, 4, 20, 1)])

    def test_relative_font_sizes_reject_using_the_parent_as_the_rem_base(self):
        config = {"baseFontSize": 16, "overrides": {"fontSize": 20}}
        lines = [{"displayText": label, "style": {"fontSize": size, "usedFontSize": size}}
                 for label, size in (("1.4em", 29.75), ("120%", 25.5), ("1.2rem", 24))]
        self.assertEqual(["通过"] * 3, [item["status"] for item in evidence.relative_font_checks(lines, config)])
        lines[2]["style"]["usedFontSize"] = 25.5
        self.assertEqual(["通过", "通过", "失败"], [item["status"] for item in evidence.relative_font_checks(lines, config)])

    def test_flex_distribution_rejects_distortion_with_same_total_width(self):
        config = {"baseFontSize": 16, "overrides": {"fontSize": 16}, "dpr": 3}
        paint_results = [
            {"observed": (84 + 2 / 3, 131 + 1 / 3, 58)},
            {"observed": (48, 113, 113)},
            {"observed": [(91 + 1 / 3,) * 3, (58, 131 + 1 / 3, 84 + 2 / 3)]},
        ]
        self.assertEqual(["通过"] * 4,
                         [item["status"] for item in evidence.flex_distribution_checks(paint_results, config)])
        paint_results[0]["observed"] = (86 + 2 / 3, 129 + 1 / 3, 58)
        self.assertEqual(["失败", "通过", "通过", "通过"],
                         [item["status"] for item in evidence.flex_distribution_checks(paint_results, config)])
        paint_results[2]["observed"].pop()
        self.assertEqual([], evidence.flex_distribution_checks(paint_results, config))

    def test_font_diagnostics_distinguish_missing_values_and_native_measurement_override(self):
        lines = [
            {"displayText": "Small Caps Abc", "typographyDiagnostics": {
                "fontFeatureSettings": "smcp", "featureSpans": [{"layoutRange": [11, 12], "fontFeatureSettings": "smcp 0"}],
            }},
            {"displayText": "Condensed ABC", "typographyDiagnostics": {"fontStretch": 75}},
            {"displayText": "Ligatures off: fi fl ffi"},
        ]
        items = evidence.typography_checks(lines)
        self.assertEqual(["失败", "未验证", "通过"], [item["status"] for item in items])
        lines[0]["typographyDiagnostics"]["featureSpans"].clear()
        lines[2]["typographyDiagnostics"] = {"fontFeatureSettings": "'liga' off, clig 0"}
        self.assertEqual(["通过"] * 3, [item["status"] for item in evidence.typography_checks(lines)])

    def test_rule_match_evidence_needs_book_stylesheet_and_viewport_identity(self):
        case = {"id": "60", "name": "60-duokan-bleed", "epubSha256": "book", "entries": {evidence.CSS: "sheet"}}
        chapter = {"index": 0, "path": "EPUB/chapter.xhtml"}
        config = {"contentWidth": 358, "contentHeight": 812}
        rules = [{"path": evidence.CSS, "selector": selector, "state": "parsed", "elements": 1,
                  "properties": ["DuokanBleed"]} for selector in (".bleed", ".bleed-r")]
        sheet = {"path": evidence.CSS, "state": "loaded", "textSha256": "sheet"}
        session = {"status": "已采集", "case": case["name"], "preset": "snapshot", "chapter": 0,
                   "bookSha256": "book", "evidenceFile": "runtime.json", "composeSourceSha256": "sources",
                   "view": {"width": 358, "height": 812},
                   "events": {"chapter": [chapter], "sheet": [sheet], "rule": rules}}
        checks = evidence.runtime_rule_checks(case, "snapshot", chapter, config, session)
        self.assertEqual(["通过", "通过"], [item["status"] for item in checks])
        rules[1]["elements"] = 0
        checks = evidence.runtime_rule_checks(case, "snapshot", chapter, config, session)
        self.assertEqual(["通过", "失败"], [item["status"] for item in checks])
        sheet["textSha256"] = "错误摘要"
        checks = evidence.runtime_rule_checks(case, "snapshot", chapter, config, session)
        self.assertEqual(["未验证"] * 2, [item["status"] for item in checks])

    def test_plain_bleed_requires_ink_in_text_area_and_no_ink_in_paper_insets(self):
        white, black = b"\xff\xff\xff", b"\0\0\0"
        config = {"insets": [1, 1, 1, 1], "contentWidth": 8, "dpr": 1, "paperArgb": 0xFFFFFFFF}
        labels = ("duokan-bleed: left", "-duokan-bleed: right", "普通段落对照")
        lines = [{"displayText": text, "rect": [0, y, 8, 1]} for y, text in enumerate(labels)]
        measured = [white * 10, *[white * 3 + black + white * 6 for _ in labels], white * 10]
        self.assertEqual(["通过"] * 6,
                         [item["status"] for item in evidence.bleed_checks((10, 5, 3, measured), config, lines)])
        measured[1] = black + measured[1][3:]
        measured[3] = white * 10
        self.assertEqual(["通过", "失败", "通过", "通过", "通过", "失败"],
                         [item["status"] for item in evidence.bleed_checks((10, 5, 3, measured), config, lines)])

    def test_typography_diagnostics_do_not_enter_existing_layout_comparison(self):
        base = dict.fromkeys(compare_layout.LINE_FIELDS + compare_layout.LINE_DETAILS)
        base["sourceRanges"] = []
        page = {"lines": [base]}
        measured = {"lines": [{**base, "typographyDiagnostics": {"fontStretch": 75}}]}
        compare_layout.compare_lines(page, measured, "正式采集", 0, compare_layout.LINE_FIELDS + compare_layout.LINE_DETAILS)


if __name__ == "__main__":
    unittest.main()
