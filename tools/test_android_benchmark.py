"""合成样书及真机报告的离线回归。"""
from pathlib import Path
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET
from zipfile import ZipFile

from benchmark_probes import TEXT_MEASURE_FILES, instrument, instrument_pagination, instrument_preparation
from build_android_benchmark import create_books, prepare
from capture_android import ROOT, copy_project
from compare_android_benchmark import ACTIONS, BOOKS, compare, frame_stats, memory_diagnostic_stats, pss_stats, summarize

PAPER = Path("epub-compose/src/commonMain/kotlin/dev/epubflux/ui/ReaderPaper.kt")
UI_PATH = Path("src/commonMain/kotlin/dev/epubflux/ui")
UI = "epubflux-engine" / UI_PATH


def report(duration):
    samples = [[f"{book}-{i}", phase, duration if i else 200_000_000]
               for book in BOOKS for phase in ("open", "reflow") for i in range(21)]
    samples.extend([["notes-20", "wait", duration] for _ in range(20)])
    samples.append(["notes-20", "crossed", 1])
    samples.append(["notes-20", "scroll", duration])
    resources = [[f"{name}-{i}", "closed", 1, 0, 0, 0, 0, 0] for name in BOOKS for i in range(21)]
    frames = [["mixed-20", phase, 12_000_000, 10_000_000, 0, 0] for phase in ACTIONS for _ in range(300)]
    diagnostics = [dict(label="notes-20", direction=direction, chapter=chapter, settled=True,
                        handledTouchEvents=150 if direction else 0)
                   for direction, chapter in ((0, 0), (1, 1), (-1, 0), (1, 1), (-1, 0))]
    return dict(source=str(duration), revision="测试", model="测试机", os="系统", hz=120, viewport="竖屏",
                density=480, probe="采集器", books={name: name for name in BOOKS}, peakPssKiB=1000,
                frames=frames, samples=samples, resources=resources, scrollDiagnostics=diagnostics,
                pssSamples=[["startup", "startup", 900], ["mixed-0", "open", 1400]] +
                           [[f"{book}-{i}", "closed", 1000] for book in BOOKS for i in range(21)])


class BenchmarkTest(unittest.TestCase):
    def test_frame_deadlines_use_the_same_valid_frames_per_action(self):
        frames = [
            ["a", "turn", 10_000_000, budget, 0, 0]
            for budget in (8_000_000, 14_000_000, 14_000_001, 20_000_000)
        ] + [
            ["a", "turn", 10_000_000, 1_000_000, 1, 0],
            ["a", "turn", 0, 1_000_000, 0, 0],
            ["a", "turn", 10_000_000, 0, 0, 0],
            ["a", "hit", 10_000_000, 6_000_000, 0, 0],
        ]
        deadline = frame_stats(frames, "turn")["deadline"]
        self.assertEqual(dict(count=4, p50Ms=14.0000005, p95Ms=20, p99Ms=20, atOrBelow14Ms=2), deadline)
        self.assertEqual(dict(count=0, atOrBelow14Ms=0), frame_stats([], "scroll")["deadline"])

    def test_paper_timing_is_partitioned_per_round_without_adding_overlapping_work(self):
        before, after = report(100_000_000), report(75_000_000)
        timings = {"readyToFrame": 7, "frameToCommit": 13, "readyToPaperCommit": 20,
                   "paperPrepare": 4, "paperRecord": 3}
        rows = [[label, phase, 0, key, duration * 1_000_000]
                for label, phase, _ in after["samples"] if phase in ("open", "reflow")
                for key, duration in timings.items()]
        after["stages"] = rows
        with self.assertRaisesRegex(ValueError, "纸面计时仅在一侧"):
            compare(before, after)
        before["stages"] = rows
        phases = compare(before, after)["after"]["phases"]
        for key, duration in timings.items():
            self.assertEqual(duration, phases["mixed/open/" + key]["p50Ms"])
        for invalid in (rows[5:], rows[1:], rows[:-1], rows + rows[:1], rows[:-5] + [rows[-5][:4] + [1]] + rows[-4:]):
            after["stages"] = invalid
            with self.assertRaisesRegex(ValueError, "纸面"):
                compare(before, after)

    def test_paper_layers_join_exact_frame_and_ignore_unmatched_events(self):
        before, after = report(100), report(50)
        after["paperLayers"] = dict(
            frames=[[0, 5, 100], [1, 6, 100], [2, 6, 101], [3, 6, 101]],
            events=[["mixed-20", "turn", 5, 100, None], ["mixed-20", "turn", 5, 100, 2_000_000],
                    ["mixed-20", "turn", 6, 100, None], ["notes-20", "turn", 5, 100, None],
                    ["mixed-20", "turn", 7, 100, 0], ["mixed-20", "turn", 6, 101, None],
                    ["mixed-20", "hit", 5, 100, None]])
        result = compare(before, after)
        self.assertFalse(result["before"]["paperLayers"]["available"])
        phases = result["after"]["paperLayers"]["phases"]
        turn = phases["turn"]
        self.assertEqual((4, 2, 3), (turn["hits"], turn["misses"], turn["unmatchedEvents"]))
        self.assertEqual((2, 1, 1, 1), (turn["matchedFrames"], turn["framesWithMiss"],
                                       turn["overBudgetWithMiss"], turn["overBudgetHitOnly"]))
        self.assertEqual(1.0, turn["recording"]["p50Ms"])
        self.assertEqual(2.0, turn["overBudgetFrameRecording"]["p50Ms"])
        self.assertEqual(1, phases["hit"]["unmatchedEvents"])

    def test_paper_layers_report_scroll_batch_hits_recording_and_window_balance(self):
        before, after = report(100), report(50)
        after["frames"].append(["mixed-20", "scroll", 20_000_000, 10_000_000, 0, 0])
        after["paperLayers"] = dict(
            frames=[[len(after["frames"]) - 1, 11, 111]],
            events=[["mixed-20", "scroll", 11, 111, None], ["notes-20", "turn", 3, 30, None],
                    ["mixed-20", "scroll", 11, 111, 2_000_000],
                    ["mixed-20", "scroll", 11, 111, None], ["mixed-20", "scroll", 11, 111, None]],
            scrollBatches=[[1, 0, 1], [-1, 2, 3], [1, 3, 4], [-1, 4, 5]],
            scrollWindow=dict(created=8, released=8, peakLayers=3, peakLeases=2, endLayers=0, endLeases=0))
        paper = compare(before, after)["after"]["paperLayers"]
        scroll = paper["phases"]["scroll"]
        self.assertEqual((3, 1, 1), (scroll["hits"], scroll["misses"], scroll["overBudgetWithMiss"]))
        self.assertEqual(2.0, scroll["recording"]["p50Ms"])
        self.assertEqual([(1, 1, 0), (-1, 0, 1), (1, 1, 0), (-1, 1, 0)],
                         [(b["direction"], b["hits"], b["misses"]) for b in paper["scrollBatches"]])
        self.assertEqual(0.0, paper["scrollBatches"][1]["hitRate"])
        self.assertTrue(paper["scrollWindow"]["balanced"])
        self.assertTrue(paper["scrollWindow"]["endZero"])
        after["paperLayers"]["scrollWindow"].update(released=7, endLayers=1)
        self.assertIn("关闭后资源未释放", compare(before, after)["failed"])

    def test_paper_scroll_batches_and_window_reject_gaps_crossings_and_leaks(self):
        events = [["x", "scroll", 1, 1, None], ["x", "turn", 1, 2, None], ["x", "scroll", 1, 3, None]]
        valid = [[1, 0, 1], [-1, 2, 3], [1, 3, 3], [-1, 3, 3]]
        from compare_android_benchmark import paper_scroll_batches, paper_scroll_window
        self.assertEqual(2, sum(batch["count"] for batch in paper_scroll_batches(events, valid)))
        for batches in (valid[:-1], [[1, 0, 2], *valid[1:]], [[1, 0, 0], *valid[1:]],
                        [[1, 0, 1], [-1, 2, 2], [1, 1, 1], [-1, 3, 3]]):
            with self.assertRaises(ValueError):
                paper_scroll_batches(events, batches)
        self.assertTrue(paper_scroll_window(dict(created=3, released=2, peakLayers=2, peakLeases=2,
                                                  endLayers=1, endLeases=0))["balanced"])
        with self.assertRaisesRegex(ValueError, "不守恒"):
            paper_scroll_window(dict(created=3, released=1, peakLayers=2, peakLeases=2,
                                     endLayers=1, endLeases=0))

    def test_capture_and_benchmark_version_inputs(self):
        version = "sdk/version.txt"
        with tempfile.TemporaryDirectory() as tmp:
            capture, benchmark = Path(tmp) / "capture", Path(tmp) / "benchmark"
            copy_project(capture)
            self.assertEqual((ROOT / version).read_bytes(), (capture / version).read_bytes())
            revision = subprocess.check_output(["git", "rev-parse", "HEAD"], cwd=ROOT, text=True).strip()
            prepare(benchmark, revision)
            expected = subprocess.check_output(["git", "show", f"{revision}:{version}"], cwd=ROOT)
            self.assertEqual(expected, (benchmark / version).read_bytes())
            src = benchmark / "composeApp/src/androidMain"
            activity = (src / "kotlin/BenchmarkActivity.kt").read_text()
            package = activity.split("package ", 1)[1].splitlines()[0]
            self.assertIn(f'{package}.BenchmarkActivity"', (src / "AndroidManifest.xml").read_text())
            self.assertIn(f"import {package}.ui.*", activity)

    def test_baseline_probe_markers(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp)
            prepare(project, "fda87ac2c42b4154d481747705dcaea114965754")
            self.assertFalse((project / "sdk/version.txt").exists())
            paper = next((project / "epub-compose/src/commonMain").rglob("ReaderPaper.kt")).read_text()
            self.assertIn("layerObserver", paper)
            self.assertEqual(1, paper.count('"paperPrepare"'))
            self.assertEqual(1, paper.count('"paperRecord"'))
            activity = (project / "composeApp/src/androidMain/kotlin/BenchmarkActivity.kt").read_text()
            engine = project / "epub-engine/src/commonMain/kotlin"
            api = next(engine.rglob("EpubEngine.kt")).read_text().split("package ", 1)[1].splitlines()[0]
            self.assertIn(f"import {api}.EpubEngine", activity)
            ui = next(engine.rglob("ReaderSession.kt")).parent
            code = (ui / "ReaderSession.kt").read_text()
            self.assertLess(code.index('timer.sample("cascade")'), code.index("val coordinates = reusable?.coordinates"))
            self.assertIn("if (!firstPageMeasured && added.isNotEmpty())", code)
            layout = ui.parent / "layout"
            self.assertIn("benchmarkTextMeasurement { measurer.measure(", (layout / "ParagraphLayout.kt").read_text())
            self.assertNotIn("withTextStyleCache", (layout / "BenchmarkTextMeasurement.kt").read_text())

    def test_benchmark_probe_markers(self):
        with tempfile.TemporaryDirectory() as tmp:
            project = Path(tmp)
            ui = project / UI
            ui.mkdir(parents=True)
            for name in ("ReaderSession.kt", "BookFonts.kt"):
                (ui / name).write_text((ROOT / UI / name).read_text())
            layout = ui.parent / "layout"
            layout.mkdir()
            for name in TEXT_MEASURE_FILES:
                path = layout / f"{name}.kt"
                path.write_text((ROOT / UI.parent / "layout" / path.name).read_text())
            (project / PAPER).parent.mkdir(parents=True)
            (project / PAPER).write_bytes((ROOT / PAPER).read_bytes())
            instrument(project)
            code = (ui / "ReaderSession.kt").read_text()
            self.assertIn("fun benchmarkUsage()", code)
            self.assertIn("private class BenchmarkClock", code)
            self.assertIn('timer.sample("fonts")', code)
            self.assertIn("prepareDisplayChapter(chapter, options, timer)", code)
            self.assertLess(code.index('timer?.sample("cascade")'), code.index("val coordinates = ChapterTextCoordinates",
                            code.index("private fun prepareDisplayChapter(")))
            cache_hit = 'if (cached != null) timer.sample("cascade")'
            self.assertEqual(1, code.count(cache_hit))
            self.assertLess(code.index("val cached = if (author.cacheable)"), code.index(cache_hit))
            self.assertLess(code.index(cache_hit), code.index("val styled = request.typography"))
            self.assertIn("fun benchmarkBytes()", (ui / "BookFonts.kt").read_text())
            self.assertIn("withBenchmarkTextMeasurement { measurer.measure(", (layout / "ParagraphLayout.kt").read_text())
            self.assertIn("ThreadLocal<BenchmarkFirstPage?>()", (project / "epubflux-engine/src/androidMain/kotlin/dev/epubflux/layout/BenchmarkTextMeasurement.android.kt").read_text())
            path = "kotlin/dev/epubflux/layout/BenchmarkTextMeasurement.kt"
            self.assertTrue((project / "epubflux-engine/src/commonMain" / path).is_file())
            self.assertFalse((project / "epubflux-engine/src/androidMain" / path).exists())

    def test_missing_or_duplicate_preparation_marker_aborts(self):
        source = (ROOT / UI / "ReaderSession.kt").read_text()
        marker = "        val prepared = cached ?: run {"
        for replacement in ("", marker * 2):
            with self.subTest(replacement=replacement), self.assertRaisesRegex(ValueError, "采集位置不唯一"):
                instrument_preparation(source.replace(marker, replacement))

    def test_first_nonempty_batch_is_measured_before_delivery(self):
        source = (ROOT / UI / "ReaderSession.kt").read_text()
        code = instrument_pagination(source)
        sample = 'pageTimer.sample("firstPage")'
        self.assertEqual(1, code.count(sample))
        start = code.index("var firstPageMeasured = false")
        callback = code.index("onStablePages = {", start)
        guard = code.index("if (!firstPageMeasured && added.isNotEmpty())", callback)
        self.assertLess(code.index("firstPageMeasured = true", guard), code.index(sample))
        self.assertLess(code.index(sample), code.index("pending.addAll(added)", callback))
        self.assertLess(code.index("val permitStart"), code.index("rendering.acquire(owner, priority)"))
        self.assertLess(code.index("benchmark.firstStable()", guard), code.index("benchmark.reportText()", guard))
        self.assertIn("acceptPages(index, result)\n                batch.content.benchmark.published(", code)

    def test_missing_or_duplicate_pagination_marker_aborts(self):
        source = (ROOT / UI / "ReaderSession.kt").read_text()
        callback = "                onStablePages = { added, complete ->"
        for replacement in ("", callback * 2):
            with self.subTest(replacement=replacement), self.assertRaises(ValueError):
                instrument_pagination(source.replace(callback, replacement))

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

    def test_scroll_prepares_published_neighbour_before_measured_swipes(self):
        code = (ROOT / "tools/android_benchmark/BenchmarkActivity.kt").read_text()
        start = code.index("private suspend fun scrollAcrossChapters(")
        gate = code.index("private suspend fun scrollReady(", start)
        setup, gestures = code[start:gate].split('val started = start("scroll")', 1)
        request = setup.index("reader.prepareScrollChapter(nextChapter)")
        published = setup.index("reader.publishedScrollHeight(nextChapter) > viewport")
        self.assertLess(request, published)
        complete = setup.index("reader.pageAt(lastPage) != null")
        count = setup.index("checkNotNull(reader.currentChapterPageCount)")
        target = setup.index("val startPage = PageTarget(0, pageCount - 2)")
        self.assertLess(complete, count)
        self.assertLess(count, target)
        self.assertIn("check(pageCount >= 2)", setup[count:target])
        self.assertNotIn("reader.currentPageIndex", setup)
        commit = setup.index("reader.commit(startPage)")
        self.assertLess(target, commit)
        self.assertLess(setup.index("awaitScrollNeighbour(reader, nextChapter)"), commit)
        self.assertLess(commit, setup.rindex("awaitScrollNeighbour(reader, nextChapter)"))
        self.assertNotIn("PageTarget(1, null)", setup)
        self.assertIn("reader.currentPage === reader.pageAt(startPage) && reader.scrollRestorePosition == null", setup)
        self.assertIn("repeat(4)", gestures)
        self.assertIn("repeat(6)", gestures)
        self.assertIn("reader.currentChapterIndex == nextChapter", gestures)
        self.assertLess(gestures.index("swipe(direction, observe)"), gestures.index("settleScroll(reader, observe)"))
        self.assertIn("InputDevice.SOURCE_TOUCHSCREEN", code)
        self.assertIn("MotionEvent.TOOL_TYPE_FINGER", code)
        diagnostics = code[gate:code.index("private suspend fun turnOnce(", gate)]
        self.assertIn("withTimeoutOrNull", diagnostics)
        self.assertIn("等待纸面提交", diagnostics)

    def test_scroll_without_crossing_is_insufficient_evidence(self):
        before, after = report(100), report(75)
        next(row for row in after["samples"] if row[1] == "crossed")[2] = 0
        result = compare(before, after)
        self.assertEqual("证据不足", result["status"])
        self.assertEqual(["滚动跨章"], result["insufficientFrames"])

    def test_scroll_crossed_without_return_is_not_frame_comparable(self):
        before, after = report(100), report(75)
        before["scrollDiagnostics"][2]["chapter"] = before["scrollDiagnostics"][4]["chapter"] = 1
        next(row for row in before["frames"] if row[1] == "scroll")[2] = 1
        result = compare(before, after)
        self.assertEqual("证据不足", result["status"])
        self.assertEqual(["滚动往返协议"], result["insufficientFrames"])
        self.assertEqual([], result["failed"])
        self.assertTrue(result["before"]["crossed"])
        self.assertFalse(result["scrollProtocolComparable"])
        protocol = result["before"]["scrollDiagnostics"]
        self.assertEqual([0, 1, -1, 1, -1], protocol["directions"])
        self.assertEqual(1, protocol["forwardTrips"])
        self.assertEqual(0, protocol["returnTrips"])
        self.assertTrue(protocol["settled"])
        self.assertEqual(299, result["before"]["frames"]["scroll"]["overBudget"])

    def test_scroll_protocol_requires_all_touches_and_stable_landings(self):
        for field, value in (("handledTouchEvents", 149), ("settled", False)):
            with self.subTest(field=field):
                before, after = report(100), report(75)
                after["scrollDiagnostics"][2][field] = value
                result = compare(before, after)
                self.assertFalse(result["scrollProtocolComparable"])
                self.assertEqual(1, result["after"]["scrollDiagnostics"]["returnTrips"])
                self.assertEqual(value is not False, result["after"]["scrollDiagnostics"]["settled"])

    def test_scroll_round_trip_keeps_existing_frame_threshold(self):
        before, after = report(100), report(75)
        next(row for row in before["frames"] if row[1] == "scroll")[2] = 1
        result = compare(before, after)
        self.assertTrue(result["scrollProtocolComparable"])
        self.assertEqual(2, result["before"]["scrollDiagnostics"]["returnTrips"])
        self.assertEqual(2, result["after"]["scrollDiagnostics"]["forwardTrips"])
        self.assertEqual(["scroll 超预算帧率上升"], result["failed"])

    def test_old_scroll_report_has_no_evidence_of_return(self):
        before, after = report(100), report(75)
        del before["scrollDiagnostics"]
        result = compare(before, after)
        self.assertTrue(result["before"]["crossed"])
        self.assertFalse(result["before"]["scrollDiagnostics"]["available"])
        self.assertIsNone(result["before"]["scrollDiagnostics"]["returnTrips"])
        self.assertEqual("证据不足", result["status"])

    def test_lost_hit_report_cannot_be_replaced_with_more_timed_hits(self):
        before, after = report(100), report(75)
        next(row for row in before["frames"] if row[1] == "hit")[-1] = 1
        before["samples"].extend([["mixed-20", "hit", 120] for _ in range(40)])
        result = compare(before, after)
        self.assertEqual(300, result["before"]["frames"]["hit"]["count"])
        self.assertEqual(40, result["before"]["actions"]["hit"]["count"])
        self.assertEqual(["hit"], result["insufficientFrames"])
        code = (ROOT / "tools/android_benchmark/BenchmarkActivity.kt").read_text()
        start = code.index("private suspend fun interactions(")
        end = code.index("private suspend fun scrollAcrossChapters(", start)
        crossing = code[start:end].split("reader.commit(PageTarget(0, null))", 1)[1]
        self.assertLess(crossing.index("reader.pageAt(next) != null"), crossing.index("turnOnce("))

    def test_warmup_and_deadlines(self):
        result = compare(report(100_000_000), report(80_000_000))
        self.assertEqual("达标", result["status"])
        self.assertEqual(80, result["after"]["timed"]["mixed/open"]["p95Ms"])
        self.assertEqual(300, result["after"]["frames"]["turn"]["overBudget"])

    def test_absolute_targets_keep_relative_result_and_use_peak_memory(self):
        before, after = report(100_000_000), report(80_000_000)
        before["peakPssKiB"] = after["peakPssKiB"] = 221 * 1024
        result = compare(before, after)
        self.assertEqual("达标", result["status"])
        targets = result["absoluteTargets"]
        self.assertEqual(7, len(targets))
        self.assertTrue(targets["mixedReflowP50Ms"]["passed"])
        self.assertFalse(targets["turnOverBudgetRatio"]["passed"])
        self.assertEqual(dict(value=221, limit=220, passed=False), targets["peakPssMiB"])

    def test_missing_evidence_cannot_pass_absolute_targets(self):
        after = report(80)
        after.pop("scrollDiagnostics")
        after["frames"][0][-1] = 1
        after["samples"] = [s for s in after["samples"] if s[1] != "wait"]
        targets = compare(report(100), after)["absoluteTargets"]
        for name in ("scrollOverBudgetRatio", "turnOverBudgetRatio", "waitP50Ms"):
            self.assertIsNone(targets[name]["passed"])

    def test_pss_peak_and_close_samples_are_reported_separately(self):
        stats = pss_stats([["startup", "startup", 900], ["plain-0", "open", 1400],
                           ["plain-0", "closed", 1100], ["plain-1", "closed", 1200]])
        self.assertEqual({"label": "plain-0", "phase": "open", "pssKiB": 1400}, stats["peak"])
        self.assertEqual({"count": 2, "p50KiB": 1150, "p95KiB": 1200, "maxKiB": 1200}, stats["afterClose"])
        with self.assertRaises(ValueError):
            pss_stats([["plain-0", "closed", 0]])

    def test_peak_memory_diagnostic_links_to_global_pss_sample_without_changing_pss(self):
        data = report(100)
        data["peakPssKiB"] = 1400
        data["peakMemoryDiagnostic"] = dict(
            label="mixed-0", phase="open", sampleIndex=1, pssKiB=1400,
            javaHeapUsedBytes=2_000_000, nativeHeapAllocatedBytes=3_000_000,
            gcCountBefore=4, gcCountAfter=5)
        result = summarize(data)
        self.assertEqual(1400, result["peakPssKiB"])
        self.assertEqual({"label": "mixed-0", "phase": "open", "pssKiB": 1400}, result["pss"]["peak"])
        self.assertTrue(result["peakMemoryDiagnostic"]["gcChanged"])
        self.assertEqual(1, result["peakMemoryDiagnostic"]["sampleIndex"])

    def test_peak_memory_diagnostic_is_optional_and_missing_gc_counts_are_compatible(self):
        data = report(100)
        self.assertNotIn("peakMemoryDiagnostic", summarize(data))
        data["peakMemoryDiagnostic"] = dict(label="mixed-0", phase="open", sampleIndex=1, pssKiB=1400)
        data["peakPssKiB"] = 1400
        diagnostic = summarize(data)["peakMemoryDiagnostic"]
        self.assertIsNone(diagnostic["gcChanged"])
        self.assertNotIn("javaHeapUsedBytes", diagnostic)

    def test_peak_memory_diagnostic_rejects_wrong_sample_or_non_global_peak(self):
        data = report(100)
        data["peakPssKiB"] = 1400
        data["peakMemoryDiagnostic"] = dict(label="mixed-0", phase="open", sampleIndex=0, pssKiB=1400)
        with self.assertRaisesRegex(ValueError, "原始 PSS"):
            summarize(data)
        data["peakMemoryDiagnostic"].update(sampleIndex=2, phase="closed", pssKiB=1000)
        with self.assertRaisesRegex(ValueError, "全局 PSS"):
            summarize(data)

    def test_memory_diagnostic_reports_each_close_delay_and_heap_metrics(self):
        rows = [dict(label=f"book-{i}", point=point, pssKiB=1000 + i,
                     javaHeapUsedBytes=2000 + i, nativeHeapAllocatedBytes=3000 + i,
                     gcCount=i) for point in ("immediate", "250ms", "1000ms") for i in range(2)]
        stats = memory_diagnostic_stats(rows)
        self.assertEqual(2, stats["points"]["immediate"]["count"])
        self.assertEqual(1001, stats["points"]["1000ms"]["pssKiB"]["p95"])
        self.assertEqual(1, stats["points"]["250ms"]["gcCount"]["max"])
        with self.assertRaises(ValueError):
            memory_diagnostic_stats([dict(label="bad", point="later", pssKiB=-1)])

    def test_close_pss_p95_is_a_regression_gate(self):
        before, after = report(100), report(80)
        after["pssSamples"] = [[f"book-{i}", "closed", 1060] for i in range(63)]
        result = compare(before, after)
        self.assertIn("关书后 PSS P95 回退超限", result["failed"])

    def test_old_report_without_full_close_pss_is_insufficient(self):
        before, after = report(100), report(80)
        before.pop("pssSamples")
        after.pop("pssSamples")
        result = compare(before, after)
        self.assertEqual("证据不足", result["status"])
        self.assertIn("关书后 PSS", result["insufficientFrames"])

    def test_device_report_samples_pss_and_heap_at_startup_and_after_close(self):
        code = (ROOT / "tools/android_benchmark/BenchmarkActivity.kt").read_text()
        self.assertIn('recordPss("startup", "startup")', code)
        close = code[code.index('recordUsage(checkNotNull(closedReader), "closed")'):]
        self.assertLess(close.index("pagePublication = null"), close.index("awaitPaperFrame()"))
        self.assertLess(close.index("awaitPaperFrame()"), close.index('recordPss(label, "closed")'))
        for point in ('"immediate"', '"250ms"', '"1000ms"'):
            self.assertIn(f'recordMemoryDiagnostic(label, {point})', close)
        self.assertIn('Debug.getNativeHeapAllocatedSize()', code)
        self.assertIn('Debug.getRuntimeStat("art.gc.gc-count")', code)
        self.assertIn('.put("memoryDiagnostics", memoryDiagnostics)', code)
        self.assertIn('.put("pssSamples", pssSamples)', code)

    def test_tail_samples_keep_only_the_selected_round_and_chapter_stages(self):
        before, after = report(100_000_000), report(75_000_000)
        durations = {"notes-0": 600_000_000, "notes-2": 150_000_000, "notes-3": 175_000_000}
        for row in before["samples"]:
            if row[1] == "reflow" and row[0] in durations:
                row[2] = durations[row[0]]
        before["stages"] = [
            ["notes-2", "reflow", 0, "prepare", 9_000_000],
            ["notes-3", "reflow", 0, "firstPage", 60_000_000],
            ["notes-2", "open", 0, "prepare", 80_000_000],
            ["notes-2", "reflow", 1, "prepare", 40_000_000],
            ["notes-2", "reflow", 0, "cascade", 5_000_000],
            ["notes-2", "reflow", 0, "prepare", 4_000_000],
            ["notes-4", "reflow", 0, "prepare", 70_000_000],
        ]
        result = compare(before, after)
        self.assertEqual("达标", result["status"])
        self.assertEqual(150, result["before"]["timed"]["notes/reflow"]["p95Ms"])
        tail = result["before"]["tailSamples"]["notes/reflow"]
        self.assertEqual({"label": "notes-2", "totalMs": 150, "stages": [
            {"name": "prepare", "durationMs": 9}, {"name": "cascade", "durationMs": 5},
            {"name": "prepare", "durationMs": 4},
        ]}, tail["p95"])
        self.assertEqual({"label": "notes-3", "totalMs": 175, "stages": [
            {"name": "firstPage", "durationMs": 60},
        ]}, tail["slowest"])
        self.assertEqual([], result["after"]["tailSamples"]["notes/reflow"]["p95"]["stages"])

    def test_text_measurements_keep_counts_separate_and_ignore_other_chapter_and_warmup(self):
        before, after = report(100_000_000), report(75_000_000)
        next(row for row in after["samples"] if row[:2] == ["notes-2", "open"])[2] = 90_000_000
        after["textMeasurements"] = [
            ["notes-0", "open", 0, 999, 900_000_000],
            ["notes-2", "open", 1, 99, 90_000_000],
            ["notes-2", "open", 0, 7, 3_000_000],
            ["notes-3", "open", 0, 0, 0],
        ]
        result = compare(before, after)["after"]
        self.assertEqual([{"calls": 7, "wallMs": 3}], result["tailSamples"]["notes/open"]["slowest"]["textMeasurements"])
        self.assertEqual({"count": 2, "p50": 3.5, "p95": 7, "p99": 7}, result["textMeasurements"]["notes/open"]["calls"])
        self.assertEqual(1.5, result["textMeasurements"]["notes/open"]["wall"]["p50Ms"])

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
