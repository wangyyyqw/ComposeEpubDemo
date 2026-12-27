from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

from css_compatibility import CHAPTER, CSS, xhtml
from css_compatibility_controls import control_body, control_bytes, control_pages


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
