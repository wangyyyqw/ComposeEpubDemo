package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.DocumentRange
import dev.composeepub.demo.position.boundsForDocumentRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.paintDisplayBoxPage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 冻结 Flutter 的 caption 作为普通块裁原内容；当前片段的 clip 不得成为图片缩放框。 */
class TableCaptionImagePaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val colors = listOf(0xff386641.toInt(), 0xff7353a5.toInt(), 0xffd1495b.toInt())
    private val captionColor = Color(0xffeadfba)
    private val piece = Rect(30f, 20f, 110f, 72f)

    @Test
    fun `上下置裁图片段沿用原色带坐标和父透明度且裁外保持白底`() {
        for (bottom in listOf(false, true)) for (opacity in listOf(1f, .5f)) {
            render(bottom, negative = false, opacity) { _, complete ->
                val original = complete.images.single().rect
                val reference = paintDisplayBoxPage(complete)
                render(bottom, negative = true, opacity) { _, page ->
                    val raw = original.translate(Offset(0f, if (bottom) 0f else -10f))
                    val visible = raw.intersect(piece)
                    val pixels = paintDisplayBoxPage(page)
                    val x = visible.center.x.toInt()
                    var samples = 0
                    for (y in visible.top.toInt() + 1 until visible.bottom.toInt() - 1) {
                        val sourceY = y + .5f - raw.top
                        if (colors.indices.drop(1).any { abs(sourceY - it * 14f) < 2f }) continue
                        val expected = reference.getRGB(x, (original.top + y - raw.top).toInt())
                        assertEquals(expected, pixels.getRGB(x, y), "bottom=$bottom opacity=$opacity 原图 y=$sourceY")
                        samples++
                    }
                    assertTrue(samples > 0)
                    val outside = if (bottom) 77 else 15
                    assertEquals(0xffffffff.toInt(), pixels.getRGB(x, outside))
                    val backgroundY = if (bottom) 55 else 35
                    assertEquals(reference.getRGB(100, backgroundY + if (bottom) 0 else 10), pixels.getRGB(100, backgroundY))
                }
            }
        }
    }

    @Test
    fun `部分caption图保留原高与元素CFI且局部裁剪继承父组`() {
        for (bottom in listOf(false, true)) for (opacity in listOf(1f, .5f)) {
            render(bottom, negative = true, opacity) { chapter, page ->
                val image = page.images.single()
                val raw = if (bottom) Rect(30f, 40f, 54f, 82f) else Rect(30f, 10f, 54f, 52f)
                val visible = raw.intersect(piece)
                assertEquals(raw, image.drawRect)
                assertEquals(42f, image.contentRect.height)
                assertEquals(visible, image.rect)
                val background = page.backgrounds.single { it.color == captionColor }
                val group = page.paintGroups.single { it.id == image.paintGroupId }
                assertEquals(piece, group.contentClip)
                assertEquals(background.paintGroupId, group.parentId)
                assertEquals(1f, group.opacity)
                val table = page.paintGroups.single { it.id == group.parentId }
                assertEquals(1f, table.opacity)
                val parent = page.paintGroups.singleOrNull { it.id == table.parentId }
                assertEquals(opacity, parent?.opacity ?: 1f)

                val index = ChapterCfiIndex(chapter)
                val point = DocumentPoint(chapter.resolveFragment("picture"), null)
                val cfi = assertNotNull(index.pointAt(point.sourcePath))
                assertEquals(cfi, image.cfi)
                assertEquals(point, index.resolve(cfi))
                val end = DocumentPoint(chapter.resolveFragment("caption-label") + 0, 0)
                assertEquals(listOf(visible), page.boundsForDocumentRange(DocumentRange(point, end)))
                val hit = assertNotNull(page.hitTest(visible.center, index))
                assertEquals(cfi, hit.cfi)
                assertEquals(visible, hit.rect)
                assertNull(page.hitTest(Offset(visible.center.x, if (bottom) 77f else 15f), index))
                val marker = page.tableLines.flatMap { it.sourceMarkers }.single { it.kind == ReaderSourceMarkerKind.Image }
                assertEquals(marker.firstOffset, image.anchorOffset)
                assertEquals(if (bottom) "前格\uFFFC题后" else "前\uFFFC题格后", page.sourceText)
                assertEquals(0, page.firstOffset)
                assertEquals(5, page.endOffset)
            }
        }
    }

    @Test
    fun `完整caption图片沿用原绘制框且不创建局部裁剪组`() {
        for (bottom in listOf(false, true)) render(bottom, negative = false) { chapter, page ->
            val image = page.images.single()
            assertEquals(24f, image.rect.width)
            assertEquals(42f, image.rect.height)
            assertNull(image.drawRect)
            assertTrue(page.paintGroups.none { it.contentClip != null })
            assertEquals(ChapterCfiIndex(chapter).pointAt(chapter.resolveFragment("picture")), image.cfi)
            val pixels = paintDisplayBoxPage(page)
            for ((stripe, color) in colors.withIndex()) {
                assertEquals(color, pixels.getRGB(image.rect.center.x.toInt(), (image.rect.top + stripe * 14f + 7f).toInt()))
            }
        }
    }

    private fun render(bottom: Boolean, negative: Boolean, opacity: Float = 1f, test: (EpubChapter, ReaderPage) -> Unit) {
        val body = "<p>前</p><div style='opacity:$opacity;padding-left:30px'><table><caption>" +
            "<img id='picture' src='stripes.png'/><span id='caption-label'>题</span></caption>" +
            "<tr><td>格</td></tr></table></div><p>后</p>"
        val side = if (bottom) "bottom" else "top"
        val margin = if (negative) "margin-$side:-10px;" else ""
        val css = "html,body,div,p,table,caption,td{margin:0;padding:0}" +
            "p,td,caption{font:16px monospace;line-height:20px}" +
            "table{width:80px;table-layout:fixed;border-spacing:0}" +
            "caption{caption-side:$side;${margin}text-align:left;background:#eadfba}td{background:#dddddd}" +
            "img{width:24px;height:42px;vertical-align:top}"
        val picture = BufferedImage(24, 42, BufferedImage.TYPE_INT_RGB).apply {
            for (y in 0 until height) for (x in 0 until width) setRGB(x, y, colors[y / 14])
        }
        val png = ByteArrayOutputStream().also { check(ImageIO.write(picture, "png", it)) }.toByteArray()
        withEpubBook(progressBookEntries(listOf(body), css) + ("OPS/stripes.png" to png)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 160, 200, measurer,
                trimTextEdges = false, imageFor = { book.readResource(it)?.let(::decodeDisplayBoxOriginal) })
            test(chapter, pages.single())
        }
    }
}
