package dev.composeepub.demo.ui

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.MonotonicFrameClock
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.scene.ComposeScene
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.navigation.ReaderNavigationTarget
import dev.composeepub.demo.position.progressBookEntries
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PageTurnTest {
    @Test
    fun 书脊指定的方向优先于正文竖排且局部竖排不反转翻页() {
        val vertical = "body{writing-mode:vertical-rl}"
        val local = "p{writing-mode:vertical-rl}"
        fun verify(css: String, spine: String?, expected: Float) {
            withTurn(listOf("<p>甲乙</p>"), mutableListOf(), readerCss = css, progression = spine) { reader, turn, _ ->
                reader.setEpubContentSize(IntSize(120, 200), TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr))
                await { reader.currentPage?.viewportWidth == 120 }
                assertEquals(expected, turn.horizontalSign)
            }
        }
        verify(vertical, null, -1f)
        verify(vertical, "ltr", 1f)
        verify(local, null, 1f)
        verify(local, "rtl", -1f)
    }

    @Test
    fun `跨章未就绪时保留纸边且松手后接续动画只提交一次`() = withColdTurn { reader, turn, positions, gate, clock ->
        val initial = positions.toList()
        turn.startDrag()
        turn.dragBy(-.6f)
        assertEquals(-.08f, turn.offset)
        turn.endDrag(true)
        yield()
        assertTrue(turn.waiting)
        assertEquals(-.08f, turn.offset)
        assertEquals(initial, positions)
        gate.countDown()
        await { clock.frameCount > 2 }
        assertTrue(turn.offset in -.5f..<-.08f, "应从已露出的纸边继续翻页，位移 ${turn.offset}")
        assertEquals(0, reader.currentChapterIndex)
        clock.resume()
        await { reader.currentChapterIndex == 1 && turn.offset == 0f }
        assertEquals(initial + reader.currentCfi, positions)
        assertFalse(turn.waiting)
    }

    @Test
    fun `跨章拖动中就绪时追上最新触点且反向拖回可撤销`() = withColdTurn { reader, turn, positions, gate, clock ->
        val initial = positions.toList()
        turn.startDrag()
        turn.dragBy(-.6f)
        gate.countDown()
        await { clock.frameCount > 2 }
        assertTrue(turn.offset in -.59f..<-.08f)
        turn.dragBy(.2f)
        clock.resume()
        await { kotlin.math.abs(turn.offset + .4f) < .001f }
        turn.dragBy(.35f)
        turn.endDrag(true)
        await { turn.offset == 0f }
        assertEquals(initial, positions)
        assertEquals(0, reader.currentChapterIndex)
    }

    @Test
    fun `冷跨章短拖立即回弹且晚到页面不提交`() = withColdTurn { reader, turn, positions, gate, clock ->
        val initial = positions.toList()
        turn.startDrag()
        turn.dragBy(-.12f)
        turn.endDrag(true)
        assertFalse(turn.waiting)
        clock.resume()
        await { turn.offset == 0f }
        assertNull(reader.pageAt(PageTarget(1, 0)))
        gate.countDown()
        await { reader.pageAt(PageTarget(1, 0)) != null }
        assertEquals(initial, positions)
        assertEquals(0, reader.currentChapterIndex)
    }

    @Test
    fun `零预算取消和重置均归还显式目标且回翻只提交真实末页`() {
        val positions = mutableListOf<String>()
        val first = "<p>甲</p><p style='break-before:page'>乙</p>"
        withTurn(listOf(first, "<p>丙</p>"), positions, budget = ChapterCacheBudget(0)) { reader, turn, clock ->
            clock.resume()
            assertTrue(reader.turnPage(true))
            await { 1 in reader.cacheUsage.skippedChapters }
            turn.startDrag()
            turn.dragBy(-.12f)
            turn.endDrag(false)
            await { turn.offset == 0f && 1 in reader.cacheUsage.skippedChapters }
            assertEquals(setOf(0), reader.cacheUsage.retainedChapters)
            assertTrue(turn.navigate(1))
            await { reader.currentChapterIndex == 1 }
            val saved = positions.toList()
            turn.startDrag()
            turn.dragBy(.6f)
            assertEquals(.08f, turn.offset)
            await { reader.pageAt(PageTarget(0, null)) != null }
            turn.reset()
            assertEquals(setOf(1), reader.cacheUsage.retainedChapters)
            assertEquals(saved, positions)
            turn.startDrag()
            turn.dragBy(.6f)
            turn.endDrag(true)
            assertEquals(.08f, turn.offset)
            await { reader.currentChapterIndex == 0 }
            assertEquals(2, reader.currentChapterPageNumber)
            assertEquals(saved.size + 1, positions.size)
        }
    }

    private fun Surface.sample(x: Int): Int = Bitmap().use { pixels ->
        check(pixels.allocPixels(imageInfo))
        makeImageSnapshot().use { check(it.readPixels(pixels)) }
        pixels.getColor(x, 200)
    }

    @Test
    fun `目标未交付时真实纸面露出窄边且回弹后恢复正文`() {
        val bodies = listOf("red", "blue").map { "<div style='background:$it;height:280px'>文字</div>" }
        withTurnPaper(bodies, ChapterCacheBudget(0)) { reader, turn, surface, draw ->
            draw()
            val red = 0xffff0000.toInt()
            assertEquals(red, surface.sample(325))
            turn.startDrag()
            turn.dragBy(-.6f)
            repeat(2) { draw() }
            assertTrue(turn.waiting)
            assertEquals(red, surface.sample(300))
            assertTrue(surface.sample(325) != red)
            turn.endDrag(false)
            await { turn.offset == 0f }
            repeat(2) { draw() }
            assertEquals(red, surface.sample(325))
            assertEquals(0, reader.currentChapterIndex)
        }
    }

    @Test
    fun `三页窗口换向复用热邻页且仅新进入的纸面需要录制`() {
        val body = (1..6).joinToString("") { "<p style='break-before:page'>第${it}页</p>" }
        lateinit var layers: PaperLayers
        withTurnPaper(listOf(body, body), observeLayers = { layers = it }) { reader, turn, _, draw ->
            assertEquals(3, reader.pagedLayerCapacity(IntSize(360, 480)))
            assertTrue(reader.turnPage(true))
            draw()
            val warm = layers.stats
            assertEquals(3, warm.retained, "$warm")
            val usage = reader.memoryUsage
            assertEquals(reader.cacheUsage.budgetBytes + usage.presentedLayerBytes, usage.budgetBytes)
            for (direction in listOf(-1, 1, -1, 1)) {
                turn.startDrag()
                turn.dragBy(direction * .35f)
                draw()
                turn.reset()
                draw()
            }
            assertEquals(warm.misses, layers.stats.misses)
            for (direction in listOf(1, -1, 1, -1)) {
                val before = layers.stats
                val pageIndex = assertNotNull(reader.currentPageIndex)
                assertTrue(turn.navigate(direction))
                await { reader.currentPageIndex == pageIndex + direction && !turn.waiting }
                draw()
                assertEquals(before.misses + 1, layers.stats.misses, "每次仅录制新入窗的邻页")
                assertEquals(before.releases + 1, layers.stats.releases, "只归还移出窗口的纸面")
                assertEquals(before.invalidations, layers.stats.invalidations, "换位后的热纸面不应失效")
                assertEquals(3, layers.stats.retained)
            }
        }
        assertEquals(0, layers.stats.retained)
        assertEquals(layers.stats.misses, layers.stats.releases)
    }

    @Test
    fun `首两页完成翻页往返保持三张热纸面直到离场释放`() {
        val body = "<div style='height:280px;background:red'>第一页</div>" +
            "<div style='break-before:page;height:280px;background:blue'>第二页</div>" +
            "<div style='break-before:page;height:280px;background:lime'>第三页</div>" +
            (4..6).joinToString("") { "<p style='break-before:page'>第${it}页</p>" }
        lateinit var layers: PaperLayers
        withTurnPaper(listOf(body, body), observeLayers = { layers = it }) { reader, turn, surface, draw ->
            assertEquals(3, reader.pagedLayerCapacity(IntSize(360, 480)))
            suspend fun navigate(target: Int, direction: Int) {
                assertTrue(turn.navigate(direction))
                await { reader.currentChapterIndex == 0 && reader.currentPageIndex == target && !turn.waiting }
                draw()
            }
            assertEquals(0, reader.currentPageIndex)
            draw()
            assertEquals(0xffff0000.toInt(), surface.sample(325))
            assertEquals(2, layers.stats.retained, "书首尚未翻页时不应提前录制第三页")
            navigate(1, 1)
            assertEquals(0xff0000ff.toInt(), surface.sample(325))
            val warm = layers.stats
            assertEquals(3, warm.retained)
            val third = assertNotNull(reader.pageAt(PageTarget(0, 2)))
            val prepared = layers.paints.paint(third)
            fun presentingOwners() = assertNotNull(reader.imageOwnershipUsage).owners[ReaderImageOwnerKind.Presenting] ?: 0
            // 各热页分别持有正文图层租约和组合节点租约；只保留缓存图层会在书首少一份。
            val warmOwners = presentingOwners()
            assertEquals(3, warmOwners - warm.retained)
            repeat(2) {
                navigate(0, -1)
                assertEquals(0xffff0000.toInt(), surface.sample(325), "备用第三页必须保持在屏外")
                assertEquals(warmOwners, presentingOwners(), "第三页退到可见窗口外时应保留节点租约")
                assertEquals(warm.misses, layers.stats.misses, "回到第一页应复用已录制的纸面")
                navigate(1, 1)
                assertEquals(0xff0000ff.toInt(), surface.sample(325))
                assertEquals(warmOwners, presentingOwners(), "返回第二页应沿用相同数量的纸面租约")
                assertEquals(warm.misses, layers.stats.misses, "返回第二页时第三页应仍为热页")
                assertTrue(layers.paints.paint(third) === prepared, "复用第三页图层时不应重复准备文字配色")
            }
        }
        assertEquals(0, layers.stats.retained)
        assertEquals(layers.stats.misses, layers.stats.releases)
    }

    @Test
    fun `书首热页换位沿用图片纸面且后层页色正确`() {
        val data = Base64.getEncoder().encodeToString(displayBoxPng())
        val body = "<div><img src='data:image/png;base64,$data' style='width:300px;height:280px'/></div>" +
            "<div style='break-before:page;background:blue;height:280px'>第二页</div>" +
            "<div style='break-before:page;background:lime;height:280px'>第三页</div>"
        lateinit var layers: PaperLayers
        withTurnPaper(listOf(body, "<p>下一章</p>"), decode = ::decodeDisplayBoxOriginal,
            observeLayers = { layers = it }) { reader, turn, surface, draw ->
            suspend fun render() { repeat(2) { draw(); yield() } }
            suspend fun go(index: Int, direction: Int) {
                assertTrue(turn.navigate(direction))
                await { reader.currentPageIndex == index && reader.currentChapterIndex == 0 && !turn.waiting }
                render()
            }
            val green = 0xff386641.toInt()
            val purple = 0xff7353a5.toInt()
            val blue = 0xff0000ff.toInt()
            go(1, 1)
            val warm = layers.stats
            assertEquals(3, warm.retained)
            val owners = assertNotNull(reader.imageOwnershipUsage).owners[ReaderImageOwnerKind.Presenting]
            assertEquals(6, owners)
            repeat(2) {
                go(0, -1)
                assertEquals(green, surface.sample(80))
                assertEquals(purple, surface.sample(230))
                turn.startDrag()
                turn.dragBy(-.5f)
                render()
                assertEquals(purple, surface.sample(80), "首张图片左移后应露出右半图案")
                assertEquals(blue, surface.sample(280), "露出的下层应是第二页")
                turn.reset()
                go(1, 1)
                assertEquals(blue, surface.sample(80))
                assertEquals(blue, surface.sample(280))
                assertEquals(warm.misses, layers.stats.misses)
                assertEquals(warm.releases, layers.stats.releases)
                assertEquals(owners, assertNotNull(reader.imageOwnershipUsage).owners[ReaderImageOwnerKind.Presenting])
            }
        }
        assertEquals(0, layers.stats.retained)
        assertEquals(layers.stats.misses, layers.stats.releases)
    }

    @Test
    fun `书末备用页不遮挡末页或回翻露出的前页`() {
        val last = listOf("red", "blue", "green").joinToString("") {
            "<div style='break-before:page;background:$it;height:280px'>正文</div>"
        }
        lateinit var layers: PaperLayers
        withTurnPaper(listOf("<p>首页</p>", last), observeLayers = { layers = it }) { reader, turn, surface, draw ->
            reader.jumpToChapter(1)
            await { reader.currentChapterIndex == 1 }
            assertTrue(reader.turnPage(true))
            draw()
            val warm = layers.stats
            assertEquals(3, warm.retained)
            assertTrue(reader.turnPage(true))
            draw()
            assertNull(reader.adjacent(1))
            assertEquals(0xff008000.toInt(), surface.sample(120))
            turn.startDrag()
            turn.dragBy(.5f)
            repeat(2) { draw() }
            assertEquals(0xff0000ff.toInt(), surface.sample(100))
            assertEquals(0xff008000.toInt(), surface.sample(280))
            turn.reset()
            draw()
            assertEquals(warm.misses, layers.stats.misses)
            assertEquals(3, layers.stats.retained)
        }
    }

    private fun Surface.amberPixels(rect: androidx.compose.ui.geometry.Rect): Int = Bitmap().use { pixels ->
        check(pixels.allocPixels(imageInfo))
        makeImageSnapshot().use { check(it.readPixels(pixels)) }
        var count = 0
        for (y in rect.top.toInt() until rect.bottom.toInt()) for (x in rect.left.toInt() until rect.right.toInt()) {
            val color = pixels.getColor(x, y)
            val red = color ushr 16 and 255
            val green = color ushr 8 and 255
            val blue = color and 255
            if (red - green > 12 && green - blue > 30) count++
        }
        count
    }

    @Test
    fun `搜索高亮出现与清除复用正文图层且翻页后无残留`() {
        val body = "<p>needle</p><p style='break-before:page'>second</p>"
        lateinit var layers: PaperLayers
        withTurnPaper(listOf(body, body), observeLayers = { layers = it }) { reader, turn, surface, draw ->
            val hit = reader.searchChapter(0, "needle").single()
            val cfi = assertNotNull(reader.resolveSearchHit(hit))
            reader.navigate(ReaderNavigationTarget.Cfi(cfi))
            await { reader.readingCfi == cfi && reader.navigationState == ReaderNavigationState.Idle }
            repeat(2) { draw() }
            val misses = layers.stats.misses
            assertTrue(misses > 0)
            reader.highlightSearchHit(hit, cfi)
            await { reader.searchHighlightRects.isNotEmpty() }
            val prefs = ReaderPreferences(showDeviceStatus = false)
            val origin = readerPaperGeometry(IntSize(360, 480), 1f, prefs.margins, prefs.cornerInfo).contentOrigin
            val rect = reader.searchHighlightRects.first().translate(origin)
            repeat(2) { draw() }
            assertTrue(surface.amberPixels(rect) > 0, "命中行应出现琥珀色高亮")
            assertEquals(misses, layers.stats.misses)
            reader.clearSearchHighlight()
            repeat(2) { draw() }
            assertEquals(0, surface.amberPixels(rect))
            assertEquals(misses, layers.stats.misses)
            reader.highlightSearchHit(hit, cfi)
            await { reader.searchHighlightRects.isNotEmpty() }
            repeat(2) { draw() }
            assertTrue(surface.amberPixels(rect) > 0)
            assertTrue(turn.navigate(1))
            await { reader.currentPageIndex == 1 && !turn.waiting }
            repeat(2) { draw() }
            assertEquals(0, surface.amberPixels(rect), "翻至无命中的第二页应清除原位置的高亮")
        }
    }

    @Test
    fun `根固定渐变经缓存图层随翻页纸面移动且回弹无需重录`() {
        val body = (1..3).joinToString("") { "<p>第${it}页正文。</p>" }
        val css = "html{background:linear-gradient(to right,red 0%,red 50%,blue 50%,blue 100%) fixed}" +
            "p{margin:0;break-before:page;font-size:16px;line-height:20px}"
        lateinit var layers: PaperLayers
        withTurnPaper(listOf(body, body), observeLayers = { layers = it }, readerCss = css) { _, turn, surface, draw ->
            fun pixel(x: Int): Int = Bitmap().use { bitmap ->
                check(bitmap.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
                bitmap.getColor(x, 240)
            }

            draw()
            val red = 0xffff0000.toInt()
            val blue = 0xff0000ff.toInt()
            assertEquals(red, pixel(80), "当前纸面左半渐变应为红色")
            val warm = layers.stats
            assertTrue(warm.retained > 0)

            turn.startDrag()
            turn.dragBy(-.4f)
            repeat(2) { draw() }
            assertEquals(blue, pixel(80), "纸面左移后同一屏幕点应落到该纸面的蓝色半区")
            assertEquals(warm.misses, layers.stats.misses, "动画只移动已录制的正文纸面层")
            // 位移可直接复合已有图层，无需重新调用 PaperLayers.draw。
            assertEquals(warm.releases, layers.stats.releases)

            turn.endDrag(false)
            await { turn.offset == 0f }
            repeat(2) { draw() }
            assertEquals(red, pixel(80), "回弹后恢复原纸面坐标的红色半区")
            assertEquals(warm.misses, layers.stats.misses, "复位复用原固定背景图层")
            assertEquals(warm.releases, layers.stats.releases)
        }
    }

    @Test
    fun `当前两张纸面的估算超过章节预算时仍可预排且图层独立额度受限`() {
        val body = (1..7).joinToString("") { "<p style='break-before:page'>第${it}页</p>" }
        withTurnPaper(listOf(body, body, body), ChapterCacheBudget(850_000)) { reader, _, _, draw ->
            assertEquals(2, reader.pagedLayerCapacity(IntSize(360, 480)))
            // 章末最后一帧来不及重绘时，上一帧的两张图层仍属于同一翻页窗口。
            repeat(5) { assertTrue(reader.turnPage(true)); draw(); yield() }
            repeat(2) { assertTrue(reader.turnPage(true)) }
            val usage = reader.memoryUsage
            assertTrue(usage.presentedLayerBytes > 850_000, "$usage")
            assertEquals(1_275_000L, usage.budgetBytes)
            draw()
            await { reader.pageAt(PageTarget(2, 0)) != null }
            assertNotNull(reader.pageAt(PageTarget(0, null)))
            assertFalse(reader.memoryUsage.overBudget)
        }
    }

    @Test
    fun `翻过多页后跨章不让旧纸面挤掉下一章和回翻末页`() {
        val body = (1..7).joinToString("") { "<p style='break-before:page'>第${it}页</p>" }
        // 预算能容纳两张正文纸面和三章文字，第三张纸面会挤掉邻章。
        withTurnPaper(listOf(body, body, body), ChapterCacheBudget(1_300_000)) { reader, turn, _, draw ->
            repeat(7) {
                assertTrue(reader.turnPage(true))
                draw()
                yield()
            }
            assertEquals(1, reader.currentChapterIndex)
            assertNotNull(reader.pageAt(PageTarget(0, null)), "回翻末页被淘汰，${reader.cacheUsage}")
            await { reader.pageAt(PageTarget(2, 0)) != null }
            repeat(6) { assertTrue(reader.turnPage(true)); draw() }
            assertTrue(turn.navigate(1))
            assertFalse(turn.waiting)
            await { reader.currentChapterIndex == 2 }
            assertTrue(turn.navigate(-1))
            assertFalse(turn.waiting)
            await { reader.currentChapterIndex == 1 && reader.currentChapterPageNumber == 7 }
        }
    }

    @Test
    fun 快甩短拖可提交而反向松手撤销长拖且剩余距离越短耗时越少() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>甲</p>", "<p>乙</p>"), positions) { reader, turn, clock ->
            await { reader.pageAt(PageTarget(1, 0)) != null }
            clock.resume()
            turn.startDrag()
            turn.dragBy(-.12f)
            turn.releaseDrag(true, -10f)
            await { reader.currentChapterIndex == 1 && turn.offset == 0f }
            val fastFrames = clock.frameCount
            turn.startDrag()
            turn.dragBy(.72f)
            turn.releaseDrag(true, -2f)
            await { turn.offset == 0f }
            assertEquals(1, reader.currentChapterIndex)
            assertEquals(2, positions.size)
            val beforeTap = clock.frameCount
            turn.navigate(-1)
            await { reader.currentChapterIndex == 0 && turn.offset == 0f }
            val tapFrames = clock.frameCount - beforeTap
            assertTrue(fastFrames < tapFrames && tapFrames <= 11, "快甩 $fastFrames 帧，点按 $tapFrames 帧")
            assertTrue(coverSettleMillis(.15f, 0f) < coverSettleMillis(.8f, 0f))
        }
    }

    @Test
    fun 跨章覆盖前后方向复用同一纸面且翻到一半时两页都可见() {
        val bodies = listOf("red", "blue", "lime").map { "<div style='background:$it;height:280px'>文字</div>" }
        withTurnPaper(bodies) { reader, turn, surface, draw ->
            suspend fun assertColors(left: Long, right: Long) {
                // 首帧提交重排后的图层，下一帧应用拖动位移。
                repeat(2) { draw(); yield() }
                Bitmap().use { pixels ->
                    check(pixels.allocPixels(surface.imageInfo))
                    surface.makeImageSnapshot().use { check(it.readPixels(pixels)) }
                    assertEquals(left.toInt(), pixels.getColor(80, 200))
                    assertEquals(right.toInt(), pixels.getColor(280, 200), "位移 ${turn.offset}")
                }
            }
            turn.startDrag()
            turn.dragBy(-.5f)
            assertEquals(1, turn.target?.chapterIndex)
            assertColors(0xffff0000, 0xff0000ff)
            turn.endDrag(true)
            await { reader.currentChapterIndex == 1 && reader.pageAt(PageTarget(2, 0)) != null }
            turn.startDrag()
            turn.dragBy(-.5f)
            assertColors(0xff0000ff, 0xff00ff00)
            turn.dragBy(1f)
            assertEquals(0, turn.target?.chapterIndex)
            assertColors(0xffff0000, 0xff0000ff)
            turn.endDrag(true)
            await { turn.offset == 0f }
            assertEquals(0, reader.currentChapterIndex)
        }
    }

    @Test
    fun `覆盖动画期间四次前进和两次后退逐一提交相邻页`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            await { reader.pageAt(PageTarget(0, 4)) != null }
            assertTrue(turn.navigate(1))
            await { turn.offset < 0f }
            repeat(3) { assertTrue(turn.navigate(1)) }
            repeat(2) { assertTrue(turn.navigate(-1)) }
            assertEquals(1, positions.size)
            clock.resume()
            await { reader.currentChapterPageNumber == 3 && turn.offset == 0f && positions.size == 7 }
            assertEquals(5, positions.take(5).distinct().size)
            assertEquals(listOf(positions[3], positions[2]), positions.takeLast(2))
            assertEquals(positions[2], reader.currentCfi)
        }
    }

    @Test
    fun `跨章排队在书尾停止且不把余下方向带给下一次输入`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>甲</p>", "<p>乙</p>", "<p>丙</p>"), positions) { reader, turn, clock ->
            await { reader.pageAt(PageTarget(1, 0)) != null }
            repeat(3) { assertTrue(turn.navigate(1)) }
            assertTrue(turn.navigate(-1))
            clock.resume()
            await { reader.currentChapterIndex == 2 && turn.offset == 0f }
            assertEquals(3, positions.size)
            assertTrue(turn.navigate(-1))
            await { reader.currentChapterIndex == 1 && turn.offset == 0f }
            assertEquals(positions[1], positions.last())
            assertEquals(4, positions.size)
        }
    }

    @Test
    fun `重置清空排队方向且下一次只提交一页`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            await { reader.pageAt(PageTarget(0, 3)) != null }
            repeat(3) { assertTrue(turn.navigate(1)) }
            await { turn.offset < 0f }
            turn.reset()
            assertEquals(0f, turn.offset)
            assertNull(turn.target)
            assertTrue(turn.navigate(1))
            clock.resume()
            await { reader.currentChapterPageNumber == 2 && turn.offset == 0f }
            assertEquals(2, positions.size)
        }
    }

    @Test
    fun `覆盖拖动按方向切换相邻页且释放后才保存进度`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            await { reader.pageAt(PageTarget(0, 2)) != null }
            val first = assertNotNull(reader.currentCfi)
            turn.startDrag()
            turn.dragBy(-0.6f)
            assertEquals(-0.6f, turn.offset)
            assertEquals(reader.adjacent(1), turn.target)
            assertEquals(listOf(first), positions)
            turn.endDrag(commit = true)
            clock.resume()
            await { reader.currentChapterPageNumber == 2 && turn.offset == 0f }

            val second = assertNotNull(reader.currentCfi)
            turn.startDrag()
            turn.dragBy(-0.2f)
            assertEquals(reader.adjacent(1), turn.target)
            turn.dragBy(0.8f)
            assertEquals(0.6f, turn.offset, .001f)
            assertEquals(reader.adjacent(-1), turn.target)
            assertEquals(listOf(first, second), positions)
            turn.endDrag(commit = true)
            await { reader.currentChapterPageNumber == 1 && turn.offset == 0f }
            assertEquals(listOf(first, second, first), positions)
        }
    }

    @Test
    @OptIn(InternalComposeUiApi::class)
    fun `覆盖翻页纸面鼠标短拖回弹且随后长拖只提交一次`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(200)}</p>"), positions) { reader, turn, clock ->
            val size = IntSize(360, 480)
            val scene = CanvasLayersComposeScene(size = size, density = Density(1f), coroutineContext = coroutineContext)
            try {
                Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                    val version = reader.navigationVersion
                    scene.setContent {
                        ReaderPaper(reader, turn, Modifier.fillMaxSize(), ReaderPreferences(showDeviceStatus = false),
                            ReaderPaperInteraction({ error("拖动不应打开菜单") }, enabled = true))
                    }
                    await {
                        scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                        reader.navigationVersion != version && reader.currentPage != null &&
                            reader.adjacent(1)?.let { reader.pageAt(it) != null } == true
                    }
                    clock.resume()
                    checkMouseDrag(scene, reader, turn, positions)
                }
            } finally { scene.close() }
        }
    }

    @OptIn(InternalComposeUiApi::class)
    private suspend fun checkMouseDrag(
        scene: ComposeScene, reader: ReaderSession, turn: PageTurn, positions: List<String>,
    ) {
        val initial = assertNotNull(reader.currentCfi)
        val saved = positions.toList()
        val page = assertNotNull(reader.currentPageIndex)
        var time = 0L
        fun mouse(type: PointerEventType, x: Float) {
            time += 200
            scene.sendPointerEvent(type, Offset(x, 240f), timeMillis = time, type = PointerType.Mouse,
                buttons = PointerButtons(if (type == PointerEventType.Release) 0 else 1))
        }
        mouse(PointerEventType.Press, 330f)
        mouse(PointerEventType.Move, 270f)
        assertTrue(turn.offset in -0.24f..<0f)
        mouse(PointerEventType.Release, 270f)
        await { turn.offset == 0f }
        assertEquals(initial, reader.currentCfi)
        assertEquals(saved, positions)
        mouse(PointerEventType.Press, 330f)
        mouse(PointerEventType.Move, 100f)
        mouse(PointerEventType.Release, 100f)
        await { reader.currentCfi != initial && turn.offset == 0f }
        assertEquals(page + 1, reader.currentPageIndex)
        assertEquals(saved + assertNotNull(reader.currentCfi), positions)
    }

    @Test
    fun `覆盖翻页长拖被取消时回弹且不提交进度`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            await { reader.adjacent(1)?.let { reader.pageAt(it) != null } == true }
            val initial = reader.currentCfi
            val saved = positions.toList()
            turn.startDrag()
            turn.dragBy(-0.4f)
            assertNotNull(turn.target)
            turn.endDrag(commit = false)
            await { clock.frameCount > 2 }
            assertTrue(turn.offset < 0f)
            clock.resume()
            await { turn.offset == 0f }
            assertNull(turn.target)
            assertEquals(initial, reader.currentCfi)
            assertEquals(saved, positions)
        }
    }

    @Test
    fun `跨章目标分页失败时不移动纸面也不提交`() = withPendingPageTurn(failPage = true) { reader, turn, positions, gate, clock ->
        val initial = assertNotNull(reader.currentCfi)
        val initialPositions = positions.toList()
        val target = assertNotNull(reader.adjacent(1))
        assertNull(reader.pageAt(target))
        assertTrue(turn.navigate(1))
        assertTrue(turn.waiting)
        assertEquals(0f, turn.offset)

        gate.countDown()
        await { reader.failed(target) && turn.error }

        assertTrue(turn.error)
        assertFalse(turn.waiting)
        assertEquals(initial, reader.currentCfi)
        assertEquals(initialPositions, positions)
        assertEquals(0f, turn.offset)
        assertEquals(0, clock.frameCount)
    }

    @Test
    fun `等待期间菜单导航使旧翻页失效`() = withPendingPageTurn { reader, turn, positions, gate, clock ->
        try {
            val initial = assertNotNull(reader.currentCfi)
            assertTrue(turn.navigate(1))
            assertTrue(turn.waiting)
            assertEquals(0f, turn.offset)

            reader.jumpToChapter(0)
            val menuPosition = reader.currentCfi
            assertEquals(initial, menuPosition)
            val afterMenuNavigation = positions.toList()
            gate.countDown()
            await { reader.pageAt(PageTarget(0, 1)) != null }
            repeat(40) { yield() }
            assertEquals(0, reader.currentChapterIndex)
            assertEquals(menuPosition, reader.currentCfi)
            assertEquals(afterMenuNavigation, positions)
            assertEquals(0, clock.frameCount)
        } finally {
            gate.countDown()
        }
    }

    @Test
    fun `同章导航已经成功后旧翻页动画仍不可提交且后续翻页可用`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            val initial = assertNotNull(reader.currentCfi)
            assertTrue(turn.navigate(1))
            await { turn.offset != 0f }
            val target = "epubcfi(/6/2[chapter0]!/4/2/1:100)"
            reader.navigate(ReaderNavigationTarget.Cfi(target))
            assertEquals(ReaderNavigationState.Idle, reader.navigationState)
            assertEquals(target, reader.readingCfi)
            assertEquals(0f, turn.offset)
            assertNull(turn.target)
            clock.resume()
            repeat(40) { yield() }
            assertEquals(listOf(initial, target), positions)
            assertEquals(target, reader.readingCfi)
            assertTrue(turn.navigate(-1))
            await { reader.readingCfi != target && turn.offset == 0f }
            assertEquals(3, positions.size)
        }
    }

    @Test
    fun `导航等待消费翻页与拖动并在远章成功后丢弃旧翻页结果`() {
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>", "<p>中章</p>", "<p>目标</p><img src=\"block.png\"/>"), positions,
            decode = {
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS)) { "测试未释放导航图片解码" }
                null
            }) { reader, turn, clock ->
            try {
                val initial = reader.currentCfi
                turn.navigate(1)
                await { turn.offset != 0f }
                reader.jumpToChapter(2)
                withTimeout(5_000) { started.await() }
                assertTrue(reader.navigationState is ReaderNavigationState.Loading)
                assertFalse(turn.navigate(1))
                turn.startDrag()
                turn.dragBy(-0.8f)
                turn.endDrag(true)
                assertEquals(0f, turn.offset)
                assertEquals(initial, reader.currentCfi)
                clock.resume()
                release.countDown()
                await { reader.navigationState == ReaderNavigationState.Idle }
                repeat(40) { yield() }
                assertEquals(2, reader.currentChapterIndex)
                assertEquals(listOf(initial, reader.currentCfi), positions)
                assertEquals(0f, turn.offset)
            } finally {
                release.countDown()
            }
        }
    }

    @Test
    fun `相同视口改变阅读样式立即废弃旧翻页动画`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            val initial = assertNotNull(reader.currentCfi)
            assertTrue(turn.navigate(1))
            await { turn.offset != 0f }
            val measurer = TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr)
            reader.setViewport(IntSize(80, 50), measurer, CssReaderStyle(fontSize = 24f))
            assertEquals(0f, turn.offset)
            assertNull(turn.target)
            clock.resume()
            await { reader.currentPage != null }
            repeat(40) { yield() }
            assertEquals(initial, reader.currentCfi)
            assertEquals(listOf(initial), positions)
        }
    }

    @Test
    fun `视口变化立即隐藏旧翻页位移和目标且旧动画不会提交`() {
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>${"甲乙丙丁".repeat(100)}</p>"), positions) { reader, turn, clock ->
            val initial = assertNotNull(reader.currentCfi)
            assertTrue(turn.navigate(1))
            await { turn.offset != 0f }
            assertNotNull(turn.target)
            reader.setViewport(IntSize(100, 70), TextMeasurer(reader.fontResolver, Density(1f), LayoutDirection.Ltr))
            assertEquals(0f, turn.offset)
            assertNull(turn.target)
            clock.resume()
            await { reader.currentPage != null }
            repeat(40) { yield() }
            assertEquals(initial, reader.currentCfi)
            assertEquals(listOf(initial), positions)
            assertTrue(turn.navigate(1))
            await { positions.size == 2 && turn.offset == 0f }
        }
    }

    private suspend fun await(condition: () -> Boolean) {
        withTimeout(5_000) { while (!condition()) { Snapshot.sendApplyNotifications(); delay(1) } }
    }

    @OptIn(InternalComposeUiApi::class)
    private fun withTurnPaper(
        bodies: List<String>, budget: ChapterCacheBudget = ChapterCacheBudget(),
        readerCss: String = "p { margin:0; font-size:16px; line-height:20px; }",
        observeLayers: ((PaperLayers) -> Unit)? = null,
        decode: (ByteArray) -> ImageBitmap? = { null },
        test: suspend (ReaderSession, PageTurn, Surface, () -> Unit) -> Unit,
    ) = withTurn(bodies, mutableListOf(), readerCss = readerCss, budget = budget, decode = decode) { reader, turn, clock ->
        val scene = CanvasLayersComposeScene(size = IntSize(360, 480), density = Density(1f), coroutineContext = coroutineContext)
        try {
            Surface.makeRasterN32Premul(360, 480).use { surface ->
                scene.setContent {
                    ReaderPaper(reader, turn, Modifier.fillMaxSize(), ReaderPreferences(showDeviceStatus = false),
                        ReaderPaperInteraction({}, enabled = true), observeLayers = observeLayers)
                }
                fun draw() {
                    Snapshot.sendApplyNotifications()
                    scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                }
                await {
                    draw()
                    reader.currentPage?.viewportWidth == 340 &&
                        (reader.pageAt(PageTarget(1, null)) != null || budget.maxBytes == 0L && 1 in reader.cacheUsage.skippedChapters)
                }
                clock.resume()
                test(reader, turn, surface, ::draw)
            }
        } finally { scene.close() }
        assertEquals(0, reader.imageOwnershipUsage?.owners?.get(ReaderImageOwnerKind.Presenting) ?: 0)
        assertEquals(0L, reader.memoryUsage.presentedLayerBytes)
    }

    private fun withTurn(
        bodies: List<String>,
        positions: MutableList<String>,
        decode: (ByteArray) -> ImageBitmap? = { null },
        readerCss: String = "p { margin:0; font-size:16px; line-height:20px; }",
        fontLoader: ((BookFontRequest) -> LoadedBookFont?)? = null,
        budget: ChapterCacheBudget? = null,
        progression: String? = null,
        test: suspend (ReaderSession, PageTurn, HoldingFrameClock) -> Unit,
    ) {
        val entries = progressBookEntries(bodies, readerCss).toMutableMap()
        if (progression != null) {
            entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString()
                .replace("<spine>", "<spine page-progression-direction='$progression'>").encodeToByteArray()
        }
        entries["OPS/block.png"] = byteArrayOf(1)
        if (fontLoader != null) {
            entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString()
                .replace("</manifest>", "<item id='one' href='one.otf' media-type='font/otf'/><item id='two' href='two.otf' media-type='font/otf'/></manifest>")
                .encodeToByteArray()
            val sfnt = ByteArray(28).also { it[1] = 1; it[5] = 1; it[23] = 28 }
            entries["OPS/one.otf"] = sfnt
            entries["OPS/two.otf"] = sfnt
        }
        withEpubBook(entries) { book ->
            val clock = HoldingFrameClock()
            runBlocking(clock) {
                val job = Job(coroutineContext[Job])
                val scope = CoroutineScope(coroutineContext + job)
                val fonts = BookFonts { request -> fontLoader?.invoke(request) }
                val resolver = createFontFamilyResolver()
                val directory = budget?.let { displayBoxCacheDirectory() }
                val images = directory?.let { ReaderImageResources(it, decode) }
                val reader = ReaderSession(book, decode, fonts, lazyOf(resolver), scope, onPositionChanged = { positions += it },
                    cacheBudget = budget ?: ChapterCacheBudget(), imageResources = images)
                try {
                    reader.setViewport(IntSize(80, 50), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                    await { reader.currentPage != null }
                    test(reader, PageTurn(reader, scope), clock)
                } finally {
                    job.cancelAndJoin()
                    fonts.close()
                    images?.close()
                    images?.awaitClosed()
                    directory?.let(::removeDisplayBoxCache)
                }
            }
        }
    }

    private fun withColdTurn(
        test: suspend (ReaderSession, PageTurn, MutableList<String>, CountDownLatch, HoldingFrameClock) -> Unit,
    ) {
        val started = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val positions = mutableListOf<String>()
        withTurn(listOf("<p>甲</p>", "<p>乙</p><img src='block.png'/>"), positions, decode = {
            started.complete(Unit)
            check(gate.await(5, TimeUnit.SECONDS))
            null
        }) { reader, turn, clock ->
            try {
                withTimeout(5_000) { started.await() }
                test(reader, turn, positions, gate, clock)
            } finally { gate.countDown() }
        }
    }

    private fun withPendingPageTurn(
        failPage: Boolean = false,
        test: suspend (ReaderSession, PageTurn, MutableList<String>, CountDownLatch, HoldingFrameClock) -> Unit,
    ) {
        val started = CompletableDeferred<Unit>()
        val gate = CountDownLatch(1)
        val positions = mutableListOf<String>()
        val bodies = if (failPage) listOf(
            "<p>首页</p>",
            "<p id='gate' style='font-family:two;font-style:italic'>${"后文 abcd ".repeat(20)}</p>",
        ) else listOf("<p style='break-after:page'>首页</p><p id='gate'>${"后文 abcd ".repeat(20)}</p>")
        withTurn(
            bodies,
            positions,
            readerCss = """
                @font-face { font-family:one; src:url(one.otf) }
                @font-face { font-family:two; src:url(two.otf); font-style:italic }
                html,body,p { margin:0; padding:0 }
                p { font-family:one; font-size:16px; line-height:20px }
                #gate { font-family:two; font-style:italic }
            """.trimIndent(),
            fontLoader = { request ->
                if (request.style == FontStyle.Italic) {
                    started.complete(Unit)
                    check(gate.await(5, TimeUnit.SECONDS)) { "测试未释放后文字体闸门" }
                    if (failPage) error("测试：后文分页失败")
                }
                LoadedBookFont(Font("serif", request.weight, request.style)) {}
            },
        ) { reader, turn, clock ->
            try {
                await { reader.currentPage != null }
                withTimeout(5_000) { started.await() }
                assertEquals(1, reader.currentChapterPageNumber)
                if (failPage) await { reader.adjacent(1) != null }
                test(reader, turn, positions, gate, clock)
            } finally {
                gate.countDown()
            }
        }
    }
}

/** 第二帧后保持非零位移，测试明确放行；章节 IO、取消和提交仍走正式入口。 */
private class HoldingFrameClock : MonotonicFrameClock {
    private var time = 0L
    private var frame = 0
    private val resumed = CompletableDeferred<Unit>()
    val frameCount: Int get() = frame
    fun resume() { resumed.complete(Unit) }
    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        if (frame++ >= 2) resumed.await()
        delay(1)
        time += 16_666_667L
        return onFrame(time)
    }
}
