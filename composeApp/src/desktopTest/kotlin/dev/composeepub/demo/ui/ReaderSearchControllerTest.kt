package dev.composeepub.demo.ui

import dev.composeepub.demo.search.ReaderSearchHit
import dev.composeepub.demo.search.ReaderSearchSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderSearchControllerTest {
    @Test
    fun `默认300ms防抖trim立即提交与空清不会启动旧查询`() = controlled { source, controller ->
        controller.changeInput("  aa  ")
        assertEquals("aa", controller.state.query)
        delay(150)
        assertTrue(source.calls.isEmpty())
        awaitSearch { !controller.state.searching }
        assertEquals(listOf("aa"), source.calls)
        controller.changeInput(" bb ")
        controller.submit()
        awaitSearch { !controller.state.searching }
        assertEquals(listOf("aa", "bb"), source.calls)
        controller.changeInput(" later ")
        controller.changeInput(" \n\t ")
        delay(320)
        assertEquals("", controller.state.query)
        assertEquals(emptyList(), controller.state.progress.results)
        assertEquals(0, controller.state.progress.total)
        assertEquals(listOf("aa", "bb"), source.calls)
    }

    @Test
    fun `逐章累计不限结果数失败可重试且保留已扫描进度`() = controlled { source, controller ->
        source.searchChapterCount = 3
        source.failChapter = 1
        source.count = 240
        controller.changeInput("aa")
        controller.submit()
        awaitSearch { !controller.state.searching }
        assertNotNull(controller.state.error)
        assertEquals(1, controller.state.progress.scanned)
        assertEquals(240, controller.state.progress.results.size)
        source.failChapter = null
        controller.retry()
        awaitSearch { !controller.state.searching }
        assertNull(controller.state.error)
        assertEquals(3, controller.state.progress.scanned)
        assertEquals(3, controller.state.progress.total)
        assertEquals(720, controller.state.progress.results.size)
        assertEquals((0..2).toList(), controller.state.progress.results.map { it.chapterIndex }.distinct())
    }

    @Test
    fun `不合作迟到扫描不能覆盖新查询关书后不能再次发布`() = controlled { source, controller ->
        source.scanGate = CompletableDeferred()
        controller.changeInput("old")
        controller.submit()
        source.scanStarted.await()
        controller.changeInput("new")
        controller.submit()
        awaitSearch { controller.state.progress.results.firstOrNull()?.query == "new" }
        source.scanGate?.complete(Unit)
        delay(30)
        assertEquals(listOf("new"), controller.state.progress.results.map { it.query })
        val saved = controller.state.progress
        controller.close()
        controller.submit()
        controller.changeInput("closed")
        delay(20)
        assertEquals(saved, controller.state.progress)
        assertEquals("new", controller.state.query)
    }

    @Test
    fun `迟到点选经换查询关闭与导航代次隔离不能导航`() = controlled { source, controller ->
        controller.changeInput("aa")
        controller.submit()
        awaitSearch { !controller.state.searching }
        val hit = controller.state.progress.results.single()
        val navigated = mutableListOf<String>()
        source.resolveGate = CompletableDeferred()
        controller.select(hit, navigated::add)
        source.resolveStarted.await()
        controller.changeInput("bb")
        controller.submit()
        awaitSearch { !controller.state.searching }
        source.resolveGate?.complete(Unit)
        delay(20)
        assertTrue(navigated.isEmpty())
        assertTrue(source.highlightCalls.isEmpty())
        source.resolveGate = null
        source.resolveStarted = CompletableDeferred()
        controller.select(controller.state.progress.results.single(), navigated::add)
        source.searchNavigationVersion++
        delay(20)
        assertTrue(navigated.isEmpty())
        assertNull(controller.state.resolving)
        source.resolveGate = CompletableDeferred()
        controller.select(controller.state.progress.results.single(), navigated::add)
        source.resolveStarted.await()
        controller.close()
        source.resolveGate?.complete(Unit)
        delay(20)
        assertTrue(navigated.isEmpty())
    }

    @Test
    fun `不可见命中失败保留结果与面板重试仅严格CFI回调且返回逐层`() = controlled { source, controller ->
        controller.changeInput("aa")
        controller.submit()
        awaitSearch { !controller.state.searching }
        val hit = controller.state.progress.results.single()
        val navigated = mutableListOf<String>()
        source.resolvedCfi = null
        controller.select(hit, navigated::add)
        awaitSearch { controller.state.error != null }
        assertEquals(listOf(hit), controller.state.progress.results)
        assertTrue(navigated.isEmpty())
        source.resolvedCfi = "epubcfi(/6/2!/4/2/1:2)"
        controller.retry()
        awaitSearch { navigated.isNotEmpty() }
        assertEquals(listOf(source.resolvedCfi), navigated)
        val menu = ReaderMenuState(emptyList())
        menu.open()
        menu.showSearch()
        assertEquals(ReaderMenuLayer.Search, menu.layer)
        assertTrue(menu.back())
        assertEquals(ReaderMenuLayer.Menu, menu.layer)
        assertTrue(menu.back())
        assertFalse(menu.back())
    }

    @Test
    fun `旧点选迟到不能清理同查询的新点选状态`() = controlled { source, controller ->
        source.count = 2
        controller.changeInput("aa")
        controller.submit()
        awaitSearch { !controller.state.searching }
        val hits = controller.state.progress.results
        val oldGate = CompletableDeferred<Unit>()
        source.resolveGate = oldGate
        controller.select(hits[0]) { error("旧点选不能导航") }
        source.resolveStarted.await()
        val nextGate = CompletableDeferred<Unit>()
        source.resolveGate = nextGate
        source.resolveStarted = CompletableDeferred()
        val navigated = mutableListOf<String>()
        controller.select(hits[1], navigated::add)
        source.resolveStarted.await()
        oldGate.complete(Unit)
        delay(20)
        assertEquals(hits[1], controller.state.resolving)
        assertTrue(navigated.isEmpty())
        assertTrue(source.highlightCalls.isEmpty())
        nextGate.complete(Unit)
        awaitSearch { navigated.isNotEmpty() }
        assertNull(controller.state.resolving)
        assertEquals(listOf(source.resolvedCfi), navigated)
        assertEquals(listOf(hits[1]), source.highlightCalls)
    }
}

private class SearchSource : ReaderSearchSource {
    override var searchChapterCount = 1
    override var searchNavigationVersion = 0
    val calls = mutableListOf<String>()
    var failChapter: Int? = null
    var count = 1
    var scanGate: CompletableDeferred<Unit>? = null
    val scanStarted = CompletableDeferred<Unit>()
    var resolveGate: CompletableDeferred<Unit>? = null
    var resolveStarted = CompletableDeferred<Unit>()
    var resolvedCfi: String? = "epubcfi(/6/2!/4/2/1:0)"
    val highlightCalls = mutableListOf<ReaderSearchHit>()
    override suspend fun searchChapter(index: Int, query: String): List<ReaderSearchHit> {
        calls += query
        if (query == "old") {
            scanStarted.complete(Unit)
            withContext(NonCancellable) { scanGate?.await() }
        }
        check(index != failChapter) { "模拟单章读取失败" }
        return List(count) { ReaderSearchHit(index, "章$index", it * query.length, query, query, 0, null) }
    }
    override suspend fun resolveSearchHit(hit: ReaderSearchHit): String? {
        val gate = resolveGate
        resolveStarted.complete(Unit)
        withContext(NonCancellable) { gate?.await() }
        return resolvedCfi
    }
    override fun highlightSearchHit(hit: ReaderSearchHit, cfi: String) { highlightCalls += hit }
}

private fun controlled(test: suspend (SearchSource, ReaderSearchController) -> Unit) = runBlocking {
    val job = Job(coroutineContext[Job])
    val source = SearchSource()
    val controller = ReaderSearchController(source, CoroutineScope(coroutineContext + job))
    try { test(source, controller) } finally {
        source.scanGate?.complete(Unit)
        source.resolveGate?.complete(Unit)
        controller.close()
        job.cancelAndJoin()
    }
}

internal suspend fun awaitSearch(condition: () -> Boolean) {
    withTimeout(5_000) { while (!condition()) delay(1) }
}
