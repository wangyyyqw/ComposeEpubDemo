"""合成样书及真机报告的离线回归。"""
from pathlib import Path
import tempfile
import unittest
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from build_android_benchmark import create_books, prepare
from compare_android_benchmark import ACTIONS, BOOKS, compare


def report(duration):
    samples = [[f"{book}-{i}", phase, duration if i else 200_000_000]
               for book in BOOKS for phase in ("open", "reflow") for i in range(21)]
    samples.extend([["notes-20", "wait", duration] for _ in range(20)])
    samples.append(["mixed-20", "crossed", 1])
    resources = [[f"{name}-{i}", "closed", 1, 0, 0, 0, 0, 0] for name in BOOKS for i in range(21)]
    frames = [["mixed-20", phase, 12_000_000, 10_000_000, 0, 0] for phase in ACTIONS for _ in range(300)]
    return dict(source=str(duration), revision="测试", model="测试机", os="系统", hz=120, viewport="竖屏",
                density=480, probe="采集器", books={name: name for name in BOOKS}, peakPssKiB=1000,
                frames=frames, samples=samples, resources=resources)


class BenchmarkTest(unittest.TestCase):
    def test_baseline_probe_markers(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp)
            prepare(project, "005503d")
            code = (project / "epub-engine/src/commonMain/kotlin/dev/composeepub/demo/ui/ReaderSession.kt").read_text()
            self.assertLess(code.index('timer.sample("cascade")'), code.index("val coordinates = reusable?.coordinates"))

    def test_benchmark_probe_markers(self):
        from benchmark_probes import instrument
        root = Path(__file__).resolve().parents[1]
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp)
            ui = project / "epub-engine/src/commonMain/kotlin/dev/composeepub/demo/ui"
            ui.mkdir(parents=True)
            source = root / "epub-engine/src/commonMain/kotlin/dev/composeepub/demo/ui"
            for name in ("ReaderSession.kt", "BookFonts.kt"):
                (ui / name).write_text((source / name).read_text())
            instrument(project)
            code = (ui / "ReaderSession.kt").read_text()
            self.assertIn("fun benchmarkUsage()", code)
            self.assertIn("private class BenchmarkClock", code)
            self.assertIn('timer.sample("fonts")', code)
            self.assertLess(code.index('timer.sample("cascade")'), code.index("val coordinates = ChapterTextCoordinates", code.index("val prepared = cached ?: run")))
            self.assertIn('if (cached != null) timer.sample("cascade")', code)
            self.assertIn("fun benchmarkBytes()", (ui / "BookFonts.kt").read_text())

    def test_books(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            create_books(root)
            for name in BOOKS:
                with ZipFile(root / f"{name}.epub") as book:
                    package = ET.fromstring(book.read("EPUB/book.opf"))
                    entries = {item.get("id"): item.get("href") for item in package.findall(".//{*}item")}
                    chapters = package.findall(".//{*}itemref")
                    self.assertEqual(len(chapters), 2 if name == "mixed" else 5)
                    for item in chapters:
                        ET.fromstring(book.read("EPUB/" + entries[item.get("idref")]))

    def test_warmup_and_deadlines(self):
        result = compare(report(100_000_000), report(80_000_000))
        self.assertEqual("达标", result["status"])
        self.assertEqual(80, result["after"]["timed"]["mixed/open"]["p95Ms"])
        self.assertEqual(300, result["after"]["frames"]["turn"]["overBudget"])

    def test_incomplete_frames(self):
        after = report(78)
        after["frames"][0][-1] = 2
        after["frames"][-1][-2] = 1
        result = compare(report(100), after)
        self.assertEqual("证据不足", result["status"])
        self.assertEqual(["turn", "scroll"], result["insufficientFrames"])

    def test_guardrails(self):
        after = report(75)
        after["peakPssKiB"] = 1051
        after["samples"][122][-1] = after["samples"][124][-1] = 106
        result = compare(report(100), after)
        self.assertEqual("未达标", result["status"])
        self.assertEqual(2, len(result["failed"]))
        self.assertEqual("未达标", compare(report(100), report(81))["status"])

    def test_tail_and_resource_evidence(self):
        before, after = report(100), report(70)
        before["frames"][0][2] = 1
        after["resources"][0][6] = 20
        result = compare(before, after)
        self.assertEqual(2, len(result["failed"]))
        self.assertEqual(299, result["before"]["frames"]["turn"]["consecutiveOverBudget"])
        self.assertEqual(12, result["after"]["frames"]["turn"]["p99Ms"])
        self.assertEqual(1, len(result["after"]["resources"]["outstanding"]))

    def test_invalid_inputs(self):
        for change in (dict(probe="其他版本"), dict(hz=60), dict(error="超时"), dict(samples=[])):
            with self.assertRaises(ValueError):
                compare(report(100), dict(report(80), **change))
