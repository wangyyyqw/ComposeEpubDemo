package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 第29项：双向文本、竖排对象、注音与混合字体均使用正式 EPUB、分页、来源与绘制入口。 */
class StageFiveTypographyRegressionTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `RTL软换行在不同对齐下保留尾空格且逐字符来源命中选区与可见正文一致`() {
        val source = "مرحبا بالعالم هذا نص عربي للتجربة ".repeat(6).trimEnd()
        for (align in listOf("start", "justify", "center", "end")) {
            val css = "*{margin:0;padding:0;font-family:monospace;font-size:20px;line-height:30px}" +
                "p{direction:rtl;text-align:$align}"
            withEpubBook(progressBookEntries(listOf("<p>$source</p>"), css)) { book ->
                val chapter = book.loadChapter(0)
                val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 180, 130, measurer)
                assertPageSources(chapter, pages, source, 180, 130, allowTrailingWhitespace = true)
                for (page in pages) {
                    val bitmap = paintDisplayBoxPage(page)
                    for (line in page.lines) {
                        assertTrue(line.rect.left >= -0.01f && line.rect.right <= 180.01f, "$align ${line.rect}")
                        if (!line.hardBreak && line.layoutEnd > line.layoutStart &&
                            line.textLayout.layoutInput.text[line.layoutEnd - 1] == ' '
                        ) {
                            val space = page.boundsForRange(line.endOffset - 1, line.endOffset)
                            if (align == "start") assertTrue(space.isNotEmpty(), "$align 缺少尾空格框 line=${line.rect}")
                            if (space.isNotEmpty()) assertEquals(line.rect.left, space.single().left, 0.01f, "$align")
                        }
                        val visible = line.rect.intersect(Rect(0f, 0f, 180f, 130f))
                        assertTrue(visible.width > 0f && visible.height > 0f)
                        var ink = 0
                        for (y in visible.top.toInt().coerceAtLeast(0) until visible.bottom.toInt().coerceAtMost(130)) {
                            for (x in visible.left.toInt().coerceAtLeast(0) until visible.right.toInt().coerceAtMost(180)) {
                                if (bitmap.getRGB(x, y) != Color.White.toArgb()) ink++
                            }
                        }
                        assertTrue(ink > 0, "$align 行框内缺少真实字形墨迹 ${line.rect}")
                    }
                }
            }
        }
    }

    @Test
    fun `RTL混排保持逻辑来源顺序且逐字符点击选区与视觉方向一致`() {
        val text = "مرحبا Log 09 وصل ١٢٣"
        val body = "<p>مرحبا <bdi dir='ltr'>Log 09</bdi> وصل ١٢٣</p>"
        val css = "*{margin:0;padding:0;font-family:monospace;font-size:20px;line-height:30px}" +
            "p{direction:rtl;text-align:start}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val page = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 320, 120, measurer).single()
            assertPageSources(chapter, listOf(page), text, 320, 120)
            val arabic = text.indexOf("مرحبا")
            for (offset in arabic until arabic + 5) {
                val box = page.boundsForRange(offset, offset + 1).single()
                if (offset > arabic) {
                    assertTrue(box.center.x < page.boundsForRange(offset - 1, offset).single().center.x,
                        "RTL 视觉顺序应从右向左：$offset ${box.center.x}")
                }
            }
            val latin = text.indexOf("Log")
            for (offset in latin + 1 until latin + 3) {
                val box = page.boundsForRange(offset, offset + 1).single()
                assertTrue(box.center.x > page.boundsForRange(offset - 1, offset).single().center.x,
                    "LTR 内嵌片段视觉顺序应从左向右：$offset ${box.center.x}")
            }
            val index = ChapterCfiIndex(chapter)
            assertNotNull(index.resolve(assertNotNull(page.hitTest(page.boundsForRange(latin, latin + 1).single().center, index)?.cfi)))
        }
    }

    @Test
    fun `竖排 publication 内联图片保持实际宽度且真实像素可见来源命中共用几何`() {
        val bytes = syntheticTrueTypeFont()
        val probe = androidx.compose.ui.text.font.FontFamily(
            androidx.compose.ui.text.platform.Font("Probe", bytes,
                androidx.compose.ui.text.font.FontWeight.Normal, androidx.compose.ui.text.font.FontStyle.Normal),
        )
        val css = "*{margin:0;padding:0;font-family:Probe;font-size:20px;line-height:30px}" +
            "p{writing-mode:vertical-rl;height:60px}"
        val body = "<p>甲<img src='a.png' style='width:36px;height:12px'/>" +
            "甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲" +
            "<img src='b.png' style='width:14px;height:8px'/>甲甲甲甲甲甲甲甲甲甲</p>"
        val red = solidBitmap(36, 12, Color.Red)
        val blue = solidBitmap(14, 8, Color.Blue)
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter, baseLineHeight = null), 90, 200, measurer,
                fontFamilyFor = { probe }, trimTextEdges = false, checkCancellation = {},
                layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { path -> if (path.endsWith("a.png")) red else blue })
            val expected = "甲\uFFFC" + "甲".repeat(20) + "\uFFFC" + "甲".repeat(10)
            assertTrue(pages.size > 1)
            assertPageSources(chapter, pages, expected, 90, 200)
            val images = pages.flatMap { it.images }
            assertEquals(2, images.size)
            assertEquals(listOf(36f, 14f), images.map { it.rect.width }.sortedDescending())
            assertEquals(listOf(12f, 8f), images.map { it.rect.height }.sortedDescending())
            val colors = mapOf(36f to Color.Red.toArgb(), 14f to Color.Blue.toArgb())
            for (page in pages) {
                val bitmap = paintDisplayBoxPage(page)
                for (image in page.images) {
                    assertTrue(image.rect.left >= -0.01f && image.rect.right <= 90.01f, image.rect.toString())
                    val visible = image.rect.intersect(Rect(0f, 0f, 90f, 200f))
                    assertTrue(visible.width > 0f && visible.height > 0f)
                    assertEquals(listOf(image.rect), page.boundsForRange(image.anchorOffset, image.anchorOffset + 1))
                    val hit = assertNotNull(page.hitTest(image.rect.center, ChapterCfiIndex(chapter)))
                    assertEquals(image.cfi, hit.cfi)
                    assertEquals(colors.getValue(image.rect.width),
                        bitmap.getRGB(image.rect.center.x.toInt(), image.rect.center.y.toInt()))
                }
            }
            val cfi = ChapterCfiIndex(chapter)
            val glyphPageAndRanges = pages.mapIndexed { pageIndex, page ->
                pageIndex to page.lines.flatMap { line -> line.verticalGlyphs.map { it.layoutStart until it.layoutEnd } }
            }
            for ((pageIndex, ranges) in glyphPageAndRanges) {
                val page = pages[pageIndex]
                for (range in ranges) {
                    val boxes = page.boundsForRange(range.first, range.last + 1)
                    assertTrue(boxes.isNotEmpty())
                    val hit = assertNotNull(page.hitTest(boxes.first().center, cfi))
                    assertTrue(hit.offset in range)
                    assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
                }
            }
        }
    }

    @Test
    fun `横排注音跨行跨页只首行绘制且正文分页基线与逐字符来源不偏移`() {
        val base = "甲乙丙丁戊己庚辛壬癸".repeat(2)
        val css = "*{margin:0;padding:0;font-family:monospace;font-size:20px;line-height:30px}" +
            "p{width:90px} rt{font-size:10px;line-height:12px}"
        withEpubBook(progressBookEntries(listOf("<p><ruby>$base<rt>注音文字</rt></ruby></p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            val pages = paginateChapter(chapter, styled, 90, 60, measurer, trimTextEdges = false)
            assertPageSources(chapter, pages, base, 90, 60)
            assertTrue(pages.size >= 2)
            val rubies = pages.withIndex().flatMap { (pageIndex, page) ->
                page.rubies.map { Triple(pageIndex, page, it) }
            }
            assertEquals(1, rubies.size)
            val (pageIndex, page, ruby) = rubies.single()
            val host = page.lines[ruby.lineIndex]
            assertTrue(ruby.baseStart >= host.layoutStart && ruby.baseEnd <= host.layoutEnd)
            val hostText = host.textLayout.layoutInput.text.text
            assertEquals(base.substring(ruby.baseStart, ruby.baseEnd),
                hostText.substring(ruby.baseStart, ruby.baseEnd))
            assertEquals("注音文字", ruby.layout.layoutInput.text.text)
            assertTrue(ruby.origin.x >= host.rect.left - 0.01f && ruby.origin.x <= host.rect.right + 0.01f,
                "注音原点应落在首行基文范围 ${ruby.origin} ${host.rect}")
            assertTrue(pageIndex == 0)
        }
        withEpubBook(progressBookEntries(listOf("<p>$base</p>"), css)) { plainBook ->
            val plainChapter = plainBook.loadChapter(0)
            val plain = paginateChapter(plainChapter, styleChapter(plainChapter, baseLineHeight = null),
                90, 60, measurer, trimTextEdges = false)
            withEpubBook(progressBookEntries(listOf("<p><ruby>$base<rt>注音文字</rt></ruby></p>"), css)) { rubyBook ->
                val rubyChapter = rubyBook.loadChapter(0)
                val rubyPages = paginateChapter(rubyChapter, styleChapter(rubyChapter, baseLineHeight = null),
                    90, 60, measurer, trimTextEdges = false)
                assertEquals(plain.map { it.firstOffset to it.endOffset }, rubyPages.map { it.firstOffset to it.endOffset })
                assertEquals(plain.flatMap { it.lines }.map { it.rect to it.baseline },
                    rubyPages.flatMap { it.lines }.map { it.rect to it.baseline })
            }
        }
    }

    @Test
    fun `竖排注音跨列保留首列宿主与所有字形来源命中选区`() {
        val base = "甲乙丙丁戊己庚辛壬癸".repeat(2)
        val css = "*{margin:0;padding:0;font-family:monospace;font-size:20px;line-height:30px}" +
            "p{writing-mode:vertical-rl;height:60px} rt{font-size:10px}"
        withEpubBook(progressBookEntries(listOf("<p><ruby>$base<rt>注音</rt></ruby></p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 90, 160, measurer)
            assertTrue(pages.size > 1)
            assertPageSources(chapter, pages, base, 90, 160)
            val rubies = pages.flatMap { page -> page.lines.flatMap { line -> line.verticalRubies.map { line to it } } }
            assertEquals(1, rubies.size)
            val (host, ruby) = rubies.single()
            assertEquals(0, ruby.baseStart)
            val glyphText = ruby.glyphs.joinToString("") { it.layout.layoutInput.text.text }
            assertEquals("注音", glyphText)
            assertEquals(listOf(0f, 0f), ruby.glyphs.map { it.rotationDegrees })
            val expectedX = if (ruby.style?.rubyPosition == dev.composeepub.demo.css.CssRubyPosition.Under) {
                host.rect.left
            } else host.rect.right
            assertTrue(ruby.glyphs.all { kotlin.math.abs(it.rect.center.x - expectedX) < 0.01f })
            val bases = host.verticalGlyphs.filter { it.layoutStart >= ruby.baseStart && it.layoutEnd <= ruby.baseEnd }
            assertTrue(bases.isNotEmpty())
            val center = (bases.first().rect.top + bases.last().rect.bottom) / 2f
            val rubyCenter = (ruby.glyphs.first().rect.top + ruby.glyphs.last().rect.bottom) / 2f
            assertEquals(center, rubyCenter, 0.01f)
        }
    }

    @Test
    fun `混合字体分片投影与后备字体基线保留逐字符UTF16来源`() {
        val first = syntheticTrueTypeFont()
        val second = first.copyOf().also { it[755] = 'Q'.code.toByte() }
        val css = "@font-face{font-family:MixedBook;src:url(a.ttf);unicode-range:U+41}" +
            "@font-face{font-family:MixedBook;src:url(b.ttf);unicode-range:U+7532}" +
            "*{margin:0;padding:0} p{font-family:MixedBook,monospace;font-size:20px;line-height:30px}"
        val entries = progressBookEntries(listOf("<p>A甲A😀甲</p>"), css).toMutableMap()
        entries["OPS/a.ttf"] = first
        entries["OPS/b.ttf"] = second
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='fa' href='a.ttf' media-type='font/ttf'/>" +
                "<item id='fb' href='b.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
            val platform = desktopReaderFontPlatform()
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, 180, 120,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                    trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication)
                val text = "A甲A😀甲"
                assertPageSources(chapter, pages, text, 180, 120)
                val line = pages.single().lines.single()
                val spans = line.textLayout.layoutInput.text.spanStyles
                fun familyAt(offset: Int) = spans.lastOrNull { offset in it.start until it.end }?.item?.fontFamily
                assertNotNull(familyAt(0))
                assertNotNull(familyAt(1))
                assertNotEquals(familyAt(0), familyAt(1))
                assertEquals(familyAt(0), familyAt(2))
                assertEquals(familyAt(1), familyAt(5))
                val row = line.textLayout.getLineForOffset(line.layoutStart)
                assertEquals(line.baseline, line.textLayout.getLineBaseline(row) + line.layoutOrigin.y, 0.01f)
                assertTrue(line.baseline > line.rect.top && line.baseline < line.rect.bottom)
                val slice = pages.single().textSlices.first { it.layout === line.textLayout && it.origin == line.layoutOrigin }
                assertEquals(line.layoutOrigin, slice.origin)
                val bitmap = paintDisplayBoxPage(pages.single())
                var ink = 0
                for (y in line.rect.top.toInt() until line.rect.bottom.toInt()) {
                    for (x in line.rect.left.toInt() until line.rect.right.toInt()) {
                        if (bitmap.getRGB(x, y) != Color.White.toArgb()) ink++
                    }
                }
                assertTrue(ink > 0)
                assertEquals(2, lease.sourceBytes.size)
            } finally {
                lease.close()
                fonts.close()
            }
        }
    }

    @Test
    fun `通用字簇结束偏移覆盖空串组合簇与ZWJ序列`() {
        assertEquals(emptyList(), graphemeClusterEnds(""))
        assertEquals(listOf(2, 4), graphemeClusterEnds("A\u0301𠀀"))
        assertEquals(listOf(11, 12), graphemeClusterEnds("👨‍👩‍👧‍👦A"))
    }

    private fun assertPageSources(
        chapter: EpubChapter, pages: List<ReaderPage>, expected: String, width: Int, height: Int,
        allowTrailingWhitespace: Boolean = false,
    ) {
        assertEquals(expected, pages.joinToString("") { it.sourceText })
        val cfi = ChapterCfiIndex(chapter)
        val index = ChapterPageIndex(chapter, pages)
        var nextOffset = 0
        for ((pageIndex, page) in pages.withIndex()) {
            assertEquals(nextOffset, page.firstOffset)
            nextOffset = page.endOffset
            for (line in page.lines) {
                assertTrue(line.rect.left >= -0.01f && line.rect.right <= width + 0.01f, line.rect.toString())
                assertTrue(line.rect.top >= -0.01f && line.rect.bottom <= height + 0.01f, line.rect.toString())
                for (run in line.sourceRuns) {
                    for (source in run.firstOffset until run.endOffset) {
                        val boxes = page.boundsForRange(source, source + 1)
                        if (boxes.isEmpty()) {
                            assertTrue(allowTrailingWhitespace && expected[source] == ' ' &&
                                source == line.endOffset - 1 && !line.hardBreak,
                                "缺少原文框 source=$source line=${line.firstOffset}..${line.endOffset}")
                            val point = assertNotNull(cfi.pointAt(run.domPath, run.domStart + source - run.firstOffset))
                            assertEquals(pageIndex, index.pageForCfi(point))
                            continue
                        }
                        for (box in boxes) {
                            assertTrue(box.width > 0f && box.height > 0f, "空框 source=$source box=$box")
                            assertTrue(box.left >= -0.01f && box.right <= width + 0.01f &&
                                box.top >= -0.01f && box.bottom <= height + 0.01f, "越界 source=$source box=$box")
                            val hit = assertNotNull(page.hitTest(box.center, cfi), "缺少命中 source=$source box=$box")
                            val expectedOffset = if (source > 0 && expected[source].isLowSurrogate() &&
                                expected[source - 1].isHighSurrogate()
                            ) source - 1 else source
                            assertEquals(expectedOffset, hit.offset, "命中偏移 source=$source")
                            assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
                            val point = assertNotNull(cfi.pointAt(run.domPath, run.domStart + source - run.firstOffset))
                            assertEquals(pageIndex, index.pageForCfi(point))
                        }
                    }
                }
            }
        }
        assertEquals(expected.length, nextOffset)
    }

    private fun solidBitmap(width: Int, height: Int, color: Color): ImageBitmap =
        ImageBitmap(width, height).also { bitmap ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, Canvas(bitmap),
                Size(width.toFloat(), height.toFloat())) { drawRect(color) }
        }
}
