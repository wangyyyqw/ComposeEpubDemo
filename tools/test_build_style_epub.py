"""验证样式记录的整书收录、章节隔离与输入错误。"""

from pathlib import Path
from tempfile import TemporaryDirectory
import unittest
from xml.etree import ElementTree
from zipfile import ZipFile

from build_style_epub import GUIDE, NAV, OPF, build


class StyleBookTest(unittest.TestCase):
    def setUp(self):
        scratch = TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.book = self.root / "回归.epub"
        self.record(GUIDE, "black")

    def record(self, name, color):
        (self.root / f"{name}.css").write_text(f"p {{ color: {color} }}", encoding="utf-8")
        (self.root / f"{name}.html").write_text(f"<p>{color}</p>", encoding="utf-8")

    def test_guide_only(self):
        self.assertEqual(0, build(self.book, self.root))
        with ZipFile(self.book) as archive:
            self.assertEqual("mimetype", archive.namelist()[0])
            self.assertEqual(0, archive.getinfo("mimetype").compress_type)
            self.assertIn(GUIDE, archive.read(NAV).decode())

    def test_preserve_body_class(self):
        self.record("001-整页", "black")
        (self.root / "001-整页.html").write_text('<!-- 整页 --><body class="card"><p>甲</p></body>', encoding="utf-8")
        build(self.book, self.root)
        with ZipFile(self.book) as archive:
            root = ElementTree.fromstring(archive.read("EPUB/001/chapter.xhtml"))
            self.assertEqual(["card"], [node.get("class") for node in root.iterfind(".//{*}body")])

    def test_every_pair_has_its_own_stylesheet_and_ordered_navigation(self):
        self.record("002-蓝色", "blue")
        self.record("001-红色", "red")
        self.assertEqual(2, build(self.book, self.root))
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            nav = ElementTree.fromstring(archive.read(NAV))
            items = {node.get("id"): node.get("href") for node in opf.iterfind(".//{*}item")}
            paths = [items[node.get("idref")] for node in opf.iterfind(".//{*}itemref")]
            self.assertEqual([f"00{i}/chapter.xhtml" for i in range(3)], paths)
            self.assertEqual(paths, [node.get("href") for node in nav.iterfind(".//{*}a")])
            for href, color in zip(paths, ("black", "red", "blue")):
                chapter = ElementTree.fromstring(archive.read(f"EPUB/{href}"))
                self.assertEqual(color, chapter.findtext(".//{*}p"))
                link = chapter.find(".//{*}link").get("href")
                css = str(Path(href).with_name(link))
                self.assertIn(css, items.values())
                self.assertEqual(f"p {{ color: {color} }}", archive.read(f"EPUB/{css}").decode())

    def test_invalid_records_do_not_leave_a_partial_book(self):
        html = self.root / "001-正文.html"
        html.write_text("<p>正文</p>", encoding="utf-8")
        with self.assertRaisesRegex(FileNotFoundError, "001-正文.css"):
            build(self.book, self.root)
        self.record("001-正文", "red")
        for invalid in (" ", "<p>"):
            html.write_text(invalid, encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "001-正文"):
                build(self.book, self.root)
        self.record("001-正文", "red")
        self.record("001-标题", "blue")
        with self.assertRaisesRegex(ValueError, "编号重复"):
            build(self.book, self.root)
        self.assertFalse(self.book.exists())
