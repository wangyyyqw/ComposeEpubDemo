#!/usr/bin/env python3
"""把使用说明和全部成对的 CSS、HTML 记录合成一本样式回归 EPUB。"""

import argparse
from base64 import b64decode
from html import escape
from pathlib import Path
import re
from xml.etree import ElementTree
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

from css_compatibility import CONTAINER, NAV, OPF, ROOT, xhtml


STYLES = Path(__file__).with_name("epub_styles")
GUIDE = "000-使用说明"
LARGE_FONT = "Fonts/large-probe.ttf"
PROBE_FONT = "Fonts/probe.ttf"
UPPER_FONT = "Fonts/upper-probe.ttf"


def probe_font(path):
    """复用项目自制的多边形字形，仅在大型字体样例中补零至 33 MiB。"""
    source = ROOT / "composeApp/src/commonTest/kotlin/dev/composeepub/demo/epub/SyntheticEpubFonts.kt"
    function = "syntheticUpperTrueTypeFont" if path == UPPER_FONT else "syntheticTrueTypeFont"
    data = source.read_text(encoding="utf-8").split(f"fun {function}()", 1)[1].split('"""', 2)[1]
    font = b64decode(data)
    return font.ljust(33 * 1024 * 1024, b"\0") if path == LARGE_FONT else font


def chapters(directory):
    names = {path.stem for path in directory.iterdir() if path.suffix in (".css", ".html")}
    if GUIDE not in names:
        raise ValueError(f"{directory} 缺少 {GUIDE}")
    seen = set()
    # 首章替代文字样例只有放在书脊首位才能验证，其他章节仍按编号排序。
    for name in sorted(names, key=lambda item: (item != "054-首章独立图片封面", item)):
        if not re.fullmatch(r"[0-9]{3}-.+", name):
            raise ValueError(f"{name} 应使用三位编号和标题，如 001-标题")
        number = name[:3]
        if number in seen:
            raise ValueError(f"{name} 编号重复")
        seen.add(number)
        css = (directory / f"{name}.css").read_text(encoding="utf-8")
        html = (directory / f"{name}.html").read_text(encoding="utf-8")
        if not css.strip() or not html.strip():
            raise ValueError(f"{name} 的 CSS 和 HTML 均不能为空")
        chapter = xhtml(name, html, stylesheet=True)
        try:
            root = ElementTree.fromstring(chapter)
            body = root.find("{*}body")
            if body.find("{*}body") is not None:
                if len(body) != 1 or (body.text or "").strip() or (body[0].tail or "").strip():
                    raise ValueError(f"{name}.html 的 body 必须独占正文")
                chapter = xhtml(name, "", stylesheet=True).replace("<body></body>", html)
        except ElementTree.ParseError as exc:
            raise ValueError(f"{name}.html 不是有效的 XHTML 片段，{exc}") from exc
        # 保持已有回归书中的纯图章节路径。
        pictures = body.find(".//{*}img") is not None and not "".join(body.itertext()).strip()
        href = f"{number}/pictures.xhtml" if pictures else f"{number}/chapter.xhtml"
        # 此样例验证书脊文件名语义，必须保留原章文件名。
        if name == "051-固定宽度分卷封面":
            href = f"{number}/x1cover.xhtml"
        yield number, name, href, chapter, css, root.find(".//{http://www.w3.org/2000/svg}svg") is not None


def build(path, directory=STYLES):
    files = {"mimetype": "application/epub+zip", "META-INF/container.xml": CONTAINER}
    manifest = ['<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>']
    spine, links = [], []
    cover = None
    for number, name, href, chapter, css, has_svg in chapters(directory):
        files[f"EPUB/{href}"] = chapter
        files[f"EPUB/{number}/author.css"] = css
        svg = ' properties="svg"' if has_svg else ''
        manifest.append(f'<item id="ch{number}" href="{href}" media-type="application/xhtml+xml"{svg}/>')
        manifest.append(f'<item id="css{number}" href="{number}/author.css" media-type="text/css"/>')
        for font, prefix in ((LARGE_FONT, "font"), (PROBE_FONT, "probe"), (UPPER_FONT, "upper")):
            if font.lower() in css.lower():
                files[f"EPUB/{number}/{font}"] = probe_font(font)
                manifest.append(f'<item id="{prefix}{number}" href="{number}/{font}" media-type="font/ttf"/>')
        for index, asset in enumerate(sorted((directory / name).glob("*.m4a"))):
            path_in_book = f"{number}/Audio/{asset.name}"
            files[f"EPUB/{path_in_book}"] = asset.read_bytes()
            manifest.append(f'<item id="audio{number}-{index}" href="{escape(path_in_book)}" media-type="audio/mp4"/>')
        for index, asset in enumerate(sorted((directory / name).glob("*.png"))):
            path_in_book = f"{number}/Images/{asset.name}"
            files[f"EPUB/{path_in_book}"] = asset.read_bytes()
            properties = ""
            if asset.name == "cover.png":
                if cover:
                    raise ValueError(f"{cover} 和 {name} 重复声明封面")
                cover = name
                properties = ' properties="cover-image"'
            manifest.append(f'<item id="img{number}-{index}" href="{escape(path_in_book)}" '
                            f'media-type="image/png"{properties}/>')
        declaration = directory / f"{name}.properties"
        flags = declaration.read_text(encoding="utf-8").strip() if declaration.is_file() else ""
        attributes = f' properties="{escape(flags)}"' if flags else ""
        spine.append(f'<itemref idref="ch{number}"{attributes}/>')
        links.append(f'<li><a href="{href}">{escape(name)}</a></li>')
    files[NAV] = xhtml("目录", f'<nav epub:type="toc"><ol>{"".join(links)}</ol></nav>')
    files[OPF] = (
        '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">'
        '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
        '<dc:identifier id="id">urn:compose-epub:style-regression</dc:identifier>'
        '<dc:title>EPUB 样式适配回归</dc:title><dc:language>zh-CN</dc:language>'
        '<meta property="dcterms:modified">2026-12-28T00:00:00Z</meta></metadata>'
        f'<manifest>{"".join(manifest)}</manifest><spine>{"".join(spine)}</spine></package>'
    )
    with ZipFile(path, "x") as archive:
        for entry, content in files.items():
            archive.writestr(ZipInfo(entry), content, compress_type=ZIP_DEFLATED if entry.endswith(".ttf") else None)
    return len(spine) - 1


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path, help="仓外尚不存在的 .epub 文件")
    path = parser.parse_args().out.resolve()
    if path.suffix.lower() != ".epub" or path.is_relative_to(ROOT):
        parser.error("--out 须为仓外的 .epub 路径")
    try:
        count = build(path)
    except (OSError, ValueError) as exc:
        parser.error(str(exc))
    print(f"已生成 {path}，含使用说明和 {count} 条样式记录")


if __name__ == "__main__":
    main()
