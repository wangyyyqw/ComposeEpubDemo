package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EpubPublicationObjectMetricsTest {
    private val resolver = createFontFamilyResolver()
    private val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)

    @Test
    fun `真实图片占位符沿用公开文字回退且后字绘制命中选区CFI共用几何`() {
        val bytes = syntheticTrueTypeFont()
        val synthetic = FontFamily(Font("自带合成常规", bytes, FontWeight.Normal, FontStyle.Normal),
            Font("自带合成粗体", bytes, FontWeight.Bold, FontStyle.Normal))
        for (family in listOf(FontFamily.Default, FontFamily.Serif, FontFamily.SansSerif, FontFamily.Monospace, synthetic)) {
            for (weight in listOf(400, 700)) for (size in listOf(11f, 19.5f, 30f)) {
                inspectImage(family, size, weight, objectAdvance(family, size, weight))
            }
        }
    }

    private fun objectAdvance(family: FontFamily, size: Float, weight: Int): Float = measurer.measure(
        AnnotatedString("\uFFFC"), TextStyle(fontFamily = family, fontSize = size.sp, fontWeight = FontWeight(weight)),
        softWrap = false,
    ).getBoundingBox(0).width

    private fun inspectImage(family: FontFamily, size: Float, weight: Int, advance: Float) {
        val css = "html,body,p{margin:0;padding:0}p{font-size:${size}px;line-height:${size * 1.25f}px;" +
            "font-weight:$weight;writing-mode:vertical-rl;height:160px}"
        withEpubBook(progressBookEntries(listOf("<p>甲<img src='x.png' style='width:10px;height:12px'/>乙</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val bitmap = ImageBitmap(10, 12)
            val usage = mutableListOf<PreparedFlowUsage>()
            var reads = 0
            val page = paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 180, 200, measurer,
                fontFamilyFor = { family }, trimTextEdges = false, checkCancellation = {},
                onPreparedFlowUsage = { usage += it }, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { reads++; bitmap }).single()
            assertEquals("甲\uFFFC乙", page.sourceText)
            assertEquals(size * 2f + advance, page.lines.single().rect.height, .001f)
            val glyphs = page.lines.single().verticalGlyphs
            assertEquals(size + advance, glyphs.last().rect.top, .001f)
            val image = page.images.single()
            assertEquals(size, image.rect.top, .001f)
            assertEquals(12f, image.rect.height)
            assertEquals(1, reads)
            val cfi = ChapterCfiIndex(chapter)
            assertEquals(image.cfi, page.hitTest(image.rect.center, cfi)?.cfi)
            assertEquals(listOf(image.rect), page.boundsForRange(1, 2))
            val bounds = page.boundsForRange(2, 3).single()
            assertEquals(glyphs.last().rect, bounds)
            // 字符advance小于图片实际高时两框可重叠；选择图片左侧的可命中文字格。
            val textPoint = Offset((bounds.left + image.rect.left) / 2f, bounds.center.y)
            assertTrue(bounds.contains(textPoint) && !image.rect.contains(textPoint))
            assertEquals(2, page.hitTest(textPoint, cfi)?.offset)
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            val painted = paintDisplayBoxPage(page)
            val ink = (bounds.top.toInt() until bounds.bottom.toInt()).any { y ->
                (bounds.left.toInt() until bounds.right.toInt()).any { x -> painted.getRGB(x, y) != 0xffffffff.toInt() }
            }
            assertTrue(ink, "后字真实像素必须落在同一选择框")
            assertEquals(0, usage.last().queuedEvents)
            assertEquals(0L, usage.last().estimatedBytes)
        }
    }

    @Test
    fun `首图多图及跨图注音与后字共用正式绘制命中选区CFI几何`() {
        val family = FontFamily.Monospace
        val advance = objectAdvance(family, 16f, 400)
        for (prefix in listOf("", "甲")) {
            val body = "<p>$prefix<img src='a.png' style='width:8px;height:7px'/>" +
                "<ruby>乙<img src='b.png' style='width:10px;height:12px'/>丙<rt>注音</rt></ruby>" +
                "<ruby>丁<rt>末</rt></ruby>戊</p>"
            val css = "html,body,p{margin:0;padding:0}p{writing-mode:vertical-rl;font-size:16px;line-height:22px;height:180px}rt{font-size:8px}"
            withEpubBook(progressBookEntries(listOf(body), css)) { book ->
                val chapter = book.loadChapter(0)
                val page = paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 220, 240, measurer,
                    fontFamilyFor = { family }, trimTextEdges = false, checkCancellation = {},
                    layoutContract = ChapterLayoutContract.FrozenPublication,
                    imageFor = { ImageBitmap(10, 12) }).single()
                val line = page.lines.single()
                val cfi = ChapterCfiIndex(chapter)
                val start = prefix.length
                assertEquals(prefix + "\uFFFC乙\uFFFC丙丁戊", page.sourceText)
                assertEquals(listOf(start, start + 2), page.images.map { it.anchorOffset })
                assertEquals(listOf(7f, 12f), page.images.map { it.rect.height })
                assertEquals(listOf(start * 16f, start * 16f + advance + 16f), page.images.map { it.rect.top })
                assertEquals((start + 4) * 16f + advance * 2f, line.rect.height, .001f)
                val glyphs = line.verticalGlyphs
                for (ruby in line.verticalRubies) {
                    val bases = glyphs.filter { it.layoutStart >= ruby.baseStart && it.layoutEnd <= ruby.baseEnd }
                    assertEquals((bases.first().rect.top + bases.last().rect.bottom) / 2f,
                        (ruby.glyphs.first().rect.top + ruby.glyphs.last().rect.bottom) / 2f, .001f)
                }
                for (glyph in glyphs) {
                    val bounds = page.boundsForRange(glyph.layoutStart, glyph.layoutEnd).single()
                    assertEquals(glyph.rect, bounds)
                    val hit = assertNotNull(page.hitTest(bounds.center, cfi))
                    assertEquals(glyph.layoutStart, hit.offset)
                    assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
                }
                for (image in page.images) {
                    assertEquals(listOf(image.rect), page.boundsForRange(image.anchorOffset, image.anchorOffset + 1))
                    assertEquals(image.cfi, page.hitTest(image.rect.center, cfi)?.cfi)
                }
                val bitmap = paintDisplayBoxPage(page)
                assertTrue(line.verticalRubies.flatMap { it.glyphs }.all { ruby ->
                    (ruby.rect.top.toInt() until ruby.rect.bottom.toInt()).any { y ->
                        (ruby.rect.left.toInt() until ruby.rect.right.toInt()).any { x -> bitmap.getRGB(x, y) != 0xffffffff.toInt() }
                    }
                })
            }
        }
    }

    @Test
    fun `纯文字复用原列列表且图片投影复用TLR并不回写准备事件`() {
        for (image in listOf(false, true)) withEpubBook(progressBookEntries(listOf("<p>甲乙</p>"),
            "html,body,p{margin:0;padding:0}p{writing-mode:vertical-rl;font-size:16px;line-height:20px}")) { book ->
            val chapter = book.loadChapter(0)
            fun paragraph(node: StyledElement): StyledElement? = if (node.tag == "p") node else
                node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::paragraph)
            val node = assertNotNull(paragraph(styleChapter(chapter)))
            val layout = ParagraphLayout(measurer, ChapterCfiIndex(chapter), { null })
            val content = InlineContent(0)
            val raw = node.children.single() as StyledText
            content.addText("甲", layout.span(node.style, null), node.style.whiteSpace, raw.sourcePath)
            if (image) content.addImage(ResolvedImage("x.png", ImageBitmap(10, 12), Size(10f, 12f)),
                layout.span(node.style, null), raw.sourcePath)
            content.addText("乙", layout.span(node.style, null), node.style.whiteSpace, raw.sourcePath)
            val measured = layout.vertical(content.finish(), node.style, FlowBox(0f, 120f, 160f, false))
            val before = measured.initialColumns.map { it.line.rect to it.line.verticalGlyphs.map { glyph -> glyph.rect } }
            val projected = measured.publicationInitialColumns
            if (!image) assertSame(measured.initialColumns, projected)
            for ((source, target) in measured.initialColumns.zip(projected)) {
                assertSame(source.line.textLayout, target.line.textLayout)
                source.line.verticalGlyphs.zip(target.line.verticalGlyphs).forEach { (a, b) -> assertSame(a.layout, b.layout) }
            }
            assertEquals(before, measured.initialColumns.map { it.line.rect to it.line.verticalGlyphs.map { glyph -> glyph.rect } })
            assertEquals(projected.map { it.line.rect }, measured.publicationInitialColumns.map { it.line.rect })
        }
    }
}
