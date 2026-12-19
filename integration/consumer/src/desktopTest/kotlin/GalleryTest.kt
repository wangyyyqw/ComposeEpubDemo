import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.engine.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class GalleryTest {
    private val body = """
        <div class="duokan-image-gallery">
          <div class="duokan-image-gallery-cell"><p style="background:red">第一帧</p></div>
          <div class="duokan-image-gallery-cell"><p style="background:blue"><a href="b.xhtml#end">第二帧</a></p></div>
        </div><p>后文</p>
    """

    private fun pixels(data: EpubPageData) = ImageBitmap(320, 360).also { bitmap ->
        val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(320f, 360f)) {
            paint.draw(this)
        }
    }.toPixelMap()

    @Test
    fun 切帧保持原页并同步绘制高亮与链接() = withFixture(firstBody = body) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                val gallery = page.data.galleries.single()
                assertEquals(listOf("第一帧", "第二帧"), gallery.frames.map { it.sourceText.trim() })
                assertFailsWith<IllegalArgumentException> { page.withGalleryFrame(0, 2) }
                val view = page.withGalleryFrame(0, 1)
                assertEquals(0, gallery.selectedFrameIndex)
                assertEquals(1, view.data.galleries.single().selectedFrameIndex)
                assertEquals(gallery.rect, view.data.galleries.single().rect)
                val start = page.sourceText.indexOf("第二帧")
                assertTrue(start >= 0, page.sourceText)
                assertTrue(page.boundsForRange(start, start + 1).isEmpty())
                val point = view.boundsForRange(start, start + 1).first().center
                val y = point.y.toInt()
                assertEquals(Color.Red, pixels(page.data)[160, y])
                val preview = page.data.withGalleryFrame(0, 1)
                assertEquals(Color.Blue, pixels(preview)[160, y])
                val end = view.boundsForRange(start + 1, start + 2).first().center
                val range = assertNotNull(book.sourceRange(assertNotNull(view.cfiAt(point)), assertNotNull(view.cfiAt(end))))
                assertEquals(view.boundsForRange(start, start + 1), preview.boundsForRange(range))
                assertTrue(page.data.boundsForRange(range).isEmpty())
                assertNotNull(view.hitTest(point))
                assertNotEquals(page.cfiAt(point), view.cfiAt(point))
                assertEquals(0, book.chapterIndex)
                assertEquals(EpubLinkResult.Navigated, view.openLinkAt(point))
                assertEquals(1, book.chapterIndex)
                assertNull(view.hitTest(point))
            }
        }
    }

    @Test
    fun 父级变换后图集当前帧只在绘制位置响应链接() = withFixture(
        firstBody = """<div style="width:180px;transform:translateX(100px)">$body</div>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val view = book.layout(320, 360).withGalleryFrame(0, 1)
                val start = view.sourceText.indexOf("第二帧")
                val rect = view.boundsForRange(start, start + 1).single()
                assertTrue(rect.left >= 100f)
                assertEquals(Color.Blue, pixels(view.data)[220, rect.center.y.toInt()])
                assertEquals(rect, view.hitTest(rect.center)?.rect)
                assertEquals(EpubLinkResult.Unhandled, view.openLinkAt(rect.center - Offset(100f, 0f)))
                assertEquals(EpubLinkResult.Navigated, view.openLinkAt(rect.center))
                assertEquals(1, book.chapterIndex)
            }
        }
    }

    @Test
    fun 滚动切片切帧后仍受原导航版本约束() = withFixture(firstBody = body) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                book.layout(320, 360)
                book.scrolling.enabled = true
                val slice = book.scrolling.slices.first { it.chapterIndex == 0 }
                val view = slice.withGalleryFrame(0, 1)
                val start = view.sourceText.indexOf("第二帧")
                val point = view.boundsForRange(start, start + 1).first().center
                assertNotEquals(slice.cfiAt(point), view.cfiAt(point))
                assertEquals(EpubLinkResult.Navigated, view.openLinkAt(point))
                assertNull(slice.withGalleryFrame(0, 1).hitTest(point))
            }
        }
    }

    @Test
    fun 图集切帧后禁用点击保留范围和绘制且子链接可恢复() = withFixture(
        firstBody = """<style>.duokan-image-gallery{pointer-events:none}a{pointer-events:auto}</style>$body""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                val index = page.sourceText.indexOf("第一帧")
                val point = page.boundsForRange(index, index + 1).single().center
                assertEquals(Color.Red, pixels(page.data)[160, point.y.toInt()])
                assertNull(page.hitTest(point))
                assertEquals(EpubLinkResult.Unhandled, page.openLinkAt(point))
                val second = page.withGalleryFrame(0, 1)
                val start = page.sourceText.indexOf("第二帧")
                val next = second.boundsForRange(start, start + 1).single().center
                assertNotNull(second.cfiAt(next))
                assertEquals(EpubLinkResult.Navigated, second.openLinkAt(next))
                assertEquals(1, book.chapterIndex)
            }
        }
    }
}
