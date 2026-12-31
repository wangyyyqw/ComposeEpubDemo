package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.engine.EpubReadingSession
import dev.composeepub.engine.EpubTextOverlay
import dev.composeepub.engine.EpubTextStyle
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubTocEntry
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderSourceMarkerKind
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicIntegerArray
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.math.roundToInt

/** 从正式 EPUB 打开和会话入口验证位置提交、重排、预取及取消，不读取会话私有状态。 */
class ReaderSessionTest {
    @Test
    fun `固定背景的百分比外边距按正文宽度计算且安全区不重复扣除`() = withSession(
        listOf("<p>山中来信<br/>河面微明<br/>归鸟过桥</p>"),
        """
            body{margin:0 1%;background:url(marker0.png) top center/cover no-repeat fixed}
            p{margin:80% 0;text-align:center;font-size:75%;line-height:130%}
        """,
    ) { reader, book, measurer ->
        val safeTop = 150f / 2.8125f
        val style = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.8f, paragraphSpacing = 30f)
        for ((side, header) in listOf(10f to 30f, 22f to 8f)) {
            val paper = Rect(-side, -safeTop - header, 384f - side, 800f - header)
            val viewport = IntSize((384 - side * 2).toInt(), (745 - header).toInt())
            reader.setEpubContentSize(viewport, measurer, style, 2.8125f, paper, false, safeTop)
            val page = awaitPage(reader)
            assertFalse(page.fullPageArtwork)
            assertEquals(3, page.lines.size)
            page.lines.forEachIndexed { i, line ->
                assertEquals(safeTop + header + viewport.width * .98f * .8f + 19.5f * i, line.rect.top - paper.top, .03f)
                assertEquals(paper.center.x, line.rect.center.x, .1f)
                assertEquals(19.5f, line.rect.height, .03f)
            }
            assertNotNull(page.hitTest(page.lines.last().rect.center, ChapterCfiIndex(book.loadChapter(0))))
        }
    }

    @Test
    fun `固定背景跨页时每页避让安全区且保留连续原文`() = withSession(
        listOf("<p>一二三四</p>".repeat(10)),
        "html{background:url(marker0.png) fixed center/cover}p{line-height:24px;margin:0}",
    ) { reader, _, measurer ->
        val paper = Rect(-10f, -50f, 190f, 150f)
        reader.setEpubContentSize(IntSize(180, 120), measurer, null, 1f, paper, false, safeTop = 30f)
        val first = awaitPage(reader)
        val second = awaitPage(reader, PageTarget(0, 1))
        for (page in listOf(first, second)) {
            assertEquals(0f, page.lines.first().rect.top, .03f)
            assertTrue(page.lines.last().rect.bottom <= paper.bottom)
        }
        assertEquals(first.endOffset, second.firstOffset)
        assertEquals("一二三四".repeat(10), first.sourceText + second.sourceText)
    }

    @Test
    fun `兼容接口传入安全区不重复平移正文卡片和文字命中`() = withSession(
        listOf("<div><h2>制作说明</h2><p>云海</p><p>星河</p></div>"),
        """
            body{margin:0 1%;background:url(marker0.png) no-repeat bottom center fixed;background-size:cover}
            div{margin:.5em 3em 0 1em;padding:1em 0;background:white;border:1px solid black;border-radius:28px}
            h2,p{text-align:center}
        """,
    ) { reader, book, measurer ->
        val paper = Rect(-10f, -83.2f, 374f, 770.13f)
        val viewport = IntSize(364, 715)
        val style = CssReaderStyle(fontSize = 20f)
        reader.setEpubContentSize(viewport, measurer, style, 2.8125f, paper, false)
        val original = awaitPage(reader)
        val card = original.borders.single().rect
        assertEquals(10f, card.top, .02f)
        val safeTop = 150f / 2.8125f
        reader.setEpubContentSize(viewport, measurer, style, 2.8125f, paper, false, safeTop)
        val page = awaitPage(reader)
        assertFalse(page.fullPageArtwork)
        val moved = page.borders.single().rect
        assertEquals(card.top, moved.top, .02f)
        assertEquals(card.bottom, moved.bottom, .02f)
        assertEquals(23.64f, moved.left, .02f)
        assertEquals(viewport.width - 63.64f, moved.right, .02f)
        val heading = page.lines.first().rect
        assertEquals(original.lines.first().rect.top, heading.top, .02f)
        assertNotNull(page.hitTest(heading.center, ChapterCfiIndex(book.loadChapter(0))))
    }

    @Test
    fun `四角阅读值使用当前Session页序和实际全书进度`() = withSession(
        listOf("<p>${"页序验证文本。".repeat(600)}</p>", "<p>第二章正文。</p>"),
    ) { reader, _, measurer ->
        reader.setViewport(IntSize(160, 110), measurer, ReaderPreferences().readerStyle())
        awaitPage(reader)

        assertEquals("会话测试", reader.cornerValue(ReaderCornerContent.BookTitle))
        assertEquals("第 1 章", reader.cornerValue(ReaderCornerContent.ChapterTitle))
        assertEquals("第 1 页", reader.cornerValue(ReaderCornerContent.ChapterPage))
        assertNull(reader.cornerValue(ReaderCornerContent.Hidden))
        assertEquals("${(assertNotNull(reader.readingPercent) * 100).roundToInt()}%",
            reader.cornerValue(ReaderCornerContent.Progress))

        awaitPage(reader, PageTarget(0, 1))
        reader.commit(PageTarget(0, 1))
        assertEquals(2, reader.currentChapterPageNumber)
        assertEquals("第 2 页", reader.cornerValue(ReaderCornerContent.ChapterPage))

        reader.jumpToChapter(1)
        awaitNavigation(reader)
        awaitPage(reader)
        assertEquals("第 2 章", reader.cornerValue(ReaderCornerContent.ChapterTitle))
        assertEquals("第 1 页", reader.cornerValue(ReaderCornerContent.ChapterPage))
        assertEquals("${(assertNotNull(reader.readingPercent) * 100).roundToInt()}%",
            reader.cornerValue(ReaderCornerContent.Progress))
    }

    @Test
    fun `阅读字号行高及四边距重排保留稳定原文CFI比例且不重复保存`() {
        val positions = mutableListOf<String>()
        withSession(listOf("<p>${"原文段落 abcd ".repeat(150)}</p>"), "p { font-size:inherit;line-height:inherit;text-align: left; }",
            onPositionChanged = positions::add) { reader, book, measurer ->
            val initial = ReaderPreferences()
            val paper = IntSize(200, 130)
            val viewport = readerPaperGeometry(paper, 1f, initial.margins, initial.cornerInfo).viewport
            reader.setViewport(viewport, measurer, CssReaderStyle(fontSize = initial.fontSizePx))
            awaitPage(reader)
            reader.commit(PageTarget(0, 3))
            val anchor = assertNotNull(reader.readingCfi)
            val percent = assertNotNull(reader.readingPercent)
            val saved = positions.toList()
            val choices = listOf(ReaderPreferences(24f, 2f, ReaderContentMargins(3f, 6f, 31f, 9f)), initial)
            for (preferences in choices) {
                val geometry = readerPaperGeometry(paper, 1f, preferences.margins, preferences.cornerInfo)
                val style = CssReaderStyle(fontSize = preferences.fontSizePx, lineHeightMultiplier = preferences.lineHeightMultiplier)
                reader.setViewport(geometry.viewport, measurer, style)
                val page = awaitPage(reader)
                assertEquals(geometry.viewport.width, page.viewportWidth)
                assertEquals(geometry.viewport.height, page.viewportHeight)
                assertEquals(preferences.fontSizePx.sp, page.lines.first().textLayout.layoutInput.style.fontSize)
                assertEquals((preferences.fontSizePx * preferences.lineHeightMultiplier).sp,
                    page.lines.first().textLayout.layoutInput.style.lineHeight)
                val pages = chapterPages(reader, 0)
                assertSame(page, pages[assertNotNull(ChapterPageIndex(book.loadChapter(0), pages).pageForCfi(anchor))])
                assertEquals(anchor, reader.readingCfi)
                assertEquals(percent, reader.readingPercent)
                assertEquals(saved, positions)
                val version = reader.navigationVersion
                reader.setViewport(geometry.viewport, measurer, style.copy())
                assertSame(page, reader.currentPage)
                assertEquals(version, reader.navigationVersion)
            }
        }
    }

    @Test
    fun `相同视口只改阅读样式也会重排且作者rem随根字号解算`() = withSession(
        listOf("<p>正文 abc</p><img src=\"marker0.png\"/>"),
        "p { font-size:inherit;line-height:inherit;text-align: left; } img { display: block; width: 1rem; height: 1rem; }",
    ) { reader, _, measurer ->
        val viewport = IntSize(200, 150)
        reader.setViewport(viewport, measurer)
        val legacy = awaitPage(reader)
        assertEquals(18f, legacy.images.single().contentRect.width)
        assertEquals(18.sp, legacy.lines.first().textLayout.layoutInput.style.fontSize)
        reader.setViewport(viewport, measurer, CssReaderStyle(fontSize = 17f))
        val first = awaitPage(reader)
        assertEquals(17f, first.images.single().contentRect.width)
        assertEquals(17.sp, first.lines.first().textLayout.layoutInput.style.fontSize)
        val cfi = reader.currentCfi
        val version = reader.navigationVersion
        reader.setViewport(viewport, measurer, CssReaderStyle(fontSize = 22.5f, lineHeightMultiplier = 1.8f))
        val second = awaitPage(reader)
        assertEquals(version + 1, reader.navigationVersion)
        assertEquals(22.5f, second.images.single().contentRect.width)
        assertEquals(22.5.sp, second.lines.first().textLayout.layoutInput.style.fontSize)
        assertEquals(40.5.sp, second.lines.first().textLayout.layoutInput.style.lineHeight)
        assertEquals(cfi, reader.currentCfi)
        assertEquals(first.sourceText, second.sourceText)
    }

    @Test
    fun `正式阅读未声明行高的预格式块继承阅读级联基准`() = withSession(
        listOf("<pre>组件 abc</pre><p>普通正文 abc</p>"), "pre { margin: 0; } p { font-size:inherit;line-height:inherit;text-align: left; }",
    ) { reader, _, measurer ->
        reader.setViewport(IntSize(200, 150), measurer)
        val legacy = awaitPage(reader)
        assertEquals((18f * 1.6f).sp, legacy.lines.first().textLayout.layoutInput.style.lineHeight)
        reader.setViewport(IntSize(200, 150), measurer, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 2f))
        val page = awaitPage(reader)
        assertEquals(34.sp, page.lines.first().textLayout.layoutInput.style.lineHeight)
        assertEquals(17.sp, page.lines.first().textLayout.layoutInput.style.fontSize)
        assertEquals(34.sp, page.lines.last().textLayout.layoutInput.style.lineHeight)
    }

    @Test
    fun `正式阅读结构化预格式组件显式normal保留字体行高`() = withSession(
        listOf("<pre>组件 abc</pre><p>普通正文 abc</p>"),
        "pre { margin:0; line-height:normal; text-align:center; } p { font-size:inherit;line-height:inherit;text-align:left; }",
    ) { reader, _, measurer ->
        reader.setViewport(IntSize(200, 150), measurer)
        val legacy = awaitPage(reader)
        assertEquals(TextUnit.Unspecified, legacy.lines.first().textLayout.layoutInput.style.lineHeight)
        reader.setViewport(IntSize(200, 150), measurer, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 2f))
        val page = awaitPage(reader)
        assertEquals(TextUnit.Unspecified, page.lines.first().textLayout.layoutInput.style.lineHeight)
        assertEquals(17.sp, page.lines.first().textLayout.layoutInput.style.fontSize)
        assertEquals(34.sp, page.lines.last().textLayout.layoutInput.style.lineHeight)
        assertEquals(legacy.sourceText, page.sourceText)
    }

    @Test
    fun `旧样式正在解码时新设置取消旧结果并仅发布最新阅读样式`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val decodes = AtomicInteger()
        val positions = mutableListOf<String>()
        withSession(listOf("<p>稳定原文 abc</p><img src=\"marker0.png\"/>"),
            "p { font-size:inherit;line-height:inherit;text-align: left; } img { display: block; width: 8px; height: 8px; }",
            decodeImage = {
                if (decodes.incrementAndGet() == 1) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试未释放旧样式解码" }
                }
                null
            }, onPositionChanged = positions::add) { reader, _, measurer ->
            try {
                val viewport = IntSize(200, 140)
                reader.setViewport(viewport, measurer, CssReaderStyle(fontSize = 17f))
                withTimeout(5_000) { started.await() }
                reader.setViewport(viewport, measurer, CssReaderStyle(fontSize = 25f, lineHeightMultiplier = 2f))
                assertNull(reader.currentPage)
                assertTrue(positions.isEmpty())
                release.countDown()
                val page = awaitPage(reader)
                assertEquals(25.sp, page.lines.first().textLayout.layoutInput.style.fontSize)
                assertEquals(50.sp, page.lines.first().textLayout.layoutInput.style.lineHeight)
                assertEquals("稳定原文 abc", page.lines.single().textLayout.layoutInput.text.text)
                assertEquals(listOf(reader.currentCfi), positions)
                assertNotNull(page.images.single().cfi)
            } finally { release.countDown() }
        }
    }

    @Test
    fun `零长度纯图页在连续视口变化后保留已提交图片`() = withSession(
        listOf((0..2).joinToString("") { "<img id=\"image$it\" src=\"marker0.png\"/>" }),
        "img { display: block; break-after: page; width: 24px; height: 36px; }",
    ) { reader, _, measurer ->
        reader.setViewport(IntSize(100, 50), measurer)
        awaitPage(reader, PageTarget(0, null))
        val pages = chapterPages(reader, 0)
        assertEquals(3, pages.size)
        assertTrue(pages.all { it.firstOffset == 0 && it.endOffset == 0 })
        reader.commit(PageTarget(0, 1))
        val anchor = assertNotNull(reader.currentPage?.images?.single()?.cfi)
        assertTrue(reader.isCfiOnCurrentPage(anchor))
        assertFalse(reader.isCfiOnCurrentPage(assertNotNull(pages[0].images.single().cfi)))

        for (width in listOf(140, 80, 100)) {
            reader.prepareTarget(PageTarget(0, 2))
            reader.setViewport(IntSize(width, 60), measurer)
            assertEquals(anchor, awaitPage(reader).images.single().cfi)
            assertTrue(reader.isCfiOnCurrentPage(anchor))
        }
    }

    @Test
    fun `文本变宽再还原沿用原始 CFI 且准备和无效提交不移动位置`() = withSession(
        listOf("<p>${"甲乙丙丁".repeat(120)}</p>"),
    ) { reader, book, measurer ->
        val narrow = IntSize(72, 44)
        reader.setViewport(narrow, measurer)
        awaitPage(reader, PageTarget(0, 4))
        val originalPages = chapterPages(reader, 0)
        assertTrue(originalPages.size > 4)
        reader.commit(PageTarget(0, 3))
        val original = assertNotNull(reader.currentPage)
        assertSame(originalPages[3], original)
        val anchor = assertNotNull(ChapterPageIndex(book.loadChapter(0), originalPages).cfiForPage(3))
        reader.prepareTarget(PageTarget(0, 4))
        reader.commit(PageTarget(0, -1))
        assertSame(original, reader.currentPage)

        reader.setViewport(IntSize(131, 44), measurer)
        val wider = awaitPage(reader)
        val widePages = chapterPages(reader, 0)
        val expected = ChapterPageIndex(book.loadChapter(0), widePages).pageForCfi(anchor)
        assertSame(wider, reader.pageAt(PageTarget(0, assertNotNull(expected))))
        assertTrue(wider.firstOffset < original.firstOffset)

        reader.setViewport(narrow, measurer)
        val restored = awaitPage(reader)
        assertEquals(original.firstOffset, restored.firstOffset)
        assertEquals(original.sourceText, restored.sourceText)
    }

    @Test
    fun `没有页首 CFI 的硬换行页经合页重排仍回到同一原文换行`() = withSession(
        listOf("<p>A\n\nB</p>"), "p { white-space: pre; }",
    ) { reader, book, measurer ->
        val narrow = IntSize(200, 24)
        reader.setViewport(narrow, measurer)
        awaitPage(reader, PageTarget(0, null))
        val pages = chapterPages(reader, 0)
        val blankPage = pages.indexOfFirst { page ->
            page.lines.all { it.sourceRuns.isEmpty() } && page.lines.any { line ->
                line.sourceMarkers.any { it.kind == ReaderSourceMarkerKind.HardBreak }
            }
        }
        assertTrue(blankPage >= 0)
        assertNull(pages[blankPage].firstCfi)
        val anchor = assertNotNull(ChapterPageIndex(book.loadChapter(0), pages).cfiForPage(blankPage))
        reader.commit(PageTarget(0, blankPage))
        assertTrue(reader.isCfiOnCurrentPage(anchor))

        reader.setViewport(IntSize(200, 80), measurer)
        assertEquals("A\n\nB", awaitPage(reader).sourceText)
        assertTrue(reader.isCfiOnCurrentPage(anchor))
        reader.setViewport(narrow, measurer)
        val restored = awaitPage(reader)
        awaitPage(reader, PageTarget(0, null))
        val restoredPages = chapterPages(reader, 0)
        assertSame(restoredPages[blankPage], restored)
        assertEquals(anchor, ChapterPageIndex(book.loadChapter(0), restoredPages).cfiForPage(blankPage))
        assertTrue(reader.isCfiOnCurrentPage(anchor))
    }

    @Test
    fun `书签页命中校验包路径真实内点且重排不比较页首字符串`() = withSession(
        listOf("<p>${"abcdefghij ".repeat(90)}</p>", "<p>下一章正文</p>"), "p { text-align:left; }",
    ) { reader, book, measurer ->
        val cfi = assertNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(listOf(1, 0, 0), 5))
        assertFalse(reader.isCfiOnCurrentPage(cfi))
        reader.setViewport(IntSize(140, 60), measurer)
        awaitPage(reader)
        assertTrue(cfi != reader.currentCfi)
        assertTrue(reader.isCfiOnCurrentPage(cfi))
        val other = assertNotNull(ChapterCfiIndex(book.loadChapter(1)).pointAt(listOf(1, 0, 0), 2))
        assertFalse(reader.isCfiOnCurrentPage(other))
        assertFalse(reader.isCfiOnCurrentPage("epubcfi(/6/2[wrong]!/4/2/1:5)"))
        assertFalse(reader.isCfiOnCurrentPage("epubcfi(/6/2!/4/2/1:99999)"))
        val far = assertNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(listOf(1, 0, 0), 500))
        assertFalse(reader.isCfiOnCurrentPage(far))
        reader.navigate(ReaderNavigationTarget.Cfi(far))
        awaitNavigation(reader)
        assertTrue(reader.isCfiOnCurrentPage(far))
        assertFalse(reader.isCfiOnCurrentPage(cfi))
        val targetPage = assertNotNull(reader.currentPage)
        awaitPage(reader, PageTarget(0, null))
        val completedPages = chapterPages(reader, 0)
        assertTrue(completedPages.size > 1)
        assertTrue(completedPages.any { it === targetPage })
        assertSame(targetPage, reader.currentPage)
        assertTrue(completedPages.zipWithNext().all { (previous, next) ->
            previous.firstOffset < next.firstOffset && previous.endOffset <= next.endOffset
        }, "目标导航后的已交付页必须保持原文边界递增，不能重复或跳过页面")
        for (width in listOf(240, 95, 140)) {
            reader.setViewport(IntSize(width, 80), measurer)
            awaitPage(reader)
            assertTrue(reader.isCfiOnCurrentPage(far))
            assertEquals(far, reader.readingCfi)
        }
    }

    @Test
    fun `从中间章恢复先交付下一章再预排前章且反向翻页重排后次序反转`() {
        val firstNeighbor = AtomicInteger(-1)
        val center = AtomicInteger(2)
        withSession(
            (0..3).map { "<p>章节$it</p><img src='marker$it.png'/>" },
            "img { display: block; width: 8px; height: 8px; }",
            initialCfi = "epubcfi(/6/6[chapter2]!/4/2/1:0)",
            decodeImage = { bytes ->
                val index = bytes.single().toInt()
                if (index != center.get()) firstNeighbor.compareAndSet(-1, index)
                null
            },
        ) { reader, _, measurer ->
            reader.setViewport(IntSize(200, 80), measurer)
            awaitPage(reader, PageTarget(1, null))
            assertNotNull(reader.pageAt(PageTarget(3, 0)))
            assertEquals(3, firstNeighbor.get())
            assertTrue(reader.turnPage(false))
            awaitPage(reader, PageTarget(0, null))

            center.set(1)
            firstNeighbor.set(-1)
            reader.setViewport(IntSize(210, 80), measurer)
            awaitPage(reader, PageTarget(2, null))
            assertNotNull(reader.pageAt(PageTarget(0, 0)))
            assertEquals(0, firstNeighbor.get())
        }
    }

    @Test
    fun `目录跳转保留最近翻页方向并在书首仍准备唯一邻章`() {
        val reverseNeighbor = CompletableDeferred<Int>()
        val forwardNeighbor = CompletableDeferred<Int>()
        withSession(
            List(13) { "<p>章$it 首页</p><img src='marker$it.png'/>" +
                "<p style='page-break-before:always'>章$it 末页</p>" },
            "img { display:block; width:8px; height:8px }",
            initialCfi = "epubcfi(/6/10[chapter4]!/4/2/1:0)",
            decodeImage = { bytes ->
                val chapter = bytes.single().toInt()
                if (chapter == 6 || chapter == 8) reverseNeighbor.complete(chapter)
                if (chapter == 10 || chapter == 12) forwardNeighbor.complete(chapter)
                null
            },
        ) { reader, _, measurer ->
            reader.setViewport(IntSize(200, 80), measurer)
            awaitPage(reader)
            assertEquals(4, reader.currentChapterIndex)
            assertTrue(reader.turnPage(false))
            assertEquals(3, reader.currentChapterIndex)

            reader.jumpToChapter(7)
            awaitNavigation(reader)
            assertEquals(7, reader.currentChapterIndex)
            assertEquals(6, withTimeout(5_000) { reverseNeighbor.await() })
            val last = awaitPage(reader, PageTarget(6, null))
            assertTrue(last.sourceText.contains("章6 末页"))
            assertTrue(reader.turnPage(false))
            assertSame(last, reader.currentPage)
            assertEquals(assertNotNull(last.firstCfi), reader.readingCfi)

            reader.jumpToChapter(0)
            awaitNavigation(reader)
            assertEquals(0, reader.currentChapterIndex)
            awaitPage(reader, PageTarget(1, 0))
            assertTrue(reader.turnPage(true))
            assertEquals(0, reader.currentChapterIndex)
            assertEquals(1, reader.currentPageIndex)

            reader.jumpToChapter(11)
            awaitNavigation(reader)
            assertEquals(11, reader.currentChapterIndex)
            assertEquals(12, withTimeout(5_000) { forwardNeighbor.await() })
        }
    }

    @Test
    fun `取消无动画跨章请求后释放目标保护且原页仍可继续翻页`() {
        val started = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        withSession(listOf("<p>甲</p>", "<img src='marker1.png'/><p>乙</p>"),
            cacheBudget = ChapterCacheBudget(0), decodeImage = {
                started.complete(Unit)
                check(gate.await(5, TimeUnit.SECONDS))
                null
            }) { reader, _, measurer ->
            reader.setViewport(IntSize(200, 80), measurer)
            val origin = awaitPage(reader)
            try {
                coroutineScope {
                    val turn = launch { reader.turnPage(true) }
                    withTimeout(5_000) { started.await() }
                    turn.cancelAndJoin()
                }
                assertSame(origin, reader.currentPage)
                assertTrue(1 in reader.cacheUsage.skippedChapters)
            } finally { gate.countDown() }
            assertTrue(reader.turnPage(true))
            assertEquals(1, reader.currentChapterIndex)
        }
    }

    @Test
    fun 无人等待时稳定页不查询优先级且有竞争时高优先级先运行() = runBlocking {
        val scheduler = PaginationScheduler()
        val current = Any()
        val next = Any()
        scheduler.acquire(current) { 1 }
        scheduler.checkpoint(current) { error("没有其他排版任务") }
        val order = mutableListOf<String>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.acquire(next) { 3 }
            order.add("目标章")
            scheduler.release(next)
        }
        scheduler.checkpoint(current) { 1 }
        order.add("原章节")
        scheduler.release(current)
        job.join()
        assertEquals(listOf("目标章", "原章节"), order)
    }

    @Test
    fun `快速反转方向后稳定页边界按新方向重排邻章`() = runBlocking {
        val scheduler = PaginationScheduler()
        val current = Any()
        val forward = Any()
        val reverse = Any()
        var direction = 1
        val order = mutableListOf<String>()
        scheduler.acquire(current) { 2 }
        val forwardJob = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.acquire(forward) { if (direction > 0) 2 else 1 }
            order += "前向邻章"
            scheduler.release(forward)
        }
        val reverseJob = launch(start = CoroutineStart.UNDISPATCHED) {
            scheduler.acquire(reverse) { if (direction < 0) 2 else 1 }
            order += "反向邻章"
            scheduler.release(reverse)
        }

        direction = -1
        scheduler.checkpoint(current) { 2 }
        assertEquals(listOf("反向邻章"), order)
        scheduler.release(current)
        forwardJob.join()
        reverseJob.join()
        assertEquals(listOf("反向邻章", "前向邻章"), order)
    }

    @Test
    fun `显式后退取消尚未交付的正向预排且只提交上一章末页`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val markerStarts = AtomicIntegerArray(3)
        withSession(
            listOf("<p>前章首页</p><p style='page-break-before:always'>前章末页</p>",
                "<p>当前章</p>", "<img src='marker2.png'/><p>下一章</p><img src='marker1.png'/>"),
            initialCfi = "epubcfi(/6/4[chapter1]!/4/2/1:0)",
            decodeImage = {
                if (it.single().toInt() == 2) {
                    markerStarts.incrementAndGet(2)
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS))
                } else markerStarts.incrementAndGet(1)
                null
            },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(200, 80), measurer)
                withTimeout(5_000) { started.await() }
                val origin = awaitPage(reader)
                val target = assertNotNull(reader.adjacent(-1))
                assertEquals(PageTarget(0, null), target)
                reader.prepareTarget(target)
                release.countDown()
                val last = awaitPage(reader, target)
                assertSame(origin, reader.currentPage)
                assertEquals(1, markerStarts[2], "应观察到一次已启动的相邻章预排")
                assertEquals(0, markerStarts[1], "取消后不能继续解码反方向的章尾图片")
                assertTrue(last.sourceText.contains("前章末页"))
                reader.commit(target)
                assertSame(last, reader.currentPage)
                assertNull(reader.pageAt(PageTarget(2, 0)))
            } finally { release.countDown() }
        }
    }

    @Test
    fun 快速跨章折返只提交目标位置且复用两章热页() {
        val saved = mutableListOf<String>()
        val decodes = AtomicIntegerArray(4)
        withSession(
            (0..3).map { "<p>章节$it</p><img src='marker$it.png'/>" },
            "img { display: block; width: 8px; height: 8px; }",
            initialCfi = "epubcfi(/6/4[chapter1]!/4/2/1:0)",
            onPositionChanged = saved::add,
            decodeImage = { bytes -> decodes.incrementAndGet(bytes.single().toInt()); null },
        ) { reader, _, measurer ->
            reader.setViewport(IntSize(200, 80), measurer)
            val left = awaitPage(reader, PageTarget(1, null))
            val right = awaitPage(reader, PageTarget(2, null))
            assertSame(left, reader.currentPage)
            val warmDecodeCounts = listOf(decodes[1], decodes[2])
            assertTrue(warmDecodeCounts.all { it > 0 }, "两章热页都必须先完成一次图片解码")
            saved.clear()
            val expected = mutableListOf<String>()
            val elapsedNanos = mutableListOf<Long>()
            repeat(8) { step ->
                val forward = step % 2 == 0
                val target = if (forward) PageTarget(2, 0) else PageTarget(1, null)
                assertEquals(target, reader.adjacent(if (forward) 1 else -1))
                val startedAt = System.nanoTime()
                assertTrue(reader.turnPage(forward))
                elapsedNanos += System.nanoTime() - startedAt
                assertSame(if (forward) right else left, reader.currentPage)
                expected += assertNotNull(reader.currentCfi)
                assertEquals(expected, saved)
            }
            assertEquals(warmDecodeCounts, listOf(decodes[1], decodes[2]),
                "热页折返不得重复解码正文图片")
            val sorted = elapsedNanos.sorted()
            val medianNanos = (sorted[sorted.size / 2 - 1] + sorted[sorted.size / 2]) / 2
            println("热页折返耗时（纳秒）$elapsedNanos，中位数=$medianNanos，最大值=${sorted.last()}")
            awaitPage(reader, PageTarget(0, null))
            assertEquals(setOf(0, 1, 2), reader.cacheUsage.retainedChapters)
            assertNull(reader.pageAt(PageTarget(3, 0)))
            assertEquals(expected, saved)
        }
    }

    @Test
    fun 视口重排使已启动的邻章预排失效并只发布新视口页面() {
        val oldStarted = CompletableDeferred<Unit>()
        val newStarted = CompletableDeferred<Unit>()
        val releaseOld = CountDownLatch(1)
        val releaseNew = CountDownLatch(1)
        val markerStarts = AtomicIntegerArray(4)
        withSession(
            listOf("<p>前章</p>", "<p>当前章</p>", "<img src='marker2.png'/><p>邻章正文</p><img src='marker3.png'/>", "<p>末章</p>"),
            "img { display: block; width: 8px; height: 8px; }",
            initialCfi = "epubcfi(/6/4[chapter1]!/4/2/1:0)",
            decodeImage = { bytes ->
                when (bytes.single().toInt()) {
                    2 -> when (markerStarts.incrementAndGet(2)) {
                        1 -> { oldStarted.complete(Unit); check(releaseOld.await(5, TimeUnit.SECONDS)) }
                        2 -> { newStarted.complete(Unit); check(releaseNew.await(5, TimeUnit.SECONDS)) }
                    }
                    3 -> markerStarts.incrementAndGet(3)
                }
                null
            },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(200, 80), measurer)
                awaitPage(reader, PageTarget(1, null))
                withTimeout(5_000) { oldStarted.await() }

                reader.setViewport(IntSize(240, 100), measurer)
                releaseOld.countDown()
                withTimeout(5_000) { newStarted.await() }
                assertNull(reader.pageAt(PageTarget(2, 0)), "旧代次预排页不得在新代次解码期间发布")

                releaseNew.countDown()
                val neighbor = awaitPage(reader, PageTarget(2, 0))
                assertEquals(240, neighbor.viewportWidth)
                assertEquals(100, neighbor.viewportHeight)
                assertEquals(2, markerStarts[2], "应分别观察到旧代次已启动和新代次重新预排")
                assertEquals(1, markerStarts[3], "旧代次取消后不应继续解码邻章尾部图片")
            } finally {
                releaseOld.countDown()
                releaseNew.countDown()
            }
        }
    }

    @Test
    fun `跨章翻页只保留当前前后章且返回淘汰章节会重新加载`() {
        val loads = AtomicIntegerArray(6)
        withSession(
            (0..5).map { "<p>章节$it</p><img src=\"marker$it.png\"/>" },
            "img { display: block; width: 8px; height: 8px; }",
            decodeImage = { bytes -> loads.incrementAndGet(bytes.single().toInt()); null },
        ) { reader, _, measurer ->
            reader.setViewport(IntSize(200, 80), measurer)
            val first = awaitPage(reader)
            awaitPage(reader, PageTarget(1, 0))
            reader.prepareTarget(PageTarget(5, 0))
            for (chapter in 1..3) {
                val target = assertNotNull(reader.adjacent(1))
                assertEquals(PageTarget(chapter, 0), target)
                reader.prepareTarget(target)
                awaitPage(reader, target)
                reader.commit(target)
                awaitPage(reader, PageTarget(chapter + 1, 0))
            }
            assertNull(reader.pageAt(PageTarget(0, 0)))
            assertNull(reader.pageAt(PageTarget(1, 0)))
            assertNotNull(reader.pageAt(PageTarget(2, 0)))
            assertNotNull(reader.pageAt(PageTarget(4, 0)))
            assertNull(reader.pageAt(PageTarget(5, 0)))
            assertEquals(0, loads[5])

            for (chapter in 2 downTo 0) {
                val target = assertNotNull(reader.adjacent(-1))
                // null 继续表示后退到上一章末页，不能改成章首页。
                assertEquals(PageTarget(chapter, null), target)
                reader.prepareTarget(target)
                awaitPage(reader, target)
                reader.commit(target)
            }
            assertTrue(first !== reader.currentPage)
            assertEquals(2, loads[0])
            assertEquals(2, loads[1])
            assertNull(reader.pageAt(PageTarget(2, 0)))
        }
    }

    @Test
    fun `重排取消中的旧解码结束后只能发布新视口结果`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val decodes = AtomicInteger()
        val positions = mutableListOf<String>()
        withSession(
            listOf("<img src=\"marker0.png\"/>"),
            "img { display: block; width: 24px; height: 36px; }",
            decodeImage = {
                if (decodes.incrementAndGet() == 1) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试未释放旧图片解码" }
                }
                null
            },
            onPositionChanged = { positions.add(it) },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(100, 50), measurer)
                withTimeout(5_000) { started.await() }
                reader.setViewport(IntSize(150, 70), measurer)
                assertNull(reader.currentPage)
                assertNull(reader.currentCfi)
                assertTrue(positions.isEmpty())
                release.countDown()
                val current = awaitPage(reader)
                assertEquals(150, current.viewportWidth)
                assertEquals(70, current.viewportHeight)
                assertEquals(2, decodes.get())
                assertEquals(listOf(reader.currentCfi), positions)
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `初始 CFI 恢复任意章内点且重排准备均不重复持久位置`() {
        val initial = "epubcfi(/6/6[chapter2]!/4/2/1:90)"
        val positions = mutableListOf<String>()
        withSession(
            (0..3).map { "<p>${"甲乙丙丁".repeat(120)}</p>" },
            initialCfi = initial, onPositionChanged = { positions.add(it) },
        ) { reader, book, measurer ->
            assertNull(reader.currentCfi)
            assertTrue(positions.isEmpty())
            for (width in listOf(72, 131, 72)) {
                reader.setViewport(IntSize(width, 44), measurer)
                val page = awaitPage(reader)
                assertEquals("OPS/chapter2.xhtml", page.chapterPath)
                val pages = chapterPages(reader, 2)
                val target = ChapterPageIndex(book.loadChapter(2), pages).pageForCfi(initial)
                assertSame(page, reader.pageAt(PageTarget(2, assertNotNull(target))))
                assertEquals(initial, reader.readingCfi)
                assertEquals(listOf(initial), positions)
            }
            reader.prepareTarget(PageTarget(1, 0))
            awaitPage(reader, PageTarget(1, 0))
            reader.commit(PageTarget(2, -1))
            assertEquals(listOf(initial), positions)
            reader.commit(PageTarget(2, 0))
            val expected = ChapterPageIndex(book.loadChapter(2), chapterPages(reader, 2)).cfiForPage(0)
            assertEquals(expected, reader.currentCfi)
            assertEquals(listOf(initial, expected), positions)
        }
    }

    @Test
    fun `显式恢复非相邻纯图章并保留重排原文锚点`() {
        val image = "epubcfi(/6/8[chapter3]!/4/4[image1])"
        val positions = mutableListOf<String>()
        withSession(
            listOf("<p>开篇</p>", "<p>前章</p>", "<p>邻章</p>",
                (0..2).joinToString("") { "<img id=\"image$it\" src=\"marker3.png\"/>" }),
            "img { display: block; break-after: page; width: 24px; height: 36px; }",
            onPositionChanged = { positions.add(it) },
        ) { reader, _, measurer ->
            reader.setViewport(IntSize(100, 50), measurer)
            awaitPage(reader)
            val previous = assertNotNull(reader.currentCfi)
            reader.restoreCfi(image)
            assertNull(reader.currentPage)
            assertNull(reader.currentCfi)
            assertEquals(previous, reader.readingCfi)
            for (width in listOf(100, 140, 80)) {
                reader.setViewport(IntSize(width, 50), measurer)
                val page = awaitPage(reader)
                assertEquals("OPS/chapter3.xhtml", page.chapterPath)
                assertEquals(0, page.firstOffset)
                assertEquals(0, page.endOffset)
                assertEquals("epubcfi(/6/8!/4/4[image1])", page.images.single().cfi)
                assertEquals(image, reader.readingCfi)
                assertEquals(listOf(previous, image), positions)
            }
            assertNull(reader.pageAt(PageTarget(0, 0)))
        }
    }

    @Test
    fun `初始硬换行 CFI 经合页和拆页仍定位空白来源页`() {
        val initial = "epubcfi(/6/4[chapter1]!/4/2/1:2)"
        val positions = mutableListOf<String>()
        withSession(
            listOf("<p>开篇</p>", "<p>A\n\nB</p>"), "p { white-space: pre; }",
            initialCfi = initial, onPositionChanged = { positions.add(it) },
        ) { reader, _, measurer ->
            val narrow = IntSize(200, 24)
            reader.setViewport(narrow, measurer)
            val original = awaitPage(reader)
            assertTrue(original.lines.all { it.sourceRuns.isEmpty() })
            assertTrue(original.lines.any { line -> line.sourceMarkers.any { it.kind == ReaderSourceMarkerKind.HardBreak } })
            reader.setViewport(IntSize(200, 80), measurer)
            assertEquals("A\n\nB", awaitPage(reader).sourceText)
            reader.setViewport(narrow, measurer)
            assertEquals(original.sourceText, awaitPage(reader).sourceText)
            assertEquals(initial, reader.readingCfi)
            assertEquals(listOf(initial), positions)
        }
    }

    @Test
    fun `坏正文端点回目标章首而坏包路径回书首`() {
        val positions = mutableListOf<String>()
        withSession(
            (0..2).map { "<p>章节$it</p>" },
            initialCfi = "epubcfi(/6/6[chapter2]!/4/2/1:99999)",
            onPositionChanged = { positions.add(it) },
        ) { reader, book, measurer ->
            reader.setViewport(IntSize(200, 80), measurer)
            assertEquals("OPS/chapter2.xhtml", awaitPage(reader).chapterPath)
            val third = ChapterPageIndex(book.loadChapter(2), chapterPages(reader, 2)).cfiForPage(0)
            assertEquals(third, reader.currentCfi)
            reader.restoreCfi("epubcfi(/6/6[chapter2]!bad-endpoint)")
            assertEquals("OPS/chapter2.xhtml", awaitPage(reader).chapterPath)
            assertEquals(third, reader.currentCfi)
            for (invalid in listOf("epubcfi(/6/6[other]!/4/2/1:0)", "不是 CFI")) {
                reader.restoreCfi(invalid)
                assertEquals("OPS/chapter0.xhtml", awaitPage(reader).chapterPath)
                assertEquals(ChapterPageIndex(book.loadChapter(0), chapterPages(reader, 0)).cfiForPage(0), reader.currentCfi)
            }
            assertEquals(4, positions.size)
            assertEquals(listOf(third, third), positions.take(2))
        }
    }

    @Test
    fun `恢复取消旧章及目标失败均不发布错误持久位置`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val positions = mutableListOf<String>()
        val decodes = AtomicInteger()
        val target = "epubcfi(/6/8[chapter3]!/4/2/1:1)"
        withSession(
            (0..4).map { "<p>章节$it</p><img src=\"marker$it.png\"/>" },
            decodeImage = { bytes ->
                if (bytes.single().toInt() == 0 && decodes.incrementAndGet() == 1) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试未释放旧章节解码" }
                }
                check(bytes.single().toInt() != 4) { "模拟目标章节图片解码失败" }
                null
            },
            onPositionChanged = { positions.add(it) },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(200, 80), measurer)
                withTimeout(5_000) { started.await() }
                reader.restoreCfi(target)
                assertNull(reader.currentCfi)
                assertTrue(positions.isEmpty())
                release.countDown()
                assertEquals("OPS/chapter3.xhtml", awaitPage(reader).chapterPath)
                assertEquals(target, reader.readingCfi)
                assertEquals(listOf(target), positions)
                reader.restoreCfi("epubcfi(/6/10[chapter4]!/4/2/1:0)")
                withTimeout(5_000) { while (!reader.currentChapterFailed) delay(1) }
                assertNull(reader.currentPage)
                assertNull(reader.currentCfi)
                assertEquals(target, reader.readingCfi)
                assertEquals(listOf(target), positions)
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `小预算拒绝长章预取不空转但显式前进可读且反向重载 CFI 稳定`() {
        val loads = AtomicIntegerArray(3)
        val release = CountDownLatch(1)
        val tracker = SessionFontTracker { request ->
            if (request.style == FontStyle.Italic) {
                check(release.await(5, TimeUnit.SECONDS)) { "预算测试的后文字体闸门未释放" }
            }
        }
        withSession(
            listOf("<p>开篇</p><img src=\"marker0.png\"/>",
                "<p>${"甲乙丙丁".repeat(600)}</p><p class='tail'>后文</p><img src=\"marker1.png\"/>",
                "<p>后章</p><img src=\"marker2.png\"/>"),
            """
                @font-face { font-family: 书内; src: url(font1.otf); }
                @font-face { font-family: 补字; src: url(font2.otf); }
                @font-face { font-family: 后文; src: url(font3.otf); font-style: italic; }
                p { font-family: 书内, 补字, serif; }
                .tail { font-family: 后文; font-style: italic; }
                img { display: block; width: 8px; height: 8px; }
            """.trimIndent(),
            decodeImage = { loads.incrementAndGet(it.single().toInt()); null },
            cacheBudget = ChapterCacheBudget(10_000),
            bookFonts = tracker.fonts,
            fontFiles = mapOf("font1.otf" to testSfnt(), "font2.otf" to testSfnt(), "font3.otf" to testSfnt()),
            afterJobsJoined = { assertEquals(0, tracker.active, "拒绝的预取不能在任务结束后遗留 lease") },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(200, 80), measurer)
                val original = awaitPage(reader)
                val cfi = assertNotNull(reader.currentCfi)
                withTimeout(5_000) { while (1 !in reader.cacheUsage.skippedChapters) delay(1) }
                assertEquals(setOf(0), reader.cacheUsage.retainedChapters)
                assertFalse(reader.cacheUsage.overBudget)
                assertFalse(reader.failed(PageTarget(1, 0)))
                // 即使生产者已跑到后文，也必须等主 scope 完成预算取消后才放行。
                assertEquals(0, loads[1], "首批被拒绝前不能越过后文字体闸门访问章尾图片")
                repeat(3) { reader.commit(PageTarget(0, 0)) }
                assertEquals(0, loads[1])
                release.countDown()

                val forward = PageTarget(1, 0)
                reader.prepareTarget(forward)
                awaitPage(reader, forward)
                awaitPage(reader, PageTarget(1, null))
                assertSame(original, reader.currentPage)
                assertEquals(1, loads[1])
                assertEquals(setOf(0, 1), reader.cacheUsage.retainedChapters)
                assertTrue(reader.cacheUsage.overBudget)
                reader.commit(forward)
                assertEquals("OPS/chapter1.xhtml", reader.currentPage?.chapterPath)
                assertTrue(reader.cacheUsage.overBudget)
                assertNull(reader.pageAt(PageTarget(0, 0)))
                assertEquals(0, loads[2])

                val backward = assertNotNull(reader.adjacent(-1))
                assertEquals(PageTarget(0, null), backward)
                reader.prepareTarget(backward)
                awaitPage(reader, backward)
                reader.commit(backward)
                assertEquals(cfi, reader.currentCfi)
                assertEquals(2, loads[0])
                assertTrue(original !== reader.currentPage)
                assertFalse(reader.cacheUsage.overBudget)
            } finally { release.countDown() }
        }
    }

    @Test
    fun `字体已解析时取消旧解码恢复失败与退出均归还章节 lease`() {
        val tracker = SessionFontTracker()
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val decodes = AtomicInteger()
        val positions = mutableListOf<String>()
        val target = "epubcfi(/6/8[chapter3]!/4/2/1:1)"
        withSession(
            (0..4).map { "<p>章节$it</p><img src=\"marker$it.png\"/>" },
            """
                @font-face { font-family: 书内; src: url(font1.otf); }
                @font-face { font-family: 补字; src: url(font2.otf); }
                p { font-family: 书内, 补字, serif; }
                img { display: block; width: 8px; height: 8px; }
            """.trimIndent(),
            decodeImage = { bytes ->
                if (bytes.single().toInt() == 0 && decodes.incrementAndGet() == 1) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试未释放旧字体章节解码" }
                }
                check(bytes.single().toInt() != 4) { "模拟目标失败" }
                null
            },
            onPositionChanged = { positions += it },
            bookFonts = tracker.fonts,
            fontFiles = mapOf("font1.otf" to testSfnt(), "font2.otf" to testSfnt()),
            afterJobsJoined = { assertEquals(0, tracker.active, "必须先由章节任务归还，不能依赖 fonts.close 兜底") },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(200, 80), measurer)
                withTimeout(5_000) { started.await() }
                assertEquals(2, tracker.active)
                reader.restoreCfi(target)
                release.countDown()
                awaitPage(reader)
                awaitPage(reader, PageTarget(2, 0))
                assertEquals(listOf(target), positions)
                assertEquals(2, tracker.active) // 两个 Ready 章节共享同一对来源。
                reader.restoreCfi("epubcfi(/6/10[chapter4]!/4/2/1:0)")
                withTimeout(5_000) { while (!reader.currentChapterFailed || tracker.active != 0) delay(1) }
                assertEquals(listOf(target), positions)
                reader.restoreCfi("epubcfi(/6/4[chapter1]!/4/2/1:1)")
                awaitPage(reader)
                awaitPage(reader, PageTarget(0, 0))
                awaitPage(reader, PageTarget(2, 0))
                assertEquals(2, tracker.active)
            } finally {
                release.countDown()
            }
        }
        assertEquals(tracker.loads.get(), tracker.releases.get())
        assertEquals(0, tracker.duplicateReleases.get())
        assertEquals(0, tracker.active)
    }

    @Test
    fun `比例跳转任意远章保留旧页直至提交且小预算可读重排比例不漂移`() {
        val positions = mutableListOf<String>()
        withSession(
            (0..4).map { "<p>${"甲乙丙丁".repeat(40 + it * 10)}</p>" },
            cacheBudget = ChapterCacheBudget(1), onPositionChanged = { positions += it },
        ) { reader, book, measurer ->
            reader.setViewport(IntSize(100, 44), measurer)
            val firstPage = awaitPage(reader)
            val firstCfi = assertNotNull(reader.currentCfi)
            val firstPercent = assertNotNull(reader.readingPercent)
            val targetPercent = book.progressIndex.percentOf(3, 0.5)
            val version = reader.navigationVersion
            reader.seekToReadingPercent(targetPercent)
            assertEquals(version + 1, reader.navigationVersion)
            assertSame(firstPage, reader.currentPage)
            assertEquals(firstCfi, reader.currentCfi)
            assertEquals(firstPercent, reader.readingPercent)
            // 菜单跳转等待时不能让先前翻页手势把旧页提交成新的稳定位置。
            reader.commit(PageTarget(0, 1))
            assertEquals(firstCfi, reader.currentCfi)
            awaitNavigation(reader)
            assertEquals(3, reader.currentChapterIndex)
            assertEquals("OPS/chapter3.xhtml", reader.currentPage?.chapterPath)
            assertEquals(targetPercent, reader.readingPercent)
            val targetCfi = assertNotNull(reader.readingCfi)
            assertEquals(listOf(firstCfi, targetCfi), positions)
            assertTrue(reader.cacheUsage.overBudget)
            assertEquals(setOf(3), reader.cacheUsage.retainedChapters)
            for (width in listOf(200, 80, 100)) {
                reader.setViewport(IntSize(width, 44), measurer)
                awaitPage(reader)
                assertEquals(targetCfi, reader.readingCfi)
                assertEquals(targetPercent, reader.readingPercent)
                assertEquals(2, positions.size)
            }
            reader.jumpToChapter(0)
            awaitNavigation(reader)
            assertEquals(firstCfi, reader.currentCfi)
            assertEquals(firstPercent, reader.readingPercent)
            assertTrue(firstPage !== reader.currentPage)
            assertNull(reader.pageAt(PageTarget(3, 0)))
        }
    }

    @Test
    fun `失败与非法导航保留旧稳定页面 CFI 比例且后续 fragment 跳转可成功`() {
        val positions = mutableListOf<String>()
        withSession(
            (0..3).map { "<p id=\"part\">章节$it</p><img src=\"marker$it.png\"/>" },
            cacheBudget = ChapterCacheBudget(1), onPositionChanged = { positions += it },
            decodeImage = { check(it.single().toInt() != 3) { "模拟远章失败" }; null },
        ) { reader, book, measurer ->
            reader.setViewport(IntSize(100, 50), measurer)
            val previous = awaitPage(reader)
            val anchor = assertNotNull(reader.currentCfi)
            val percent = assertNotNull(reader.readingPercent)
            reader.jumpToChapter(3)
            awaitNavigation(reader)
            assertTrue(reader.navigationState is ReaderNavigationState.Failed)
            assertSame(previous, reader.currentPage)
            assertEquals(anchor, reader.currentCfi)
            assertEquals(percent, reader.readingPercent)
            for (invalid in listOf(
                "不是 CFI", "epubcfi(/6/6[chapter2]!/4/2/1:9999)",
                "epubcfi(/6/6[chapter2]!/4/2/1:+1)", "epubcfi(/6/6[chapter2]!/4/2/1:-0)",
            )) {
                reader.navigate(ReaderNavigationTarget.Cfi(invalid))
                awaitNavigation(reader)
                assertTrue(reader.navigationState is ReaderNavigationState.Failed)
                assertSame(previous, reader.currentPage)
                assertEquals(anchor, reader.currentCfi)
                assertEquals(percent, reader.readingPercent)
                assertEquals(listOf(anchor), positions)
            }
            val target = assertNotNull(book.resolveDocumentTarget("OPS/chapter0.xhtml", "chapter2.xhtml#part"))
            reader.jumpToTocEntry(EpubTocEntry("第二章正文", target))
            awaitNavigation(reader)
            assertEquals(2, reader.currentChapterIndex)
            assertEquals("epubcfi(/6/6!/4/2[part])", reader.readingCfi)
            assertEquals(2, positions.size)
            // 无效片段沿正式目录规则回目标章首，而不是回书首或失败。
            reader.navigate(ReaderNavigationTarget.Document(target.copy(fragment = "missing")))
            awaitNavigation(reader)
            assertEquals(2, reader.currentChapterIndex)
            assertEquals("epubcfi(/6/6!/4/2[part]/1:0)", reader.currentCfi)
        }
    }

    @Test
    fun `导航取消和新视口丢弃旧同步解码结果且章节 lease 最终归还`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val tracker = SessionFontTracker()
        val positions = mutableListOf<String>()
        withSession(
            (0..4).map { "<p>章节$it</p><img src=\"marker$it.png\"/>" },
            "@font-face { font-family: 书内; src: url(font1.otf); } p { font-family: 书内; }",
            cacheBudget = ChapterCacheBudget(1), onPositionChanged = { positions += it },
            bookFonts = tracker.fonts, fontFiles = mapOf("font1.otf" to testSfnt()),
            afterJobsJoined = { assertEquals(0, tracker.active) },
            decodeImage = {
                if (it.single().toInt() == 3) {
                    started.complete(Unit)
                    check(release.await(5, TimeUnit.SECONDS)) { "测试未释放过期导航解码" }
                }
                null
            },
        ) { reader, _, measurer ->
            try {
                reader.setViewport(IntSize(100, 50), measurer)
                awaitPage(reader)
                val anchor = reader.currentCfi
                val previous = reader.currentPage
                reader.jumpToChapter(3)
                withTimeout(5_000) { started.await() }
                reader.cancelNavigation()
                assertSame(previous, reader.currentPage)
                assertEquals(anchor, reader.currentCfi)
                reader.jumpToChapter(2)
                reader.jumpToChapter(4)
                reader.setViewport(IntSize(180, 80), measurer)
                release.countDown()
                awaitNavigation(reader)
                val page = awaitPage(reader)
                assertEquals("OPS/chapter4.xhtml", page.chapterPath)
                assertEquals(180, page.viewportWidth)
                assertEquals(4, reader.currentChapterIndex)
                assertEquals(listOf(anchor, reader.currentCfi), positions)
                assertNull(reader.pageAt(PageTarget(3, 0)))
            } finally {
                release.countDown()
            }
        }
        assertEquals(tracker.loads.get(), tracker.releases.get())
        assertEquals(0, tracker.duplicateReleases.get())
    }

    @Test
    fun `纯图和硬换行比例均经真实原文 CFI 跳页且不吸附页首`() = withSession(
        listOf("<p>开篇</p>", "<p>前章</p>", "<p>A\n\nB</p>",
            (0..2).joinToString("") { "<img id=\"image$it\" src=\"marker3.png\"/>" }),
        "p { white-space: pre; } img { display:block; break-after:page; width:24px; height:36px; }",
        cacheBudget = ChapterCacheBudget(1),
    ) { reader, book, measurer ->
        reader.setViewport(IntSize(100, 24), measurer)
        awaitPage(reader)
        reader.seekToReadingPercent(book.progressIndex.percentOf(3, 0.5))
        awaitNavigation(reader)
        assertEquals(0, reader.currentPage?.endOffset)
        assertEquals("epubcfi(/6/8!/4/4[image1])", reader.currentCfi)
        assertEquals(book.progressIndex.percentOf(3, 0.5), reader.readingPercent)
        reader.seekToReadingPercent(book.progressIndex.percentOf(2, 0.5))
        awaitNavigation(reader)
        val chapter = book.loadChapter(2)
        val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
        assertEquals("A\n\nB", coordinates.text)
        assertEquals(coordinates.cfiForRatio(0.5), reader.readingCfi)
        assertTrue(assertNotNull(reader.currentPage).lines.any { line ->
            line.sourceMarkers.any { it.kind == ReaderSourceMarkerKind.HardBreak }
        })
        val anchor = reader.readingCfi
        val percent = reader.readingPercent
        reader.setViewport(IntSize(200, 100), measurer)
        awaitPage(reader)
        assertEquals(anchor, reader.readingCfi)
        assertEquals(percent, reader.readingPercent)
    }

    @Test
    fun `无可读权重或原文无法映射时不向产品报告有效零比例`() {
        withSession(listOf("<p>正文一</p>", "<p>正文二</p>"), excludedChapters = setOf(0, 1)) { reader, book, measurer ->
            reader.setViewport(IntSize(100, 50), measurer)
            awaitPage(reader)
            assertEquals(0L, book.progressIndex.totalWeight)
            assertNotNull(reader.currentCfi)
            assertNull(reader.readingPercent)
            reader.jumpToChapter(1)
            awaitNavigation(reader)
            assertEquals(1, reader.currentChapterIndex)
            val anchor = reader.currentCfi
            assertNull(reader.readingPercent)
            reader.seekToReadingPercent(0.0)
            assertTrue(reader.navigationState is ReaderNavigationState.Failed)
            assertEquals(anchor, reader.currentCfi)
            reader.setViewport(IntSize(140, 80), measurer)
            awaitPage(reader)
            assertNull(reader.readingPercent)
        }
        val note = "epubcfi(/6/2[chapter0]!/4/4/1:1)"
        withSession(listOf("<p>正文</p><aside epub:type=\"footnote\">注释</aside>"), initialCfi = note) { reader, book, measurer ->
            reader.setViewport(IntSize(100, 50), measurer)
            awaitPage(reader)
            assertTrue(book.progressIndex.totalWeight > 0)
            assertEquals(note, reader.readingCfi)
            assertNull(reader.readingPercent)
        }
    }

    @Test
    fun 纯背景图章节可双向切换并按真实元素恢复位置() {
        val picture = "<h2 style='display:none'>说明</h2><p>&#160;</p>"
        withSession(listOf("<p>开篇</p>", picture, picture, "<p>正文</p>"),
            css = "body{background:url(marker0.png) center/cover no-repeat}",
            decodeImage = { ImageBitmap(80, 120) },
        ) { reader, book, measurer ->
            reader.setViewport(IntSize(180, 300), measurer)
            awaitPage(reader)
            val start = assertNotNull(reader.currentCfi)
            for (index in listOf(1, 2, 1)) {
                reader.jumpToChapter(index)
                val page = reader.awaitPage()
                assertEquals(index, reader.currentChapterIndex)
                val anchor = assertNotNull(reader.currentCfi)
                assertNotNull(reader.readingPercent)
                val chapter = book.loadChapter(index)
                assertTrue(anchor != start)
                assertEquals(ChapterCfiIndex(chapter).cfiForFragment(null), anchor)
                assertTrue(ChapterPageIndex(chapter, listOf(page)).containsCfi(0, anchor))
                val scroll = ChapterScrollIndex(chapter, ScrollChapterLayout.fromPages(chapter.spineIndex, listOf(page)))
                assertEquals(anchor, scroll.cfiAt(0, 0f))
                assertEquals(0, scroll.positionForCfi(anchor)?.pageIndex)
            }
            reader.jumpToChapter(0)
            assertEquals("开篇", reader.awaitPage().sourceText)
            assertEquals(start, reader.currentCfi)
        }
    }

    @Test
    fun 前后切章跳过连续空文档并停在实际章节首页() {
        val blank = "<p style='margin:1em 0 0'></p><div id='break'></div>"
        withSession(listOf("<p>导读</p>", blank, blank, "<p>序幕</p>")) { reader, _, measurer ->
            reader.setViewport(IntSize(220, 340), measurer)
            awaitPage(reader)
            reader.jumpToChapter(1)
            awaitNavigation(reader)
            assertEquals(ReaderNavigationState.Idle, reader.navigationState)
            assertEquals(3, reader.currentChapterIndex)
            assertEquals("序幕", reader.currentPage?.sourceText)
            assertNotNull(reader.currentCfi)
            reader.jumpToChapter(2)
            awaitNavigation(reader)
            assertEquals(0, reader.currentChapterIndex)
            assertEquals("导读", reader.currentPage?.sourceText)
        }
    }

    @Test
    fun 跳过空文档到书尾时保留原位置和重试目标() {
        withSession(listOf("<p>导读</p>", "<p/>", "<div/>")) { reader, _, measurer ->
            reader.setViewport(IntSize(220, 340), measurer)
            val previous = awaitPage(reader)
            val anchor = assertNotNull(reader.currentCfi)
            reader.jumpToChapter(1)
            awaitNavigation(reader)
            assertEquals(ReaderNavigationState.Failed(ReaderNavigationTarget.Chapter(1)), reader.navigationState)
            assertSame(previous, reader.currentPage)
            assertEquals(anchor, reader.currentCfi)
        }
    }

    private suspend fun awaitNavigation(reader: ReaderSession) {
        withTimeout(5_000) { while (reader.navigationState is ReaderNavigationState.Loading) delay(1) }
    }

    @Test
    fun 阅读字距和缩进按字号重排且恢复时不污染章节缓存() = withSession(
        listOf("<p>甲乙丙丁戊己庚辛壬癸甲乙丙丁戊己庚辛壬癸</p>"),
        "p{letter-spacing:1px;text-indent:1em;text-align:left}",
    ) { reader, _, _ ->
        val session = EpubReadingSession(reader)
        val base = EpubTextStyle(fontSize = 20f, justifyUnspecifiedProse = false)
        val before = session.layoutWithStyle(140, 600, base)
        val anchor = session.currentCfi
        val modified = base.withTypography(letterSpacingEm = .1f, firstLineIndentEm = 2f)
        val after = session.layoutWithStyle(140, 600, modified)
        assertEquals(before.sourceText, after.sourceText)
        assertEquals(anchor, session.currentCfi)
        assertEquals(20f, before.data.lines.first().rect.left, .1f)
        assertEquals(40f, after.data.lines.first().rect.left, .1f)
        assertEquals(0f, after.data.lines[1].rect.left, .1f)
        assertEquals(2.sp, after.data.lines.first().textLayout.layoutInput.style.letterSpacing)
        assertTrue(after.data.lines.first().endOffset < before.data.lines.first().endOffset)
        val reset = session.layoutWithStyle(140, 600, base.withTypography(0f, 0f))
        assertEquals(0f, reset.data.lines.first().rect.left, .1f)
        val restored = session.layoutWithStyle(140, 600, base)
        assertEquals(before.data.lines.map { it.rect }, restored.data.lines.map { it.rect })
        assertEquals(before.endCfi, restored.endCfi)
    }

    @Test
    fun 局部重排跨行内节点和代理对保留原文偏移与命中() = withSession(
        listOf("<p>甲乙<span>丙😀丁</span>戊己庚辛壬癸</p>"),
        "p{text-align:left;text-indent:0}span{font-size:16px}",
    ) { reader, book, _ ->
        val session = EpubReadingSession(reader)
        val base = EpubTextStyle(fontSize = 20f, justifyUnspecifiedProse = false)
        val old = session.layoutWithStyle(140, 600, base)
        val cfi = ChapterCfiIndex(book.loadChapter(0))
        val runs = assertNotNull(reader.currentPage).lines.flatMap { it.sourceRuns }
        val start = assertNotNull(cfi.pointAt(runs.first().domPath, 1))
        val end = assertNotNull(cfi.pointAt(runs.last().domPath, 1))
        val range = EpubTextOverlay(start, end, 1.5f, .1f, 700, true)
        val style = base.withTypography(overlays = listOf(range))
        val page = session.layoutWithStyle(140, 600, style)
        assertEquals(old.sourceText, page.sourceText)
        assertTrue(page.data.lines.first().endOffset < old.data.lines.first().endOffset)
        val spans = page.data.lines.first().textLayout.layoutInput.text.spanStyles
        assertTrue(spans.any { it.start == 1 && it.item.fontSize == 1.5.em && it.item.letterSpacing == 3.sp })
        assertTrue(spans.any { it.start == 2 && it.item.fontSize == 1.2.em && it.item.fontWeight == FontWeight.Bold })
        val selected = assertNotNull(session.sourceRange(start, end))
        val bounds = page.boundsForRange(selected)
        assertTrue(bounds.size >= 2)
        for (box in bounds) assertNotNull(page.hitTest(box.center))
        val version = reader.navigationVersion
        session.layoutWithStyle(140, 600, base.withTypography(overlays = listOf(range.copy())))
        assertEquals(version, reader.navigationVersion)
        val reversed = base.withTypography(overlays = listOf(range.copy(startCfi = end, endCfi = start)))
        assertEquals(old.data.lines.map { it.rect }, session.layoutWithStyle(140, 600, reversed).data.lines.map { it.rect })
    }

    @Test
    fun 阅读字距保留标题列表和表格的局部排版() = withSession(
        listOf("<h2>标题</h2><ul><li><p>列表</p></li></ul><table><tr><td>表格</td></tr></table><p>正文</p>"),
        "*{margin:0;padding:0;letter-spacing:1px;text-align:left;text-indent:0}table{width:100%}",
    ) { reader, _, _ ->
        val session = EpubReadingSession(reader)
        val style = EpubTextStyle(fontSize = 20f).withTypography(.1f, 1f)
        val page = session.layoutWithStyle(260, 600, style)
        val lines = page.data.lines + page.data.tableLines
        for (text in listOf("标题", "列表", "表格", "正文")) {
            val line = lines.first { it.textLayout.layoutInput.text.text.contains(text) }
            assertEquals(if (text == "正文") 2.sp else 1.sp, line.textLayout.layoutInput.style.letterSpacing, text)
        }
    }

    @Test
    fun 局部重排跨页后仍定位当前原文且不影响下一章() = withSession(
        listOf("<p>${"甲乙丙丁".repeat(70)}</p>", "<p>甲乙丙丁</p>"), "p{text-align:left;text-indent:0}",
    ) { reader, book, _ ->
        val session = EpubReadingSession(reader)
        val base = EpubTextStyle(fontSize = 16f, justifyUnspecifiedProse = false)
        val first = session.layoutWithStyle(150, 150, base)
        val cfi = ChapterCfiIndex(book.loadChapter(0))
        val path = assertNotNull(reader.currentPage).lines.first().sourceRuns.first().domPath
        fun point(offset: Int) = assertNotNull(cfi.pointAt(path, offset))
        val anchor = point(122)
        session.goToCfi(anchor)
        val style = base.withTypography(overlays = listOf(
            EpubTextOverlay(point(0), point(240), fontSizeScale = 1.5f),
            EpubTextOverlay(point(60), point(160), fontWeight = 700),
        ))
        val updated = session.layoutForColorScheme(IntSize(150, 150), true, style)
        assertTrue(122 in updated.data.firstOffset until updated.data.endOffset)
        assertTrue(updated.data.endOffset - updated.data.firstOffset < first.sourceText.length)
        val spans = updated.data.lines.flatMap { it.textLayout.layoutInput.text.spanStyles }
        assertTrue(spans.any { it.item.fontSize == 1.5.em && it.item.fontWeight == FontWeight.Bold })
        val next = session.goToChapter(1)
        assertEquals("甲乙丙丁", next.sourceText)
        assertTrue(next.data.lines.all { line ->
            line.textLayout.layoutInput.text.spanStyles.none { it.item.fontSize == 1.5.em }
        })
    }

    @Test
    fun 局部重排表格格内文字保留单元格原文范围() = withSession(
        listOf("<table><tr><td>甲乙丙丁</td><td>戊己</td></tr></table>"),
        "table{table-layout:fixed;width:160px;border-spacing:0}td{font-size:16px;padding:0;text-align:left}",
    ) { reader, book, _ ->
        val session = EpubReadingSession(reader)
        val base = EpubTextStyle(fontSize = 20f)
        val before = session.layoutWithStyle(180, 400, base)
        val path = assertNotNull(reader.currentPage).tableLines.first().sourceRuns.first().domPath
        val cfi = ChapterCfiIndex(book.loadChapter(0))
        val start = assertNotNull(cfi.pointAt(path, 0))
        val end = assertNotNull(cfi.pointAt(path, 4))
        val overlay = EpubTextOverlay(start, end, fontSizeScale = 2f)
        val after = session.layoutWithStyle(180, 400, base.withTypography(overlays = listOf(overlay)))
        assertEquals(before.sourceText, after.sourceText)
        assertTrue(after.data.tableLines.size > before.data.tableLines.size)
        assertEquals(before.endCfi, after.endCfi)
        val selected = assertNotNull(session.sourceRange(start, end))
        assertTrue(after.boundsForRange(selected).size >= 2)
    }

    private fun withSession(
        bodies: List<String>,
        css: String = "",
        decodeImage: (ByteArray) -> ImageBitmap? = { null },
        initialCfi: String? = null,
        onPositionChanged: (String) -> Unit = {},
        cacheBudget: ChapterCacheBudget = ChapterCacheBudget(),
        bookFonts: BookFonts? = null,
        fontFiles: Map<String, ByteArray> = emptyMap(),
        afterJobsJoined: () -> Unit = {},
        excludedChapters: Set<Int> = emptySet(),
        test: suspend (ReaderSession, EpubBook, TextMeasurer) -> Unit,
    ) = withEpubBook(bookEntries(bodies, css, fontFiles, excludedChapters)) { book ->
        runBlocking {
            val job = Job(coroutineContext[Job])
            val fonts = bookFonts ?: BookFonts { null }
            val resolver = createFontFamilyResolver()
            val reader = ReaderSession(book, decodeImage, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                initialCfi, onPositionChanged, cacheBudget)
            try {
                test(reader, book, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
            } finally {
                // 与正式关书顺序相同：先等分页任务结束，再释放共享字体和 EPUB。
                job.cancelAndJoin()
                try {
                    afterJobsJoined()
                } finally {
                    fonts.close()
                }
            }
        }
    }

    private suspend fun awaitPage(reader: ReaderSession, target: PageTarget? = null): ReaderPage {
        fun page() = if (target == null) reader.currentPage else reader.pageAt(target)
        withTimeout(5_000) {
            while (page() == null) {
                assertFalse(if (target == null) reader.currentChapterFailed else reader.failed(target), "章节分页失败")
                delay(1)
            }
        }
        return assertNotNull(page())
    }

    private fun chapterPages(reader: ReaderSession, chapter: Int): List<ReaderPage> = buildList {
        var pageIndex = 0
        while (true) add(reader.pageAt(PageTarget(chapter, pageIndex++)) ?: break)
    }

    private fun bookEntries(bodies: List<String>, css: String, fontFiles: Map<String, ByteArray>, excludedChapters: Set<Int>): Map<String, ByteArray> = buildMap {
        put("mimetype", "application/epub+zip".encodeToByteArray())
        put("META-INF/container.xml", """
            <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
            </container>
        """.trimIndent().encodeToByteArray())
        val manifest = bodies.indices.joinToString("") {
            "<item id=\"chapter$it\" href=\"chapter$it.xhtml\" media-type=\"application/xhtml+xml\"/>"
        } + fontFiles.keys.mapIndexed { index, path ->
            "<item id=\"font$index\" href=\"$path\" media-type=\"font/otf\"/>"
        }.joinToString("")
        val spine = bodies.indices.joinToString("") {
            "<itemref idref=\"chapter$it\"${if (it in excludedChapters) " linear=\"no\"" else ""}/>"
        }
        put("OPS/book.opf", """
            <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>会话测试</dc:title></metadata>
                <manifest>$manifest</manifest><spine>$spine</spine>
            </package>
        """.trimIndent().encodeToByteArray())
        for ((index, body) in bodies.withIndex()) {
            put("OPS/chapter$index.xhtml", (
                "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><style>" +
                    "html, body, p { margin: 0; padding: 0; } p { font-size: 16px; line-height: 20px; } $css" +
                    "</style></head><body>$body</body></html>"
                ).encodeToByteArray())
            put("OPS/marker$index.png", byteArrayOf(index.toByte()))
        }
        for ((path, bytes) in fontFiles) put("OPS/$path", bytes)
    }
}

/** 只替换平台字形组装；资源读取、CSS 选族、lease 与正式分页均走生产入口。 */
private class SessionFontTracker(beforeLoad: (BookFontRequest) -> Unit = {}) {
    val loads = AtomicInteger()
    val releases = AtomicInteger()
    val duplicateReleases = AtomicInteger()
    val active: Int get() = loads.get() - releases.get()
    val fonts = BookFonts({ FontFamily.Serif }) { request ->
        beforeLoad(request)
        val font = SessionFont(loads.incrementAndGet(), request.weight, request.style)
        val released = AtomicBoolean(false)
        LoadedBookFont(font) {
            if (!released.compareAndSet(false, true)) duplicateReleases.incrementAndGet()
            releases.incrementAndGet()
        }
    }
}

private data class SessionFont(val id: Int, override val weight: FontWeight, override val style: FontStyle) : Font

/** 一张零长度表的合法 sfnt 目录，平台字形解析由上面的受控组装器替换。 */
private fun testSfnt(): ByteArray = ByteArray(28).also {
    it[1] = 1
    it[5] = 1
    it[23] = 28
}
