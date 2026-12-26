#!/usr/bin/env python3
"""本地盘点 EPUB 的样式来源和用法，或复核两版样例集的输入变化。"""

import argparse
from collections import Counter
from functools import lru_cache
from hashlib import sha256
import json
from pathlib import Path
import posixpath
import re
import sys
from urllib.parse import unquote, urlsplit
from xml.etree import ElementTree
from zipfile import BadZipFile, ZipFile

from css_compatibility import CSS_URL, css_declarations, digest, dump, output_directory, read_json, without_comments
from epub_adapt import chapter_hrefs

MIB = 1024 * 1024
MAX_STYLESHEETS = 128
MAX_CSS_BYTES = 8 * MIB
MAX_IMPORT_DEPTH = 16
MAX_DECLARATIONS = 100_000
MAX_REFERENCES = 30_000
CSS_IMPORT = re.compile(r"""@import\s+(?:url\(\s*)?(?:"([^"]*)"|'([^']*)'|([^\s;)]+))\s*\)?\s*([^;]*);""", re.I)


def local_name(node):
    return node.tag.rsplit("}", maxsplit=1)[-1]


def resolve_reference(base, url):
    link = urlsplit(url.strip())
    if link.scheme or link.netloc:
        return None
    path = unquote(link.path)
    return posixpath.normpath(posixpath.join(posixpath.dirname(base), path)) if path else base


class BookArchive:
    def __init__(self, archive):
        self.archive = archive
        self.read_budget = 128 * MIB
        self.declaration_budget = MAX_DECLARATIONS
        self.reference_budget = MAX_REFERENCES
        self.assets = {}

    def read(self, path, limit=2 * MIB):
        entry = self.archive.getinfo(path)
        if entry.file_size > min(limit, self.read_budget):
            raise ValueError(f"条目超过盘点读取预算：{path}")
        self.read_budget -= entry.file_size
        return self.archive.read(entry)

    def asset(self, base, url):
        if url.lower().startswith("data:"):
            return {"kind": "内嵌", "sha256": digest(url.encode())}
        path = resolve_reference(base, url)
        if path is None:
            return {"kind": "外部", "url": url}
        if path not in self.assets:
            try:
                record = {"kind": "归档", "sha256": digest(self.read(path, 8 * MIB))}
            except KeyError:
                record = {"kind": "缺失"}
            except ValueError:
                record = {"kind": "超过预算"}
            self.assets[path] = {"path": path, **record}
        return self.assets[path]


def scan_css(base, content, inline_role):
    """样式内容与 URL 基准一致时，跨章及跨书复用静态扫描。"""
    scan = without_comments(content)
    imports = []
    for match in CSS_IMPORT.finditer(scan):
        quoted, single, plain, condition = match.groups()
        imports.append((quoted or single or plain, condition.strip()))
    declarations = tuple(css_declarations(content, base, (inline_role,) if inline_role else ()))
    references = tuple(next(v.strip() for v in match.groups() if v is not None) for match in CSS_URL.finditer(scan))
    return declarations, tuple(imports), references


cached_css = lru_cache(maxsize=24)(scan_css)


class ChapterStyles:
    def __init__(self, book):
        self.book = book
        self.sources, self.rows, self.assets = [], [], []
        self.budget = MAX_CSS_BYTES
        self.visited = set()

    def ensure_source_budget(self):
        if len(self.sources) >= MAX_STYLESHEETS:
            raise ValueError("样式引用数量超过章节盘点预算")

    def reference(self, base, url, conditions=(), parents=()):
        self.ensure_source_budget()
        path = resolve_reference(base, url)
        if path is None or not path:
            self.sources.append({"kind": "外部", "url": url, "from": base, "conditions": conditions})
        elif path in parents:
            self.sources.append({"kind": "循环引用", "path": path, "from": base, "conditions": conditions})
        elif (path, conditions) in self.visited:
            self.sources.append({"kind": "重复引用", "path": path, "from": base, "conditions": conditions})
        elif len(parents) >= MAX_IMPORT_DEPTH:
            self.sources.append({"kind": "超过导入深度", "path": path, "from": base, "conditions": conditions})
        else:
            self.visited.add((path, conditions))
            try:
                raw = self.book.read(path, min(2 * MIB, self.budget))
            except (KeyError, ValueError) as exc:
                status = "缺失" if isinstance(exc, KeyError) else "超过预算"
                self.sources.append({"kind": status, "path": path, "from": base, "conditions": conditions})
            else:
                self.scan(path, raw.decode("utf-8-sig", errors="replace"), conditions, parents)

    def asset(self, base, url):
        if self.book.reference_budget <= 0:
            raise ValueError("资源引用数量超过书籍盘点预算")
        self.book.reference_budget -= 1
        self.assets.append(self.book.asset(base, url))

    def scan(self, base, content, conditions=(), parents=(), inline_role=""):
        raw = content.encode()
        self.ensure_source_budget()
        if len(raw) > min(2 * MIB, self.budget):
            raise ValueError("样式字节超过章节盘点预算")
        self.budget -= len(raw)
        self.sources.append({"path": base, "sha256": digest(raw), "conditions": conditions,
                             "kind": "静态可读取", "verification": "未验证"})
        scan = cached_css if len(raw) <= 128 * 1024 else scan_css
        declarations, imports, references = scan(posixpath.dirname(base), content, inline_role)
        if len(declarations) > self.book.declaration_budget:
            raise ValueError("声明数量超过书籍盘点预算")
        self.book.declaration_budget -= len(declarations)
        for declaration in declarations:
            self.rows.append({**declaration, "origin": base,
                              "context": [*conditions, *declaration["context"]]})
        for url, condition in imports:
            chain = (*conditions, condition) if condition else conditions
            self.reference(base, url, chain, (*parents, base))
        import_urls = {url for url, _ in imports}
        for url in references:
            if url and not url.startswith("#") and url not in import_urls:
                self.asset(base, url)


def chapter_inventory(book, chapter):
    path = chapter["href"]
    data = book.read(path, 16 * MIB)
    doc = ElementTree.fromstring(data)
    styles = ChapterStyles(book)
    for node in doc.iter():
        tag = local_name(node)
        conditions = (node.get("media"),) if node.get("media") else ()
        rel = node.get("rel", "").lower().split()
        href = node.get("href")
        has_stylesheet = tag == "style" or tag == "link" and "stylesheet" in rel and href
        if has_stylesheet:
            sheet_type = node.get("type", "text/css").strip().lower()
            if "disabled" in node.attrib or sheet_type not in {"", "text/css"} or "alternate" in rel:
                kind = "备用" if "alternate" in rel and "disabled" not in node.attrib else "禁用"
                styles.ensure_source_budget()
                styles.sources.append({"kind": kind, "path": href or path, "conditions": conditions})
            elif tag == "style" and node.text:
                styles.scan(path, node.text, conditions)
            elif tag == "link":
                styles.reference(path, href, conditions, (path,))
        if style := node.get("style"):
            direction = node.get("dir", "未指定")
            styles.scan(path, style, inline_role=f"{tag}[dir={direction}]")
        if tag in {"img", "image", "video", "audio", "source", "object", "use"}:
            for attribute, value in node.attrib.items():
                if attribute.rsplit("}", maxsplit=1)[-1] in {"src", "poster", "data", "href"} and not value.startswith("#"):
                    styles.asset(path, value)
    return {**chapter, "sha256": digest(data), "stylesheets": styles.sources, "resources": styles.assets,
            "declarations": styles.rows}


def inventory_book(path):
    layout = []
    with ZipFile(path) as archive:
        book = BookArchive(archive)
        container = ElementTree.fromstring(book.read("META-INF/container.xml"))
        entry = next(node for node in container.iter() if local_name(node) == "rootfile")
        book.read(entry.attrib["full-path"])
        opf, spine = chapter_hrefs(path, None)
        for chapter in spine:
            chapter["href"] = posixpath.normpath(chapter["href"])
            try:
                layout.append(chapter_inventory(book, chapter))
            except (KeyError, ValueError, ElementTree.ParseError) as exc:
                layout.append({**chapter, "problem": str(exc)})
    with path.open("rb") as stream:
        checksum = sha256()
        for block in iter(lambda: stream.read(MIB), b""):
            checksum.update(block)
    return {"file": str(path), "sha256": checksum.hexdigest(), "opfPath": opf, "chapters": layout}


def compare_usage(books, reference):
    seen = {}
    literals = {(row["property"], row["value"]) for row in reference}
    contexts = {(row["property"], row["value"], tuple(occurrence["context"]))
                for row in reference for occurrence in row["occurrences"]}
    for book in books:
        for chapter in book["chapters"]:
            for row in chapter.get("declarations", []):
                key = row["property"], row["value"], tuple(row["context"])
                seen.setdefault(key, []).append({"book": book["sha256"], "spineIndex": chapter["index"],
                                                  "chapter": chapter["href"], "origin": row["origin"]})
    summary = []
    for key, occurrences in seen.items():
        prop, value, context = key
        category = "样例中出现过" if key in contexts else "新取值或属性" if (prop, value) not in literals else "新上下文"
        summary.append({"property": prop, "value": value, "context": context, "category": category,
                        "occurrences": len(occurrences), "books": len({item["book"] for item in occurrences}),
                        "chapters": len({(item["book"], item["spineIndex"]) for item in occurrences}),
                        "verification": "未验证", "representative": occurrences[0]})
    return sorted(summary, key=lambda row: (-row["books"], -row["chapters"], row["property"], row["value"]))


def inventory(args):
    paths = sorted({path.resolve() for path in args.epub})
    books, failures = {}, {}
    cached_css.cache_clear()
    for path in paths:
        try:
            book = inventory_book(path)
        except (OSError, KeyError, ValueError, StopIteration, BadZipFile, ElementTree.ParseError) as exc:
            failures[str(path)] = str(exc)
            continue
        books.setdefault(book["sha256"], book)
    reference = read_json(args.suite / "declarations.json")["rows"]
    rows = compare_usage(books.values(), reference)
    out = output_directory(args.out)
    out.mkdir()
    record = {
        "schemaVersion": 1, "scope": "静态引用与声明盘点，实际加载、匹配和渲染均待采集",
        "inputFiles": len(paths), "books": list(books.values()), "failures": failures, "usage": rows,
        "summary": Counter(row["category"] for row in rows), "cachedCssScans": cached_css.cache_info().misses,
    }
    with (out / "inventory.json").open("w", encoding="utf-8") as target:
        json.dump(record, target, ensure_ascii=False, indent=2, sort_keys=True)
        target.write("\n")
    print(f"已盘点 {len(books)} 本去重书籍，生成 {len(rows)} 组用法：{out / 'inventory.json'}")
    return int(bool(failures) or any("problem" in chapter for book in books.values() for chapter in book["chapters"]))


def suite_declarations(root):
    values = {}
    for row in read_json(root / "declarations.json")["rows"]:
        for occurrence in row["occurrences"]:
            values.setdefault(occurrence["case"], set()).add(
                (row["property"], row["value"], tuple(occurrence["context"])))
    return values


def review_reference(args):
    old, new = (read_json(root / "manifest.json") for root in (args.baseline, args.candidate))
    old_values, new_values = (suite_declarations(root) for root in (args.baseline, args.candidate))
    left, right = ({case["name"]: case for case in manifest["cases"]} for manifest in (old, new))
    changes = []
    for name in sorted(left.keys() & right.keys()):
        previous, current = left[name], right[name]
        if previous["sourceSha256"] == current["sourceSha256"]:
            continue
        before, after = old_values.get(name, set()), new_values.get(name, set())
        metadata = {key: {"baseline": previous.get(key), "candidate": current.get(key)}
                    for key in ("expect", "tags", "presets", "multipage", "engine_only", "maxPages")
                    if previous.get(key) != current.get(key)}
        changes.append({"case": name, "baselineSha256": previous["sourceSha256"],
                        "candidateSha256": current["sourceSha256"], "metadataDifferences": metadata,
                        "baselineHTML": previous["html"], "candidateHTML": current["html"],
                        "addedDeclarations": sorted(after - before), "removedDeclarations": sorted(before - after)})
    output = output_directory(args.out)
    output.mkdir()
    dump(output / "reference-changes.json", {
        "schemaVersion": 1, "baseline": old["source"], "candidate": new["source"],
        "baselineSha256": old["inputSha256"], "candidateSha256": new["inputSha256"],
        "added": sorted(right.keys() - left.keys()), "removed": sorted(left.keys() - right.keys()), "changed": changes,
        "verification": "输入差异待重新采集",
    })
    print(f"已复核参考集，{len(changes)} 例已改动：{output / 'reference-changes.json'}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    scan = commands.add_parser("inventory", help="盘点本地 EPUB 引用及声明，按书与章归并")
    scan.add_argument("--epub", type=Path, required=True, action="append")
    scan.add_argument("--suite", type=Path, required=True)
    scan.add_argument("--out", type=Path, required=True)
    scan.set_defaults(run=inventory)
    reference = commands.add_parser("review-reference", help="复核样例集新增、删除、取值与元数据变化")
    reference.add_argument("--baseline", type=Path, required=True)
    reference.add_argument("--candidate", type=Path, required=True)
    reference.add_argument("--out", type=Path, required=True)
    reference.set_defaults(run=review_reference)
    args = parser.parse_args()
    try:
        return args.run(args) or 0
    except (OSError, ValueError, KeyError, TypeError) as exc:
        print(f"盘点失败：{exc}", file=sys.stderr)
        return 2


if __name__ == "__main__":
    sys.exit(main())
