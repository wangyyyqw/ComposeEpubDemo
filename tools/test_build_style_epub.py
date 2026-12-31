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

    def test_description_packs_large_font_and_shared_artwork(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            font = opf.find(".//{*}item[@id='font014']")
            self.assertEqual("font/ttf", font.get("media-type"))
            path = font.get("href")
            self.assertIn(path.removeprefix("014/"), archive.read("EPUB/014/author.css").decode())
            self.assertGreater(archive.getinfo(f"EPUB/{path}").file_size, 32 * 1024 * 1024)
            self.assertIn("EPUB/006/Images/card.png", archive.namelist())
            self.assertIn("EPUB/011/Images/night.png", archive.namelist())

    def test_gallery_packs_font_posters_and_audio(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            items = {node.get("href"): node.get("media-type") for node in opf.iterfind(".//{*}item")}
            chapter = ElementTree.fromstring(archive.read("EPUB/023/chapter.xhtml"))
            self.assertIn("Fonts/probe.ttf", archive.read("EPUB/023/author.css").decode())
            self.assertEqual("font/ttf", items["023/Fonts/probe.ttf"])
            self.assertLess(archive.getinfo("EPUB/023/Fonts/probe.ttf").file_size, 1024 * 1024)
            icons = chapter.findall(".//{*}audio")
            self.assertEqual(2, len(icons))
            for icon in icons:
                self.assertEqual(icon.get("placeholder"), icon.get("activestate"))
                image = "023/" + icon.get("placeholder")
                audio = "023/" + icon.find("{*}source").get("src")
                self.assertEqual("image/png", items[image])
                self.assertEqual("audio/mp4", items[audio])
                self.assertIn("EPUB/" + image, archive.namelist())
                self.assertIn("EPUB/" + audio, archive.namelist())

    def test_credits_have_two_distinct_embedded_faces_and_a_background(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            items = {node.get("href"): node.get("media-type") for node in opf.iterfind(".//{*}item")}
            css = archive.read("EPUB/024/author.css").decode()
            for path in ("Fonts/probe.ttf", "Fonts/upper-probe.ttf", "Images/lake.png"):
                self.assertIn(path, css)
                self.assertEqual("font/ttf" if path.endswith(".ttf") else "image/png", items["024/" + path])
                self.assertIn("EPUB/024/" + path, archive.namelist())
            self.assertNotEqual(archive.read("EPUB/024/Fonts/probe.ttf"), archive.read("EPUB/024/Fonts/upper-probe.ttf"))

    def test_picture_chapters_have_distinct_paths_and_ordered_images(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            href = opf.find(".//{*}item[@id='ch015']").get("href")
            self.assertEqual("015/pictures.xhtml", href)
            chapter = ElementTree.fromstring(archive.read(f"EPUB/{href}"))
            sources = [node.get("src") for node in chapter.findall(".//{*}img")]
            self.assertEqual(["../006/Images/card.png", "../005/Images/cover.png"], sources)
            self.assertIn(href, archive.read(NAV).decode())

    def test_volume_cover_preserves_filename_and_width(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            href = "051/x1cover.xhtml"
            self.assertIn(href, archive.read(OPF).decode())
            root = ElementTree.fromstring(archive.read(f"EPUB/{href}"))
            self.assertEqual("900", root.find(".//{*}img").get("width"))

    def test_svg_img_uses_declared_cover(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            href = opf.find(".//{*}item[@id='ch052']").get("href")
            cover = opf.find(".//{*}item[@properties='cover-image']").get("href")
            root = ElementTree.fromstring(archive.read(f"EPUB/{href}"))
            image = root.find(".//{*}svg/{*}img")
            self.assertEqual(f"../{cover}", image.get("src"))

    def test_first_spine_cover_uses_alt_and_independent_image(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            self.assertEqual("ch054", opf.find(".//{*}itemref").get("idref"))
            href = opf.find(".//{*}item[@id='ch054']").get("href")
            root = ElementTree.fromstring(archive.read(f"EPUB/{href}"))
            image = root.find(".//{*}img")
            self.assertEqual("封面", image.get("alt"))
            self.assertEqual("../016/Images/sunrise.png", image.get("src"))
            self.assertIn("EPUB/016/Images/sunrise.png", archive.namelist())

    def test_only_explicit_spine_properties(self):
        self.assertEqual(270, build(self.book))
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            flags = {item.get("idref"): item.get("properties") for item in opf.iterfind(".//{*}itemref")
                     if item.get("properties")}
            self.assertEqual({"ch027": "duokan-page-fullscreen", "ch028": "rendition:layout-pre-paginated",
                              "ch053": "duokan-page-fullscreen",
                              "ch060": "duokan-page-fullscreen-spread-left",
                              "ch061": "duokan-page-fullscreen-spread-right",
                              "ch063": "duokan-page-fullscreen-spread-right",
                              "ch064": "duokan-page-fullscreen",
                              "ch075": "duokan-page-fullscreen"}, flags)

    def test_font_case_mismatch_survives_packaging(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            self.assertIn('url("fonts/probe.ttf")', archive.read("EPUB/036/author.css").decode())
            self.assertIn("EPUB/036/Fonts/probe.ttf", archive.namelist())
            self.assertNotIn("EPUB/036/fonts/probe.ttf", archive.namelist())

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

    def test_cover_references_original_and_packages_slim_as_sibling(self):
        build(self.book)
        with ZipFile(self.book) as archive:
            opf = ElementTree.fromstring(archive.read(OPF))
            items = list(opf.iterfind(".//{*}item"))
            covers = [item.get("href") for item in items if item.get("properties") == "cover-image"]
            self.assertEqual(["005/Images/cover.png"], covers)
            paths = {item.get("href") for item in items if item.get("media-type") == "image/png"}
            for name, size in (("cover.png", (700, 960)), ("cover~slim.png", (540, 1200))):
                href = f"005/Images/{name}"
                self.assertIn(href, paths)
                data = archive.read(f"EPUB/{href}")
                self.assertEqual(size, (int.from_bytes(data[16:20], "big"), int.from_bytes(data[20:24], "big")))
            chapter = ElementTree.fromstring(archive.read("EPUB/005/chapter.xhtml"))
            image = chapter.find(".//{*}image")
            self.assertEqual("Images/cover.png", image.get("{http://www.w3.org/1999/xlink}href"))
            self.assertEqual("svg", opf.find(".//{*}item[@id='ch005']").get("properties"))
            self.assertIsNone(opf.find(".//{*}itemref[@idref='ch005']").get("properties"))
            cover = ElementTree.fromstring(archive.read("EPUB/041/chapter.xhtml"))
            image = cover.find(".//{*}image")
            self.assertEqual("../005/Images/cover.png", image.get("{http://www.w3.org/1999/xlink}href"))
            self.assertIsNone(opf.find(".//{*}itemref[@idref='ch041']").get("properties"))
            plate = ElementTree.fromstring(archive.read("EPUB/042/chapter.xhtml"))
            self.assertEqual("Images/art.png", plate.find(".//{*}image").get("{http://www.w3.org/1999/xlink}href"))
            self.assertIsNone(opf.find(".//{*}itemref[@idref='ch042']").get("properties"))
            for path in ("042/Images/art.png", "042/Images/art~slim.png"):
                self.assertIn(path, paths)
                self.assertIn(f"EPUB/{path}", archive.namelist())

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
