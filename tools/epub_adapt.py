#!/usr/bin/env python3
"""EPUB 真机适配流程：真机截图 → 拉取当前书 → 浏览器渲染同位置 → 图像对比。

子命令可以串行执行，也可用 `run` 一次完成：
    python3 tools/epub_adapt.py capture --serial <adb serial> --out <dir> \
        --viewport 364x683 --content-origin 28,319
    python3 tools/epub_adapt.py render --out <dir>
    python3 tools/epub_adapt.py compare --out <dir>
    python3 tools/epub_adapt.py run --serial <adb serial> --out <dir> \
        --viewport 364x683 --content-origin 28,319

`--viewport` 是阅读器实际排版的 CSS 视口（默认宽度可由屏幕密度和左右页边距推算，
高度见文档）；`--content-origin` 是该视口在真机截图中的左上角物理像素坐标。
不传时 capture 会记录建议值，render/compare 会要求显式提供。
"""
import argparse
import json
import os
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import time
import urllib.parse
import zipfile
import zlib
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parents[1]
APP = 'dev.composeepub.demo'
INDEX = 'files/library/index.xml'
PREFS = 'files/library/reader-preferences.xml'


def adb(serial, args, binary=False, timeout=120):
    command = ['adb'] + (['-s', serial] if serial else []) + list(args)
    result = subprocess.run(command, capture_output=True, timeout=timeout)
    if result.returncode != 0:
        raise RuntimeError('命令失败：%s\n%s' % (' '.join(command), result.stderr.decode('utf-8', 'replace')[-500:]))
    return result.stdout if binary else result.stdout.decode('utf-8', 'replace')


def sleep(seconds):
    time.sleep(seconds)


def parse_index(data):
    root = ET.fromstring(data)
    books = []
    for element in root.findall('book'):
        cfi = element.findtext('cfi') or ''
        books.append({
            'id': element.get('id', ''),
            'title': element.findtext('title') or '',
            'author': element.findtext('author') or '',
            'lastReadAt': int(element.get('lastReadAt') or 0),
            'cfi': cfi.strip(),
            'pageIndex': int(element.find('cfi').get('pageIndex')) if element.find('cfi') is not None and
            element.find('cfi').get('pageIndex', '').isdigit() else None,
            'contentRevision': element.find('cfi').get('contentRevision') if element.find('cfi') is not None else None,
        })
    return books


def parse_preferences(data):
    root = ET.fromstring(data)
    attributes = dict(root.attrib)
    corners = root.find('corners')
    if corners is not None:
        attributes['corners'] = dict(corners.attrib)
    return attributes


def parse_size(text):
    match = re.search(r'Physical size:\s*(\d+)x(\d+)', text)
    if match:
        return int(match.group(1)), int(match.group(2))
    match = re.search(r'(\d+)x(\d+)', text)
    if not match:
        raise ValueError('无法解析屏幕尺寸：%r' % text)
    return int(match.group(1)), int(match.group(2))


def parse_density(text):
    match = re.search(r'Physical density:\s*(\d+)', text) or re.search(r'(\d+)', text)
    if not match:
        raise ValueError('无法解析屏幕密度：%r' % text)
    return int(match.group(1)) / 160.0


def parse_system_insets(text):
    """从 dumpsys window windows 读取状态栏 / 导航栏像素高度；读不到时返回 None。"""
    top = bottom = None
    left = right = None
    for line in text.splitlines():
        if 'InsetsFrameProvider' not in line or 'insetsSize=Insets{' not in line:
            continue
        if 'type=statusBars' in line:
            match = re.search(r'insetsSize=Insets\{left=(\d+), top=(\d+), right=(\d+), bottom=(\d+)\}', line)
            if match:
                top = max(top or 0, int(match.group(2)))
                left = max(left or 0, int(match.group(1)))
                right = max(right or 0, int(match.group(3)))
        elif 'type=navigationBars' in line:
            match = re.search(r'insetsSize=Insets\{left=(\d+), top=(\d+), right=(\d+), bottom=(\d+)\}', line)
            if match:
                bottom = max(bottom or 0, int(match.group(4)))
    if top is None or bottom is None:
        return None
    return {'top': top, 'bottom': bottom, 'left': left or 0, 'right': right or 0}


def suggested_viewport(screen, density, prefs, insets):
    margins = lambda key: float(prefs.get(key, 0))
    corners = prefs.get('corners', {})
    has_header = any(corners.get(key, 'hidden') != 'hidden' for key in ('top-left', 'top-right'))
    has_footer = any(corners.get(key, 'hidden') != 'hidden' for key in ('bottom-left', 'bottom-right')) or \
        str(prefs.get('device-status', '')).lower() == 'true'
    header_space = 22.0 if has_header else 0.0
    footer_space = 24.0 if has_footer else 0.0
    width = int(screen[0] / density - margins('left') - margins('right'))
    insets = insets or {'top': 0, 'bottom': 0}
    safe_height = (screen[1] - insets['top'] - insets['bottom']) / density
    height = int(safe_height - margins('top') - margins('bottom') - header_space - footer_space)
    return width, height, header_space, footer_space


def chapter_hrefs(epub_path, dest):
    with zipfile.ZipFile(epub_path) as archive:
        container = ET.fromstring(archive.read('META-INF/container.xml'))
        rootfile = next(node for node in container.iter() if node.tag.split('}')[-1] == 'rootfile')
        opf_path = rootfile.get('full-path')
        if not opf_path:
            raise ValueError('container.xml 没有 full-path')
        opf = ET.fromstring(archive.read(opf_path))
    base = Path(opf_path).parent
    manifest = {}
    for item in opf.iter():
        if item.tag.split('}')[-1] == 'item' and item.get('id'):
            manifest[item.get('id')] = item
    refs = [node.get('idref') for node in opf.iter() if node.tag.split('}')[-1] == 'itemref' and node.get('idref')]
    chapters = []
    for index, idref in enumerate(refs):
        item = manifest.get(idref)
        if item is None:
            continue
        href = urllib.parse.unquote(item.get('href', ''))
        chapters.append({'index': index, 'href': str((base / href)).replace('\\', '/'),
                         'mediaType': item.get('media-type', ''), 'idref': idref})
    return opf_path, chapters


def spine_index_from_cfi(cfi):
    match = re.search(r'^epubcfi\(/6/(\d+)', cfi or '')
    if not match:
        return None
    step = int(match.group(1))
    if step < 2 or step % 2:
        return None
    return step // 2 - 1


def extract_epub(epub_path, dest):
    dest = Path(dest).resolve()
    dest.mkdir(parents=True, exist_ok=True)
    with zipfile.ZipFile(epub_path) as archive:
        for info in archive.infolist():
            target = (dest / info.filename).resolve()
            if target != dest and dest not in target.parents:
                raise ValueError('EPUB 条目越界：%s' % info.filename)
        archive.extractall(dest)
    return dest


def reader_style_css(prefs):
    """把设备阅读参数近似注入浏览器；不是引擎排版算法的替代。"""
    font_size = float(prefs.get('font-size', 20.0))
    line_height = float(prefs.get('line-height', 1.6))
    paragraph_spacing = float(prefs.get('paragraph-spacing', 0.0))
    rules = [
        '/* EPUB 适配：按设备阅读偏好注入的近似阅读样式 */',
        'html { font-size: %gpx !important; -webkit-text-size-adjust: 100%% !important; }' % font_size,
        'body { line-height: %g !important; }' % line_height,
    ]
    if paragraph_spacing:
        rules.append('p { line-height: %g !important; margin-top: %gpx !important; margin-bottom: %gpx !important; }'
                     % (line_height, paragraph_spacing, paragraph_spacing))
    return '\n'.join(rules) + '\n'


# ---------------------------------------------------------------------------
# 纯标准库 PNG 编解码与 JPEG 不在范围内；Chrome/真机截图都是 8 位 RGB/RGBA PNG。

def png_decode(data):
    if data[:8] != b'\x89PNG\r\n\x1a\n':
        raise ValueError('不是 PNG 文件')
    offset = 8
    width = height = channels = None
    palette = None
    idat = bytearray()
    while offset < len(data):
        length = struct.unpack('>I', data[offset:offset + 4])[0]
        kind = data[offset + 4:offset + 8]
        chunk = data[offset + 8:offset + 8 + length]
        offset += 12 + length
        if kind == b'IHDR':
            width, height, depth, color_type, _, _, interlace = struct.unpack('>IIBBBBB', chunk)
            if depth != 8 or interlace != 0 or color_type not in (0, 2, 4, 6):
                raise ValueError('暂不支持此 PNG 格式：depth=%s type=%s interlace=%s'
                                 % (depth, color_type, interlace))
            channels = {0: 1, 2: 3, 4: 2, 6: 4}[color_type]
        elif kind == b'IDAT':
            idat += chunk
        elif kind == b'IEND':
            break
    if not width or channels is None:
        raise ValueError('PNG 缺少 IHDR')
    raw = zlib.decompress(bytes(idat))
    stride = width * channels
    rows = []
    previous = bytearray(stride)
    cursor = 0
    for _ in range(height):
        filter_type = raw[cursor]
        cursor += 1
        line = bytearray(raw[cursor:cursor + stride])
        cursor += stride
        if filter_type == 1:
            for i in range(channels, stride):
                line[i] = (line[i] + line[i - channels]) & 255
        elif filter_type == 2:
            for i in range(stride):
                line[i] = (line[i] + previous[i]) & 255
        elif filter_type == 3:
            for i in range(stride):
                left = line[i - channels] if i >= channels else 0
                line[i] = (line[i] + ((left + previous[i]) >> 1)) & 255
        elif filter_type == 4:
            for i in range(stride):
                a = line[i - channels] if i >= channels else 0
                b = previous[i]
                c = previous[i - channels] if i >= channels else 0
                p = a + b - c
                pa, pb, pc = abs(p - a), abs(p - b), abs(p - c)
                predictor = a if pa <= pb and pa <= pc else (b if pb <= pc else c)
                line[i] = (line[i] + predictor) & 255
        elif filter_type != 0:
            raise ValueError('未知 PNG 过滤器 %d' % filter_type)
        rows.append(line)
        previous = line
    return width, height, channels, rows


def png_rgb(width, height, channels, rows):
    """返回 RGB 字节列表（每行 width*3）。"""
    if channels == 3:
        return rows
    result = []
    for line in rows:
        out = bytearray(width * 3)
        if channels == 4:
            for x in range(width):
                out[x * 3:x * 3 + 3] = line[x * 4:x * 4 + 3]
        elif channels == 1:
            for x in range(width):
                v = line[x]
                out[x * 3:x * 3 + 3] = bytes((v, v, v))
        elif channels == 2:
            for x in range(width):
                v = line[x * 2]
                out[x * 3:x * 3 + 3] = bytes((v, v, v))
        result.append(out)
    return result


def png_write(path, width, height, rows):
    def chunk(kind, payload):
        return struct.pack('>I', len(payload)) + kind + payload + struct.pack('>I', zlib.crc32(kind + payload) & 0xffffffff)
    raw = b''.join(b'\x00' + row for row in rows)
    (Path(path)).write_bytes(b'\x89PNG\r\n\x1a\n' + chunk(b'IHDR', struct.pack('>IIBBBBB', width, height, 8, 2, 0, 0, 0)) +
                            chunk(b'IDAT', zlib.compress(raw, 6)) + chunk(b'IEND', b''))


def crop_rows(rows, x, y, width, height):
    return [row[x * 3:(x + width) * 3] for row in rows[y:y + height]]


def resize_nearest(rows, width, height, new_width, new_height):
    out = []
    for y in range(new_height):
        source_y = min(height - 1, int((y + 0.5) * height / new_height))
        line = rows[source_y]
        if width == new_width:
            out.append(line)
            continue
        buf = bytearray(new_width * 3)
        for x in range(new_width):
            sx = min(width - 1, int((x + 0.5) * width / new_width))
            buf[x * 3:x * 3 + 3] = line[sx * 3:sx * 3 + 3]
        out.append(buf)
    return out


def compare_images(device_path, browser_path, content_rect, out_dir, threshold=32):
    device_width, device_height, channels, device_rows = png_decode(Path(device_path).read_bytes())
    browser_width, browser_height, bchannels, browser_rows = png_decode(Path(browser_path).read_bytes())
    device_rgb = png_rgb(device_width, device_height, channels, device_rows)
    browser_rgb = png_rgb(browser_width, browser_height, bchannels, browser_rows)
    x, y, width, height = content_rect
    if x < 0 or y < 0 or x + width > device_width or y + height > device_height:
        raise ValueError('content-rect %s 超出真机截图 %sx%s' % (content_rect, device_width, device_height))
    device_crop = crop_rows(device_rgb, x, y, width, height)
    if (width, height) != (browser_width, browser_height):
        device_crop = resize_nearest(device_crop, width, height, browser_width, browser_height)
    width, height = browser_width, browser_height
    diff_rows = []
    mismatch = 0
    total_abs = 0
    bbox = None
    cell = 64
    grid = {}
    for yy in range(height):
        a = device_crop[yy]
        b = browser_rgb[yy]
        out = bytearray(width * 3)
        for xx in range(width):
            i = xx * 3
            d0 = abs(a[i] - b[i])
            d1 = abs(a[i + 1] - b[i + 1])
            d2 = abs(a[i + 2] - b[i + 2])
            d = max(d0, d1, d2)
            total_abs += d0 + d1 + d2
            if d > threshold:
                mismatch += 1
                out[i], out[i + 1], out[i + 2] = 255, 40, 40
                if bbox is None:
                    bbox = [xx, yy, xx + 1, yy + 1]
                else:
                    bbox[0] = min(bbox[0], xx); bbox[1] = min(bbox[1], yy)
                    bbox[2] = max(bbox[2], xx + 1); bbox[3] = max(bbox[3], yy + 1)
                key = (xx // cell, yy // cell)
                grid[key] = grid.get(key, 0) + 1
            else:
                gray = int((b[i] * 299 + b[i + 1] * 587 + b[i + 2] * 114) / 1000)
                gray = 210 + gray * 45 // 255
                out[i], out[i + 1], out[i + 2] = gray, gray, gray
        diff_rows.append(out)
    out_dir = Path(out_dir)
    png_write(out_dir / 'diff.png', width, height, diff_rows)
    # 缩小三栏预览，便于快速目视：真机 | 浏览器 | 差异。
    preview_w = 364
    preview_h = max(1, int(round(height * preview_w / width)))
    panels = [resize_nearest(device_crop, width, height, preview_w, preview_h),
              resize_nearest(browser_rgb, width, height, preview_w, preview_h),
              resize_nearest(diff_rows, width, height, preview_w, preview_h)]
    preview_rows = [b''.join(panel[y] for panel in panels) for y in range(preview_h)]
    png_write(out_dir / 'compare-preview.png', preview_w * 3, preview_h, preview_rows)
    hotspots = sorted(
        [{'cell': [gx * cell, gy * cell, min(width, (gx + 1) * cell), min(height, (gy + 1) * cell)],
          'mismatchPixels': count, 'mismatchRatio': round(count / (cell * cell), 4)}
         for (gx, gy), count in grid.items()], key=lambda item: -item['mismatchPixels'])[:12]
    report = {
        'threshold': threshold,
        'browserSize': [width, height],
        'deviceScreenshotSize': [device_width, device_height],
        'contentRect': list(content_rect),
        'totalPixels': width * height,
        'mismatchPixels': mismatch,
        'mismatchRatio': round(mismatch / (width * height), 4),
        'meanChannelAbsDiff': round(total_abs / (width * height * 3), 2),
        'mismatchBoundingBox': bbox,
        'hotspots': hotspots,
    }
    return report


def find_chrome(explicit=None):
    candidates = [explicit, str(Path('/Applications/Google Chrome.app/Contents/MacOS/Google Chrome')) if sys.platform == 'darwin' else None,
                  shutil.which('google-chrome'), shutil.which('chromium'), shutil.which('chromium-browser')]
    for candidate in candidates:
        if candidate and Path(candidate).is_file():
            return candidate
    raise RuntimeError('找不到 Chrome，请用 --chrome 或环境变量 EPUB_ADAPT_CHROME 指定')


def find_node():
    node = shutil.which('node')
    if not node:
        raise RuntimeError('找不到 node，无法运行 CDP 渲染助手')
    return node


# ---------------------------------------------------------------------------
# 子命令

def capture(args):
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    device_png = out / 'device.png'
    device_png.write_bytes(adb(args.serial, ['exec-out', 'screencap', '-p'], binary=True))
    width, height, channels, rows = png_decode(device_png.read_bytes())
    index_data = adb(args.serial, ['exec-out', 'run-as', APP, 'cat', INDEX], binary=True)
    prefs_data = adb(args.serial, ['exec-out', 'run-as', APP, 'cat', PREFS], binary=True)
    (out / 'index.xml').write_bytes(index_data)
    (out / 'reader-preferences.xml').write_bytes(prefs_data)
    books = parse_index(index_data)
    if args.book_id:
        book = next(item for item in books if item['id'] == args.book_id)
    elif args.title:
        book = next(item for item in books if item['title'] == args.title)
    else:
        candidates = [item for item in books if item['cfi'] and item['lastReadAt']]
        if not candidates:
            raise RuntimeError('索引里没有带 CFI 的最近阅读记录')
        book = max(candidates, key=lambda item: item['lastReadAt'])
    epub_data = adb(args.serial, ['exec-out', 'run-as', APP, 'cat', 'files/library/%s/source.epub' % book['id']],
                    binary=True, timeout=300)
    (out / 'book.epub').write_bytes(epub_data)
    prefs = parse_preferences(prefs_data)
    wm_size = adb(args.serial, ['shell', 'wm', 'size'])
    wm_density = adb(args.serial, ['shell', 'wm', 'density'])
    screen = parse_size(wm_size)
    density = parse_density(wm_density)
    try:
        insets = parse_system_insets(adb(args.serial, ['shell', 'dumpsys', 'window', 'windows']))
    except Exception:
        insets = None
    suggested = suggested_viewport(screen, density, prefs, insets)
    viewport = None
    content_rect = None
    if args.viewport:
        match = re.fullmatch(r'(\d+)x(\d+)', args.viewport)
        if not match:
            raise ValueError('--viewport 需要 宽x高，例如 364x683')
        viewport = [int(match.group(1)), int(match.group(2))]
    if args.content_rect:
        content_rect = [int(value) for value in args.content_rect.split(',')]
        if len(content_rect) != 4:
            raise ValueError('--content-rect 需要 x,y,w,h')
    elif args.content_origin:
        ox, oy = [int(value) for value in args.content_origin.split(',')]
        if viewport is None:
            raise ValueError('--content-origin 需要同时给出 --viewport')
        content_rect = [ox, oy, round(viewport[0] * density), round(viewport[1] * density)]
    # 真机内容区原点受系统安全区/刘海影响，不能只靠状态栏高度推断；未显式给出时留空。
    received = {
        'createdAt': time.strftime('%Y-%m-%dT%H:%M:%S%z'),
        'app': APP,
        'serial': args.serial or '',
        'device': {'screenshot': [width, height], 'screen': list(screen), 'density': density,
                   'systemInsetsPx': insets},
        'book': book,
        'preferences': prefs,
        'viewport': viewport,
        'contentRect': content_rect,
        'suggestedViewport': [suggested[0], suggested[1]],
        'captureNotes': 'viewport 高度需结合设备实际安全区；suggestedViewport 仅供参考。',
        'files': {'device': 'device.png', 'index': 'index.xml', 'preferences': 'reader-preferences.xml',
                  'epub': 'book.epub'},
    }
    (out / 'capture.json').write_text(json.dumps(received, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('真机截图 %dx%d，当前书：%s' % (width, height, book['title']))
    print('CFI：%s（chapter pageIndex=%s）' % (book['cfi'], book['pageIndex']))
    print('建议视口 %sx%s（参考值，需按截图校准）；本次视口=%s contentRect=%s' % (suggested[0], suggested[1], viewport, content_rect))
    if not content_rect:
        print('提示：compare 需要 --content-origin x,y（视口左上角截图物理坐标）或 --content-rect x,y,w,h。')
    return received


def render(args):
    out = Path(args.out)
    capture_data = json.loads((out / 'capture.json').read_text(encoding='utf-8'))
    viewport = capture_data.get('viewport')
    if getattr(args, 'viewport', None):
        viewport = [int(value) for value in args.viewport.split('x')]
    if not viewport:
        raise SystemExit('缺少视口：请给 capture 或 render 传 --viewport 宽x高（参考 suggestedViewport，必要时用真机截图校准）')
    density = capture_data['device']['density']
    epub_path = out / 'book.epub'
    epub_dir = out / 'epub'
    if epub_dir.exists():
        shutil.rmtree(epub_dir)
    extract_epub(epub_path, epub_dir)
    opf_path, chapters = chapter_hrefs(epub_path, epub_dir)
    cfi = capture_data['book']['cfi']
    spine_index = spine_index_from_cfi(cfi) if args.spine_index is None else args.spine_index
    if spine_index is None or not (0 <= spine_index < len(chapters)):
        raise SystemExit('无法从 CFI 解析章节（%r）；请传 --spine-index 0..%d' % (cfi, len(chapters) - 1))
    chapter = chapters[spine_index]
    chapter_path = (epub_dir / chapter['href']).resolve()
    if not chapter_path.is_file():
        raise SystemExit('章节文件不存在：%s' % chapter_path)
    page_index = capture_data['book'].get('pageIndex') or 0
    anchor = '' if page_index == 0 else cfi
    browser = out / 'browser'
    browser.mkdir(exist_ok=True)
    chrome = find_chrome(args.chrome or os.environ.get('EPUB_ADAPT_CHROME'))
    node = find_node()
    styles = ['original', 'reader'] if args.style == 'both' else [args.style]
    outputs = {}
    for style in styles:
        target = browser / ('%s.png' % style)
        css = reader_style_css(capture_data['preferences']) if style == 'reader' else ''
        info = browser / ('%s.json' % style)
        command = [node, str(ROOT / 'tools/epub_adapt_browser.mjs'), '--chrome', chrome, '--url', chapter_path.as_uri(),
                   '--out', str(target), '--width', str(viewport[0]), '--height', str(viewport[1]),
                   '--dpr', str(density), '--cfi', anchor, '--info', str(info), '--timeout-ms', '30000']
        if css:
            command += ['--style-css', css]
        result = subprocess.run(command, capture_output=True, text=True, timeout=90)
        if result.returncode != 0:
            raise SystemExit('浏览器渲染失败（%s）：%s' % (style, (result.stderr or result.stdout)[-800:]))
        outputs[style] = {'image': str(target.relative_to(out)), 'info': json.loads(info.read_text(encoding='utf-8'))}
    render_data = {
        'chapter': chapter,
        'spineIndex': spine_index,
        'opfPath': opf_path,
        'viewport': viewport,
        'density': density,
        'anchorCfi': anchor,
        'styles': outputs,
        'readerStyleCss': reader_style_css(capture_data['preferences']),
        'notes': 'reader 样式是设备阅读参数的近似注入，仅用于对齐参考；样式真源仍是章节原书 CSS。',
    }
    (out / 'render.json').write_text(json.dumps(render_data, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('已渲染章节：#%d %s' % (spine_index, chapter['href']))
    for style, info in outputs.items():
        print('  %s: %s' % (style, info['image']))
    return render_data


def compare(args):
    out = Path(args.out)
    capture_data = json.loads((out / 'capture.json').read_text(encoding='utf-8'))
    render_data = json.loads((out / 'render.json').read_text(encoding='utf-8'))
    rect = capture_data.get('contentRect')
    if getattr(args, 'content_rect', None):
        rect = [int(value) for value in args.content_rect.split(',')]
    if not rect:
        raise SystemExit('缺少真机内容区：请给 capture 传 --content-origin/--content-rect，或给 compare 传 --content-rect x,y,w,h')
    style = args.against
    if style == 'auto':
        style = 'reader' if 'reader' in render_data['styles'] else 'original'
    if style not in render_data['styles']:
        raise SystemExit('render 结果里没有 %s 样式' % style)
    browser_path = out / render_data['styles'][style]['image']
    report = compare_images(out / 'device.png', browser_path, rect, out, args.threshold)
    report['against'] = style
    report['browserImage'] = str(browser_path)
    (out / 'compare.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    print('对比（%s）：%d/%d 像素超过阈值 %d，占 %.2f%%，平均通道差 %.2f' % (
        style, report['mismatchPixels'], report['totalPixels'], args.threshold,
        report['mismatchRatio'] * 100, report['meanChannelAbsDiff']))
    print('差异图：%s；三栏预览：%s' % (out / 'diff.png', out / 'compare-preview.png'))
    for hotspot in report['hotspots'][:5]:
        print('  热点 x=%d..%d y=%d..%d：%d 像素' % (hotspot['cell'][0], hotspot['cell'][2], hotspot['cell'][1], hotspot['cell'][3], hotspot['mismatchPixels']))
    return report


def run(args):
    capture(args)
    render(args)
    return compare(args)


def add_capture_options(parser):
    parser.add_argument('--serial', help='adb 设备序列号；只有一台设备时可省略')
    parser.add_argument('--viewport', help='真机 CSS 内容视口 宽x高，例如 364x683')
    parser.add_argument('--content-origin', help='真机内容视口在截图中的左上角物理像素 x,y')
    parser.add_argument('--content-rect', help='真机内容区物理像素 x,y,w,h（优先于 origin）')
    parser.add_argument('--book-id', help='指定书 id；默认取 lastReadAt 最大的书')
    parser.add_argument('--title', help='指定书名；默认取 lastReadAt 最大的书')


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = parser.add_subparsers(dest='command', required=True)
    for name, function in [('capture', capture), ('render', render), ('compare', compare), ('run', run)]:
        item = sub.add_parser(name, help={'capture': '真机截图并拉取当前书与阅读位置',
                                          'render': '用浏览器渲染当前章节（original / reader）',
                                          'compare': '对比真机内容区与浏览器截图',
                                          'run': 'capture + render + compare'}[name])
        item.set_defaults(function=function)
        item.add_argument('--out', required=True)
        if name in ('capture', 'run'):
            add_capture_options(item)
        if name in ('render', 'run'):
            item.add_argument('--chrome', help='Chrome 可执行文件路径')
            if name == 'render':
                item.add_argument('--viewport', help='覆盖 capture.json 中的真机 CSS 内容视口 宽x高')
            item.add_argument('--style', choices=['original', 'reader', 'both'], default='both')
            item.add_argument('--spine-index', type=int, help='手动指定章节 spine 下标（CFI 无法解析时）')
        if name in ('compare', 'run'):
            if name == 'compare':
                item.add_argument('--content-rect', help='覆盖 capture.json 中的真机内容区 x,y,w,h')
            item.add_argument('--against', choices=['auto', 'original', 'reader'], default='auto')
            item.add_argument('--threshold', type=int, default=32, help='通道最大差超过该值记为差异像素')
    args = parser.parse_args()
    args.function(args)


if __name__ == '__main__':
    main()
