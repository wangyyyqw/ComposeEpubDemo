import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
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
                val part = view.data.galleryPages(0).single()
                val local = part.data.boundsForRange(start, start + 1).single()
                assertEquals(point, part.boundsInPage(local)?.center)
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

    @Test
    fun 宿主在绘制前读取选帧图片和文字并映射到缩放后的坐标() = withFixture(
        cover = pngBytes(),
        firstBody = """<p>引言</p><div class="duokan-image-gallery" style="margin-left:30px;width:200px;height:88px">
            <div class="duokan-image-gallery-cell"><p>旧帧</p></div>
            <div class="duokan-image-gallery-cell"><img src="cover.png" style="display:block;width:160px;height:120px"/>
            <p class="duokan-image-maintitle">山海</p></div></div>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                val view = page.withGalleryFrame(0, 1)
                assertFailsWith<IllegalArgumentException> { view.data.galleryPages(1) }
                val part = view.data.galleryPages(0).single()
                val image = part.data.images.single()
                assertTrue(view.data.images.isEmpty())
                assertTrue(part.scale > 0f && part.scale < 1f)
                assertNotNull(image.bitmap)
                assertEquals("cover.png", image.resourcePath)
                assertEquals("山海", part.data.lines.single().text)
                assertTrue(part.data.textSlices.isNotEmpty())
                val gallery = view.data.galleries.single()
                assertTrue(gallery.paintOrder > view.data.textSlices.first().paintOrder)
                assertEquals(gallery.rect.bottom - gallery.indicatorHeight, part.clip.bottom, 0.001f)
                val box = assertNotNull(part.boundsInPage(image.contentRect))
                val center = part.origin + image.contentRect.center * part.scale
                assertEquals(center.x, box.center.x, 0.001f)
                assertEquals(center.y, box.center.y, 0.001f)
                assertEquals(box, view.hitTest(center)?.rect)
                assertEquals(image.resourcePath, assertIs<EpubMedia.Image>(view.mediaAt(center)).resourcePath)
                assertEquals(Color.Black, pixels(view.data)[center.x.toInt(), center.y.toInt()])
                assertNull(part.boundsInPage(Rect(0f, 900f, 100f, 990f)))
                assertCustomFrame(part, box)
                assertEquals("旧帧", page.data.galleryPages(0).single().data.sourceText.trim())
            }
        }
    }

    @Test
    fun 当前帧分片按原文顺序映射范围并保留祖先裁剪() = withFixture(
        firstBody = """<div style="transform:translateX(70px);width:160px;overflow:hidden">
            <div class="duokan-image-gallery" style="width:200px"><div class="duokan-image-gallery-cell">
            <p>上文</p><p style="break-before:page">下文</p></div></div></div>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                val parts = page.data.galleryPages(0)
                assertEquals(listOf("上文", "下文"), parts.map { it.data.sourceText.trim() })
                for (part in parts) {
                    assertTrue(part.clip.width > 160f)
                    val clipped = assertNotNull(part.boundsInPage(Rect(0f, 0f, 200f, 10f)))
                    assertEquals(230f, clipped.right, 0.001f)
                    val at = part.data.lines.single().firstOffset
                    val local = part.data.boundsForRange(at, at + 1).single()
                    val mapped = assertNotNull(part.boundsInPage(local))
                    assertEquals(page.boundsForRange(at, at + 1).single(), mapped)
                    assertTrue(mapped.left >= 70f)
                    val start = assertNotNull(page.cfiAt(mapped.center))
                    val end = assertNotNull(page.cfiAt(page.boundsForRange(at + 1, at + 2).single().center))
                    val range = assertNotNull(book.sourceRange(start, end))
                    assertEquals(listOf(local), part.data.boundsForRange(range))
                    assertEquals(mapped, page.hitTest(mapped.center)?.rect)
                }
            }
        }
    }

    private fun assertCustomFrame(part: EpubGalleryPage, expected: Rect) {
        val canvas = ImageBitmap(320, 360)
        val clip = part.clip
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(canvas), Size(320f, 360f)) {
            clipRect(clip.left, clip.top, clip.right, clip.bottom) {
                withTransform({
                    translate(part.origin.x, part.origin.y)
                    scale(part.scale, part.scale, Offset.Zero)
                }) {
                    val image = part.data.images.single().contentRect
                    drawRect(Color.Red, image.topLeft, image.size)
                    drawRect(Color.Blue, Offset(image.left, image.bottom), Size(image.width, 500f))
                }
            }
        }
        val pixels = canvas.toPixelMap()
        val x = expected.center.x.toInt()
        assertEquals(Color.Red, pixels[x, expected.center.y.toInt()])
        assertEquals(Color.Blue, pixels[x, clip.bottom.toInt() - 2])
        assertEquals(Color.Transparent, pixels[x, clip.bottom.toInt() + 2])
    }

    @Test
    fun 跨章预览读取目标帧后取消仍保留原章() = withFixture(
        firstBody = "<p>封面</p>", secondBody = body,
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                var inspected = false
                assertFalse(book.turnPageWithPreview(true) { target ->
                    val preview = target.withGalleryFrame(0, 1)
                    val part = preview.galleryPages(0).single()
                    assertEquals(1, part.data.chapterIndex)
                    assertEquals("第二帧", part.data.sourceText.trim())
                    assertEquals("第一帧", target.galleryPages(0).single().data.sourceText.trim())
                    val start = part.data.lines.single().firstOffset
                    val rect = part.data.boundsForRange(start, start + 1).single()
                    assertEquals(preview.boundsForRange(start, start + 1).single(), part.boundsInPage(rect))
                    inspected = true
                    false
                })
                assertTrue(inspected)
                assertEquals(0, book.chapterIndex)
                assertTrue(page.data.galleries.isEmpty())
            }
        }
    }
}
