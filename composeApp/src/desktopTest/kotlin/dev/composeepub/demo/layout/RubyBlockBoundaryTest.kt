package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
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

/** 由固定 Flutter 正式章节入口确认的块边界口径；不扩展多层 ruby 或块级 rt 语义。 */
class RubyBlockBoundaryTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,p,div {margin:0;padding:0} p {font:20px monospace;line-height:40px} " +
        "rt,rtc {font-size:10px} .before {color:#00bb55} .after {color:#ff0000}"

    @Test
    fun 左浮动首字绕排结束后首行注音仍避让上一行() {
        val body = "<p>甲乙丙丁<br/>戊己庚辛<br/>壬癸<ruby>子<rt>zǐ</rt></ruby>丑</p>"
        val style = "p{line-height:24px}p:first-letter{float:left;font-size:40px;line-height:1}"
        fixture(body, extraCss = style) { _, pages, _ ->
            val page = pages.single()
            assertEquals(listOf("子"), bases(pages))
            val index = page.rubies.single().lineIndex
            val previous = page.lines[index - 1]
            val current = page.lines[index]
            assertTrue(previous.rect.left > 0f)
            assertEquals(0f, current.rect.left, .01f)
            assertTrue(current.rect.height > previous.rect.height)
        }
    }

    @Test
    fun `块级rb前后注音独立组装且基文原文来源不丢失`() {
        fixture(boundaryBody()) { chapter, pages, coordinates ->
            assertEquals("ABBCCDDE", pages.joinToString("") { it.sourceText })
            assertEquals(coordinates.text, pages.joinToString("") { it.sourceText })
            assertEquals(listOf("note", "tail"), notes(pages))
            assertEquals(listOf("BB", "DD"), bases(pages))
            assertEquals(listOf(Color(0xff00bb55), Color.Red), pages.flatMap { it.rubies }.map { it.layout.layoutInput.style.color })
            assertSources(chapter, pages)
        }
    }

    @Test
    fun `边界前已捕获注音不流向后段且末尾块不创建空宿主`() {
        for ((body, expected) in listOf(
            "<p><ruby>AA<rt>before</rt><rb style='display:block'>BB</rb>CC</ruby></p>" to listOf("before"),
            "<p><ruby>AA<rb style='display:block'>BB</rb>CC<rt>after</rt></ruby></p>" to listOf("after"),
            "<p><ruby>AA<rt>before</rt><rb style='display:block'>BB</rb></ruby></p>" to listOf("before"),
            "<p><ruby><rb style='display:block'>BB</rb>CC<rt>after</rt></ruby></p>" to listOf("after"),
        )) fixture(body) { chapter, pages, _ ->
            assertEquals(expected, notes(pages))
            assertTrue(pages.flatMap { it.rubies }.all { it.baseStart < it.baseEnd })
            assertSources(chapter, pages)
        }
    }

    @Test
    fun `rtc按整体连接rp不进正文且补充平面基文按UTF16定位`() {
        fixture("<p>前<ruby>𠮷<rp>(</rp><rtc><rt>one</rt><rt>two</rt></rtc><rp>)</rp>" +
            "<rb style='display:block'>中</rb>😀後<rt>tail</rt></ruby>末</p>") { chapter, pages, coordinates ->
            assertEquals("前𠮷中😀後末", coordinates.text)
            assertEquals(coordinates.text, pages.joinToString("") { it.sourceText })
            assertEquals(listOf("onetwo", "tail"), notes(pages))
            assertEquals(listOf("𠮷", "😀後"), bases(pages))
            assertSources(chapter, pages)
        }
    }

    @Test
    fun `块边界两侧跨行跨页各自只在起始宿主绘制一次`() {
        val first = "山川寒雪".repeat(20)
        val last = "石階前後".repeat(20)
        val body = "<p><ruby>$first<rt>before</rt><rb style='display:block'>中</rb>$last<rt>after</rt></ruby></p>"
        fixture(body, 100, 80) { chapter, pages, coordinates ->
            assertTrue(pages.size > 4)
            assertEquals(first + "中" + last, coordinates.text)
            assertEquals(coordinates.text, pages.joinToString("") { it.sourceText })
            assertEquals(listOf("before", "after"), notes(pages))
            val plain = mutableListOf<ReaderPage>()
            fixture("<p>$first<rb style='display:block'>中</rb>$last</p>", 100, 80) { _, other, _ -> plain += other }
            assertEquals(plain.map { it.firstOffset to it.endOffset }, pages.map { it.firstOffset to it.endOffset })
            assertEquals(plain.flatMap { it.lines }.map { it.rect }, pages.flatMap { it.lines }.map { it.rect })
            assertSources(chapter, pages)
        }
    }

    @Test
    fun `背景边框与两侧注音实际绘制且正文命中几何不改变`() {
        fixture(boundaryBody(), extraCss = "p {padding-top:25px} rb {background:#123456;border:2px solid #345678}") { chapter, pages, _ ->
            assertEquals(listOf("note", "tail"), notes(pages))
            val colors = pixelColors(pages.single())
            // 系统字体的小号轮廓可能全是抗锯齿像素；按作者颜色通道辨认真实墨迹。
            assertTrue(colors.any { (it shr 8 and 255) > (it shr 16 and 255) && (it shr 8 and 255) > (it and 255) })
            assertTrue(colors.any { (it shr 16 and 255) > (it shr 8 and 255) && (it shr 16 and 255) > (it and 255) })
            for (color in listOf(0xff123456.toInt(), 0xff345678.toInt())) {
                assertTrue(color in colors, "实际页面缺少颜色 ${color.toUInt().toString(16)}")
            }
            assertSources(chapter, pages)
        }
    }

    @Test
    fun `竖排列内块边界续接同一原文并只在每段首列绘注音`() {
        fixture(boundaryBody(), 240, 200, "p {writing-mode:vertical-rl}") { chapter, pages, coordinates ->
            assertEquals("ABBCCDDE", coordinates.text)
            val rubies = pages.flatMap { it.lines }.flatMap { it.verticalRubies }
            assertEquals(listOf("note", "tail"), rubies.map { ruby -> ruby.glyphs.joinToString("") { it.layout.layoutInput.text.text } })
            assertEquals(coordinates.text, pages.joinToString("") { it.sourceText })
            assertSources(chapter, pages)
        }
    }

    @Test
    fun `稳定页发布不重复注音且取消后可重新完整分页`() {
        val body = "<div style='break-inside:avoid'>" + boundaryBody().repeat(8) + "</div>"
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
            assertEquals(List(8) { listOf("note", "tail") }.flatten(), notes(pages))
            pages.indices.forEach { assertSame(pages[it], delivered[it]) }
            snapshots.forEach { assertEquals(pages.take(it.size).map(::snapshot), it) }
            var partial = 0
            val cancellation = CancellationException("停止块边界注音构流")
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

    private fun boundaryBody() = "<p>A<ruby>BB<rt class='before'>note</rt>" +
        "<rb style='display:block'>CC</rb>DD<rt class='after'>tail</rt></ruby>E</p>"

    private fun notes(pages: List<ReaderPage>) = pages.flatMap { it.rubies }.map { it.layout.layoutInput.text.text }

    private fun bases(pages: List<ReaderPage>) = pages.flatMap { page -> page.rubies.map {
        page.lines[it.lineIndex].textLayout.layoutInput.text.text.substring(it.baseStart, it.baseEnd)
    } }

    private fun snapshot(page: ReaderPage): List<Any> = listOf(page.sourceText, page.firstOffset, page.endOffset,
        page.rubies.map { listOf(it.origin, it.baseStart, it.baseEnd, it.lineIndex, it.layout.layoutInput.text.text) })

    private fun assertSources(chapter: EpubChapter, pages: List<ReaderPage>) {
        val index = ChapterCfiIndex(chapter)
        val text = pages.joinToString("") { it.sourceText }
        for (page in pages) {
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            for (line in page.lines) for (run in line.sourceRuns) {
                assertEquals(text.substring(run.firstOffset, run.endOffset),
                    line.textLayout.layoutInput.text.text.substring(run.layoutStart, run.layoutEnd))
                assertNotNull(index.resolve(assertNotNull(index.pointAt(run.domPath, run.domStart))))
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
