#!/usr/bin/env python3
"""EPUB 真机适配流程：真机截图 → 拉取当前书 → 浏览器渲染同位置 → 自动选基准对比 → 归因报告。

子命令可以串行执行，也可用 `run` 一次完成：
    python3 tools/epub_adapt.py capture --serial <adb serial> --out <dir> \
        --viewport 364x683 --content-origin 28,319
    python3 tools/epub_adapt.py render --out <dir>
    python3 tools/epub_adapt.py compare --out <dir>
    python3 tools/epub_adapt.py report --out <dir>
    python3 tools/epub_adapt.py probe --out <dir> --fonts-dir <字体目录>   # 可选引擎探针
    python3 tools/epub_adapt.py run --serial <adb serial> --out <dir> \
        --viewport 364x683 --content-origin 28,319 --engine --fonts-dir <字体目录>

`--viewport` 是阅读器实际排版的 CSS 视口（默认宽度可由屏幕密度和左右页边距推算，
高度见文档）；`--content-origin` 是该视口在真机截图中的左上角物理像素坐标。
capture 会校验前台应用、按远端指纹缓存 EPUB；compare 自动选择 original/reader
中差异更小的基准；report 输出热点裁剪、DOM/CSS 线索与可选引擎绘制顺序检查。
"""
import argparse
import concurrent.futures
import hashlib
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


def foreground_package(serial):
    """当前前台应用包名；截图必须来自正在读取数据的目标包。"""
    activity = adb(serial, ['shell', 'dumpsys', 'activity', 'activities'])
    for line in activity.splitlines():
        if 'topResumedActivity' in line or 'mResumedActivity' in line:
            match = re.search(r'([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+', line)
            if match:
                return match.group(1)
    windows = adb(serial, ['shell', 'dumpsys', 'window', 'windows'])
    match = re.search(r'mCurrentFocus=.*?([A-Za-z0-9_.]+)/[A-Za-z0-9_.$]+', windows)
    return match.group(1) if match else None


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


def reader_scale(prefs):
    """引擎固定字号/间距的缩放基准：阅读字号 ÷ 16。"""
    return float(prefs.get('font-size', 20.0)) / 16.0


def reader_style_css(prefs):
    """注入阅读根字号、正文行高与段距；作者样式的固定 px 由浏览器助手按 reader-scale 改写。"""
    font_size = float(prefs.get('font-size', 20.0))
    line_height = float(prefs.get('line-height', 1.6))
    paragraph_spacing = float(prefs.get('paragraph-spacing', 0.0))
    prose = ['line-height: %g !important' % line_height]
    if paragraph_spacing:
        prose += ['margin-top: %gpx !important' % paragraph_spacing,
                  'margin-bottom: %gpx !important' % paragraph_spacing]
    rules = [
        '/* EPUB 适配：阅读偏好近似注入；作者固定 px 由浏览器助手按引擎规则缩放 */',
        'html { font-size: %gpx !important; -webkit-text-size-adjust: 100%% !important; }' % font_size,
        'body { line-height: %g !important; }' % line_height,
        'p.__epub_adapt_prose { %s; }' % '; '.join(prose),
    ]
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


def decode_rgb(path, cache=None):
    key = str(Path(path).resolve())
    if cache is not None and key in cache:
        return cache[key]
    width, height, channels, rows = png_decode(Path(path).read_bytes())
    value = (width, height, png_rgb(width, height, channels, rows))
    if cache is not None:
        cache[key] = value
    return value


def compare_pixels(device, browser, content_rect, threshold=32):
    """比较两张已解码 RGB 图，返回 (report, device_crop, diff_rows)；不写文件。"""
    device_width, device_height, device_rgb = device
    browser_width, browser_height, browser_rgb = browser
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
    return report, device_crop, diff_rows


def write_compare_artifacts(out_dir, report, device_crop, browser_rgb, diff_rows):
    """写出差异图、真机裁片、三栏预览与热点放大裁剪，并回填 hotspot.crop。"""
    out_dir = Path(out_dir)
    width, height = report['browserSize']
    png_write(out_dir / 'diff.png', width, height, diff_rows)
    png_write(out_dir / 'device-content.png', width, height, device_crop)
    preview_w = 364
    preview_h = max(1, int(round(height * preview_w / width)))
    panels = [resize_nearest(device_crop, width, height, preview_w, preview_h),
              resize_nearest(browser_rgb, width, height, preview_w, preview_h),
              resize_nearest(diff_rows, width, height, preview_w, preview_h)]
    preview_rows = [b''.join(panel[y] for panel in panels) for y in range(preview_h)]
    png_write(out_dir / 'compare-preview.png', preview_w * 3, preview_h, preview_rows)
    hotspot_dir = out_dir / 'hotspots'
    hotspot_dir.mkdir(exist_ok=True)
    for index, item in enumerate(report['hotspots'][:4], 1):
        x0, y0, x1, y1 = item['cell']
        x0 = max(0, x0 - 24); y0 = max(0, y0 - 24)
        x1 = min(width, x1 + 24); y1 = min(height, y1 + 24)
        cw, ch = x1 - x0, y1 - y0
        factor = 2
        crop_panels = [resize_nearest(crop_rows(device_crop, x0, y0, cw, ch), cw, ch, cw * factor, ch * factor),
                       resize_nearest(crop_rows(browser_rgb, x0, y0, cw, ch), cw, ch, cw * factor, ch * factor),
                       resize_nearest(crop_rows(diff_rows, x0, y0, cw, ch), cw, ch, cw * factor, ch * factor)]
        crop_rows_out = [b''.join(panel[row] for panel in crop_panels) for row in range(ch * factor)]
        crop_path = hotspot_dir / ('hot-%02d.png' % index)
        png_write(crop_path, cw * factor * 3, ch * factor, crop_rows_out)
        item['crop'] = str(crop_path.relative_to(out_dir))
        item['cropRegion'] = [x0, y0, cw, ch]


def compare_images(device_path, browser_path, content_rect, out_dir, threshold=32, write=True, cache=None):
    device = decode_rgb(device_path, cache)
    browser = decode_rgb(browser_path, cache)
    report, device_crop, diff_rows = compare_pixels(device, browser, content_rect, threshold)
    if write:
        write_compare_artifacts(out_dir, report, device_crop, browser[2], diff_rows)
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

def pull_book(serial, book, out):
    """拉取 source.epub；远端大小与 mtime 未变时复用本地缓存，避免反复经 adb 传大文件。"""
    cache_root = Path(os.environ.get('EPUB_ADAPT_CACHE', str(Path.home() / '.cache' / 'epub-adapt'))) / 'books'
    cache_root.mkdir(parents=True, exist_ok=True)
    try:
        remote = adb(serial, ['shell', "run-as %s stat -c '%%s %%y' files/library/%s/source.epub" % (APP, book['id'])])
    except RuntimeError:
        remote = ''
    size_text = remote.strip().split(' ', 1)[0] if remote.strip() else ''
    if size_text.isdigit():
        key = hashlib.sha1(('%s|%s' % (book['id'], remote.strip())).encode('utf-8')).hexdigest()[:20]
        cached = cache_root / (key + '.epub')
        if cached.is_file() and cached.stat().st_size == int(size_text):
            shutil.copyfile(cached, out / 'book.epub')
            return True
        data = adb(serial, ['exec-out', 'run-as', APP, 'cat', 'files/library/%s/source.epub' % book['id']],
                   binary=True, timeout=300)
        temp = cache_root / (key + '.tmp')
        temp.write_bytes(data)
        os.replace(temp, cached)
        shutil.copyfile(cached, out / 'book.epub')
        return False
    data = adb(serial, ['exec-out', 'run-as', APP, 'cat', 'files/library/%s/source.epub' % book['id']],
               binary=True, timeout=300)
    (out / 'book.epub').write_bytes(data)
    return False


def capture(args):
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    foreground = foreground_package(args.serial)
    if foreground and foreground != APP:
        raise SystemExit('前台应用是 %s，不是目标阅读器 %s；请先切回目标应用再截图，避免截到别的应用而读取错书。'
                         % (foreground, APP))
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
    book_cache_hit = pull_book(args.serial, book, out)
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
    paper_size = [round(screen[0] / density, 4), round(screen[1] / density, 4)]
    paper_bounds = None
    if content_rect:
        paper_bounds = [round(-content_rect[0] / density, 4), round(-content_rect[1] / density, 4),
                        round((screen[0] - content_rect[0]) / density, 4),
                        round((screen[1] - content_rect[1]) / density, 4)]
    received = {
        'createdAt': time.strftime('%Y-%m-%dT%H:%M:%S%z'),
        'app': APP,
        'foregroundPackage': foreground,
        'serial': args.serial or '',
        'device': {'screenshot': [width, height], 'screen': list(screen), 'density': density,
                   'systemInsetsPx': insets, 'paperCssSize': paper_size, 'paperBoundsCss': paper_bounds},
        'book': book,
        'preferences': prefs,
        'viewport': viewport,
        'contentRect': content_rect,
        'suggestedViewport': [suggested[0], suggested[1]],
        'captureNotes': 'viewport 高度需结合设备实际安全区；suggestedViewport 仅供参考。',
        'bookCacheHit': book_cache_hit,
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
    css = reader_style_css(capture_data['preferences'])

    def render_style(style):
        target = browser / ('%s.png' % style)
        info = browser / ('%s.json' % style)
        command = [node, str(ROOT / 'tools/epub_adapt_browser.mjs'), '--chrome', chrome, '--url', chapter_path.as_uri(),
                   '--out', str(target), '--width', str(viewport[0]), '--height', str(viewport[1]),
                   '--dpr', str(density), '--cfi', anchor, '--info', str(info), '--timeout-ms', '30000']
        fonts_dir = getattr(args, 'fonts_dir', None) or os.environ.get('EPUB_READER_FONTS_DIR')
        if fonts_dir:
            command += ['--fonts-dir', fonts_dir]
        if style == 'reader':
            command += ['--style-css', css, '--reader-scale', '%.6f' % reader_scale(capture_data['preferences'])]
        result = subprocess.run(command, capture_output=True, text=True, timeout=90)
        if result.returncode != 0:
            raise RuntimeError('浏览器渲染失败（%s）：%s' % (style, (result.stderr or result.stdout)[-800:]))
        return style, {'image': str(target.relative_to(out)), 'info': json.loads(info.read_text(encoding='utf-8'))}

    outputs = {}
    try:
        if len(styles) > 1:
            with concurrent.futures.ThreadPoolExecutor(max_workers=len(styles)) as pool:
                for style, value in pool.map(render_style, styles):
                    outputs[style] = value
        else:
            style, value = render_style(styles[0])
            outputs[style] = value
    except RuntimeError as error:
        raise SystemExit(str(error))
    render_data = {
        'chapter': chapter,
        'spineIndex': spine_index,
        'opfPath': opf_path,
        'viewport': viewport,
        'density': density,
        'anchorCfi': anchor,
        'styles': outputs,
        'readerStyleCss': css,
        'readerScale': reader_scale(capture_data['preferences']),
        'notes': 'reader 模式按引擎阅读缩放规则改写作者 px 样式并近似注入行高/段距；样式真源仍是章节原书 CSS。',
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
    requested = args.against
    styles = list(render_data['styles'])
    if requested != 'auto' and requested not in styles:
        raise SystemExit('render 结果里没有 %s 样式' % requested)
    candidates = styles if requested == 'auto' else [requested]
    cache = {}
    device = decode_rgb(out / 'device.png', cache)
    metrics = {}
    artifacts = {}
    for style in candidates:
        browser = decode_rgb(out / render_data['styles'][style]['image'], cache)
        report, device_crop, diff_rows = compare_pixels(device, browser, rect, args.threshold)
        metrics[style] = report
        artifacts[style] = (device_crop, browser[2], diff_rows)
    chosen = min(candidates, key=lambda style: (metrics[style]['mismatchRatio'], 0 if style == 'reader' else 1))
    report = metrics[chosen]
    write_compare_artifacts(out, report, *artifacts[chosen])
    summaries = {style: {key: metrics[style][key] for key in ('mismatchPixels', 'mismatchRatio', 'meanChannelAbsDiff')}
                 for style in candidates}
    report['against'] = chosen
    report['browserImage'] = str(out / render_data['styles'][chosen]['image'])
    report['byStyle'] = summaries
    (out / 'compare.json').write_text(json.dumps(report, ensure_ascii=False, indent=2) + '\n', encoding='utf-8')
    if len(summaries) > 1:
        print('基准差异：' + '；'.join('%s %.2f%%' % (style, item['mismatchRatio'] * 100)
                                    for style, item in summaries.items()) + ' → 采用 %s' % chosen)
    print('对比（%s）：%d/%d 像素超过阈值 %d，占 %.2f%%，平均通道差 %.2f' % (
        chosen, report['mismatchPixels'], report['totalPixels'], args.threshold,
        report['mismatchRatio'] * 100, report['meanChannelAbsDiff']))
    print('差异图：%s；三栏预览：%s' % (out / 'diff.png', out / 'compare-preview.png'))
    for index, hotspot in enumerate(report['hotspots'][:5], 1):
        print('  热点 %d x=%d..%d y=%d..%d：%d 像素%s' % (
            index, hotspot['cell'][0], hotspot['cell'][2], hotspot['cell'][1], hotspot['cell'][3],
            hotspot['mismatchPixels'], ('；裁剪 ' + hotspot['crop']) if hotspot.get('crop') else ''))
    return report


def probe(args):
    out = Path(args.out)
    capture_data = json.loads((out / 'capture.json').read_text(encoding='utf-8'))
    render_data = json.loads((out / 'render.json').read_text(encoding='utf-8'))
    gradlew = ROOT / 'gradlew'
    if not gradlew.is_file():
        raise SystemExit('找不到 gradlew，无法运行引擎探针；可继续用 compare/report 的 DOM 与像素线索。')
    env = os.environ.copy()
    env['EPUB_ADAPT_PROBE_OUT'] = str((out / 'engine.json').resolve())
    env['EPUB_ADAPT_PROBE_EPUB'] = str((out / 'book.epub').resolve())
    env['EPUB_ADAPT_PROBE_CHAPTER'] = str(render_data['spineIndex'])
    env['EPUB_ADAPT_PROBE_WIDTH'] = str(render_data['viewport'][0])
    env['EPUB_ADAPT_PROBE_HEIGHT'] = str(render_data['viewport'][1])
    prefs = capture_data.get('preferences', {})
    if prefs.get('font-size'):
        env['EPUB_ADAPT_PROBE_FONT_SIZE'] = str(prefs.get('font-size'))
        env['EPUB_ADAPT_PROBE_LINE_HEIGHT'] = str(prefs.get('line-height', ''))
        env['EPUB_ADAPT_PROBE_PARAGRAPH_SPACING'] = str(prefs.get('paragraph-spacing', ''))
    paper = capture_data.get('device', {}).get('paperBoundsCss')
    if paper:
        env['EPUB_ADAPT_PROBE_PAPER'] = ','.join(str(value) for value in paper)
    engine_path = out / 'engine.json'
    if engine_path.exists():
        engine_path.unlink()
    fonts_dir = getattr(args, 'fonts_dir', None) or os.environ.get('EPUB_READER_FONTS_DIR')
    command = [str(gradlew), ':composeApp:desktopTest', '--offline', '--rerun',
               '--tests', 'dev.composeepub.demo.layout.EpubAdaptProbeTest']
    if fonts_dir:
        command.append('-PreaderFontsDir=%s' % fonts_dir)
    print('运行引擎探针（当前章分页与绘制顺序）…')
    result = subprocess.run(command, cwd=str(ROOT), env=env, capture_output=True, text=True, timeout=240)
    if result.returncode != 0 or not engine_path.is_file():
        tail = ((result.stderr or '') + (result.stdout or ''))[-800:]
        raise SystemExit('引擎探针失败：%s' % tail)
    engine = json.loads(engine_path.read_text(encoding='utf-8'))
    first = engine['pages'][0] if engine.get('pages') else {}
    print('引擎探针：%d 页；首行框 %d、背景 %d、边框 %d、绘制步骤 %d → %s' % (
        len(engine.get('pages', [])), len(first.get('lines', [])), len(first.get('backgrounds', [])),
        len(first.get('borders', [])), len(first.get('paintSteps', [])), engine_path))
    return engine


def image_dimensions(path):
    """读取 PNG / JPEG 尺寸，仅用于报告整页背景 cover 的缩放口径。"""
    data = Path(path).read_bytes()
    if data[:8] == b'\x89PNG\r\n\x1a\n':
        return struct.unpack('>II', data[16:24])
    if data[:2] == b'\xff\xd8':
        offset = 2
        while offset + 9 < len(data):
            if data[offset] != 0xFF:
                offset += 1
                continue
            marker = data[offset + 1]
            if marker in (0xD8, 0xD9, 0x01) or 0xD0 <= marker <= 0xD7:
                offset += 2
                continue
            length = struct.unpack('>H', data[offset + 2:offset + 4])[0]
            if marker in (0xC0, 0xC1, 0xC2, 0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF):
                height, width = struct.unpack('>HH', data[offset + 5:offset + 9])
                return width, height
            offset += 2 + length
    return None


def report(args):
    out = Path(args.out)
    capture_data = json.loads((out / 'capture.json').read_text(encoding='utf-8'))
    render_data = json.loads((out / 'render.json').read_text(encoding='utf-8'))
    compare_data = json.loads((out / 'compare.json').read_text(encoding='utf-8'))
    style = compare_data.get('against', 'reader')
    info = render_data['styles'][style]['info']
    prefs = capture_data.get('preferences', {})
    book = capture_data.get('book', {})
    chapter = render_data.get('chapter', {})
    paper = capture_data.get('device', {}).get('paperCssSize')
    viewport = render_data.get('viewport')
    lines = ['# EPUB 真机适配报告', '']
    lines += [
        '- 书：《%s》（`%s`）' % (book.get('title', ''), book.get('id', '')),
        '- 章节：#%s `%s`，CFI `%s`（pageIndex=%s）' % (
            render_data.get('spineIndex'), chapter.get('href', ''), book.get('cfi', ''), book.get('pageIndex')),
        '- 视口：%s×%s CSS，内容区物理像素 %s' % (
            viewport[0] if viewport else '?', viewport[1] if viewport else '?', capture_data.get('contentRect')),
        '- 阅读偏好：font-size=%s，line-height=%s，paragraph-spacing=%s，页边距 %s/%s/%s/%s' % (
            prefs.get('font-size'), prefs.get('line-height'), prefs.get('paragraph-spacing'),
            prefs.get('left'), prefs.get('top'), prefs.get('right'), prefs.get('bottom')),
        '- 采用基准：`%s`（reader-scale=%s）' % (style, render_data.get('readerScale', 1)),
        '',
        '## 差异概览',
        '',
        '| 基准 | 差异像素 | 占比 | 平均通道差 |',
        '| --- | ---: | ---: | ---: |',
    ]
    summaries = compare_data.get('byStyle', {style: compare_data})
    for name, item in summaries.items():
        lines.append('| %s | %s | %.2f%% | %s |' % (
            name, item.get('mismatchPixels', '-'), item.get('mismatchRatio', 0) * 100, item.get('meanChannelAbsDiff', '-')))
    lines += ['', '完整三栏预览：[compare-preview.png](compare-preview.png)；差异图：[diff.png](diff.png)；真机裁片：[device-content.png](device-content.png)', '']
    hotspots = compare_data.get('hotspots', [])
    for index, hotspot in enumerate(hotspots[:3], 1):
        cell = hotspot['cell']
        lines.append('### 热点 %d：x=%d..%d y=%d..%d（%d 像素）' % (index, cell[0], cell[2], cell[1], cell[3], hotspot['mismatchPixels']))
        if hotspot.get('crop'):
            lines += ['', '![热点 %d](%s)' % (index, hotspot['crop']), '']
    lines += ['', '## 自动诊断线索', '']
    findings = []
    bg = info.get('bodyBackground', {})
    if bg.get('image') and bg.get('image') != 'none':
        detail = ''
        match = re.search(r'url\(["\']?([^"\')]+)', bg['image'])
        if match:
            parsed = urllib.parse.urlparse(match.group(1))
            if parsed.scheme == 'file':
                image_path = Path(urllib.parse.unquote(parsed.path))
                dimensions = image_dimensions(image_path) if image_path.is_file() else None
                if dimensions and paper and viewport:
                    iw, ih = dimensions
                    paper_scale = max(paper[0] / iw, paper[1] / ih)
                    view_scale = max(viewport[0] / iw, viewport[1] / ih)
                    detail = '；图片 %d×%d，整纸 cover 缩放 %.4f，内容视口 cover 缩放 %.4f' % (iw, ih, paper_scale, view_scale)
        if paper and viewport and (abs(paper[0] - viewport[0]) > 0.01 or abs(paper[1] - viewport[1]) > 0.01):
            findings.append('**整页背景口径**：body 背景图 `%s` 使用 %s；真机按整纸 %s×%s 绘制，浏览器按内容视口 %s×%s 绘制%s。该差异可能来自整纸背景策略而非缺陷；仅在面板/文字也异常时继续排查。' % (
                bg.get('image', '')[:100], bg.get('size'), paper[0], paper[1], viewport[0], viewport[1], detail))
    for item in info.get('inlineOverlaps', [])[:5]:
        findings.append('**行内层叠**：`%s` 的行内背景/底边与上一行文字重叠 %.1f×%.1f px（Chrome 按原书 CSS 让后一行背景盖住上一行文字底部）。若真机该行文字反而浮在背景上，核对引擎行内背景是否错误排在全部文字之前（应为上一行文字 → 行内背景 → 本行文字）。' % (
            item.get('text', ''), item.get('overlap', [0, 0])[0], item.get('overlap', [0, 0])[1]))
    for item in info.get('fixedBoxes', [])[:5]:
        findings.append('**固定 px 版面框**：`%s` 宽 %s、高 %s；阅读字号下引擎会按比例缩放块高以匹配已缩放边距。若真机框高/负边距比例异常，核对 CssCascade 固定框高度缩放。' % (
            item.get('selector'), item.get('width'), item.get('height')))
    if info.get('failedImages'):
        findings.append('**缺失图片**：' + '、'.join(str(item) for item in info['failedImages'][:10]))
    engine_path = out / 'engine.json'
    engine_summary = ''
    if engine_path.is_file():
        engine = json.loads(engine_path.read_text(encoding='utf-8'))
        pages = engine.get('pages', [])
        engine_summary = '引擎探针：%d 页；首行框 %d、背景 %d、边框 %d。详见 [engine.json](engine.json)' % (
            len(pages), len(pages[0].get('lines', [])) if pages else 0,
            len(pages[0].get('backgrounds', [])) if pages else 0, len(pages[0].get('borders', [])) if pages else 0)
        anomalies = []
        checked = 0
        for page in pages:
            steps = page.get('paintSteps', [])
            for index, step in enumerate(steps):
                inline_order = step.get('inlineOrder')
                if step.get('type') not in ('background', 'border') or inline_order is None:
                    continue
                checked += 1
                own_text = next((i for i, other in enumerate(steps) if other.get('type') == 'text' and other.get('paintOrder') == inline_order), None)
                earlier_texts = [i for i, other in enumerate(steps) if other.get('type') == 'text' and other.get('paintOrder', 10 ** 9) < inline_order]
                if own_text is None or any(i > index for i in earlier_texts) or index > own_text:
                    anomalies.append('paintGroup=%s inlineOrder=%s order=%s' % (step.get('paintGroupId'), inline_order, step.get('paintOrder')))
        if checked:
            engine_summary += ' 行内背景/底边顺序检查 %d 项：%s' % (
                checked, '异常 ' + '；'.join(anomalies[:5]) if anomalies else '符合“上一行文字 → 行内背景 → 本行文字”')
        visible = [line for line in info.get('visibleLines', []) if -4 <= line.get('top', -999) < viewport[1] - 24]
        page_index = capture_data.get('book', {}).get('pageIndex') or 0
        if visible and 0 <= page_index < len(pages):
            engine_lines = pages[page_index].get('lines', [])
            normalize = lambda text: re.sub(r'\s+', '', (text or '').replace('\ufffc', ''))
            matched = sum(1 for left, right in zip(visible, engine_lines)
                          if normalize(left.get('text')) == normalize(right.get('text')))
            total = max(len(visible), len(engine_lines))
            if matched < total:
                findings.append('**浏览器/引擎行文本差异**：`reader` 可见行与引擎第 %d 页仅 %d/%d 行文本完全一致，为断行位置/字距不同；这类差异多来自字体回退和 Chrome 不支持 `text-justify:inter-ideograph` 的标点压缩，优先排查背景/边框/图片/绘制顺序等结构差异；需要时用 `--fonts-dir` 指向真机内置字体。' % (
                    page_index + 1, matched, total))
            else:
                engine_summary += '，浏览器可见行文本与引擎第 %d 页一致（%d 行）' % (page_index + 1, matched)
        lines += ['- ' + engine_summary, '']
        if anomalies:
            findings.append('**引擎行内绘制顺序异常**：' + '；'.join(anomalies[:5]))
    if not findings:
        findings.append('未发现可自动归因的结构线索；请结合热点裁剪、DOM 表与命中 CSS 人工判断。')
    lines += ['- ' + finding for finding in findings]
    lines += ['', '## 关键 DOM 元素', '', '| 元素 | rect [x,y,w,h] | font-size / line-height | background / border | 文本 |', '| --- | --- | --- | --- | --- |']
    for element in info.get('elements', [])[:16]:
        rect = element.get('rect') or [0, 0, 0, 0]
        border = element.get('border', {})
        border_text = '/'.join(str(border.get(side, '')) for side in ('top', 'right', 'bottom', 'left'))
        lines.append('| `%s%s` | %s | %s / %s | %s · %s | %s |' % (
            element.get('tag'), ('.' + element['class'].replace(' ', '.')) if element.get('class') else '',
            ','.join('%.1f' % value for value in rect), element.get('fontSize'), element.get('lineHeight'),
            element.get('backgroundColor'), border_text, (element.get('text') or '').replace('|', '\\|')[:36]))
    matched_css = info.get('matchedCss', [])
    if matched_css:
        (out / 'relevant-css.txt').write_text('\n\n'.join(matched_css) + '\n', encoding='utf-8')
        lines += ['', '## 原书匹配 CSS', '', '匹配当前页面的作者规则已写入 [relevant-css.txt](relevant-css.txt)（%d 条）；样式表：%s' % (
            len(matched_css), '、'.join(Path(item).name for item in info.get('cssFiles', [])))]
    lines += ['', '## 下一步', '',
              '1. 先看 `compare-preview.png` 与热点裁剪，确认差异属于背景/边框/文字/字体抗锯齿哪一类。',
              '2. 对照 `relevant-css.txt`、DOM 表与（可选）`engine.json` 矩形定位到引擎代码；不要修改原书 CSS。',
              '3. 修复后重跑本命令；保留 `report.md`、`compare.json` 与热点图作为验收证据。', '']
    (out / 'report.md').write_text('\n'.join(lines), encoding='utf-8')
    print('报告：%s（线索 %d 条，热点裁剪 %d 张）' % (
        out / 'report.md', len(findings), sum(1 for item in hotspots[:4] if item.get('crop'))))
    for finding in findings[:4]:
        print('  · ' + re.sub(r'\*\*|`', '', finding)[:180])
    return {'findings': findings, 'engineSummary': engine_summary}


def run(args):
    capture(args)
    render(args)
    compare(args)
    if getattr(args, 'engine', False):
        probe(args)
    return report(args)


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
    for name, function in [('capture', capture), ('render', render), ('compare', compare), ('probe', probe),
                           ('report', report), ('run', run)]:
        item = sub.add_parser(name, help={'capture': '真机截图并拉取当前书与阅读位置',
                                          'render': '用浏览器渲染当前章节（original / reader）',
                                          'compare': '对比真机内容区与浏览器截图并自动选基准',
                                          'probe': '用桌面引擎输出当前章分页几何与绘制顺序（engine.json）',
                                          'report': '生成自动归因 report.md、热点裁剪与 DOM/CSS 线索',
                                          'run': 'capture + render + compare + report（--engine 时加探针）'}[name])
        item.set_defaults(function=function)
        item.add_argument('--out', required=True)
        if name in ('capture', 'run'):
            add_capture_options(item)
        if name == 'run':
            item.add_argument('--engine', action='store_true', help='同时运行桌面引擎探针输出 engine.json（需 Gradle）')
        if name in ('render', 'probe', 'run'):
            item.add_argument('--fonts-dir', help='离线字体目录（浏览器别名指向 MoyuSerif；探针/构建同用；也读 EPUB_READER_FONTS_DIR）')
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
