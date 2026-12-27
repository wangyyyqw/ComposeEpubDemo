"""验证标点挤压和制表定位拒绝独立的像素反例。"""

import unittest

import css_compatibility_cjk_spacing as spacing


class CssCompatibilityCjkSpacingTest(unittest.TestCase):
    def test_hyphen_breaks_require_original_offsets_and_visible_tails(self):
        lines = []
        start = 0
        for node, pieces in ((2, ["hy", "phen", "ation"]), (4, ["hy\u00ad", "phen\u00ad", "ation"]),
                             (6, ["hyphenation\u00ad"]), (8, ["hyphenation"])):
            offset = 0
            for piece in pieces:
                prefix = f"epubcfi(/6/2!/4/{node}/1:"
                lines.append(dict(displayText=piece, sourceRanges=[[start, start + len(piece)]],
                                  hardBreak=node == 2 and piece != "ation", rect=[0, 0, 40, 20],
                                  baseline=20, startCfi=f"{prefix}{offset})", endCfi=f"{prefix}{offset + len(piece)})"))
                start += len(piece)
                offset += len(piece)
        config = dict(baseFontSize=17, overrides={"fontSize": 20}, insets=[0]*4, dpr=1)
        rows = [bytearray([255] * 120) for _ in range(20)]
        rows[13][81:102] = bytes(21)

        def statuses():
            checks = spacing.hyphen_control_checks((40, 20, 3, rows), config, {"lines": lines})
            return [c["status"] for c in checks]

        self.assertEqual(["通过"] * 3, statuses())
        lines[3]["sourceRanges"] = [[11, 13]]
        lines[6]["rect"][2] += 10
        rows[13][:] = rows[0]
        self.assertEqual(["失败"] * 3, statuses())

    def test_combined_spacing_requires_both_width_and_local_adjustments(self):
        def line(text, width, gaps):
            return dict(displayText=text, rect=[0, 0, width, 24], layoutSpans=[
                dict(displayRange=[i, i + 1], style={"letterSpacing": amount}) for i, amount in gaps.items()])
        mixed = "中A文1字」、甲"
        auto = dict.fromkeys(range(4), 2.5)
        lines = [line(mixed, 130, {5: -10}), line(mixed, 150, auto), line(mixed, 140, auto | {5: -10}),
                 line("「甲乙」、", 100, {}), line("「甲乙」、", 90, {3: -10})]

        def statuses():
            config = dict(baseFontSize=17, overrides={"fontSize": 20})
            return [r["status"] for r in spacing.control_56_checks(config, {"lines": lines})]

        self.assertEqual(["通过"] * 3, statuses())
        lines[2]["layoutSpans"].pop()
        lines[2]["rect"][2] = 150
        lines[4]["layoutSpans"][0]["displayRange"] = [0, 1]
        self.assertEqual(["失败"] * 3, statuses())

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

    def test_normal_and_strict_require_distinct_breaks_and_actual_blend(self):
        body = '<p class="strict">原文</p><div class="blend">原色</div>'
        output, css = spacing.control_71(body, ".strict{line-break:strict}")
        self.assertTrue(output.startswith(body))
        self.assertEqual(2, output.count("甲乙〜丁"))
        self.assertIn(".wrap71 { width:42px", css)
        self.assertIn("mix-blend-mode:normal", css)
        config = dict(contentWidth=300, dpr=1, insets=[0]*4)
        texts = ["禁则对照常规", "甲乙", "〜丁", "禁则对照严格", "甲", "乙〜", "丁", "常规色块", "相乘色块"]
        lines = [dict(displayText=text, rect=[0, 6*i, 40, 6]) for i, text in enumerate(texts)]
        rows = [bytearray(bytes((192, 128, 64)) * 300) for _ in range(60)]
        for i, color in ((7, (255, 0, 0)), (8, (192, 0, 0))):
            for row in rows[6*i:6*i+6]:
                row[:600] = bytes(color) * 200
        def statuses():
            return [item["status"] for item in spacing.control_71_checks((300, 60, 3, rows), config, {"lines": lines})]
        self.assertEqual(["通过", "通过"], statuses())
        lines[4]["displayText"], lines[5]["displayText"] = "甲乙", "〜"
        self.assertEqual(["失败", "通过"], statuses())
        rows[51][:600] = bytes((255, 0, 0)) * 200
        self.assertEqual(["失败", "失败"], statuses())
