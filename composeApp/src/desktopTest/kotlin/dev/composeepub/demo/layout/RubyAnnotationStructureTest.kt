package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 固定 Flutter 正式 EPUB 入口确认的聚合语义；不要求多层注音或新增排版能力。 */
class RubyAnnotationStructureTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,p,div {margin:0;padding:0} p {font:20px monospace;line-height:40px} " +
        "rt,rtc,.promoted {font-size:10px} .first {font-size:9px;color:red} .last {font-size:12px;color:blue}"

    @Test
    fun `孤立rt累积至下一ruby并采用首个非空样式及rtc整体文本`() {
        fixture("<p>A<rt class='first'> lead </rt><rt> </rt><rtc><rt>two</rt><rt>three</rt></rtc>" +
            "<rp>(</rp><ruby>BB<rt class='last'>note</rt></ruby>C</p>") { chapter, pages, coordinates ->
            assertEquals("ABBC", coordinates.text)
            assertEquals(listOf("lead twothree note"), notes(pages))
            val ruby = pages.single().rubies.single()
            assertEquals(9.sp, ruby.layout.layoutInput.style.fontSize)
            assertEquals(Color.Red, ruby.layout.layoutInput.style.color)
            assertEquals(listOf("BB"), bases(pages))
            assertSources(chapter, pages, coordinates)
        }
        fixture("<p>A<rt>lost</rt><ruby><rt>empty</rt></ruby><ruby>BB<rt>note</rt></ruby>C</p>") { _, pages, _ ->
            assertEquals(listOf("note"), notes(pages))
        }
    }

    @Test
    fun `孤立rt跨提升块保留但独立子块的注音缓冲互不泄漏`() {
        fixture("<p>A<rt>orphan</rt><span style='display:block'>X<rt>local</rt>" +
            "<ruby>YY<rt>inside</rt></ruby></span><ruby>BB<rt>note</rt></ruby>C</p>") { chapter, pages, coordinates ->
            assertEquals("AXYYBBC", coordinates.text)
            assertEquals(listOf("local inside", "orphan note"), notes(pages))
            assertEquals(listOf("YY", "BB"), bases(pages))
            assertSources(chapter, pages, coordinates)
        }
        fixture("<div><p>A<rt>orphan</rt></p><p><ruby>BB<rt>note</rt></ruby>C</p></div>") { _, pages, _ ->
            assertEquals(listOf("note"), notes(pages))
        }
    }

    @Test
    fun `块级rt及rtc和rp先成为正文块再恢复外层ruby后段`() {
        val cases = listOf(
            Triple("<p>A<ruby>BB<rt style='display:block'>note</rt>CC<rt>tail</rt></ruby>D</p>",
                "ABBnoteCCD", listOf("tail")),
            Triple("<p>A<ruby>BB<rtc style='display:block'>text<rt>hiddenNote</rt></rtc>CC<rt>tail</rt></ruby>D</p>",
                "ABBtextCCD", listOf("tail")),
            Triple("<p>A<ruby>BB<rp style='display:block'>(</rp><rt>note</rt><rp>)</rp></ruby>C</p>",
                "ABB(C", emptyList()),
            Triple("<p>A<ruby>BB<rt>before</rt><rp style='display:block'>(</rp>CC<rt>after</rt></ruby>D</p>",
                "ABB(CCD", listOf("before", "after")),
        )
        for ((body, text, expected) in cases) fixture(body) { chapter, pages, coordinates ->
            assertEquals(text, coordinates.text)
            assertEquals(text, pages.joinToString("") { it.sourceText })
            assertEquals(expected, notes(pages))
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `隐藏后代不入注音且提升正文代理对原文来源CFI和选区一致`() {
        fixture(mixedBody()) { chapter, pages, coordinates ->
            assertEquals("前𠮷😀中後[尾末", coordinates.text)
            assertEquals(10, coordinates.text.length)
            assertEquals(listOf("lead one", "twothree", "last"), notes(pages))
            assertEquals(listOf("𠮷", "後", "尾"), bases(pages))
            assertSources(chapter, pages, coordinates)
        }
        fixture("<p>A<rt style='display:none'>lost</rt><rt>first<span style='display:none'>skip</span>one</rt>" +
            "<rtc><rt>two</rt><rt>three</rt></rtc><ruby>BB<rt>note</rt><rp>(</rp></ruby>C</p>") { chapter, pages, coordinates ->
            assertEquals(listOf("firstone twothree note"), notes(pages))
            assertEquals("ABBC", coordinates.text)
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `提升块两侧跨行跨页注音仅首宿主绘制并保持无注音的正文分页`() {
        val first = "山川寒雪".repeat(20)
        val last = "石階前後".repeat(20)
        val body = "<p><rt>lead</rt><ruby>$first<rt>before</rt><rt style='display:block'>中</rt>$last<rt>after</rt></ruby></p>"
        fixture(body, 100, 80) { chapter, pages, coordinates ->
            assertTrue(pages.size > 4)
            assertEquals(first + "中" + last, coordinates.text)
            assertEquals(listOf("lead before", "after"), notes(pages))
            fixture("<p>$first<span class='promoted' style='display:block'>中</span>$last</p>", 100, 80) { _, plain, _ ->
                assertEquals(plain.map { it.firstOffset to it.endOffset }, pages.map { it.firstOffset to it.endOffset })
                assertEquals(plain.flatMap { it.lines }.map { it.rect }, pages.flatMap { it.lines }.map { it.rect })
            }
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `块级注音标签以正文实际绘制且前后注音保留作者颜色`() {
        val body = "<p><rt class='first'>lead</rt><ruby>AA<rt style='display:block;color:#00bb55'>HHH</rt>" +
            "BB<rt class='last'>tail</rt><rp style='display:block;color:red;background:#123456;border:1px solid #345678'>III</rp>" +
            "CC<rt class='last'>end</rt></ruby></p>"
        fixture(body, 240, 400, "p {padding-top:30px}") { chapter, pages, coordinates ->
            assertEquals("AAHHHBBIIICC", coordinates.text)
            assertEquals(listOf("lead", "tail", "end"), notes(pages))
            val colors = pixelColors(pages.single())
            assertTrue(colors.any { (it shr 8 and 255) > (it shr 16 and 255) && (it shr 8 and 255) > (it and 255) })
            assertTrue(colors.any { (it shr 16 and 255) > (it shr 8 and 255) && (it shr 16 and 255) > (it and 255) })
            assertTrue(colors.any { (it and 255) > (it shr 16 and 255) && (it and 255) > (it shr 8 and 255) })
            for (color in listOf(0xff123456.toInt(), 0xff345678.toInt())) assertTrue(color in colors)
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `竖排提升正文及孤立注音沿用UTF16来源和首列宿主`() {
        fixture(mixedBody(), 240, 200, "p {writing-mode:vertical-rl}") { chapter, pages, coordinates ->
            assertEquals("前𠮷😀中後[尾末", coordinates.text)
            val rubies = pages.flatMap { it.lines }.flatMap { it.verticalRubies }
            assertEquals(listOf("lead one", "twothree", "last"), rubies.map { ruby ->
                ruby.glyphs.joinToString("") { it.layout.layoutInput.text.text }
            })
            assertEquals(3, rubies.size)
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `单元格既有行内构流的块级注音正文与独立坐标同步`() {
        fixture("<table><tr><td>前<ruby>𠮷<rt style='display:block'>😀中</rt>後" +
            "<rp style='display:block'>[</rp>尾<rt>note</rt></ruby>末</td></tr></table>",
            extraCss = "td {font:20px monospace;line-height:40px}") { chapter, pages, coordinates ->
            // 冻结正式 cell.layout.text 以硬换行分段；不据 KMP 当前拼接结果制定 expected。
            assertEquals("前𠮷\n😀中\n後\n[\n尾末", coordinates.text)
            assertSources(chapter, pages, coordinates)
        }
    }

    @Test
    fun `稳定页前缀不回写且中途取消后可重新完整构流`() {
        val body = "<div style='break-inside:avoid'>" + mixedBody().repeat(8) + "</div>"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            val delivered = mutableListOf<ReaderPage>()
            val snapshots = mutableListOf<List<List<Any>>>()
            var work = 0
            val pages = paginateChapterWithCancellation(chapter, styled, 150, 100, measurer, trimTextEdges = false,
                checkCancellation = { work++ }, onStablePages = { added, _ ->
                    delivered += added
                    snapshots += delivered.map(::snapshot)
                })
            assertEquals(List(8) { listOf("lead one", "twothree", "last") }.flatten(), notes(pages))
            assertEquals("前𠮷😀中後[尾末".repeat(8), pages.joinToString("") { it.sourceText })
            pages.indices.forEach { assertSame(pages[it], delivered[it]) }
            snapshots.forEach { assertEquals(pages.take(it.size).map(::snapshot), it) }
            var partial = 0
            val cancellation = CancellationException("停止注音结构构流")
            val actual = assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(chapter, styled, 150, 100, measurer,
                    checkCancellation = { if (++partial >= work / 2) throw cancellation })
            }
            assertSame(cancellation, actual)
            assertTrue(partial in 1 until work)
            val again = paginateChapter(chapter, styled, 150, 100, measurer, trimTextEdges = false)
            assertEquals(pages.map(::snapshot), again.map(::snapshot))
        }
    }

    private fun mixedBody() = "<p>前<rt class='first'>lead</rt><ruby>𠮷<rt>one</rt>" +
        "<rt style='display:block'>😀<span style='display:none'>hide</span>中</rt>後" +
        "<rtc><rt>two</rt><rt>three</rt></rtc><rp style='display:block'>[</rp>尾<rt>last</rt></ruby>末</p>"

    private fun notes(pages: List<ReaderPage>) = pages.flatMap { it.rubies }.map { it.layout.layoutInput.text.text }

    private fun bases(pages: List<ReaderPage>) = pages.flatMap { page -> page.rubies.map {
        page.lines[it.lineIndex].textLayout.layoutInput.text.text.substring(it.baseStart, it.baseEnd)
    } }

    private fun snapshot(page: ReaderPage): List<Any> = listOf(page.sourceText, page.firstOffset, page.endOffset,
        page.firstCfi.orEmpty(), page.endCfi.orEmpty(), page.lines.map { listOf(it.rect, it.sourceRuns) },
        page.rubies.map { listOf(it.origin, it.baseStart, it.baseEnd, it.lineIndex, it.layout.layoutInput.text.text) })

    private fun assertSources(chapter: EpubChapter, pages: List<ReaderPage>, coordinates: ChapterTextCoordinates) {
        val index = ChapterCfiIndex(chapter)
        val text = pages.joinToString("") { it.sourceText }
        assertEquals(coordinates.text, text)
        assertEquals(0, pages.first().firstOffset)
        assertEquals(text.length, pages.last().endOffset)
        pages.zipWithNext().forEach { (a, b) -> assertEquals(a.endOffset, b.firstOffset) }
        for (page in pages) {
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            for (line in page.lines) for (run in line.sourceRuns) {
                assertEquals(text.substring(run.firstOffset, run.endOffset),
                    line.textLayout.layoutInput.text.text.substring(run.layoutStart, run.layoutEnd))
                val cfi = assertNotNull(index.pointAt(run.domPath, run.domStart))
                val point = assertNotNull(index.resolve(cfi))
                assertEquals(run.domPath, point.sourcePath)
                assertEquals(run.domStart, point.offset)
                assertEquals(run.firstOffset.toDouble() / text.length, assertNotNull(coordinates.ratioForCfi(cfi)), 1e-9)
            }
            for (offset in page.firstOffset until page.endOffset) {
                val rect = page.boundsForRange(offset, offset + 1).singleOrNull() ?: continue
                val hit = assertNotNull(page.hitTest(rect.center, index))
                val expected = if (offset > 0 && text[offset].isLowSurrogate() && text[offset - 1].isHighSurrogate()) offset - 1 else offset
                assertEquals(expected, hit.offset)
                assertNotNull(index.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    private fun pixelColors(page: ReaderPage): Set<Int> = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.Black, Color.White))
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            drawRect(paint.palette.background)
            drawReaderPage(page, paint)
        }
        surface.makeImageSnapshot().use { image ->
            val pixels = assertNotNull(image.peekPixels())
            buildSet { for (y in 0 until image.height) for (x in 0 until image.width) add(pixels.getColor(x, y)) }
        }
    }

    private fun fixture(body: String, width: Int = 240, height: Int = 200, extraCss: String = "",
        test: (EpubChapter, List<ReaderPage>, ChapterTextCoordinates) -> Unit,
    ) = withEpubBook(progressBookEntries(listOf(body), css + extraCss)) { book ->
        val chapter = book.loadChapter(0)
        val styled = styleChapter(chapter, baseLineHeight = null)
        test(chapter, paginateChapter(chapter, styled, width, height, measurer, trimTextEdges = false), ChapterTextCoordinates(chapter, styled))
    }
}
