import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntSize
import dev.composeepub.engine.EpubContentsSource
import dev.composeepub.engine.EpubLinkResult
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubScrollSlice
import dev.composeepub.engine.EpubScrolling
import dev.composeepub.engine.EpubSearchUpdate
import dev.composeepub.engine.EpubTextStyle
import dev.composeepub.engine.desktopEpubEngine
import dev.composeepub.engine.read
import dev.composeepub.engine.readEpubMetadata
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ReadingFeaturesTest {
    @Test
    fun 书架目录保留分组并能直接跳到目标() = withFixture(
        navigation = """<li><span>行程</span><ol><li><a href="a.xhtml">灯塔</a></li>
            <li><a href="b.xhtml#end">港湾</a></li></ol></li>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val contents = readEpubMetadata(file).contents
                assertEquals(EpubContentsSource.Nav, contents.source)
                assertEquals(listOf("a.xhtml", "b.xhtml"), contents.chapters.map { it.path })
                val group = contents.entries.single()
                assertEquals("行程", group.title)
                assertNull(group.chapterIndex)
                val target = group.children.last()
                assertEquals("end", target.fragment)
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    book.layout(300, 420)
                    val start = book.currentCfi
                    assertNull(book.goToContents(group))
                    assertEquals(start, book.currentCfi)
                    assertTrue("港湾" in assertNotNull(book.goToContents(target)).sourceText)
                    assertEquals(1, book.chapterIndex)
                    assertEquals(listOf(0, 1), book.activeContentsPath)
                }
            }
        }
    }

    @Test
    fun 搜索逐章累计并重验命中和会话() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                val request = EpubReadingRequest(file)
                val match = engine.read(request) { book ->
                    book.layout(300, 420)
                    assertEquals(EpubContentsSource.Spine, book.contents.source)
                    val updates = mutableListOf<EpubSearchUpdate>()
                    val found = book.search.scan(" 港湾 ") { updates += it }.single()
                    assertEquals(listOf(1, 2), updates.map { it.scanned })
                    assertTrue(updates.first().results.isEmpty())
                    assertEquals("港湾", found.context.substring(found.contextMatchStart, found.contextMatchStart + 2))
                    assertTrue("港湾" in assertNotNull(book.search.goTo(found)).sourceText)
                    assertEquals(1, book.chapterIndex)
                    assertTrue(book.search.highlightRects.isNotEmpty())
                    book.search.clearHighlight()
                    assertTrue(book.search.highlightRects.isEmpty())
                    found
                }
                engine.read(request) { book ->
                    book.layout(300, 420)
                    assertNull(book.search.goTo(match))
                    assertEquals(0, book.chapterIndex)
                    assertTrue(book.search.scan("  ").isEmpty())
                }
            }
        }
    }

    @Test
    fun 隐藏搜索结果保留原页且不生成高亮() = withFixture(
        secondBody = "<p>港口<span style='display:none'>隐藏航线</span></p>",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    book.layout(300, 420)
                    val original = assertNotNull(book.currentCfi)
                    val match = book.search.scan("隐藏航线").single()
                    assertNull(book.search.goTo(match))
                    assertEquals(original, book.currentCfi)
                    assertTrue(book.search.highlightRects.isEmpty())
                }
            }
        }
    }

    @Test
    fun 样式重排保留原文位置() = withFixture<Unit> { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    book.layout(300, 420)
                    assertTrue(book.turnPage(true))
                    val original = assertNotNull(book.currentPage)
                    val cfi = assertNotNull(book.currentCfi)
                    val style = EpubTextStyle(28f, 2f, 12f, listOf("sans-serif"), false)
                    val resized = book.layoutWithStyle(300, 420, style)
                    assertNotEquals(original.sourceText, resized.sourceText)
                    assertEquals(cfi, book.currentCfi)
                    assertFailsWith<IllegalArgumentException> { EpubTextStyle(lineHeightMultiplier = 0f) }
                    assertFailsWith<IllegalArgumentException> { EpubTextStyle(paragraphSpacing = Float.NaN) }
                }
            }
        }
    }

    @Test
    fun 滚动回位提交与过期切片() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                var saved: String? = null
                desktopEpubEngine(cache).read(EpubReadingRequest(file), { saved = it }) { book ->
                    book.layout(300, 320)
                    val scroll = book.scrolling
                    scroll.enabled = true
                    val restore = assertNotNull(scroll.pendingRestore)
                    assertEquals(0, restore.chapterIndex)
                    val slices = scroll.updates.first { pages ->
                        pages.count { it.chapterIndex == restore.chapterIndex } >= 2
                    }.filter { it.chapterIndex == restore.chapterIndex }
                    val first = slices.single { it.pageIndex == restore.pageIndex }
                    assertTrue(restore.acknowledge(first, restore.offset))
                    assertFalse(restore.acknowledge(first, restore.offset))
                    val start = saved
                    slices[1].stagePosition(2f)
                    assertEquals(start, saved)
                    scroll.flush()
                    assertNotEquals(start, saved)
                    assertEquals(saved, book.currentCfi)
                    book.goToChapter(1)
                    val end = book.currentCfi
                    first.stagePosition(0f)
                    scroll.flush()
                    assertEquals(end, book.currentCfi)
                    assertNull(first.cfiAt(Offset.Zero))
                    assertEquals(EpubLinkResult.Unavailable, first.openLinkAt(Offset.Zero))
                    scroll.enabled = false
                    assertTrue(scroll.slices.isEmpty())
                    assertEquals(end, book.currentCfi)
                }
            }
        }
    }

    @Test
    fun 退出会话保存最后一次用户滚动并按原文恢复() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                var saved: String? = null
                val last = engine.read(EpubReadingRequest(file), { saved = it }) { book ->
                    book.layout(300, 320)
                    val scroll = book.scrolling
                    scroll.enabled = true
                    scroll.prepareChapter(1)
                    val pages = scroll.updates.first { list -> list.any { it.chapterIndex == 1 } }
                    val next = pages.first { it.chapterIndex == 1 }
                    val start = saved
                    next.stagePosition(0f)
                    assertEquals(1, book.chapterIndex)
                    assertEquals(start, saved)
                    assertNotNull(book.currentCfi)
                }
                assertEquals(last, saved)
                engine.read(EpubReadingRequest(file, saved)) { book ->
                    book.layout(420, 300)
                    assertEquals(1, book.chapterIndex)
                    assertEquals(last, book.currentCfi)
                }
            }
        }
    }

    @Test
    fun 重取排版结果时复用已访问的切片且导航后旧窗口不能参与命中() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val scroll = book.scrolling
                    scroll.enabled = true
                    book.layout(300, 320)
                    scroll.prepareChapter(1)
                    val window = scroll.updates.first { list -> list.lastOrNull()?.chapterIndex == 1 }
                    val page = assertNotNull(book.currentPage)
                    assertSame(page.data, assertNotNull(book.currentPage).data)
                    val first = window.first()
                    val point = first.data.boundsForRange(0, 1).first().center
                    val cfi = assertNotNull(first.cfiAt(point))
                    assertSame(first.data, scroll.slices.first().data)
                    assertSame(window, scroll.slices)
                    val originalSize = window.size
                    book.goToCfi(cfi)
                    assertNull(first.cfiAt(point))
                    checkUnvisitedSlice(window[1], scroll)
                    val fresh = scroll.slices.first()
                    assertEquals(cfi, fresh.cfiAt(point))
                    scroll.enabled = false
                    assertTrue(scroll.slices.isEmpty())
                    scroll.enabled = true
                    assertNull(fresh.cfiAt(point))
                    assertEquals(cfi, scroll.slices.first().cfiAt(point))
                    val old = scroll.slices
                    book.layout(220, 200)
                    assertEquals(originalSize, window.size)
                    assertEquals(300, old.last().data.width)
                    assertEquals(220, scroll.slices.first().data.width)
                    assertNull(old.first().cfiAt(point))
                }
            }
        }
    }

    @Test
    fun 搜索跳转核验沿用目标章节的配色和当前媒体条件() = withFixture(
        firstBody = "<p>首页</p>",
        secondBody = """<meta name="color-scheme" content="light dark"/><style>
            #night{color:light-dark(transparent,black)}
            @media (prefers-color-scheme:dark){#day{display:none}}
            </style><p>港口</p><p id="night">夜间航线</p><p id="day">白天航线</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                book.layout(320, 360)
                val night = book.search.scan("夜间航线").single()
                val day = book.search.scan("白天航线").single()
                assertNull(book.search.goTo(night))
                book.layoutForColorScheme(IntSize(320, 360), dark = true)
                val origin = assertNotNull(book.currentCfi)
                assertNull(book.search.goTo(day))
                assertEquals(origin, book.currentCfi)
                assertTrue(book.search.highlightRects.isEmpty())
                assertNotNull(book.search.goTo(night))
                assertEquals(1, book.chapterIndex)
                assertTrue(book.search.highlightRects.isNotEmpty())
            }
        }
    }

    /** 导航后才首次访问的旧切片也必须保留交付时的代次。 */
    private fun checkUnvisitedSlice(old: EpubScrollSlice, scroll: EpubScrolling) {
        val offset = old.data.firstOffset
        val point = old.data.boundsForRange(offset, offset + 1).first().center
        assertNull(old.cfiAt(point))
        assertNotNull(scroll.slices[1].cfiAt(point))
        val restore = assertNotNull(scroll.pendingRestore)
        old.stagePosition(0f)
        assertTrue(restore.acknowledge(scroll.slices.first(), 0f))
    }
}
