from base64 import b64decode
from copy import deepcopy
from io import BytesIO
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from css_compatibility import CHAPTER, CSS, xhtml
from css_compatibility_controls import PATTERN_PNG, control_body, control_bytes, control_pages
from epub_adapt import png_decode


class ControlTests(unittest.TestCase):
    def test_fixed_override_and_independent_text(self):
        fixed = '<table class="fixed"><tr><td>首行</td></tr><tr><td>第二行第一格</td></tr></table>'
        auto = '<table class="auto"><tr><td>A&amp;B</td></tr></table>'
        result = control_body("33", fixed + auto)
        self.assertIn('<td>首行</td>', result)
        self.assertIn('<td style="width:90%">第二行第一格</td>', result)
        self.assertNotIn('class="auto"', result)
        self.assertIn('>A&amp;B</p>', result)
        with self.assertRaises(ValueError):
            control_body("33", fixed)

    def test_pattern_and_background_derivations_only_change_one_css_token(self):
        width, height, channels, rows = png_decode(b64decode(PATTERN_PNG))
        self.assertEqual((24, 24, 3), (width, height, channels))
        for y, row in enumerate(rows):
            left, right = ((255, 0, 0), (0, 0, 255)) if y < 8 else ((0, 255, 0), (255, 255, 0))
            self.assertEqual(bytes(left)*8 + bytes(right)*16, row)
        png = ("iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAIAAACQkWg2AAAAIklEQVR4nGM0TjvDQApgIkk1w6gG4"
               "gATkergYFQDMYBkDQB2OQGFVVAHNQAAAABJRU5ErkJggg==")
        for number, old, new in (("27", png, PATTERN_PNG),
                                  ("29", "linear-gradient(90deg, #00ff00, #000000)",
                                   "linear-gradient(180deg, #00ff00, #000000)")):
            with self.subTest(number=number), TemporaryDirectory() as temp:
                path = Path(temp) / "book.epub"
                css = f".box{{background:{old};margin:12px}}"
                with ZipFile(path, "w") as archive:
                    archive.writestr(CSS, css)
                    archive.writestr(CHAPTER, b"<p>fixture</p>")
                    archive.writestr("EPUB/extra", bytes(range(255)))
                with ZipFile(path) as original, ZipFile(BytesIO(control_bytes(path, number))) as derived:
                    self.assertEqual(original.namelist(), derived.namelist())
                    for entry in original.namelist():
                        expected = css.replace(old, new).encode() if entry == CSS else original.read(entry)
                        self.assertEqual(expected, derived.read(entry))
                with ZipFile(path, "w") as archive:
                    archive.writestr(CSS, css + css)
                with self.assertRaisesRegex(ValueError, "不唯一"):
                    control_bytes(path, number)

    def test_reject_modified_book_and_environment(self):
        with TemporaryDirectory() as temp:
            root = Path(temp)
            book = root / "original.epub"
            with ZipFile(book, "w") as archive:
                archive.writestr(CHAPTER, xhtml("原书", "<p>正文</p>", True))
                archive.writestr(CSS, "p { margin:0 }")
            (root / "inputs").mkdir()
            path = root / "inputs/39.epub"
            path.write_bytes(control_bytes(book, "39") + b"!")
            with self.assertRaisesRegex(ValueError, "派生"):
                control_pages(root, "39", book, {})
            path.write_bytes(control_bytes(book, "39"))
            reference = {"config": {"fonts": ["原字体"]}, "engine": {"runner": "compose-desktop-skia"}}
            sample = deepcopy(reference)
            with patch("css_compatibility_controls.validate_capture", return_value=sample):
                sample["config"]["fonts"] = ["其他字体"]
                with self.assertRaisesRegex(ValueError, "字体"):
                    control_pages(root, "39", book, reference)
                sample["config"] = reference["config"]
                sample["engine"]["runner"] = "other"
                with self.assertRaisesRegex(ValueError, "runner"):
                    control_pages(root, "39", book, reference)
