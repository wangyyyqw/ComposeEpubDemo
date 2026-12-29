package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubSpineProperties
import dev.composeepub.demo.epub.EpubStyleSheet
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class FullPageImagePaginationPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val bitmap = patternedBitmap(13, 7)

    @Test
    fun `正式分页的左右spread按浮点cover整图绘制并裁视口`() {
        val viewportWidth = 11
        val viewportHeight = 8
        for ((flag, align) in listOf(
            "duokan-page-fullscreen-spread-left" to FullPageImageAlignment.Left,
            "duokan-page-fullscreen-spread-right" to FullPageImageAlignment.Right,
        )) {
            val page = paginate(chapter(flag), viewportWidth, viewportHeight).single()
            val image = page.images.single()
            val expectedDrawRect = coverRect(bitmap.width, bitmap.height, viewportWidth, viewportHeight, align)

            assertEquals(Rect(0f, 0f, viewportWidth.toFloat(), viewportHeight.toFloat()), image.rect)
            assertEquals(expectedDrawRect, assertNotNull(image.drawRect))
            assertPixelsEqual(reference(bitmap, expectedDrawRect, viewportWidth, viewportHeight), paint(page))
        }
    }

    @Test
    fun `正式分页的contain仍等比居中显示整张图片`() {
        val viewportWidth = 11
        val viewportHeight = 8
        val page = paginate(chapter("duokan-page-fitwindow"), viewportWidth, viewportHeight).single()
        val image = page.images.single()
        val expectedDrawRect = containRect(bitmap.width, bitmap.height, viewportWidth, viewportHeight)

        assertEquals(expectedDrawRect, image.rect)
        assertNull(image.drawRect)
        assertPixelsEqual(reference(bitmap, expectedDrawRect, viewportWidth, viewportHeight), paint(page))
    }

    private fun paginate(chapter: EpubChapter, width: Int, height: Int): List<ReaderPage> = paginateChapter(
        chapter = chapter,
        styledRoot = styleChapter(chapter),
        viewportWidth = width,
        viewportHeight = height,
        textMeasurer = measurer,
        imageFor = { patternedBitmapPath ->
            assertEquals("OPS/cover.png", patternedBitmapPath)
            bitmap
        },
    )

    private fun chapter(properties: String? = null): EpubChapter {
        val path = "OPS/full-page.xhtml"
        return EpubChapter(
            spineIndex = 0,
            path = path,
            root = EpubElement("html", emptyMap(), listOf(
                EpubElement("body", emptyMap(), listOf(EpubElement("img", mapOf("src" to "cover.png"), emptyList()))),
            )),
            styleSheets = listOf(EpubStyleSheet(path, "html,body { margin:0; padding:0 } img { display:block }")),
            spineProperties = EpubSpineProperties(properties?.split(Regex("\\s+")) ?: emptyList()),
        )
    }

    private fun coverRect(
        imageWidth: Int,
        imageHeight: Int,
        viewportWidth: Int,
        viewportHeight: Int,
        alignment: FullPageImageAlignment,
    ): Rect {
        val scale = maxOf(viewportWidth.toFloat() / imageWidth, viewportHeight.toFloat() / imageHeight)
        val width = imageWidth * scale
        val height = imageHeight * scale
        val left = when (alignment) {
            FullPageImageAlignment.Left -> 0f
            FullPageImageAlignment.Center -> (viewportWidth - width) / 2f
            FullPageImageAlignment.Right -> viewportWidth - width
        }
        val top = (viewportHeight - height) / 2f
        return Rect(left, top, left + width, top + height)
    }

    private fun containRect(imageWidth: Int, imageHeight: Int, viewportWidth: Int, viewportHeight: Int): Rect {
        val scale = minOf(viewportWidth.toFloat() / imageWidth, viewportHeight.toFloat() / imageHeight)
        val width = imageWidth * scale
        val height = imageHeight * scale
        val left = (viewportWidth - width) / 2f
        val top = (viewportHeight - height) / 2f
        return Rect(left, top, left + width, top + height)
    }

    private fun patternedBitmap(width: Int, height: Int): ImageBitmap =
        Surface.makeRasterN32Premul(width, height).use { surface ->
            CanvasDrawScope().draw(
                cssDensity,
                LayoutDirection.Ltr,
                surface.canvas.asComposeCanvas(),
                Size(width.toFloat(), height.toFloat()),
            ) {
                for (y in 0 until height) for (x in 0 until width) {
                    drawRect(
                        Color((x + 1) / (width + 1f), (y + 1) / (height + 1f), ((x + y) % 5 + 1) / 6f),
                        Offset(x.toFloat(), y.toFloat()),
                        Size(1f, 1f),
                    )
                }
            }
            surface.makeImageSnapshot().toComposeImageBitmap()
        }

    private fun reference(bitmap: ImageBitmap, destination: Rect, width: Int, height: Int): BufferedImage =
        Surface.makeRasterN32Premul(width + 4, height + 3).use { surface ->
            CanvasDrawScope().draw(
                cssDensity,
                LayoutDirection.Ltr,
                surface.canvas.asComposeCanvas(),
                Size((width + 4).toFloat(), (height + 3).toFloat()),
            ) {
                drawRect(Color.White)
                clipRect(right = width.toFloat(), bottom = height.toFloat()) {
                    withTransform({
                        translate(destination.left, destination.top)
                        scale(destination.width / bitmap.width, destination.height / bitmap.height, pivot = Offset.Zero)
                    }) {
                        drawImage(bitmap)
                    }
                }
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth + 4, page.viewportHeight + 3).use { surface ->
            CanvasDrawScope().draw(
                cssDensity,
                LayoutDirection.Ltr,
                surface.canvas.asComposeCanvas(),
                Size((page.viewportWidth + 4).toFloat(), (page.viewportHeight + 3).toFloat()),
            ) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }

    private fun assertPixelsEqual(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        for (y in 0 until expected.height) for (x in 0 until expected.width) {
            assertEquals(expected.getRGB(x, y), actual.getRGB(x, y), "pixel ($x,$y)")
        }
    }
}
