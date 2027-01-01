"""无需 Flutter、Gradle 或手机的采集与比较行为回归。"""

from contextlib import redirect_stderr, redirect_stdout
from copy import deepcopy
from hashlib import sha256
import io
import json
from pathlib import Path
import struct
import subprocess
import sys
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import zlib

import capture_android
import capture_compose
from capture_validation import validate_capture
import compare_layout


def png(width=2, height=3):
    def chunk(kind, payload):
        return struct.pack(">I", len(payload)) + kind + payload + struct.pack(">I", zlib.crc32(kind + payload))
    header = struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)
    image = zlib.compress((b"\0" + b"\xff" * width * 4) * height)
    return b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", header) + chunk(b"IDAT", image) + chunk(b"IEND", b"")


def layout(digest):
    cfi = "epubcfi(/6/2!/4/2/1:0)"
    config = dict.fromkeys(compare_layout.CONFIG_FIELDS)
    config.update(pageWidth=2, pageHeight=3, dpr=1, baseLineHeight=None)
    return {
        "schemaVersion": 1, "sourceCoordinates": "chapter-anchor-utf16",
        "input": {"sha256": digest}, "config": config, "book": {"spineCount": 1},
        "chapters": [{"index": 0, "path": "OPS/chapter.xhtml", "sourceText": "甲📖乙", "utf16Length": 4,
                      "pageCount": 1, "pages": [{"index": 0, "startCfi": cfi, "endCfi": cfi,
                          "png": "s000-p000.png", "lines": [{"sourceRanges": [[0, 4]], "startCfi": cfi,
                              "endCfi": cfi, "hardBreak": False, "rect": [0, 0, 2, 3], "generated": []}]}]}],
    }


class CaptureValidationTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.addCleanup(self.directory.cleanup)
        self.root = Path(self.directory.name)
        self.epub = self.root / "input.epub"
        self.epub.write_bytes("同一份 EPUB".encode())
        self.data = layout(sha256(self.epub.read_bytes()).hexdigest())
        self.path = self.root / "layout.json"
        (self.root / "s000-p000.png").write_bytes(png())

    def save(self, data=None, name="layout.json"):
        path = self.root / name
        path.write_text(json.dumps(self.data if data is None else data), encoding="utf-8")
        return path

    def validate(self):
        self.save()
        return validate_capture(self.root, self.epub)

    def compare(self, candidate, *flags):
        baseline = self.save(name="baseline.json")
        other = self.save(candidate, "candidate.json")
        with patch.object(sys, "argv", ["compare_layout.py", str(baseline), str(other), *flags]), \
                redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            return compare_layout.main()

    def test_complete_capture_is_accepted(self):
        self.assertEqual(self.data, self.validate())

    def test_matching_lines_ignore_page_shift_and_ambiguous_starts(self):
        candidate = deepcopy(self.data)
        pages = candidate["chapters"][0]["pages"]
        pages.insert(0, {"lines": []})
        pages[1]["lines"][0]["rect"][3] += 1
        with redirect_stdout(io.StringIO()) as output:
            compare_layout.print_matching_lines(self.data, candidate, 0.5)
        self.assertIn("首尾均匹配 1 行，其中高度超差 1 行", output.getvalue())
        pages[0]["lines"].extend(pages[1]["lines"])
        self.assertEqual({}, compare_layout.unique_lines(candidate))

    def test_different_epub_is_rejected(self):
        self.data["input"]["sha256"] = "0" * 64
        with self.assertRaisesRegex(ValueError, "SHA-256"):
            self.validate()

    def test_missing_png_is_rejected(self):
        (self.root / "s000-p000.png").unlink()
        with self.assertRaisesRegex(ValueError, "页面不完整"):
            self.validate()

    def test_png_path_cannot_escape_capture_directory(self):
        self.data["chapters"][0]["pages"][0]["png"] = "../s000-p000.png"
        with self.assertRaisesRegex(ValueError, "PNG 文件名"):
            self.validate()

    def test_png_must_match_chapter_and_page(self):
        self.data["chapters"][0]["pages"][0]["png"] = "s001-p000.png"
        with self.assertRaisesRegex(ValueError, "PNG 文件名"):
            self.validate()

    def test_png_dimensions_match_actual_config(self):
        (self.root / "s000-p000.png").write_bytes(png(3, 3))
        with self.assertRaisesRegex(ValueError, "PNG 尺寸"):
            self.validate()

    def test_png_crc_and_truncation_are_rejected(self):
        complete = png()
        for invalid in (complete[:-1], complete[:20] + bytes([complete[20] ^ 1]) + complete[21:]):
            with self.subTest(invalid=invalid):
                (self.root / "s000-p000.png").write_bytes(invalid)
                with self.assertRaisesRegex(ValueError, "PNG"):
                    self.validate()

    def test_complete_spine_requires_all_indexes(self):
        self.data["book"]["spineCount"] = 2
        with self.assertRaisesRegex(ValueError, "spine"):
            self.validate()
        self.save()
        validate_capture(self.root, self.epub, complete_spine=False)

    def test_base_line_height_must_be_reported(self):
        del self.data["config"]["baseLineHeight"]
        with self.assertRaisesRegex(ValueError, "baseLineHeight"):
            self.validate()

    def test_utf16_surrogate_cannot_be_split(self):
        self.data["chapters"][0]["pages"][0]["lines"][0]["sourceRanges"] = [[0, 2]]
        with self.assertRaisesRegex(ValueError, "代理对"):
            self.validate()

    def test_config_mismatch_remains_failure_in_diagnostic_mode(self):
        candidate = deepcopy(self.data)
        candidate["config"]["defaultFallback"] = ["不同的真实链"]
        for mode in ("strict", "diagnose"):
            self.assertEqual(3, self.compare(candidate, "--compare-config", mode, "--checks", "--font-requests"))
        candidate["chapters"][0]["pages"][0]["lines"][0]["rect"][0] = 42
        self.assertEqual(3, self.compare(candidate, "--compare-config", "diagnose"))

    def test_missing_cfi_on_both_sides_cannot_pass(self):
        line = self.data["chapters"][0]["pages"][0]["lines"][0]
        line["startCfi"] = None
        self.assertEqual(1, self.compare(deepcopy(self.data)))

    def test_matching_layout_passes_and_input_mismatch_fails(self):
        self.assertEqual(0, self.compare(deepcopy(self.data)))
        candidate = deepcopy(self.data)
        candidate["input"]["sha256"] = "0" * 64
        self.assertEqual(2, self.compare(candidate))


class DesktopCaptureSourcesTest(unittest.TestCase):
    def test_desktop_backend_changes_are_part_of_production_digest(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory).resolve()
            desktop = root / "epubflux-engine/src/desktopMain/kotlin/DesktopBookFonts.kt"
            common = root / "epub-compose/src/commonMain/kotlin/ReaderPaper.kt"
            capture = root / "composeApp/src/desktopTest/kotlin/dev/composeepub/demo/capture/Capture.kt"
            script = root / "tools/capture_compose.py"
            for path in (desktop, common, capture, script,
                         *(root / "tools" / name for name in ("capture_presets.py", "capture_validation.py", "compare_layout.py"))):
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text("初始源码\n", encoding="utf-8")
            with patch.multiple(capture_compose, ROOT=root, __file__=str(script)):
                production, tool = capture_compose.source_digests()
                desktop.write_text("真实 macOS 字体回退已变更\n", encoding="utf-8")
                changed_production, same_tool = capture_compose.source_digests()
                self.assertNotEqual(production, changed_production)
                self.assertEqual(tool, same_tool)
                common.write_text("组件已变更\n", encoding="utf-8")
                component_production, same_tool = capture_compose.source_digests()
                self.assertNotEqual(changed_production, component_production)
                self.assertEqual(tool, same_tool)
                capture.write_text("采集入口已变更\n", encoding="utf-8")
                same_production, changed_tool = capture_compose.source_digests()
                self.assertEqual(component_production, same_production)
                self.assertNotEqual(tool, changed_tool)


class AndroidCaptureFailureTest(unittest.TestCase):
    def test_installed_apk_requires_same_signer_and_complete_contents(self):
        with tempfile.TemporaryDirectory() as directory:
            apk = Path(directory) / "capture.apk"
            apk.write_bytes(b"new build")
            for installed_bytes, actual_signer, error in (
                (b"new build", "ab" * 32, None),
                (b"old build", "ab" * 32, "内容 SHA-256"),
                (b"new build", "cd" * 32, "签名"),
            ):
                with self.subTest(installed=installed_bytes, signer=actual_signer), \
                        patch.object(capture_android.shutil, "which", return_value="apksigner"), \
                        patch.object(capture_android, "apk_signers", side_effect=[("ab" * 32,), (actual_signer,)]), \
                        patch.object(capture_android.subprocess, "run", side_effect=lambda command, **_: Path(command[-1]).write_bytes(installed_bytes)):
                    if error:
                        with self.assertRaisesRegex(ValueError, error):
                            capture_android.verify_installed_apk(["adb"], apk, "/data/app/base.apk")
                    else:
                        capture_android.verify_installed_apk(["adb"], apk, "/data/app/base.apk")

    def test_empty_signer_output_cannot_verify_two_unsigned_apks(self):
        with patch.object(capture_android.subprocess, "check_output", return_value="Verified\n"):
            with self.assertRaisesRegex(ValueError, "签名证书"):
                capture_android.apk_signers("apksigner", "capture.apk")

    def test_signer_digest_is_complete_and_case_normalized(self):
        with patch.object(capture_android.subprocess, "check_output", return_value=
                          "Signer #1 certificate SHA-256 digest: " + "AB" * 32 + "\n"):
            self.assertEqual(("ab" * 32,), capture_android.apk_signers("apksigner", "capture.apk"))

    def run_device(self, output, uninstall_fails=False):
        request = SimpleNamespace(manual_install=False, capture_timeout=7,
                                  epub=SimpleNamespace(read_bytes=lambda: b"epub"), fonts=Path("fonts"))
        with patch.object(capture_android, "install_probe"), patch.object(capture_android, "upload"), \
                patch.object(Path, "read_bytes", return_value=b"font"), \
                patch.object(capture_android.subprocess, "check_output", side_effect=output) as instrument, \
                patch.object(capture_android, "pull_layout"), \
                patch.object(capture_android, "uninstall_probe", side_effect=ValueError("卸载失败") if uninstall_fails else None) as uninstall, \
                patch.object(capture_android.subprocess, "run"), redirect_stdout(io.StringIO()):
            capture_android.device_capture(["adb"], Path("capture.apk"), request, {}, Path("capture"))
            self.assertEqual(7, instrument.call_args.kwargs["timeout"])
            uninstall.assert_called_once_with(["adb"], required=True)

    def test_successful_instrumentation_still_reports_cleanup_failure(self):
        with self.assertRaisesRegex(ValueError, "卸载失败"):
            self.run_device(["INSTRUMENTATION_CODE: -1\n"], uninstall_fails=True)

    def test_instrumentation_failure_is_reported(self):
        with self.assertRaisesRegex(ValueError, "未成功结束"):
            self.run_device(["INSTRUMENTATION_CODE: 0\n"])

    def test_instrumentation_timeout_is_reported(self):
        with self.assertRaises(subprocess.TimeoutExpired):
            self.run_device(subprocess.TimeoutExpired("instrument", 7))

    def test_cleanup_failure_does_not_replace_original_error(self):
        with patch.object(capture_android.subprocess, "run", side_effect=OSError("设备离线")), redirect_stderr(io.StringIO()):
            capture_android.uninstall_probe(["adb"], required=False)
            with self.assertRaisesRegex(ValueError, "未能卸载"):
                capture_android.uninstall_probe(["adb"], required=True)


class AndroidProbeSourcesTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name).resolve()
        self.tools = self.root / "tools"
        shared = self.root / capture_android.MODULE / "src/desktopTest" / capture_android.TEST_SOURCE
        shared.mkdir(parents=True)
        for name in capture_android.SHARED_SOURCES:
            (shared / name).write_text(f"// 共享 {name}\n", encoding="utf-8")
        native = self.tools / "android_capture"
        native.mkdir(parents=True)
        for name in ("AndroidLayoutCapture.kt", "CaptureFonts.kt", "NativeCaptureFonts.kt", "ProductionBookFontsProbe.kt", "NaturalMetricsProbe.kt"):
            (native / name).write_text(f"// {name}\n", encoding="utf-8")
        (native / "不应复制.txt").write_text("说明", encoding="utf-8")
        for name in ("capture_android.py", "capture_presets.py", "capture_validation.py", "compare_layout.py"):
            (self.tools / name).write_text(f"# {name}\n", encoding="utf-8")
        self.enterContext(patch.multiple(capture_android, ROOT=self.root, TOOLS=self.tools,
                                         __file__=str(self.tools / "capture_android.py")))

    def project(self, name):
        project = self.root / name
        android = project / capture_android.MODULE / "src/androidMain"
        android.mkdir(parents=True)
        (android / "AndroidManifest.xml").write_text('<manifest><application /></manifest>', encoding="utf-8")
        (project / capture_android.MODULE / "build.gradle.kts").write_text("// 隔离构建\n", encoding="utf-8")
        return project

    def test_all_android_probe_sources_are_staged_with_original_bytes(self):
        project = self.project("first")
        capture_android.add_probe(project)
        target = project / capture_android.MODULE / "src/androidMain" / capture_android.TEST_SOURCE
        self.assertEqual({"CaptureJson.kt", "CaptureLayout.kt", "CaptureStyles.kt", "CaptureMargins.kt", "CaptureFontNames.kt",
                          "AndroidLayoutCapture.kt", "CaptureFonts.kt", "NativeCaptureFonts.kt", "ProductionBookFontsProbe.kt", "NaturalMetricsProbe.kt"},
                         {path.name for path in target.iterdir()})
        for source in (self.tools / "android_capture").glob("*.kt"):
            self.assertEqual(source.read_bytes(), (target / source.name).read_bytes())

    def test_native_source_changes_are_part_of_capture_digest(self):
        first = capture_android.add_probe(self.project("first"))
        self.assertEqual(first, capture_android.add_probe(self.project("same")))
        source = self.tools / "android_capture/NativeCaptureFonts.kt"
        source.write_text("// 有序字体链真实变更\n", encoding="utf-8")
        self.assertNotEqual(first, capture_android.add_probe(self.project("changed")))

    def test_natural_metrics_probe_changes_are_part_of_capture_digest(self):
        first = capture_android.add_probe(self.project("first"))
        source = self.tools / "android_capture/NaturalMetricsProbe.kt"
        source.write_text("// 正式分页自然度量真实变更\n", encoding="utf-8")
        self.assertNotEqual(first, capture_android.add_probe(self.project("changed")))


if __name__ == "__main__":
    unittest.main()
