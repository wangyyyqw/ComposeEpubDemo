package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import java.util.Base64
import kotlinx.coroutines.CancellationException
import org.jetbrains.skia.Image
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 新预期先由固定正式 Flutter 十三例实测确认；所有场景均打开自带真实 ZIP。 */
class NestedRubyProductTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val green = Color(0xFF00BB55)
    private val css = "html,body,p,div,table,td,th{margin:0;padding:0}body,p,div,td{font-family:monospace;font-size:20px;line-height:40px}p{padding-top:30px}rt,rtc{font-size:10px;color:#00bb55}.inner{color:#00bb55}.outer{color:#ff0000}.last{color:#0000ff}"

    @Test
    fun `单层control不变且两层各自基文范围顺序样式及自然坐标真实保留`() {
        fixture("<p>前<ruby>𠮷山<rt class='outer'>control</rt></ruby>後</p>", "前𠮷山後") { _, pages, _ ->
            notes(pages, listOf(Note("𠮷山", "control", 1, 4, Color.Red)))
        }
        fixture("<p><ruby>AA<ruby>BB<rt class='inner'>in</rt></ruby><rt class='outer'>out</rt></ruby></p>", "AABB") { _, pages, _ ->
            notes(pages, listOf(Note("BB", "in", 2, 4, green), Note("AABB", "out", 0, 4, Color.Red)))
        }
    }

    @Test
    fun `前缀注音由内层先消费并保留首样式而外层只取后续串`() {
        fixture("<p><ruby>AA<rt class='outer'>first</rt><ruby>BB<rt class='inner'>in</rt></ruby><rt class='last'>last</rt></ruby></p>", "AABB") { _, pages, _ ->
            notes(pages, listOf(Note("BB", "first in", 2, 4, Color.Red), Note("AABB", "last", 0, 4, Color.Blue)))
        }
    }

    @Test
    fun `相邻嵌套收口不串注音且UTF16代理对保留真实DOM来源`() {
        fixture("<p><ruby>A<ruby>𠮷<rt class='inner'>one</rt></ruby><rt class='outer'>out1</rt></ruby><ruby>B<ruby>😀<rt class='inner'>two</rt></ruby><rt class='last'>out2</rt></ruby></p>", "A𠮷B😀") { _, pages, _ ->
            notes(pages, listOf(Note("𠮷", "one", 1, 3, green), Note("A𠮷", "out1", 0, 3, Color.Red),
                Note("😀", "two", 4, 6, green), Note("B😀", "out2", 3, 6, Color.Blue)))
        }
    }

    @Test
    fun `空内层也消费暂存串且rp和空rb不进入作者基文`() {
        fixture("<p><ruby>A<rt class='outer'>first</rt><ruby><rt class='inner'>empty</rt></ruby>B<rt class='last'>last</rt></ruby></p>", "AB") { _, pages, _ ->
            notes(pages, listOf(Note("AB", "last", 0, 2, Color.Blue)))
        }
        fixture("<p><ruby>A<ruby><rb></rb><rt class='inner'>discard</rt></ruby><rp>（</rp>𠮷<rt class='outer'>out</rt><rp>）</rp></ruby></p>", "A𠮷") { _, pages, _ ->
            notes(pages, listOf(Note("A𠮷", "out", 0, 3, Color.Red)))
        }
    }

    @Test
    fun `孤立rt先于嵌套时真实归内层消费而不混入正文`() {
        fixture("<p><rt class='outer'>orphan</rt><ruby>A<ruby>𠮷😀<rt class='inner'>in</rt></ruby><rt class='last'>out</rt></ruby></p>", "A𠮷😀") { _, pages, _ ->
            notes(pages, listOf(Note("𠮷😀", "orphan in", 1, 5, Color.Red), Note("A𠮷😀", "out", 0, 5, Color.Blue)))
        }
    }

    @Test
    fun `块边界按内到外收口重开而子块缓冲保持独立`() {
        fixture("<div><ruby>A<ruby>BB<rt class='inner'>in</rt><span style='display:block'><ruby>中<rt class='last'>block</rt></ruby></span>CC<rt class='inner'>tail</rt></ruby>D<rt class='outer'>out</rt></ruby></div>", "ABB中CCD",
            extraCss = "div{padding-top:30px}", size = Size(240f, 300f)) { _, pages, _ ->
            notes(pages, listOf(Note("BB", "in", 1, 3, green), Note("中", "block", 0, 1, Color.Blue),
                Note("CC", "tail", 0, 2, green), Note("CCD", "out", 0, 3, Color.Red)))
        }
    }

    @Test
    fun `嵌套中显式block的rt提升正文并在后段重开真实范围`() {
        fixture("<p><ruby>A<ruby>𠮷<rt style='display:block'>😀中</rt>B<rt class='inner'>in</rt></ruby>C<rt class='outer'>out</rt></ruby></p>", "A𠮷😀中BC", size = Size(240f, 300f)) { _, pages, _ ->
            notes(pages, listOf(Note("B", "in", 0, 1, green), Note("BC", "out", 0, 2, Color.Red)))
        }
    }

    @Test
    fun `表格既有不绘注音合同与图片空原子盒来源均保留`() {
        fixture("<table><tr><td>前<ruby>A<ruby>𠮷😀<rt class='inner'>in</rt></ruby><rt class='outer'>out</rt></ruby>末</td></tr></table>", "前A𠮷😀末") { _, pages, _ ->
            assertTrue(pages.all { it.rubies.isEmpty() })
            assertTrue(pages.flatMap { it.tableLines }.isNotEmpty())
        }
        fixture("<p>前<ruby>A<ruby>𠮷<img src='dot.png' style='width:10px;height:10px'/>😀<rt class='inner'>in</rt></ruby>B<rt class='outer'>out</rt></ruby><span style='display:inline-block;width:12px;height:10px'></span>後</p>", "前A𠮷\uFFFC😀B後") { chapter, pages, _ ->
            notes(pages, listOf(Note("𠮷\uFFFC😀", "in", 2, 7, green), Note("A𠮷\uFFFC😀B", "out", 1, 8, Color.Red)), natural = false)
            val page = pages.single()
            assertEquals(1, page.images.size)
            assertEquals(1, page.inlineBoxes.size)
            val image = page.images.single()
            val hit = assertNotNull(page.hitTest(image.rect.center, ChapterCfiIndex(chapter)))
            assertEquals(image.cfi, hit.cfi)
            assertEquals(4, image.anchorOffset)
            assertTrue(page.boundsForRange(4, 5).isNotEmpty())
        }
    }

    @Test
    fun `跨行跨页只在各自起始宿主绘制且稳定页取消和滚动可复用`() {
        val body = "<p>前<ruby>山<ruby>" + "𠮷😀山".repeat(10) + "<rt class='inner'>long inner</rt></ruby>末<rt class='outer'>long outer</rt></ruby>後</p>"
        fixture(body, "前山" + "𠮷😀山".repeat(10) + "末後", size = Size(120f, 110f)) { chapter, pages, _ ->
            assertTrue(pages.size > 2)
            val rubies = pages.flatMap { it.rubies }
            assertEquals(listOf("long inner", "long outer"), rubies.map { it.layout.layoutInput.text.text })
            assertEquals(listOf(2, 1), rubies.map { it.baseStart })
            assertTrue(pages.drop(1).all { it.rubies.isEmpty() })
            for (ruby in pages.first().rubies) {
                val line = pages.first().lines[ruby.lineIndex]
                assertEquals(line.layoutEnd, ruby.baseEnd)
                natural(line, ruby)
            }
            stableAndCancel(chapter, pages)
        }
    }

    @Test
    fun `固定竖排证据支持内外范围和注音串且不冒充水平对象`() {
        fixture("<p><ruby>A<ruby>山<rt class='inner'>in</rt></ruby>B<rt class='outer'>out</rt></ruby></p>", "A山B",
            extraCss = "p{writing-mode:vertical-rl;padding-top:0}") { _, pages, _ ->
            assertTrue(pages.all { it.rubies.isEmpty() })
            val rubies = pages.flatMap { it.lines }.flatMap { it.verticalRubies }
            assertEquals(listOf(1 to 2, 0 to 3), rubies.map { it.baseStart to it.baseEnd })
            assertEquals(listOf("in", "out"), rubies.map { it.glyphs.joinToString("") { glyph -> glyph.layout.layoutInput.text.text } })
            assertTrue(rubies.all { it.glyphs.all { glyph -> !glyph.rect.isEmpty } })
        }
    }

    private data class Note(val base: String, val text: String, val start: Int, val end: Int, val color: Color)

    private fun notes(pages: List<ReaderPage>, expected: List<Note>, natural: Boolean = true) {
        val actual = pages.flatMap { page -> page.rubies.map { page.lines[it.lineIndex] to it } }
        assertEquals(expected.size, actual.size)
        actual.zip(expected).forEach { (pair, note) ->
            val (line, ruby) = pair
            assertEquals(note.text, ruby.layout.layoutInput.text.text)
            assertEquals(note.start to note.end, ruby.baseStart to ruby.baseEnd)
            assertEquals(note.base, line.textLayout.layoutInput.text.text.substring(ruby.baseStart, ruby.baseEnd))
            assertEquals(note.color, ruby.layout.layoutInput.style.color)
            assertEquals(10.sp, ruby.layout.layoutInput.style.fontSize)
            assertEquals(TextUnit.Unspecified, ruby.layout.layoutInput.style.lineHeight)
            assertTrue(ruby.layout.layoutInput.text.spanStyles.isEmpty())
            if (natural) natural(line, ruby)
        }
    }

    private fun natural(line: ReaderLine, ruby: ReaderRuby) {
        val input = line.textLayout.layoutInput
        val base = measurer.measure(input.text.subSequence(ruby.baseStart, ruby.baseEnd),
            style = input.style.copy(lineHeight = TextUnit.Unspecified), softWrap = false,
            density = input.density, layoutDirection = input.layoutDirection).naturalFontExtents()
        val note = ruby.layout.naturalFontExtents()
        val baseline = line.textLayout.getLineBaseline(line.textLayout.getLineForOffset(line.layoutStart))
        val expectedY = line.layoutOrigin.y + baseline - base.ascent - ruby.layout.lastBaseline - note.descent
        assertEquals(expectedY, ruby.origin.y, 0.5f)
        val boxes = (ruby.baseStart until ruby.baseEnd).map(line.textLayout::getBoundingBox)
        val left = boxes.minOf { it.left }
        val right = boxes.maxOf { it.right }
        assertEquals(left + line.layoutOrigin.x + (right - left - ruby.layout.multiParagraph.width) / 2f, ruby.origin.x, 0.5f)
    }

    private fun stableAndCancel(chapter: EpubChapter, expected: List<ReaderPage>) {
        val styled = styleChapter(chapter, baseLineHeight = null)
        val delivered = mutableListOf<ReaderPage>()
        val snapshots = mutableListOf<List<String>>()
        var work = 0
        val actual = paginateChapterWithCancellation(chapter, styled, 120, 110, measurer, trimTextEdges = false,
            checkCancellation = { work++ }, onStablePages = { added, _ -> delivered += added; snapshots += delivered.map(::snapshot) })
        assertEquals(expected.map(::snapshot), actual.map(::snapshot))
        actual.indices.forEach { assertSame(actual[it], delivered[it]) }
        snapshots.forEach { assertEquals(actual.take(it.size).map(::snapshot), it) }
        val stop = CancellationException("取消嵌套注音准备")
        var checks = 0
        assertSame(stop, assertFailsWith<CancellationException> {
            paginateChapterWithCancellation(chapter, styled, 120, 110, measurer,
                checkCancellation = { if (++checks == work / 2) throw stop })
        })
        assertEquals(expected.map(::snapshot), paginateChapter(chapter, styled, 120, 110, measurer, trimTextEdges = false).map(::snapshot))
        val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, actual)
        val index = ChapterScrollIndex(chapter, scroll)
        for (segment in scroll.segments) for (line in segment.content.lines) {
            assertNotNull(index.positionForCfi(assertNotNull(line.firstCfi), allowNearest = false))
            assertNotNull(index.cfiAt(segment.pageIndex, line.rect.top))
        }
    }

    private fun snapshot(page: ReaderPage): String = listOf(page.sourceText, page.firstOffset, page.endOffset,
        page.firstCfi, page.endCfi, page.lines.map { listOf(it.rect, it.sourceRuns, it.sourceMarkers) },
        page.rubies.map { listOf(it.origin, it.baseStart, it.baseEnd, it.layout.layoutInput.text.text) }).toString()

    private fun sources(chapter: EpubChapter, pages: List<ReaderPage>, coordinates: ChapterTextCoordinates, text: String) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        assertEquals(text, coordinates.text)
        val cfi = ChapterCfiIndex(chapter)
        val index = ChapterPageIndex(chapter, pages)
        pages.zipWithNext().forEach { (a, b) -> assertEquals(a.endOffset, b.firstOffset) }
        for (page in pages) for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
            val raw = chapter.root.at(run.domPath) as EpubText
            assertEquals(raw.text.substring(run.domStart, run.domEnd), text.substring(run.firstOffset, run.endOffset))
            assertEquals(text.substring(run.firstOffset, run.endOffset), line.textLayout.layoutInput.text.text.substring(run.layoutStart, run.layoutEnd))
            val point = assertNotNull(cfi.pointAt(run.domPath, run.domStart))
            assertEquals(DocumentPoint(run.domPath, run.domStart), cfi.resolve(point))
            assertEquals(run.firstOffset.toDouble() / text.length, assertNotNull(coordinates.ratioForCfi(point)), 1e-9)
            val range = assertNotNull(cfi.rangeAt(DocumentPoint(run.domPath, run.domStart), DocumentPoint(run.domPath, run.domEnd)))
            assertTrue(index.boundsForCfiRange(range).isNotEmpty())
            for (offset in run.firstOffset until run.endOffset) {
                if (text[offset].isWhitespace()) continue
                val bounds = page.boundsForRange(offset, offset + 1)
                assertTrue(bounds.isNotEmpty())
                val hit = assertNotNull(page.hitTest(bounds.first().center, cfi))
                val expected = if (text[offset].isLowSurrogate()) offset - 1 else offset
                assertEquals(expected, hit.offset)
                assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    private fun EpubElement.at(path: List<Int>): EpubNode {
        var node: EpubNode = this
        for (index in path) node = (node as EpubElement).children[index]
        return node
    }

    private fun fixture(body: String, text: String, extraCss: String = "", size: Size = Size(240f, 200f),
        test: (EpubChapter, List<ReaderPage>, ChapterTextCoordinates) -> Unit,
    ) {
        val entries = progressBookEntries(listOf(body), css + extraCss).toMutableMap()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id=\"dot\" href=\"dot.png\" media-type=\"image/png\"/></manifest>").encodeToByteArray()
        entries["OPS/dot.png"] = Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGP4DwQACfsD/fteaysAAAAASUVORK5CYII=")
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            val pages = paginateChapter(chapter, styled, size.width.toInt(), size.height.toInt(), measurer,
                trimTextEdges = false, imageFor = { Image.makeFromEncoded(assertNotNull(book.readResource(it))).toComposeImageBitmap() })
            val coordinates = ChapterTextCoordinates(chapter, styled)
            sources(chapter, pages, coordinates, text)
            test(chapter, pages, coordinates)
        }
    }
}
