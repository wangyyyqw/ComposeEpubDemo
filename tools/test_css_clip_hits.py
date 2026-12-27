"""裁剪命中证据必须同时覆盖可见字形和裁掉的字形部分。"""

import unittest

from css_clip_hits import check_shape


class ClipHitsTest(unittest.TestCase):
    def setUp(self):
        self.glyphs = []
        for start, letter in enumerate("inset"):
            x = 26 + 10 * start
            cfi = f"epubcfi(/6/2!/4/2/1:{start})"
            actual = dict(source=[1, 0, 0], offset=start, cfi=cfi)
            # 此处 y 位于圆角之外的直边段，左边界为 16 + 18。
            points = [dict(point=[u, y], actual=actual if u > 34 else None, cfiRoundTrip=u > 34)
                      for u in (x + 1, x + 5, x + 9) for y in (50, 55, 60)]
            self.glyphs.append(dict(domStart=start, domEnd=start + 1, text=letter, cfi=cfi, source=[1, 0, 0],
                                    localBounds=[x, 48, x + 10, 62], borderBox=[16, 16, 196, 106], points=points))

    def status(self):
        return check_shape("inset", self.glyphs, "paged", 1)["status"]

    def test_outside_must_not_hit(self):
        self.assertEqual("通过", self.status())
        self.glyphs[0]["points"][0]["actual"] = self.glyphs[0]["points"][-1]["actual"]
        self.assertEqual("失败", self.status())

    def test_inside_requires_source_offset_and_cfi(self):
        point = self.glyphs[2]["points"][0]
        for edit in (dict(source=[1, 1, 0]), dict(offset=3), dict(cfi="wrong")):
            old = point["actual"]
            point["actual"] = old | edit
            self.assertEqual("失败", self.status())
            point["actual"] = old
        point["cfiRoundTrip"] = False
        self.assertEqual("失败", self.status())

    def test_incomplete_or_duplicate_samples_are_not_evidence(self):
        with self.assertRaises(ValueError):
            check_shape("inset", self.glyphs[1:], "scroll", 1)
        points = self.glyphs[0]["points"]
        points[0] = points[1]
        with self.assertRaises(ValueError):
            self.status()
