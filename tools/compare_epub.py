"""用两个本地引擎解析同一批 EPUB，输出逐项差异，不在报告中写入正文。"""
import argparse
import base64
import collections
import json
import os
from pathlib import Path
import subprocess
import tempfile
import zipfile

ROOT = Path(__file__).resolve().parents[1]
PROBES = ROOT / 'tools/epub_diff'


def samples(directory):
    cases = {'未闭合段落': '<p id="a">甲😀<p id="b">乙',
             '错误嵌套': '<p>甲<b>乙<i>丙</b>丁</i>戊</p>',
             '表格缺标签': '<table><tr><td>甲<td>乙</table><p>丙</p>',
             '实体与注释': '<p>甲&amp;乙<!--注-->丙&#x1F600;丁</p>'}
    for name, body in cases.items():
        path = directory / f'{name}.epub'
        with zipfile.ZipFile(path, 'w') as archive:
            archive.writestr('mimetype', 'application/epub+zip')
            archive.writestr('META-INF/container.xml', '<container><rootfiles><rootfile full-path="book.opf"/></rootfiles></container>')
            archive.writestr('book.opf', '<package><metadata><title>对照</title></metadata><manifest>'
                             '<item id="c" href="c.xhtml" media-type="application/xhtml+xml"/>'
                             '</manifest><spine><itemref idref="c"/></spine></package>')
            archive.writestr('c.xhtml', f'<html><head/><body>{body}</body></html>')
        yield path


def read_rows(path):
    rows = {}
    with path.open() as source:
        for line in source:
            key, payload = line.rstrip('\n').split('\t')
            rows[key] = base64.b64decode(payload).decode()
    return logical_text(rows)


def logical_text(rows):
    # 注释或 CDATA 可将同一个 CFI 文本步拆成多个节点。仅合并 UTF-16 偏移连续的片段。
    result = {}
    counts = collections.Counter()
    for key, value in rows.items():
        if key.startswith('cfi.'):
            continue
        if not key.startswith('text.'):
            result[key] = value
            continue
        _, chapter, n = key.split('.')
        cfi = rows[f'cfi.{chapter}.{n}']
        last = f'{chapter}.{counts[chapter] - 1}'
        if f'cfi.{last}' in result:
            base, offset = result[f'cfi.{last}'][:-1].rsplit(':', 1)
            length = len(result[f'text.{last}'].encode('utf-16-le')) // 2
            if cfi == f'{base}:{int(offset) + length})':
                result[f'text.{last}'] += value
                continue
        pos = f'{chapter}.{counts[chapter]}'
        result[f'cfi.{pos}'] = cfi
        result[f'text.{pos}'] = value
        counts[chapter] += 1
    return result


def compare(path, left, right):
    differences = collections.Counter()
    examples = {}
    newlines = 0
    for key in sorted(left.keys() | right.keys()):
        field = key.split('.')[0]
        if left.get(key) == right.get(key) and field != 'error':
            continue
        if (field == 'text' and key in left and key in right and not left[key].strip()
                and left[key] == right[key].replace('\r\n', '\n').replace('\r', '\n')):
            newlines += 1
            continue
        differences[field] += 1
        examples.setdefault(field, {'位置': key} if field == 'text' else
                            {'位置': key, '本项目': left.get(key), 'Spectacular': right.get(key)})
    return {'文件': path.name, '本项目检查项': collections.Counter(k.split('.')[0] for k in left),
            '章节数': [sum(k.startswith('path.') for k in rows) for rows in (left, right)],
            '仅换行符不同的文本数': newlines, '差异数': differences, '首个差异': examples}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('books', nargs='*', type=Path)
    parser.add_argument('--spectacular', type=Path, default=ROOT.parent / 'Spectacular')
    parser.add_argument('--out', type=Path, required=True)
    parser.add_argument('--samples', action='store_true', help='同时运行内置异常样本')
    args = parser.parse_args()
    with tempfile.TemporaryDirectory() as scratch:
        directory = Path(scratch)
        books = [p.resolve(strict=True) for p in args.books]
        if not books or args.samples:
            books.extend(samples(directory))
        if any(not p.is_file() or '\n' in str(p) for p in books):
            parser.error('请提供 EPUB 文件路径，每个路径不得含换行')
        (directory / 'inputs').write_text(''.join(f'{p}\n' for p in books))
        env = dict(os.environ, EPUB_DIFF_DIR=scratch, EPUB_DIFF_PROBES=str(PROBES))
        init = directory / 'probe.gradle'
        init.write_text("""gradle.projectsEvaluated {
    def app = gradle.rootProject.project(':composeApp')
    app.kotlin.sourceSets.getByName('desktopTest').kotlin.srcDir(System.getenv('EPUB_DIFF_PROBES'))
    app.tasks.named('desktopTest').configure {
        def dir = System.getenv('EPUB_DIFF_DIR')
        reports.junitXml.outputLocation.set(new File(dir, 'xml'))
        reports.html.outputLocation.set(new File(dir, 'html'))
        binaryResultsDirectory.set(new File(dir, 'results'))
    }
}""")
        subprocess.run(['./gradlew', '--offline', '-I', init, '-PportableDesktopTests=true', ':composeApp:desktopTest',
                        '--rerun', '--tests', 'dev.composeepub.demo.epub.ParseEpubTest', '-q'], cwd=ROOT, env=env, check=True)
        subprocess.run(['flutter', 'test', '--no-pub', '-r', 'expanded', PROBES / 'parse_epub_test.dart'],
                       cwd=args.spectacular / 'packages/reader_core', env=env, check=True)
        reports = [compare(path, read_rows(directory / f'k{i}'), read_rows(directory / f'd{i}'))
                   for i, path in enumerate(books)]
        args.out.write_text(json.dumps(reports, ensure_ascii=False, indent=2) + '\n')
        return int(any(r['差异数'] for r in reports))


if __name__ == '__main__':
    raise SystemExit(main())
