#!/usr/bin/env python3
"""一次运行桌面分页命中探针，为 CSS 样例导出逐页原文、链接与滚动证据。"""

import argparse
from collections import Counter
from hashlib import sha256
import json
import os
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
import xml.etree.ElementTree as ET

from capture_compose import source_digests
from css_compatibility import MATRIX_PRESETS, ROOT, choose_cases, epub_input, read_json


TEST = "dev.composeepub.demo.capture.CaptureHitProbeTest"
LINK_CONTROL = "transformed-link-and-pointer-events"
OUTCOMES = ("hit", "rejected", "uncovered", "mismatch")
MODES = ("paged", "scroll")


Z_INDEX_TEST = "dev.composeepub.demo.layout.ZIndexLinkHitTest"
Z_INDEX_METHOD = "正反层级和pointerEventsNone同时核对重叠像素与链接命中"


FIXED_BACKGROUND_TEST = "dev.composeepub.demo.layout.AuthorBackgroundLayersTest"
FIXED_BACKGROUND_METHOD = "固定整纸背景随滚动视口定位而滚动背景仍随内容移动"


FONT_VARIANT_TEST = "dev.composeepub.demo.ui.FontVariantPaintControlTest"
FONT_VARIANT_METHOD = "核对小型大写字形和压缩字宽"


def control_identity(class_name, method_name):
    source = ROOT / "composeApp/src/desktopTest/kotlin" / (class_name.replace(".", "/") + ".kt")
    return dict(className=class_name, methodName=method_name, testSourceSha256=sha256(source.read_bytes()).hexdigest())


def z_index_identity():
    return control_identity(Z_INDEX_TEST, Z_INDEX_METHOD)


def fixed_background_identity():
    return control_identity(FIXED_BACKGROUND_TEST, FIXED_BACKGROUND_METHOD)


def font_variant_identity():
    return control_identity(FONT_VARIANT_TEST, FONT_VARIANT_METHOD)


def verify_control_result(directory, identity):
    class_name, method_name = identity["className"], identity["methodName"]
    xml = directory / f"TEST-{class_name}.xml"
    if not xml.is_file():
        raise ValueError(f"本轮未生成 {class_name} 的 JUnit XML")
    try:
        suite = ET.parse(xml).getroot()
    except ET.ParseError as error:
        raise ValueError(f"{class_name} 的 JUnit XML 无效") from error
    if (suite.tag != "testsuite" or suite.get("name") != class_name or suite.get("tests") != "1"
            or any(suite.get(key) != "0" for key in ("skipped", "failures", "errors"))):
        raise ValueError(f"{class_name} 未取得唯一成功的测试结果")
    cases = suite.findall("testcase")
    if (len(cases) != 1 or cases[0].get("classname") != class_name
            or cases[0].get("name") not in (method_name, method_name + "[desktop]")
            or any(cases[0].find(key) is not None for key in ("skipped", "failure", "error"))):
        raise ValueError(f"{method_name} 的对照方法不匹配或未通过")


def matching_page(report, case, preset, layout):
    config = layout["config"]
    expected = dict(width=config["contentWidth"], height=config["contentHeight"], fonts=config["fonts"],
                    fontSize=config["overrides"]["fontSize"], lineHeight=config["overrides"]["lineHeight"])
    if (report["schemaVersion"] != 1 or report["unit"] != "css-px / dom-utf16" or report["preset"] != preset
            or report["config"] != expected or any(report[key] != layout["engine"][key]
                                                   for key in ("productionSourceSha256", "captureSourceSha256"))):
        raise ValueError("命中报告和页面采集的源码、探针、字体或视口不一致")
    entry, = [item for item in report["inputs"] if item["name"] == case["name"]]
    book, = [item for item in report["cases"] if item["name"] == case["name"]]
    chapter, = book["chapters"]
    page, = chapter["pages"]
    if (entry["epubSha256"] != case["epubSha256"] or chapter["path"] != layout["chapters"][0]["path"]
            or chapter["index"] != 0 or page["page"] != 0):
        raise ValueError("命中报告与冻结原书或章节不一致")
    return page


def validate_result(sample, mode):
    result = sample[mode]
    status = result["status"]
    if status not in OUTCOMES:
        raise ValueError(f"未知命中结果 {mode}: {status}")
    if status == "uncovered":
        if "point" in result or not result.get("reason"):
            raise ValueError("未覆盖样本必须记录原因且没有取点")
    elif not isinstance(result.get("point"), list) or len(result["point"]) != 2:
        raise ValueError("命中证据缺少取点坐标")
    if status == "hit":
        actual = result.get("actual") or {}
        if (not result.get("cfiRoundTrip") or result.get("cfiPage") is None or not actual.get("cfi")
                or actual.get("source") != sample["source"] or actual.get("link") != sample["link"]
                or not expected_offset(sample, actual.get("offset")) or not selection_contains_point(result)):
            raise ValueError("命中标签与原文、链接或 CFI 证据不一致")
    if status == "rejected":
        actual = result.get("actual") or {}
        if not result.get("pointerExcluded") or actual.get("source") == sample["source"]:
            raise ValueError("拒绝标签缺少有效的指针排除证据")
    if status == "mismatch" and not result.get("reason"):
        raise ValueError("差异样本缺少原因")
    return status


def expected_offset(sample, offset):
    first, last = sample["domStart"], sample["domEnd"]
    return offset is None if first is None else offset is not None and first <= offset < last


def selection_contains_point(result):
    x, y = result["point"]
    return any(left <= x < right and top <= y < bottom for left, top, right, bottom in result.get("selection", ()))


def summarize(report, expected):
    if report.get("schemaVersion") != 1 or report.get("unit") != "css-px / dom-utf16":
        raise ValueError("命中报告格式或坐标单位不一致")
    cases = report["cases"]
    if [case["name"] for case in cases] != expected:
        raise ValueError("命中报告未覆盖所请求的样例或顺序不一致")
    totals = Counter()
    cases_by_name = {}
    for case in cases:
        counts = Counter()
        if not case["chapters"]:
            raise ValueError(f"样例 {case['name']} 没有章节证据")
        for chapter in case["chapters"]:
            counts["chapters"] += 1
            counts["declaredLinks"] += chapter.get("declaredLinks", 0)
            counts["uncoveredLinks"] += len(chapter["uncoveredLinks"])
            if not chapter["pages"]:
                raise ValueError(f"章节 {chapter['path']} 没有分页证据")
            for number, page in enumerate(chapter["pages"]):
                if page["page"] != number:
                    raise ValueError(f"章节 {chapter['path']} 页号不连续")
                counts["pages"] += 1
                counts["pagesWithSamples"] += bool(page["samples"])
                for reason in page["uncovered"]:
                    counts[f"page/{reason}"] += 1
                for sample in page["samples"]:
                    for mode in MODES:
                        status = validate_result(sample, mode)
                        counts[f"{mode}/{status}"] += 1
                        if sample["link"] is not None:
                            counts[f"{mode}/link/{status}"] += 1
                    if sample["kind"] == "text" and sample["paged"]["status"] != "uncovered":
                        counts["rangeCfiMismatch"] += sample.get("rangeRoundTrip") is not True
                    if sample["scroll"]["status"] == "hit" and sample["scroll"].get("anchor") is None:
                        counts["missingScrollAnchor"] += 1
        totals.update(counts)
        cases_by_name[case["name"]] = dict(counts)
    return {"caseCount": len(cases), "totals": dict(totals), "cases": cases_by_name}


def capture(args):
    suite = args.suite.resolve(strict=True)
    manifest = read_json(suite / "manifest.json")
    cases = choose_cases(manifest, args.case, args.batch)
    paths = [epub_input(suite, case) for case in cases]
    if any("\n" in str(path) for path in paths):
        raise ValueError("EPUB 路径不得包含换行")
    out = args.out.resolve()
    if out.exists() or out.is_relative_to(ROOT):
        raise ValueError("--out 须为工程外尚不存在的 JSON 文件")
    fonts = args.fonts.resolve(strict=True)
    if not fonts.is_dir():
        raise ValueError("--fonts 须指向冻结字体目录")
    width, height, font_size = MATRIX_PRESETS[args.preset]
    out.parent.mkdir(parents=True, exist_ok=True)
    with TemporaryDirectory(prefix=".css-hit-probe-", dir=out.parent) as directory:
        temporary = Path(directory) / "report.json"
        env = dict(os.environ, COMPOSE_EPUB_HIT_OUT=str(temporary), COMPOSE_EPUB_CAPTURE_FONTS=str(fonts),
                   COMPOSE_EPUB_HIT_INPUTS="\n".join(map(str, paths)), COMPOSE_EPUB_HIT_WIDTH=str(width),
                   COMPOSE_EPUB_HIT_HEIGHT=str(height), COMPOSE_EPUB_HIT_FONT_SIZE=str(font_size))
        command = [str(ROOT / "gradlew"), "--console=plain", "-PportableDesktopTests=true"]
        if not args.online:
            command.append("--offline")
        production, probe = source_digests()
        filters = ["--tests", TEST]
        ids = {case["id"] for case in cases}
        identities = {}
        if "68" in ids:
            identities["zIndexControl"] = z_index_identity()
            filters.extend(["--tests", Z_INDEX_TEST])
        if "82" in ids:
            identities["fixedBackgroundControl"] = fixed_background_identity()
            filters.extend(["--tests", f"{FIXED_BACKGROUND_TEST}.{FIXED_BACKGROUND_METHOD}"])
        if ids & {"15", "81"} and args.font_variant_control:
            identities["fontVariantControl"] = font_variant_identity()
            filters.extend(["--tests", FONT_VARIANT_TEST])
        if identities:
            # 使用本轮独占的 XML 目录，避免将旧的成功报告归给本轮。
            junit_dir = Path(directory) / "junit"
            init_script = Path(directory) / "junit.gradle"
            env["COMPOSE_EPUB_HIT_JUNIT"] = str(junit_dir)
            init_script.write_text(
                "gradle.projectsEvaluated {\n"
                "  gradle.rootProject.project(':composeApp').tasks.named('desktopTest').configure {\n"
                "    reports.junitXml.outputLocation.set(new File(System.getenv('COMPOSE_EPUB_HIT_JUNIT')))\n"
                "  }\n}\n", encoding="utf-8")
            command.extend(["--init-script", str(init_script)])
        subprocess.run([*command, ":composeApp:desktopTest", "--rerun", *filters], cwd=ROOT, env=env, check=True)
        report = read_json(temporary)
        for key, identity in identities.items():
            verify_control_result(junit_dir, identity)
            if identity != control_identity(identity["className"], identity["methodName"]):
                raise ValueError(f"采集期间 {identity['className']} 测试源码发生变化")
            report[key] = {**identity, "passed": True}
        if any(report["config"].get(key) != value for key, value in
               (("width", width), ("height", height), ("fontSize", font_size))):
            raise ValueError("命中报告与请求的视口或字号不一致")
        report["summary"] = summarize(report, [path.stem for path in paths])
        controls = summarize({**report, "cases": report["controls"]}, [LINK_CONTROL])
        totals = controls["totals"]
        controls["expectations"] = {
            f"{mode}/{status}": totals.get(f"{mode}/link/{status}", 0) > 0
            for mode in MODES for status in ("hit", "rejected", "uncovered")
        }
        report["controlSummary"] = controls
        report["productionSourceSha256"] = production
        report["captureSourceSha256"] = probe
        report["suiteSha256"] = manifest["inputSha256"]
        report["preset"] = args.preset
        report["inputs"] = [{"name": case["name"], "epubSha256": case["epubSha256"],
                             "externalResources": case.get("externalResources", [])} for case in cases]
        temporary.write_text(json.dumps(report, ensure_ascii=False, allow_nan=False, indent=2) + "\n", encoding="utf-8")
        temporary.rename(out)
    print(f"已保存 {len(cases)} 个样例的命中证据 {out}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--suite", required=True, type=Path)
    parser.add_argument("--fonts", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--preset", default="snapshot", choices=MATRIX_PRESETS)
    parser.add_argument("--case", action="append", default=[])
    parser.add_argument("--batch", action="append", default=[], type=int)
    parser.add_argument("--font-variant-control", action="store_true",
                        help="为 15、81 运行固定摘要的本机 SFNS 字形和伸缩对照，缺字体时拒绝出具成功报告")
    parser.add_argument("--online", action="store_true")
    try:
        capture(parser.parse_args())
    except (KeyError, OSError, ValueError, subprocess.CalledProcessError) as error:
        parser.exit(1, f"采集失败：{error}\n")
    return 0


if __name__ == "__main__":
    sys.exit(main())
