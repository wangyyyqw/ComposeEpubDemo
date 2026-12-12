package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.capturePalette
import dev.composeepub.demo.capture.captureProjectedChapter
import dev.composeepub.demo.capture.paginateCaptureChapter
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.position.boundsForRange
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect as NativeRect
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 真实书内字体和正式整纸消费；参考只固定冻结粗细，不调用产品粗细计算。 */
class ReaderVerticalDecorationStrokePaintTest {
    @Test
    fun `真实ZIP低常规高原CSS字号按冻结纵向粗细进入分页整纸像素`() = withVerticalStroke { fixture ->
        for (case in verticalStrokeCases.take(4)) verifyVerticalStroke(fixture, case)
    }

    @Test
    fun `真实ZIP实际字号调整侧转与合并数字缩放均不反推装饰字号`() = withVerticalStroke { fixture ->
        for (case in verticalStrokeCases.drop(4)) verifyVerticalStroke(fixture, case)
    }

    @Test
    fun `真实ZIP滚动复制和主题绘制保留原CSS载荷来源及同后端粗细`() = withVerticalStroke { fixture ->
        val palette = ReaderPaintPalette(Color.Black, Color(0xffbabdb7))
        for (case in verticalStrokeCases) {
            val actual = fixture.page(case.chapter)
            val control = fixture.page(case.chapter + 1)
            val scroll = ScrollChapterLayout.fromPages(case.chapter, listOf(actual)).segments.single().content
            val plainScroll = ScrollChapterLayout.fromPages(case.chapter + 1, listOf(control)).segments.single().content
            assertEquals(actual.lines.flatMap { it.verticalGlyphs }, scroll.lines.flatMap { it.verticalGlyphs })
            assertEquals(actual.sourceText, scroll.sourceText)
            assertEquals(actual.firstCfi to actual.endCfi, scroll.firstCfi to scroll.endCfi)
            val bounds = actual.sourceText.indices.map { actual.boundsForRange(it, it + 1) }
            assertEquals(bounds, scroll.sourceText.indices.map { scroll.boundsForRange(it, it + 1) })
            for (density in 1..3) {
                verifyVerticalStrokePixels(plainScroll, case, density, true, palette)
                assertVerticalStrokePixels(verticalStrokeReference(plainScroll, case.stroke, density, true, palette),
                    verticalStrokeRaster(scroll, density, true, palette), "scroll-${case.id}-dpr$density")
            }
            assertEquals(bounds, actual.sourceText.indices.map { actual.boundsForRange(it, it + 1) })
        }
    }
}

// 冻结9da4dc真实ZIP→正式PagePainter；12章，DPR1/2/3共36图。
// font SHA=76b93534…；实际注册x-height=.514，adjust20的used=29.182879377431906，advance仍20。
// 粗细小表来自冻结page_renderer.dart:4947–4949，不能按观察到的AA覆盖积分反算。
private data class VerticalStrokeCase(val id: String, val chapter: Int, val raw: Float, val stroke: Float) {
    val used: Float get() = if (id == "adjust20") 29.182879f else raw
    val firstAdvance: Float get() = if (id == "sideways20") 8.020004f else raw
}
private val verticalStrokeCases = listOf(
    VerticalStrokeCase("raw8", 0, 8f, 1f), VerticalStrokeCase("raw19_9", 2, 19.9f, 1f),
    VerticalStrokeCase("raw20", 4, 20f, 2f), VerticalStrokeCase("raw30", 6, 30f, 3f),
    VerticalStrokeCase("adjust20", 8, 20f, 2f), VerticalStrokeCase("sideways20", 10, 20f, 2f),
)

private fun verifyVerticalStroke(fixture: VerticalStrokeFixture, case: VerticalStrokeCase) {
    val actual = fixture.page(case.chapter)
    val control = fixture.page(case.chapter + 1)
    val glyphs = actual.lines.single().verticalGlyphs
    val plain = control.lines.single().verticalGlyphs
    assertEquals("I2024", actual.sourceText)
    assertEquals(listOf("I", "2024"), glyphs.map { it.layout.layoutInput.text.text })
    assertEquals(listOf(0 to 1, 1 to 5), glyphs.map { it.layoutStart to it.layoutEnd })
    assertEquals(listOf(case.raw, case.raw), glyphs.map { it.decorationFontSize })
    assertEquals(listOf(case.raw, case.raw), plain.map { it.decorationFontSize })
    assertTrue(glyphs.last().combined)
    if (case.raw >= 20f) assertTrue(glyphs.last().scale < 1f, "必须实际进入TCY等比缩放")
    assertEquals(if (case.id == "sideways20") 90f else 0f, glyphs.first().rotationDegrees)
    assertEquals(case.firstAdvance, glyphs.first().rect.height, .001f)
    assertEquals(case.raw, glyphs.last().rect.height, .001f)
    assertEquals(32f, glyphs.first().rect.width, .001f)
    val decorations = TextDecoration.combine(listOf(TextDecoration.Underline, TextDecoration.LineThrough))
    for ((index, glyph) in glyphs.withIndex()) {
        assertEquals(case.used, glyph.layout.layoutInput.style.fontSize.value, .001f)
        assertEquals(decorations, glyph.decoration)
        assertNull(plain[index].decoration)
        assertEquals(plain[index].rect, glyph.rect)
        assertEquals(plain[index].origin, glyph.origin)
        assertEquals(plain[index].scale, glyph.scale)
    }
    val before = actual.lines.map { Triple(it.rect, it.sourceRuns, it.verticalGlyphs) }
    for (density in 1..3) {
        verifyVerticalStrokePixels(control, case, density, false, capturePalette)
        assertVerticalStrokePixels(verticalStrokeReference(control, case.stroke, density, false, capturePalette),
            verticalStrokeRaster(actual, density, false, capturePalette), "paged-${case.id}-dpr$density")
    }
    assertEquals(before, actual.lines.map { Triple(it.rect, it.sourceRuns, it.verticalGlyphs) })
}

/** 先硬验公开逐字回放等于正式无装饰control，避免漏绘或坐标错误被粗细比较掩盖。 */
private fun verifyVerticalStrokePixels(page: ReaderPage, case: VerticalStrokeCase, density: Int,
    scroll: Boolean, palette: ReaderPaintPalette) {
    assertVerticalStrokePixels(verticalStrokeReference(page, null, density, scroll, palette),
        verticalStrokeRaster(page, density, scroll, palette), "control-${case.id}-${if (scroll) "scroll" else "paged"}-dpr$density")
}

private fun verticalStrokeRaster(page: ReaderPage, density: Int, scroll: Boolean, palette: ReaderPaintPalette): BufferedImage {
    val logical = if (scroll) IntSize(page.viewportWidth, page.viewportHeight) else IntSize(160, 200)
    return Surface.makeRasterN32Premul(logical.width * density, logical.height * density).use { surface ->
        CanvasDrawScope().draw(Density(density.toFloat()), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(logical.width * density.toFloat(), logical.height * density.toFloat())) {
            val inset = if (scroll) Offset.Zero else Offset(16f * density, 16f * density)
            drawPaperPage(page, 0f, inset, prepareReaderPagePaint(page, palette))
        }
        verticalStrokeImage(surface)
    }
}

/** 同后端公开API参考：同一control字体TLR回放，每字之前用固定表粗细画Skia线；不调用产品renderer。 */
private fun verticalStrokeReference(page: ReaderPage, stroke: Float?, density: Int,
    scroll: Boolean, palette: ReaderPaintPalette): BufferedImage {
    val logical = if (scroll) IntSize(page.viewportWidth, page.viewportHeight) else IntSize(160, 200)
    val paint = prepareReaderPagePaint(page, palette)
    return Surface.makeRasterN32Premul(logical.width * density, logical.height * density).use { surface ->
        val native = surface.canvas
        native.clear(0xffffffff.toInt())
        native.scale(density.toFloat(), density.toFloat())
        if (!scroll) native.translate(16f, 16f)
        native.clipRect(NativeRect.makeWH(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()), true)
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, native.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            for (line in page.lines) for (glyph in line.verticalGlyphs) {
                if (stroke != null) Paint().use { pen ->
                    pen.color = 0xff000000.toInt()
                    pen.isAntiAlias = true
                    pen.strokeWidth = stroke
                    val rect = glyph.rect
                    for (x in listOf(rect.left + rect.width * .13f, rect.center.x)) {
                        native.drawLine(x, rect.top, x, rect.bottom, pen)
                    }
                }
                withTransform({
                    translate(glyph.origin.x, glyph.origin.y)
                    rotate(glyph.rotationDegrees, pivot = Offset.Zero)
                    scale(glyph.scale, glyph.scale, pivot = Offset.Zero)
                }) { drawText(paint.layoutFor(glyph.layout), topLeft = Offset.Zero) }
            }
        }
        verticalStrokeImage(surface)
    }
}

private class VerticalStrokeFixture(val book: EpubBook) {
    private val platform = desktopReaderFontPlatform()
    private val resolver = platform.createResolver()
    private val fonts = platform.bookFonts(lazyOf(resolver))
    private val leases = mutableListOf<BookFonts.ChapterLease>()
    private val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)

    fun page(index: Int): ReaderPage {
        val chapter = book.loadChapter(index)
        val styled = captureProjectedChapter(prepareChapterStyles(chapter, loadResource = book::readResource))
        val lease = fonts.chapterLease(styled, book::readFont).also { leases += it }
        val runResolver = assertIs<FontRunResolver>(lease.resolve)
        val ratio = assertNotNull(runResolver.xHeightRatio(listOf("Stage100Stroke"), FontWeight.Normal, FontStyle.Normal))
        assertEquals(.514f, ratio, .000001f)
        return book.paginateCaptureChapter(chapter, styled, IntSize(128, 168), measurer, lease.resolve).single()
    }

    fun close() { leases.asReversed().forEach { it.close() }; fonts.close(); book.close() }
}

private fun withVerticalStroke(verify: (VerticalStrokeFixture) -> Unit) {
    val input = File(checkNotNull(System.getenv("COMPOSE_EPUB_VERTICAL_DECORATION_INPUT")) {
        "必须提供冻结12章真实EPUB输入COMPOSE_EPUB_VERTICAL_DECORATION_INPUT"
    })
    require(input.isAbsolute && input.isFile)
    assertEquals("f28b238fb343eae744db8cfa3840bf73c535f9fe1df7035a4f31932ff93f205d", verticalStrokeSha(input.readBytes()))
    val fixture = VerticalStrokeFixture(EpubBook.open(input.absolutePath.toPath()))
    try {
        assertEquals(12, fixture.book.chapters.size)
        assertEquals("76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52",
            verticalStrokeSha(assertNotNull(fixture.book.readResource("OPS/fonts/regular.otf"))))
        verify(fixture)
    } finally { fixture.close() }
}

private fun verticalStrokeSha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it) }

private fun verticalStrokeImage(surface: Surface): BufferedImage = surface.makeImageSnapshot().use { image ->
    checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
}

private fun assertVerticalStrokePixels(expected: BufferedImage, actual: BufferedImage, name: String) {
    System.getenv("COMPOSE_EPUB_VERTICAL_DECORATION_OUTPUT")?.let { path ->
        val directory = File(path).apply { mkdirs() }
        ImageIO.write(actual, "png", File(directory, "$name-actual.png"))
        ImageIO.write(expected, "png", File(directory, "$name-reference.png"))
    }
    assertEquals(expected.width to expected.height, actual.width to actual.height, name)
    val wanted = expected.getRGB(0, 0, expected.width, expected.height, null, 0, expected.width)
    val found = actual.getRGB(0, 0, actual.width, actual.height, null, 0, actual.width)
    assertTrue(wanted.contentEquals(found), "$name RGBA不同像素=${wanted.indices.count { wanted[it] != found[it] }}")
}
