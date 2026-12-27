"""变换命中必须同时有画面坐标、反例和同一份源码的证据。"""

import unittest

from css_hit_probe import matching_page
from css_transform_hits import overlap_hit, visible_hit


class TransformHitsTest(unittest.TestCase):
    def test_translation_needs_independent_position_and_negative_control(self):
        hit = dict(status="hit", point=[25, 20], localBounds=[0, 0, 10, 20], localCenterHitsSameRange=False,
                   selection=[[0, 0, 40, 40]], cfiRoundTrip=True, cfiPage=0,
                   actual=dict(source=[1, 0, 0], offset=7, link=None, cfi="epubcfi(/6/2!/4/2/1:7)"))
        sample = dict(source=[1, 0, 0], domStart=7, domEnd=8, link=None, rangeRoundTrip=True, paged=hit)
        self.assertTrue(visible_hit(sample, "paged", 0, 179))
        for edit in [dict(point=[5, 10]), dict(localCenterHitsSameRange=True), dict(cfiPage=1)]:
            self.assertFalse(visible_hit(dict(sample, paged=hit | edit), "paged", 0, 179))

    def test_overlap_requires_rotated_foreground(self):
        hit = dict(status="mismatch", reason="different-source", point=[40, 64.8], cfiRoundTrip=True, cfiPage=0,
                   localBounds=[45, 54, 55, 81], actual=dict(source=[1, 2, 0], offset=4, bounds=[34, 52, 47, 80],
                                                            cfi="epubcfi(/6/2!/4/6/1:4)"))
        self.assertTrue(overlap_hit(hit, 179, [0, 90, 99, 27]))
        self.assertFalse(overlap_hit(hit, 179, [0, 130, 99, 27]))
        hit["actual"]["offset"] = 5
        self.assertFalse(overlap_hit(hit, 179, [0, 90, 99, 27]))

    def test_mismatched_book_or_build_cannot_supply_hits(self):
        engine = dict(productionSourceSha256="engine", captureSourceSha256="probe")
        layout = dict(engine=engine, config=dict(contentWidth=358, contentHeight=812, fonts=[],
                                               overrides=dict(fontSize=18, lineHeight=1.6)),
                      chapters=[dict(path="chapter.xhtml")])
        case = dict(name="36-transform", epubSha256="original")
        chapter = dict(index=0, path="chapter.xhtml", pages=[dict(page=0, samples=[])])
        report = dict(engine, schemaVersion=1, unit="css-px / dom-utf16", preset="snapshot",
                      config=dict(width=358, height=812, fonts=[], fontSize=18, lineHeight=1.6),
                      inputs=[case], cases=[dict(name=case["name"], chapters=[chapter])])
        self.assertEqual(chapter["pages"][0], matching_page(report, case, "snapshot", layout))
        for edit in [dict(productionSourceSha256="other"), dict(captureSourceSha256="other"),
                     dict(inputs=[dict(case, epubSha256="other")])]:
            with self.assertRaises(ValueError):
                matching_page(report | edit, case, "snapshot", layout)
