#!/usr/bin/env python3
"""生成正式竖排入口使用的原创 EPUB；字体由两端同一采集配置注入。"""

import argparse
from hashlib import sha256
from pathlib import Path
from zipfile import ZipFile, ZipInfo

from build_mixed_epub import signal_png, xhtml


CSS = """html, body, p, div { margin: 0; padding: 0; }
body { font-family: serif; font-size: 18px; line-height: 1.6; }
p { text-align: left; }
.rl { writing-mode: vertical-rl; }
.lr { writing-mode: vertical-lr; }
.short { height: 144px; }
.upright { text-orientation: upright; }
.sideways { text-orientation: sideways; }
.combine { text-combine-upright: digits; }
.large { font-size: 22.5px; font-weight: 700; }
.leaf { width: 18px; height: 12px; }
.page { break-after: page; }
.generated::before { content: '〔引〕'; }
.hidden { display: none; }
.frame { border: 1px solid #225950; padding: 3px; box-decoration-break: clone; }
.avoid { break-inside: avoid; }
"""


def chapters():
    long_text = "山川晨光映石階，甲乙丙丁向海行。" * 28
    return [
        ("basic", "横竖转换", '<p>横排前文。</p>'
         '<p class="rl short combine">右起甲A，2024年，𠮷。<br/>次列乙B。</p>'
         '<p class="lr short">左起丙C，横排结束前。</p><p>横排后文。</p>'),
        ("glyphs", "字向与对象", '<p class="rl short upright page">正立Ab12，𠮷。<span class="large">大小混排</span></p>'
         '<p class="lr short sideways page">侧躺甲Ab12，𠮷。</p>'
         '<p class="rl short combine generated page">甲12乙123丙2024丁123456。'
         '<span class="hidden">隐藏内容</span><ruby>山川<rt>さんせん</rt></ruby>'
         '图前<img class="leaf" src="signal.png" alt="青色信号"/>图后。</p>'),
        ("pages", "列带跨页", '<p style="height:45px">前页留高。</p>'
         f'<div class="frame"><p class="rl" style="height:180px">{long_text}</p></div>'
         '<p>右起段落后文。</p><div class="avoid">'
         f'<p class="lr" style="height:180px">{long_text}</p></div><p>全书结束。</p>'),
    ]


def build(path):
    content = chapters()
    manifest = ''.join(f'<item id="{key}" href="{key}.xhtml" media-type="application/xhtml+xml"/>'
                       for key, _, _ in content)
    spine = ''.join(f'<itemref idref="{key}"/>' for key, _, _ in content)
    links = ''.join(f'<li><a href="{key}.xhtml">{title}</a></li>' for key, title, _ in content)
    files = {
        "mimetype": "application/epub+zip",
        "META-INF/container.xml": '<container><rootfiles><rootfile full-path="EPUB/book.opf"/></rootfiles></container>',
        "EPUB/book.opf": '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">'
            '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
            '<dc:identifier id="id">urn:compose-epub:vertical-1</dc:identifier><dc:title>竖排行旅</dc:title>'
            '<dc:language>zh-CN</dc:language><dc:rights>CC0-1.0</dc:rights>'
            '<meta property="dcterms:modified">2026-12-04T00:00:00Z</meta></metadata>'
            f'<manifest>{manifest}<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
            '<item id="css" href="reader.css" media-type="text/css"/>'
            '<item id="image" href="signal.png" media-type="image/png"/>'
            f'</manifest><spine>{spine}</spine></package>',
        "EPUB/nav.xhtml": xhtml("目录", f'<nav epub:type="toc"><ol>{links}</ol></nav>'),
        "EPUB/reader.css": CSS,
        "EPUB/signal.png": signal_png(),
    }
    files.update({f"EPUB/{key}.xhtml": xhtml(title, body) for key, title, body in content})
    with ZipFile(path, "x") as archive:
        for name, data in files.items():
            archive.writestr(ZipInfo(name), data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path, help="仓外尚不存在的 EPUB 路径")
    path = parser.parse_args().out.resolve()
    if path.suffix.lower() != ".epub" or path.is_relative_to(Path(__file__).resolve().parents[1]):
        parser.error("--out 须为仓外的 .epub 路径")
    try:
        build(path)
    except OSError as error:
        parser.error(str(error))
    print(f"已生成 {path}，SHA-256 {sha256(path.read_bytes()).hexdigest()}")


if __name__ == "__main__":
    main()
