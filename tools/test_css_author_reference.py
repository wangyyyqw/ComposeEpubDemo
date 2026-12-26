from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

from css_author_reference import chrome_setup, computed_properties, configuration, first_line_left, horizontal_geometry, pair_nodes


class CssAuthorReferenceTest(unittest.TestCase):
    def test_blocks_different_viewport_input_or_reading_overrides(self):
        case = {"sourceSha256": "raw", "epubSha256": "epub"}
        compose = {"input": {"sha256": "epub"}, "engine": {}, "config": {
            "styleMode": "author-css", "overrides": {}, "contentWidth": 350, "contentHeight": 800, "dpr": 3,
        }}
        chrome = {"inputSha256": "raw", "comparisonMode": "author-css", "viewport": {"w": 350, "h": 800, "dpr": 1}}
        setup = {"whiteBackdrop": False, "fonts": []}
        _, blockers, limits = configuration(case, compose, chrome, setup)
        self.assertEqual([], blockers)
        self.assertTrue(any("像素密度" in limit for limit in limits))
        compose["config"].update(styleMode="reader", contentWidth=358)
        compose["input"]["sha256"] = "other"
        self.assertEqual(3, len(configuration(case, compose, chrome, setup)[1]))

    def test_pairs_by_path_and_text_and_marks_fixture_backdrop_unverified(self):
        first = {"path": "body", "tag": "body", "text": "", "css": {"backgroundArgb": 0}}
        actual = {"path": "body/p[1]", "tag": "p", "text": "不同"}
        other = {"body": {"path": "body", "tag": "body", "directText": "", "style": {"backgroundColor": "rgb(255, 255, 255)"}},
                 "elements": [{"path": "body/p[1]", "tag": "p", "directText": "甲"}]}
        matched = list(pair_nodes([first, actual], other))
        self.assertEqual(("body/p[1]", None, None), matched[1])
        def background(white):
            return next(item for item in computed_properties(first, other["body"], white) if item["metric"] == "backgroundArgb")
        self.assertEqual("有差异", background(False)["state"])
        self.assertEqual("未验证", background(True)["state"])

    def test_folds_equivalent_css_serializations(self):
        node = {"path": "body/table[1]/caption[1]", "css": {"textAlign": "center", "whiteSpace": "no-wrap"}}
        browser = {"tag": "caption", "style": {"textAlign": "-webkit-center", "whiteSpace": "nowrap"}}
        metrics = {row["metric"]: row for row in computed_properties(node, browser, True)}
        self.assertEqual("一致", metrics["textAlign"]["state"])
        self.assertEqual("-webkit-center", metrics["textAlign"]["serialized"]["chrome"])
        self.assertEqual("一致", metrics["whiteSpace"]["state"])

    def test_compares_box_geometry_but_qualifies_transformed_line_origins(self):
        node = {"css": {"direction": "ltr", "textAlign": "left"}, "horizontalBox": {
            "borderWidth": 164, "left": 18, "usedMargin": [0, 18, 0, 18],
        }, "firstTextLine": {"page": 0, "x": 18, "y": 0, "width": 72, "height": 26}}
        chrome = {"path": "body/p[1]", "style": {"display": "block", "textAlign": "left", "margin": "0px 18px 0px 18px"},
                  "rect": {"w": 164, "x": 18}, "lines": [{"x": 18, "sourceRanges": [{"element": "body/p[1]", "text": "窄框小字"}]}]}
        pages = [{"lines": [{"rect": [18, 0, 72, 26], "displayText": "窄框小字"}]}]
        self.assertEqual(["一致"] * 3, [item["state"] for item in horizontal_geometry(node, chrome)])
        self.assertEqual("一致", first_line_left(node, chrome, pages, transformed=False)[0]["state"])
        self.assertEqual("未验证", first_line_left(node, chrome, pages, transformed=True)[0]["state"])
        chrome["lines"][0]["sourceRanges"][0]["text"] = "其他文字"
        self.assertEqual([], first_line_left(node, chrome, pages, transformed=False))

    def test_font_fingerprints_are_limited_to_reference_directory(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            allowed = root / "ref"
            allowed.mkdir()
            local = allowed / "fixture.otf"
            remote = root / "private.otf"
            local.write_bytes(b"allowed")
            remote.write_bytes(b"outside")
            html = root / "fixture.html"
            html.write_text('\n'.join(f'@font-face {{ src: url("{font.as_uri()}"); }}' for font in (local, remote)) +
                            "\nhtml, body { background: #ffffff; }", encoding="utf-8")
            setup = chrome_setup(html, allowed)
        self.assertTrue(setup["whiteBackdrop"])
        self.assertEqual(["fixture.otf"], [font["file"] for font in setup["fonts"]])


if __name__ == "__main__":
    unittest.main()
