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
