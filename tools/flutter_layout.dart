import 'dart:convert';
import 'dart:math' as math;
import 'dart:ui';

import 'package:crypto/crypto.dart';
import 'package:reader_core/css/computed_style.dart';
import 'package:reader_core/epub/epub_chapter_source.dart';
import 'package:reader_core/layout/image_gallery.dart';
import 'package:reader_core/layout/line_breaker.dart';
import 'package:reader_core/layout/paginator.dart';
import 'package:reader_core/layout/table_layout.dart';
import 'package:reader_core/parser/document_parser.dart';
import 'package:reader_core/paint/hit_test.dart';
import 'package:reader_core/position/cfi.dart';
import 'package:reader_core/position/location_anchor.dart';

typedef Json = Map<String, Object?>;
typedef _PointRange = ({String start, String end});

// 只汇总已排版行和区间真正交给文字引擎的请求，不推测平台最终选中的字形字体。
List<Json> capturedFontRequests(List<Json> chapters) {
  final requests = <String, Json>{};
  void visit(Object? value) {
    if (value is Map) {
      if (value.containsKey('fontFallback')) {
        final request = <String, Object?>{
          'declared': value['fontFamilies'],
          'primary': value['fontFamily'],
          'fallback': [...(value['fontFallback'] as List), 'platform'],
        };
        requests[jsonEncode(request)] = request;
      } else {
        value.values.forEach(visit);
      }
    } else if (value is List) {
      value.forEach(visit);
    }
  }
  visit(chapters);
  return requests.values.toList();
}

String resourceRef(String url) => url.startsWith('data:')
    ? 'data:sha256:${sha256.convert(utf8.encode(url))}'
    : url;

List<double> _rect(Rect rect) => [rect.left, rect.top, rect.width, rect.height];
List<double> _edges(CssEdges edges) => [
  edges.left,
  edges.top,
  edges.right,
  edges.bottom,
];

Json? _style(ComputedStyle? css) {
  if (css == null) return null;
  final font = TextLayoutEngine.textStyleFor(css);
  return {
    'fontFamilies': css.fontFamilies,
    'fontSize': css.fontSize,
    'usedFontSize': font.fontSize,
    'fontWeight': css.fontWeight,
    'fontStyle': css.fontFaceStyle,
    'fontFamily': font.fontFamily,
    'fontFallback': font.fontFamilyFallback ?? const <String>[],
    'lineHeight': css.lineHeightFactor == null ? null : css.lineHeight,
    'direction': css.direction.name,
    'writingMode': css.writingMode.name,
    'textAlign': css.textAlign.name,
    'textJustify': css.textJustify.name,
    'textIndent': css.textIndent,
    'whiteSpace': css.whiteSpace.name,
    'letterSpacing': css.letterSpacing,
    'wordSpacing': css.wordSpacing,
    'margin': _edges(css.margin),
    'padding': _edges(css.padding),
    'colorArgb': css.color.toARGB32(),
    'backgroundArgb': css.backgroundColor.toARGB32(),
    'textDecoration': css.textDecoration.name,
  };
}

class PageLayoutCapture {
  PageLayoutCapture(this.source, this.anchor);

  final EpubChapterSource source;
  final AnchorChapter anchor;
  final _lines = <Json>[];
  final _objects = <Json>[];
  final _positions = <_PointRange>[];
  late final _document = source.document.parseDocument(anchor.spineIndex);

  Json page(PageContent page) {
    final bySlice = <int, List<PageLineBox>>{};
    for (final box in TextHitTester.lineBoxes(page)) {
      (bySlice[box.sliceIndex] ??= []).add(box);
    }
    final galleries = {
      for (final item in galleryRegionsOf(page)) item.gallery: item.rect,
    };
    var y = page.topPadding;
    for (var i = 0; i < page.slices.length; i++) {
      final slice = page.slices[i];
      _slice(slice, bySlice[i] ?? const [], slice.absoluteTop ?? y, galleries);
      if (!slice.overlay) y += slice.height;
    }
    return {
      'index': page.pageIndex,
      'startCfi': _positions.firstOrNull?.start,
      'endCfi': _positions.lastOrNull?.end,
      'lines': _lines,
      'objects': _objects,
    };
  }

  void _slice(
    PageBlockSlice slice,
    List<PageLineBox> boxes,
    double y,
    Map<PageGallery, Rect> galleries,
  ) {
    final block = slice.block;
    final css = block.style;
    if (css != null && css.visibility != CssVisibility.visible) return;
    final x = slice.leftInset + (css?.margin.left ?? 0);
    final origin = Offset(x, y + slice.leadingExtent);
    if (block.gallery case final gallery?) {
      final area = galleries[gallery];
      final frame = gallery.frames.firstOrNull;
      if (area != null && frame != null) {
        final rect = galleryImageRectOf(
          gallery,
          0,
          contentOrigin: area.topLeft,
          containingWidth: source.contentWidth,
        );
        _image(frame.imageUrl, _imageCfi(frame.cfi), rect ?? area);
      }
      return;
    }
    if (block.table case final table?) {
      for (final cell in table.cells) {
        _cell(cell, origin);
      }
      return;
    }
    final imageCfi = block.layout.text.isEmpty && css?.backgroundImage != null
        ? _imageCfi(block.startCfi)
        : null;
    if (block.isReplaced || imageCfi != null) {
      _image(
        css?.backgroundImage,
        imageCfi,
        origin & Size(block.layout.width, block.layout.height),
      );
      return;
    }
    for (final box in boxes) {
      _line(block, box.lineIndex, box.rect, box.textTop ?? box.rect.top);
    }
  }

  void _cell(TableCellRender cell, Offset origin) {
    final rect = cell.rect.shift(origin);
    _objects.add({
      'kind': 'cell',
      'cfi': cell.startCfi,
      'rect': _rect(rect),
      'style': _style(cell.style),
    });
    final block = PageBlock(
      layout: cell.layout,
      style: cell.style,
      textCfis: cell.textCoordinates,
    );
    final textOrigin = cell.textOrigin + origin;
    for (var i = 0; i < cell.layout.lines.length; i++) {
      final line = cell.layout.lines[i];
      final y = textOrigin.dy + line.top;
      final lineRect = Rect.fromLTWH(
        textOrigin.dx + (line.columnX ?? line.offsetX),
        y,
        line.advanceWidth,
        line.height,
      );
      _line(block, i, lineRect, y);
    }
  }

  void _line(PageBlock block, int index, Rect rect, double textTop) {
    final layout = block.layout;
    final line = layout.lines[index];
    if (line.start == line.end && !line.isHardBreak && line.inlineBoxes.isEmpty)
      return;
    final content = _LineSource(anchor, block, line)..read();
    for (final range in content.positions) {
      _positions.add(range);
    }
    final runs = [
      for (final run in layout.runs)
        if (run.end > line.start && run.start < line.end)
          {
            'displayRange': [
              math.max(run.start, line.start) - line.start,
              math.min(run.end, line.end) - line.start,
            ],
            'style': _style(run.style),
            'baselineShift': run.baselineShift,
          },
    ];
    _lines.add({
      'sourceRanges': content.ranges,
      'displayText': content.text,
      'startCfi': content.positions.firstOrNull?.start,
      'endCfi': content.positions.lastOrNull?.end,
      'hardBreak': line.isHardBreak,
      'rect': _rect(rect),
      'baseline': line.vertical ? null : textTop + line.baseline - line.top,
      'writingMode': layout.writingMode.name,
      'rtl': layout.isRtl,
      'generated': content.generated,
      'style': _style(block.style),
      'runs': runs,
    });
    _lineObjects(block, line, rect, textTop);
  }

  void _lineObjects(PageBlock block, LineBox line, Rect rect, double textTop) {
    for (final placement in line.inlineBoxes) {
      final payload = placement.spec.payload;
      if (payload is! PageBlock) continue;
      final bounds = line.vertical
          ? Rect.fromLTWH(
              rect.center.dx - placement.descent,
              textTop + placement.left,
              placement.ascent + placement.descent,
              placement.height,
            )
          : Rect.fromLTWH(
              rect.left + placement.left,
              textTop +
                  line.baseline -
                  line.top -
                  placement.ascent +
                  placement.spec.marginTop,
              placement.width,
              placement.height,
            );
      final ref = payload.style?.backgroundImage;
      if (ref != null && placement.spec.replacesPlaceholder) {
        final cfi =
            _imageCfi(payload.startCfi) ??
            _imageCfi(block.cfiAt(placement.offset));
        _image(ref, cfi, bounds, placeOnPage: false);
      } else {
        _objects.add({
          'kind': 'inlineBox',
          'cfi': payload.startCfi,
          'rect': _rect(bounds),
          'style': _style(payload.style),
        });
      }
    }
    for (final ruby in block.rubies ?? const <RubyAnnotation>[]) {
      if (ruby.start >= line.end || ruby.end <= line.start) continue;
      _objects.add({
        'kind': 'ruby',
        'cfi': block.cfiAt(ruby.start),
        'baseLineRect': _rect(rect),
        'text': ruby.text,
        'position': (ruby.style ?? block.style)?.rubyPosition.name,
        'style': _style(ruby.style),
      });
    }
  }

  String? _imageCfi(String? cfi) {
    final point = cfi == null ? null : EpubCfi.parse(cfi);
    if (point == null || point.charOffset != null || point.isRange) return null;
    if (source.isChapterMissing(anchor.spineIndex)) return null;
    final node = _document.nodeAtCfi(point);
    if (node is ParsedElement &&
        const {'img', 'image', 'object', 'svg'}.contains(node.tag)) {
      return node.cfi.serialize();
    }
    return null;
  }

  void _image(String? url, String? cfi, Rect rect, {bool placeOnPage = true}) {
    if (url == null) return;
    if (placeOnPage && cfi != null) _positions.add((start: cfi, end: cfi));
    _objects.add({
      'kind': 'image',
      'cfi': cfi,
      'anchorOffset': cfi == null ? null : anchor.elementOffsets[cfi],
      'ref': resourceRef(url),
      'rect': _rect(rect),
    });
  }
}

class _LineSource {
  _LineSource(this.anchor, this.block, this.line);

  final AnchorChapter anchor;
  final PageBlock block;
  final LineBox line;
  final ranges = <List<int>>[];
  final positions = <_PointRange>[];
  final generated = <Json>[];
  late final String text = block.layout.text.substring(line.start, line.end);

  void read() {
    var cursor = line.start;
    for (final run in block.textCoordinates?.runs ?? const []) {
      final start = math.max(line.start, run.start);
      final end = math.min(line.end, run.end);
      if (end <= start) continue;
      _generatedText(cursor, start);
      _source(run.pointAt(start), run.pointAt(end, endPoint: true));
      cursor = end;
    }
    _generatedText(cursor, line.end);
    if (line.hyphenated) _fragment(text.length, cssAutoHyphen, 'hyphen');
    if (line.ellipsized) _fragment(text.length, '…', 'ellipsis');
    if (line.isLastLine || line.start == 0) {
      final marker = block.listMarker;
      if (line.start == 0 && marker != null) _fragment(0, marker, 'listMarker');
    }
  }

  void _source(EpubCfi first, EpubCfi last) {
    final start = first.serialize();
    final end = last.serialize();
    if (first.segments.last.steps.last.index.isEven) {
      if (anchor.elementOffsets.containsKey(start))
        positions.add((start: start, end: end));
      return;
    }
    final from = anchor.offsetFor(start);
    final to = anchor.offsetFor(end);
    if (from == null || to == null) return;
    positions.add((start: start, end: end));
    if (from >= to) return;
    if (ranges.isNotEmpty && ranges.last.last == from) {
      ranges.last[1] = to;
    } else {
      ranges.add([from, to]);
    }
  }

  void _generatedText(int start, int end) {
    if (end <= start) return;
    final gap = block.layout.text.substring(start, end);
    for (final match in RegExp(
      r'[^\n\r\uFFFC]+',
      unicode: true,
    ).allMatches(gap)) {
      _fragment(start - line.start + match.start, match.group(0)!, 'text');
    }
  }

  void _fragment(int offset, String value, String kind) {
    generated.add({'at': offset, 'text': value, 'kind': kind});
  }
}
