package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextMotion
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 桌面覆盖正式分页与绘制契约；Android 的原生整数居中误差仍须由独立新证据验证。 */
class FloatCenterPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val multilineText = "\u00a0ABCD EFGH IJKL MNOP QRST UVWX YZAB CDEF GHIJ KLMN"

    @Test
    fun `240与241标准兼容居中共享浮点几何且left保留原点`() {
        for (width in listOf(240, 241)) {
            val standard = chapter(width, "text-align: center", EpubText("ABCD"))
            val centered = pages(standard).single()
            val compatible = chapter(width, "text-align: left; text-align: -webkit-center", EpubText("ABCD"))
            val actual = pages(compatible).single()
            val control = chapter(width, "text-align: left", EpubText("ABCD"))
            val left = pages(control).single()

            for ((chapter, page) in listOf(standard to centered, compatible to actual, control to left)) {
                assertSource(chapter, listOf(page), "ABCD")
                val line = page.lines.single()
                assertEquals(width, line.textLayout.layoutInput.constraints.minWidth)
                assertEquals(width, line.textLayout.layoutInput.constraints.maxWidth)
                assertEquals(TextMotion.Animated, line.textLayout.layoutInput.style.textMotion)
                assertGeometry(page, line)
                assertTextHit(chapter, page, line, 0)
                assertTextHit(chapter, page, line, 3)
            }
            assertEquals(TextAlign.Center, actual.lines.single().textLayout.layoutInput.style.textAlign)
            assertEquals(40f + width / 2f, centered.lines.single().rect.center.x, 0.01f)
            assertEquals(centered.lines.single().rect, actual.lines.single().rect)
            assertEquals(centered.lines.single().layoutOrigin, actual.lines.single().layoutOrigin)
            assertEquals(centered.boundsForRange(0, 4), actual.boundsForRange(0, 4))
            assertEquals(centered.firstCfi to centered.endCfi, actual.firstCfi to actual.endCfi)
            assertEquals(40f, left.lines.single().layoutOrigin.x, 0.01f)
            assertEquals(40f, left.lines.single().rect.left, 0.01f)
            assertEquals(TextAlign.Left, left.lines.single().textLayout.layoutInput.style.textAlign)
        }
    }

    @Test
    fun 居中首行的不换行空格参与测宽与命中() {
        val chapter = chapter(240, "text-align:center", EpubText(multilineText))
        val page = pages(chapter).single()
        assertSource(chapter, listOf(page), multilineText)
        for (line in page.lines) {
            assertEquals(160f, line.rect.center.x, 0.01f)
            assertGeometry(page, line)
        }
        assertTextHit(chapter, page, page.lines.first(), 0)
        assertTextHit(chapter, page, page.lines.first(), 1)
    }

    @Test
    fun `同一TLR的不同宽行在拆页和真实绘制中保留逐行原点`() {
        val text = multilineText
        // 右起段落的首个不换行空格在视觉右端，首行与后续行需要不同的绘制原点。
        val chapter = chapter(240, "text-align: center; direction:rtl", EpubText(text))
        val whole = pages(chapter).single()
        val split = pages(chapter, height = 64)
        assertTrue(whole.lines.size >= 3)
        assertTrue(whole.lines.map { it.rect.width }.distinct().size > 1)
        assertTrue(whole.lines.map { it.layoutOrigin.x }.distinct().size > 1)
        assertTrue(split.size > 1)
        for (result in listOf(listOf(whole), split)) {
            assertSource(chapter, result, text)
            val layout = result.first().lines.first().textLayout
            for (page in result) for (line in page.lines) {
                assertSame(layout, line.textLayout)
                assertEquals(160f, line.rect.center.x, 0.01f)
                assertGeometry(page, line)
                assertTextHit(chapter, page, line, if (line.layoutStart == 0) 1 else line.layoutStart)
            }
        }
        // 参考图直接在公开行原点绘制生产 TLR，独立于 textSlices 的合并与选择。
        val expected = raster(whole) { drawPublicLineBands(whole) }
        assertTrue(expected.contentEquals(raster(whole) { drawReaderPage(whole) }))
    }

    @Test
    fun `自身及祖先transform中的多原点切片只绘制各自行带`() {
        for (ancestor in listOf(false, true)) {
            val transform = "transform:translateX(1px)"
            val chapter = chapter(
                240, "text-align:center; direction:rtl; ${if (ancestor) "" else transform}",
                EpubText(multilineText), ancestorStyle = transform.takeIf { ancestor },
            )
            val page = pages(chapter).single()
            val layout = page.lines.first().textLayout
            assertSource(chapter, listOf(page), multilineText)
            assertTrue(page.textSlices.size > 1)
            assertTrue(page.lines.map { it.layoutOrigin.x }.distinct().size > 1)
            assertTrue(page.lines.all { it.textLayout === layout })
            assertTrue(page.paintGroups.single { it.id == page.textSlices.first().paintGroupId }.transforms.isNotEmpty())
            val expected = raster(page) {
                withTransform({ translate(1f, 0f) }) { drawPublicLineBands(page) }
            }
            assertTrue(expected.any { it != Color.White.toArgb() })
            assertTrue(expected.contentEquals(raster(page) { drawReaderPage(page) }), "ancestor=$ancestor")
        }
    }

    @Test
    fun `transform将页外多原点切片移回屏幕时只按Y裁剪`() {
        for (ancestor in listOf(false, true)) {
            val transform = "transform:translate(-360px,32px)"
            val chapter = chapter(
                240, "text-align:center; direction:rtl; margin-left:400px; ${if (ancestor) "clip-path:inset(0)" else transform}",
                EpubText(multilineText), ancestorStyle = transform.takeIf { ancestor },
            )
            val page = pages(chapter).single()
            assertSource(chapter, listOf(page), multilineText)
            assertTrue(page.lines.all { it.rect.left > page.viewportWidth })
            assertTrue(page.textSlices.size > 1)
            assertTrue(page.textSlices.all { it.layout === page.lines.first().textLayout })
            assertTrue(page.textSlices.map { it.origin.x }.distinct().size > 1)
            val owner = page.paintGroups.single { it.id == page.textSlices.first().paintGroupId }
            if (ancestor) {
                // inset(0) 仅建立子组；原作者盒已包含文字，确保实际消费到祖先 transform。
                assertTrue(owner.transforms.isEmpty())
                assertNotNull(owner.clipPath)
                assertTrue(page.paintGroups.single { it.id == owner.parentId }.transforms.isNotEmpty())
            }
            val expected = raster(page) {
                withTransform({ translate(-360f, 32f) }) {
                    if (ancestor) {
                        val box = owner.borderBox
                        clipRect(box.left, box.top, box.right, box.bottom) { drawPublicLineBands(page) }
                    } else drawPublicLineBands(page)
                }
            }
            assertTrue(expected.any { it != Color.White.toArgb() })
            assertTrue(expected.contentEquals(raster(page) { drawReaderPage(page) }), "ancestor=$ancestor")
        }
    }

    @Test
    fun 旋转标题的多行切片即使横坐标相同也只绘制自身行带() {
        val chapter = chapter(240, "margin-top:48px;text-align:right;line-height:130%;transform:rotate(-31deg)",
            EpubText(multilineText))
        val page = pages(chapter, height = 240).single()
        val slices = page.textSlices
        assertTrue(slices.size > 1)
        assertTrue(slices.all { it.layout === slices.first().layout && it.origin.x == slices.first().origin.x })
        val matrix = assertNotNull(ReaderPaintStep.Group(page.paintGroups.single()).matrix)
        val expected = raster(page) {
            withTransform({ transform(matrix) }) {
                for (slice in slices) {
                    clipRect(-320f, slice.top, 640f, slice.bottom) {
                        drawText(slice.layout, topLeft = slice.origin.copy(y = slice.origin.y + slice.paintShiftY))
                    }
                }
            }
        }
        assertTrue(expected.any { it != Color.White.toArgb() })
        assertTrue(expected.contentEquals(raster(page) { drawReaderPage(page) }))
    }

    @Test
    fun `单切片transform保留原本越出行带的墨迹`() {
        val chapter = chapter(
            240, "text-align:center; margin-left:400px; line-height:8px; transform:translate(-360px,32px)",
            EpubText("ABCD"),
        )
        val page = pages(chapter).single()
        val line = page.lines.single()
        assertSource(chapter, listOf(page), "ABCD")
        assertEquals(1, page.textSlices.size)
        assertTrue(line.rect.left > page.viewportWidth)
        val expected = raster(page) {
            withTransform({ translate(-360f, 32f) }) { drawText(line.textLayout, topLeft = line.layoutOrigin) }
        }
        val top = line.textLayout.getLineTop(0) + line.layoutOrigin.y + 32f
        val bottom = line.textLayout.getLineBottom(0) + line.layoutOrigin.y + 32f
        assertTrue(expected.indices.any { pixel ->
            val y = pixel / page.viewportWidth + .5f
            expected[pixel] != Color.White.toArgb() && (y < top || y >= bottom)
        })
        assertTrue(expected.contentEquals(raster(page) { drawReaderPage(page) }))
    }

    @Test
    fun `尾空格硬换行空行及正负缩进保留冻结中心与来源`() {
        val text = "AB  \n\nCDEF  "
        for (indent in listOf(0, 32, -20)) {
            val chapter = chapter(240, "text-align: center; white-space: pre-wrap; text-indent: ${indent}px", EpubText(text))
            val page = pages(chapter).single()
            assertSource(chapter, listOf(page), text)
            assertEquals(listOf(0 to 5, 5 to 6, 6 to 12), page.lines.map { it.firstOffset to it.endOffset })
            assertEquals(listOf(true, true, false), page.lines.map { it.hardBreak })
            assertSame(page.lines.first().textLayout, page.lines.last().textLayout)
            for ((row, line) in page.lines.withIndex()) {
                assertEquals(160f + if (row == 0) indent / 2f else 0f, line.rect.center.x, 0.01f)
                assertGeometry(page, line)
            }
            assertEquals(0f, page.lines[1].rect.width, 0.01f)
            assertTrue(page.boundsForRange(4, 6).isEmpty())
            assertTextHit(chapter, page, page.lines.first(), 1)
            assertTextHit(chapter, page, page.lines.last(), 9)
        }
        val padded = "\u00a0ABCD\u00a0"
        val chapter = chapter(241, "text-align: center", EpubText(padded))
        val page = pages(chapter).single()
        val line = page.lines.single()
        assertSource(chapter, listOf(page), padded)
        assertEquals(160.5f, line.rect.center.x, 0.01f)
        assertEquals(line.rect.left, line.textLayout.getBoundingBox(0).left + line.layoutOrigin.x, 0.01f)
        assertEquals(line.rect.right, line.textLayout.getBoundingBox(padded.lastIndex).right + line.layoutOrigin.x, 0.01f)
        assertDrawOrigin(page, line)
        assertTextHit(chapter, page, line, 1)
    }

    @Test
    fun `混合双向正文与行内placeholder共用浮点位移和公开命中`() {
        for (direction in listOf("ltr", "rtl")) {
            val chapter = chapter(
                241, "text-align: center; direction: $direction",
                EpubText("אבג AB"), EpubElement("img", mapOf("src" to "marker.png"), emptyList()), EpubText(" CD דהו"),
            )
            val page = pages(chapter).single()
            val line = page.lines.single()
            val image = page.images.single()
            val placeholder = assertNotNull(line.textLayout.placeholderRects.single())
            assertSource(chapter, listOf(page), "אבג AB\uFFFC CD דהו")
            assertEquals(160.5f, line.rect.center.x, 0.01f)
            assertEquals(placeholder.left + line.layoutOrigin.x, image.rect.left, 0.01f)
            assertEquals(placeholder.right + line.layoutOrigin.x, image.rect.right, 0.01f)
            assertEquals(listOf(image.rect), page.boundsForRange(image.anchorOffset, image.anchorOffset + 1))
            val hit = assertNotNull(page.hitTest(image.rect.center, ChapterCfiIndex(chapter)))
            assertEquals(image.anchorOffset, hit.offset)
            assertEquals(DocumentPoint(assertNotNull(image.domPath), null), hit.point)
            assertEquals(hit.point, ChapterCfiIndex(chapter).resolve(assertNotNull(hit.cfi)))
            assertGeometry(page, line)
            assertTextHit(chapter, page, line, 0)
            assertTextHit(chapter, page, line, 4)
            assertTextHit(chapter, page, line, 9)
        }
    }

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        val index = ChapterCfiIndex(chapter)
        assertEquals(text, pages.joinToString("") { it.sourceText })
        assertEquals(0, pages.first().firstOffset)
        assertEquals(text.length, pages.last().endOffset)
        for (page in pages) {
            assertEquals(text.substring(page.firstOffset, page.endOffset), page.sourceText)
            assertEquals(page.lines.first().firstCfi, page.firstCfi)
            assertEquals(page.lines.last().endCfi, page.endCfi)
            for (line in page.lines) {
                assertEquals(line.firstOffset to line.endOffset, line.layoutStart to line.layoutEnd)
                for (run in line.sourceRuns) {
                    assertEquals(text.substring(run.firstOffset, run.endOffset),
                        line.textLayout.layoutInput.text.text.substring(run.layoutStart, run.layoutEnd))
                }
                line.sourceRuns.firstOrNull()?.let { run ->
                    assertEquals(DocumentPoint(run.domPath, run.domStart), index.resolve(assertNotNull(line.firstCfi)))
                }
                line.sourceRuns.lastOrNull()?.let { run ->
                    assertEquals(DocumentPoint(run.domPath, run.domEnd), index.resolve(assertNotNull(line.endCfi)))
                }
                for (cfi in listOfNotNull(line.firstCfi, line.endCfi)) assertNotNull(index.resolve(cfi))
            }
        }
        assertNotNull(index.resolve(assertNotNull(pages.first().firstCfi)))
        assertNotNull(index.resolve(assertNotNull(pages.last().endCfi)))
    }

    private fun assertGeometry(page: ReaderPage, line: ReaderLine) {
        val layout = line.textLayout
        val row = layout.getLineForOffset(line.layoutStart)
        val boxes = (line.layoutStart until layout.getLineEnd(row, visibleEnd = true)).mapNotNull { offset ->
            if (layout.layoutInput.text[offset] == '\uFFFC' || layout.layoutInput.text[offset] in " \t\n\r") null
            else layout.getBoundingBox(offset).translate(line.layoutOrigin).takeIf { it.width > 0f }
        } + page.images.filter { image -> image.anchorOffset in line.firstOffset until line.endOffset }.map { it.rect }
        if (boxes.isNotEmpty()) {
            assertEquals(boxes.minOf(Rect::left), line.rect.left, 0.01f)
            assertEquals(boxes.maxOf(Rect::right), line.rect.right, 0.01f)
        }
        assertEquals(layout.getLineBaseline(row) + line.layoutOrigin.y, line.baseline, 0.01f)
        assertDrawOrigin(page, line)
    }

    private fun assertDrawOrigin(page: ReaderPage, line: ReaderLine) {
        val layout = line.textLayout
        val row = layout.getLineForOffset(line.layoutStart)
        val y = (layout.getLineTop(row) + layout.getLineBottom(row)) / 2f + line.layoutOrigin.y
        val slice = page.textSlices.single { it.layout === layout && y >= it.top && y < it.bottom }
        assertEquals(line.layoutOrigin, slice.origin)
    }

    private fun assertTextHit(chapter: EpubChapter, page: ReaderPage, line: ReaderLine, offset: Int) {
        val run = line.sourceRuns.single { offset in it.layoutStart until it.layoutEnd }
        val source = run.firstOffset + offset - run.layoutStart
        val box = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin).intersect(line.rect)
        assertTrue(!box.isEmpty)
        assertEquals(listOf(box), page.boundsForRange(source, source + 1))
        val index = ChapterCfiIndex(chapter)
        val hit = assertNotNull(page.hitTest(box.center, index))
        assertEquals(source, hit.offset)
        assertEquals(box, hit.rect)
        assertEquals(DocumentPoint(run.domPath, run.domStart + offset - run.layoutStart), hit.point)
        assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
    }

    private fun pages(chapter: EpubChapter, height: Int = 160): List<ReaderPage> = paginateChapter(
        chapter, styleChapter(chapter), 320, height, measurer, trimTextEdges = false,
    )

    private fun chapter(width: Int, css: String, vararg content: EpubNode, ancestorStyle: String? = null): EpubChapter {
        val path = "OPS/float-center.xhtml"
        val paragraph = EpubElement("p", emptyMap(), content.toList())
        val block = if (ancestorStyle == null) paragraph
        else EpubElement("div", mapOf("style" to ancestorStyle), listOf(paragraph))
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(
                EpubElement("body", emptyMap(), listOf(block)),
            )),
            listOf(EpubStyleSheet(path, "html, body, p { margin:0; padding:0 } " +
                "p { margin-left:40px; width:${width}px; font-family:monospace; font-size:18px; line-height:32px; $css } " +
                "img { width:22px; height:12px }")),
        )
    }

    private fun DrawScope.drawPublicLineBands(page: ReaderPage) {
        for (line in page.lines) {
            val row = line.textLayout.getLineForOffset(line.layoutStart)
            clipRect(
                left = -Float.MAX_VALUE,
                top = line.textLayout.getLineTop(row) + line.layoutOrigin.y,
                right = Float.MAX_VALUE,
                bottom = line.textLayout.getLineBottom(row) + line.layoutOrigin.y,
            ) { drawText(line.textLayout, topLeft = line.layoutOrigin) }
        }
    }

    private fun raster(page: ReaderPage, draw: DrawScope.() -> Unit): IntArray =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(Color.White)
                draw()
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data ->
                    ImageIO.read(ByteArrayInputStream(data.bytes)).getRGB(
                        0, 0, page.viewportWidth, page.viewportHeight, null, 0, page.viewportWidth,
                    )
                }
            }
        }
}
