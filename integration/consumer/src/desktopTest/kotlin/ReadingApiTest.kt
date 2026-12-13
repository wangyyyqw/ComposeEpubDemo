import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.engine.EpubLinkResult
import dev.composeepub.engine.EpubPageHint
import dev.composeepub.engine.EpubPageView
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.desktopEpubEngine
import dev.composeepub.engine.read
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ReadingApiTest {
    @Test
    fun 新旧会话通过原文位置双向恢复() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                val saved = engine.withBook(file, contentRevision = "v1") { old ->
                    old.layout(360, 480)
                    assertTrue(old.turnPage(true))
                    assertNotNull(old.currentPosition)
                }
                val hint: EpubPageHint = assertNotNull(saved.pageHint)
                assertEquals("v1", hint.contentRevision)
                assertEquals(1, hint.pageIndex)
                var notified: String? = null
                val end = engine.read(EpubReadingRequest(file, saved.cfi), { notified = it }) { session ->
                    assertEquals("山海行记", session.title)
                    assertEquals(2, session.chapterCount)
                    session.layout(360, 480)
                    assertEquals(saved.cfi, session.currentCfi)
                    assertFailsWith<IllegalArgumentException> { session.layout(300, 400, fontSize = Float.NaN) }
                    session.layout(300, 400, fontSize = 18f)
                    assertEquals(saved.cfi, session.currentCfi)
                    assertTrue("港湾" in session.goToChapter(1).sourceText)
                    assertEquals(1, session.chapterIndex)
                    assertEquals(session.currentCfi, notified)
                    assertNotNull(notified)
                }
                engine.withBook(file, EpubPosition(end)) { old ->
                    old.layout(360, 480)
                    assertEquals(end, old.readingCfi)
                }
                engine.read(EpubReadingRequest(file, end)) { session ->
                    session.layout(360, 480)
                    assertEquals(end, session.currentCfi)
                    session.goToCfi(saved.cfi)
                    assertEquals(saved.cfi, session.currentCfi)
                    assertTrue(session.turnPage(false))
                }
            }
        }
    }

    @Test
    fun 自绘命中脚注并拒绝旧页事件() = withFixture(
        firstBody = """<p><a role="doc-noteref" href="#n">图注</a></p>
            <aside role="doc-footnote" id="n">灯塔说明</aside>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { session ->
                    val page = session.layout(300, 420)
                    val point = firstGlyph(page)
                    assertEquals(EpubLinkResult.Footnote, page.openLinkAt(point))
                    assertTrue("灯塔说明" in assertNotNull(session.footnote.value).text)
                    session.dismissFootnote()
                    assertNull(session.footnote.value)
                    session.goToChapter(1)
                    assertNull(page.cfiAt(point))
                    assertEquals(EpubLinkResult.Unavailable, page.openLinkAt(point))
                }
            }
        }
    }

    private fun firstGlyph(page: EpubPageView): Offset {
        val bitmap = ImageBitmap(page.width, page.height)
        val size = Size(page.width.toFloat(), page.height.toFloat())
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), size) { page.draw(this) }
        val pixels = bitmap.toPixelMap()
        for (y in 0 until page.height) for (x in 0 until page.width) {
            if (pixels[x, y].alpha == 0f) continue
            val point = Offset(x + 0.5f, y + 0.5f)
            if (page.cfiAt(point) != null) return point
        }
        error("未找到可定位的正文像素")
    }
}
