#!/usr/bin/env python3
"""复查清单中的声明、选择器和别名，导出 Compose 桌面解析证据。"""

import argparse
from base64 import b64decode, b64encode
from collections import Counter
from hashlib import sha256
import json
import os
from pathlib import Path
import re
import subprocess
import sys
from tempfile import TemporaryDirectory
from xml.etree import ElementTree

from capture_compose import source_digest
from css_compatibility import ROOT, author_sources, css_declarations, xhtml


TEST = "dev.composeepub.demo.css.CssParsingProbeTest"
ALIAS_FILE = Path("packages/reader_core/lib/css/property_aliases.dart")
ALIAS_ENTRY = re.compile(r"^\s*'([a-z0-9-]+)'\s*:\s*'([a-z0-9-]+)'\s*,\s*$", re.MULTILINE)
CONTROLS = {
    ("unicode-bidi", "embed"): ("61", "accepted"),
    ("unicode-bidi", "bogus"): ("61", "rejected"),
    ("direction", "rtl"): ("61", "accepted"),
    ("background-attachment", "fixed"): ("82", "accepted"),
    ("background-repeat", "repeat"): ("82", "accepted"),
    ("background-attachment", "scroll"): ("82", "accepted"),
    ("background-attachment", "fixed, unknown"): ("82", "rejected"),
    ("text-emphasis", "circle bogus"): ("101", "rejected"),
    ("text-emphasis", "sesame #0066cc"): ("101", "accepted"),
}


def inventory(directory):
    occurrences, selectors, sources = {}, {}, []
    for path in sorted(directory.glob("*.json")):
        raw = path.read_bytes()
        sample = json.loads(raw)
        if sample["name"] != path.stem:
            raise ValueError(f"{path} 的文件名与样例名称须一致")
        sources.append({"file": path.name, "sha256": sha256(raw).hexdigest()})
        document = ElementTree.fromstring(xhtml(path.stem, sample["html"], stylesheet=True))
        for css, origin, initial in author_sources(sample["css"], document):
            collect(occurrences, selectors, css, origin, initial, path.stem)
    if not sources:
        raise ValueError(f"{directory} 缺少 JSON 样例")
    declarations = [{"kind": "declaration", "key": prop, "value": value, "occurrences": locations}
                    for (prop, value), locations in sorted(occurrences.items())]
    selector_rows = [{"kind": "selector", "key": key, "value": "", "occurrences": list(locations.values())}
                     for key, locations in sorted(selectors.items())]
    return sources, declarations + selector_rows


def collect(occurrences, selectors, css, origin, initial, case):
    for decl in css_declarations(css, origin, initial):
        key = decl.pop("property"), decl.pop("value")
        location = {**decl, "case": case}
        occurrences.setdefault(key, []).append(location)
        context = decl["context"]
        if initial or not context or context[-1].startswith("@"):
            continue
        selector = context[-1]
        selectors.setdefault(selector, {}).setdefault((case, origin, tuple(context)), {
            "case": case, "origin": origin, "context": context, "firstDeclarationOffset": decl["offset"],
        })


def alias_inventory(path):
    raw = path.read_bytes()
    block = re.search(r"\b_aliases\s*=\s*<String, String>\{(.*?)^\s*\};", raw.decode(), re.DOTALL | re.MULTILINE)
    aliases = ALIAS_ENTRY.findall(block.group(1)) if block else []
    if not aliases or len({key for key, _ in aliases}) != len(aliases):
        raise ValueError(f"{path} 缺少唯一的厂商别名表")
    source = {"file": str(path.resolve()), "sha256": sha256(raw).hexdigest()}
    rows = [{"kind": "alias", "key": prefix + key, "value": target, "alias": key,
             "occurrences": [{"origin": path.name, "alias": key}]}
            for key, target in sorted(aliases) for prefix in ("", "-")]
    return source, rows


def encode(value):
    return b64encode(value.encode()).decode("ascii")


def write_requests(path, rows):
    path.write_text("".join(f"{i}\t{row['kind']}\t{encode(row['key'])}\t{encode(row['value'])}\n"
                            for i, row in enumerate(rows)), encoding="ascii")


def read_results(path, rows):
    results = {}
    for ordinal, line in enumerate(path.read_text(encoding="ascii").splitlines(), 1):
        index, *encoded = line.split("\t")
        index = int(index)
        if not 0 <= index < len(rows) or index in results or not encoded:
            raise ValueError(f"探针返回无效的第 {ordinal} 行")
        status, *detail = (b64decode(token, validate=True).decode() for token in encoded)
        results[index] = describe_result(rows[index], status, detail)
    if len(results) != len(rows):
        raise ValueError(f"探针返回 {len(results)} 项，预期 {len(rows)} 项")
    return [results[index] for index in range(len(rows))]


def describe_result(row, status, detail):
    result = {**row, "status": status}
    if status == "exception":
        result["exception"] = dict(zip(("type", "message"), detail, strict=True))
    elif status not in ("accepted", "rejected"):
        raise ValueError(f"未知探针状态 {status}")
    elif row["kind"] == "selector":
        result["selectors"] = [describe_selector(value) for value in detail]
    else:
        result["declarations"] = [describe_declaration(value) for value in detail[0].split(";") if value]
        if row["kind"] == "alias":
            result["normalizedProperty"] = detail[1]
            result["matchesReferenceTarget"] = detail[2] == "true"
    return result


def describe_selector(value):
    source, *specificity = value.split(",")
    return {"source": source, "specificity": list(map(int, specificity))}


def describe_declaration(value):
    name, kind, important = value.split(",")
    return {"property": name, "valueKind": kind, "important": important == "true"}


def summary(results):
    counts = {kind: dict(Counter(row["status"] for row in results if row["kind"] == kind))
              for kind in ("declaration", "selector", "alias", "control")}
    counts["aliasNames"] = len({row["alias"] for row in results if row["kind"] == "alias"})
    return counts


def controls(results):
    observed = {(row["key"], row["value"]): row for row in results if row["kind"] in ("declaration", "control")}
    checks = []
    for (prop, value), (case, expected) in CONTROLS.items():
        row = observed.get((prop, value))
        if row and any(location["case"].split("-", 1)[0] == case for location in row["occurrences"]):
            checks.append({"property": prop, "value": value, "case": case, "expected": expected, "actual": row["status"],
                           "passed": row["status"] == expected})
    return checks


def supplement(rows):
    references = {(row["key"], row["value"]): row for row in rows if row["kind"] == "declaration"}
    for key, value, case, extras in (
        ("unicode-bidi", "embed", "61", ("bogus",)),
        ("background-attachment", "fixed", "82", ("scroll", "fixed, unknown")),
    ):
        reference = references.get((key, value), {"occurrences": []})
        cases = sorted({location["case"] for location in reference["occurrences"] if location["case"].startswith(case + "-")})
        if not cases:
            continue
        sources = [{"case": name, "origin": "合成反例"} for name in cases]
        rows.extend({"kind": "control", "key": key, "value": extra, "occurrences": sources}
                    for extra in extras if (key, extra) not in references)


def source_fingerprints():
    engine = ROOT / "epubflux-engine/src"
    tools = ROOT / "tools"
    production = [path for target in ("commonMain", "desktopMain") for path in (engine / target).rglob("*.kt")]
    probe = [engine / "desktopTest/kotlin/dev/composeepub/demo/css/CssParsingProbeTest.kt",
             tools / "css_probe.py", tools / "css_compatibility.py"]
    return {"composeSourceSha256": source_digest(production), "probeSourceSha256": source_digest(probe)}


def run_probe(args):
    output = args.out.resolve()
    if output.is_relative_to(ROOT) or output.exists():
        raise ValueError("--out 须为工程外尚不存在的文件")
    sources, rows = inventory(args.cases)
    alias_path = args.aliases or args.cases.resolve().parents[2] / ALIAS_FILE
    alias_source, aliases = alias_inventory(alias_path)
    rows.extend(aliases)
    supplement(rows)
    fingerprints = source_fingerprints()
    output.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix=".css-probe-", dir=output.parent) as scratch:
        directory = Path(scratch)
        requests, responses = directory / "requests.tsv", directory / "results.tsv"
        write_requests(requests, rows)
        gradle = [str(ROOT / "gradlew"), "--console=plain", *([] if args.online else ["--offline"])]
        env = dict(os.environ, COMPOSE_EPUB_CSS_PROBE_INPUT=str(requests), COMPOSE_EPUB_CSS_PROBE_OUTPUT=str(responses))
        subprocess.run([*gradle, ":epubflux-engine:desktopTest", "--rerun", "--tests", TEST], cwd=ROOT, env=env, check=True)
        if source_fingerprints() != fingerprints:
            raise ValueError("探针运行期间引擎或采集源码发生变化")
        results = read_results(responses, rows)
        report = {"schemaVersion": 1, "inputs": sources, "aliases": alias_source, "sourceRevision": args.source_ref,
                  "summary": summary(results), "controls": controls(results), "rows": results, **fingerprints}
        temporary = directory / output.name
        temporary.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        temporary.rename(output)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--cases", type=Path, required=True, help="参考 JSON 样例目录")
    parser.add_argument("--aliases", type=Path, help="同版 property_aliases.dart，默认按参考目录的相对路径定位")
    parser.add_argument("--source-ref", help="参考样例的 Git 版本")
    parser.add_argument("--out", type=Path, required=True, help="工程外证据 JSON")
    parser.add_argument("--online", action="store_true", help="本地 Gradle 缓存缺少依赖时允许联网获取")
    args = parser.parse_args()
    try:
        report = run_probe(args)
    except (OSError, ValueError, KeyError, IndexError, subprocess.CalledProcessError) as error:
        print(f"解析探针失败：{error}", file=sys.stderr)
        return 1
    print(f"已导出 {len(report['rows'])} 条解析结果至 {args.out}")
    return int(any(not check["passed"] for check in report["controls"]) or
               any(row["status"] == "exception" for row in report["rows"]))


if __name__ == "__main__":
    sys.exit(main())
