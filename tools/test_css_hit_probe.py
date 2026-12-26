"""命中报告的覆盖边界和单次采集入口。"""

import argparse
from hashlib import sha256
import json
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch

from css_hit_probe import LINK_CONTROL, TEST, capture, summarize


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
            for name in ("01-body", "02-link"):
                file = root / f"{name}.epub"
                file.write_bytes(name.encode())
                manifest["cases"].append(dict(name=name, id=name[:2], batch=1, epub=file.name,
                                               epubSha256=sha256(file.read_bytes()).hexdigest()))
            (root / "manifest.json").write_text(json.dumps(manifest), encoding="utf-8")
            out = root / "evidence.json"
            args = argparse.Namespace(suite=root, fonts=root, out=out, preset="snapshot", case=[], batch=[], online=False)
            with patch("css_hit_probe.subprocess.run") as launch:
                def write_result(command, *, env, cwd, check):
                    self.assertIn(TEST, command)
                    self.assertIn("--offline", command)
                    names = [Path(path).stem for path in env["COMPOSE_EPUB_HIT_INPUTS"].splitlines()]
                    raw = report({name: [sample(hit(), hit(anchor={"offset": 20}))] for name in names})
                    raw["controls"] = report({LINK_CONTROL: [sample(hit(), uncovered())]})["cases"]
                    Path(env["COMPOSE_EPUB_HIT_OUT"]).write_text(json.dumps(raw), encoding="utf-8")

                launch.side_effect = write_result
                capture(args)
                launch.assert_called_once()
            evidence = json.loads(out.read_text(encoding="utf-8"))
            self.assertEqual("suite-fingerprint", evidence["suiteSha256"])
            self.assertEqual(2, evidence["summary"]["caseCount"])
            self.assertEqual(2, evidence["summary"]["totals"]["paged/hit"])
            self.assertTrue(evidence["controlSummary"]["expectations"]["paged/hit"])
            self.assertFalse(evidence["controlSummary"]["expectations"]["paged/rejected"])
