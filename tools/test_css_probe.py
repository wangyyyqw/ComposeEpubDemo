import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest

import css_probe


class CssProbeTest(unittest.TestCase):
    def test_inventory_retains_media_context_and_inline_origin(self):
        with TemporaryDirectory() as temp:
            path = Path(temp) / "61-fixture.json"
            path.write_text(json.dumps({
                "name": "61-fixture", "html": '<p style="direction:rtl">甲</p>',
                "css": '@media (min-width:2px) {p, div { direction: rtl; background-image: url("data:a;b"); }}',
            }), encoding="utf-8")
            sources, rows = css_probe.inventory(path.parent)
        self.assertEqual("61-fixture.json", sources[0]["file"])
        self.assertEqual({"declaration": 2, "selector": 1}, {
            kind: sum(row["kind"] == kind for row in rows) for kind in ("declaration", "selector")
        })
        direction = next(row for row in rows if row["key"] == "direction")
        self.assertEqual(["EPUB/author.css", "EPUB/chapter.xhtml:style属性[6]"],
                         [occurrence["origin"] for occurrence in direction["occurrences"]])
        selector = next(row for row in rows if row["kind"] == "selector")
        self.assertEqual(["@media (min-width:2px)", "p, div"], selector["occurrences"][0]["context"])
        self.assertIn('url("data:a;b")', [row["value"] for row in rows])

    def test_alias_inventory_expands_both_spellings_from_reference(self):
        with TemporaryDirectory() as temp:
            path = Path(temp) / "property_aliases.dart"
            path.write_text("""const _aliases = <String, String>{
  'epub-hyphens': 'hyphens',
};
const other = {'skip': 'skip'};
""", encoding="utf-8")
            source, rows = css_probe.alias_inventory(path)
        self.assertEqual(64, len(source["sha256"]))
        self.assertEqual(["epub-hyphens", "-epub-hyphens"], [row["key"] for row in rows])
        self.assertTrue(all(row["value"] == "hyphens" for row in rows))

    def test_positive_and_negative_controls_follow_their_sample(self):
        rows = [{"kind": "declaration", "key": "unicode-bidi", "value": "embed",
                 "occurrences": [{"case": "61-logical-properties"}], "status": "accepted"},
                {"kind": "declaration", "key": "background-attachment", "value": "fixed",
                 "occurrences": [{"case": "82-border-image"}], "status": "accepted"}]
        css_probe.supplement(rows)
        for row in rows[2:]:
            row["status"] = "accepted" if row["value"] == "scroll" else "rejected"
        self.assertEqual({"bogus", "scroll", "fixed, unknown"}, {row["value"] for row in rows[2:]})
        self.assertEqual([True] * 5, [row["passed"] for row in css_probe.controls(rows)])

    def test_response_protocol_preserves_exceptions_and_rejects_missing_results(self):
        rows = [{"kind": "declaration", "key": "color", "value": "#fff"},
                {"kind": "selector", "key": "p::first-line", "value": ""},
                {"kind": "alias", "key": "-webkit-filter", "value": "filter"},
                {"kind": "declaration", "key": "content", "value": '"甲\t乙"'}]
        records = ((0, "accepted", "Color,UInt,false"), (1, "accepted", "FirstLine,0,0,2"),
                   (2, "accepted", "Filter,CssKeyword,false", "filter", "true"),
                   (3, "exception", "IllegalStateException", "无效\t内容"))
        with TemporaryDirectory() as temp:
            path = Path(temp) / "responses.tsv"
            lines = [f"{index}\t" + "\t".join(map(css_probe.encode, fields)) + "\n" for index, *fields in records]
            path.write_text("".join(lines), encoding="ascii")
            results = css_probe.read_results(path, rows)
            path.write_text("".join(lines[:-1]), encoding="ascii")
            with self.assertRaisesRegex(ValueError, "预期 4 项"):
                css_probe.read_results(path, rows)
        self.assertEqual("Color", results[0]["declarations"][0]["property"])
        self.assertEqual([0, 0, 2], results[1]["selectors"][0]["specificity"])
        self.assertTrue(results[2]["matchesReferenceTarget"])
        self.assertEqual("无效\t内容", results[3]["exception"]["message"])


if __name__ == "__main__":
    unittest.main()
