@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ScrollChapterLayout
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Bitmap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

class ReaderScrollPaperTest {
    @Test
    fun 逐帧滚动不重启邻页预绘effect并采样可见项提交() = withScrollSession(
        listOf((1..8).joinToString("") { "<p style='break-before:page'>Section $it ${"文字".repeat(36)}</p>" }),
    ) { reader, _, _, _ ->
        val probe = ReaderScrollPaperProbe()
        withPaperScene(reader, probe = probe) { paper ->
            paper.settle()
            val starts = probe.prefetchEffectStarts
            val stops = probe.prefetchEffectStops
            val paperBeforeOffsets = probe.paperCompositionCommits
            val listBeforeOffsets = probe.listCompositionCommits
            val commits = probe.segmentCommitEffects
            assertTrue(starts > 0)
            assertTrue(probe.paperCompositionCommits > 0)
            assertTrue(probe.listCompositionCommits > 0)
            assertTrue(commits > 0)
            for (offset in 1..8) {
                paper.list.requestScrollToItem(0, offset)
                paper.frame()
            }
            val compositionCounts = "paper=$paperBeforeOffsets→${probe.paperCompositionCommits}, " +
                "list=$listBeforeOffsets→${probe.listCompositionCommits}, items=$commits→${probe.segmentCommitEffects}"
            assertEquals(paperBeforeOffsets, probe.paperCompositionCommits, compositionCounts)
            assertEquals(listBeforeOffsets, probe.listCompositionCommits, compositionCounts)
            assertEquals(starts, probe.prefetchEffectStarts, "逐帧偏移不应改变预绘 effect keys；$compositionCounts")
            assertEquals(stops, probe.prefetchEffectStops, "逐帧偏移不应取消或重启预绘 effect；$compositionCounts")
            assertEquals(commits, probe.segmentCommitEffects, "仅改变偏移不应重新提交可见项组合；$compositionCounts")
        }
    }

    @Test
    fun 滚动往返复用热切片且淘汰后在屏正文仍可见() = withScrollSession(
        listOf((1..8).joinToString("") { "<p style='break-before:page'>Section $it ${"文字".repeat(36)}</p>" }),
    ) { reader, _, _, _ ->
        val probe = ReaderScrollPaperProbe()
        withPaperScene(reader, probe = probe) { paper ->
            paper.settle()
            val layers = assertNotNull(probe.paperLayers)
            // 此视口同时展示四片；只移出首片，往返窗口仍可完整放进六层缓存。
            paper.list.requestScrollToItem(1)
            paper.settle()
            val beforeReturn = layers.stats
            paper.list.requestScrollToItem(0)
            paper.settle()
            assertTrue(layers.stats.hits > beforeReturn.hits, "返回未淘汰的原页应命中已有录制")
            assertEquals(beforeReturn.misses, layers.stats.misses)
            paper.assertVisibleInkAfterEviction(probe)
            paper.list.requestScrollToItem(0)
            paper.frame()
            val layerStats = assertNotNull(probe.paperLayers).stats
            assertTrue(layerStats.hits > 0, "滚动往返应命中纸面图层")
            assertTrue(layerStats.evictions > 0, "跨过缓存容量后应记录淘汰")
            assertTrue(layerStats.misses > 0)
        }
    }

    private suspend fun ScrollPaperScene.assertVisibleInkAfterEviction(probe: ReaderScrollPaperProbe) {
        var checkedAfterEviction = false
        for (index in 1..6) {
            val previous = list.layoutInfo.visibleItemsInfo.map { it.key }
            list.requestScrollToItem(index)
            frame()
            if (assertNotNull(probe.paperLayers).stats.evictions == 0L) continue
            if (checkVisibleInk(previous)) checkedAfterEviction = true
        }
        assertTrue(checkedAfterEviction)
    }

    private fun ScrollPaperScene.checkVisibleInk(previous: List<Any>? = null): Boolean {
        val geometry = readerPaperGeometry(size, density, paperPreferences().margins,
            paperPreferences().cornerInfo, showDeviceStatus = false)
        var checked = false
        Bitmap().use { bitmap ->
            assertTrue(bitmap.allocPixels(surface.imageInfo))
            surface.makeImageSnapshot().use { assertTrue(it.readPixels(bitmap)) }
            for (item in list.layoutInfo.visibleItemsInfo) {
                if (previous != null && item.key !in previous) continue
                val line = reader.scrollPages[item.index].segment.content.lines.first()
                val rect = line.rect.translate(geometry.contentOrigin + Offset(0f, item.offset.toFloat()))
                if (rect.top < geometry.contentOrigin.y || rect.bottom > size.height) continue
                assertTrue((rect.top.toInt() until rect.bottom.toInt()).any { y ->
                    (rect.left.toInt() until rect.right.toInt()).any { x -> bitmap.getColor(x, y) and 255 < 128 }
                }, "切片 ${item.index} 留在屏幕上时仍应有正文笔画")
                checked = true
            }
        }
        return checked
    }

    @Test
    fun 普通滚动切片在可见范围内移动时复用绘制指令() = withScrollSession(
        listOf((1..8).joinToString("") { "<p style='break-before:page'>Section $it ${"文字".repeat(36)}</p>" }),
    ) { reader, _, _, _ ->
        val probe = ReaderScrollPaperProbe()
        withPaperScene(reader, probe = probe) { paper ->
            paper.settle()
            paper.list.requestScrollToItem(0, 1)
            paper.settle()
            val keys = paper.list.layoutInfo.visibleItemsInfo.map { it.key }
            val layers = assertNotNull(probe.paperLayers)
            val before = layers.stats
            assertTrue(before.retained > 0)
            for (offset in 2..8) {
                paper.list.requestScrollToItem(0, offset)
                paper.frame()
                assertEquals(offset, paper.list.firstVisibleItemScrollOffset)
                assertEquals(keys, paper.list.layoutInfo.visibleItemsInfo.map { it.key })
            }
            assertEquals(before, layers.stats)
        }
    }

    @Test
    fun 持续滚动跨多片后反向返回复用最近可见图层() = withScrollSession(
        listOf((1..20).joinToString("") { "<p style='break-before:page'>Section $it ${"文字".repeat(36)}</p>" }),
    ) { reader, _, _, _ ->
        val probe = ReaderScrollPaperProbe()
        withPaperScene(reader, probe = probe) { paper ->
            paper.settle()
            for (index in listOf(4, 3, 2, 3, 4)) {
                paper.list.requestScrollToItem(index)
                paper.settle()
            }
            val beforeForward = assertNotNull(probe.paperLayers).stats
            paper.list.requestScrollToItem(5)
            paper.settle()
            val afterForward = assertNotNull(probe.paperLayers).stats
            assertEquals(beforeForward.misses + 1, afterForward.misses, "新进入视口的切片应只录制一次")
            paper.list.requestScrollToItem(4)
            paper.settle()
            val afterReturn = assertNotNull(probe.paperLayers).stats
            assertEquals(afterForward.misses, afterReturn.misses, "返回刚离开的可见切片应复用原图层")
            assertTrue(afterReturn.hits > afterForward.hits, "返回的可见切片应命中缓存图层")
        }
    }

    @Test
    fun 低预算滚动优先释放离屏层且返回首片首帧仍画正文() =
        withImageScrollSession(ChapterCacheBudget(128_000)) { reader ->
            val probe = ReaderScrollPaperProbe()
            withPaperScene(reader, probe = probe) { paper ->
                paper.settle()
                assertTrue(reader.memoryUsage.overBudget, "图层和章节必须实际超过预算")
                val initial = assertNotNull(probe.paperLayers).stats
                for (index in 1..6) {
                    paper.list.requestScrollToItem(index)
                    paper.frame()
                    paper.settle()
                    assertTrue(paper.checkVisibleInk())
                    val visible = paper.list.layoutInfo.visibleItemsInfo
                    val stats = assertNotNull(probe.paperLayers).stats
                    assertTrue(stats.retained <= visible.size,
                        "超预算时只能保留在屏纸面：$stats visible=${visible.size}")
                    assertTrue(reader.memoryUsage.presentedLayerBytes <= visible.sumOf {
                        val page = reader.scrollPages[it.index].segment.content
                        page.viewportWidth.toLong() * page.viewportHeight * 4L
                    }, "预算外图层租约必须随离屏切片归还")
                }
                val afterScroll = assertNotNull(probe.paperLayers).stats
                assertTrue(afterScroll.releases > initial.releases, "离屏层应在真实范围变化时归还")
                paper.list.requestScrollToItem(0)
                paper.frame()
                assertTrue(paper.checkVisibleInk())
                paper.settle()
                assertTrue(paper.checkVisibleInk())
                val afterReturn = assertNotNull(probe.paperLayers).stats
                assertTrue(afterReturn.misses > afterScroll.misses, "归还后的首片应真实重新录制")
            }
        }

    @Test
    fun 邻章预排先回收离屏纸面后恢复预算() {
        val entries = progressBookEntries(List(2) { chapter ->
            (0..7).joinToString("") { index ->
                "<p style='break-before:page'>章$chapter 页$index ${"预算时序文字".repeat(22)}" +
                    "<img src='picture.png' style='width:42px;height:28px'/> 页尾</p>"
            }
        }, "p{margin:0;padding:0;text-align:left}") + ("OPS/picture.png" to displayBoxPng(240, 160))
        // 该预算可容纳两章与四层纸面。进入次章时第五层尚未归还。
        val budget = ChapterCacheBudget(2_300_000)
        withImageScrollSession(budget, entries) { reader ->
            val probe = ReaderScrollPaperProbe()
            withPaperScene(reader, probe = probe) { paper ->
                paper.settle()
                reader.prepareScrollChapter(1)
                paper.until { reader.pageAt(PageTarget(1, 0)) != null }
                val first = assertNotNull(reader.pageAt(PageTarget(0, 0)))
                val start = reader.scrollPages.indexOfFirst { it.chapterIndex == 1 }
                assertTrue(start >= 0)
                paper.list.requestScrollToItem(start)
                paper.settle()
                paper.drag(Offset(paper.size.width / 2f, paper.size.height * .75f),
                    Offset(paper.size.width / 2f, paper.size.height * .25f))
                paper.settle()
                assertEquals(1, reader.currentChapterIndex)
                assertSame(first, reader.pageAt(PageTarget(0, 0)), "切章时应先归还离屏层，保留原首章")
                val second = assertNotNull(reader.pageAt(PageTarget(1, 0)))
                repeat(10) { if (reader.currentChapterIndex == 1) paper.dragBackward() }
                paper.settle()
                assertEquals(0, reader.currentChapterIndex)
                assertSame(second, reader.pageAt(PageTarget(1, 0)), "返回时应复用原次章")
                assertTrue(assertNotNull(probe.paperLayers).stats.evictions > 0)
                assertFalse(reader.scrollLayerOverBudget())
                assertTrue(reader.memoryUsage.totalManagedBytes <= budget.maxBytes)
            }
        }
    }

    @Test
    fun 常规预算滚动仍保留六层纸面缓存() =
        withImageScrollSession(ChapterCacheBudget()) { reader ->
            val probe = ReaderScrollPaperProbe()
            withPaperScene(reader, probe = probe) { paper ->
                paper.settle()
                assertFalse(reader.memoryUsage.overBudget)
                for (index in 1..7) {
                    paper.list.requestScrollToItem(index)
                    paper.settle()
                }
                assertEquals(6, assertNotNull(probe.paperLayers).stats.retained,
                    "预算充足时仍使用六层常规滚动缓存")
            }
        }

    @Test
    fun 视口跨范围时collectLatest取消旧邻页预绘并启动新范围() = withScrollSession(
        listOf((1..14).joinToString("") { "<p style='break-before:page'>Section $it ${"文字".repeat(36)}</p>" }),
    ) { reader, _, _, _ ->
        val probe = ReaderScrollPaperProbe()
        val oldPrefetchStarted = CompletableDeferred<Unit>()
        val oldPrefetchCancelled = CompletableDeferred<Unit>()
        var newRangePrefetches = 0
        withPaperScene(reader, probe = probe) { paper ->
            paper.settle()
            val oldRange = paper.list.layoutInfo.visibleItemsInfo
            val firstRangeIndex = (oldRange.last().index + 4).coerceAtMost(reader.scrollPages.lastIndex - 2)
            val secondRangeIndex = (firstRangeIndex + 4).coerceAtMost(reader.scrollPages.lastIndex - 1)
            val blockedPrefetch = assertNotNull(reader.scrollPages.getOrNull(firstRangeIndex - 1)).segment.content
            probe.prefetchGate = { page ->
                if (page === blockedPrefetch) {
                    oldPrefetchStarted.complete(Unit)
                    try { awaitCancellation() } finally { oldPrefetchCancelled.complete(Unit) }
                } else {
                    newRangePrefetches++
                }
            }
            paper.list.requestScrollToItem(firstRangeIndex)
            paper.until { oldPrefetchStarted.isCompleted }
            val newRangePrefetchesAtBlock = newRangePrefetches
            paper.list.requestScrollToItem(secondRangeIndex)
            paper.until {
                oldPrefetchCancelled.isCompleted && newRangePrefetches > newRangePrefetchesAtBlock
            }
            assertTrue(oldPrefetchCancelled.isCompleted, "新可见范围应取消旧邻页的挂起预绘")
            assertTrue(newRangePrefetches > newRangePrefetchesAtBlock, "取消后应开始处理新范围的邻页")
        }
    }

    @Test
    fun 画廊切换第二帧后离屏预绘保留选帧() = withScrollSession(
        listOf(
            "<p style='height:240px;margin:0'>首片</p>" +
                "<div class='duokan-image-gallery' style='break-before:page;height:240px'>" +
                "<div class='duokan-image-gallery-cell'><p>第一帧正文</p></div>" +
                "<div class='duokan-image-gallery-cell'><p>第二帧正文</p></div></div>" +
                (1..5).joinToString("") { "<p style='break-before:page;height:240px;margin:0'>后续页 $it</p>" },
        ),
    ) { reader, _, _, _ ->
        val probe = ReaderScrollPaperProbe()
        withPaperScene(reader, cssSize = IntSize(240, 280), probe = probe) { paper ->
            paper.settle()
            val galleryIndex = reader.scrollPages.indexOfFirst { it.segment.content.galleries.isNotEmpty() }
            assertTrue(galleryIndex > 0)
            val source = reader.scrollPages[galleryIndex].segment.content
            val gallery = source.galleries.single()
            assertEquals(2, gallery.frames.size)
            paper.list.requestScrollToItem(galleryIndex)
            paper.settle()
            val item = paper.list.layoutInfo.visibleItemsInfo.first { it.index == galleryIndex }
            val geometry = readerPaperGeometry(paper.size, paper.density, paperPreferences().margins,
                paperPreferences().cornerInfo, showDeviceStatus = false)
            val controlWidth = minOf(132f, gallery.rect.width)
            val nextButton = Offset(
                geometry.contentOrigin.x + (gallery.rect.center.x + controlWidth / 3f) * paper.density,
                geometry.contentOrigin.y + item.offset + (gallery.rect.bottom - gallery.indicatorExtent / 2f) * paper.density,
            )
            paper.tap(nextButton)
            paper.settle()
            var prefetched: ReaderPage? = null
            probe.prefetchGate = { if (it.galleries.isNotEmpty()) prefetched = it }
            paper.list.requestScrollToItem(galleryIndex + 1)
            paper.until { prefetched != null }
            assertEquals(1, assertNotNull(prefetched).galleries.single().selectedFrameIndex)
        }
    }

    @Test
    fun 连续纸面卸载时取消邻页预绘effect() = withScrollSession(
        listOf((1..8).joinToString("") { "<p style='break-before:page'>Section $it ${"文字".repeat(36)}</p>" }),
    ) { reader, _, _, _ ->
        val probe = ReaderScrollPaperProbe()
        withPaperScene(reader, probe = probe) { paper ->
            paper.settle()
            assertTrue(probe.prefetchEffectStarts > 0)
            val running = probe.prefetchEffectStarts
            paper.scene.setContent {}
            paper.until { probe.prefetchEffectStops == running }
        }
    }

    @Test
    fun 唯一章节缺失时显示读取失败且不再显示排版提示() =
        withScrollSession(listOf(""), missingFirst = true) { reader, _, _, _ ->
            withPaperScene(reader) { paper ->
                paper.until { reader.currentChapterFailed && !reader.currentChapterPending }
                paper.until { !paper.scene.hasInvalidations() }
                assertNull(reader.currentPage)
                assertTrue(reader.scrollPages.isEmpty())
                assertEquals(listOf("无法读取这一章。"), paper.notices())
            }
        }

    @Test
    fun 首章缺失时连续阅读跳到下一可读章() =
        withScrollSession(listOf("", "<p>可读正文</p>"), missingFirst = true) { reader, _, _, _ ->
            withPaperScene(reader) { paper ->
                paper.settle()
                assertEquals(1, reader.currentChapterIndex)
                assertEquals(1, paper.viewport().chapterIndex)
                assertFalse(paper.notices().any { it == "无法读取这一章。" || it == "正在排版…" })
            }
        }

    @Test
    fun 往返滚动命中与淘汰图层后原页像素保持一致() = withScrollSession(
        listOf((1..14).joinToString("") { "<p style='break-before:page'>Section $it ${"文字".repeat(36)}</p>" }),
    ) { reader, _, _, _ ->
        withPaperScene(reader, cssSize = IntSize(240, 280), density = 2f) { paper ->
            paper.settle()
            fun pixels() = paper.surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData()).use { it.bytes }
            }
            val original = pixels()
            for (index in listOf(2, 4, 6, 8, 10, 8, 6, 4, 2)) {
                paper.list.requestScrollToItem(index)
                paper.settle()
                assertFalse(original.contentEquals(pixels()))
            }
            paper.list.requestScrollToItem(0)
            paper.settle()
            assertTrue(original.contentEquals(pixels()))
        }
    }

    @Test
    fun `整纸 fixed 背景锚定连续滚动视口而 scroll 背景随内容位移`() = runBlocking {
        suspend fun samples(attachment: String): Pair<Int, Int> {
            val body = (1..24).joinToString("") { "<p>第${it}段连续阅读正文。</p>" }
            val entries = progressBookEntries(listOf(body),
                "html{background:linear-gradient(to bottom,red,blue) $attachment}p{height:90px;margin:0}")
            var result = 0 to 0
            withScrollSession(entries, ChapterCacheBudget()) { reader, _, _, _ ->
                withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
                    paper.settle()
                    fun pixel() = Bitmap().use { bitmap ->
                        check(bitmap.allocPixels(paper.surface.imageInfo))
                        paper.surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
                        bitmap.getColor(5, 120)
                    }
                    val atTop = pixel()
                    paper.list.requestScrollToItem(0, 80)
                    paper.settle()
                    result = atTop to pixel()
                }
            }
            return result
        }
        val fixed = samples("fixed")
        assertEquals(fixed.first, fixed.second, "固定背景在同一屏幕点保持相位")
        val scroll = samples("scroll")
        assertNotEquals(scroll.first, scroll.second, "普通背景随内容移动")
    }

    @Test
    fun 滚动窗口共享切片键并拒绝同位置的旧章节键() = withScrollSession(
        listOf("<p>首章原文。</p>"),
    ) { reader, _, _, _ ->
        withPaperScene(reader) { paper ->
            paper.settle()
            val page = reader.scrollPages.single()
            val window = ScrollPaperWindow(listOf(page))
            val key = window.keyAt(0)
            val visible = paper.list.layoutInfo.visibleItemsInfo
            assertSame(key, window.keyAt(0))
            assertEquals(key, visible.single().key)
            assertTrue(window.matches(0, key))
            assertFalse(window.matches(1, key))

            val nextChapter = ScrollPaperWindow(listOf(page.copy(chapterIndex = page.chapterIndex + 1)))
            assertFalse(nextChapter.matches(0, key))
            assertTrue(nextChapter.matches(0, nextChapter.keyAt(0)))

            fun itemAt(itemIndex: Int) = object : LazyListItemInfo by visible.single() {
                override val index = itemIndex
                override val key = nextChapter.keyAt(0)
            }
            val afterPrepend = ScrollPaperWindow(listOf(page, nextChapter.pages.single()))
            assertNull(afterPrepend.pageAt(0, nextChapter.keyAt(0)))
            assertSame(nextChapter.pages.single(), afterPrepend.pageAt(1, nextChapter.keyAt(0)))
            val expected = ReaderScrollViewport(page.chapterIndex + 1, page.pageIndex, 14f, reader.navigationVersion)
            assertEquals(expected, nextChapter.viewportAt(0, listOf(itemAt(0)), 14f, reader.navigationVersion))
            assertNull(afterPrepend.viewportAt(0, listOf(itemAt(0)), 14f, reader.navigationVersion))
            assertEquals(expected, afterPrepend.viewportAt(1, listOf(itemAt(1)), 14f, reader.navigationVersion))
        }
    }

    @Test
    fun 可见边界跳过两端旧切片且支持单项和空结果() = withScrollSession(
        listOf("<p>滚动窗口正文。</p>"),
    ) { reader, _, _, _ ->
        withPaperScene(reader) { paper ->
            paper.settle()
            val template = paper.list.layoutInfo.visibleItemsInfo.single()
            val page = reader.scrollPages.single()
            val window = ScrollPaperWindow(List(4) { page.copy(pageIndex = it) })
            fun item(pageIndex: Int, itemKey: String) = object : LazyListItemInfo by template {
                override val index = pageIndex
                override val key = itemKey
            }
            val staleFirst = item(0, "旧首项")
            val staleLast = item(3, "旧尾项")
            val first = item(1, window.keyAt(1))
            val last = item(2, window.keyAt(2))
            fun check(visible: List<LazyListItemInfo>, start: Int, end: Int) {
                assertEquals(start, window.visibleBoundary(visible, fromEnd = false))
                assertEquals(end, window.visibleBoundary(visible, fromEnd = true))
            }
            assertEquals(1..2, window.visibleRange(listOf(first, last)))
            assertNull(window.visibleRange(listOf(first, staleLast)))
            assertNull(window.visibleRange(listOf(item(0, window.keyAt(0)), last)))
            assertNull(window.visibleRange(listOf(first, item(2, "旧中项"), item(3, window.keyAt(3)))))
            check(listOf(staleFirst, first, last, staleLast), 1, 2)
            check(listOf(staleFirst, last, staleLast), 2, 2)
            check(listOf(staleFirst, staleLast), -1, -1)
            check(emptyList(), -1, -1)
        }
    }

    @Test
    fun `正式纸面在一倍二倍三倍密度下与会话视口等高`() = withScrollSession(
        listOf("<p>密度下的会话视口。</p>"),
    ) { reader, _, _, _ ->
        for (density in listOf(1f, 2f, 3f)) withPaperScene(reader, density = density) { paper ->
            paper.settle()
            val sessionHeight = assertNotNull(reader.currentPage).viewportHeight
            val actualHeight = paper.list.layoutInfo.viewportSize.height
            assertEquals((sessionHeight * density).roundToInt(), actualHeight,
                "density=$density 时正式 LazyColumn 可见高度须与 session 的 CSS 视口一致")
        }
    }

    @Test
    fun `sticky top 在连续滚动中吸顶且按章节底边限制`() = withScrollSession(
        progressBookEntries(
            listOf("<div id='sticky'><a href='#target'>吸顶链接</a></div>" +
                (1..30).joinToString("") { "<p>第 ${it} 段正文。</p>" } + "<p id='target'>目标段落。</p>"),
            "#sticky{position:sticky;top:0;height:24px;background:#ff0000}p{height:72px;margin:0}",
        ),
        ChapterCacheBudget(),
    ) { reader, book, _, _ ->
        withPaperScene(reader, cssSize = IntSize(240, 280), density = 2f) { paper ->
            paper.settle()
            assertTrue(reader.scrollPages.first().segment.content.stickyGroups.isNotEmpty())
            assertNotNull(reader.completeScrollChapterExtent(0))
            val geometry = readerPaperGeometry(paper.size, paper.density, paperPreferences().margins,
                paperPreferences().cornerInfo, showDeviceStatus = false)
            val stickyGroup = reader.scrollPages.first().segment.content.stickyGroups.single()
            val stickyBounds = stickyGroup.bounds
            fun pixelAt(y: Float) = Bitmap().use { bitmap ->
                assertTrue(bitmap.allocPixels(paper.surface.imageInfo))
                paper.surface.makeImageSnapshot().use { assertTrue(it.readPixels(bitmap)) }
                bitmap.getColor((geometry.contentOrigin.x + stickyBounds.center.x * paper.density).roundToInt(),
                    (geometry.contentOrigin.y + y * paper.density).roundToInt())
            }
            assertEquals(0xFFFF0000.toInt(), pixelAt(stickyBounds.center.y), "初始块背景应为红色")

            val searchHit = reader.searchChapter(0, "吸顶链接").single()
            val searchCfi = assertNotNull(reader.resolveSearchHit(searchHit))
            reader.navigate(ReaderNavigationTarget.Cfi(searchCfi))
            paper.until { reader.readingCfi == searchCfi && reader.navigationState == ReaderNavigationState.Idle }
            reader.highlightSearchHit(searchHit, searchCfi)
            paper.until { reader.searchHighlight != null }

            paper.list.requestScrollToItem(3)
            paper.until { paper.list.firstVisibleItemIndex >= 3 }
            repeat(3) { paper.frame() }
            val placement = stickyPlacements(reader, reader.scrollPages, paper.list.layoutInfo, paper.density).singleOrNull()
            assertNotNull(placement, "滚动窗口应生成吸顶叠层")
            assertEquals(0f, placement.screenTop, .5f, "top:0 应停在视口顶边")
            assertEquals(0xFFFF0000.toInt(), pixelAt(8f), "吸顶块应绘制在连续视口顶部")

            val pinnedContent = placement.page.segment.content
            val pinnedPage = assertNotNull(reader.pageAt(PageTarget(placement.page.chapterIndex, placement.page.pageIndex)))
            val shift = pinnedContent.lines.firstNotNullOfOrNull { segmentLine ->
                pinnedPage.lines.firstOrNull {
                    it.firstOffset == segmentLine.firstOffset && it.endOffset == segmentLine.endOffset
                }?.let { segmentLine.rect.top - it.rect.top }
            } ?: 0f
            val marks = assertNotNull(reader.searchHighlight)
                .rectsForPage(placement.page.pageIndex).map { it.translate(Offset(0f, shift)) }
                .filter { it.overlaps(placement.group.bounds) }
            assertTrue(marks.isNotEmpty(), "sticky 标题应有搜索命中几何")
            val mark = Rect(
                marks.minOf { it.left }, marks.minOf { it.top },
                marks.maxOf { it.right }, marks.maxOf { it.bottom },
            )
            val screenMark = Rect(
                geometry.contentOrigin.x + mark.left * paper.density,
                geometry.contentOrigin.y + (placement.screenTop + mark.top - placement.group.bounds.top) * paper.density,
                geometry.contentOrigin.x + mark.right * paper.density,
                geometry.contentOrigin.y + (placement.screenTop + mark.bottom - placement.group.bounds.top) * paper.density,
            )
            fun pixelsIn(rect: Rect) = Bitmap().use { bitmap ->
                assertTrue(bitmap.allocPixels(paper.surface.imageInfo))
                paper.surface.makeImageSnapshot().use { assertTrue(it.readPixels(bitmap)) }
                buildList {
                    for (row in 0..3) for (column in 0..3) {
                        val x = (rect.left + rect.width * (column + .5f) / 4).roundToInt()
                        val y = (rect.top + rect.height * (row + .5f) / 4).roundToInt()
                        add(bitmap.getColor(x.coerceIn(0, paper.size.width - 1), y.coerceIn(0, paper.size.height - 1)))
                    }
                }
            }
            val highlightedPixels = pixelsIn(screenMark)
            reader.clearSearchHighlight()
            repeat(3) { paper.frame() }
            val unhighlightedPixels = pixelsIn(screenMark)
            assertTrue(highlightedPixels.zip(unhighlightedPixels).any { (highlighted, plain) -> highlighted != plain },
                "搜索高亮须随 sticky 标题绘制在吸顶位置")

            paper.list.requestScrollToItem(0, 80)
            paper.until { paper.list.firstVisibleItemIndex == 0 && paper.list.firstVisibleItemScrollOffset > 0 }
            val clickPlacement = assertNotNull(stickyPlacements(reader, reader.scrollPages, paper.list.layoutInfo, paper.density).singleOrNull())
            val line = reader.scrollPages.first().segment.content.lines.first { it.textLayout.layoutInput.text.text.contains("吸顶链接") }
            val linkPath = book.loadChapter(0).links.first().sourcePath
            val run = line.sourceRuns.first { it.domPath.take(linkPath.size) == linkPath }
            val local = line.textLayout.getBoundingBox(run.layoutStart).translate(line.layoutOrigin)
            val screen = geometry.contentOrigin + Offset(local.center.x * paper.density,
                (clickPlacement.screenTop + local.center.y - clickPlacement.group.bounds.top) * paper.density)
            val sourcePoint = assertNotNull(stickySourcePoint(clickPlacement, screen, geometry.contentOrigin, paper.density),
                "吸顶命中应逆变换回源切片坐标")
            assertEquals(local.center, sourcePoint)
            val sourceHit = assertNotNull(reader.hitTestScrollPage(0, 0, sourcePoint), "源切片原位置应命中链接")
            assertNotNull(reader.documentTargetFromHit(sourceHit, 0), "源切片命中应还原为链接目标")

            val pushed = stickyScreenTop(0f, 80f, 100f, stickyGroup)
            assertNotNull(pushed, "sticky 组进入父块底边限制区后仍参与绘制")
            assertTrue(pushed < 0f, "父块底边应将 sticky 组带离视口顶边")
        }
    }

    @Test
    fun 增量排版期间sticky吸顶且完成前后链接命中坐标一致() = withEpubBook(incrementalStickyEntries()) { book ->
        runBlocking {
            val fontStarted = CompletableDeferred<Unit>()
            val releaseFont = CountDownLatch(1)
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { request ->
                if (request.style == FontStyle.Italic) {
                    fontStarted.complete(Unit)
                    check(releaseFont.await(5, TimeUnit.SECONDS)) { "sticky 增量排版字体闸门未释放" }
                }
                LoadedBookFont(Font("serif", request.weight, request.style)) {}
            }
            val resolver = createFontFamilyResolver()
            val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
            try {
                withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
                    paper.until { fontStarted.isCompleted }
                    paper.until { reader.currentChapterPending && reader.scrollPages.size >= 5 }
                    assertNull(reader.completeScrollChapterExtent(0), "字体闸门应保持本章未完成")

                    paper.list.requestScrollToItem(3)
                    paper.until { paper.list.firstVisibleItemIndex >= 3 }
                    repeat(3) { paper.frame() }
                    assertNull(reader.completeScrollChapterExtent(0))
                    val beforePlacement = assertNotNull(stickyPlacements(
                        reader, reader.scrollPages, paper.list.layoutInfo, paper.density,
                    ).singleOrNull(), "章节未完成时已发布的 sticky 标题仍须参与吸顶")
                    assertEquals(0f, beforePlacement.screenTop, .5f)
                    val beforeSourcePoint = stickyLinkSourcePoint(reader, book, paper, beforePlacement)

                    releaseFont.countDown()
                    paper.until { reader.completeScrollChapterExtent(0) != null }
                    repeat(3) { paper.frame() }
                    val afterPlacement = assertNotNull(stickyPlacements(
                        reader, reader.scrollPages, paper.list.layoutInfo, paper.density,
                    ).singleOrNull())
                    assertEquals(beforePlacement.screenTop, afterPlacement.screenTop, .5f,
                        "视口仍远离章尾时，完成分页不能移动 sticky 标题")
                    assertEquals(beforeSourcePoint, stickyLinkSourcePoint(reader, book, paper, afterPlacement),
                        "章节完成前后，吸顶链接必须逆变换到同一源坐标")
                }
            } finally {
                releaseFont.countDown()
                job.cancelAndJoin()
                fonts.close()
            }
        }
    }

    @Test
    fun `短书中央空白可以打开菜单且二倍密度下正文链接仍正确命中`() = withScrollSession(
        listOf("<p><a href='#target'>跳转链接</a></p><p id='target'>目标文本</p>"),
    ) { reader, book, _, _ ->
        withPaperScene(reader, density = 2f) { paper ->
            paper.settle()
            assertTrue(reader.scrollPages.sumOf { it.segment.extent.toDouble() } < paper.cssSize.height / 3f,
                "测试正文须短于中央菜单区，确保点击的是空白")
            paper.tap(Offset(paper.size.width / 2f, paper.size.height / 2f))
            assertEquals(1, paper.menuOpens)

            val initialCfi = assertNotNull(reader.currentCfi)
            val initialVersion = reader.navigationVersion
            paper.tap(paper.linkPoint(book))
            paper.settle()
            assertEquals(initialVersion + 1, reader.navigationVersion, "正文链接只分派一次导航")
            assertNotEquals(initialCfi, reader.readingCfi)
            assertEquals(initialCfi, reader.currentCfi, "短书被真实列表边界钳制，首个可见行仍是原页首")
            assertEquals(1, paper.menuOpens, "链接点击不能额外触发菜单")
        }
    }

    @Test
    fun `短末页恢复钳制保留CFI且后续真实拖动继续保存并取消菜单点击`() = withScrollSession(
        listOf("<p>${"末页恢复与继续滚动。".repeat(90)}</p><p id='last' style='break-before:page'>尾部目标文字。</p>"),
    ) { reader, book, _, positions ->
        withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
            paper.settle()
            val last = reader.scrollPages.last()
            assertTrue(last.segment.extent < paper.list.layoutInfo.viewportSize.height,
                "目标须位于不能顶端对齐的短末页")
            val run = last.segment.content.lines.last().sourceRuns.last()
            val target = assertNotNull(ChapterCfiIndex(book.loadChapter(0)).pointAt(run.domPath, run.domStart))
            reader.navigate(ReaderNavigationTarget.Cfi(target))
            val expected = assertNotNull(reader.scrollRestorePosition)
            val notifications = positions.size
            paper.settle()

            val actual = paper.viewport()
            assertFalse(actual.chapterIndex == expected.chapterIndex && actual.pageIndex == expected.pageIndex &&
                kotlin.math.abs(actual.offset - expected.offset) < 1f, "必须实际触发列表边界钳制")
            assertNull(reader.scrollRestorePosition, "被钳制也必须结束恢复")
            assertEquals(target, reader.readingCfi)
            // 与会话同样从正式分页页构建一次，已紧凑的滚动载荷不能再次恢复接缝。
            val visible = ChapterScrollIndex(book.loadChapter(actual.chapterIndex), ScrollChapterLayout.fromPages(
                actual.chapterIndex, reader.scrollPages.filter { it.chapterIndex == actual.chapterIndex }.map {
                    assertNotNull(reader.pageAt(PageTarget(it.chapterIndex, it.pageIndex)))
                },
            )).cfiAt(actual.pageIndex, actual.offset)
            assertEquals(assertNotNull(visible), reader.currentCfi)
            assertNotEquals(target, reader.currentCfi, "可见首行必须服从真实列表钳制后的视口")
            assertEquals(notifications, positions.size, "恢复对账不能通知错误位置")
            repeat(5) { paper.frame() }
            assertEquals(target, reader.readingCfi, "恢复结束后的静止快照不能改写原文锚点")
            assertTrue(paper.list.canScrollBackward)

            paper.drag(
                Offset(paper.size.width / 2f, paper.size.height * .35f),
                Offset(paper.size.width / 2f, paper.size.height * .65f),
            )
            paper.settle()
            paper.until { reader.readingCfi != target && positions.lastOrNull() == reader.readingCfi }
            assertNotEquals(actual, paper.viewport(), "必须发生真实列表位移")
            assertEquals(0, paper.menuOpens, "在中央菜单区释放拖动也不能误判为点击")
            assertTrue(positions.size > notifications, "恢复后的用户位置仍应保存")
        }
    }

    @Test
    fun `紧预算下到达章尾会准备缺失邻章且真实拖动可跨章`() = withScrollSession(
        List(2) { index -> "<p>${"第${index}章连续正文文字。".repeat(160)}</p>" },
        cacheBudget = ChapterCacheBudget(0),
    ) { reader, _, _, _ ->
        withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
            paper.settle()
            assertNull(reader.pageAt(PageTarget(1, 0)), "远离章尾时邻章预排应受预算限制")
            reader.commit(PageTarget(0, null))
            paper.until { reader.pageAt(PageTarget(1, 0)) != null && reader.scrollRestorePosition == null }
            assertEquals(0, reader.currentChapterIndex)
            repeat(6) {
                if (reader.currentChapterIndex != 0) return@repeat
                paper.drag(Offset(paper.size.width / 2f, paper.size.height * .8f),
                    Offset(paper.size.width / 2f, paper.size.height * .2f))
                paper.settle()
            }
            assertEquals(1, reader.currentChapterIndex)
            assertEquals(1, paper.viewport().chapterIndex)

            repeat(8) {
                if (reader.currentChapterIndex != 1) return@repeat
                paper.drag(Offset(paper.size.width / 2f, paper.size.height * .2f),
                    Offset(paper.size.width / 2f, paper.size.height * .8f))
                paper.settle()
            }
            assertEquals(0, reader.currentChapterIndex, "反向拖动应恢复第一章原文位置")
            assertEquals(0, paper.viewport().chapterIndex, "反向拖动应让第一章重新进入视口顶部")
        }
    }

    @Test
    fun `前章尾页延迟时真实回拖不能跳入已发布的前章头部`() {
        val gated = AtomicBoolean(false)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val section = "<p style='break-before:page'>" + "补排期间反向拖动必须保留连续原文。".repeat(6) + "</p>"
        val previous = section.repeat(9) + "<p style='break-before:page'><img src='gate.png'/></p>" + section.repeat(8)
        val entries = progressBookEntries(listOf(previous, section.repeat(12)), "p{margin:0;padding:0;text-align:left}") +
            ("OPS/gate.png" to byteArrayOf(7))
        withScrollSession(entries, ChapterCacheBudget(0), decodeImage = {
            if (gated.get()) {
                entered.countDown()
                check(release.await(8, TimeUnit.SECONDS))
            }
            null
        }) { reader, _, _, _ ->
            try {
                withPaperScene(reader, cssSize = IntSize(240, 280)) { paper ->
                    paper.settle()
                    reader.prepareScrollChapter(1)
                    paper.until { reader.pageAt(PageTarget(1, 5)) != null }
                    gated.set(true)
                    reader.commit(PageTarget(1, 5))
                    paper.settle()
                    assertEquals(1, paper.viewport().chapterIndex)
                    assertTrue(paper.viewport().pageIndex in 4..5)
                    assertNull(reader.pageAt(PageTarget(0, 0)))
                    repeat(8) { if (entered.count != 0L && reader.currentChapterIndex == 1) paper.dragBackward() }
                    paper.until { entered.count == 0L && reader.pageAt(PageTarget(0, 0)) != null }
                    assertNull(reader.pageAt(PageTarget(0, null)), "闸门应拦住前章末页")
                    paper.dragBackward()
                    assertEquals(1, reader.currentChapterIndex, "前章头部不能冒充相邻章尾")
                    assertFalse(reader.scrollPages.any { it.chapterIndex == 0 })

                    release.countDown()
                    val tail = paper.awaitPreviousTailAtSeam()
                    var entry: Int? = null
                    repeat(6) {
                        if (entry == null) paper.dragBackward {
                            val visible = paper.viewport()
                            if (entry == null && visible.chapterIndex == 0) entry = visible.pageIndex
                        }
                    }
                    assertEquals(0, paper.viewport().chapterIndex)
                    assertTrue(assertNotNull(entry) >= tail - 1, "首次入章应接入已完成的前章章尾")
                }
            } finally {
                release.countDown()
            }
        }
    }

    private suspend fun ScrollPaperScene.dragBackward(observe: () -> Unit = {}) {
        drag(Offset(size.width / 2f, size.height * .2f), Offset(size.width / 2f, size.height * .8f), observe)
        until {
            observe()
            !list.isScrollInProgress
        }
    }

    private suspend fun ScrollPaperScene.awaitPreviousTailAtSeam(): Int {
        val target = PageTarget(0, null)
        until { reader.pageAt(target) != null && list.layoutInfo.totalItemsCount == reader.scrollPages.size }
        settle()
        val window = ScrollPaperWindow(reader.scrollPages)
        val first = list.firstVisibleItemIndex
        val visible = list.layoutInfo.visibleItemsInfo.first { it.index == first }
        val current = assertNotNull(window.pageAt(first, visible.key))
        assertEquals(1, current.chapterIndex, "前章前插时应保持当前可见切片")
        assertEquals(0, current.pageIndex)
        val preceding = window.pages[first - 1]
        assertEquals(0, preceding.chapterIndex)
        assertEquals(assertNotNull(reader.pageAt(target)?.endCfi), preceding.segment.content.endCfi)
        return preceding.pageIndex
    }
}

private fun paperPreferences() = ReaderPreferences(
    readingLayoutMode = ReadingLayoutMode.ContinuousScroll,
    cornerInfo = ReaderCornerInfo(
        topLeft = ReaderCornerContent.Hidden,
        topRight = ReaderCornerContent.Hidden,
        bottomLeft = ReaderCornerContent.Hidden,
        bottomRight = ReaderCornerContent.Hidden,
    ),
    showDeviceStatus = false,
)

internal suspend fun withPaperScene(
    reader: ReaderSession,
    density: Float = 1f,
    cssSize: IntSize = IntSize(360, 600),
    modifier: Modifier = Modifier,
    probe: ReaderScrollPaperProbe? = null,
    test: suspend (ScrollPaperScene) -> Unit,
) {
    val size = IntSize((cssSize.width * density).roundToInt(), (cssSize.height * density).roundToInt())
    val platform = ScrollTestPlatform()
    val scene = CanvasLayersComposeScene(size = size, density = Density(density), coroutineContext = coroutineContext,
        platformContext = platform)
    val surface = Surface.makeRasterN32Premul(size.width, size.height)
    try {
        val paper = ScrollPaperScene(reader, scene, surface, cssSize, size, density)
        paper.notices = platform::notices
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        scene.setContent {
            ReaderScrollPaper(reader, Modifier.fillMaxSize().then(modifier), paperPreferences(),
                ReaderPaperInteraction({ paper.menuOpens++ }, enabled = paper.enabled.value), paper.list,
                probe = probe)
        }
        test(paper)
    } finally {
        scene.close()
        surface.close()
    }
}

private fun withImageScrollSession(
    budget: ChapterCacheBudget,
    entries: Map<String, ByteArray> = resourceScrollEntries(),
    test: suspend (ReaderSession) -> Unit,
) {
    val directory = displayBoxCacheDirectory()
    val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
    try {
        withScrollSession(entries, budget, imageResources = resources) { reader, _, _, _ ->
            test(reader)
        }
    } finally {
        resources.close()
        runBlocking { resources.awaitClosed() }
        removeDisplayBoxCache(directory)
    }
    assertTrue(resources.imageUsage.owners.isEmpty())
    assertEquals(0, resources.imageUsage.tasks)
    assertEquals(0, resources.imageUsage.bitmapCount)
}

private fun resourceScrollEntries(): Map<String, ByteArray> {
    val body = (0..11).joinToString("") { index ->
        "<p style='break-before:page'>第${index + 1}片正文 ${"可见文字".repeat(14)}" +
            "<img src='picture.png' style='width:42px;height:28px'/> 片尾</p>"
    }
    return progressBookEntries(listOf(body), "p{margin:0;padding:0;text-align:left}") +
        ("OPS/picture.png" to displayBoxPng(240, 160))
}

private class ScrollTestPlatform : PlatformContext by PlatformContext.Empty {
    private val owners = mutableSetOf<SemanticsOwner>()
    override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
    }

    fun notices(): List<String> {
        fun text(node: SemanticsNode): List<String> =
            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::text)
        return owners.flatMap { text(it.unmergedRootSemanticsNode) }
    }
}

internal class ScrollPaperScene(
    val reader: ReaderSession,
    val scene: ComposeScene,
    val surface: Surface,
    val cssSize: IntSize,
    val size: IntSize,
    val density: Float,
) {
    lateinit var notices: () -> List<String>
    val list = LazyListState()
    val enabled = mutableStateOf(true)
    var menuOpens = 0
    private var eventTime = 0L

    suspend fun frame() {
        // 只驱动正式 Compose 布局和手势，不导出图像。
        scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
        delay(1)
    }

    suspend fun until(ready: () -> Boolean) = withTimeout(5_000) {
        do { frame() } while (!ready())
    }

    suspend fun settle() = until {
        reader.currentPage != null && !reader.currentChapterPending &&
            reader.navigationState == ReaderNavigationState.Idle && reader.scrollRestorePosition == null && list.layoutInfo.visibleItemsInfo.isNotEmpty() &&
            !list.isScrollInProgress && !scene.hasInvalidations()
    }

    fun viewport(): ReaderScrollViewport {
        val page = reader.scrollPages[list.firstVisibleItemIndex]
        return ReaderScrollViewport(page.chapterIndex, page.pageIndex,
            list.firstVisibleItemScrollOffset / density, reader.navigationVersion)
    }

    fun linkPoint(book: EpubBook): Offset {
        val geometry = readerPaperGeometry(size, density, paperPreferences().margins,
            paperPreferences().cornerInfo, showDeviceStatus = false)
        for (item in list.layoutInfo.visibleItemsInfo) {
            val page = reader.scrollPages[item.index]
            val linkPath = book.loadChapter(page.chapterIndex).links.firstOrNull()?.sourcePath ?: continue
            for (line in page.segment.content.lines) for (run in line.sourceRuns) {
                if (run.domPath.take(linkPath.size) != linkPath) continue
                val bounds = line.textLayout.getBoundingBox(run.layoutStart).translate(line.layoutOrigin)
                if (!bounds.isEmpty) return geometry.contentOrigin +
                    Offset(bounds.center.x * density, item.offset + bounds.center.y * density)
            }
        }
        error("正文没有可点击链接")
    }

    private fun send(type: PointerEventType, point: Offset, pressed: Boolean) {
        eventTime += 32
        scene.sendPointerEvent(type, point, timeMillis = eventTime, type = PointerType.Touch,
            buttons = PointerButtons(if (pressed) 1 else 0))
    }

    suspend fun tap(point: Offset) {
        send(PointerEventType.Press, point, true)
        frame()
        send(PointerEventType.Release, point, false)
        frame()
    }

    suspend fun drag(from: Offset, to: Offset, observe: () -> Unit = {}) {
        send(PointerEventType.Press, from, true)
        frame()
        observe()
        repeat(5) { index ->
            send(PointerEventType.Move, from + (to - from) * ((index + 1) / 5f), true)
            frame()
            observe()
        }
        send(PointerEventType.Release, to, false)
        frame()
        observe()
    }
}

private fun incrementalStickyEntries(): Map<String, ByteArray> {
    val body = "<div id='sticky'><a href='#target'>增量吸顶链接</a></div>" +
        (1..14).joinToString("") { "<p style='break-after:page'>前置段落 $it</p>" } +
        "<p id='gate'>分页闸门</p><p id='target'>目标段落</p>"
    val css = """
        @font-face { font-family: blocked; src: url(blocked.otf); font-style: italic; }
        #sticky { position: sticky; top: 0; height: 24px; background: #ff0000; }
        p { height: 72px; margin: 0; }
        #gate { font-family: blocked; font-style: italic; }
    """.trimIndent()
    return progressBookEntries(listOf(body), css).toMutableMap().apply {
        this["OPS/book.opf"] = getValue("OPS/book.opf").decodeToString()
            .replace("</manifest>", "<item id='blocked' href='blocked.otf' media-type='font/otf'/></manifest>")
            .encodeToByteArray()
        this["OPS/blocked.otf"] = ByteArray(28).also { it[1] = 1; it[5] = 1; it[23] = 28 }
    }
}

private fun stickyLinkSourcePoint(
    reader: ReaderSession,
    book: EpubBook,
    paper: ScrollPaperScene,
    placement: StickyPlacement,
): Offset {
    val geometry = readerPaperGeometry(paper.size, paper.density, paperPreferences().margins,
        paperPreferences().cornerInfo, showDeviceStatus = false)
    val content = placement.page.segment.content
    val line = content.lines.first { it.textLayout.layoutInput.text.text.contains("增量吸顶链接") }
    val linkPath = book.loadChapter(placement.page.chapterIndex).links.first().sourcePath
    val run = line.sourceRuns.first { it.domPath.take(linkPath.size) == linkPath }
    val local = line.textLayout.getBoundingBox(run.layoutStart).translate(line.layoutOrigin)
    val screen = geometry.contentOrigin + Offset(local.center.x * paper.density,
        (placement.screenTop + local.center.y - placement.group.bounds.top) * paper.density)
    val source = assertNotNull(stickySourcePoint(placement, screen, geometry.contentOrigin, paper.density),
        "吸顶坐标应逆变换回源切片")
    assertEquals(local.center, source)
    val hit = assertNotNull(reader.hitTestScrollPage(placement.page.chapterIndex, placement.page.pageIndex, source),
        "源切片坐标应命中链接")
    assertNotNull(reader.documentTargetFromHit(hit, placement.page.chapterIndex), "源切片命中应解析为链接目标")
    return source
}
