import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.engine.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.Base64
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okio.Path

private const val inlineBody = """<p>前<img src="cover.png" width="20" height="10"/>后</p>"""

internal fun pngBytes(): ByteArray = ByteArrayOutputStream().use { bytes ->
    ImageIO.write(BufferedImage(80, 40, BufferedImage.TYPE_INT_RGB), "png", bytes)
    bytes.toByteArray()
}

internal suspend fun EpubEngine.firstImageSize(file: Path): IntSize? =
    read(EpubReadingRequest(file)) { book ->
        val page = book.layout(320, 360, devicePixelRatio = 2f)
        page.data.images.singleOrNull()?.bitmap?.let { IntSize(it.width, it.height) }
    }

class ImageApiTest {
    @Test
    fun 正文采样按显示宽度与设备倍率计算且配置不污染旧引擎() = withFixture(
        cover = pngBytes(), firstBody = inlineBody,
    ) { file, cache ->
        runBlocking {
            val base = desktopEpubEngine(cache)
            val decoder = EpubImageDecoder(
                decode = { error("正文应走采样") },
                sample = { bytes, width ->
                    assertTrue(bytes.contentEquals(pngBytes()))
                    ImageBitmap(width, width / 2)
                },
            )
            val engine = base.withImages(EpubImageOptions(decoder)).withFonts(emptyList())
            assertEquals(IntSize(40, 20), engine.firstImageSize(file))
            assertEquals(IntSize(80, 40), base.firstImageSize(file))
            assertEquals(IntSize(80, 40), engine.withImages(EpubImageOptions()).firstImageSize(file))
        }
    }

    @Test
    fun 计划解码校验源尺寸实际输出与两类预算() = withFixture(
        cover = pngBytes(), firstBody = inlineBody,
    ) { file, cache ->
        runBlocking {
            val engine = desktopEpubEngine(cache)
            var decodes = 0
            val decoder = EpubImageDecoder(decode = { error("拒绝计划后不能改走原图") }, plan = { _, width ->
                EpubImageDecodePlan.forTarget(IntSize(80, 40), width) { _, size ->
                    decodes++
                    ImageBitmap(size.width, size.height)
                }
            })
            val options = EpubImageOptions(decoder)
            assertEquals(IntSize(40, 20), engine.withImages(options).firstImageSize(file))
            assertEquals(1, decodes)
            for (limit in listOf(EpubImageLimits(maxImageBytes = 4), EpubImageLimits(maxEncodedImageBytes = 0),
                EpubImageLimits(maxEstimatedPixelBytes = 1))) {
                assertNull(engine.withImages(options.copy(limits = limit)).firstImageSize(file))
            }
            assertEquals(1, decodes)
            val invalid = EpubImageDecoder(decode = { null }, plan = { _, width ->
                EpubImageDecodePlan.forTarget(IntSize(81, 40), width) { _, _ -> decodes++; ImageBitmap(40, 20) }
            })
            assertNull(engine.withImages(EpubImageOptions(invalid)).firstImageSize(file))
            assertEquals(1, decodes)
            val mismatch = EpubImageDecoder(decode = { null }, plan = { _, width ->
                EpubImageDecodePlan.forTarget(IntSize(80, 40), width) { _, _ -> ImageBitmap(1, 1) }
            })
            assertNull(engine.withImages(EpubImageOptions(mismatch)).firstImageSize(file))
        }
    }

    @Test
    fun 自绘图片目标矩形保留裁剪前的偏移并区分缺图和整纸模式() = withFixture(
        cover = pngBytes(),
        firstBody = """<p>前<img src="cover.png" style="width:40px;height:40px;object-fit:cover;object-position:right center"/>
            <img src="missing.png" width="16" height="16"/>后</p>""",
        secondBody = """<img src="cover.png" style="width:100%;height:100%"/>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val (cover, missing) = book.layout(320, 360).data.images
                val box = cover.contentRect
                val paper = Rect(-10f, -20f, 330f, 380f)
                assertEquals(box.copy(left = box.right - 80f), cover.bitmapDestination())
                assertEquals(cover.bitmapDestination(), cover.bitmapDestination(paper))
                assertNull(missing.bitmapDestination())
                assertTrue(book.turnPage(true))
                val image = assertNotNull(book.currentPage).data.images.single()
                assertTrue(image.fullPage)
                assertEquals(image.contentRect, image.bitmapDestination())
                assertEquals(Rect(-10f, 95f, 330f, 265f), image.bitmapDestination(paper))
            }
        }
    }

    @Test
    fun 整页图独立采样并支持原图回退() = withFixture(
        cover = pngBytes(), firstBody = """<img src="cover.png"/>""",
        firstProperties = "rendition:layout-pre-paginated",
    ) { file, cache ->
        runBlocking {
            var target: Int? = null
            val decoder = EpubImageDecoder(
                decode = { ImageBitmap(80, 40) },
                sampleFullPage = { _, width -> target = width; null },
            )
            val engine = desktopEpubEngine(cache).withImages(EpubImageOptions(decoder))
            assertEquals(IntSize(80, 40), engine.firstImageSize(file))
            assertEquals(640, target)
        }
    }

    @Test
    fun 包内与内嵌图片可以分别禁用() {
        val bytes = pngBytes()
        val uri = "data:image/png;base64," + Base64.getEncoder().encodeToString(bytes)
        withFixture(cover = bytes, firstBody = """<p>图<img src="cover.png"/><img src="$uri"/></p>""") { file, cache ->
            runBlocking {
                suspend fun loaded(sources: EpubImageSources): List<Boolean> {
                    val engine = desktopEpubEngine(cache).withImages(EpubImageOptions(sources = sources))
                    return engine.read(EpubReadingRequest(file)) { book ->
                        book.layout(320, 360).data.images.map { it.bitmap != null }
                    }
                }
                assertEquals(listOf(true, true), loaded(EpubImageSources()))
                assertEquals(listOf(false, true), loaded(EpubImageSources(allowArchive = false)))
                assertEquals(listOf(true, false), loaded(EpubImageSources(allowInline = false)))
            }
        }
    }

    @Test
    fun 内嵌图先探测原尺寸再按正文框解码() {
        val uri = "data:image/png;base64," + Base64.getEncoder().encodeToString(pngBytes())
        withFixture(firstBody = inlineBody.replace("cover.png", uri)) { file, cache ->
            runBlocking {
                val widths = mutableListOf<Int?>()
                val decoder = EpubImageDecoder(decode = { null }, plan = { _, width ->
                    widths += width
                    EpubImageDecodePlan.forTarget(IntSize(80, 40), width) { _, size ->
                        ImageBitmap(size.width, size.height)
                    }
                })
                val engine = desktopEpubEngine(cache).withImages(EpubImageOptions(decoder))
                assertEquals(IntSize(40, 20), engine.firstImageSize(file))
                assertEquals(listOf(null, 40), widths)
            }
        }
    }

    @Test
    fun 脚注也遵循宿主解码器和单张限额() = withFixture(
        cover = pngBytes(), firstBody = """<p><a role="doc-noteref" href="b.xhtml#note">图注</a></p>""",
        secondBody = """<p>书末</p><aside role="doc-footnote" id="note">说明<img src="cover.png"/></aside>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                var calls = 0
                val decoder = EpubImageDecoder(decode = { calls++; ImageBitmap(13, 9) })
                suspend fun width(options: EpubImageOptions): Int? =
                    desktopEpubEngine(cache).withImages(options).read(EpubReadingRequest(file)) { book ->
                        val page = book.layout(320, 360)
                        val point = page.boundsForRange(0, 1).first().center
                        assertEquals(EpubLinkResult.Footnote, page.openLinkAt(point))
                        val note = book.footnote.first { it != null && it.images.none { image -> image.loading } }
                        assertNotNull(note).images.single().bitmap?.width
                    }
                assertEquals(13, width(EpubImageOptions(decoder)))
                assertNull(width(EpubImageOptions(decoder, limits = EpubImageLimits(maxImageBytes = 1))))
                assertNull(width(EpubImageOptions(decoder, sources = EpubImageSources(allowArchive = false))))
                assertEquals(1, calls)
            }
        }
    }

    @Test
    fun 无效参数在开书前拒绝() {
        assertFailsWith<IllegalArgumentException> { EpubImageCache(maxEntries = -1) }
        assertFailsWith<IllegalArgumentException> { EpubImageLimits(timeoutMillis = 0) }
        assertFailsWith<IllegalArgumentException> { EpubImageLimits(maxEstimatedPixelBytes = -1) }
        assertNull(EpubImageDecodePlan.forTarget(IntSize.Zero, 2) { _, _ -> null })
    }
}
