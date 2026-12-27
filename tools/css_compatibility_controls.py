"""从冻结样例派生断行、间距、背景、表格自然宽与行高对照，保留原始输入。"""

import argparse
from html import escape
from io import BytesIO
from pathlib import Path
import xml.etree.ElementTree as ET
from zipfile import ZipFile, ZipInfo

from capture_compose import capture
from capture_validation import validate_capture
from css_compatibility_cjk_spacing import control_71
from css_compatibility import CHAPTER, CSS, choose_cases, epub_entries, epub_input, output_directory, read_json, xhtml


# 24×24 位图：左侧八列、上方八行分别分区，四区依次为红蓝、绿黄。
PATTERN_PNG = ("iVBORw0KGgoAAAANSUhEUgAAABgAAAAYCAIAAABvFaqvAAAAJklEQVR4nGP4z8CAFeEQxo1GDRrRBuG0"
               "gEQ0atCoQaMGjRpEoUEAa5I87t+u//QAAAAASUVORK5CYII=")


def background_control_bytes(archive, number):
    css = archive.read(CSS).decode()
    original = ('iVBORw0KGgoAAAANSUhEUgAAABAAAAAQCAIAAACQkWg2AAAAIklEQVR4nGM0TjvDQApgIkk1w6gG4'
                'gATkergYFQDMYBkDQB2OQGFVVAHNQAAAABJRU5ErkJggg==')
    before, after = {
        "27": (original, PATTERN_PNG),
        "29": ("linear-gradient(90deg, #00ff00, #000000)", "linear-gradient(180deg, #00ff00, #000000)"),
        "60": (".bleed {", ".bleed { background:blue; } .bleed-r { background:green; } .bleed {"),
    }[number.removesuffix("-none")]
    if number == "60-none":
        css = css.replace("duokan-bleed: left;", "duokan-bleed: none;").replace(
            "-duokan-bleed: right;", "-duokan-bleed: none;")
    if css.count(before) != 1:
        raise ValueError(f"{number} 冻结背景的对照目标不唯一或不存在")
    output = BytesIO()
    with ZipFile(output, "w") as derived:
        for item in archive.infolist():
            data = css.replace(before, after).encode() if item.filename == CSS else archive.read(item.filename)
            derived.writestr(item, data)
    return output.getvalue()


def control_body(number, body):
    if number == "20":
        if not body.startswith('<p class="hy" lang="en">hyphenation '):
            raise ValueError("缺少冻结断词例的英文首词")
        return ('<p class="hy" lang="en" style="width:68px">hyphenation</p>'
                '<p lang="en" style="width:68px;hyphens:manual">hy&#173;phen&#173;ation</p>'
                '<p class="hy" lang="en">hyphenation&#173;</p>'
                '<p class="hy" lang="en">hyphenation</p>')
    if number == "56":
        # 在原书的三个样式下统一去掉边界空格，再比较行首开标点和行尾相邻闭标点。
        mixed = "中A文1字」、甲"
        return ("".join(f'<p class="{name}">{mixed}</p>' for name in ("trim", "auto", "both"))
                + '<p style="text-spacing-trim:space-all">「甲乙」、</p><p class="trim">「甲乙」、</p>')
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
        if number in ("27", "29", "60", "60-none"):
            return background_control_bytes(archive, number)
        chapter = archive.read(CHAPTER).decode()
        css = archive.read(CSS).decode()
    body = chapter.split("<body>")[1].split("</body>")[0]
    title = "control-" + number
    if number == "71":
        body, css = control_71(body, css)
    else:
        body = control_body(number, body)
    entries = epub_entries(title, xhtml(title, body, True), css)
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
    cases = choose_cases(read_json(args.suite / "manifest.json"), ["20", "27", "29", "32", "33", "39", "56", "60", "71"], None)
    (root / "inputs").mkdir(parents=True)
    books = {}
    for case in cases:
        number = case["id"]
        path = root / "inputs" / f"{number}.epub"
        path.write_bytes(control_bytes(epub_input(args.suite, case), number))
        books[number] = path
        if number == "60":
            plain = root / "inputs" / "60-none.epub"
            plain.write_bytes(control_bytes(epub_input(args.suite, case), "60-none"))
            books["60-none"] = plain
    for mode, paths in (("capture", list(books.values())), ("author", [books["39"]])):
        capture(argparse.Namespace(epub=paths, fonts=args.fonts, out=root / mode,
                                   author_style=mode == "author", preset="snapshot", online=False))


if __name__ == "__main__":
    main()
