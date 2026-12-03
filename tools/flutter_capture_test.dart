import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';
import 'dart:ui' as ui;

import 'package:crypto/crypto.dart';
import 'package:flutter/painting.dart';
import 'package:flutter/services.dart' show FontLoader;
import 'package:flutter_test/flutter_test.dart';
import 'package:reader_core/css/computed_style.dart';
import 'package:reader_core/css/font_face.dart';
import 'package:reader_core/css/reader_overrides.dart';
import 'package:reader_core/epub/epub_chapter_source.dart';
import 'package:reader_core/epub/epub_format_opener.dart';
import 'package:reader_core/layout/paginator.dart';
import 'package:reader_core/paint/image_cache.dart';
import 'package:reader_core/paint/page_renderer.dart';
import 'package:reader_core/position/location_anchor.dart';
import 'package:reader_core/source/format_opener.dart';
import 'package:reader_core/src/api/models.dart' show TocEntry;
import 'package:reader_core/text/font_coverage.dart';
import 'package:reader_core/text/font_metrics.dart';
import 'package:reader_core/text/font_punctuation_metrics.dart';

import 'flutter_layout.dart';

const _margin = 16.0;
const _dpr = 3.0;
const _lineHeight = 1.6;
const _insets = EdgeInsets.all(_margin);

void main() {
  final binding = TestWidgetsFlutterBinding.ensureInitialized();
  test('从正式 EPUB 入口采集布局和页面', () async {
    final file = File(Platform.environment['COMPOSE_EPUB_REQUEST']!);
    final request =
        jsonDecode(await file.readAsString()) as Map<String, dynamic>;
    final capture = _Capture(request);
    binding.platformDispatcher.localeTestValue = const ui.Locale('zh', 'CN');
    binding.platformDispatcher.textScaleFactorTestValue = 1;
    final view = binding.platformDispatcher.implicitView!;
    view.devicePixelRatio = _dpr;
    view.physicalSize = capture.pageSize * _dpr;
    await capture.run();
  }, timeout: const Timeout(Duration(minutes: 10)));
}

class _Capture {
  _Capture(this.request);

  final Map<String, dynamic> request;
  late final File epub = File(request['epubPath'] as String);
  late final Directory output = Directory(request['outputPath'] as String);
  late final double width = (request['contentWidth'] as num).toDouble();
  late final double height = (request['contentHeight'] as num).toDouble();
  late final double fontSize = (request['fontSize'] as num).toDouble();
  late final Size pageSize = Size(
    width + _insets.horizontal,
    height + _insets.vertical,
  );
  late final EpubChapterSource source;

  Future<void> run() async {
    final fonts = await _loadFonts(request['fontsPath'] as String);
    final digest = (await sha256.bind(epub.openRead()).first).toString();
    source =
        await EpubFormatOpener(
          networkImageCacheDirectoryProvider: () async =>
              Directory('${output.parent.path}/network-cache'),
        ).openFile(
          epub,
          options: ReaderOpenOptions(
            contentWidth: width,
            contentHeight: height,
            contentVersion: digest,
          ),
        );
    final layout = await _collect(digest, fonts).whenComplete(() async {
      source.close();
      await source.preparationsStopped;
    });
    final json = const JsonEncoder.withIndent('  ').convert(layout);
    await File('${output.path}/layout.json').writeAsString('$json\n');
  }

  Future<Json> _collect(String digest, List<Json> fonts) async {
    await source.applyOverrides(
      ReaderOverrides(fontSize: fontSize, lineHeight: _lineHeight),
    );
    await source.applyContentSize(
      width: width,
      height: height,
      topInset: _insets.top,
      sideInsets: (left: _insets.left, right: _insets.right),
    );
    final selection = (request['chapters'] as List).cast<int>();
    final indexes = selection.isEmpty
        ? List.generate(source.chapterCount, (index) => index)
        : selection;
    final chapters = [for (final index in indexes) await _chapter(index)];
    return {
      'schemaVersion': 1,
      'sourceCoordinates': 'chapter-anchor-utf16',
      'engine': {
        ...request['engine'] as Map<String, dynamic>,
        'runner': 'flutter_tester',
        'os': Platform.operatingSystem,
        'osVersion': Platform.operatingSystemVersion,
        'dartRuntime': Platform.version,
        'anchorSemanticVersion': currentAnchorSemanticVersion,
        'fontRequests': capturedFontRequests(chapters),
      },
      'input': {'name': request['epubName'], 'sha256': digest},
      'config': _config(fonts),
      'book': {
        'opfPath': source.document.opfPath,
        'language': source.document.meta.language,
        'tocSource': source.document.tocSource,
        'toc': source.toc.map(_tocEntry).toList(),
        'spineCount': source.chapterCount,
        'warnings': source.document.report.warnings,
      },
      'chapters': chapters,
    };
  }

  Json _config(List<Json> fonts) => {
    'pageWidth': pageSize.width,
    'pageHeight': pageSize.height,
    'contentWidth': source.contentWidth,
    'contentHeight': source.contentHeight,
    'insets': [_insets.left, _insets.top, _insets.right, _insets.bottom],
    'dpr': _dpr,
    'textScale': 1,
    'locale': 'zh-CN',
    'orientation': pageSize.width > pageSize.height ? 'landscape' : 'portrait',
    'trimTextEdges': source.trimTextEdges,
    'baseFontSize': source.baseStyle.fontSize,
    'baseFontFamilies': source.baseStyle.fontFamilies,
    'baseLineHeight': source.baseStyle.lineHeightFactor,
    'overrides': {
      'fontSize': source.overrides.fontSize,
      'lineHeight': source.overrides.lineHeight,
      // 正式入口的 proseSpacingDefaults 为未指定对齐的正文启用此行为。
      'justifyUnspecifiedProse': true,
    },
    'fonts': fonts,
    'defaultFallback': FontFamilyAliases.defaultChain,
    'sansFallback': FontFamilyAliases.sansChain,
    'paperArgb': 0xffffffff,
  };

  Future<Json> _chapter(int index) async {
    RangeError.checkValidIndex(index, source.document.spine, 'spine');
    final pages = await source.loadChapter(index);
    final anchor = await source.loadAnchorChapter(index);
    final item = source.document.spine[index];
    final opfPath = source.document.opfPath;
    final baseDir = opfPath.substring(0, opfPath.lastIndexOf('/') + 1);
    final path = source.document.resources.resolve(item.href, baseDir: baseDir);
    return {
      'index': index,
      'path': path ?? '$baseDir${item.href}',
      'href': item.href,
      'linear': item.linear,
      'missing': source.isChapterMissing(index),
      'sourceText': anchor.text,
      'utf16Length': anchor.text.length,
      'pageCount': pages.length,
      'warnings': [
        if (source.layoutWarningFor(index) case final warning?) warning,
      ],
      'pages': [for (final page in pages) await _page(page, anchor)],
    };
  }

  Future<Json> _page(PageContent page, AnchorChapter anchor) async {
    final filename =
        's${page.spineIndex.toString().padLeft(3, '0')}-p${page.pageIndex.toString().padLeft(3, '0')}.png';
    final images = DecodedImageCache(
      loadBytes: source.readImageBytes,
      maxEntries: 32,
      maxBytes: 32 << 20,
    );
    final warnings = <String>{};
    final urls = <String>{};
    final probe = _picture(
      page,
      PagePainter(
        imageLookup: (url) {
          urls.add(url);
          return null;
        },
        listMarkerImageOf: (block) => block.style?.listStyleImage,
      ),
    );
    probe.dispose();
    try {
      images.protectedUrls = urls;
      await images.prefetch(urls, displayWidth: width, devicePixelRatio: _dpr);
      await _savePng(
        page,
        filename,
        PagePainter(
          imageLookup: (url) {
            final image = images.lookup(url);
            if (image == null)
              warnings.add('W_CAPTURE_IMAGE_UNAVAILABLE: ${resourceRef(url)}');
            return image;
          },
          listMarkerImageOf: (block) => block.style?.listStyleImage,
          onBackgroundTileLimit: (diagnostic) =>
              warnings.add(diagnostic.message),
        ),
      );
      return {
        ...PageLayoutCapture(source, anchor).page(page),
        'images': [
          for (final url in urls)
            {'ref': resourceRef(url), 'decoded': images.lookup(url) != null},
        ],
        'warnings': warnings.toList(),
        'png': filename,
      };
    } finally {
      images.clear();
    }
  }

  ui.Picture _picture(PageContent page, PagePainter painter) {
    final recorder = ui.PictureRecorder();
    final canvas = Canvas(recorder)..scale(_dpr);
    painter.paint(canvas, page, pageSize: pageSize, pageInsets: _insets);
    return recorder.endRecording();
  }

  Future<void> _savePng(
    PageContent page,
    String filename,
    PagePainter painter,
  ) async {
    final picture = _picture(page, painter);
    try {
      final image = await picture.toImage(
        (pageSize.width * _dpr).round(),
        (pageSize.height * _dpr).round(),
      );
      try {
        final bytes = await image.toByteData(format: ui.ImageByteFormat.png);
        if (bytes == null) throw StateError('页面 PNG 编码失败：$filename');
        await File('${output.path}/$filename').writeAsBytes(
          bytes.buffer.asUint8List(bytes.offsetInBytes, bytes.lengthInBytes),
        );
      } finally {
        image.dispose();
      }
    } finally {
      picture.dispose();
    }
  }
}

Json _tocEntry(TocEntry entry) => {
  'title': entry.title,
  'spine': entry.spineIndex,
  'fragment': entry.fragment,
  'missing': entry.missing,
  'children': entry.children.map(_tocEntry).toList(),
};

Future<List<Json>> _loadFonts(String directory) async {
  final records = <Json>[];
  for (final (family, stem) in [
    (FontFamilyAliases.song, 'SourceHanSerifSC'),
    (FontFamilyAliases.hei, 'SourceHanSansSC'),
  ]) {
    final loader = FontLoader(family);
    final coverages = <FontCoverage>[];
    for (final (weight, face) in [(400, 'Regular'), (700, 'Bold')]) {
      final filename = '$stem-$face.otf';
      final bytes = await File('$directory/$filename').readAsBytes();
      loader.addFont(Future.value(ByteData.sublistView(bytes)));
      if (FontCoverage.parse(bytes) case final coverage?)
        coverages.add(coverage);
      final metrics = weight == 400 ? FontMetrics.parse(bytes) : null;
      if (metrics != null) {
        FontMetricsRegistry.register(family, metrics);
      }
      FontPunctuationRegistry.register(
        family,
        bytes,
        weight: weight,
        italic: false,
      );
      records.add({
        'family': family,
        'weight': weight,
        'file': filename,
        'sha256': sha256.convert(bytes).toString(),
      });
    }
    await loader.load();
    if (coverages.isNotEmpty)
      FontCoverageRegistry.register(family, FontCoverage.union(coverages));
  }
  return records;
}
