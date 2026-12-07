package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PageTurnContinuationGeometryTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `空页面与无行页面都使用整页条带`() {
        val size = Size(240f, 180f)
        val emptyPage = ReaderPage(
            spineIndex = 0,
            chapterPath = "EPUB/empty.xhtml",
            viewportWidth = 240,
            viewportHeight = 180,
            firstOffset = 0,
            endOffset = 0,
            sourceText = "",
            firstCfi = null,
            endCfi = null,
            lines = emptyList(),
            images = emptyList(),
            backgrounds = emptyList(),
            textSlices = emptyList(),
        )

        assertWholePage(emptyPage, size)
        val noPage = PageTurnContinuationGeometry.resolve(null, size, Offset.Zero, density = 1f)
        assertEquals(Rect(0f, 0f, size.width, size.height), noPage.parts.single().clip)
        assertViewportCoverage(noPage, size)
    }

    @Test
    fun `普通横排按行形成条带并在行间空白中线分割`() {
        val page = textPage(
            paragraphs("第一行正文", "第二行正文", "第三行正文"),
            "p { margin: 0 0 18px; line-height: 24px }",
        )
        val size = Size(480f, 360f)
        val origin = Offset(3f, 5f)
        val geometry = PageTurnContinuationGeometry.resolve(page, size, origin, density = 2f)

        assertFalse(geometry.vertical)
        assertTrue(geometry.parts.size >= 3)
        assertEquals(
            Rect(origin.x, origin.y, origin.x + page.viewportWidth * 2f, origin.y + page.viewportHeight * 2f),
            geometry.body,
        )
        val firstContentBounds = checkNotNull(page.lines.first().continuationBounds)
        assertEquals(firstContentBounds.top * 2f + origin.y, geometry.parts.first().bounds.top, 0.01f)
        assertEquals(firstContentBounds.bottom * 2f + origin.y, geometry.parts.first().bounds.bottom, 0.01f)
        for ((before, after) in geometry.parts.zipWithNext()) {
            val gapMidpoint = (before.bounds.bottom + after.bounds.top) / 2f
            assertEquals(gapMidpoint, before.clip.bottom, 0.01f)
            assertEquals(gapMidpoint, after.clip.top, 0.01f)
        }
        assertViewportCoverage(geometry, size)
    }

    @Test
    fun `同段落自动换行按内容字形边界分开条带`() {
        val page = textPage(
            paragraphs("这是一段足够长的普通中文正文，用于在同一个段落里面自动换成多行，并验证行高中的前导空白不会把多个行带合并为整段移动。"),
            "p { margin: 0; line-height: 32px }",
            width = 150,
            height = 220,
        )
        val wrappedLines = page.lines.filter { it.continuationBounds != null }
        assertTrue(wrappedLines.size >= 3)
        assertTrue(wrappedLines.zipWithNext().all { (first, second) -> first.rect.bottom == second.rect.top })
        assertTrue(wrappedLines.zipWithNext().all { (first, second) ->
            checkNotNull(first.continuationBounds).bottom < checkNotNull(second.continuationBounds).top
        })

        val size = Size(300f, 440f)
        val geometry = PageTurnContinuationGeometry.resolve(page, size, Offset.Zero, density = 2f)

        assertTrue(geometry.parts.size >= wrappedLines.size)
        assertViewportCoverage(geometry, size)
    }

    @Test
    fun `纯竖排按列形成竖条`() {
        val page = textPage(
            listOf(verticalParagraph("甲", "乙", "丙")),
            "p { margin: 0 } .vertical { writing-mode: vertical-rl; height: 80px; line-height: 20px }",
            width = 160,
            height = 160,
        )
        val size = Size(320f, 320f)
        val geometry = PageTurnContinuationGeometry.resolve(page, size, Offset.Zero, density = 2f)

        assertTrue(page.lines.all { it.writingMode == CssWritingMode.VerticalRl })
        assertTrue(geometry.vertical)
        assertTrue(geometry.parts.isNotEmpty())
        assertTrue(geometry.parts.all { it.clip.top == 0f && it.clip.bottom == size.height })
        for ((before, after) in geometry.parts.zipWithNext()) {
            val gapMidpoint = (before.bounds.right + after.bounds.left) / 2f
            assertEquals(gapMidpoint, before.clip.right, 0.01f)
            assertEquals(gapMidpoint, after.clip.left, 0.01f)
        }
        assertViewportCoverage(geometry, size)
    }

    @Test
    fun `背景图片与横竖混排均退化为整页`() {
        val plain = "p { margin: 0; line-height: 24px }"
        val backgroundPage = textPage(
            paragraphs("有背景的正文"),
            "$plain body { background-color: #ff0000 }",
        )
        val imageChapter = chapter("p { margin: 0; line-height: 24px }", listOf(
            EpubElement("p", emptyMap(), listOf(EpubText("图片正文"))),
            EpubElement("img", mapOf("src" to "image.png"), emptyList()),
        ))
        val imagePage = paginateChapter(
            imageChapter, styleChapter(imageChapter), 240, 180, measurer, trimTextEdges = false,
        ).first()
        val mixedPage = textPage(
            paragraphs("横排") + verticalParagraph("甲", "乙"),
            "p { margin: 0 0 12px; line-height: 24px } .vertical { writing-mode: vertical-rl; height: 60px }",
        )
        val size = Size(240f, 180f)

        assertTrue(backgroundPage.backgrounds.isNotEmpty() || backgroundPage.authorPageBackground != null)
        assertWholePage(backgroundPage, size)
        assertTrue(imagePage.images.isNotEmpty())
        assertWholePage(imagePage, size)
        assertTrue(mixedPage.lines.any { it.writingMode == CssWritingMode.HorizontalTb })
        assertTrue(mixedPage.lines.any { it.writingMode != CssWritingMode.HorizontalTb })
        assertWholePage(mixedPage, size)
    }

    @Test
    fun `进度端点正确且旧页条带先于目标条带推进`() {
        val horizontal = textPage(
            paragraphs("第一行", "第二行", "第三行"),
            "p { margin: 0 0 18px; line-height: 24px }",
        )
        val horizontalGeometry = PageTurnContinuationGeometry.resolve(
            horizontal, Size(240f, 180f), Offset.Zero, density = 1f,
        )
        val horizontalPart = horizontalGeometry.parts.first()
        assertEquals(0f, horizontalGeometry.progressFor(horizontalPart, 0f, outgoing = true, direction = 1f))
        assertEquals(1f, horizontalGeometry.progressFor(horizontalPart, 1f, outgoing = false, direction = 1f))
        assertTrue(
            horizontalGeometry.progressFor(horizontalPart, 0.08f, outgoing = true, direction = 1f) >
                horizontalGeometry.progressFor(horizontalPart, 0.08f, outgoing = false, direction = 1f),
        )

        val vertical = textPage(
            listOf(verticalParagraph("甲", "乙", "丙")),
            ".vertical { writing-mode: vertical-rl; height: 80px; line-height: 20px }",
            width = 160,
            height = 160,
        )
        val verticalGeometry = PageTurnContinuationGeometry.resolve(
            vertical, Size(160f, 160f), Offset.Zero, density = 1f,
        )
        val leftPart = verticalGeometry.parts.first()
        val rightPart = verticalGeometry.parts.last()
        assertEquals(0f, verticalGeometry.progressFor(leftPart, 0f, outgoing = true, direction = 1f))
        assertEquals(1f, verticalGeometry.progressFor(leftPart, 1f, outgoing = false, direction = 1f))
        assertTrue(
            verticalGeometry.progressFor(leftPart, 0.15f, outgoing = true, direction = 1f) >
                verticalGeometry.progressFor(leftPart, 0.15f, outgoing = false, direction = 1f),
        )
        assertTrue(
            verticalGeometry.progressFor(rightPart, 0.15f, outgoing = true, direction = -1f) >
                verticalGeometry.progressFor(rightPart, 0.15f, outgoing = false, direction = -1f),
        )
    }

    private fun assertWholePage(page: ReaderPage, size: Size) {
        val geometry = PageTurnContinuationGeometry.resolve(page, size, Offset.Zero, density = 1f)
        assertEquals(1, geometry.parts.size)
        assertEquals(Rect(0f, 0f, size.width, size.height), geometry.parts.single().clip)
        assertEquals(geometry.body, geometry.parts.single().bounds)
        assertViewportCoverage(geometry, size)
    }

    private fun assertViewportCoverage(geometry: PageTurnContinuationGeometry, size: Size) {
        val vertical = geometry.vertical
        var edge = 0f
        for (part in geometry.parts) {
            val start = if (vertical) part.clip.left else part.clip.top
            val end = if (vertical) part.clip.right else part.clip.bottom
            assertEquals(edge, start, 0.01f)
            assertTrue(end > start)
            val extent = if (vertical) size.width else size.height
            assertTrue(start >= 0f && end <= extent)
            assertTrue(part.clip.left >= 0f && part.clip.top >= 0f)
            assertTrue(part.clip.right <= size.width && part.clip.bottom <= size.height)
            assertTrue(part.bounds.width > 0f && part.bounds.height > 0f)
            assertTrue(
                part.bounds.left.isFinite() && part.bounds.top.isFinite() &&
                    part.bounds.right.isFinite() && part.bounds.bottom.isFinite(),
            )
            edge = end
        }
        assertEquals(if (vertical) size.width else size.height, edge, 0.01f)
    }

    private fun textPage(content: List<EpubNode>, css: String, width: Int = 240, height: Int = 180): ReaderPage {
        val chapter = chapter(css, content)
        return paginateChapter(chapter, styleChapter(chapter), width, height, measurer, trimTextEdges = false).first()
    }

    private fun paragraphs(vararg text: String): List<EpubNode> = text.map { value ->
        EpubElement("p", emptyMap(), listOf(EpubText(value)))
    }

    private fun verticalParagraph(vararg columns: String) = EpubElement(
        "p", mapOf("class" to "vertical"), buildList {
            for ((index, text) in columns.withIndex()) {
                add(EpubText(text))
                if (index < columns.lastIndex) add(EpubElement("br", emptyMap(), emptyList()))
            }
        },
    )

    private fun chapter(css: String, content: List<EpubNode>): EpubChapter {
        val path = "EPUB/continuation.xhtml"
        val body = EpubElement("body", emptyMap(), content)
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path, css)),
        )
    }
}
