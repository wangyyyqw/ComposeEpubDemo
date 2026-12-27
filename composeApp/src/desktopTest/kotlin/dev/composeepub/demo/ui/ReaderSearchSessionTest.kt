package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterPageBounds
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.search.ReaderSearch
import dev.composeepub.demo.search.ReaderSearchProgress
import dev.composeepub.demo.search.ReaderSearchHit
import dev.composeepub.demo.search.ReaderSearchSource
import dev.composeepub.engine.EpubSearchUpdate
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 经正式 EPUB 打开、会话 ZIP worker、原文核验及严格导航，不借扫描偏移模拟 CFI。 */
class ReaderSearchSessionTest {
    @Test
    fun `公开搜索逐章共享稳定快照并保留无命中章进度`() = searchSession(
        listOf("<p>${"aa ".repeat(80)}</p>", "<p>无命中</p>", "<p>aa</p>"),
    ) { fixture ->
        val updates = mutableListOf<EpubSearchUpdate>()
        val search = fixture.reader.reading.search
        val result = search.scan(" aa ", updates::add)
        assertEquals(listOf(1, 2, 3), updates.map { it.scanned })
        assertEquals(listOf(80, 80, 81), updates.map { it.results.size })
        assertSame(updates.first().results, updates[1].results)
        assertSame(updates.first().results.first(), result.first())
        assertEquals(2, result.last().chapterIndex)
        assertEquals(result, updates.last().results)
        assertTrue(search.scan(" ", updates::add).isEmpty())
        assertEquals(0, updates.last().total)
        assertEquals(80, updates.first().results.size)
    }

    @Test
    fun `逐章轻扫包括隐藏与表格累计超过200且不分页解图借字体`() = searchSession(
        listOf("<p>${"aa ".repeat(240)}</p><img src=\"missing.png\"/>", "<p style=\"display:none\">aa</p><table><tr><td>aa</td></tr></table>"),
    ) { fixture ->
        val progress = mutableListOf<ReaderSearchProgress>()
        ReaderSearch(fixture.reader).scan(" aa ", progress::add)
        assertEquals(listOf(1, 2), progress.map { it.scanned })
        assertEquals(listOf(240, 242), progress.map { it.results.size })
        assertTrue(progress.all { it.total == 2 })
        assertFalse(fixture.resolver.isInitialized())
        assertEquals(0, fixture.decodes)
        assertEquals(0, fixture.fontsLoaded)
        assertEquals(0L, fixture.reader.cacheUsage.estimatedBytes)
        assertNull(fixture.reader.currentPage)
    }

    @Test
    fun `重复词跨DOM表格实体emoji分别解析精确原始文本点`() = searchSession(listOf(
        "<p>lead<b>A</b><i>B</i>tail tail &amp; 😀</p><table><tr><td>one <b>two</b></td><td>three</td></tr></table>",
    )) { fixture ->
        val reader = fixture.reader
        val cfi = ChapterCfiIndex(fixture.book.loadChapter(0))
        val checks = listOf(
            "ABtail" to DocumentPoint(listOf(1, 0, 1, 0), 0),
            "two\nthree" to DocumentPoint(listOf(1, 1, 0, 0, 1, 0), 0),
            "&" to DocumentPoint(listOf(1, 0, 3), 10),
            "😀" to DocumentPoint(listOf(1, 0, 3), 12),
        )
        for ((query, expected) in checks) {
            val hit = reader.searchChapter(0, query).single()
            val result = assertNotNull(reader.resolveSearchHit(hit), query)
            assertEquals(expected, cfi.resolve(result), query)
        }
        val tails = reader.searchChapter(0, "tail")
        assertEquals(listOf(0, 5), tails.map { cfi.resolve(assertNotNull(reader.resolveSearchHit(it)))?.offset })
    }

    @Test
    fun `隐藏及跨隐藏命中显式失败不向邻文回退并保留旧页CFI面板`() = searchSession(listOf(
        "<p>visible<span style=\"display:none\">hidden</span>end</p><p style=\"visibility:hidden\">secret</p><p>after</p>",
    )) { fixture ->
        val reader = fixture.reader
        fixture.layout()
        val oldPage = reader.currentPage
        val oldCfi = reader.currentCfi
        for (query in listOf("hidden", "secret", "visiblehiddenend")) {
            val hit = reader.searchChapter(0, query).single()
            assertNotNull(hit.sources)
            assertNull(reader.resolveSearchHit(hit), query)
        }
        val controller = ReaderSearchController(reader, fixture.scope)
        try {
            val menu = ReaderMenuState(reader.toc)
            menu.showSearch()
            controller.changeInput("hidden")
            controller.submit()
            awaitSearch { !controller.state.searching }
            controller.select(controller.state.progress.results.single()) { value ->
                menu.beginNavigation()
                reader.navigate(ReaderNavigationTarget.Cfi(value))
            }
            awaitSearch { controller.state.error != null }
            assertEquals(ReaderMenuLayer.Search, menu.layer)
            assertFalse(menu.navigationPending)
            assertSame(oldPage, reader.currentPage)
            assertEquals(oldCfi, reader.currentCfi)
            assertEquals(ReaderNavigationState.Idle, reader.navigationState)
            assertNotNull(reader.resolveSearchHit(reader.searchChapter(0, "after").single()))
        } finally { controller.close() }
    }

    @Test
    fun `任意章命中严格导航精确内点重排不漂移失败不修改稳定页`() = searchSession(
        listOf("<p>原页</p>", "<p>中间</p>", "<p>${"abcdefghij ".repeat(50)}needle suffix</p>"),
    ) { fixture ->
        val reader = fixture.reader
        fixture.layout()
        val hit = reader.searchChapter(2, "needle").single()
        val point = assertNotNull(reader.resolveSearchHit(hit))
        reader.navigate(ReaderNavigationTarget.Cfi(point))
        awaitSearch { reader.navigationState !is ReaderNavigationState.Loading }
        assertEquals(ReaderNavigationState.Idle, reader.navigationState)
        assertEquals(2, reader.currentChapterIndex)
        assertEquals(point, reader.readingCfi)
        assertTrue(reader.isCfiOnCurrentPage(point))
        fixture.layout(IntSize(260, 150))
        assertEquals(point, reader.readingCfi)
        assertTrue(reader.isCfiOnCurrentPage(point))
        val page = reader.currentPage
        val bad = hit.copy(charOffset = hit.charOffset + 1)
        assertNull(reader.resolveSearchHit(bad))
        assertSame(page, reader.currentPage)
        assertEquals(point, reader.readingCfi)
    }

    @Test
    fun `原始空白实体换行与过滤串不同仍按真实来源定位`() = searchSession(listOf(
        "<p>lead <b>  target</b> &amp;&#x1F600;</p><p>next</p>",
    )) { fixture ->
        val reader = fixture.reader
        val hit = reader.searchChapter(0, "target &😀\nnext").single()
        val cfi = assertNotNull(reader.resolveSearchHit(hit))
        assertEquals(DocumentPoint(listOf(1, 0, 1, 0), 2), ChapterCfiIndex(fixture.book.loadChapter(0)).resolve(cfi))
        assertNull(reader.resolveSearchHit(hit.copy(sources = null)))
    }

    @Test
    fun `原始CRLF与孤立CR轻扫命中按正式DOM换行坐标精确定位`() = searchSession(listOf(
        "<p>A\r\nB\rC&#13;D</p>",
    ), markupPrefix = "<?xml version='1.0' encoding='utf-8'?>\r\n") { fixture ->
        val reader = fixture.reader
        val cfi = ChapterCfiIndex(fixture.book.loadChapter(0))
        for ((query, offset) in mapOf("A\r\nB" to 0, "B\rC" to 2, "C\rD" to 4, "D" to 6)) {
            val hit = reader.searchChapter(0, query).single()
            assertEquals(DocumentPoint(listOf(1, 0, 0), offset),
                cfi.resolve(assertNotNull(reader.resolveSearchHit(hit), query)), query)
        }
    }

    @Test
    fun `未知实体与解析差异保留轻扫结果但显式拒绝不等价原文定位`() = searchSession(listOf(
        "<p>&copy; &amp; after</p>", "<p><![CDATA[inside]]> after</p>",
    )) { fixture ->
        fixture.layout()
        val reader = fixture.reader
        val oldPage = reader.currentPage
        val oldCfi = reader.currentCfi
        for ((chapter, query) in listOf(0 to "copy", 1 to "after")) {
            val hit = reader.searchChapter(chapter, query).single()
            assertNull(hit.sources)
            assertNull(reader.resolveSearchHit(hit))
        }
        assertNotNull(reader.resolveSearchHit(reader.searchChapter(0, "after").single()))
        assertSame(oldPage, reader.currentPage)
        assertEquals(oldCfi, reader.currentCfi)
    }

    @Test
    fun `真实会话视口重排使在途点选失效但不锁死下一次点选`() = searchSession(listOf(
        "<p>${"abcdefghij ".repeat(30)}needle</p>",
    )) { fixture ->
        fixture.layout()
        val reader = fixture.reader
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val delayed = object : ReaderSearchSource by reader {
            override suspend fun resolveSearchHit(hit: ReaderSearchHit): String? {
                val cfi = reader.resolveSearchHit(hit)
                started.complete(Unit)
                release.await()
                return cfi
            }
        }
        val controller = ReaderSearchController(delayed, fixture.scope)
        try {
            controller.changeInput("needle")
            controller.submit()
            awaitSearch { !controller.state.searching }
            val hit = controller.state.progress.results.single()
            val anchor = reader.currentCfi
            val navigated = mutableListOf<String>()
            controller.select(hit, navigated::add)
            started.await()
            fixture.layout(IntSize(220, 150))
            release.complete(Unit)
            awaitSearch { controller.state.resolving == null }
            assertTrue(navigated.isEmpty())
            assertEquals(anchor, reader.currentCfi)
            controller.select(hit, navigated::add)
            awaitSearch { navigated.isNotEmpty() }
            assertEquals(1, navigated.size)
        } finally { release.complete(Unit); controller.close() }
    }
}

class ReaderSearchHighlightTest {
    @Test
    fun 关闭会话立即撤下已发布搜索高亮() = searchSession(listOf("<p>before needle after</p>")) { fixture ->
        fixture.layout()
        val reader = fixture.reader
        val hit = reader.searchChapter(0, "needle").single()
        val cfi = assertNotNull(reader.resolveSearchHit(hit))
        reader.navigate(ReaderNavigationTarget.Cfi(cfi))
        reader.highlightSearchHit(hit, cfi)
        awaitSearch { reader.searchHighlightRects.isNotEmpty() }

        assertNotNull(fixture.scope.coroutineContext[Job]).cancelAndJoin()
        assertNull(reader.searchHighlight)
        assertTrue(reader.searchHighlightRects.isEmpty())
    }

    @Test
    fun `未缓存跨章导航仅在正式提交后发布高亮并保留成功收层计时`() = searchSession(listOf(
        "<p>old</p>", "<p>middle</p>", "<p>before needle after</p>",
    )) { fixture ->
        fixture.layout()
        val reader = fixture.reader
        val controller = ReaderSearchController(reader, fixture.scope)
        try {
            controller.changeInput("needle")
            controller.submit()
            awaitSearch { !controller.state.searching }
            val hit = controller.state.progress.results.single()
            val oldPage = reader.currentPage
            val menu = ReaderMenuState(reader.toc).apply { showSearch() }
            controller.select(hit) {
                menu.beginNavigation()
                reader.navigate(ReaderNavigationTarget.Cfi(it))
                assertTrue(reader.navigationState is ReaderNavigationState.Loading)
                assertSame(oldPage, reader.currentPage)
                assertNull(reader.searchHighlight)
            }
            awaitSearch { reader.searchHighlight != null }
            assertEquals(2, reader.currentChapterIndex)
            assertEquals(ReaderNavigationState.Idle, reader.navigationState)
            assertTrue(reader.searchHighlightRects.isNotEmpty())
            val highlight = assertNotNull(reader.searchHighlight)
            menu.settleNavigation(reader.navigationState)
            controller.dismiss()
            assertEquals(ReaderMenuLayer.Reading, menu.layer)
            assertSame(highlight, reader.searchHighlight)
        } finally { controller.close() }
    }

    @Test
    fun `跨DOM折叠空白跨页范围成功收层dismiss后仍显示并于3秒清除`() = searchSession(listOf(
        "<p>before <b>start ${"ab ".repeat(30)}</b><i> end</i> after</p>",
    )) { fixture ->
        fixture.layout(IntSize(130, 64))
        val reader = fixture.reader
        val controller = ReaderSearchController(reader, fixture.scope)
        try {
            controller.changeInput("start ${"ab ".repeat(30)}end")
            controller.submit()
            awaitSearch { !controller.state.searching }
            val hit = controller.state.progress.results.single()
            val menu = ReaderMenuState(reader.toc).apply { showSearch() }
            controller.select(hit) { menu.beginNavigation(); reader.navigate(ReaderNavigationTarget.Cfi(it)) }
            awaitSearch { reader.searchHighlight != null }
            assertEquals(ReaderNavigationState.Idle, reader.navigationState)
            val highlight = assertNotNull(reader.searchHighlight)
            assertTrue(highlight.pages.size > 1)
            val pages = generateSequence(0) { it + 1 }.map { reader.pageAt(PageTarget(0, it)) }.takeWhile { it != null }.map { it!! }.toList()
            val index = ChapterPageIndex(fixture.book.loadChapter(0), pages)
            val expected = assertNotNull(hit.sources).flatMap(index::boundsForRange).groupBy { it.pageIndex }
                .map { (page, bounds) -> ChapterPageBounds(page, bounds.flatMap { it.rects }.distinct()) }
            assertEquals(expected, highlight.pages)
            assertTrue(reader.searchHighlightRects.isNotEmpty())
            menu.settleNavigation(reader.navigationState)
            assertEquals(ReaderMenuLayer.Reading, menu.layer)
            controller.dismiss()
            assertSame(highlight, reader.searchHighlight)
            delay(3_050)
            assertNull(reader.searchHighlight)
            assertTrue(reader.searchHighlightRects.isEmpty())
        } finally { controller.close() }
    }

    @Test
    fun `新命中替换高亮新查询重排翻页及关书不留旧几何`() = searchSession(listOf(
        "<p>needle needle ${"abcdef ".repeat(60)}</p>",
    )) { fixture ->
        fixture.layout()
        val reader = fixture.reader
        val controller = ReaderSearchController(reader, fixture.scope)
        try {
            controller.changeInput("needle")
            controller.submit()
            awaitSearch { !controller.state.searching }
            val hits = controller.state.progress.results
            fun select(hit: ReaderSearchHit) = controller.select(hit) { reader.navigate(ReaderNavigationTarget.Cfi(it)) }
            select(hits[0])
            awaitSearch { reader.searchHighlight != null }
            val first = reader.searchHighlight
            select(hits[1])
            awaitSearch { reader.searchHighlight != null && reader.searchHighlight !== first }
            assertTrue(first?.pages != reader.searchHighlight?.pages)
            controller.changeInput("needle")
            assertNull(reader.searchHighlight)
            controller.submit()
            awaitSearch { !controller.state.searching }
            select(controller.state.progress.results.first())
            awaitSearch { reader.searchHighlight != null }
            fixture.layout(IntSize(210, 130))
            assertNull(reader.searchHighlight)
            select(controller.state.progress.results.first())
            awaitSearch { reader.searchHighlight != null }
            reader.adjacent(1)?.let(reader::commit)
            assertNull(reader.searchHighlight)
            select(controller.state.progress.results.first())
            awaitSearch { reader.searchHighlight != null }
            controller.close()
            assertNull(reader.searchHighlight)
        } finally { controller.close() }
    }

    @Test
    fun `失败与取消跳转不发布高亮且保留稳定原页`() = searchSession(listOf(
        "<p>old</p>", "<p>middle</p>", "<p>needle</p>",
    )) { fixture ->
        fixture.layout()
        val reader = fixture.reader
        val oldPage = reader.currentPage
        val oldCfi = reader.currentCfi
        val controller = ReaderSearchController(reader, fixture.scope)
        try {
            controller.changeInput("needle")
            controller.submit()
            awaitSearch { !controller.state.searching }
            val hit = controller.state.progress.results.single()
            controller.select(hit) { reader.navigate(ReaderNavigationTarget.Cfi("bad-cfi")) }
            awaitSearch { controller.state.resolving == null }
            assertTrue(reader.navigationState is ReaderNavigationState.Failed)
            assertNull(reader.searchHighlight)
            controller.select(hit) {
                reader.navigate(ReaderNavigationTarget.Cfi(it))
                reader.cancelNavigation()
            }
            awaitSearch { controller.state.resolving == null }
            assertEquals(ReaderNavigationState.Idle, reader.navigationState)
            assertNull(reader.searchHighlight)
            assertSame(oldPage, reader.currentPage)
            assertEquals(oldCfi, reader.currentCfi)
        } finally { controller.close() }
    }

    @Test
    fun `最终CSS透明文字及跨透明命中拒绝而显式恢复可见色后代可定位`() = searchSession(listOf(
        "<p>left<span style='color:transparent'>hidden<b style='color:#000'>visible</b></span>right</p>" +
            "<p style='color:rgba(0,0,0,0)'>alphaZero</p>",
    )) { fixture ->
        fixture.layout()
        val reader = fixture.reader
        val old = reader.currentCfi
        for (query in listOf("hidden", "lefthiddenvisible", "alphaZero")) {
            val hit = reader.searchChapter(0, query).single()
            assertNotNull(hit.sources)
            assertNull(reader.resolveSearchHit(hit), query)
            assertNull(reader.searchHighlight)
            assertEquals(old, reader.currentCfi)
        }
        assertNotNull(reader.resolveSearchHit(reader.searchChapter(0, "visible").single()))
    }
}

private class SearchSessionFixture(val reader: ReaderSession, val book: EpubBook,
    val resolver: Lazy<androidx.compose.ui.text.font.FontFamily.Resolver>, val scope: CoroutineScope) {
    var decodes = 0
    var fontsLoaded = 0
    suspend fun layout(size: IntSize = IntSize(150, 100)) {
        reader.setViewport(size, TextMeasurer(resolver.value, Density(1f), LayoutDirection.Ltr))
        awaitSearch { reader.currentPage != null }
    }
}

private fun searchSession(bodies: List<String>, markupPrefix: String = "", test: suspend (SearchSessionFixture) -> Unit) {
    val entries = progressBookEntries(bodies, "p { margin:0; text-align:left; }").mapValues { (path, bytes) ->
        if (path.startsWith("OPS/chapter")) (markupPrefix + bytes.decodeToString() + "\r\n").encodeToByteArray() else bytes
    }
    withEpubBook(entries) { book -> runBlocking {
        val job = Job(coroutineContext[Job])
        val scope = CoroutineScope(coroutineContext + job)
        val resolver = lazy { createFontFamilyResolver() }
        lateinit var fixture: SearchSessionFixture
        val fonts = BookFonts { fixture.fontsLoaded++; null }
        val reader = ReaderSession(book, { fixture.decodes++; null }, fonts, resolver, scope)
        fixture = SearchSessionFixture(reader, book, resolver, scope)
        try { test(fixture) } finally { job.cancelAndJoin(); fonts.close() }
    } }
}
