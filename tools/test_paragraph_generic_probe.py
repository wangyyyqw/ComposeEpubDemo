"""复算器反例测试；全部矩阵为合成数据，不作为设备或字形证据。"""

from copy import deepcopy
from hashlib import sha256
from pathlib import Path
import struct
import unittest
from unittest.mock import patch
import zlib

import verify_paragraph_generic_probe as verify


def synthetic_probe():
    rows = []
    for weight in (400, 523, 700):
        for style in ("normal", "italic"):
            for generic in verify.GENERICS:
                for text in (*verify.CANDIDATES, "甲"):
                    path = dict(input=dict(text=text, density=1, fontScale=1,
                                           style=dict(fontWeight=weight, fontStyle=style)),
                                comparableInput=dict(text=text, locale=None), geometry=dict(lineCount=1),
                                pixels=dict(width=256, height=128, argbSha256=generic, inkPixels=10, edgeInkPixels=0))
                    rows.append(dict(index=len(rows), generic=generic, requestedWeight=weight,
                                     requestedStyle=style, text=text, role="primary" if text == "甲" else "tail",
                                     sameParametersExceptFamily=True, production=deepcopy(path), independentGeneric=path))
    return dict(status="recorded", deviceExecution="recorded", diagnosticOnly=True,
                replacesProductionAcceptance=False, glyphVerdict="unsupported", localeChangedByProbe=False,
                candidateText=list(verify.CANDIDATES), primaryText="甲", sampleCount=len(rows), records=rows,
                releaseCheck=dict(status="passed", fixtureDeleted=True, remainingFiles=[]))


class MatrixVerificationTest(unittest.TestCase):
    def run_probe(self, probe):
        with patch.object(verify, "verify_pixels", side_effect=lambda directory, pixels, name: pixels):
            return verify.verify_probe(probe, Path("."))

    def test_full_matrix_compares_tail_and_primary_separately(self):
        result = self.run_probe(synthetic_probe())
        self.assertEqual(result["tail"], dict(match=120, different=0, inconclusive=0))
        self.assertEqual(result["primaryPixels"], dict(match=12, different=0, inconclusive=0))
        self.assertEqual(result["glyphVerdict"], "unsupported")

    def test_tail_pixel_difference_does_not_rewrite_glyph_verdict(self):
        probe = synthetic_probe()
        probe["records"][0]["production"]["pixels"]["argbSha256"] = "different"
        result = self.run_probe(probe)
        self.assertEqual(result["tail"]["different"], 1)
        self.assertEqual(result["glyphVerdict"], "unsupported")

    def test_equal_generic_references_are_inconclusive(self):
        probe = synthetic_probe()
        for row in probe["records"]:
            row["production"]["pixels"]["argbSha256"] = "same"
            row["independentGeneric"]["pixels"]["argbSha256"] = "same"
        self.assertEqual(self.run_probe(probe)["tail"]["inconclusive"], 120)

    def test_blank_or_clipped_canvas_is_inconclusive(self):
        for field, value in (("inkPixels", 0), ("edgeInkPixels", 1)):
            probe = synthetic_probe()
            probe["records"][0]["production"]["pixels"][field] = value
            self.assertEqual(self.run_probe(probe)["tail"]["inconclusive"], 1)

    def test_rejects_missing_or_duplicate_samples(self):
        probe = synthetic_probe()
        probe["records"].pop()
        with self.assertRaisesRegex(ValueError, "缺项"):
            self.run_probe(probe)
        probe = synthetic_probe()
        probe["records"][1] = deepcopy(probe["records"][0])
        with self.assertRaisesRegex(ValueError, "重复"):
            self.run_probe(probe)

    def test_rejects_false_glyph_acceptance_locale_change_and_release_failure(self):
        for field, value in (("glyphVerdict", "passed"), ("localeChangedByProbe", True),
                             ("replacesProductionAcceptance", True), ("candidateText", ["é"]),
                             ("deviceExecution", "pending")):
            probe = synthetic_probe()
            probe[field] = value
            with self.assertRaises(ValueError):
                self.run_probe(probe)
        probe = synthetic_probe()
        probe["releaseCheck"]["remainingFiles"] = ["reader-font-left.sfnt"]
        with self.assertRaisesRegex(ValueError, "释放"):
            self.run_probe(probe)

    def test_rejects_parameter_and_requested_style_differences(self):
        probe = synthetic_probe()
        probe["records"][0]["production"]["comparableInput"]["locale"] = "en-US"
        with self.assertRaisesRegex(ValueError, "参数"):
            self.run_probe(probe)
        probe = synthetic_probe()
        probe["records"][0]["production"]["input"]["style"]["fontWeight"] = 700
        with self.assertRaisesRegex(ValueError, "字重"):
            self.run_probe(probe)


def png_bytes(filter_type, color):
    def chunk(kind, content):
        return struct.pack(">I", len(content)) + kind + content + struct.pack(">I", zlib.crc32(kind + content))
    bpp = 4 if color == 6 else 3
    width, height = 256, 128
    row = bytes((37, 48, 59, 255) if bpp == 4 else (37, 48, 59)) * width
    previous, payload = bytes(len(row)), bytearray()
    for _ in range(height):
        filtered = bytearray()
        for index, value in enumerate(row):
            left, above = (row[index - bpp] if index >= bpp else 0), previous[index]
            upper_left = previous[index - bpp] if index >= bpp else 0
            estimate = left + above - upper_left
            distances = [abs(estimate - candidate) for candidate in (left, above, upper_left)]
            paeth = (left, above, upper_left)[distances.index(min(distances))]
            filtered.append((value - (0, left, above, (left + above) // 2, paeth)[filter_type]) & 255)
        payload.extend(bytes([filter_type]) + filtered)
        previous = row
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, color, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(payload)) + chunk(b"IEND", b""))


class PixelVerificationTest(unittest.TestCase):
    def test_recomputes_argb_for_all_filters_and_rgb_rgba(self):
        expected = sha256(struct.pack(">II", 256, 128) + bytes((255, 37, 48, 59)) * 256 * 128).hexdigest()
        for color in (2, 6):
            for method in range(5):
                with self.subTest(color=color, method=method):
                    result = verify.decode_argb_png(png_bytes(method, color))
                    self.assertEqual(result["argbSha256"], expected)
                    self.assertEqual(result["inkPixels"], 256 * 128)
                    self.assertEqual(result["edgeInkPixels"], 2 * 256 + 2 * 126)

    def test_rejects_bad_png_crc(self):
        broken = bytearray(png_bytes(0, 6))
        broken[25] ^= 1
        with self.assertRaisesRegex(ValueError, "CRC"):
            verify.decode_argb_png(broken)


if __name__ == "__main__":
    unittest.main()
