import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.engine.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class HostRenderingTest {
    private fun frame(draw: DrawScope.() -> Unit) = ImageBitmap(352, 320).also { bitmap ->
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, Canvas(bitmap), Size(352f, 320f), draw)
    }.toPixelMap()

    @Test
    fun 宿主在双倍密度画布分帧合成相邻页并控制高亮和回弹() = withFixture(firstBody = "<p>山海</p>") { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val saved = mutableListOf<String>()
                desktopEpubEngine(cache).read(EpubReadingRequest(file), { saved.add(it) }) { book ->
                    val page = book.layoutPaper(160, 140, Rect(-8f, -10f, 168f, 150f), devicePixelRatio = 2f)
                    val paint = page.data.preparePaint(EpubPalette(Color.White, Color.Black))
                    val inset = Offset(16f, 20f)
                    val marks = page.boundsForRange(0, 1)
                    val point = marks.first().center * 2f + inset
                    for (color in listOf(Color.Red, Color.Blue)) {
                        val pixels = frame { paint.draw(this, inset, marks, color) }
                        assertEquals(color, pixels[point.x.toInt(), point.y.toInt()])
                        assertEquals(Color.White, pixels[0, 0])
                    }
                    val before = saved.toList()
                    assertFalse(book.turnPageWithPreview(false) { error("书首没有前页") })
                    assertFalse(book.turnPageWithPreview(true) { target ->
                        assertTrue("港湾" in target.sourceText)
                        val next = target.preparePaint(EpubPalette(Color.Black, Color.White))
                        val pixels = frame {
                            paint.draw(this, inset)
                            clipRect(left = 176f) { translate(176f) { next.draw(this, inset) } }
                        }
                        assertEquals(Color.White, pixels[0, 0])
                        assertEquals(Color.Black, pixels[200, 0])
                        false
                    })
                    assertEquals(before, saved)
                    assertEquals(0, book.chapterIndex)
                    assertTrue(book.turnPageWithPreview(true) { assertEquals(before, saved); true })
                    assertEquals(before.size + 1, saved.size)
                    assertEquals(1, book.chapterIndex)
                    assertFalse(book.turnPageWithPreview(true) { error("书尾没有后页") })
                }
            }
        }
    }

    @Test
    fun 同章预览取消重排和异常均不提交旧页() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    book.layout(180, 180)
                    val cfi = assertNotNull(book.currentCfi)
                    val started = CompletableDeferred<Unit>()
                    val job = launch {
                        book.turnPageWithPreview(true) {
                            started.complete(Unit)
                            awaitCancellation()
                        }
                    }
                    started.await()
                    job.cancelAndJoin()
                    assertFailsWith<IllegalStateException> { book.turnPageWithPreview(true) { error("宿主中断") } }
                    assertEquals(cfi, book.currentCfi)
                    assertFailsWith<CancellationException> {
                        book.turnPageWithPreview(true) {
                            book.layout(200, 190)
                            true
                        }
                    }
                    assertEquals(cfi, book.currentCfi)
                    assertTrue(book.turnPageWithPreview(true) { it.chapterIndex == 0 })
                    assertEquals(1, book.pageIndex)
                }
            }
        }
    }

    @Test
    fun 使用独立产物检查书籍配置缓存并验证原书位置() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                assertEquals(0, inspectEpub(file).checkedChapters)
                assertEquals(2, inspectEpub(file, checkChapters = true).checkedChapters)
                val engine = desktopEpubEngine(cache).withPaginationCache(EpubPaginationCacheOptions(cache / "pages"))
                val location = engine.readWithLocation(EpubResumeRequest(file, contentRevision = "v1")) { book ->
                    book.layout(320, 360)
                    assertTrue(book.turnPage(true))
                    assertNotNull(book.currentLocation)
                }
                val input = EpubRevisionRecord(EpubRevisionKind.Bookmark, location)
                val result = relocateEpubPositions(file, file, listOf(input)).single()
                assertEquals(EpubRevisionStatus.Verified, result.status)
                engine.readWithLocation(EpubResumeRequest(file, result.location, "v1")) { book ->
                    book.layout(320, 360)
                    assertEquals(location.cfi, book.currentCfi)
                }
            }
        }
    }
}
