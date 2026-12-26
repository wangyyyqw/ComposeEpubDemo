"""用合成样例验证导入、录制配对和差异阻断。"""

from contextlib import redirect_stdout
import io
from pathlib import Path
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import css_compatibility as matrix
from test_capture_tools import layout, png


class CssCompatibilityTest(unittest.TestCase):
    def setUp(self):
        scratch = TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.inputs = self.root / "cases"
        self.inputs.mkdir()
        self.name = "115-media"
        self.suite = self.root / "suite"
        self.sample = {
            "name": self.name, "tags": ["media"], "engine_only": True, "multipage": True,
            "expect": {"pages": 2}, "html": "<p>甲📖乙</p>",
            "css": '@media print, screen { @media (min-width: 400px) {p::before {content: "甲;乙";'
                   'background: url("data:image/png;base64,AAA"); Color: red} } }',
        }
        matrix.dump(self.inputs / f"{self.name}.json", self.sample)
        self.assertEqual(0, self.run_cli("import", "--cases", self.inputs, "--out", self.suite))
        self.case = matrix.read_json(self.suite / "manifest.json")["cases"][0]

    def run_cli(self, *args):
        with patch.object(sys, "argv", ["css_compatibility", *map(str, args)]), redirect_stdout(io.StringIO()):
            return matrix.main()

    def capture(self, role, x=0, width=2):
        directory = self.root / role / "snapshot" / self.name
        directory.mkdir(parents=True)
        record = layout(self.case["epubSha256"])
        record["engine"] = {"runner": "compose-desktop-skia"}
        record["config"].update(contentWidth=358, contentHeight=812, overrides={"fontSize": 18})
        chapter = record["chapters"][0]
        chapter.update(path=matrix.CHAPTER, warnings=[])
        page = chapter["pages"][0]
        page.update(objects=[], images=[], warnings=[])
        line = page["lines"][0]
        line.update(displayText="甲📖乙", baseline=2, writingMode="horizontal-tb",
                    rtl=False, style={}, runs=[], rect=[x, 0, width, 3])
        matrix.dump(directory / "layout.json", record)
        (directory / "s000-p000.png").write_bytes(png())
        return directory

    def report(self, *args):
        out = self.root / "report"
        status = self.run_cli("report", "--suite", self.suite, "--out", out, "--preset", "snapshot",
                              "--baseline", self.root / "baseline", "--candidate", self.root / "candidate", *args)
        self.assertTrue((out / "report.html").is_file())
        return status, matrix.read_json(out / "differences.json")

    def test_capture_preserves_reader_mode_for_all_media_widths(self):
        with patch.dict(matrix.PRESETS), patch.object(matrix.capture_compose, "capture") as run:
            self.assertEqual(0, self.run_cli("capture", "--suite", self.suite, "--fonts", self.root,
                                             "--out", self.root / "reader"))
        self.assertEqual([(preset, False) for preset in self.case["presets"]],
                         [(call.args[0].preset, call.args[0].author_style) for call in run.call_args_list])

    def test_import_preserves_author_input_and_preset_boundaries(self):
        case = self.case
        self.assertEqual(self.sample["expect"], case["expect"])
        self.assertEqual("不适用", case["chrome"])
        self.assertEqual(["snapshot", "media-399", "media-400", "media-401"], case["presets"])
        with ZipFile(self.suite / case["epub"]) as archive:
            self.assertEqual("mimetype", archive.namelist()[0])
            self.assertEqual(0, archive.getinfo("mimetype").compress_type)
            self.assertEqual(self.sample["css"], archive.read(matrix.CSS).decode())
            self.assertEqual(archive.read(matrix.CHAPTER), (self.suite / case["html"]).read_bytes().split(b"\n", 1)[1])
        rows = matrix.read_json(self.suite / "declarations.json")["rows"]
        self.assertEqual({"content", "background", "color"}, {row["property"] for row in rows})
        self.assertEqual({"未验证"}, {value for row in rows for value in row["verification"].values()})
        self.assertEqual(
            ["@media print, screen", "@media (min-width: 400px)", "p::before"],
            rows[0]["occurrences"][0]["context"],
        )

    def test_first_geometry_difference_blocks(self):
        self.capture("baseline")
        self.capture("candidate", width=4)
        status, report = self.report()
        self.assertEqual(1, status)
        self.assertIn("章节 0 EPUB/chapter.xhtml 页 0 行 0 原文 [[0, 4]] rect[2]",
                      report["results"][0]["firstDifference"])

    def test_missing_candidate_png_blocks(self):
        self.capture("baseline")
        (self.capture("candidate") / "s000-p000.png").unlink()
        status, report = self.report()
        self.assertEqual(1, status)
        self.assertIn("页面不完整", report["results"][0]["problems"]["candidate"])

    def test_improvement_does_not_hide_regression(self):
        self.capture("baseline", x=1)
        self.capture("candidate", width=4)
        common = {"case": self.name, "preset": "snapshot", "equals": 0}
        rect = ["chapters", 0, "pages", 0, "lines", 0, "rect"]
        assertions = self.root / "assertions.json"
        matrix.dump(assertions, [{**common, "name": "横向位置", "path": [*rect, 0]},
                                 {**common, "name": "行宽", "path": [*rect, 2], "equals": 2}])
        status, report = self.report("--assertions", assertions)
        self.assertEqual(1, status)
        self.assertEqual({"改善": 1, "回归": 1}, report["assertionSummary"])

    def test_combination_suite_keeps_all_requested_interactions(self):
        out = self.root / "combinations"
        self.assertEqual(0, self.run_cli("combinations", "--out", out, "--seed", 115))
        manifest = matrix.read_json(out / "manifest.json")
        plans = manifest["combinationPlan"]
        self.assertEqual(640, plans["width"]["possible"])
        self.assertEqual(174, plans["width"]["covered"])
        self.assertEqual(0, plans["width"]["missing"])
        self.assertEqual(8, plans["inlinePaint"]["selected"])
        self.assertEqual(0, plans["inlinePaint"]["missing"])
        self.assertEqual(sum(plan["selected"] for plan in plans.values()), len(manifest["cases"]))
        self.assertEqual({("default",), ("snapshot",)}, {tuple(case["presets"]) for case in manifest["cases"]})

    def test_repeat_reports_same_within_capture_scope_only(self):
        self.capture("baseline")
        self.capture("candidate")
        status, report = self.report()
        self.assertEqual(0, status)
        self.assertEqual("一致", report["results"][0]["status"])
        self.assertIn("命中", report["results"][0]["unverifiedLayers"])


if __name__ == "__main__":
    unittest.main()
