package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.CssAuthorStyles
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChildReads
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ParagraphLayoutCache
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.position.ChapterTextCoordinates
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.Path
import okio.Source
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderPhaseThreeCacheTest {
    @Test
    fun 跨章注释配对后首次和连续点击均不重读归档且不污染正文缓存() {
        fun marker(from: Int, to: Int, type: String, n: Int) = "[$n]".map {
            "<a id='xchapter$from.xhtml_${type}_$n' href='#chapter$to.xhtml_${type}_$n'>$it</a>"
        }.joinToString("")
        val main = (1..2).joinToString("") { "<p><sup>${marker(0, 1, "note", it)}</sup></p>" }
        val notes = (1..2).joinToString("") { "<p>${marker(1, 0, "noteBack", it)}第${it}条</p>" }
        val entries = progressBookEntries(listOf(main, notes)).mapKeys { it.key.replace("chapter", "xchapter") }
            .mapValues { (path, bytes) ->
                if (path.endsWith(".opf")) bytes.decodeToString().replace("chapter", "xchapter").encodeToByteArray() else bytes
            }
        withEpubBook(entries) { book ->
            val reads = ChapterSourceReads(book)
            val cache = ReaderContentCache()
            val chapter = book.loadChapterForReading(0, cache) {}
            val before = cache.parsedBytes
            val target = book.chapters[1].path
            assertEquals(1, reads.count("xchapter1.xhtml"))
            assertNull(cache.chapter(1, target))
            for (n in listOf(1, 2, 1)) {
                val marker = chapter.links.first { it.label == n.toString() }
                val resolved = book.resolveLinkWithCancellation(chapter, marker, cache) {}
                val note = assertNotNull(resolved.footnote)
                assertEquals("第${n}条", note.text)
                val document = assertNotNull(note.sourceChapter)
                cache.noteIndex(document, { error("已配对的注释不应重建索引") })
                assertEquals(1, book.chapterIndexForCfi(assertNotNull(resolved.destination?.cfi)))
            }
            assertEquals(1, reads.count("xchapter1.xhtml"))
            assertEquals(before, cache.parsedBytes)
            assertTrue(cache.evictOne())
            assertEquals(0L, cache.parsedBytes)
        }
    }

    @Test
    fun `同章并发首次加载只解析一次`() = withEpubBook(progressBookEntries(listOf("<p>并发章节</p>"))) { book ->
        val cache = ReaderContentCache()
        val started = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val loads = AtomicInteger()
        runBlocking {
            val first = async(Dispatchers.Default) {
                cache.chapterOrLoad(0, book.chapters[0].path) {
                    loads.incrementAndGet()
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                    book.loadChapter(0)
                }
            }
            started.await()
            val second = async(Dispatchers.Default) {
                secondStarted.complete(Unit)
                cache.chapterOrLoad(0, book.chapters[0].path) {
                    loads.incrementAndGet()
                    book.loadChapter(0)
                }
            }
            secondStarted.await()
            delay(20)
            release.countDown()
            assertSame(first.await(), second.await())
        }
        assertEquals(1, loads.get())
    }

    @Test
    fun 样式缓存按实例区分内容相同的章节和规则且不读取原树() = withEpubBook(
        progressBookEntries(listOf("<div id='observed'>" + "<p>甲</p>".repeat(512) + "</div>")),
    ) { book ->
        val reads = EpubChildReads(Int.MAX_VALUE)
        val chapter = reads.observe(book.loadChapter(0), "observed")
        val styled = prepareChapterStyles(chapter)
        val author = CssAuthorStyles(emptyList(), emptyList())
        val value = PreparedChapter(styled, ChapterTextCoordinates(chapter, styled.root))
        val cache = ReaderContentCache()
        cache.putChapter(chapter)
        cache.putPrepared(chapter, author, 200, 120, false, 16f, null, null, value)
        val before = reads.visits
        assertSame(value, cache.prepared(chapter, author, 200, 120, false, 16f, null, null))
        assertNull(cache.prepared(chapter.copy(), author, 200, 120, false, 16f, null, null))
        assertNull(cache.prepared(chapter, author.copy(), 200, 120, false, 16f, null, null))
        assertNull(cache.prepared(chapter, author, 200, 120, true, 16f, null, null))
        assertEquals(0, reads.visits - before)
    }

    @Test
    fun `淘汰解析条目同步释放样式并拒绝迟到的写入`() = withEpubBook(
        progressBookEntries(listOf("<p>甲</p>", "<p>乙</p>"), baseCss()),
    ) { book ->
        val cache = ReaderContentCache(maxChapters = 1)
        val chapter = book.loadChapter(0)
        val styled = prepareChapterStyles(chapter)
        val author = CssAuthorStyles(emptyList(), emptyList())
        val prepared = PreparedChapter(styled, ChapterTextCoordinates(chapter, styled.root))
        fun store() = cache.putPrepared(chapter, author, 200, 120, false, 16f, null, null, prepared)
        cache.putChapter(chapter)
        store()
        assertTrue(cache.styledBytes > 0)
        cache.putChapter(book.loadChapter(1))
        assertEquals(0L, cache.styledBytes)
        store()
        assertEquals(0L, cache.styledBytes)
    }

    @Test
    fun `同会话往返章节复用解析结果且只读取章节一次`() {
        val entries = progressBookEntries((0..3).map { "<p>章节${it}正文</p>" }, baseCss())
        withEpubBook(entries) { book ->
            val reads = ChapterSourceReads(book)
            runBlocking {
                val job = Job(coroutineContext[Job])
                val resolver = createFontFamilyResolver()
                val fonts = BookFonts { null }
                val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
                try {
                    val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
                    reader.setViewport(IntSize(200, 120), measurer)
                    awaitChapter(reader, 0)
                    assertEquals(1, reads.count("chapter0.xhtml"))
                    for (index in listOf(2, 3, 0)) {
                        reader.jumpToChapter(index)
                        awaitNavigation(reader, index)
                        awaitChapter(reader, index)
                    }
                    assertEquals(1, reads.count("chapter0.xhtml"), "离开缓存窗口后返回第一章不得重新解析")
                    assertTrue(reader.contentCacheStats.chapterHits > 0)
                } finally {
                    job.cancelAndJoin()
                    fonts.close()
                }
            }
        }
    }

    @Test
    fun `宽度往返复用样式与段落布局且页面几何和原文位置一致`() {
        val body = "<p>${"样式缓存正文 ABCD ".repeat(220)}</p><p>${"样式缓存正文 ABCD ".repeat(220)}</p>"
        withEpubBook(progressBookEntries(listOf(body), baseCss())) { book ->
            runBlocking {
                val job = Job(coroutineContext[Job])
                val resolver = createFontFamilyResolver()
                val fonts = BookFonts { null }
                val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
                try {
                    val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
                    reader.setViewport(IntSize(180, 100), measurer)
                    awaitChapter(reader, 0)
                    val first = chapterPages(reader, 0)
                    val firstPreparedHits = reader.contentCacheStats.preparedHits
                    val firstParagraphHits = reader.paragraphCacheStats.hits
                    reader.setViewport(IntSize(210, 100), measurer)
                    awaitChapter(reader, 0)
                    reader.setViewport(IntSize(180, 100), measurer)
                    awaitChapter(reader, 0)
                    val repeated = chapterPages(reader, 0)
                    assertTrue(reader.contentCacheStats.preparedHits > firstPreparedHits, "回到原宽度应命中样式缓存")
                    assertTrue(reader.paragraphCacheStats.hits > firstParagraphHits, "相同段落宽度应命中布局缓存 ${reader.paragraphCacheStats} before=$firstParagraphHits")
                    assertEquals(first.map { it.sourceText }, repeated.map { it.sourceText })
                    assertEquals(first.map { it.firstOffset to it.endOffset }, repeated.map { it.firstOffset to it.endOffset })
                    assertEquals(first.map { it.firstCfi to it.endCfi }, repeated.map { it.firstCfi to it.endCfi })
                    assertEquals(first.map { page -> page.lines.map { it.rect } }, repeated.map { page -> page.lines.map { it.rect } })
                } finally {
                    job.cancelAndJoin()
                    fonts.close()
                }
            }
        }
    }

    @Test
    fun `重复段落共享布局对象但各自保留原文偏移与来源`() {
        val body = "<p>相同段落文本</p><p>相同段落文本</p>"
        withEpubBook(progressBookEntries(listOf(body), baseCss())) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            val cache = ParagraphLayoutCache()
            val pages = paginateChapterWithImageMetadata(chapter, styled, 200, 120,
                TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr),
                checkCancellation = {}, paragraphCache = cache)
            val lines = pages.flatMap { it.lines }
            assertEquals(2, lines.size)
            assertSame(lines[0].textLayout, lines[1].textLayout)
            assertTrue(lines[0].firstOffset != lines[1].firstOffset)
            assertTrue(cache.hitCount > 0)
        }
    }

    @Test
    fun `取消或失败的段落计算不进入缓存且清空后释放`() {
        val cache = ParagraphLayoutCache()
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val text = androidx.compose.ui.text.AnnotatedString("段落")
        val style = androidx.compose.ui.text.TextStyle()
        val constraints = androidx.compose.ui.unit.Constraints()
        assertFails {
            cache.measure(measurer, "", text, style, true, constraints, LayoutDirection.Ltr, cssDensity, emptyList()) {
                error("取消或失败结果不进入缓存")
            }
        }
        assertEquals(1, cache.missCount)
        assertEquals(0, cache.size)
        val computed = cache.measure(measurer, "", text, style, true, constraints, LayoutDirection.Ltr, cssDensity, emptyList()) {
            measurer.measure(text, style)
        }
        assertEquals(1, cache.size)
        cache.measure(measurer, "", text, style, true, constraints, LayoutDirection.Ltr, cssDensity, emptyList()) {
            error("已缓存后不再测量")
        }.let { assertSame(computed, it) }
        assertEquals(1, cache.hitCount)
        cache.clear()
        assertEquals(0, cache.retainedBytes)
        assertEquals(0, cache.size)
    }

    private fun fontEntries(text: String) =
        progressBookEntries(listOf("<p style='font-family:CacheFont'>$text</p>"),
            baseCss() + "@font-face{font-family:CacheFont;src:url(cache.ttf)}").toMutableMap().apply {
            put("OPS/cache.ttf", syntheticTrueTypeFont())
            put("OPS/book.opf", getValue("OPS/book.opf").decodeToString().replace("</manifest>",
                "<item id='cachefont' href='cache.ttf' media-type='font/ttf'/></manifest>").encodeToByteArray())
        }

    @Test
    fun `并发租约共享来源且最后归还时只释放一次`() = withEpubBook(fontEntries("AAAA")) { book ->
        val styled = prepareChapterStyles(book.loadChapter(0))
        val loads = AtomicInteger()
        val releases = AtomicInteger()
        val fonts = BookFonts { request ->
            loads.incrementAndGet()
            val loaded = request.inMemory(::Font)
            LoadedBookFont(loaded.font) { releases.incrementAndGet(); loaded.release() }
        }
        val reading = CountDownLatch(1)
        val competing = CountDownLatch(1)
        val first = fonts.chapterLease(styled) { path ->
            reading.countDown()
            check(competing.await(3, TimeUnit.SECONDS))
            book.readFont(path)
        }
        val second = fonts.chapterLease(styled, book::readFont)
        try {
            runBlocking {
                val a = async(Dispatchers.Default) { first.resolve(listOf("CacheFont")) }
                check(reading.await(3, TimeUnit.SECONDS))
                competing.countDown()
                assertNotNull(second.resolve(listOf("CacheFont")))
                assertNotNull(a.await())
            }
            assertEquals(1, loads.get())
            second.close()
            assertEquals(1, first.sourceBytes.size)
            assertEquals(0, releases.get())
        } finally { second.close(); first.close(); fonts.close() }
        assertEquals(1, releases.get())
    }

    @Test
    fun `字体恢复可用后按实际选族重排并保留分页与来源`() = withEpubBook(fontEntries("AAAA ".repeat(40))) { book ->
        val chapter = book.loadChapter(0)
        val styled = prepareChapterStyles(chapter)
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val cache = ParagraphLayoutCache()
        var available = false
        val fonts = BookFonts { if (available) it.inMemory(::Font) else null }
        fun render(useCache: Boolean): List<List<Pair<Int, String?>>> {
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                return paginateChapterWithImageMetadata(chapter, styled.root, 180, 120, measurer,
                    fontFamilyFor = lease.resolve, checkCancellation = {}, paragraphCache = cache.takeIf { useCache })
                    .map { page -> page.lines.map { it.endOffset to it.firstCfi } }
            } finally { lease.close() }
        }
        try {
            val fallback = render(true)
            available = true
            val restored = render(true)
            assertEquals(render(false), restored)
            assertTrue(fallback != restored)
        } finally { fonts.close() }
    }

    @Test
    fun `同源字体覆盖查询跨租约复用且关闭后清空`() = withEpubBook(fontEntries("覆盖文字")) { book ->
        val chapter = book.loadChapter(0)
        val styled = prepareChapterStyles(chapter)
        val fonts = BookFonts { request ->
            val loaded = request.inMemory(::Font)
            LoadedBookFont(loaded.font) { loaded.release() }
        }
        val first = fonts.chapterLease(styled) { book.readFont(it) }
        try {
            assertNotNull(first.resolve(listOf("CacheFont")))
            val count = fonts.coverageCacheCount
            assertTrue(count > 0)
            first.close()
            val second = fonts.chapterLease(styled) { book.readFont(it) }
            try {
                assertNotNull(second.resolve(listOf("CacheFont")))
                assertEquals(count, fonts.coverageCacheCount, "同字节字体新租约复用覆盖查询")
            } finally { second.close() }
        } finally {
            first.close()
            fonts.close()
        }
        assertEquals(0, fonts.coverageCacheCount)
    }

    @Test
    fun `统一内存快照列出各缓存字节并在小预算下清理非页面缓存`() {
        val entries = progressBookEntries(listOf("<p>${"内存预算正文 ".repeat(120)}</p>"), baseCss())
        withEpubBook(entries) { book ->
            runBlocking {
                for (budget in listOf(ChapterCacheBudget(), ChapterCacheBudget(0))) {
                    val job = Job(coroutineContext[Job])
                    val resolver = createFontFamilyResolver()
                    val fonts = BookFonts { null }
                    val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                        cacheBudget = budget)
                    try {
                        reader.setViewport(IntSize(200, 120), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                        awaitChapter(reader, 0)
                        val usage = reader.memoryUsage
                        assertTrue(usage.chapterBytes > 0)
                        assertEquals(
                            usage.chapterBytes + usage.parsedChapterBytes + usage.preparedStyleBytes +
                                usage.paragraphLayoutBytes + usage.encodedImageBytes + usage.inlineImageBytes,
                            usage.totalManagedBytes,
                        )
                        if (budget.maxBytes == 0L) {
                            assertEquals(0L, usage.parsedChapterBytes)
                            assertEquals(0L, usage.preparedStyleBytes)
                            assertEquals(0L, usage.paragraphLayoutBytes)
                        } else {
                            assertTrue(usage.parsedChapterBytes > 0)
                            assertTrue(usage.preparedStyleBytes > 0)
                            assertTrue(reader.paragraphCacheStats.retainedBytes > 0)
                            assertEquals(0L, usage.paragraphLayoutBytes, "已准入页面的段落布局只计一次")
                            assertTrue(usage.parsedChapterBytes < reader.contentCacheStats.parsedBytes)
                            assertTrue(usage.preparedStyleBytes < reader.contentCacheStats.preparedBytes)
                        }
                    } finally {
                        job.cancelAndJoin()
                        fonts.close()
                    }
                }
            }
        }
    }
}

private fun baseCss() = "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:20px}"

private suspend fun awaitNavigation(reader: ReaderSession, index: Int) {
    withTimeout(5_000) {
        while (reader.currentChapterIndex != index || reader.navigationState is ReaderNavigationState.Loading) delay(1)
    }
}

private suspend fun awaitChapter(reader: ReaderSession, index: Int) {
    withTimeout(5_000) {
        while (reader.pageAt(PageTarget(index, null)) == null) {
            check(!reader.currentChapterFailed) { "章节准备失败" }
            delay(1)
        }
    }
}

private fun chapterPages(reader: ReaderSession, index: Int): List<dev.composeepub.demo.layout.ReaderPage> = buildList {
    var page = 0
    while (true) add(reader.pageAt(PageTarget(index, page++)) ?: break)
}

private class ChapterSourceReads(book: EpubBook) {
    private val counts = ConcurrentHashMap<String, Int>()
    init {
        val field = EpubBook::class.java.getDeclaredField("archive").apply { isAccessible = true }
        val archive = field.get(book) as FileSystem
        field.set(book, object : ForwardingFileSystem(archive) {
            override fun source(file: Path): Source {
                counts.merge(file.name, 1, Int::plus)
                return super.source(file)
            }
        })
    }
    fun count(name: String): Int = counts[name] ?: 0
}
