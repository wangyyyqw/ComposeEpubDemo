package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.CaptureFonts
import dev.composeepub.demo.capture.encodeJson
import dev.composeepub.demo.capture.paintPng
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.Locale
import javax.imageio.ImageIO
import okio.Path.Companion.toPath
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 验证正式竖排片段的像素归属，不改采集字段、原文或列框。 */
class VerticalPaintedOverlapTest {
    @Test
    fun `正式横屏页零流高尾片保留来源但不能绘入后继段落`() {
        withLandscapePage { page, output ->
            val tail = page.lines.filter { it.firstOffset in 152 until 158 }
            assertEquals(listOf(152 to 155, 155 to 158), tail.map { it.firstOffset to it.endOffset })
            assertEquals(6, page.lines.size)
            paintPng(page, File(output, "正式完整页.png"), Size(632f, 392f))
            val withoutTail = copyLines(page, page.lines - tail.toSet())
            paintPng(withoutTail, File(output, "仅诊断移除尾片.png"), Size(632f, 392f))
            File(output, "正式页面载荷.json").writeText(encodeJson(payload(page)) + "\n")
            val actual = ImageIO.read(File(output, "正式完整页.png"))
            val expected = ImageIO.read(File(output, "仅诊断移除尾片.png"))
            val differences = (0 until actual.height).sumOf { y ->
                (0 until actual.width).count { x -> actual.getRGB(x, y) != expected.getRGB(x, y) }
            }
            println("C8_OVERLAP|" + encodeJson(mapOf("zeroExtentTailPixelDifferences" to differences,
                "tailRanges" to tail.map { listOf(it.firstOffset, it.endOffset) }, "lineCount" to page.lines.size)))
            assertEquals(0, differences, "零流高片段的实际绘制结果不能覆盖后继正文")
            val moved = tail.first().translated(Offset(3f, 17f))
            val originalPixels = File(output, "尾片原位.png")
            val movedPixels = File(output, "尾片平移.png")
            paintPng(copyLines(page, listOf(tail.first())), originalPixels, Size(632f, 392f))
            paintPng(copyLines(page, listOf(moved)), movedPixels, Size(632f, 392f))
            assertTrue(ImageIO.read(originalPixels).getRGB(0, 0, 1896, 1176, null, 0, 1896).all { it == -1 })
            assertTrue(ImageIO.read(movedPixels).getRGB(0, 0, 1896, 1176, null, 0, 1896).all { it == -1 })
        }
    }

    @Test
    fun `六像素流高只裁竖排片段的底边且平移跟随载荷`() = withOutput { out ->
        val css = "html,body,p {margin:0;padding:0} body {font-family:monospace;font-size:16px;line-height:24px} " +
            ".v {writing-mode:vertical-rl;text-orientation:upright;color:red}"
        withEpubBook(progressBookEntries(listOf("<p style='height:94px'>前</p><p class='v'>${"甲乙丙".repeat(10)}</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val page = paginateChapter(chapter, styleChapter(chapter), 96, 100, measurer, trimTextEdges = false).first()
            val columns = page.lines.filter { it.verticalGlyphs.isNotEmpty() }
            assertTrue(columns.isNotEmpty())
            assertTrue(columns.all { it.rect.top == 94f && it.rect.height == 48f })
            val shifted = columns.map { it.translated(Offset(0f, -70f)) }
            val target = copyLines(page, shifted)
            val imageFile = File(out, "六像素片段平移.png")
            paintPng(target, imageFile, Size(128f, 132f))
            val image = ImageIO.read(imageFile)
            val ink = (0 until image.height).flatMap { y -> (0 until image.width).filter { x ->
                val color = image.getRGB(x, y)
                ((color ushr 16) and 255) > 100 && ((color ushr 8) and 255) < 100 && (color and 255) < 100
            }.map { x -> x to y } }
            assertTrue(ink.isNotEmpty(), "片段可见的六像素带必须保留真实红色墨迹")
            assertTrue(ink.all { (_, y) -> y < (16 + 30) * 3 }, "裁剪底边随片段平移到 30px")
            val scroll = ScrollChapterLayout.fromPages(0, listOf(target)).segments.single().content
            assertEquals(shifted.map { it.rect }, scroll.lines.map { it.rect })
        }
    }

    private fun withLandscapePage(test: (ReaderPage, File) -> Unit) {
        val originalLocale = Locale.getDefault()
        val fontPath = System.getProperty("capture.vertical.fonts") ?: System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")
        val epubPath = System.getProperty("capture.vertical.epub") ?: System.getenv("COMPOSE_EPUB_VERTICAL_INPUT")
            ?: System.getenv("COMPOSE_EPUB_CAPTURE_INPUTS")?.lineSequence()?.firstOrNull { File(it).name == "cjk-vertical.epub" }
        val input = File(checkNotNull(epubPath) { "需指定冻结竖排书，或在统一采集输入中提供 cjk-vertical.epub" })
        assertEquals("4d44dcdc924573af6c04621f0beb4edb846abbfb3d42bc27f792708756bee3d9",
            MessageDigest.getInstance("SHA-256").digest(input.readBytes()).joinToString("") { "%02x".format(it) },
            "竖排绘制回归必须使用同一冻结 EPUB")
        val fonts = CaptureFonts(File(checkNotNull(fontPath) { "需指定冻结采集字体目录" }))
        val book = EpubBook.open(input.path.toPath())
        try {
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, readerStyle = CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.6f),
                baseFontSize = 16f, baseLineHeight = null, loadResource = book::readResource)
            val measurer = TextMeasurer(fonts.resolver, cssDensity, LayoutDirection.Ltr)
            fonts.withChapter(styled, book::readFont) { resolve ->
                val pages = paginateChapter(chapter, styled.root, 600, 360, measurer, fontFamilyFor = resolve, trimTextEdges = true)
                assertEquals(2, pages.size)
                withOutput { output -> test(pages[1], output) }
            }
        } finally {
            book.close()
            fonts.close()
            Locale.setDefault(originalLocale)
        }
    }

    private fun withOutput(test: (File) -> Unit) {
        val explicit = System.getenv("COMPOSE_EPUB_VERTICAL_PROBE_OUT")
        val output = explicit?.let(::File)?.apply { mkdirs() }
            ?: Files.createTempDirectory("vertical-painted-overlap-").toFile()
        try { test(output) } finally {
            if (explicit == null) check(output.deleteRecursively()) { "竖排绘制测试临时目录清理失败" }
        }
    }

    private fun payload(page: ReaderPage): Map<String, Any?> = mapOf(
        "sourceText" to page.sourceText, "flowExtent" to page.flowExtent, "textSliceCount" to page.textSlices.size,
        "paintGroups" to page.paintGroups.map { mapOf("id" to it.id, "parent" to it.parentId,
            "transforms" to it.transforms.map { value -> value.toString() }) },
        "lines" to page.lines.map { line -> mapOf("range" to listOf(line.firstOffset, line.endOffset),
            "rect" to rect(line.rect), "layoutOrigin" to listOf(line.layoutOrigin.x, line.layoutOrigin.y),
            "paintOrder" to line.paintOrder, "paintGroup" to line.paintGroupId,
            "glyphs" to line.verticalGlyphs.map { glyph -> mapOf("text" to glyph.layout.layoutInput.text.text,
                "range" to listOf(glyph.layoutStart, glyph.layoutEnd), "rect" to rect(glyph.rect),
                "origin" to listOf(glyph.origin.x, glyph.origin.y), "rotation" to glyph.rotationDegrees, "scale" to glyph.scale) }) })

    private fun rect(value: Rect): List<Float> = listOf(value.left, value.top, value.width, value.height)

    private fun copyLines(page: ReaderPage, lines: List<ReaderLine>) = ReaderPage(
        page.spineIndex, page.chapterPath, page.viewportWidth, page.viewportHeight, page.firstOffset, page.endOffset,
        page.sourceText, page.firstCfi, page.endCfi, lines, page.images, page.backgrounds, page.textSlices, page.borders,
        page.authorPageBackground, page.authorPageGradient, page.authorPageBackgroundImage, page.rubies, page.tableLines,
        page.paintGroups, page.authorPageOpacity, page.galleries, page.flowExtent,
    )
}
