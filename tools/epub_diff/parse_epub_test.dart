import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:path/path.dart' as p;
import 'package:reader_core/epub/epub_document.dart';
import 'package:reader_core/parser/document_parser.dart';
import 'package:reader_core/src/api/models.dart';

void main() {
  test('使用正式解析入口逐章导出正文和定位', () async {
    final dir = Platform.environment['EPUB_DIFF_DIR']!;
    final files = File('$dir/inputs').readAsLinesSync();
    for (final (index, path) in files.indexed) {
      final out = File('$dir/d$index').openWrite();
      void emit(String key, String value) =>
          out.writeln('$key\t${base64Encode(utf8.encode(value))}');
      final result = await openEpubFile(File(path));
      final book = result.document;
      try {
        if (book == null) {
          emit('error', '${result.report.errorCode}');
          continue;
        }
        emit('cover', book.coverResourcePath ?? '');
        emit('source', book.tocSource);
        final base = p.posix.dirname(book.opfPath);
        final fonts = book.package.manifest.where(
          (item) =>
              item.mediaType.contains('font') ||
              RegExp(
                r'\.(ttf|otf|woff2?)$',
                caseSensitive: false,
              ).hasMatch(item.href),
        );
        for (final (n, font) in fonts.indexed) {
          emit(
            'font.$n',
            book.resources.resolve(font.href, baseDir: base) ?? '',
          );
        }
        void toc(List<TocEntry> items, String prefix) {
          for (final (i, entry) in items.indexed) {
            emit(
              '$prefix.$i',
              '${entry.title}|${entry.spineIndex}|${entry.fragment ?? ''}',
            );
            toc(entry.children, '$prefix.$i');
          }
        }

        toc(book.toc, 'toc');
        for (final item in book.spine) {
          final i = item.index;
          try {
            final chapter = book.parseDocument(i);
            final actual =
                book.resources.resolve(item.href, baseDir: base) ??
                p.posix.normalize(p.posix.join(base, item.href));
            emit('path.$i', actual);
            var css = 0;
            for (final link in chapter.headElement?.childElements ?? const []) {
              if (link.tag != 'link' || link.attributes['rel'] != 'stylesheet')
                continue;
              final href = link.attributes['href'];
              if (href != null)
                emit(
                  'css.$i.${css++}',
                  book.resources.resolve(
                        href,
                        baseDir: p.posix.dirname(actual),
                      ) ??
                      '',
                );
            }
            var element = 0;
            var image = 0;
            void visit(ParsedElement node) {
              emit('node.$i.${element++}', '${node.tag}|${node.cfi}');
              if (node.tag == 'img' || node.tag == 'image') {
                final href =
                    node.attributes['src'] ??
                    node.attributes['xlink:href'] ??
                    node.attributes['href'];
                if (href != null)
                  emit(
                    'image.$i.${image++}',
                    book.resources.resolve(
                          href,
                          baseDir: p.posix.dirname(actual),
                        ) ??
                        '',
                  );
              }
              node.children.whereType<ParsedElement>().forEach(visit);
            }

            visit(chapter.root);
            for (final (n, node) in chapter.textNodes.indexed) {
              emit('cfi.$i.$n', node.cfi.withCharOffset(0).serialize());
              emit('text.$i.$n', node.text);
            }
            await out.flush();
          } catch (e) {
            emit('error.$i', '$e');
          }
        }
      } finally {
        book?.archive.close();
        await out.close();
      }
    }
  }, timeout: Timeout.none);
}
