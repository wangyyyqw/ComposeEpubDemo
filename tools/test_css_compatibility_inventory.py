"""验证样式盘点、共享引用和参考集版本变化。"""

from contextlib import redirect_stdout
import io
from pathlib import Path
from shutil import copyfile
import sys
from tempfile import TemporaryDirectory
import unittest
from unittest.mock import patch
from zipfile import ZipFile

import css_compatibility as matrix
import css_compatibility_inventory as inventory


class InventoryTest(unittest.TestCase):
    def setUp(self):
        scratch = TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)

    def run_cli(self, module, *args):
        with patch.object(sys, "argv", ["css-compatibility", *map(str, args)]), redirect_stdout(io.StringIO()):
            return module.main()

    def suite(self, name, samples):
        source = self.root / f"{name}-source"
        source.mkdir()
        for number, style, expect in samples:
            case = f"{number}-style"
            matrix.dump(source / f"{case}.json",
                        {"name": case, "css": style, "html": "<p>原创样例</p>", "tags": [], "expect": expect})
        output = self.root / name
        self.assertEqual(0, self.run_cli(matrix, "import", "--cases", source, "--out", output))
        return output

    def test_inventory_keeps_spine_positions_and_reports_missing_import(self):
        old = self.suite("old", [("01", "p {color: blue}", None)])
        book = self.root / "book.epub"
        css = '@import "inner/extra.css" screen; @import url(missing.css); p {color: blue}'
        entries = matrix.epub_entries("样书", matrix.xhtml("样书", "<p>原创样例</p>", stylesheet=True), css)
        entries[matrix.OPF] = entries[matrix.OPF].replace('</spine>', '<itemref idref="chapter"/></spine>')
        entries["EPUB/inner/extra.css"] = 'p {width: 80%; background: url(../inside.png)}'
        entries["EPUB/inside.png"] = b"asset"
        with ZipFile(book, "w") as archive:
            for name, body in entries.items():
                archive.writestr(name, body)
        duplicate = self.root / "copy.epub"
        copyfile(book, duplicate)
        output = self.root / "inventory"
        self.assertEqual(0, self.run_cli(inventory, "inventory", "--suite", old, "--out", output,
                                        "--epub", duplicate, "--epub", book))
        result = matrix.read_json(output / "inventory.json")
        self.assertEqual(1, len(result["books"]))
        self.assertEqual(2, result["cachedCssScans"])
        chapter = result["books"][0]["chapters"][0]
        self.assertIn({"kind": "缺失", "path": "EPUB/missing.css", "from": matrix.CSS, "conditions": []},
                      chapter["stylesheets"])
        self.assertEqual("EPUB/inside.png", chapter["resources"][0]["path"])
        width = next(row for row in result["usage"] if row["property"] == "width")
        self.assertEqual(("新取值或属性", 1, 2, "未验证"),
                         (width["category"], width["books"], width["chapters"], width["verification"]))

    def test_disable_alternate_duplicate_cycle_and_oversize_are_explicit(self):
        book = self.root / "bounded.epub"
        body = '<link rel="alternate stylesheet" href="alternates.css"/>'
        body += '<style disabled="disabled">p {width: 99px}</style><p>原创样例</p>'
        css = '@import "copy.css"; @import "copy.css"; @import "large.css";'
        entries = matrix.epub_entries("样书", matrix.xhtml("样书", body, stylesheet=True), css)
        entries["EPUB/copy.css"] = '@import "author.css"; p {color: blue}'
        entries["EPUB/large.css"] = " " * (2 * inventory.MIB + 1)
        with ZipFile(book, "w") as archive:
            for name, contents in entries.items():
                archive.writestr(name, contents)
        report = inventory.inventory_book(book)
        chapter, = report["chapters"]
        self.assertEqual({"静态可读取", "备用", "禁用", "循环引用", "重复引用", "超过预算"},
                         {source["kind"] for source in chapter["stylesheets"]})
        self.assertEqual(["color"], [declaration["property"] for declaration in chapter["declarations"]])

    def test_reference_review_lists_added_removed_and_changed_values(self):
        old = self.suite("old", [("01", "p {color: blue}", {"pages": 1}), ("02", "", None)])
        new = self.suite("new", [("01", "p {color: red}", {"pages": 2}), ("03", "", None)])
        output = self.root / "review"
        self.assertEqual(0, self.run_cli(inventory, "review-reference", "--baseline", old,
                                        "--candidate", new, "--out", output))
        report = matrix.read_json(output / "reference-changes.json")
        self.assertEqual(["02-style"], report["removed"])
        self.assertEqual(["03-style"], report["added"])
        changed, = report["changed"]
        self.assertEqual([["color", "red", ["p"]]], changed["addedDeclarations"])
        self.assertEqual([["color", "blue", ["p"]]], changed["removedDeclarations"])
        self.assertEqual({"baseline": {"pages": 1}, "candidate": {"pages": 2}}, changed["metadataDifferences"]["expect"])


if __name__ == "__main__":
    unittest.main()
