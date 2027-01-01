import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.engine.*
import kotlin.test.*
import kotlinx.coroutines.runBlocking

class ObjectPositionTest {
    private val cases = listOf(
        "10px 6px" to Offset(10f, 6f),
        "right 10px bottom 6px" to Offset(-10f, -6f),
        "calc(100% - 10px) calc(50% + 6px)" to Offset(-10f, 6f),
        "right 10px center" to Offset(3f, 2f),
        "left top 6px" to Offset(3f, 2f),
        "right 10px" to Offset(0f, 10f),
        "25% 75%" to Offset.Zero,
        "-15px -8px" to Offset(-15f, -8f),
        "100px 0" to Offset(100f, 0f),
        "unset" to Offset.Zero,
        "inherit" to Offset(15f, 10f),
        "center 9px" to Offset(0f, 9f),
    )

    @Test
    fun 默认拉伸时目标矩形保留偏移并按内容框裁剪() = withFixture(
        cover = pngBytes(),
        firstBody = """<div style="object-position:15px 10px">""" + cases.joinToString("") { (value, _) ->
            """<img src="cover.png" style="display:block;width:100px;height:50px;object-position:3px 2px;object-position:$value"/>"""
        } + "</div>",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(160, 720)
                assertEquals(cases.size, page.data.images.size)
                val bitmap = ImageBitmap(160, 720)
                val paint = page.data.preparePaint(EpubPalette(Color.White, Color.Black))
                CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(160f, 720f)) {
                    paint.draw(this)
                }
                val pixels = bitmap.toPixelMap()
                for ((index, image) in page.data.images.withIndex()) {
                    val (value, offset) = cases[index]
                    val box = image.contentRect
                    val target = box.translate(offset)
                    assertEquals(target, image.bitmapDestination(), value)
                    for (y in listOf(1, 25, 49)) for (x in listOf(1, 50, 99, 105)) {
                        val point = box.topLeft + Offset(x + .5f, y + .5f)
                        val color = if (box.contains(point) && target.contains(point)) Color.Black else Color.White
                        assertEquals(color, pixels[point.x.toInt(), point.y.toInt()], "$value ($x, $y)")
                    }
                }
            }
        }
    }

    @Test
    fun 多看封面与行内图只移动位图且保留原点击区域() = withFixture(
        cover = pngBytes(),
        firstBody = """<style>audio,video,img{width:32px;height:20px;object-fit:fill;object-position:0.5em 25%;font-size:16px}</style>
            <p><audio class="duokan-audio" placeholder="cover.png"></audio>
            <video class="duokan-video" poster="cover.png"></video><img src="cover.png"/></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                assertEquals(3, page.data.images.size)
                for (image in page.data.images) {
                    val box = image.contentRect
                    assertEquals(box.translate(8f, 0f), image.bitmapDestination())
                    assertEquals(image.cfi, page.cfiAt(box.topLeft + Offset(3f, 8f)))
                }
                val hits = page.data.images.take(2).map { page.mediaAt(it.contentRect.topLeft + Offset(3f, 8f)) }
                assertFalse(assertIs<EpubMedia.Playback>(hits.first()).video)
                assertTrue(assertIs<EpubMedia.Playback>(hits.last()).video)
            }
        }
    }

    @Test
    fun 作者定位的单图按普通正文排版且全幅裁切遵循作者设置() = withFixture(
        cover = pngBytes(),
        firstBody = """<img src="cover.png" style="display:block;object-position:12px 0"/>""",
        secondBody = """<img src="cover.png" style="display:block;width:200px;height:300px;object-fit:cover;object-position:right bottom"/>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val image = book.layout(200, 300).data.images.single()
                assertFalse(image.fullPage)
                assertEquals(image.contentRect.translate(12f, 0f), image.bitmapDestination())
                assertTrue(book.turnPage(true))
                val cover = assertNotNull(book.currentPage).data.images.single()
                assertFalse(cover.fullPage)
                assertEquals(Rect(0f, 0f, 200f, 300f), cover.contentRect)
                assertEquals(Rect(-400f, 0f, 200f, 300f), cover.bitmapDestination())
            }
        }
    }

    @Test
    fun 固定尺寸单图按作者要求拉伸而无样式单图保留固有尺寸() = withFixture(
        cover = pngBytes(),
        firstBody = """<img src="cover.png" style="display:block;width:200px;height:300px;object-fit:fill"/>""",
        secondBody = """<img src="cover.png"/>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val image = book.layout(200, 300).data.images.single()
                assertFalse(image.fullPage)
                assertEquals(Rect(0f, 0f, 200f, 300f), image.bitmapDestination())
                assertTrue(book.turnPage(true))
                val original = assertNotNull(book.currentPage).data.images.single()
                assertFalse(original.fullPage)
                assertEquals(Size(80f, 40f), original.contentRect.size)
            }
        }
    }

    @Test
    fun 宽高均为百分之百的独立单图按整页等比居中() = withFixture(
        cover = pngBytes(),
        firstBody = """<img src="cover.png" style="display:block;width:100%;height:100%;object-fit:fill"/>""",
        secondBody = """<img src="cover.png" style="display:block;width:100%;height:100%;object-fit:cover;object-position:right bottom"/>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val first = book.layout(200, 300).data.images.single()
                assertTrue(book.turnPage(true))
                val second = assertNotNull(book.currentPage).data.images.single()
                for (image in listOf(first, second)) {
                    assertTrue(image.fullPage)
                    assertEquals(Rect(0f, 100f, 200f, 200f), image.bitmapDestination())
                }
            }
        }
    }

    @Test
    fun 定位容器和纯图行内盒保留图像定位() = withFixture(
        cover = pngBytes(),
        firstBody = """<style>img{width:32px;height:20px;object-position:6px 0}</style>
            <div style="position:relative;left:12px"><img src="cover.png" style="display:block"/></div>
            <p><span style="display:inline-block"><img src="cover.png"/></span></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val images = book.layout(320, 360).data.images
                assertEquals(2, images.size)
                assertEquals(images.map { it.contentRect.translate(6f, 0f) }, images.map { it.bitmapDestination() })
            }
        }
    }

    @Test
    fun 采样按实际位图宽度请求且保留原尺寸和偏移() {
        val targets = mapOf("contain" to 20, "scale-down" to 20, "cover" to 60, "none" to 80, "fill" to 60)
        for ((fit, width) in targets) withFixture(
            cover = pngBytes(),
            firstBody = """<img src="cover.png" style="display:block;width:60px;height:10px;object-fit:$fit;object-position:4px 0"/>
                <img src="tall.png" style="display:block;width:30px;height:30px;object-fit:cover"/>""",
            resources = mapOf("tall.png" to pngBytes()),
        ) { file, cache ->
            runBlocking {
                val decoder = EpubImageDecoder(decode = { error("应走采样计划") }, plan = { _, requested ->
                    EpubImageDecodePlan.forTarget(IntSize(80, 40), requested) { _, size ->
                        ImageBitmap(size.width, size.height)
                    }
                })
                val engine = desktopEpubEngine(cache).withImages(EpubImageOptions(decoder))
                engine.read(EpubReadingRequest(file)) { book ->
                    val page = book.layout(320, 360)
                    val (image, crop) = page.data.images
                    val target = assertNotNull(image.bitmapDestination())
                    assertEquals(image.contentRect.left + 4f, target.left, fit)
                    assertEquals(width.toFloat(), target.width, fit)
                    assertEquals(width, image.bitmap?.width, fit)
                    assertEquals(60, crop.bitmap?.width)
                    assertEquals(60f, crop.bitmapDestination()?.width)
                }
            }
        }
    }
}
