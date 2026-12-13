package dev.composeepub.demo.capture

import android.annotation.TargetApi
import android.content.Context
import android.graphics.Bitmap
import android.graphics.text.TextRunShaper
import android.os.Build
import android.os.LocaleList
import android.text.Spanned
import android.text.TextPaint
import android.text.style.CharacterStyle
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.ui.BookFonts
import dev.composeepub.demo.ui.androidReaderFontPlatform
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException
import okio.Path.Companion.toPath

/** 独立诊断真实段落消费者；不替代原探针，不改变进程语言或正式字体策略。 */
internal fun productionParagraphGenericProbe(context: Context, root: File): CaptureJson {
    if (Build.VERSION.SDK_INT < 31) return mapOf(
        "status" to "unsupported", "diagnosticOnly" to true, "minimumSdk" to 31,
        "reason" to "本段仅诊断 API 31 以上消费者；不推断低版本字体回退",
    )
    return try {
        ParagraphGenericProbe(context, root).record()
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        mapOf("status" to "error", "diagnosticOnly" to true,
            "errorType" to error.javaClass.name, "error" to error.message,
            "glyphVerdict" to "unsupported", "replacesProductionAcceptance" to false)
    }
}

private val paragraphProbeCandidates = listOf("é", "ñ", "ø", "æ", "ß", "Ω", "Ж", "€", "−", "∑")
private val paragraphProbeGenerics = listOf("serif", "sans-serif")
private val paragraphProbeDensity = Density(1f, 1f)
private const val PARAGRAPH_PROBE_WIDTH = 192
private const val PARAGRAPH_PROBE_BITMAP_WIDTH = 256
private const val PARAGRAPH_PROBE_BITMAP_HEIGHT = 128

private data class ParagraphProbeSample(val generic: String, val weight: Int, val italic: Boolean, val text: String) {
    fun record(): CaptureJson = mapOf("generic" to generic, "requestedWeight" to weight,
        "requestedStyle" to if (italic) "italic" else "normal", "text" to text,
        "role" to if (text == "甲") "primary" else "tail")
}

@TargetApi(31)
private class ParagraphGenericProbe(private val context: Context, private val root: File) {
    private val samples = listOf(400, 523, 700).flatMap { weight ->
        listOf(false, true).flatMap { italic -> paragraphProbeGenerics.flatMap { generic ->
            (paragraphProbeCandidates + "甲").map { ParagraphProbeSample(generic, weight, italic, it) }
        } }
    }
    private val faces = listOf(400 to "Regular", 700 to "Bold").map { (weight, name) ->
        CaptureFace("builtin_song", androidx.compose.ui.text.font.FontWeight(weight), File(root, "SourceHanSerifSC-$name.otf"))
    }
    private val fontDigests = mutableMapOf<File, String>()

    fun record(): CaptureJson {
        val before = cachedFiles()
        val platform = androidReaderFontPlatform(context, useBundledFonts = true)
        val resolver = platform.createResolver()
        val fonts = BookFonts(platform.buildChain) { platform.load(it, resolver) }
        val fixture = File.createTempFile("paragraph-generic-", ".epub", root)
        var fixtureDeleted = false
        val evidence = try {
            writeFixture(fixture)
            val book = EpubBook.open(fixture.absolutePath.toPath())
            try {
                consumerRecords(book, fonts, resolver) + mapOf("fixtureSha256" to fixture.sha256())
            } finally {
                book.close()
            }
        } finally {
            try {
                fonts.close()
            } finally {
                fixtureDeleted = fixture.delete()
            }
        }
        val remaining = cachedFiles() - before
        return evidence + mapOf(
            "status" to "recorded", "diagnosticOnly" to true, "schemaVersion" to 1,
            "replacesProductionAcceptance" to false, "deviceExecution" to "recorded",
            "via" to "EpubBook.loadChapter → prepareChapterStyles → BookFonts.chapterLease → paginateChapter → ParagraphLayout → TextMeasurer → ReaderLine.textLayout",
            "entryPointNote" to "94cb923 没有 loadStyledChapter；使用正式现有的章节与作者样式入口",
            "candidateText" to paragraphProbeCandidates, "primaryText" to "甲",
            "localeChangedByProbe" to false,
            "localeSnapshot" to mapOf("captureDefault" to LocaleList.getDefault().toLanguageTags(),
                "contextResources" to context.resources.configuration.locales.toLanguageTags(),
                "meaning" to "仅本次入口之后的只读快照；不倒填原 S33/S35 Paint locale"),
            "fontWeightAdjustment" to context.resources.configuration.fontWeightAdjustment,
            "sourceFaces" to faces.map { mapOf("family" to it.family, "weight" to it.weight.weight,
                "file" to it.file.name, "sha256" to it.file.sha256()) },
            "glyphVerdict" to "unsupported",
            "glyphVerdictReason" to "未截获 TLR 原生绘制的实际 glyph；可选重塑形与真实 TLR 像素为分开证据，均不宣称原 glyph 验收通过",
            "releaseCheck" to mapOf("status" to if (remaining.isEmpty() && fixtureDeleted) "passed" else "failed",
                "beforeCacheFileCount" to before.size, "remainingFiles" to remaining.map(File::getAbsolutePath),
                "fixtureDeleted" to fixtureDeleted),
        )
    }

    private fun consumerRecords(book: EpubBook, fonts: BookFonts, resolver: FontFamily.Resolver): CaptureJson {
        check(book.chapters.size == 1) { "诊断 EPUB 应只有一章" }
        val chapter = book.loadChapter(0)
        val styled = prepareChapterStyles(chapter, 16f, null,
            CssReaderStyle(lineHeightMultiplier = 1.6f, justifyUnspecifiedProse = false), book::readResource)
        check(styled.fontFaces.size == faces.size) { "作者字体声明未完整进入真实样式树" }
        val lease = fonts.chapterLease(styled, book::readFont)
        return try {
            val measurer = TextMeasurer(resolver, paragraphProbeDensity, LayoutDirection.Ltr, cacheSize = 0)
            fun lines(resolve: (List<String>) -> FontFamily?): List<ReaderLine> = paginateChapter(
                chapter, styled.root, PARAGRAPH_PROBE_WIDTH, 4096, measurer,
                fontFamilyFor = resolve, trimTextEdges = true,
            ).flatMap { it.lines }.also { result ->
                check(result.size == samples.size) { "段落结果不完整：${result.size}/${samples.size}" }
                result.zip(samples).forEach { (line, sample) ->
                    check(line.textLayout.layoutInput.text.text == sample.text && line.textLayout.lineCount == 1 &&
                        line.layoutStart == 0 && line.layoutEnd == sample.text.length) { "真实 TLR 不是单候选独立段落" }
                }
            }
            val production = lines(lease.resolve)
            val independent = lines { names ->
                when (names.lastOrNull()) {
                    "serif" -> FontFamily.Serif
                    "sans-serif" -> FontFamily.SansSerif
                    else -> null
                }
            }
            val output = File(root, "paragraph-generic-probe").apply { check(mkdirs()) { "诊断目录已存在或无法创建" } }
            val records = samples.indices.map { index ->
                samples[index].record() + mapOf("index" to index,
                    "sameParametersExceptFamily" to (comparableInput(production[index].textLayout.layoutInput) ==
                        comparableInput(independent[index].textLayout.layoutInput)),
                    "production" to lineRecord(production[index], File(output, "q-$index.png")),
                    "independentGeneric" to lineRecord(independent[index], File(output, "g-$index.png")))
            }
            mapOf("sampleCount" to records.size, "records" to records,
                "draw" to mapOf("api" to "CanvasDrawScope.drawText(真实 ReaderLine.textLayout)",
                    "width" to PARAGRAPH_PROBE_BITMAP_WIDTH, "height" to PARAGRAPH_PROBE_BITMAP_HEIGHT,
                    "origin" to listOf(32, 32), "density" to 1, "fontScale" to 1, "dpr" to 1,
                    "backgroundArgb" to 4294967295L,
                    "pixelIdentity" to "SHA-256：宽高各 uint32 大端，随后逐行逐像素 A/R/G/B 各一字节；含完整固定画布",
                    "comparison" to "逐候选比较同参数 TLR；独立 serif/sans 相同则 inconclusive；甲单列，不混入尾族整图"))
        } finally {
            lease.close()
        }
    }

    private fun lineRecord(line: ReaderLine, png: File): CaptureJson {
        val result = line.textLayout
        // 在 drawText 之前读取；反射失败不会中断本行的真实 TLR 绘制。
        val native = nativeObservation(result)
        return mapOf("input" to inputRecord(result.layoutInput),
            "comparableInput" to comparableInput(result.layoutInput), "nativeObservation" to native,
            "readerLine" to mapOf("firstOffset" to line.firstOffset, "endOffset" to line.endOffset,
                "firstCfi" to line.firstCfi, "endCfi" to line.endCfi, "rect" to rect(line.rect),
                "baseline" to line.baseline, "layoutOrigin" to listOf(line.layoutOrigin.x, line.layoutOrigin.y)),
            "geometry" to mapOf("width" to result.size.width, "height" to result.size.height,
                "lineCount" to result.lineCount, "didOverflowWidth" to result.didOverflowWidth,
                "didOverflowHeight" to result.didOverflowHeight,
                "lines" to (0 until result.lineCount).map { row -> mapOf(
                    "start" to result.getLineStart(row), "end" to result.getLineEnd(row),
                    "left" to result.getLineLeft(row), "right" to result.getLineRight(row),
                    "top" to result.getLineTop(row), "bottom" to result.getLineBottom(row),
                    "baseline" to result.getLineBaseline(row)) },
                "characterBounds" to result.layoutInput.text.text.indices.map { rect(result.getBoundingBox(it)) }),
            "pixels" to draw(result, png))
    }

    private fun draw(result: TextLayoutResult, png: File): CaptureJson {
        val width = PARAGRAPH_PROBE_BITMAP_WIDTH
        val height = PARAGRAPH_PROBE_BITMAP_HEIGHT
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            CanvasDrawScope().draw(paragraphProbeDensity, LayoutDirection.Ltr,
                Canvas(bitmap.asImageBitmap()), Size(width.toFloat(), height.toFloat())) {
                drawRect(Color.White)
                drawText(result, topLeft = Offset(32f, 32f))
            }
            png.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(intBytes(width))
            digest.update(intBytes(height))
            val row = IntArray(width)
            val bytes = ByteArray(width * 4)
            var inkPixels = 0
            var edgeInkPixels = 0
            repeat(height) { y ->
                bitmap.getPixels(row, 0, width, 0, y, width, 1)
                row.forEachIndexed { x, argb ->
                    val offset = x * 4
                    bytes[offset] = (argb ushr 24).toByte()
                    bytes[offset + 1] = (argb ushr 16).toByte()
                    bytes[offset + 2] = (argb ushr 8).toByte()
                    bytes[offset + 3] = argb.toByte()
                    if (argb != -1) {
                        inkPixels++
                        if (x == 0 || x == width - 1 || y == 0 || y == height - 1) edgeInkPixels++
                    }
                }
                digest.update(bytes)
            }
            return mapOf("png" to "paragraph-generic-probe/${png.name}", "pngSha256" to png.sha256(),
                "width" to width, "height" to height, "argbSha256" to hex(digest.digest()),
                "inkPixels" to inkPixels, "edgeInkPixels" to edgeInkPixels)
        } finally {
            bitmap.recycle()
        }
    }

    private fun nativeObservation(result: TextLayoutResult): CaptureJson = try {
        // 名称取自本地 Compose ui-text 1.9.4 classes.jar；只调用 getter，不猜私有字段。
        val infos = result.multiParagraph.javaClass.getMethod("getParagraphInfoList\$ui_text")
            .invoke(result.multiParagraph) as List<*>
        check(infos.size == 1) { "只支持一个 AndroidParagraph 的独立段落" }
        val info = checkNotNull(infos.single())
        val paragraph = info.javaClass.getMethod("getParagraph").invoke(info)
        check(paragraph.javaClass.name == "androidx.compose.ui.text.AndroidParagraph") { "不是已核实的 AndroidParagraph" }
        val original = paragraph.javaClass.getMethod("getTextPaint\$ui_text").invoke(paragraph) as TextPaint
        val paint = TextPaint().apply { set(original) }
        val text = paragraph.javaClass.getMethod("getCharSequence\$ui_text").invoke(paragraph) as CharSequence
        val spans = (text as? Spanned)?.let { it.getSpans(0, it.length, CharacterStyle::class.java).toList() }.orEmpty()
        mapOf("status" to "recorded", "paintProvenance" to "真实 AndroidParagraph getter；drawText 之前的只读副本",
            "baseTextPaint" to paintRecord(paint), "androidText" to text.toString(),
            "characterSpans" to spans.map { span -> val source = text as Spanned
                mapOf("class" to span.javaClass.name, "start" to source.getSpanStart(span),
                    "end" to source.getSpanEnd(span), "flags" to source.getSpanFlags(span)) },
            "reShape" to if (spans.isEmpty() && text.toString() == result.layoutInput.text.text) shape(text.toString(), paint)
                else mapOf("status" to "unsupported", "reason" to "存在原生 CharacterStyle 或文本变化；不以基础 Paint 冒充最终 run Paint"))
    } catch (error: Exception) {
        mapOf("status" to "unsupported", "errorType" to error.javaClass.name, "reason" to error.message)
    }

    private fun shape(text: String, paint: TextPaint): CaptureJson {
        val glyphs = TextRunShaper.shapeTextRun(text, 0, text.length, 0, text.length, 0f, 0f, false, paint)
        return mapOf("status" to "recorded", "evidenceKind" to "从真实基础 Paint 独立重塑形，未截获 TLR 原绘制 glyph",
            "isRtl" to false, "contextStart" to 0, "contextCount" to text.length, "offset" to listOf(0, 0),
            "glyphs" to (0 until glyphs.glyphCount()).map { index ->
                val font = glyphs.getFont(index)
                mapOf("id" to glyphs.getGlyphId(index), "x" to glyphs.getGlyphX(index), "y" to glyphs.getGlyphY(index),
                    "font" to mapOf("file" to font.file?.absolutePath,
                        "sha256" to font.file?.let { fontDigests.getOrPut(it) { it.sha256() } },
                        "sourceIdentifier" to font.sourceIdentifier, "ttcIndex" to font.ttcIndex,
                        "weight" to font.style.weight, "slant" to font.style.slant,
                        "axes" to font.axes.orEmpty().sortedBy { it.tag }.map { mapOf("tag" to it.tag, "value" to it.styleValue) },
                        "fontLocales" to font.localeList.toLanguageTags()))
            })
    }

    private fun writeFixture(file: File) {
        ZipOutputStream(file.outputStream()).use { zip ->
            fun entry(name: String, text: String) {
                val bytes = text.toByteArray(Charsets.UTF_8)
                zip.putNextEntry(ZipEntry(name).apply {
                    time = 0
                    if (name == "mimetype") {
                        method = ZipEntry.STORED
                        size = bytes.size.toLong()
                        compressedSize = size
                        crc = CRC32().apply { update(bytes) }.value
                    }
                })
                zip.write(bytes)
                zip.closeEntry()
            }
            entry("mimetype", "application/epub+zip")
            entry("META-INF/container.xml", """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""")
            entry("book.opf", """<?xml version="1.0"?><package version="3.0" unique-identifier="id" xmlns="http://www.idpf.org/2007/opf"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">paragraph-generic-diagnostic</dc:identifier><dc:title>真实段落字体诊断</dc:title><dc:language>zh-CN</dc:language></metadata><manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>${faces.mapIndexed { index, face -> "<item id=\"font$index\" href=\"${face.file.name}\" media-type=\"font/otf\"/>" }.joinToString("")}</manifest><spine><itemref idref="chapter"/></spine></package>""")
            val css = faces.joinToString("") { "@font-face{font-family:builtin_song;src:url('${it.file.name}');font-weight:${it.weight.weight};font-style:normal;}" }
            val paragraphs = samples.mapIndexed { index, sample ->
                "<p id=\"sample-$index\" style=\"font-family:builtin_song,${sample.generic};font-weight:${sample.weight};font-style:${if (sample.italic) "italic" else "normal"}\">${sample.text}</p>"
            }.joinToString("")
            entry("chapter.xhtml", """<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><title>真实段落字体诊断</title><style>$css html,body,p{margin:0;padding:0;}p{font-size:18px;line-height:1.6;text-align:left;text-indent:0;letter-spacing:0;color:#24211e;}</style></head><body>$paragraphs</body></html>""")
            faces.forEach { face ->
                zip.putNextEntry(ZipEntry(face.file.name).apply { time = 0 })
                face.file.inputStream().use { it.copyTo(zip) }
                zip.closeEntry()
            }
        }
    }

    private fun cachedFiles(): Set<File> = context.cacheDir.listFiles().orEmpty()
        .filter { it.name.startsWith("reader-font-") && it.extension == "sfnt" }.toSet()
}

private fun inputRecord(input: TextLayoutInput): CaptureJson = comparableInput(input) + mapOf(
    "style" to styleRecord(input.style.toSpanStyle()), "textStyle" to input.style.toString(),
    "spans" to input.text.spanStyles.map { mapOf("start" to it.start, "end" to it.end, "tag" to it.tag,
        "style" to styleRecord(it.item), "spanStyle" to it.item.toString()) },
    "fontFamilyResolverClass" to input.fontFamilyResolver.javaClass.name,
)

private fun comparableInput(input: TextLayoutInput): CaptureJson = mapOf(
    "text" to input.text.text, "textStyleExceptFamily" to input.style.copy(fontFamily = null).toString(),
    "spansExceptFamily" to input.text.spanStyles.map { mapOf("start" to it.start, "end" to it.end,
        "tag" to it.tag, "style" to it.item.copy(fontFamily = null).toString()) },
    "paragraphStyles" to input.text.paragraphStyles.map { mapOf("start" to it.start, "end" to it.end,
        "tag" to it.tag, "style" to it.item.toString()) },
    "placeholders" to input.placeholders.map { it.toString() },
    "density" to input.density.density, "fontScale" to input.density.fontScale,
    "layoutDirection" to input.layoutDirection.toString(), "softWrap" to input.softWrap,
    "overflow" to input.overflow.toString(), "maxLines" to input.maxLines,
    "constraints" to mapOf("minWidth" to input.constraints.minWidth, "maxWidth" to input.constraints.maxWidth,
        "minHeight" to input.constraints.minHeight, "maxHeight" to input.constraints.maxHeight),
)

private fun styleRecord(style: SpanStyle): CaptureJson = mapOf(
    "fontFamily" to style.fontFamily?.toString(), "fontSize" to style.fontSize.toString(),
    "fontWeight" to style.fontWeight?.weight, "fontStyle" to style.fontStyle?.toString(),
    "fontSynthesis" to style.fontSynthesis?.toString(), "fontFeatureSettings" to style.fontFeatureSettings,
    "localeList" to style.localeList?.map { it.toLanguageTag() }, "letterSpacing" to style.letterSpacing.toString(),
    "baselineShift" to style.baselineShift?.toString(), "textGeometricTransform" to style.textGeometricTransform?.toString(),
    "platformStyle" to style.platformStyle?.toString(),
)

private fun paintRecord(paint: TextPaint): CaptureJson = mapOf(
    "textLocales" to paint.textLocales.toLanguageTags(), "flags" to paint.flags,
    "density" to paint.density, "textSize" to paint.textSize, "textScaleX" to paint.textScaleX,
    "textSkewX" to paint.textSkewX, "textAlign" to paint.textAlign.name, "letterSpacing" to paint.letterSpacing,
    "wordSpacing" to paint.wordSpacing, "fontFeatureSettings" to paint.fontFeatureSettings,
    "fontVariationSettings" to paint.fontVariationSettings, "hinting" to paint.hinting,
    "fakeBoldText" to paint.isFakeBoldText, "linearText" to paint.isLinearText,
    "subpixelText" to paint.isSubpixelText, "antiAlias" to paint.isAntiAlias,
    "color" to paint.color, "baselineShift" to paint.baselineShift,
    "typeface" to paint.typeface?.let { mapOf("weight" to it.weight, "italic" to it.isItalic,
        "style" to it.style, "objectIdentity" to System.identityHashCode(it), "valueHash" to it.hashCode()) },
)

private fun rect(rect: Rect): List<Float> = listOf(rect.left, rect.top, rect.right, rect.bottom)
private fun intBytes(value: Int): ByteArray = byteArrayOf((value ushr 24).toByte(), (value ushr 16).toByte(),
    (value ushr 8).toByte(), value.toByte())
private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
