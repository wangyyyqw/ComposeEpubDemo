#!/usr/bin/env python3
"""从 CSS 对照样例建立 EPUB 验证集，采集并比较正式桌面版布局。"""

import argparse
from collections import Counter
from hashlib import sha256
from html import escape
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from urllib.parse import quote
from xml.etree import ElementTree
from zipfile import ZipFile, ZipInfo

import capture_compose
from capture_presets import PRESETS
from capture_validation import page_pngs, validate_capture
from compare_layout import CHECKS, Difference, compare_check, compare_layout, config_differences, read_layout
from css_compatibility_combinations import generate_combinations

ROOT = Path(__file__).resolve().parents[1]
CHAPTER = "EPUB/chapter.xhtml"
CSS = "EPUB/author.css"
OPF = "EPUB/book.opf"
NAV = "EPUB/nav.xhtml"
CONTAINER = (
    '<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles>'
    f'<rootfile full-path="{OPF}" media-type="application/oebps-package+xml"/></rootfiles></container>'
)
BATCHES = (
    "01 03 09 21 22 23 39 46 47 58 61 98 99 113 115 117 118",
    "04 05 06 07 08 16 17 18 19 20 40 44 45 55 56 57 62 71 77 78 84 100 101 102 103 104 106 107 108 110 116",
    "11 12 14 30 31 32 33 34 35 38 41 42 43 59 63 64 66 67 86 90 91 92 93 94 109 112",
    "10 13 24 25 26 27 28 29 36 37 48 49 50 51 52 53 54 60 68 69 70 72 73 74 75 76 79 82 83 88 96 97 105 111 114",
    "02 15 80 81 89 95",
)
CASE_BATCH = {number: batch for batch, numbers in enumerate(BATCHES, 1) for number in numbers.split()}
MEDIA_PRESETS = {f"media-{width}": (width, 812, 18) for width in (399, 400, 401)}
MATRIX_PRESETS = {**PRESETS, **MEDIA_PRESETS}
LAYERS = ("解析", "级联", "布局", "分页", "实绘", "命中")
NAME = re.compile(r"[0-9]+-[A-Za-z0-9][A-Za-z0-9_-]*")
CHAPTER_ATTRIBUTES = 'xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"'
CSS_TOKEN = re.compile(r"""/\*[\s\S]*?\*/|"(?:\\[\s\S]|[^"\\])*"|'(?:\\[\s\S]|[^'\\])*'|\\[\s\S]|[()\[\]{};:]""")
CSS_URL = re.compile(r"""url\(\s*(?:"([^"]*)"|'([^']*)'|([^)]*))\s*\)|@import\s*(?:"([^"]*)"|'([^']*)')""", re.I)


def digest(data):
    return sha256(data).hexdigest()


def dump(path, data):
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2, sort_keys=True) + "\n", encoding="utf-8")


def read_json(path):
    return json.loads(path.read_text(encoding="utf-8"))


def output_directory(path):
    path = path.resolve()
    if path.is_relative_to(ROOT) or path.exists():
        raise ValueError(f"{path} 须为仓外尚不存在的目录")
    path.parent.mkdir(parents=True, exist_ok=True)
    return path


def xhtml(title, body, stylesheet=False):
    link = '<link rel="stylesheet" href="author.css"/>' if stylesheet else ""
    return (
        f'<html {CHAPTER_ATTRIBUTES} lang="zh-CN" xml:lang="zh-CN"><head>'
        f'<meta charset="utf-8"/><title>{escape(title)}</title>{link}</head><body>{body}</body></html>\n'
    )


def epub_entries(name, chapter, css):
    opf = (
        '<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">'
        '<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">'
        f'<dc:identifier id="id">urn:css-compatibility:{name}</dc:identifier><dc:title>{name}</dc:title>'
        '<dc:language>zh-CN</dc:language><meta property="dcterms:modified">2026-01-01T00:00:00Z</meta>'
        '</metadata><manifest>'
        '<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>'
        '<item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>'
        '<item id="css" href="author.css" media-type="text/css"/>'
        '</manifest><spine><itemref idref="chapter"/></spine></package>\n'
    )
    navigation = xhtml("目录", f'<nav epub:type="toc"><ol><li><a href="chapter.xhtml">{name}</a></li></ol></nav>')
    return {
        "mimetype": "application/epub+zip", "META-INF/container.xml": CONTAINER,
        OPF: opf, NAV: navigation, CHAPTER: chapter, CSS: css,
    }


def css_events(css):
    """保留源码偏移，产出函数、引号或属性选择器之外的语法边界。"""
    depth = 0
    for token in CSS_TOKEN.finditer(css):
        mark = token.group()
        if mark in ("(", "["):
            depth += 1
        elif mark in (")", "]"):
            depth = max(0, depth - 1)
        elif not depth and mark in ("{", "}", ";", ":"):
            yield token.start(), mark


def without_comments(css):
    return CSS_TOKEN.sub(lambda token: " " if token.group().startswith("/*") else token.group(), css)


def declaration(css, start, end, colon, context, origin):
    if colon is None:
        return None
    name = without_comments(css[start:colon]).strip()
    value = css[colon + 1:end].strip()
    if not re.fullmatch(r"-{0,2}[\w-]+", name) or not value:
        return None
    return {
        "property": name if name.startswith("--") else name.lower(), "value": value,
        "context": context, "origin": origin, "offset": start + len(css[start:colon]) - len(css[start:colon].lstrip()),
    }


def css_declarations(css, origin, initial=()):
    context, start, colon = list(initial), 0, None
    for offset, mark in [*css_events(css), (len(css), ";")]:
        if mark == ":":
            if colon is None:
                colon = offset
            continue
        if mark == "{":
            context = [*context, without_comments(css[start:offset]).strip()]
        else:
            if context and (record := declaration(css, start, offset, colon, context, origin)):
                yield record
            if mark == "}" and len(context) > len(initial):
                context = context[:-1]
        start, colon = offset + 1, None


def author_sources(css, chapter):
    yield css, CSS, ()
    for index, node in enumerate(chapter.iter()):
        tag = node.tag.rsplit("}", maxsplit=1)[-1]
        if tag == "style" and node.text:
            yield node.text, f"{CHAPTER}:style[{index}]", ()
        if "style" in node.attrib:
            yield node.attrib["style"], f"{CHAPTER}:style属性[{index}]", (tag,)


def resource_references(chapter, sources):
    attributes = {"src", "poster", "data", "href"}
    references = {value for node in chapter.iter() for key, value in node.attrib.items()
                  if key.rsplit("}", maxsplit=1)[-1] in attributes and value != "author.css"}
    for content, _, _ in sources:
        references.update(next(value.strip() for value in match.groups() if value is not None)
                          for match in CSS_URL.finditer(without_comments(content)))
    return [
        {"url": url, "status": "未引入"} for url in sorted(references)
        if url and not url.startswith("#") and not url.lower().startswith("data:")
    ]


def build_case(raw_path, out):
    raw = raw_path.read_bytes()
    sample = json.loads(raw)
    name = sample["name"]
    if name != raw_path.stem or not NAME.fullmatch(name):
        raise ValueError(f"{raw_path} 的文件名与样例名称须一致")
    chapter = xhtml(name, sample["html"], stylesheet=True)
    document = ElementTree.fromstring(chapter)
    sources = list(author_sources(sample["css"], document))
    entries = epub_entries(name, chapter, sample["css"])
    browser = out / "html" / name
    browser.mkdir()
    (browser / "index.html").write_text("<!doctype html>\n" + chapter, encoding="utf-8")
    (browser / "author.css").write_text(sample["css"], encoding="utf-8")
    epub = out / "epub" / f"{name}.epub"
    with ZipFile(epub, "x") as archive:
        for path, content in entries.items():
            archive.writestr(ZipInfo(path), content.encode("utf-8"))
    (out / "source" / raw_path.name).write_bytes(raw)
    metadata = {key: value for key, value in sample.items() if key not in ("css", "html")}
    number = name.split("-", 1)[0]
    record = {
        **metadata, "id": number, "batch": CASE_BATCH.get(number), "source": f"source/{raw_path.name}",
        "sourceSha256": digest(raw), "epub": epub.relative_to(out).as_posix(), "epubSha256": digest(epub.read_bytes()),
        "html": f"html/{name}/index.html", "opf": OPF, "spine": [CHAPTER],
        "entries": {path: digest(content.encode("utf-8")) for path, content in entries.items()},
        "externalResources": resource_references(document, sources), "platform": "compose-desktop-skia",
        "presets": sample.get("presets", ["snapshot", *MEDIA_PRESETS] if number == "115" else ["snapshot"]),
        "chrome": "不适用" if sample.get("engine_only") else "待引用",
    }
    return record, [dict(decl, case=name) for css, origin, context in sources
                    for decl in css_declarations(css, origin, context)]


def import_cases(args, combination_plan=None):
    out = output_directory(args.out)
    paths = sorted(args.cases.glob("*.json"))
    if not paths:
        raise ValueError(f"{args.cases} 缺少 JSON 样例")
    with TemporaryDirectory(prefix=".css-compatibility-", dir=out.parent) as tmp:
        staged = Path(tmp) / "suite"
        for directory in ("source", "epub", "html"):
            (staged / directory).mkdir(parents=True)
        cases, declarations = [], {}
        for path in paths:
            case, found = build_case(path, staged)
            cases.append(case)
            for record in found:
                key = record.pop("property"), record.pop("value")
                declarations.setdefault(key, []).append(record)
        manifest = {
            "schemaVersion": 1, "source": {"directory": str(args.cases.resolve()), "revision": args.source_ref},
            "inputSha256": digest("".join(case["sourceSha256"] for case in cases).encode()),
            "cases": sorted(cases, key=lambda case: (case["batch"] or 6, case["id"])),
            "presets": {key: {"contentWidth": w, "contentHeight": h, "baseFontSize": f}
                        for key, (w, h, f) in MATRIX_PRESETS.items()},
        }
        rows = [{"property": prop, "value": value, "occurrences": locations, "coverage": "出现过",
                 "verification": dict.fromkeys(LAYERS, "未验证")}
                for (prop, value), locations in sorted(declarations.items())]
        if combination_plan is not None:
            manifest["source"] = {"generator": "css_compatibility_combinations.py"}
            manifest["combinationPlan"] = combination_plan
        dump(staged / "manifest.json", manifest)
        dump(staged / "declarations.json", {"schemaVersion": 1, "rows": rows})
        staged.rename(out)
    print(f"已生成 {len(cases)} 个 EPUB 和 HTML、{len(rows)} 组声明：{out}")


def combination_suite(args):
    samples, plan = generate_combinations(args.seed)
    with TemporaryDirectory(prefix=".css-combination-source-") as tmp:
        source = Path(tmp)
        for sample in samples:
            dump(source / f"{sample['name']}.json", sample)
        return import_cases(argparse.Namespace(cases=source, out=args.out, source_ref=None), plan)


def choose_cases(manifest, names, batches):
    cases = manifest["cases"]
    for name in names:
        if not any(name in (case["id"], case["name"]) for case in cases):
            raise ValueError(f"样例不存在：{name}")
    chosen = [case for case in cases
              if (not names or {case["id"], case["name"]}.intersection(names))
              and (not batches or case["batch"] in batches)]
    if not chosen:
        raise ValueError("选测范围内无样例")
    return chosen


def planned(cases, presets):
    for case in cases:
        for preset in presets or case["presets"]:
            yield case, preset


def epub_input(suite, case):
    path = suite / case["epub"]
    if digest(path.read_bytes()) != case["epubSha256"]:
        raise ValueError(f"{case['name']} 的 EPUB SHA-256 与清单不符")
    return path


def capture_suite(args):
    manifest = read_json(args.suite / "manifest.json")
    output = output_directory(args.out)
    cases = choose_cases(manifest, args.case, args.batch)
    runs = {}
    for case, preset in planned(cases, args.preset):
        if case["externalResources"]:
            raise ValueError(f"{case['name']} 有未引入的资源：{case['externalResources']}")
        runs.setdefault(preset, []).append(epub_input(args.suite, case))
    with TemporaryDirectory(prefix=".css-capture-", dir=output.parent) as tmp:
        staged = Path(tmp) / "capture"
        staged.mkdir()
        for preset, books in runs.items():
            width, height, font_size = MATRIX_PRESETS[preset]
            # 复用现有正式采集入口，临时预设仅在本进程生效。
            PRESETS[preset] = (width, height, font_size)
            capture_compose.capture(argparse.Namespace(epub=books, fonts=args.fonts, out=staged / preset,
                                                       online=args.online, preset=preset, author_style=False))
        dump(staged / "manifest.json", {
            "schemaVersion": 1, "suiteSha256": manifest["inputSha256"],
            "runs": {preset: [path.stem for path in paths] for preset, paths in runs.items()},
        })
        staged.rename(output)
    print(f"采集证据保存在 {output}")


def load_sample(root, preset, epub, case):
    directory = root / preset / case["name"]
    layout = validate_capture(directory, epub)
    read_layout(directory / "layout.json", details=True)
    width, height, font = MATRIX_PRESETS[preset]
    config = layout["config"]
    size = config["contentWidth"], config["contentHeight"], config["overrides"]["fontSize"]
    if size != (width, height, font):
        raise ValueError(f"实测（正文宽、高、阅读字号）{size} 与预设 {(width, height, font)} 不符")
    if [chapter["path"] for chapter in layout["chapters"]] != case["spine"]:
        raise ValueError("采集章节路径与清单书脊不符")
    if not all(chapter["pageCount"] for chapter in layout["chapters"]):
        raise ValueError("有章节缺少页面")
    if layout.get("engine", {}).get("runner") != "compose-desktop-skia":
        raise ValueError("采集未标记为正式 Compose 桌面入口")
    return layout, directory


def difference(compare):
    try:
        compare()
    except Difference as exc:
        return str(exc)
    return None


def check_assertion(layout, spec):
    value = layout
    for part in spec["path"]:
        try:
            value = value[part]
        except (KeyError, IndexError, TypeError):
            return {"passed": False, "missing": True}
    expected = spec["equals"]
    return {"passed": value == expected and type(value) is type(expected), "actual": value}


def read_assertions(path, pairs):
    if path is None:
        return {}
    selected = {(case["name"], preset) for case, preset in pairs}
    result = {}
    seen = set()
    for spec in read_json(path):
        key = spec["case"], spec["preset"]
        identity = (*key, spec["name"])
        valid_path = spec["path"] and all(
            isinstance(part, str) or type(part) is int and part >= 0 for part in spec["path"])
        if key not in selected or identity in seen or not valid_path or "equals" not in spec:
            raise ValueError(f"断言须唯一、关联选中样例与预设并给出字段路径及预期值：{identity}")
        seen.add(identity)
        result.setdefault(key, []).append(spec)
    return result


def compare_assertions(left, right, specs):
    results = []
    for spec in specs:
        old, new = check_assertion(left, spec), check_assertion(right, spec)
        status = {
            (False, False): "两次均未达预期", (False, True): "改善",
            (True, False): "回归", (True, True): "一致",
        }[old["passed"], new["passed"]]
        results.append({**spec, "baseline": old, "candidate": new, "status": status})
    return results


def compare_pngs(left, right, directories):
    old, new = (dict.fromkeys(page_pngs(layout)) for layout in (left, right))
    for filename in old.keys() | new.keys():
        if filename in old:
            old[filename] = digest((directories[0] / filename).read_bytes())
        if filename in new:
            new[filename] = digest((directories[1] / filename).read_bytes())
    return [{"page": key, "baselineSha256": old.get(key), "candidateSha256": new.get(key)}
            for key in sorted(old.keys() | new.keys()) if old.get(key) != new.get(key)]


def compare_samples(samples, tolerance, specs):
    (left, old), (right, new) = samples
    runtime = ("runner", "os", "osVersion", "arch", "javaRuntime")
    settings = list(config_differences(left["config"], right["config"]))
    settings.extend(config_differences(
        {k: left["engine"].get(k) for k in runtime},
        {k: right["engine"].get(k) for k in runtime}, "engine"))
    if settings:
        return {"status": "配置不符", "blocked": True, "configurationDifferences": settings}
    first = difference(lambda: compare_layout(left, right, tolerance, details=True))
    metrics = {title: difference(lambda: compare_check(left, right, scope, fields, tolerance))
               for title, scope, fields in CHECKS}
    pixels = compare_pngs(left, right, (old, new))
    assertions = compare_assertions(left, right, specs)
    blocked = bool(first or pixels or any(not assertion["candidate"]["passed"] for assertion in assertions))
    return {
        "status": "待复核" if blocked else "一致", "blocked": blocked,
        "firstDifference": first, "checkDifferences": metrics, "pngDifferences": pixels,
        "assertions": assertions, "pages": [[chapter["pageCount"] for chapter in item["chapters"]]
                                            for item in (left, right)],
    }


def browser_links(roots, case):
    if case.get("engine_only"):
        return {}
    return {str(path): str(path) for root in roots for suffix in ("json", "png")
            if (path := root / f"browser_{case['name']}.{suffix}").is_file()}


def inspect_pair(args, case, preset, specs):
    result = {
        "case": case["name"], "batch": case["batch"], "preset": preset, "source": case["source"],
        "epub": str(args.suite / case["epub"]), "html": str(args.suite / case["html"]),
        "expected": case.get("expect"), "browser": browser_links(args.chrome, case),
        "browserStatus": "不适用" if case.get("engine_only") else "未验证",
        "independentStatus": "未验证" if not specs else "有指定断言",
        "unverifiedLayers": ["解析", "级联", "兼容性判定", "命中"],
        "captures": {}, "problems": {},
    }
    try:
        epub = epub_input(args.suite, case)
        if case["externalResources"]:
            raise ValueError(f"有未引入的资源：{case['externalResources']}")
    except (OSError, ValueError) as exc:
        return {**result, "status": "缺输入", "blocked": True, "problems": {"输入": str(exc)}}
    samples = []
    for label, root in (("baseline", args.baseline), ("candidate", args.candidate)):
        try:
            layout, directory = load_sample(root, preset, epub, case)
        except (OSError, ValueError, KeyError, TypeError) as exc:
            result["problems"][label] = str(exc)
        else:
            samples.append((layout, directory))
            result["captures"][label] = {
                "layout": str(directory / "layout.json"), "engine": layout["engine"],
                "config": layout["config"], "pages": [str(directory / page) for page in page_pngs(layout)],
            }
    if result["problems"]:
        return {**result, "status": "缺样本或证据无效", "blocked": True}
    return {**result, **compare_samples(samples, args.tolerance, specs)}


def relative_link(path, out, title):
    relative = os.path.relpath(path, out)
    return f'<a href="{quote(relative)}">{escape(title)}</a>'


def report_row(result, out):
    links = [relative_link(result[key], out, label) for key, label in (("epub", "EPUB"), ("html", "同源 HTML"))]
    for label, capture in result["captures"].items():
        role = {"baseline": "基线", "candidate": "候选"}[label]
        links.append(relative_link(capture["layout"], out, f"{role}布局"))
        links.extend(relative_link(path, out, f"{role} {Path(path).name}") for path in capture["pages"])
    for path in result["browser"]:
        links.append(relative_link(path, out, f"Chrome {Path(path).parent.name}/{Path(path).suffix[1:]}"))
    details = {key: value for key, value in result.items() if key not in ("captures", "browser", "epub", "html")}
    first = result.get("firstDifference")
    if not first:
        first = next(iter(result.get("configurationDifferences", [])), "")
    if not first:
        first = next(iter(result["problems"].values()), "")
    if not first and result.get("pngDifferences"):
        first = f"{result['pngDifferences'][0]['page']} PNG 摘要不同"
    cells = [result["case"], result["preset"], result["status"], first]
    return ("<tr>" + "".join(f"<td>{escape(str(value))}</td>" for value in cells)
            + f"<td>{' · '.join(links)}<details><summary>详细记录</summary>"
            + f"<pre>{escape(json.dumps(details, ensure_ascii=False, indent=2))}</pre></details></td></tr>")


def report_html(results, summary, out):
    rows = "\n".join(report_row(result, out) for result in results)
    counts = " · ".join(f"{escape(status)} {total}" for status, total in summary.items())
    return (
        '<!doctype html><html lang="zh-CN"><meta charset="utf-8"><title>EPUB 样式对照</title>'
        '<style>body{font:15px system-ui;margin:24px}table{border-collapse:collapse;width:100%}'
        'td,th{padding:8px;border:1px solid #ccc;text-align:left;vertical-align:top}'
        'pre{white-space:pre-wrap;overflow-wrap:anywhere}</style>'
        '<h1>EPUB 样式对照</h1>'
        f'<p>{counts}</p><p>两次采集一致只表示桌面对照范围内一致。'
        'PNG 按文件摘要比较。Chrome 链接供人工复核，兼容性与命中保持未验证。</p>'
        '<p><a href="manifest.json">输入及设置</a> · <a href="differences.json">完整差异</a></p>'
        '<table><thead><tr><th>样例</th><th>预设</th><th>状态</th><th>首处差异或阻断</th>'
        f'<th>证据</th></tr></thead><tbody>{rows}</tbody></table></html>\n'
    )


def report_suite(args):
    if not math.isfinite(args.tolerance) or args.tolerance < 0:
        raise ValueError("几何容差须为非负有限数值")
    out = output_directory(args.out)
    manifest = read_json(args.suite / "manifest.json")
    cases = choose_cases(manifest, args.case, args.batch)
    pairs = list(planned(cases, args.preset))
    assertions = read_assertions(args.assertions, pairs)
    results = [inspect_pair(args, case, preset, assertions.get((case["name"], preset), []))
               for case, preset in pairs]
    blocked = sum(result["blocked"] for result in results)
    summary = {"应跑": len(results), "实比": sum("checkDifferences" in r for r in results),
               "阻断": blocked, **Counter(result["status"] for result in results)}
    assertion_counts = Counter(check["status"] for result in results for check in result.get("assertions", []))
    with TemporaryDirectory(prefix=".css-report-", dir=out.parent) as tmp:
        staged = Path(tmp) / "report"
        staged.mkdir()
        dump(staged / "manifest.json", {**manifest, "cases": cases, "suite": str(args.suite),
             "baseline": str(args.baseline), "candidate": str(args.candidate), "tolerance": args.tolerance,
             "planned": [{"case": case["name"], "preset": preset} for case, preset in pairs]})
        dump(staged / "differences.json", {"schemaVersion": 1, "summary": summary,
             "assertionSummary": assertion_counts, "results": results})
        (staged / "report.html").write_text(report_html(results, summary, out), encoding="utf-8")
        staged.rename(out)
    print(f"已生成 {out / 'report.html'}，应跑 {len(results)}，阻断 {blocked}")
    return int(bool(blocked))


def add_selection(parser):
    parser.add_argument("--suite", type=lambda path: Path(path).resolve(), required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--case", action="append", default=[], help="样例编号或名称，可重复指定")
    parser.add_argument("--batch", action="append", type=int, choices=range(1, 6), help="复验批次，可重复指定")
    parser.add_argument("--preset", action="append", choices=MATRIX_PRESETS,
                        help="视口预设，可重复指定，默认采用各例清单中的预设")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    importer = commands.add_parser("import", help="导入参考 JSON，建立同源 HTML 和 EPUB")
    importer.add_argument("--cases", type=Path, required=True)
    importer.add_argument("--out", type=Path, required=True)
    importer.add_argument("--source-ref", help="输入来源标识，实际文件由 SHA-256 锁定")
    importer.set_defaults(run=import_cases)
    combination = commands.add_parser("combinations", help="生成两两覆盖及三因素交互的合成组合")
    combination.add_argument("--out", type=Path, required=True)
    combination.add_argument("--seed", type=int, default=115)
    combination.set_defaults(run=combination_suite)
    capture = commands.add_parser("capture", help="采集选中 EPUB 的布局和逐页 PNG")
    add_selection(capture)
    capture.add_argument("--fonts", type=Path, required=True)
    capture.add_argument("--online", action="store_true")
    capture.set_defaults(run=capture_suite)
    report = commands.add_parser("report", help="核对输入及证据并生成 HTML 和 JSON")
    add_selection(report)
    report.add_argument("--baseline", type=lambda path: Path(path).resolve(), required=True)
    report.add_argument("--candidate", type=lambda path: Path(path).resolve(), required=True)
    report.add_argument("--chrome", type=lambda path: Path(path).resolve(), action="append", default=[],
                        help="同源浏览器证据目录，可重复指定")
    report.add_argument("--tolerance", type=float, default=0.5, help="几何容差，单位为 CSS px")
    report.add_argument("--assertions", type=Path,
                        help="独立断言 JSON 数组，每项包含 case、preset、name、path、equals")
    report.set_defaults(run=report_suite)
    args = parser.parse_args()
    try:
        return args.run(args) or 0
    except (OSError, ValueError, KeyError, TypeError, ElementTree.ParseError, subprocess.CalledProcessError) as exc:
        print(f"样例验证失败：{exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
