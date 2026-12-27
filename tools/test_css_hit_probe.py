"""命中报告的覆盖边界和单次采集入口。"""

import argparse
from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from css_hit_probe import (FIXED_BACKGROUND_METHOD, FIXED_BACKGROUND_TEST, FONT_VARIANT_METHOD, FONT_VARIANT_TEST,
                           LINK_CONTROL, TEST, Z_INDEX_METHOD, Z_INDEX_TEST, capture, summarize,
                           fixed_background_identity, font_variant_identity, verify_control_result, z_index_identity)


LINK = {"source": [0], "href": "#target", "kind": "Link"}
POINT = [12.0, 24.0]
CFI = "epubcfi(/6/2!/4/2/1:0)"


def sample(paged, scroll, *, kind="text", link=LINK, source=(0, 0), round_trip=True):
    return dict(kind=kind, link=link, source=list(source), domStart=0, domEnd=1,
                paged=paged, scroll=scroll, rangeRoundTrip=round_trip)


def hit(**extra):
    return dict(status="hit", point=POINT, cfiRoundTrip=True, cfiPage=0,
                actual=dict(source=[0, 0], offset=0, cfi=CFI, link=LINK), selection=[[10.0, 20.0, 15.0, 30.0]], **extra)


def uncovered(reason="outside-visible-clip-or-no-inner-point"):
    return dict(status="uncovered", reason=reason)


def report(cases):
    return dict(schemaVersion=1, unit="css-px / dom-utf16", config=dict(width=358, height=812, fontSize=18),
                cases=[dict(name=name, chapters=[dict(path="EPUB/chapter.xhtml", uncoveredLinks=[], pages=[
                    dict(page=0, uncovered=[], samples=samples)])]) for name, samples in cases.items()])


def control_xml(class_name=Z_INDEX_TEST, method_name=Z_INDEX_METHOD):
    return (f'<testsuite name="{class_name}" tests="1" failures="0" errors="0" skipped="0">'
            f'<testcase classname="{class_name}" name="{method_name}[desktop]"></testcase></testsuite>')


class HitProbeTest(unittest.TestCase):
    def test_counts_rejections_cropped_samples_and_mismatches_separately(self):
        paged = hit()
        scrolled = hit(anchor={"offset": 20})
        rejected = dict(status="rejected", reason="pointer-events", point=POINT, pointerExcluded=True, actual=None)
        mismatch = dict(status="mismatch", reason="different-source", point=POINT, actual={"source": [1, 2]})
        raw = report({"mixed": [sample(paged, scrolled), sample(rejected, rejected),
                                sample(uncovered(), uncovered()), sample(mismatch, paged, round_trip=False)]})
        totals = summarize(raw, ["mixed"])["totals"]
        for name in ("paged/hit", "paged/rejected", "paged/uncovered", "paged/mismatch", "paged/link/mismatch",
                     "rangeCfiMismatch", "missingScrollAnchor"):
            self.assertEqual(1, totals[name], name)
        self.assertEqual(2, totals["scroll/hit"])

    def test_does_not_accept_unproven_hit_or_cropped_point_as_covered(self):
        for invalid in (dict(hit(), cfiRoundTrip=False), dict(hit(), actual={"source": [1, 0], "cfi": CFI}),
                        dict(hit(), point=[90.0, 90.0]), dict(hit(), actual=dict(hit()["actual"], offset=1)),
                        dict(uncovered(), point=POINT), dict(status="rejected", point=POINT, pointerExcluded=False)):
            with self.subTest(invalid=invalid), self.assertRaises(ValueError):
                summarize(report({"mixed": [sample(invalid, hit())]}), ["mixed"])
        with self.assertRaisesRegex(ValueError, "未覆盖"):
            summarize(report({"one": []}), ["one", "two"])

    def test_launches_one_gradle_for_all_inputs_and_publishes_validated_report(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            manifest = dict(inputSha256="suite-fingerprint", cases=[])
            for name in ("01-body", "02-link", "15-font", "81-caps", "68-z-index-stacking", "82-border-image-background-attachment"):
                file = root / f"{name}.epub"
                file.write_bytes(name.encode())
                manifest["cases"].append(dict(name=name, id=name[:2], batch=1, epub=file.name,
                                               epubSha256=sha256(file.read_bytes()).hexdigest()))
            (root / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            out = root / "evidence.json"
            args = argparse.Namespace(suite=root, fonts=root, out=out, preset="snapshot", case=["01", "02"],
                                      batch=[], online=False, font_variant_control=False)
            with patch("css_hit_probe.subprocess.run") as launch:
                def write_result(command, *, env, cwd, check):
                    self.assertIn(TEST, command)
                    self.assertIn("--offline", command)
                    names = [Path(path).stem for path in env["COMPOSE_EPUB_HIT_INPUTS"].splitlines()]
                    expected_tests = [TEST]
                    controls = []
                    if "68-z-index-stacking" in names:
                        expected_tests.append(Z_INDEX_TEST)
                        controls.append((Z_INDEX_TEST, Z_INDEX_METHOD))
                    if "82-border-image-background-attachment" in names:
                        expected_tests.append(f"{FIXED_BACKGROUND_TEST}.{FIXED_BACKGROUND_METHOD}")
                        controls.append((FIXED_BACKGROUND_TEST, FIXED_BACKGROUND_METHOD))
                    if args.font_variant_control and {"15-font", "81-caps"} & set(names):
                        expected_tests.append(FONT_VARIANT_TEST)
                        controls.append((FONT_VARIANT_TEST, FONT_VARIANT_METHOD))
                    self.assertEqual(expected_tests, [command[i+1] for i, arg in enumerate(command) if arg == "--tests"])
                    if controls:
                        self.assertIn("--rerun", command)
                        self.assertIn("--init-script", command)
                        junit = Path(env["COMPOSE_EPUB_HIT_JUNIT"])
                        self.assertFalse(junit.exists())
                        junit.mkdir()
                        for cls, method in controls:
                            (junit / f"TEST-{cls}.xml").write_text(control_xml(cls, method), encoding="utf-8")
                    else:
                        self.assertNotIn("--init-script", command)
                        self.assertNotIn("COMPOSE_EPUB_HIT_JUNIT", env)
                    raw = report({name: [sample(hit(), hit(anchor={"offset": 20}))] for name in names})
                    raw["controls"] = report({LINK_CONTROL: [sample(hit(), uncovered())]})["cases"]
                    Path(env["COMPOSE_EPUB_HIT_OUT"]).write_text(json.dumps(raw), encoding="utf-8")

                launch.side_effect = write_result
                capture(args)
                launch.assert_called_once()
                for i, selected in enumerate((["68"], ["82"], ["68", "82"]), 2):
                    args.case = selected
                    args.out = root / f"controls-{i}.json"
                    capture(args)
                    self.assertEqual(i, launch.call_count)
                    result = json.loads(args.out.read_text(encoding="utf-8"))
                    for number, key, identity in (("68", "zIndexControl", z_index_identity),
                                                   ("82", "fixedBackgroundControl", fixed_background_identity)):
                        if number in selected:
                            self.assertEqual({**identity(), "passed": True}, result[key])
                        else:
                            self.assertNotIn(key, result)
                args.case = ["15", "81"]
                for enabled in (False, True):
                    args.font_variant_control = enabled
                    args.out = root / f"font-{enabled}.json"
                    capture(args)
                    result = json.loads(args.out.read_text(encoding="utf-8"))
                    if enabled:
                        self.assertEqual({**font_variant_identity(), "passed": True}, result["fontVariantControl"])
                    else:
                        self.assertNotIn("fontVariantControl", result)
            evidence = json.loads(out.read_text(encoding="utf-8"))
            self.assertNotIn("zIndexControl", evidence)
            self.assertEqual("suite-fingerprint", evidence["suiteSha256"])
            self.assertEqual(2, evidence["summary"]["caseCount"])
            self.assertEqual(2, evidence["summary"]["totals"]["paged/hit"])
            self.assertTrue(evidence["controlSummary"]["expectations"]["paged/hit"])
            self.assertFalse(evidence["controlSummary"]["expectations"]["paged/rejected"])

    def test_z_index_control_requires_fresh_unique_success(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            file = root / f"TEST-{Z_INDEX_TEST}.xml"
            with self.assertRaises(ValueError):
                verify_control_result(root, z_index_identity())
            valid = control_xml()
            for xml in (valid.replace('tests="1"', 'tests="0"'), valid.replace('skipped="0"', 'skipped="1"'),
                        valid.replace('failures="0"', 'failures="1"'), valid.replace('errors="0"', 'errors="1"'),
                        valid.replace('name="' + Z_INDEX_TEST, 'name="other', 1),
                        valid.replace('classname="' + Z_INDEX_TEST, 'classname="other'),
                        valid.replace(Z_INDEX_METHOD, "无关方法"), valid.replace("</testcase>", "<skipped/></testcase>"),
                        valid.replace("</testcase>", "<failure/></testcase>"),
                        valid.replace("</testcase>", "<error/></testcase>"),
                        valid.replace("</testsuite>", "<testcase/></testsuite>"), "<testsuite"):
                with self.subTest(xml=xml), self.assertRaises(ValueError):
                    file.write_text(xml, encoding="utf-8")
                    verify_control_result(root, z_index_identity())

    def test_fixed_background_rejects_wrong_method_in_same_class(self):
        with TemporaryDirectory() as directory:
            root = Path(directory)
            xml = root / f"TEST-{FIXED_BACKGROUND_TEST}.xml"
            xml.write_text(control_xml(FIXED_BACKGROUND_TEST, "其他背景测试"), encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "方法不匹配"):
                verify_control_result(root, fixed_background_identity())
