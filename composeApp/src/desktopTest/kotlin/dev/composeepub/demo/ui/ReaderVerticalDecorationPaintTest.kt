package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.layout.InlineContent
import dev.composeepub.demo.layout.InlineStyle
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.layout.ReaderPaintStyle
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.position.boundsForRange
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path.Companion.toPath
import org.jetbrains.skia.Canvas as NativeCanvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Paint
import org.jetbrains.skia.Rect as NativeRect
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 真实ZIP→ReaderSession正式分页/滚动→整纸入口；不读取仓外JSON作运行时预期。 */
class ReaderVerticalDecorationPaintTest {
    @Test
    fun `原三线作者透明半透明色和相邻线色边界实际进入正式绘制`() = withDecorationBook(DecorationInput.Runs) { fixture ->
        for (case in decorationCases.take(7)) verifyDecoration(fixture, case)
    }

    @Test
    fun `真实块方向控制当前run的none且水平段保留原合并行为`() = withDecorationBook(DecorationInput.Runs) { fixture ->
        for (case in decorationCases.filter { it.id in setOf("root-none", "horizontal-run") }) verifyDecoration(fixture, case)
        val first = CssStyle(textDecorationLines = setOf(CssTextDecorationLine.Underline), textDecorationColor = 0xffc02040u)
        val second = first.copy(textDecorationLines = setOf(CssTextDecorationLine.Overline), textDecorationColor = 0xff2050c0u)
        fun content(vertical: Boolean) = InlineContent(0).apply {
            setParagraphStyle(first.copy(writingMode = if (vertical) CssWritingMode.VerticalRl else CssWritingMode.HorizontalTb), 128f)
            addText("I", InlineStyle(SpanStyle(textDecoration = TextDecoration.Underline), spacingCss = first), first, listOf(0))
            addText("I", InlineStyle(SpanStyle(textDecoration = TextDecoration.Underline), spacingCss = second), second, listOf(1))
        }.finish()
        assertEquals(1, content(false).styles.size, "水平段不同原装饰仍沿用原Span合并合同")
        assertEquals(2, content(true).styles.size, "块为竖排，run自身horizontal-tb不能吞掉原三flag/颜色边界")
    }

    @Test
    fun `块级可空主题覆盖和整页自身扁平祖先背景按真实来源消费`() = withDecorationBook(DecorationInput.Runs) { fixture ->
        for (case in decorationCases.filter { it.id in setOf("root-color", "author-page", "own-background", "parent-background") }) {
            verifyDecoration(fixture, case)
        }
    }

    @Test
    fun `保留横向和提升祖先半透最近声明及自身透明不冒充累计背景`() {
        withDecorationBook(DecorationInput.Background) { fixture ->
            for (case in decorationBackgroundCases) verifyDecoration(fixture, case)
            val transparent = fixture.page(4).lines.single().verticalGlyphs.first()
            assertEquals(0u, assertNotNull(transparent.decorationSource).rootPaint.background)
        }
        withDecorationBook(DecorationInput.InlineBackground) { fixture ->
            for (case in decorationInlineBackgroundCases) verifyDecoration(fixture, case)
            val transparent = fixture.page(4).lines.single().verticalGlyphs.first()
            assertEquals(0u, assertNotNull(transparent.decorationSource).rootPaint.background)
        }
    }

    @Test
    fun `实际字号调整和着重号覆盖验证逐字先线再字再着重号`() = withDecorationBook(DecorationInput.Runs) { fixture ->
        for (case in decorationCases.filter { it.id in setOf("order-adjust", "emphasis") }) verifyDecoration(fixture, case)
    }

    @Test
    fun `正式滚动切片保留三线载荷CFI与命中并共用整纸入口`() = withDecorationBook(DecorationInput.Runs) { fixture ->
        for (case in decorationCases.filter { it.id in setOf("all", "root-color", "order-adjust", "emphasis") }) {
            val paged = fixture.page(case.chapter)
            val before = paged.lines.map { it.verticalGlyphs }
            val scroll = fixture.page(case.chapter, true)
            assertEquals(paged.sourceText, scroll.sourceText)
            assertEquals(paged.firstCfi to paged.endCfi, scroll.firstCfi to scroll.endCfi)
            assertEquals(before, scroll.lines.map { it.verticalGlyphs })
            val bounds = paged.sourceText.indices.map { paged.boundsForRange(it, it + 1) }
            assertEquals(bounds, scroll.sourceText.indices.map { scroll.boundsForRange(it, it + 1) })
            verifyDecoration(fixture, case, true)
            assertEquals(before, paged.lines.map { it.verticalGlyphs })
        }
    }
}

private data class DecorationGlyph(val text: String, val lines: Int, val author: UInt?, val runColor: UInt, val used: Float = 20f)
private data class DecorationRender(val density: Int, val scroll: Boolean, val palette: ReaderPaintPalette, val afterGlyph: Boolean = false)
private data class DecorationCase(val id: String, val chapter: Int, val glyphs: List<DecorationGlyph>,
    val root: ReaderPaintStyle, val colors: Map<String, List<UInt>>)

// 冻结9da4dc正式PagePainter：r2真TCY30章120观察 + root-background-r5八章48观察。
// 字体SHA=76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52。
// r2 geometry SHA=12bee32af1c89b27b98754ffecf6f20b10897171c11dbe30a1d8ac5bb3ff94ce；
// r5 geometry SHA=dfdf0af20a9bad38e8486fdefdc64c9a2733df24382da0bf9cb1b2cf92c8a71d。
// r6新增行内祖先背景六章36观察，geometry SHA=fe960d05300e739795a82f5d664e990de7b466d4257590f0cc894d16df8d1d29。
// 每glyph原CSS20、advance20、列宽32；三线相对横坐标固定4.16/16/27.84，粗细2，不调用产品计算。
private val decorationPalettes = mapOf(
    "day" to ReaderPaintPalette(Color.White, Color(0xff24211e)),
    "night" to ReaderPaintPalette(Color.Black, Color(0xffe6e6e6)),
    "ink" to ReaderPaintPalette(Color.White, Color.Black, true),
)

private suspend fun verifyDecoration(fixture: DecorationFixture, case: DecorationCase, scroll: Boolean = false) {
    val page = fixture.page(case.chapter, scroll)
    val control = fixture.page(case.chapter + 1, scroll)
    verifyDecorationGeometry(page, control, case)
    val before = page.lines.map { Triple(it.rect, it.sourceRuns, it.verticalGlyphs) }
    for ((name, colors) in case.colors) for (density in 1..3) {
        val palette = decorationPalettes.getValue(name)
        val prefix = "${if (scroll) "scroll" else "paged"}-${case.id}-$name-dpr$density"
        val render = DecorationRender(density, scroll, palette)
        val plain = decorationRaster(control, render)
        assertDecorationPixels(decorationReference(control, emptyList(), render), plain, "$prefix-control")
        val actual = decorationRaster(page, render)
        val lines = case.glyphs.mapIndexed { index, glyph -> glyph.lines to colors[index] }
        assertDecorationPixels(decorationReference(control, lines, render), actual, prefix)
        if (case.id == "transparent") assertDecorationPixels(plain, actual, "$prefix-transparent")
        if (case.id in setOf("order-adjust", "emphasis")) {
            val after = decorationReference(control, lines, render.copy(afterGlyph = true))
            assertTrue(!decorationPixels(after).contentEquals(decorationPixels(actual)), "${prefix}必须实际区分旧字后画线顺序")
        }
    }
    assertEquals(before, page.lines.map { Triple(it.rect, it.sourceRuns, it.verticalGlyphs) })
}

private fun verifyDecorationGeometry(page: ReaderPage, control: ReaderPage, case: DecorationCase) {
    val glyphs = page.lines.single().verticalGlyphs
    val plain = control.lines.single().verticalGlyphs
    assertEquals(case.glyphs.map { it.text }.joinToString(""), page.sourceText)
    assertEquals(page.sourceText, control.sourceText)
    assertEquals(case.glyphs.map { it.text }, glyphs.map { it.layout.layoutInput.text.text })
    assertEquals(glyphs.size, plain.size)
    var start = 0
    for ((index, expected) in case.glyphs.withIndex()) {
        val glyph = glyphs[index]
        assertEquals(start to start + expected.text.length, glyph.layoutStart to glyph.layoutEnd)
        start += expected.text.length
        assertEquals(20f, glyph.decorationFontSize)
        assertEquals(expected.used, glyph.layout.layoutInput.style.fontSize.value, .001f)
        assertEquals(32f, glyph.rect.width, .001f)
        assertEquals(20f, glyph.rect.height, .001f)
        assertEquals(96f, glyph.rect.left, .001f)
        assertEquals(index * 20f, glyph.rect.top, .001f)
        assertEquals(expected.text.length > 1, glyph.combined)
        if (glyph.combined) assertTrue(glyph.scale < 1f)
        assertEquals(plain[index].rect, glyph.rect)
        assertEquals(plain[index].origin, glyph.origin)
        assertEquals(plain[index].scale, glyph.scale)
        assertNull(plain[index].decorationSource)
        if (expected.lines == 0) assertNull(glyph.decorationSource) else {
            val source = assertNotNull(glyph.decorationSource)
            assertEquals(decorationFlags(expected.lines), source.lines)
            assertEquals(expected.author, source.color)
            assertEquals(expected.runColor, source.runColor)
            assertEquals(case.root, source.rootPaint)
        }
    }
}

private fun decorationFlags(mask: Int): Set<CssTextDecorationLine> = buildSet {
    if (mask and 1 != 0) add(CssTextDecorationLine.Underline)
    if (mask and 2 != 0) add(CssTextDecorationLine.LineThrough)
    if (mask and 4 != 0) add(CssTextDecorationLine.Overline)
}

private fun decorationRaster(page: ReaderPage, render: DecorationRender): BufferedImage {
    val density = render.density
    val logical = if (render.scroll) IntSize(page.viewportWidth, page.viewportHeight) else IntSize(160, 200)
    return Surface.makeRasterN32Premul(logical.width * density, logical.height * density).use { surface ->
        CanvasDrawScope().draw(Density(density.toFloat()), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(logical.width * density.toFloat(), logical.height * density.toFloat())) {
            drawPaperPage(page, 0f, if (render.scroll) Offset.Zero else Offset(16f * density, 16f * density),
                prepareReaderPagePaint(page, render.palette))
        }
        decorationImage(surface)
    }
}

/** 同后端独立公开API：无装饰control的实际TLR+固定冻结线表；不读decorationSource/产品调色或stroke算法。 */
private fun decorationReference(page: ReaderPage, lines: List<Pair<Int, UInt>>, render: DecorationRender): BufferedImage {
    val logical = if (render.scroll) IntSize(page.viewportWidth, page.viewportHeight) else IntSize(160, 200)
    val paint = prepareReaderPagePaint(page, render.palette)
    return Surface.makeRasterN32Premul(logical.width * render.density, logical.height * render.density).use { surface ->
        val native = surface.canvas
        native.clear(render.palette.background.toArgb())
        native.scale(render.density.toFloat(), render.density.toFloat())
        native.decorationBackground(page, logical, render.scroll)
        page.lines.single().verticalFragment?.clip?.let {
            native.clipRect(NativeRect.makeLTRB(it.left, it.top, it.right, it.bottom), true)
        }
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, native.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            decorationGlyphReference(native, page, lines, paint, render.afterGlyph)
        }
        decorationImage(surface)
    }
}

private fun NativeCanvas.decorationBackground(page: ReaderPage, logical: IntSize, scroll: Boolean) {
    Paint().use { pen -> page.authorPageBackground?.let { color ->
        pen.color = color.toArgb(); drawRect(NativeRect.makeWH(logical.width.toFloat(), logical.height.toFloat()), pen)
    } }
    if (!scroll) translate(16f, 16f)
    clipRect(NativeRect.makeWH(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()), true)
    assertTrue(page.paintGroups.all { it.opacity == 1f && it.filters.isEmpty() && it.transforms.isEmpty() && it.clipPath == null })
    for (background in page.backgrounds) Paint().use { pen ->
        assertNull(background.image); assertNull(background.gradient)
        background.color?.let { pen.color = it.toArgb(); drawRect(NativeRect.makeLTRB(
            background.rect.left, background.rect.top, background.rect.right, background.rect.bottom), pen) }
    }
}

private fun DrawScope.decorationGlyphReference(native: NativeCanvas, page: ReaderPage, lines: List<Pair<Int, UInt>>,
    paint: ReaderPagePaint, afterGlyph: Boolean) {
    for ((index, glyph) in page.lines.single().verticalGlyphs.withIndex()) {
        fun line() = lines.getOrNull(index)?.let { (flags, color) ->
            Paint().use { pen ->
                pen.color = color.toInt(); pen.isAntiAlias = true; pen.strokeWidth = 2f
                for ((mask, offset) in listOf(1 to 4.16f, 2 to 16f, 4 to 27.84f)) if (flags and mask != 0) {
                    native.drawLine(glyph.rect.left + offset, glyph.rect.top, glyph.rect.left + offset, glyph.rect.bottom, pen)
                }
            }
        }
        if (!afterGlyph) line()
        withTransform({
            translate(glyph.origin.x, glyph.origin.y)
            rotate(glyph.rotationDegrees, pivot = Offset.Zero)
            scale(glyph.scale, glyph.scale, pivot = Offset.Zero)
        }) { drawText(paint.layoutFor(glyph.layout), topLeft = Offset.Zero) }
        if (glyph.emphasis != null) Paint().use { pen ->
            pen.color = 0xff208040.toInt(); pen.isAntiAlias = true
            native.drawCircle(glyph.rect.right - 2.6f, glyph.rect.center.y, 1.6f, pen)
        }
        if (afterGlyph) line()
    }
}

private class DecorationFixture(val book: EpubBook, scope: CoroutineScope) {
    private val platform = desktopReaderFontPlatform()
    private val resolver = platform.createResolver()
    private val owner = Job(scope.coroutineContext[Job])
    private val reader = ReaderSession(book, { null }, platform.bookFonts(lazyOf(resolver)), lazyOf(resolver),
        CoroutineScope(scope.coroutineContext + owner))
    private val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)

    fun start() = reader.setEpubContentSize(IntSize(128, 168), measurer)
    suspend fun page(index: Int, scroll: Boolean = false): ReaderPage {
        reader.setReadingLayoutMode(if (scroll) ReadingLayoutMode.ContinuousScroll else ReadingLayoutMode.Paged)
        reader.jumpToChapter(index)
        return withTimeout(10_000) {
            while (reader.currentChapterIndex != index || reader.currentChapterPending || reader.currentPage == null) delay(1)
            if (scroll) reader.scrollPages.single { it.chapterIndex == index && it.pageIndex == 0 }.segment.content
            else assertNotNull(reader.currentPage)
        }
    }
    suspend fun close() { owner.cancelAndJoin(); reader.closeFontResources(); book.close() }
}

private enum class DecorationInput(val key: String, val sha: String, val chapters: Int) {
    Runs("COMPOSE_EPUB_VERTICAL_DECORATION_PAINT_INPUT",
        "343fb8670fa44053fea18e3aa9a99ff6129636e2e60aaf01c1420fddea945c39", 30),
    Background("COMPOSE_EPUB_VERTICAL_DECORATION_BACKGROUND_INPUT",
        "26caefe3fd3ddd251797a762d9dba42cd0217667bfbed1d66b0691c7d65a3ea5", 8),
    InlineBackground("COMPOSE_EPUB_VERTICAL_DECORATION_INLINE_BACKGROUND_INPUT",
        "d512ec394a4e72ff22d5571a56cfcac7fa20b8ae785ffeead6cf2f262f396420", 6),
}

private fun withDecorationBook(source: DecorationInput, verify: suspend (DecorationFixture) -> Unit) = runBlocking {
    val key = source.key
    val input = File(checkNotNull(System.getenv(key)) { "必须提供冻结正式ZIP：$key，不允许缺省跳过" })
    require(input.isAbsolute && input.isFile)
    assertEquals(source.sha, decorationSha(input.readBytes()))
    val fixture = DecorationFixture(EpubBook.open(input.absolutePath.toPath()), this)
    try {
        assertEquals(source.chapters, fixture.book.chapters.size)
        assertEquals("76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52",
            decorationSha(assertNotNull(fixture.book.readResource("OPS/fonts/regular.otf"))))
        fixture.start(); verify(fixture)
    } finally { fixture.close() }
}

private fun decorationSha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
    .joinToString("") { "%02x".format(it) }
private fun decorationImage(surface: Surface): BufferedImage = surface.makeImageSnapshot().use { image ->
    checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
}
private fun decorationPixels(image: BufferedImage): IntArray = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
private fun assertDecorationPixels(expected: BufferedImage, actual: BufferedImage, name: String) {
    System.getenv("COMPOSE_EPUB_VERTICAL_DECORATION_PAINT_OUTPUT")?.let { path ->
        val directory = File(path).apply { mkdirs() }
        ImageIO.write(actual, "png", File(directory, "$name-actual.png"))
        ImageIO.write(expected, "png", File(directory, "$name-reference.png"))
    }
    assertEquals(expected.width to expected.height, actual.width to actual.height, name)
    val wanted = decorationPixels(expected); val found = decorationPixels(actual)
    assertTrue(wanted.contentEquals(found), "${name}不同像素=${wanted.indices.count { wanted[it] != found[it] }}")
}

private val decorationCases = listOf(
    DecorationCase("underline", 0, listOf(
        DecorationGlyph("M", 1, 0xffc02040u, 0xff000000u),
        DecorationGlyph("2024", 1, 0xffc02040u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u))),
    DecorationCase("line-through", 2, listOf(
        DecorationGlyph("M", 2, 0xff208040u, 0xff000000u),
        DecorationGlyph("2024", 2, 0xff208040u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xff208040u, 0xff208040u))),
    DecorationCase("overline", 4, listOf(
        DecorationGlyph("M", 4, 0xff2050c0u, 0xff000000u),
        DecorationGlyph("2024", 4, 0xff2050c0u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xff2050c0u, 0xff2050c0u))),
    DecorationCase("all", 6, listOf(
        DecorationGlyph("M", 7, 0xffc02040u, 0xff000000u),
        DecorationGlyph("2024", 7, 0xffc02040u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u))),
    DecorationCase("boundaries", 8, listOf(
        DecorationGlyph("I", 1, 0xffc02040u, 0xff000000u),
        DecorationGlyph("I", 4, 0xffc02040u, 0xff000000u),
        DecorationGlyph("I", 1, 0xff2050c0u, 0xff000000u),
        DecorationGlyph("M", 2, 0xff2050c0u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u, 0xff2050c0u, 0xff2050c0u))),
    DecorationCase("transparent", 10, listOf(
        DecorationGlyph("M", 7, 0x00000000u, 0xff000000u),
        DecorationGlyph("2024", 7, 0x00000000u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0x00000000u, 0x00000000u))),
    DecorationCase("semi", 12, listOf(
        DecorationGlyph("M", 7, 0x80c02040u, 0xff000000u),
        DecorationGlyph("2024", 7, 0x80c02040u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0x80c02040u, 0x80c02040u))),
    DecorationCase("root-none", 14, listOf(
        DecorationGlyph("I", 1, 0xffc02040u, 0xff000000u),
        DecorationGlyph("I", 0, null, 0xff000000u),
        DecorationGlyph("I", 1, 0xffc02040u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xffc02040u, 0xff000000u, 0xffc02040u))),
    DecorationCase("root-color", 16, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u), "night" to listOf(0xffe6e6e6u, 0xffe6e6e6u), "ink" to listOf(0xff000000u, 0xff000000u))),
    DecorationCase("author-page", 18, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xff102030u, null, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u), "night" to listOf(0xffc02040u, 0xffc02040u))),
    DecorationCase("order-adjust", 20, listOf(
        DecorationGlyph("M", 2, 0xffc02040u, 0xff000000u, 38.910505837f),
        DecorationGlyph("M", 2, 0xffc02040u, 0xff000000u, 38.910505837f)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u))),
    DecorationCase("emphasis", 22, listOf(
        DecorationGlyph("M", 4, 0xff2050c0u, 0xff000000u),
        DecorationGlyph("2024", 4, 0xff2050c0u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xff2050c0u, 0xff2050c0u))),
    DecorationCase("own-background", 24, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, 0xff102030u, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u), "ink" to listOf(0xffffffffu, 0xffffffffu))),
    DecorationCase("parent-background", 26, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, 0xff102030u, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u), "ink" to listOf(0xffffffffu, 0xffffffffu))),
    DecorationCase("horizontal-run", 28, listOf(
        DecorationGlyph("I", 1, 0xffc02040u, 0xff000000u),
        DecorationGlyph("I", 0, null, 0xff000000u),
        DecorationGlyph("I", 1, 0xffc02040u, 0xff000000u)
    ), ReaderPaintStyle(0xff000000u, null, true), mapOf("day" to listOf(0xffc02040u, 0xff000000u, 0xffc02040u)))
)

private val decorationBackgroundCases = listOf(
    DecorationCase("retained-horizontal-parent", 0, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, null, true), mapOf("day" to listOf(0xff24211eu, 0xff24211eu), "ink" to listOf(0xff000000u, 0xff000000u))),
    DecorationCase("loose-nested-background", 2, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, 0x80104060u, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u), "ink" to listOf(0xffffffffu, 0xffffffffu))),
    DecorationCase("own-transparent-background", 4, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, 0x00000000u, true), mapOf("day" to listOf(0xff24211eu, 0xff24211eu), "ink" to listOf(0xff000000u, 0xff000000u))),
    DecorationCase("promoted-horizontal-parent", 6, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, null, true), mapOf("day" to listOf(0xff24211eu, 0xff24211eu), "ink" to listOf(0xff000000u, 0xff000000u)))
)

private val decorationInlineBackgroundCases = listOf(
    DecorationCase("promoted-inline-solid", 0, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, 0xff102030u, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u), "ink" to listOf(0xffffffffu, 0xffffffffu))),
    DecorationCase("promoted-inline-semi", 2, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, 0x80104060u, true), mapOf("day" to listOf(0xffc02040u, 0xffc02040u), "ink" to listOf(0xffffffffu, 0xffffffffu))),
    DecorationCase("promoted-inline-transparent", 4, listOf(
        DecorationGlyph("M", 7, null, 0xffc02040u),
        DecorationGlyph("2024", 7, null, 0xffc02040u)
    ), ReaderPaintStyle(0xffffffffu, 0x00000000u, true), mapOf("day" to listOf(0xff24211eu, 0xff24211eu), "ink" to listOf(0xff000000u, 0xff000000u)))
)
