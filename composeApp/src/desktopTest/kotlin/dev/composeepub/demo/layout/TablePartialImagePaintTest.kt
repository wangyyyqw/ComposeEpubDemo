package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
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

/** 冻结 Flutter 每页单元格 clipRect 裁原内容，不按剩余可见高度重新缩放图片。 */
class TablePartialImagePaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val colors = listOf(0xff386641.toInt(), 0xff7353a5.toInt(), 0xffd1495b.toInt())
    private val cellColor = Color(0xffeadfba)

    @Test
    fun `跨页合并格只裁原图像素且背景边框不被图片裁剪组吞掉`() = render { _, pages, whole ->
        val original = whole.images.single().rect
        var consumed = 0f
        var painted = 0
        for (page in pages) {
            val cell = page.backgrounds.single { it.color == cellColor }
            val raw = original.translate(Offset(0f, -consumed))
            val visible = raw.intersect(cell.rect)
            val pixels = paintDisplayBoxPage(page)
            if (!visible.isEmpty) {
                painted++
                val x = visible.center.x.toInt()
                var sampled = 0
                for (y in visible.top.toInt() + 1 until visible.bottom.toInt() - 1) {
                    val sourceY = y + .5f - raw.top
                    if (colors.indices.drop(1).any { abs(sourceY - it * 14f) < 2f }) continue
                    val expected = colors[(sourceY / 14f).toInt()]
                    assertEquals(expected, pixels.getRGB(x, y), "原图 y=$sourceY，不得压缩到剩余单元格")
                    sampled++
                }
                assertTrue(sampled > 0)
            }
            val middle = cell.rect.center.y.toInt()
            assertEquals(0xff202020.toInt(), pixels.getRGB((cell.rect.left + 1f).toInt(), middle))
            assertEquals(0xffeadfba.toInt(), pixels.getRGB((original.right + 4f).toInt(), middle))
            if (cell.rect.bottom + 3f < page.viewportHeight) {
                val outside = Offset(original.center.x, cell.rect.bottom + 2f)
                assertEquals(0xffffffff.toInt(), pixels.getRGB(outside.x.toInt(), outside.y.toInt()))
            }
            consumed += cell.rect.height
        }
        assertEquals(2, painted)
    }

    @Test
    fun `部分图片保留原绘制框父组和元素来源且裁外不能命中`() {
        for (opacity in listOf(1f, .5f)) render(opacity) { chapter, pages, whole ->
            val original = whole.images.single().rect
            val cfi = ChapterCfiIndex(chapter)
            val path = chapter.resolveFragment("picture")
            val expectedCfi = assertNotNull(cfi.pointAt(path))
            val range = DocumentRange(DocumentPoint(path, null), DocumentPoint(chapter.resolveFragment("row0") + 0, 0))
            // 纯图格沿用零长度对象来源，分页不得为续片添加占位原文。
            assertEquals("R0R1R2", pages.joinToString("") { it.sourceText })
            pages.zipWithNext().forEach { (before, after) -> assertEquals(before.endOffset, after.firstOffset) }
            var consumed = 0f
            for (page in pages) {
                val cell = page.backgrounds.single { it.color == cellColor }
                val raw = original.translate(Offset(0f, -consumed))
                val visible = raw.intersect(cell.rect)
                if (!visible.isEmpty) {
                    val image = page.images.single()
                    assertEquals(raw, image.contentRect)
                    assertEquals(visible, image.rect)
                    assertEquals(0, image.anchorOffset)
                    assertEquals(expectedCfi, image.cfi)
                    assertEquals(listOf(visible), page.boundsForDocumentRange(range))
                    val hit = assertNotNull(page.hitTest(visible.center, cfi))
                    assertEquals(expectedCfi, hit.cfi)
                    assertEquals(visible, hit.rect)
                    val group = page.paintGroups.single { it.id == image.paintGroupId }
                    assertEquals(cell.rect, group.contentClip)
                    assertEquals(cell.paintGroupId, group.parentId)
                    assertEquals(1f, group.opacity)
                    val table = page.paintGroups.single { it.id == group.parentId }
                    assertEquals(1f, table.opacity)
                    val parent = page.paintGroups.singleOrNull { it.id == table.parentId }
                    assertEquals(opacity, parent?.opacity ?: 1f)
                } else assertTrue(page.images.isEmpty())
                if (cell.rect.bottom + 3f < page.viewportHeight) {
                    assertNull(page.hitTest(Offset(original.center.x, cell.rect.bottom + 2f), cfi))
                }
                if (page !== pages.first()) assertEquals(page.tableLines.first().firstCfi, page.firstCfi)
                consumed += cell.rect.height
            }
            assertEquals("R0R1R2", whole.sourceText)
            assertEquals(whole.endOffset, pages.last().endOffset)
        }
    }

    @Test
    fun `完整图片沿用原绘制路径不创建额外局部裁剪组`() = render { chapter, _, whole ->
        val image = whole.images.single()
        assertEquals(24f, image.rect.width)
        assertEquals(42f, image.rect.height)
        assertNull(image.drawRect)
        assertTrue(whole.paintGroups.none { it.contentClip != null })
        assertEquals(ChapterCfiIndex(chapter).pointAt(chapter.resolveFragment("picture")), image.cfi)
        val pixels = paintDisplayBoxPage(whole)
        for ((stripe, color) in colors.withIndex()) {
            assertEquals(color, pixels.getRGB(image.rect.center.x.toInt(), (image.rect.top + stripe * 14f + 7f).toInt()))
        }
    }

    private fun render(opacity: Float = 1f, test: (EpubChapter, List<ReaderPage>, ReaderPage) -> Unit) {
        val body = "<div style='opacity:$opacity'><table><tbody>" +
            "<tr><td class='picture' rowspan='3'><img id='picture' src='stripes.png'/></td><td id='row0'>R0</td></tr>" +
            "<tr><td>R1</td></tr><tr><td>R2</td></tr></tbody></table></div>"
        val css = "html,body,div,table,tbody,tr,td{margin:0;padding:0}" +
            "table{width:140px;table-layout:fixed;border-spacing:0}" +
            "td{font:16px monospace;line-height:20px;height:30px;border:2px solid #202020;vertical-align:top}" +
            "td.picture{width:48px;background:#eadfba}img{width:24px;height:42px;vertical-align:top}"
        val picture = BufferedImage(24, 42, BufferedImage.TYPE_INT_RGB).apply {
            for (y in 0 until height) for (x in 0 until width) setRGB(x, y, colors[y / 14])
        }
        val png = ByteArrayOutputStream().also { check(ImageIO.write(picture, "png", it)) }.toByteArray()
        withEpubBook(progressBookEntries(listOf(body), css) + ("OPS/stripes.png" to png)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            fun paginate(height: Int) = paginateChapter(chapter, styled, 160, height, measurer,
                trimTextEdges = false, imageFor = { book.readResource(it)?.let(::decodeDisplayBoxOriginal) })
            val pages = paginate(50)
            assertEquals(3, pages.size)
            test(chapter, pages, paginate(200).single())
        }
    }
}
