"""EPUB 真机适配流程的离线回归：不依赖手机、Chrome 或 Gradle。"""

import json
import struct
import tempfile
import unittest
import zipfile
import zlib
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import epub_adapt


class EpubAdaptTest(unittest.TestCase):
    def test_parse_index_and_latest_book(self):
        data = ('<?xml version="1.0"?><library version="5">'
                '<book id="a"><title>甲</title><cfi pageIndex="0" contentRevision="r1">'
                'epubcfi(/6/4!/4/2/2/1:0)</cfi></book>'
                '<book id="b" lastReadAt="100"><title>乙</title><cfi pageIndex="2" contentRevision="r2">'
                'epubcfi(/6/10!/4/2/2/2/2/1:0)</cfi></book>'
                '<book id="c" lastReadAt="200"><title>丙</title></book></library>')
        books = epub_adapt.parse_index(data.encode('utf-8'))
        self.assertEqual(['a', 'b', 'c'], [book['id'] for book in books])
        latest = max([book for book in books if book['cfi'] and book['lastReadAt']], key=lambda book: book['lastReadAt'])
        self.assertEqual('b', latest['id'])
        self.assertEqual(2, latest['pageIndex'])
        self.assertEqual('epubcfi(/6/10!/4/2/2/2/2/1:0)', latest['cfi'])
        self.assertEqual('r2', latest['contentRevision'])

    def test_spine_index_from_cfi(self):
        self.assertEqual(4, epub_adapt.spine_index_from_cfi('epubcfi(/6/10!/4/2/2/2/2/1:0)'))
        self.assertEqual(1, epub_adapt.spine_index_from_cfi('epubcfi(/6/4!/4/2/2/1:0)'))
        self.assertEqual(4, epub_adapt.spine_index_from_cfi('epubcfi(/6/10[item]!/4/2)'))
        self.assertIsNone(epub_adapt.spine_index_from_cfi('epubcfi(/4/2!/4/2)'))
        self.assertIsNone(epub_adapt.spine_index_from_cfi(''))

    def test_suggested_viewport_and_insets(self):
        self.assertEqual((1080, 2400), epub_adapt.parse_size('Physical size: 1080x2400'))
        self.assertAlmostEqual(2.8125, epub_adapt.parse_density('Physical density: 450'))
        dumpsys = (
            'InsetsFrameProvider: {id=#1, index=0, type=statusBars, source=FRAME, flags=[], '
            'insetsSize=Insets{left=0, top=116, right=0, bottom=0}}\n'
            'InsetsFrameProvider: {id=#2, index=0, type=navigationBars, source=FRAME, flags=[SUPPRESS_SCRIM], '
            'insetsSize=Insets{left=0, top=0, right=0, bottom=70}}\n'
        )
        insets = epub_adapt.parse_system_insets(dumpsys)
        self.assertEqual({'top': 116, 'bottom': 70, 'left': 0, 'right': 0}, insets)
        prefs = {'left': '10', 'top': '38', 'right': '10', 'bottom': '8', 'device-status': 'true',
                 'corners': {'top-left': 'chapter-title', 'top-right': 'chapter-page',
                             'bottom-left': 'hidden', 'bottom-right': 'progress'}}
        width, height, header_space, footer_space = epub_adapt.suggested_viewport(
            (1080, 2400), 2.8125, prefs, insets)
        self.assertEqual((364, 695, 22.0, 24.0), (width, height, header_space, footer_space))
        width, height, _, _ = epub_adapt.suggested_viewport(
            (1080, 2400), 2.8125, prefs, {'top': 150, 'bottom': 70})
        self.assertEqual((364, 683), (width, height))

    def test_reader_style_css(self):
        self.assertEqual(1.25, epub_adapt.reader_scale({'font-size': '20.0'}))
        css = epub_adapt.reader_style_css({'font-size': '20.0', 'line-height': '1.6', 'paragraph-spacing': '10.0'})
        self.assertIn('font-size: 20px !important', css)
        self.assertIn('-webkit-text-size-adjust: 100% !important', css)
        self.assertIn('body { line-height: 1.6 !important; }', css)
        self.assertIn('p.__epub_adapt_prose { line-height: 1.6 !important; margin-top: 10px !important; margin-bottom: 10px !important; }', css)
        self.assertNotIn(':where', css)
        self.assertNotIn('%%', css)
        plain = epub_adapt.reader_style_css({'font-size': '18', 'line-height': '1.4', 'paragraph-spacing': '0'})
        self.assertIn('font-size: 18px', plain)
        self.assertNotIn('margin-top', plain)

    def test_png_roundtrip_and_compare(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            width, height = 12, 10
            red = bytes((255, 0, 0)) * width
            blue = bytes((0, 0, 255)) * width
            device_rows = [red] * height
            browser_rows = [red] * 5 + [blue] * 5
            device = root / 'device.png'
            browser = root / 'browser.png'
            epub_adapt.png_write(device, width, height, device_rows)
            epub_adapt.png_write(browser, width, height, browser_rows)
            dw, dh, channels, rows = epub_adapt.png_decode(device.read_bytes())
            self.assertEqual((width, height, 3), (dw, dh, channels))
            self.assertEqual(device_rows, epub_adapt.png_rgb(dw, dh, channels, rows))
            report = epub_adapt.compare_images(device, browser, [0, 0, width, height], root, threshold=32)
            self.assertEqual(120, report['totalPixels'])
            self.assertEqual(60, report['mismatchPixels'])
            self.assertEqual(0.5, report['mismatchRatio'])
            self.assertEqual([0, 5, 12, 10], report['mismatchBoundingBox'])
            self.assertEqual(60, report['hotspots'][0]['mismatchPixels'])
            self.assertTrue((root / 'diff.png').is_file())
            self.assertTrue((root / 'compare-preview.png').is_file())
            self.assertTrue((root / 'device-content.png').is_file())
            self.assertTrue((root / 'hotspots' / 'hot-01.png').is_file())
            self.assertTrue(report['hotspots'][0]['crop'].startswith('hotspots/hot-'))
            preview_w, preview_h, _, _ = epub_adapt.png_decode((root / 'compare-preview.png').read_bytes())
            self.assertEqual(preview_w, 3 * 364)
            self.assertGreater(preview_h, 0)

    def test_compare_crops_device_and_resizes_nearest(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            device_rows = [bytes((255, 255, 255)) * 20 for _ in range(20)]
            device_rows[5] = bytes((255, 0, 0)) * 20
            browser_rows = [bytes((255, 255, 255)) * 10 for _ in range(10)]
            device = root / 'device.png'
            browser = root / 'browser.png'
            epub_adapt.png_write(device, 20, 20, device_rows)
            epub_adapt.png_write(browser, 10, 10, browser_rows)
            report = epub_adapt.compare_images(device, browser, [5, 5, 10, 10], root, threshold=32)
            self.assertEqual(100, report['totalPixels'])
            self.assertEqual(10, report['mismatchPixels'])

    def test_epub_preview_assets_and_zip_slip(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            epub = root / 'book.epub'
            with zipfile.ZipFile(epub, 'w') as archive:
                archive.writestr('META-INF/container.xml',
                                 '<container><rootfiles><rootfile full-path="OPS/content.opf"/></rootfiles></container>')
                archive.writestr('OPS/content.opf',
                                 '<package><manifest>'
                                 '<item id="c1" href="Text/Chapter%201.xhtml" media-type="application/xhtml+xml"/>'
                                 '<item id="c2" href="Text/Chapter2.xhtml" media-type="application/xhtml+xml"/>'
                                 '</manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>')
                archive.writestr('OPS/Text/Chapter 1.xhtml', '<html/>')
                archive.writestr('OPS/Text/Chapter2.xhtml', '<html/>')
            opf_path, chapters = epub_adapt.chapter_hrefs(epub, root)
            self.assertEqual('OPS/content.opf', opf_path)
            self.assertEqual(['OPS/Text/Chapter 1.xhtml', 'OPS/Text/Chapter2.xhtml'],
                             [chapter['href'] for chapter in chapters])
            evil = root / 'evil.epub'
            with zipfile.ZipFile(evil, 'w') as archive:
                archive.writestr('../escape.txt', 'x')
            with self.assertRaises(ValueError):
                epub_adapt.extract_epub(evil, root / 'out')
            self.assertFalse((root / 'escape.txt').exists())
            extracted = root / 'extracted'
            epub_adapt.extract_epub(epub, extracted)
            self.assertTrue((extracted / 'OPS/Text/Chapter 1.xhtml').is_file())

    def test_pull_book_uses_the_new_application_and_library(self):
        with tempfile.TemporaryDirectory() as tmp, patch.dict('os.environ', EPUB_ADAPT_CACHE=tmp):
            with patch.object(epub_adapt, 'adb', side_effect=['', b'book']) as adb:
                epub_adapt.pull_book('serial', {'id': 'b'}, Path(tmp))
                adb.assert_called_with('serial', ['exec-out', 'run-as', 'dev.epubflux', 'cat',
                                                  'files/EpubFlux/library/b/source.epub'], binary=True, timeout=300)
                self.assertEqual(b'book', (Path(tmp) / 'book.epub').read_bytes())

    def test_image_dimensions_and_foreground_package(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'sample.png'
            epub_adapt.png_write(path, 7, 5, [bytes((1, 2, 3)) * 7 for _ in range(5)])
            self.assertEqual((7, 5), epub_adapt.image_dimensions(path))
        activity = '  topResumedActivity=ActivityRecord{123 u0 dev.epubflux/.MainActivity t1}'
        with patch.object(epub_adapt, 'adb', return_value=activity):
            self.assertEqual('dev.epubflux', epub_adapt.foreground_package('serial'))
        window = '  mCurrentFocus=Window{1 u0 com.example.reader/com.example.reader.MainActivity}'
        with patch.object(epub_adapt, 'adb', return_value=window):
            self.assertEqual('com.example.reader', epub_adapt.foreground_package('serial'))

    def test_report_hints_and_engine_paint_order(self):
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            capture = {
                'book': {'title': '测试书', 'id': 'book-1', 'cfi': 'epubcfi(/6/8!/4/2)', 'pageIndex': 0},
                'preferences': {'font-size': '20.0', 'line-height': '1.6', 'paragraph-spacing': '10'},
                'contentRect': [28, 319, 1024, 1921],
                'device': {'paperCssSize': [384.0, 853.3333]},
            }
            info = {
                'bodyBackground': {'image': 'url("file:///nonexistent.jpg")', 'size': 'cover'},
                'inlineOverlaps': [{'text': '无光之海', 'overlap': [82.8, 15.5]}],
                'fixedBoxes': [{'selector': 'div.id2', 'width': '80px', 'height': '350px'}],
                'elements': [{'tag': 'H1', 'class': 'biaotiE1', 'rect': [101.8, 142.0, 263.6, 52.0],
                              'fontSize': '30px', 'lineHeight': '26px', 'backgroundColor': 'rgba(0, 0, 0, 0)',
                              'border': {'top': '0px', 'right': '0px', 'bottom': '0px', 'left': '0px'}, 'text': '第一卷 无光之海'}],
                'matchedCss': ['h1 { font-size: 30px; }'], 'cssFiles': ['file:///x/main.css'], 'failedImages': [],
            }
            render = {
                'chapter': {'href': 'OEBPS/Text/fm001.xhtml'}, 'spineIndex': 6, 'viewport': [364, 683],
                'readerScale': 1.25, 'styles': {'reader': {'image': 'browser/reader.png', 'info': info}},
            }
            compare = {
                'against': 'reader', 'threshold': 32, 'mismatchPixels': 100, 'totalPixels': 1000, 'mismatchRatio': 0.1,
                'meanChannelAbsDiff': 3.2, 'hotspots': [{'cell': [0, 0, 64, 64], 'mismatchPixels': 50, 'crop': 'hotspots/hot-01.png'}],
                'byStyle': {'original': {'mismatchPixels': 300, 'mismatchRatio': 0.3, 'meanChannelAbsDiff': 9.0},
                            'reader': {'mismatchPixels': 100, 'mismatchRatio': 0.1, 'meanChannelAbsDiff': 3.2}},
            }
            engine = {'pages': [{'lines': [{'text': '第一卷', 'rect': [0, 0, 10, 10]}], 'backgrounds': [], 'borders': [], 'paintSteps': [
                {'type': 'text', 'paintOrder': 0}, {'type': 'background', 'paintOrder': 2, 'inlineOrder': 1, 'inline': True},
                {'type': 'text', 'paintOrder': 1},
            ]}]}
            (root / 'capture.json').write_text(json.dumps(capture, ensure_ascii=False), encoding='utf-8')
            (root / 'render.json').write_text(json.dumps(render, ensure_ascii=False), encoding='utf-8')
            (root / 'compare.json').write_text(json.dumps(compare, ensure_ascii=False), encoding='utf-8')
            (root / 'engine.json').write_text(json.dumps(engine, ensure_ascii=False), encoding='utf-8')
            epub_adapt.report(SimpleNamespace(out=str(root)))
            text = (root / 'report.md').read_text(encoding='utf-8')
            self.assertIn('行内层叠', text)
            self.assertIn('固定 px 版面框', text)
            self.assertIn('整页背景口径', text)
            self.assertIn('符合“上一行文字 → 行内背景 → 本行文字”', text)
            self.assertIn('relevant-css.txt', text)
            # 旧的错误顺序：行内背景排在上一行文字之前，应被探针检查标为异常。
            engine['pages'][0]['paintSteps'] = [
                {'type': 'background', 'paintOrder': 2, 'inlineOrder': 1, 'inline': True},
                {'type': 'text', 'paintOrder': 0}, {'type': 'text', 'paintOrder': 1},
            ]
            (root / 'engine.json').write_text(json.dumps(engine, ensure_ascii=False), encoding='utf-8')
            epub_adapt.report(SimpleNamespace(out=str(root)))
            text = (root / 'report.md').read_text(encoding='utf-8')
            self.assertIn('引擎行内绘制顺序异常', text)

    def test_png_decode_rgba_drops_alpha(self):
        with tempfile.TemporaryDirectory() as tmp:
            path = Path(tmp) / 'rgba.png'
            rows = [bytes((10, 20, 30, 255, 40, 50, 60, 0))]
            def chunk(kind, payload):
                return (struct.pack('>I', len(payload)) + kind + payload +
                        struct.pack('>I', zlib.crc32(kind + payload) & 0xffffffff))
            raw = zlib.compress(b'\x00' + rows[0])
            path.write_bytes(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', 2, 1, 8, 6, 0, 0, 0)) +
                             chunk(b'IDAT', raw) + chunk(b'IEND', b''))
            width, height, channels, decoded = epub_adapt.png_decode(path.read_bytes())
            self.assertEqual((2, 1, 4), (width, height, channels))
            self.assertEqual([bytes((10, 20, 30, 40, 50, 60))],
                             epub_adapt.png_rgb(width, height, channels, decoded))


if __name__ == '__main__':
    unittest.main()
