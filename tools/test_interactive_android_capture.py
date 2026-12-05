"""交互采集 ZIP/请求/身份边界的轻量回归；不调用 Gradle 或连接手机。"""

import io
import json
from pathlib import Path
import stat
import tempfile
from types import SimpleNamespace
import unittest
from unittest.mock import patch
import warnings
from xml.etree import ElementTree as ET
from zipfile import ZipFile, ZipInfo

import build_interactive_android_capture as capture


IDENTITY = dict(checkoutHead="9" * 40, productionSourceSha256="a" * 64, captureSourceSha256="b" * 64)


def request(**changes):
    return dict(name="样本.epub", width=358, height=812, fontSize=18, **IDENTITY) | changes


def archive(entries=None):
    buffer = io.BytesIO()
    with warnings.catch_warnings():
        warnings.simplefilter("ignore", UserWarning)
        with ZipFile(buffer, "w") as zip:
            for name, data in (entries or [(name, b"x") for name in capture.INPUT_NAMES]):
                zip.writestr(name, data)
    buffer.seek(0)
    return ZipFile(buffer)


def paragraph_fixture():
    """只模拟传输所需的新探针字段和 264 文件；不声称真实 TLR/像素验收。"""
    rows, files = [], {}
    for index in range(132):
        row = dict(index=index)
        for branch, prefix in (("production", "q"), ("independentGeneric", "g")):
            name = f"paragraph-generic-probe/{prefix}-{index}.png"
            files[name] = ("合成传输文件：" + name).encode()
            row[branch] = dict(pixels=dict(png=name, pngSha256=capture.sha256(files[name]).hexdigest()))
        rows.append(row)
    return dict(engine=dict(productionParagraphGenericProbe=dict(
        status="recorded", sampleCount=132, glyphVerdict="unsupported", records=rows))), files


class ZipBoundaryTests(unittest.TestCase):
    def test_exact_six_files(self):
        with archive() as zip:
            self.assertEqual(capture.check_zip(zip), capture.INPUT_NAMES)

    def test_missing_extra_paths_and_duplicate_are_rejected(self):
        standard = [(name, b"x") for name in capture.INPUT_NAMES]
        cases = [standard[:-1], standard + [standard[0]]]
        cases.extend(standard + [(name, b"x")] for name in ("../escape", "/request.json", "fonts/font.otf", "a\\request.json", "./request.json", "extra.json", "dir/"))
        for entries in cases:
            with self.subTest(names=[item[0] for item in entries]), archive(entries) as zip:
                with self.assertRaises(ValueError):
                    capture.check_zip(zip)

    def test_symbolic_link_and_empty_file_are_rejected(self):
        link = ZipInfo("request.json")
        link.create_system = 3
        link.external_attr = (stat.S_IFLNK | 0o777) << 16
        for replacement in ((link, b"target"), ("request.json", b"")):
            entries = [(name, b"x") for name in capture.INPUT_NAMES if name != "request.json"] + [replacement]
            with self.subTest(replacement=replacement), archive(entries) as zip:
                with self.assertRaises(ValueError):
                    capture.check_zip(zip)

    def test_actual_entry_limit_and_total_limit(self):
        def entry(name, size, flags=0):
            return SimpleNamespace(filename=name, file_size=size, flag_bits=flags, external_attr=0, is_dir=lambda: False)
        huge_request = SimpleNamespace(infolist=lambda: [entry("request.json", 65537)])
        encrypted = SimpleNamespace(infolist=lambda: [entry("request.json", 1, flags=1)])
        huge_total = SimpleNamespace(infolist=lambda: [entry(name, capture.member_limit(name)) for name in capture.INPUT_NAMES])
        for zip in (huge_request, encrypted, huge_total):
            with self.assertRaises(ValueError):
                capture.check_zip(zip)

    def test_result_only_accepts_flat_deterministic_pages(self):
        for name in ("layout.json", "s000-p001.png", "s1234-p1000.png", "interactive-result.json"):
            self.assertGreater(capture.member_limit(name, result=True), 0)
        for name in ("s0-p0.png", "pages/s000-p000.png", "../layout.json", "input.epub", "SourceHanSansSC-Regular.otf"):
            with self.assertRaises(ValueError):
                capture.member_limit(name, result=True)


class RequestTests(unittest.TestCase):
    def test_normal_request(self):
        capture.validate_request(request(), IDENTITY)

    def test_identity_cannot_be_supplied_for_other_build(self):
        for field in IDENTITY:
            with self.subTest(field=field), self.assertRaises(ValueError):
                capture.validate_request(request(**{field: "c" * 64}), IDENTITY)

    def test_fields_and_numeric_types_are_strict(self):
        bad = [request(extra="ignored"), {key: value for key, value in request().items() if key != "name"}]
        bad.extend(request(**{key: value}) for key, value in (
            ("width", True), ("height", 1.5), ("width", 0), ("height", 2049),
            ("fontSize", float("nan")), ("fontSize", float("inf")), ("fontSize", True),
            ("name", "../input.epub"), ("name", "a\\input.epub"), ("name", "a\x00.epub"),
            ("name", "a.txt"), ("name", "😀" * 100 + ".epub")))
        for value in bad:
            with self.subTest(value=value), self.assertRaises(ValueError):
                capture.validate_request(value, IDENTITY)


class RunnerAndIdentityTests(unittest.TestCase):
    def test_bridge_changes_only_final_declaration(self):
        original = "package test\n" + capture.DECLARATION + "\n override fun onStart() { verifyGlyphs() }\n}\n"
        transformed, changed = capture.open_runner(original)
        self.assertTrue(changed)
        self.assertEqual(transformed, original.replace(capture.DECLARATION, "open " + capture.DECLARATION))
        self.assertEqual(capture.open_runner(transformed), (transformed, False))
        for bad in ("unknown runner", original + original, transformed + original):
            with self.assertRaises(ValueError):
                capture.open_runner(bad)

    def test_installed_hash_is_compared_with_built_apk(self):
        expected = dict(packageName=capture.APP, apkSha256="c" * 64, signingCertificateSha256=["d" * 64])
        installed = dict(packageName=expected["packageName"], baseApkSha256=expected["apkSha256"], signingCertificateSha256=expected["signingCertificateSha256"], splitApks=[])
        capture.validate_installed(dict(installedPackage=installed), expected)
        for change in (dict(baseApkSha256="e" * 64), dict(signingCertificateSha256=[]), dict(packageName="dev.real.app"), dict(splitApks=["unexpected"])):
            with self.subTest(change=change), self.assertRaises(ValueError):
                capture.validate_installed(dict(installedPackage=installed | change), expected)

    def test_pack_produces_exact_six_files_and_preserves_bytes(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            epub = root / "样本.epub"
            epub.write_bytes(b"actual-epub-bytes")
            fonts = root / "fonts"
            fonts.mkdir()
            for name in capture.FONTS:
                (fonts / name).write_bytes(name.encode())
            args = SimpleNamespace(build=root, project=root, epub=epub, fonts=fonts, preset="snapshot", out=root / "input.zip")
            with patch.object(capture, "read_identity", return_value=(IDENTITY, {})), patch.object(capture, "load_capture", return_value=SimpleNamespace(PRESETS={"snapshot": (358, 812, 18)})):
                capture.pack_input(args)
            with ZipFile(args.out) as zip:
                self.assertEqual(capture.check_zip(zip), capture.INPUT_NAMES)
                self.assertEqual(zip.read("input.epub"), epub.read_bytes())
                capture.validate_request(json.loads(zip.read("request.json")), IDENTITY)
                for name in capture.FONTS:
                    self.assertEqual(zip.read(name), (fonts / name).read_bytes())

    def test_hosted_collection_requires_explicit_opt_in(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            identity_data = capture.json_bytes(IDENTITY)
            artifact = dict(buildIdentitySha256=capture.sha256(identity_data).hexdigest())
            evidence = dict(status="runner-finished", resultCode=-1, executionMode="hosted-original-instrumentation-onStart")
            zip_path = root / "result.zip"
            with ZipFile(zip_path, "w") as zip:
                zip.writestr("build-identity.json", identity_data)
                zip.writestr("interactive-result.json", capture.json_bytes(evidence))
                zip.writestr("request.json", capture.json_bytes(request()))
                zip.writestr("layout.json", b"{}")
            args = SimpleNamespace(out=root / "out", project=root / "source", build=root, zip=zip_path, epub=root / "input.epub", allow_hosted_runner=False)
            with patch.object(capture, "read_identity", return_value=(IDENTITY, artifact)), patch.object(capture, "load_capture") as loader:
                with self.assertRaisesRegex(ValueError, "allow-hosted-runner"):
                    capture.collect(args)
                loader.assert_not_called()
                self.assertFalse(args.out.exists())

    def test_failed_original_runner_is_never_published_as_success(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            identity_data = capture.json_bytes(IDENTITY)
            artifact = dict(buildIdentitySha256=capture.sha256(identity_data).hexdigest())
            zip_path = root / "failed.zip"
            with ZipFile(zip_path, "w") as zip:
                zip.writestr("build-identity.json", identity_data)
                zip.writestr("request.json", capture.json_bytes(request()))
                zip.writestr("layout.json", b"{}")
                zip.writestr("interactive-result.json", capture.json_bytes(dict(
                    status="runner-failed", resultCode=0, executionMode="hosted-original-instrumentation-onStart",
                    instrumentationStream="原 glyph 断言失败")))
            args = SimpleNamespace(out=root / "out", project=root / "source", build=root, zip=zip_path, epub=root / "input.epub", allow_hosted_runner=True)
            with patch.object(capture, "read_identity", return_value=(IDENTITY, artifact)), patch.object(capture, "load_capture") as loader:
                with self.assertRaisesRegex(ValueError, "原采集器未成功结束"):
                    capture.collect(args)
                loader.assert_not_called()
                self.assertFalse(args.out.exists())

    def test_manifest_keeps_class_package_separate_from_unique_app_id(self):
        with tempfile.TemporaryDirectory() as temporary:
            manifest = Path(temporary) / "AndroidManifest.xml"
            manifest.write_text('''<manifest xmlns:android="http://schemas.android.com/apk/res/android">
<application><activity android:name="dev.composeepub.demo.MainActivity" android:exported="true">
<intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter>
</activity></application><instrumentation android:name="old.Runner" android:targetPackage="dev.composeepub.demo.capture"/></manifest>''')
            package = capture.APP
            capture.wire_manifest(manifest, package)
            root = ET.parse(manifest).getroot()
            self.assertEqual(root.find("queries/package").get(capture.ANDROID + "name"), "dev.composeepub.demo")
            runner = root.findall("instrumentation")
            self.assertEqual(len(runner), 1)
            self.assertEqual(runner[0].get(capture.ANDROID + "name"), capture.RUNNER)
            self.assertEqual(runner[0].get(capture.ANDROID + "targetPackage"), package)
            activities = root.findall("application/activity")
            self.assertEqual(activities[0].get(capture.ANDROID + "exported"), "false")
            self.assertEqual(activities[1].get(capture.ANDROID + "name"), capture.ACTIVITY)
            self.assertEqual(activities[1].get(capture.ANDROID + "theme"), "@android:style/Theme.Material.Light.NoActionBar")
            self.assertIsNone(activities[0].find("intent-filter"))

    def test_partial_tools_overlay_preserves_other_original_probes(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            base, overlay = root / "base", root / "overlay"
            for directory in (base, overlay):
                (directory / "android_capture").mkdir(parents=True)
            (base / "android_capture/OriginalProbe.kt").write_text("原探针")
            (base / "android_capture/KeptProbe.kt").write_text("保持不动")
            (overlay / "android_capture/OriginalProbe.kt").write_text("其他代理的覆盖")
            (overlay / "android_capture/NewProbe.kt").write_text("新增探针")
            sources = capture.capture_sources(SimpleNamespace(TOOLS=base, _interactive_overlay=overlay))
            self.assertEqual(sources[Path("android_capture/OriginalProbe.kt")], overlay / "android_capture/OriginalProbe.kt")
            self.assertEqual(sources[Path("android_capture/KeptProbe.kt")], base / "android_capture/KeptProbe.kt")
            self.assertEqual(sources[Path("capture_android.py")], base / "capture_android.py")


class FormalPackageEvidenceTests(unittest.TestCase):
    def test_unavailable_formal_package_does_not_fail_capture(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            self.assertEqual(capture.validate_formal_snapshot(root), "not-recorded")
            for status in ("unsupported", "error"):
                (root / "installed-formal-apk.json").write_bytes(capture.json_bytes(dict(requestedPackageName="dev.composeepub.demo", status=status)))
                self.assertEqual(capture.validate_formal_snapshot(root), status)

    def test_formal_snapshot_requires_actual_bytes_and_certificate(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            snapshot = root / "installed-formal-base.apk"
            snapshot.write_bytes(b"actual-installed-formal-apk-bytes")
            record = dict(requestedPackageName="dev.composeepub.demo", status="available",
                          baseApkSha256=capture.file_sha(snapshot), signingCertificateSha256=["c" * 64])
            (root / "installed-formal-apk.json").write_bytes(capture.json_bytes(record))
            self.assertEqual(capture.validate_formal_snapshot(root), "available")
            for change in (dict(baseApkSha256="0" * 64), dict(signingCertificateSha256=[]), dict(requestedPackageName="other.app"), dict(status="unsupported")):
                (root / "installed-formal-apk.json").write_bytes(capture.json_bytes(record | change))
                with self.subTest(change=change), self.assertRaises(ValueError):
                    capture.validate_formal_snapshot(root)

    def test_apk_is_only_allowed_at_the_fixed_evidence_filename(self):
        self.assertEqual(capture.member_limit("installed-formal-base.apk", result=True), 256 * 1024**2)
        for name in ("another-app.apk", "../installed-formal-base.apk", "formal/base.apk"):
            with self.assertRaises(ValueError):
                capture.member_limit(name, result=True)


class ParagraphProbeTransportTests(unittest.TestCase):
    def test_old_layout_and_explicit_unsupported_keep_original_whitelist(self):
        self.assertEqual(capture.paragraph_probe_pngs({}), {})
        for status in ("unsupported", "error"):
            layout = dict(engine=dict(productionParagraphGenericProbe=dict(status=status)))
            self.assertEqual(capture.paragraph_probe_pngs(layout), {})
        with self.assertRaises(ValueError):
            capture.member_limit("paragraph-generic-probe/q-0.png", result=True)

    def test_only_all_264_recorded_relative_paths_are_allowed(self):
        layout, files = paragraph_fixture()
        entries = [("layout.json", capture.json_bytes(layout)), *files.items()]
        with archive(entries) as zip:
            allowed = capture.result_probe_pngs(zip)
            self.assertEqual(len(allowed), 264)
            self.assertEqual(set(allowed), set(files))
            self.assertEqual(capture.check_zip(zip, result=True, probe_pngs=allowed), {"layout.json", *files})

    def test_path_traversal_duplicate_or_incomplete_matrix_is_rejected(self):
        layout, _ = paragraph_fixture()
        for name in ("../q-0.png", "/paragraph-generic-probe/q-0.png", "paragraph-generic-probe/../q-0.png",
                     "paragraph-generic-probe\\q-0.png", "paragraph-generic-probe/g-0.png", "paragraph-generic-probe/q-132.png"):
            changed = json.loads(json.dumps(layout))
            changed["engine"]["productionParagraphGenericProbe"]["records"][0]["production"]["pixels"]["png"] = name
            with self.subTest(name=name), self.assertRaises(ValueError):
                capture.paragraph_probe_pngs(changed)
        for mutate in (lambda probe: probe["records"].pop(), lambda probe: probe["records"][1].update(index=0)):
            changed = json.loads(json.dumps(layout))
            mutate(changed["engine"]["productionParagraphGenericProbe"])
            with self.assertRaises(ValueError):
                capture.paragraph_probe_pngs(changed)

    def test_zip_missing_extra_duplicate_and_symbolic_link_are_rejected(self):
        layout, files = paragraph_fixture()
        allowed = capture.paragraph_probe_pngs(layout)
        standard = [("layout.json", capture.json_bytes(layout)), *files.items()]
        link = ZipInfo("paragraph-generic-probe/q-0.png")
        link.create_system = 3
        link.external_attr = (stat.S_IFLNK | 0o777) << 16
        cases = [standard[:-1], standard + [standard[-1]], standard + [("paragraph-generic-probe/extra.png", b"x")],
                 [(name, body) for name, body in standard if name != link.filename] + [(link, b"target")],
                 standard + [("paragraph-generic-probe/../escape.png", b"x")]]
        for entries in cases:
            with archive(entries) as zip, self.assertRaises(ValueError):
                capture.check_zip(zip, result=True, probe_pngs=allowed)

    def test_collect_restores_real_subdirectory_and_rejects_missing_or_changed_file(self):
        with tempfile.TemporaryDirectory() as temporary:
            root = Path(temporary)
            epub = root / "input.epub"
            epub.write_bytes(b"epub-fixture")
            layout, pngs = paragraph_fixture()
            layout["engine"].update(IDENTITY)
            layout["config"] = dict(fonts=[dict(file=name, sha256="f" * 64) for name in capture.FONTS])
            identity = capture.json_bytes(IDENTITY)
            request_bytes = capture.json_bytes(request())
            artifact = dict(packageName=capture.APP, apkSha256="c" * 64, signingCertificateSha256=["d" * 64],
                            buildIdentitySha256=capture.sha256(identity).hexdigest())
            evidence = dict(status="runner-finished", resultCode=-1, executionMode="hosted-original-instrumentation-onStart",
                            inputs={"input.epub": capture.file_sha(epub), "request.json": capture.sha256(request_bytes).hexdigest(),
                                    **{name: "f" * 64 for name in capture.FONTS}},
                            installedPackage=dict(packageName=capture.APP, baseApkSha256=artifact["apkSha256"],
                                                  signingCertificateSha256=artifact["signingCertificateSha256"], splitApks=[]))
            files = {"layout.json": capture.json_bytes(layout), "request.json": request_bytes, "build-identity.json": identity,
                     "interactive-result.json": capture.json_bytes(evidence), **pngs}
            for kind in ("valid", "missing", "changed"):
                zip_path = root / f"{kind}.zip"
                with ZipFile(zip_path, "w") as zip:
                    for name, body in files.items():
                        if kind == "missing" and name == "paragraph-generic-probe/q-0.png":
                            continue
                        zip.writestr(name, b"changed" if kind == "changed" and name == "paragraph-generic-probe/q-0.png" else body)
                args = SimpleNamespace(out=root / kind, project=root / "source", build=root, zip=zip_path, epub=epub, allow_hosted_runner=True)
                base = SimpleNamespace(validate_capture=lambda directory, _: json.loads((directory / "layout.json").read_bytes()))
                with patch.object(capture, "read_identity", return_value=(IDENTITY, artifact)), patch.object(capture, "load_capture", return_value=base):
                    if kind == "valid":
                        capture.collect(args)
                        self.assertEqual((args.out / "layout.json").read_bytes(), files["layout.json"])
                        self.assertEqual(len(list((args.out / "paragraph-generic-probe").glob("*.png"))), 264)
                        for name, body in pngs.items():
                            self.assertEqual((args.out / name).read_bytes(), body)
                    else:
                        with self.assertRaises(ValueError):
                            capture.collect(args)
                        self.assertFalse(args.out.exists())


if __name__ == "__main__":
    unittest.main()
