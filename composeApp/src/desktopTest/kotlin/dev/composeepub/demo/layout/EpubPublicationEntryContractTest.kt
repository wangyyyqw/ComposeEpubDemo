package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.positionLines
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 新正式合同走真实EPUB；旧公开100×100测试与canonical采集入口保持原样。 */
class EpubPublicationEntryContractTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,p,div,figure{margin:0;padding:0}body{font-size:16px;line-height:20px}"

    @Test
    fun `正式竖排页面根忽略body纵向margin但RawViewport与CFI保持原状`() = withChapter(
        "<h1>题</h1><p>正文</p>",
        "html,body{writing-mode:vertical-rl}body{margin:16px 24px}" +
            "h1,p{margin:0;font-size:16px;line-height:20px}",
    ) { chapter, styled ->
        val frozen = paginateChapterWithImageMetadata(
            chapter, styled, 100, 120, measurer, trimTextEdges = false,
            checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
        )
        val raw = paginateChapterWithImageMetadata(
            chapter, styled, 100, 120, measurer, trimTextEdges = false,
            checkCancellation = {}, layoutContract = ChapterLayoutContract.RawViewport,
        )
        val frozenTitle = frozen.flatMap { it.lines }.first()
        val rawTitle = raw.flatMap { it.lines }.first()
        val cfi = ChapterCfiIndex(chapter)
        val coordinates = ChapterTextCoordinates(chapter, styled)

        assertEquals(0f, frozenTitle.rect.top)
        assertEquals(16f, rawTitle.rect.top)
        assertEquals(0 to 1, frozenTitle.firstOffset to frozenTitle.endOffset)
        assertEquals(rawTitle.firstOffset to rawTitle.endOffset, frozenTitle.firstOffset to frozenTitle.endOffset)
        assertEquals(rawTitle.firstCfi, frozenTitle.firstCfi)
        assertEquals(rawTitle.endCfi, frozenTitle.endCfi)
        assertEquals(0, cfi.resolve(assertNotNull(frozenTitle.firstCfi))?.offset)
        assertEquals(1, cfi.resolve(assertNotNull(frozenTitle.endCfi), preferPrevious = true)?.offset)
        assertFlow(chapter, styled, frozen, coordinates.text)
        assertFlow(chapter, styled, raw, coordinates.text)
    }

    @Test
    fun `自带短章保留三列真实slice与绘制命中选区CFI`() = sample(1) { chapter, styled, pages, usage ->
        assertEquals(ChapterFitPolicy.NormalTolerance2, usage.last().policy)
        assertEquals(2, usage.last().retainedContainers)
        assertEquals(0, usage.last().clonedContainers)
        assertEquals(2, pages.size)
        assertEquals(listOf(120f, tailHeight()), pages.map { it.flowExtent })
        val first = pages.first()
        val columns = first.lines.filter { it.writingMode != CssWritingMode.HorizontalTb }
        columns.forEach { assertEquals(Rect(0f, 70f, 100f, 120f), assertNotNull(it.verticalFragment).clip) }
        assertEquals(listOf(Rect(0f, 67f, 100f, 123f), Rect(3f, 67f, 97f, 123f)), first.borders.map { it.rect })
        assertTrue(first.borders.all { !it.clone && it.starts && it.ends })
        assertEquals("后", pages.last().sourceText)
        assertEquals(0f, pages.last().lines.single().rect.top)
        assertFlow(chapter, styled, pages)
        val bitmap = paintDisplayBoxPage(first)
        assertEquals(0xffff0000.toInt(), bitmap.getRGB(1, 67), "真实顶框使用冻结容器band，不改clip隐藏边框")
        val cfi = ChapterCfiIndex(chapter)
        for (offset in 1..6) {
            val bounds = first.boundsForRange(offset, offset + 1).single()
            val hit = assertNotNull(first.hitTest(bounds.center, cfi))
            assertEquals(offset, hit.offset)
            assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
        }
        assertEquals(listOf(Rect(74f, 70f, 94f, 118f), Rect(54f, 70f, 74f, 118f), Rect(34f, 70f, 54f, 70f + objectAdvance())),
            columns.map { it.rect })
    }

    @Test
    fun `自带长章保留全部chunk和零流高中间页且只累计一次`() = sample(14) { chapter, styled, pages, usage ->
        assertEquals(0, usage.last().clonedContainers)
        assertEquals(6, pages.size)
        assertEquals(listOf(70f, 0f, 0f, 0f, 0f, 50f + tailHeight()), pages.map { it.flowExtent })
        assertEquals(listOf(5, 5, 5, 5, 5, 4), pages.map { page -> page.lines.count { it.writingMode != CssWritingMode.HorizontalTb } })
        for ((index, page) in pages.withIndex()) {
            val y = if (index == 0) 70f else 0f
            val columns = page.lines.filter { it.writingMode != CssWritingMode.HorizontalTb }
            assertTrue(columns.all { it.rect.top == y })
            assertTrue(columns.dropLast(if (index == pages.lastIndex) 1 else 0).all { it.rect.height == 48f })
            assertTrue(page.borders.all { !it.clone && it.starts && it.ends })
            assertEquals(listOf(y - 3f, y - 3f), page.borders.map { it.rect.top })
            assertEquals(listOf(y + 53f, y + 53f), page.borders.map { it.rect.bottom })
        }
        assertEquals(50f, pages.last().lines.last().rect.top)
        assertFlow(chapter, styled, pages)
        assertEquals(objectAdvance(), pages.last().lines.last { it.writingMode != CssWritingMode.HorizontalTb }.rect.height)
    }

    @Test
    fun `章尾实际特殊块决定首批横排兄弟也slice且普通clone仍strict`() {
        val frame = "<div class='frame'><p>${"横排正文".repeat(80)}</p></div>"
        for ((suffix, special) in listOf(
            "<p style='writing-mode:vertical-rl'>末</p>" to true,
            "<div style='column-count:2'><p>实际分栏甲乙</p></div>" to true,
            "<div style='column-width:30px'><p>实际列宽甲乙</p></div>" to true,
            "<p style='display:none;writing-mode:vertical-rl'>隐藏</p>" to false,
            "<span style='writing-mode:vertical-rl'></span>" to false,
            "<p><span style='writing-mode:vertical-rl'>行内</span></p>" to false,
            "<div style='column-count:2'></div>" to false,
            "<div style='writing-mode:vertical-rl'></div>" to false,
            "<div style='writing-mode:vertical-rl;height:5px'></div>" to true,
            "<p style='writing-mode:vertical-rl;visibility:hidden'>隐</p>" to true,
            "<p style='writing-mode:vertical-rl;opacity:0'>透</p>" to true,
        )) withChapter(frame + suffix, ".frame{border:1px solid red;box-decoration-break:clone}") { chapter, styled ->
            val usage = mutableListOf<PreparedFlowUsage>()
            val seenPolicies = mutableListOf<ChapterFitPolicy>()
            val pages = publication(chapter, styled, usage = usage, stable = { added, _ ->
                if (added.isNotEmpty()) seenPolicies += usage.last().policy
            })
            val expected = if (special) ChapterFitPolicy.NormalTolerance2 else ChapterFitPolicy.CloneStrict0
            assertEquals(expected, usage.last().policy, suffix)
            assertTrue(seenPolicies.all { it == expected }, suffix)
            assertEquals(if (special) 0 else 1, usage.last().clonedContainers, suffix)
            assertTrue(pages.flatMap { it.borders }.all { it.clone != special }, suffix)
            assertFlow(chapter, styled, pages, ChapterTextCoordinates(chapter, styled).text +
                if ("visibility:hidden" in suffix) "隐" else "")
        }
    }

    @Test
    fun `真实空竖排块保留独立正流高页且不伪造文字来源锚点`() {
        val longText = "横排正文".repeat(80)
        for ((prefix, text) in listOf(
            "" to "",
            "<p style='height:120px'>前</p>" to "前",
            "<div class='frame'><p>$longText</p></div>" to longText,
        )) withChapter(prefix + "<div style='writing-mode:vertical-rl;height:5px'></div>",
            ".frame{border:1px solid red;box-decoration-break:clone}") { chapter, styled ->
            val pages = publication(chapter, styled)
            val empty = pages.last()
            assertEquals(text, pages.dropLast(1).joinToString("") { it.sourceText })
            assertEquals("", empty.sourceText)
            assertEquals(text.length to text.length, empty.firstOffset to empty.endOffset)
            assertEquals(5f, empty.flowExtent)
            assertTrue(empty.lines.isEmpty() && empty.tableLines.isEmpty() && empty.images.isEmpty())
            assertTrue(empty.textSlices.isEmpty() && empty.galleries.isEmpty() && empty.inlineBoxes.isEmpty())
            assertNull(empty.firstCfi)
            assertNull(empty.endCfi)
            val index = ChapterPageIndex(chapter, pages)
            assertNull(index.cfiForPage(pages.lastIndex))
            assertNull(index.hitTest(pages.lastIndex, Offset(50f, 2f)))
            assertTrue(empty.boundsForRange(0, text.length + 1).isEmpty())
            val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
            assertEquals(pages.indices.toList(), scroll.segments.map { it.pageIndex })
            assertEquals(5f, scroll.segments.last().extent)
            assertFlow(chapter, styled, pages)
        }
    }

    @Test
    fun `正式特殊轴保留A14整章浮动strict政策`() {
        withChapter("<img src='missing.png' style='float:left;width:10px;height:12px'/><p>浮动正文</p>" +
            "<p style='writing-mode:vertical-rl'>竖</p>", "") { chapter, styled ->
            val usage = mutableListOf<PreparedFlowUsage>()
            publication(chapter, styled, usage)
            assertEquals(ChapterFitPolicy.FloatStrict0, usage.last().policy)
            assertEquals(0, usage.last().queuedEvents)
            assertEquals(0L, usage.last().estimatedBytes)
        }
    }

    @Test
    fun `figure实际整组先检查而两层div avoid不能抢在拆列前搬页`() {
        for (tag in listOf("div", "figure")) withChapter(
            "<p style='height:70px'>前</p><$tag class='frame'><div class='frame'><p class='v'>甲乙丙丁戊己庚辛</p></div></$tag><p>后</p>",
            ".frame{border:1px solid red;padding:2px;break-inside:avoid}.v{writing-mode:vertical-rl}",
        ) { chapter, styled ->
            val pages = publication(chapter, styled)
            assertEquals(tag == "div", pages.first().lines.any { it.writingMode != CssWritingMode.HorizontalTb })
            assertFlow(chapter, styled, pages)
        }
    }

    @Test
    fun `figure原组占高包含题注声明盒高而非只看自然文字高`() {
        withChapter("<p style='height:50px'>前</p><figure><p style='height:50px'>题</p>" +
            "<p style='writing-mode:vertical-rl;height:40px'>甲乙</p></figure><p>后</p>", "") { chapter, styled ->
            val pages = publication(chapter, styled)
            assertEquals("前", pages.first().sourceText)
            assertTrue(pages[1].sourceText.startsWith("题甲乙"))
            assertFlow(chapter, styled, pages)
        }
    }

    @Test
    fun `可整片竖排保留leading trailing及容器首尾且作者height可放时优先`() {
        withChapter("<p>前</p><div class='frame'><div class='frame'><p class='v'>甲乙</p></div></div><p>后</p>",
            ".frame{border:1px solid red;padding:2px}.v{writing-mode:vertical-rl;height:40px}") { chapter, styled ->
            val pages = publication(chapter, styled)
            val page = pages.single()
            val before = page.lines.first().rect.bottom
            val vertical = page.lines.first { it.writingMode != CssWritingMode.HorizontalTb }
            assertEquals(before + 6f, vertical.rect.top)
            assertEquals(vertical.rect.top + 40f + 6f, page.lines.last().rect.top)
            assertTrue(page.borders.all { !it.clone && it.starts && it.ends })
            assertFlow(chapter, styled, pages)
        }
        withChapter("<p style='height:70px'>前</p><p class='v'>${"甲乙丙丁".repeat(10)}</p><p>后</p>",
            ".v{writing-mode:vertical-rl;height:40px}") { chapter, styled ->
            val pages = publication(chapter, styled)
            // height在50px余高中可放；重测屏蔽height后仍经过auto的3em下限。
            assertEquals(48f, pages.first().lines.filter { it.writingMode != CssWritingMode.HorizontalTb }.maxOf { it.rect.height })
            assertFlow(chapter, styled, pages)
        }
    }

    @Test
    fun `横竖混排真实容器首末band不被end或封页覆盖且有效空盒占高一次`() {
        val frame = ".frame{border:1px solid red;padding:2px}.v{writing-mode:vertical-rl}"
        for (head in listOf(true, false)) {
            val vertical = "<p class='v'>甲乙丙丁戊己庚辛</p>"
            val inside = if (head) "<p>头</p>$vertical" else "$vertical<p>尾</p>"
            withChapter("<p style='height:70px'>前</p><div class='frame'><div class='frame'>$inside</div></div><p>后</p>", frame) { chapter, styled ->
                val pages = publication(chapter, styled)
                val first = pages.first()
                val expectedTop = if (head) first.lines[1].rect.top - 3f else 67f
                assertEquals(listOf(expectedTop, expectedTop), first.borders.map { it.rect.top })
                val last = pages.last { it.borders.isNotEmpty() }
                val expectedBottom = if (head) 123f else last.lines.first().rect.bottom + 3f
                assertEquals(listOf(expectedBottom, expectedBottom), last.borders.map { it.rect.bottom })
                assertTrue(last.borders.all { it.ends && !it.clone })
                assertFlow(chapter, styled, pages)
            }
        }
        withChapter("<div class='frame'><div class='frame'><div style='writing-mode:vertical-rl;height:5px'></div></div></div><p>后</p>", frame) { chapter, styled ->
            val page = publication(chapter, styled).single()
            assertEquals(17f, page.lines.single().rect.top)
            assertEquals(listOf(Rect(0f, 3f, 100f, 14f), Rect(3f, 3f, 97f, 14f)), page.borders.map { it.rect })
            assertTrue(page.borders.all { !it.clone && it.starts && it.ends })
            assertFlow(chapter, styled, listOf(page))
        }
    }

    @Test
    fun `正式特殊章稳定页一次完成图片只读一次且队列引用释放`() = sample(1) { _, _, _, usage ->
        assertTrue(usage.last().peakQueuedEvents > 0)
        assertTrue(usage.last().peakEstimatedBytes > 0)
        assertEquals(0, usage.last().queuedEvents)
        assertEquals(0L, usage.last().estimatedBytes)
    }

    @Test
    fun `正式特殊章取消与观察者异常都释放准备队列`() {
        withChapter("<div class='frame'><p class='v'>${"甲乙丙丁".repeat(100)}</p></div>",
            ".frame{border:1px solid red}.v{writing-mode:vertical-rl}") { chapter, styled ->
            for (cancel in listOf(false, true)) {
                val failure = IllegalStateException(if (cancel) "正式取消" else "正式观察者异常")
                val usage = mutableListOf<PreparedFlowUsage>()
                var stop = false
                val thrown = assertFailsWith<IllegalStateException> {
                    publication(chapter, styled, usage, check = { if (stop) throw failure }, stable = { added, _ ->
                        if (added.isNotEmpty()) { if (cancel) stop = true else throw failure }
                    })
                }
                assertSame(failure, thrown)
                assertEquals(0, usage.last().queuedEvents)
                assertEquals(0L, usage.last().estimatedBytes)
            }
        }
    }

    private fun publication(
        chapter: EpubChapter, styled: StyledElement, usage: MutableList<PreparedFlowUsage> = mutableListOf(),
        check: () -> Unit = {}, stable: ((List<ReaderPage>, Boolean) -> Unit)? = null,
    ) = paginateChapterWithImageMetadata(chapter, styled, 100, 120, measurer, trimTextEdges = false,
        checkCancellation = check, onStablePages = stable, onPreparedFlowUsage = { usage += it },
        layoutContract = ChapterLayoutContract.FrozenPublication)

    private fun withChapter(body: String, extraCss: String, test: (EpubChapter, StyledElement) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), css + extraCss)) { book ->
            val chapter = book.loadChapter(0)
            test(chapter, styleChapter(chapter))
        }

    private fun objectAdvance(): Float = measurer.measure(AnnotatedString("\uFFFC"),
        TextStyle(fontFamily = FontFamily.Serif, fontSize = 16.sp), softWrap = false).getBoundingBox(0).width

    private fun tailHeight(): Float {
        var height = 0f
        withChapter("<p>后</p>", "") { chapter, styled ->
            height = paginateChapter(chapter, styled, 100, 120, measurer,
                fontFamilyFor = { FontFamily.Serif }, trimTextEdges = false).single().flowExtent
        }
        return height
    }

    private fun sample(count: Int, test: (EpubChapter, StyledElement, List<ReaderPage>, List<PreparedFlowUsage>) -> Unit) {
        val body = "<p style='height:70px'>前</p><div class='frame'><div class='frame'><p class='v'>" +
            "甲乙丙丁戊己".repeat(count) + "<img src='x.png' style='width:10px;height:12px'/></p></div></div><p>后</p>"
        withChapter(body, ".frame{border:1px solid red;padding:2px;break-inside:avoid}.v{writing-mode:vertical-rl}") { chapter, styled ->
            val usage = mutableListOf<PreparedFlowUsage>()
            val delivered = mutableListOf<ReaderPage>()
            val snapshots = mutableListOf<Pair<List<ReaderPage>, List<Any?>>>()
            var reads = 0
            var completions = 0
            val pages = paginateChapterWithImageMetadata(chapter, styled, 100, 120, measurer,
                fontFamilyFor = { FontFamily.Serif }, trimTextEdges = false, checkCancellation = {},
                onPreparedFlowUsage = { usage += it }, onStablePages = { added, complete ->
                    delivered += added
                    snapshots += delivered.toList() to delivered.map(::pageState)
                    if (complete) completions++
                }, layoutContract = ChapterLayoutContract.FrozenPublication, imageFor = { reads++; ImageBitmap(10, 12) })
            assertEquals(1, reads)
            assertEquals(1, completions)
            assertEquals(pages.size, delivered.size)
            for ((prefix, values) in snapshots) {
                assertEquals(pages.take(prefix.size).map(::pageState), values)
                prefix.indices.forEach { assertSame(pages[it], prefix[it]) }
            }
            test(chapter, styled, pages, usage)
        }
    }

    private fun assertFlow(chapter: EpubChapter, styled: StyledElement, pages: List<ReaderPage>,
        text: String = ChapterTextCoordinates(chapter, styled).text) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        assertEquals(text.length, pages.last().endOffset)
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        for ((number, page) in pages.withIndex()) {
            assertEquals(page.sourceText.length, page.endOffset - page.firstOffset)
            val hasSource = page.positionLines().any { line ->
                line.sourceRuns.isNotEmpty() || line.sourceMarkers.any { it.domPath != null }
            } || page.images.any { it.domPath != null } || page.galleries.any { it.frames.isNotEmpty() }
            if (hasSource) {
                assertEquals(number, index.pageForCfi(assertNotNull(index.cfiForPage(number))))
            } else {
                assertEquals("", page.sourceText)
                assertNull(page.firstCfi)
                assertNull(page.endCfi)
                assertNull(index.cfiForPage(number), "第 $number 页没有真实来源，不生成文字锚点")
            }
            page.firstCfi?.let { assertNotNull(cfi.resolve(it)) }
            page.endCfi?.let { assertNotNull(cfi.resolve(it)) }
        }
        pages.zipWithNext().forEach { (before, after) -> assertEquals(before.endOffset, after.firstOffset) }
    }

    private fun pageState(page: ReaderPage): Any = listOf(page.sourceText, page.firstOffset, page.endOffset,
        page.lines.map { listOf(it.rect, it.firstCfi, it.endCfi, it.verticalFragment) }, page.borders, page.flowExtent)

}
