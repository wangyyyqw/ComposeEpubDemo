#!/usr/bin/env python3
"""在指定路径生成原创 UTF-8 翻页夹具，使用 Python 标准库。"""

import argparse
from hashlib import sha256
from pathlib import Path
import struct
from xml.sax.saxutils import escape
from zipfile import ZipFile, ZipInfo
import zlib


CSS = """body { font-family: serif; margin: 0; }
h1 { font-size: 1.35em; margin: 0 0 .5em; }
p { margin: .35em 0; text-align: justify; }
p[dir="rtl"] { direction: rtl; text-align: start; }
.large { font-size: 1.25em; }
.label::before { content: '〔导读〕'; color: #225950; }
.icon { width: 18px; height: 12px; vertical-align: middle; }
"""

LONG_TEXT = (
    "清早的风穿过长廊，门口的纸灯还亮着。值班人沿石阶向上走，"
    "在第二扇窗边停下来，记下潮水的高度、风向与出海时间。"
    "一艘小船从雾里驶来，他把写好的便笺夹在蓝色封面里，留给下一班的人。"
)


def xhtml(title, body, language="zh-CN"):
    return (
        f'<html xmlns="http://www.w3.org/1999/xhtml" '
        f'xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="{language}" lang="{language}">\n'
        f'<head><meta charset="utf-8"/><title>{escape(title)}</title>'
        f'<link rel="stylesheet" href="reader.css"/></head>\n<body>{body}</body></html>\n'
    )


def long_chapter():
    paragraphs = [
        f'<p id="p{i:02d}">〔第一章·{i:02d}〕{LONG_TEXT} '
        f'<strong>Log {i:02d}</strong> · <span class="large">North Pier</span>。𠮷</p>'
        for i in range(1, 25)
    ]
    paragraphs.insert(8, '<p id="rtl" dir="rtl" lang="ar" xml:lang="ar">'
                      'مرحبا بالعالم، هذا سطر للقراءة. <bdi dir="ltr">Log 09</bdi> '
                      'وصل القارب إلى الميناء ١٢٣.</p>')
    paragraphs.insert(13, '<p id="image" class="label">图前 A'
                       '<img id="marker" class="icon" src="signal.png" alt="青色信号"/>'
                       '图后 B。<br/>换行后 C，链接到<a href="chapter2.xhtml#finish">第二章结尾</a>。</p>')
    return '<h1 id="first">第一章 · 潮汐日志</h1>\n' + '\n'.join(paragraphs)


def signal_png():
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data))

    pixels = b"\x00" + b"\x1f\x78\x70" * 3
    # 使用不压缩的 DEFLATE 块，避免压缩策略影响夹具摘要。
    payload = zlib.compress(pixels * 2, level=0)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 3, 2, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", payload) + chunk(b"IEND", b""))


def build(path):
    files = {
        "mimetype": "application/epub+zip",
        "META-INF/container.xml": """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="EPUB/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
        "EPUB/book.opf": """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="book-id">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="book-id">urn:uuid:036c6caf-0ccb-46fd-a23c-3e72eed87a24</dc:identifier>
<dc:title>潮汐日志</dc:title><dc:language>zh-CN</dc:language>
<dc:rights>CC0-1.0</dc:rights><meta property="dcterms:modified">2026-01-01T00:00:00Z</meta></metadata>
<manifest>
<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
<item id="first" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
<item id="last" href="chapter2.xhtml" media-type="application/xhtml+xml"/>
<item id="css" href="reader.css" media-type="text/css"/>
<item id="signal" href="signal.png" media-type="image/png"/>
</manifest><spine><itemref idref="first"/><itemref idref="last"/></spine></package>""",
        "EPUB/nav.xhtml": xhtml("目录", '<nav epub:type="toc"><h1>目录</h1><ol>'
                              '<li><a href="chapter1.xhtml#first">第一章 · 潮汐日志</a></li>'
                              '<li><a href="chapter2.xhtml#finish">第二章 · 归港</a></li></ol></nav>'),
        "EPUB/chapter1.xhtml": xhtml("潮汐日志", long_chapter()),
        "EPUB/chapter2.xhtml": xhtml("归港", '<h1>第二章 · 归港</h1>'
                                   '<p>〔第二章·01〕Ship 24 回到北码头。船员带回一只蓝色信封。</p>'
                                   '<p id="finish">〔全书结束〕Last page. عاد القارب。</p>'),
        "EPUB/reader.css": CSS,
        "EPUB/signal.png": signal_png(),
    }
    with ZipFile(path, "x") as archive:
        for name, data in files.items():
            # ZIP 条目使用固定时间与存储模式，重复生成可直接比较 EPUB 摘要。
            archive.writestr(ZipInfo(name), data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path, help="仓库外尚不存在的 .epub 路径")
    path = parser.parse_args().out.resolve()
    if path.suffix.lower() != ".epub" or path.is_relative_to(Path(__file__).resolve().parents[1]):
        parser.error("--out 须为仓库外的 .epub 路径")
    try:
        build(path)
    except OSError as exc:
        parser.error(str(exc))
    print(f"已生成 {path}，SHA-256 {sha256(path.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
