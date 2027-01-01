"""在仓外副本构建独立、不可调试的真机基准包，不安装或修改正式应用。"""
import argparse
import hashlib
import io
import json
import re
from pathlib import Path
import subprocess
from zipfile import ZipFile, ZipInfo

import build_mixed_epub as sample
from benchmark_probes import instrument
from capture_android import BUILD_INPUTS, PRODUCTION, ROOT, digest


def create_books(directory):
    sample.build(directory / "mixed.epub")
    with ZipFile(directory / "mixed.epub") as source:
        base = {entry: source.read(entry) for entry in source.namelist()}
    for name in ("plain", "notes"):
        files = base.copy()
        manifest, spine = [], []
        for chapter in range(1, 6):
            note = '<sup><a href="#tip"><img class="icon" src="signal.png"/></a></sup>' if name == "notes" else ""
            text = "".join(f'<p id="p{i}">第{chapter}章第{i}段。{sample.LONG_TEXT}{note}</p>'
                           for i in range(1, 501 if name == "plain" else 51))
            if note:
                text += '<aside epub:type="footnote" id="tip">潮汐记录。</aside>'
            files[f"EPUB/chapter{chapter}.xhtml"] = sample.xhtml(str(chapter), text)
            if chapter > 2:
                manifest.append(f'<item id="c{chapter}" href="chapter{chapter}.xhtml" media-type="application/xhtml+xml"/>')
                spine.append(f'<itemref idref="c{chapter}"/>')
        files["EPUB/book.opf"] = base["EPUB/book.opf"].decode().replace(
            "</manifest>", "".join(manifest) + "</manifest>").replace("</spine>", "".join(spine) + "</spine>")
        files["EPUB/nav.xhtml"] = base["EPUB/nav.xhtml"].replace(b"#first", b"#p1").replace(b"#finish", b"#p1")
        with ZipFile(directory / f"{name}.epub", "x") as book:
            for path, data in files.items():
                book.writestr(ZipInfo(path), data)


def extract_revision(project, revision):
    # 两次都从指定提交提取生产代码，统一使用本次采集器与合成书。
    inputs = [*BUILD_INPUTS, *PRODUCTION]
    # 早期基线在构建脚本内声明版本，不能从当前工作树补入版本文件。
    build_script = subprocess.check_output(["git", "show", f"{revision}:build.gradle.kts"], cwd=ROOT)
    if b"sdk/version.txt" not in build_script:
        inputs.remove("sdk/version.txt")
    # 改名前的基线保留原模块和类型，仅让采集器适配该提交。
    engine = "epub-engine" if b'project(":epub-engine")' in build_script else "epubflux-engine"
    inputs = [path.replace("epubflux-engine/", f"{engine}/") for path in inputs]
    contents = subprocess.check_output(["git", "archive", "--format=zip", revision, "--", *inputs], cwd=ROOT)
    with ZipFile(io.BytesIO(contents)) as archive:
        archive.extractall(project)
    (project / "gradlew").chmod(0o755)
    return engine, re.search(rb'group = "([^"]+)"', build_script)[1].decode()


def prepare(project, revision):
    engine, group = extract_revision(project, revision)
    module = project / "composeApp"
    src = module / "src/androidMain"
    # 旧提交的应用包与库的 Maven 组不同，按目标提交生成入口和测量代码。
    package = re.search(r'namespace = "([^"]+)"', (module / "build.gradle.kts").read_text())[1]
    instrument(project, engine, package)
    probes = list((ROOT / "tools/android_benchmark").glob("*.kt"))
    for path in probes:
        code = path.read_text().replace("package dev.epubflux", f"package {package}")
        code = code.replace("import dev.epubflux.ui.", f"import {package}.ui.")
        code = code.replace("import dev.epubflux.", f"import {group}.")
        if engine == "epub-engine":
            code = code.replace("EpubFlux", "EpubEngine")
        (src / "kotlin" / path.name).write_text(code)
    manifest = src / "AndroidManifest.xml"
    text = manifest.read_text().replace(f"{package}.MainActivity", f"{package}.BenchmarkActivity")
    manifest.write_text(text.replace("@string/app_name", "EPUB 性能采集"))
    assets = src / "assets/benchmark"
    assets.mkdir(parents=True)
    create_books(assets)
    with (module / "build.gradle.kts").open("a") as build:
        build.write('''
tasks.configureEach { if (name.contains("lint", ignoreCase = true)) dependsOn(prepareReaderFontAssets) }
android {
    defaultConfig { minSdk = 31 }
    buildTypes.named("release") {
        applicationIdSuffix = ".benchmark"
        signingConfig = signingConfigs.getByName("debug")
        isDebuggable = false
    }
}
''')
    fingerprint = digest(project, [p for p in project.rglob("*") if p.is_file()])
    (assets / "identity.json").write_text(json.dumps(dict(
        revision=revision,
        source=fingerprint, probe=digest(ROOT, probes + [ROOT / "tools/benchmark_probes.py"]),
        books={p.name: hashlib.sha256(p.read_bytes()).hexdigest() for p in assets.glob("*.epub")})))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--out", required=True, type=Path)
    parser.add_argument("--revision", default="HEAD", help="生产代码提交")
    args = parser.parse_args()
    target = args.out.resolve()
    if target.is_relative_to(ROOT) or target.exists():
        parser.error("请指定尚不存在的仓外目录")
    target.mkdir(parents=True)
    revision = subprocess.check_output(["git", "rev-parse", "--verify", "--end-of-options",
                                        args.revision + "^{commit}"], cwd=ROOT, text=True).strip()
    prepare(target, revision)
    subprocess.run([target / "gradlew", "--offline", ":composeApp:assembleRelease"], cwd=target, check=True)
    print(target / "composeApp/build/outputs/apk/release/composeApp-release.apk")


if __name__ == "__main__":
    main()
