import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.desktopEpubEngine
import dev.composeepub.engine.read
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class SourceRangeTest {
    @Test
    fun 保存跨页范围后可重新开书分页面取框() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                val saved = engine.read(EpubReadingRequest(file)) { book ->
                    val start = assertNotNull(book.layout(280, 300).firstCfi)
                    assertTrue(book.turnPage(true))
                    val end = assertNotNull(book.currentPage?.endCfi)
                    val range = assertNotNull(book.sourceRange(start, end))
                    assertTrue(assertNotNull(book.currentPage).boundsForRange(range).isNotEmpty())
                    range.cfi
                }
                engine.read(EpubReadingRequest(file)) { book ->
                    val first = book.layout(280, 300)
                    val range = assertNotNull(book.resolveRange(saved))
                    assertTrue(first.boundsForRange(range).isNotEmpty())
                    assertTrue(book.turnPage(true))
                    assertTrue(first.boundsForRange(range).isEmpty())
                    assertTrue(assertNotNull(book.currentPage).boundsForRange(range).isNotEmpty())
                }
            }
        }
    }

    @Test
    fun 长段落中跨节点选区与逐字取框一致() = withFixture(
        firstBody = "<p>${"山海".repeat(24)}<b>e\u0301😀灯</b>塔${"归程".repeat(24)}</p>",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(216, 600)
                val start = page.sourceText.indexOf('e')
                assertTrue(start > 0)
                val from = page.boundsForRange(start - 2, start - 1).single()
                val until = page.boundsForRange(start + 5, start + 6).single()
                val first = assertNotNull(page.cfiAt(from.center))
                val last = assertNotNull(page.cfiAt(until.center))
                val saved = assertNotNull(book.sourceRange(first, last))
                val rects = page.boundsForRange(saved)
                assertEquals(5, rects.size)
                assertEquals(page.boundsForRange(start - 2, start + 5), rects)
                assertEquals(rects[2], page.boundsForRange(start + 1, start + 2).single())
                assertEquals(rects[3], page.boundsForRange(start + 3, start + 4).single())
                assertEquals(listOf(start - 2, start - 1, start, start + 2, start + 4),
                    rects.map { assertNotNull(page.hitTest(it.center)).offset })
            }
        }
    }

    @Test
    fun 原文区间跨节点重排与滚动复用() = withFixture(firstBody = "<p>山😀<b>海</b>灯塔</p>") { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val page = book.layout(320, 360)
                    val first = page.boundsForRange(0, 1).single().center
                    val last = page.boundsForRange(4, 5).single().center
                    val start = assertNotNull(page.cfiAt(first))
                    val hit = assertNotNull(page.hitTest(last))
                    val end = assertNotNull(hit.cfi)
                    assertEquals(4, hit.offset)
                    assertEquals(0, hit.nodeOffset)
                    assertTrue(hit.rect.contains(last))
                    assertNull(book.sourceRange(start, start))
                    assertNull(book.sourceRange(end, start))
                    assertNull(book.resolveRange(start))
                    val range = assertNotNull(book.sourceRange(start, end))
                    assertEquals(page.boundsForRange(0, 4), page.boundsForRange(range))
                    val next = book.layout(280, 360, fontSize = 26f)
                    assertNull(page.hitTest(first))
                    assertTrue(page.boundsForRange(range).isEmpty())
                    val restored = assertNotNull(book.resolveRange(range.cfi))
                    assertEquals(start, restored.startCfi)
                    assertEquals(end, restored.endCfi)
                    assertEquals(next.boundsForRange(0, 4), next.boundsForRange(restored))
                    book.scrolling.enabled = true
                    val slice = book.scrolling.slices.first()
                    val bounds = slice.boundsForRange(restored)
                    assertEquals(slice.boundsForRange(0, 4), bounds)
                    assertEquals(bounds, slice.data.boundsForRange(restored))
                    assertEquals(bounds, slice.data.boundsForRange(0, 4))
                    assertEquals(start, slice.hitTest(bounds.first().center)?.cfi)
                    val other = book.goToChapter(1)
                    assertNull(book.sourceRange(start, assertNotNull(other.firstCfi)))
                    assertNull(book.resolveRange(range.cfi))
                    assertTrue(slice.boundsForRange(restored).isEmpty())
                    assertTrue(other.boundsForRange(restored).isEmpty())
                }
            }
        }
    }
}
