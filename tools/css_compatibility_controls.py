"""从冻结样例派生表格自然宽与行高对照，保留原始输入。"""

import argparse
from html import escape
from io import BytesIO
from pathlib import Path
import xml.etree.ElementTree as ET
from zipfile import ZipFile, ZipInfo

from capture_compose import capture
from capture_validation import validate_capture
from css_compatibility import CHAPTER, CSS, choose_cases, epub_entries, epub_input, output_directory, read_json, xhtml


def control_body(number, body):
    if number == "39":
        return "<div>首部守卫</div>" + body + "<div>尾部守卫</div>"
    prefix = ""
    if number == "33":
        fixed, marker, auto = body.partition('<table class="auto">')
        target = "<td>第二行第一格</td>"
        if not marker or fixed.count(target) != 1:
            raise ValueError("缺少固定表第二行或自动表")
        prefix = fixed.replace(target, '<td style="width:90%">第二行第一格</td>')
        body = marker + auto
    table = ET.fromstring(body)
    paragraphs = []
    for cell in table.findall("./tr/*"):
        weight = 700 if cell.tag == "th" else 400
        style = f"margin:0;font-size:13px;font-weight:{weight};white-space:nowrap;text-align:left"
        paragraphs.append(f'<p style="{style}">{escape("".join(cell.itertext()))}</p>')
    return prefix + "".join(paragraphs)


def control_bytes(epub, number):
    with ZipFile(epub) as archive:
        chapter = archive.read(CHAPTER).decode()
        css = archive.read(CSS).decode()
    body = chapter.split("<body>")[1].split("</body>")[0]
    title = "control-" + number
    entries = epub_entries(title, xhtml(title, control_body(number, body), True), css)
    output = BytesIO()
    with ZipFile(output, "w") as archive:
        for path, content in entries.items():
            archive.writestr(ZipInfo(path), content.encode())
    return output.getvalue()


def control_pages(root, number, epub, reference, mode="capture"):
    path = root / "inputs" / f"{number}.epub"
    if path.read_bytes() != control_bytes(epub, number):
        raise ValueError(f"{number} 对照书与冻结样例派生结果不符")
    sample = validate_capture(root / mode / number, path)
    expected = reference["config"].copy()
    if mode == "author":
        expected.update(baseFontFamilies=[], baseLineHeight=1.6, overrides={}, styleMode="author-css")
    if sample["config"] != expected:
        raise ValueError(f"{number} 对照视口、样式模式或字体与原采集不符")
    for key in ("runner", "productionSourceSha256", "captureSourceSha256", "javaRuntime",
                "os", "osVersion", "arch", "fontRequests"):
        if sample["engine"][key] != reference["engine"][key]:
            raise ValueError(f"{number} 对照采集环境不一致 {key}")
    chapter, = sample["chapters"]
    if chapter["path"] != CHAPTER:
        raise ValueError(f"{number} 对照章节路径不符")
    return chapter["pages"]


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("suite", "fonts", "out"):
        parser.add_argument("--" + key, type=Path, required=True)
    args = parser.parse_args()
    root = output_directory(args.out)
    cases = choose_cases(read_json(args.suite / "manifest.json"), ["32", "33", "39"], None)
    (root / "inputs").mkdir(parents=True)
    books = {}
    for case in cases:
        number = case["id"]
        path = root / "inputs" / f"{number}.epub"
        path.write_bytes(control_bytes(epub_input(args.suite, case), number))
        books[number] = path
    for mode, paths in (("capture", list(books.values())), ("author", [books["39"]])):
        capture(argparse.Namespace(epub=paths, fonts=args.fonts, out=root / mode,
                                   author_style=mode == "author", preset="snapshot", online=False))


if __name__ == "__main__":
    main()
