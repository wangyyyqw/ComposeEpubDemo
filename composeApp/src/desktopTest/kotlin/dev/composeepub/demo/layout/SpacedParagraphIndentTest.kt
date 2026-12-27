package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextIndent
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextSpacingTrim
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 同字节书内字体经正式分页验证缩进；续片沿用实际 measureFrom 入口。 */
class SpacedParagraphIndentTest {
    @Test
    fun `正超界缩进与宽减一的正式最终TLR一致`() {
        assertClamped(200, 99)
    }

    @Test
    fun `负超界缩进与负宽度的正式最终TLR一致`() {
        assertClamped(-200, -100)
    }

    @Test
    fun `nowrap不施加首行缩进且保留完整最终TLR`() {
        val actual = pages(200, "white-space:nowrap")
        val expected = pages(0, "white-space:nowrap")
        assertEquals(1, actual.size)
        assertSameLines(expected, actual)
        assertEquals(0f, actual.single().rect.left, .01f)
        assertEquals(actual.single().rect.width, actual.single().textLayout.spacingWidth(), .01f)
    }

    @Test
    fun `浮动续片取消缩进而硬换行仍恢复spaceFirst首行资格`() {
        withFixture("甲（乙丙丁<br/>（戊己庚", "text-indent:200px;text-spacing-trim:space-first") { fixture ->
            val lines = fixture.layout.measureFrom(fixture.inline, fixture.p.style, FlowBox(0f, 100f, 400f, false), 1)
            assertEquals(2, lines.size)
            assertTrue(lines.all { it.line.spacing != null })
            assertEquals(0f, lines[0].line.rect.left, .01f)
            assertEquals(0f, lines[1].line.rect.left, .01f)
            assertEquals(10f, assertNotNull(lines[0].line.spacing).startTrim, .01f)
            assertEquals(0f, assertNotNull(lines[1].line.spacing).startTrim, .01f)
            assertEquals(70f, lines[0].line.textLayout.spacingWidth(), .05f)
            assertEquals(80f, lines[1].line.textLayout.spacingWidth(), .05f)
        }
    }

    @Test
    fun `无限宽重排取消缩进且保留真实字形宽度`() {
        withFixture("甲，乙", "text-indent:200px") { fixture ->
            val span = fixture.layout.span(fixture.p.style, null).span
            val text = AnnotatedString("甲，乙")
            val nativeStyle = TextStyle(fontSize = 20.sp, fontFamily = span.fontFamily,
                textIndent = TextIndent(200.sp, 0.sp))
            val baseline = fixture.measurer.measure(text, nativeStyle, overflow = TextOverflow.Visible,
                softWrap = true, density = cssDensity)
            val spacingStyle = SpacingStyle(fixture.p.style, span.copy(fontSize = 20.sp), 0f)
            val plan = PunctuationSpacing(text.text, { spacingStyle }, metricsOf = { char, style ->
                PunctuationFontMetrics.measure(char, style, advanceOf = { candidate ->
                    fixture.measurer.measure(AnnotatedString(char), TextStyle(fontSize = 20.sp,
                        fontFamily = candidate.fontFamily, fontFeatureSettings = candidate.fontFeatureSettings),
                        softWrap = false, density = cssDensity).spacingWidth()
                })
            })
            val lines = assertNotNull(SpacedParagraph(SpacedParagraphInput(text, baseline.layoutInput,
                Float.POSITIVE_INFINITY, true, emptyMap()), plan, fixture.measurer, {}).lines(baseline))
            val line = lines.single()
            assertEquals(0f, line.indent)
            assertEquals(56f, line.width, .05f)
            assertEquals(line.layout.spacingWidth(), line.width)
        }
    }

    @Test
    fun `同章相同标点短行只塑形一次而改变宽度重新断行`() {
        withFixture("甲，乙丙丁戊。己庚辛", "text-indent:0") { fixture ->
            fun lines(width: Float) = fixture.layout.measure(fixture.inline, fixture.p.style, FlowBox(0f, width, 400f, false))
            val a = lines(100f)
            val b = lines(100f)
            assertTrue(a.first().line.spacing != null)
            assertTrue(a.first().line.textLayout.multiParagraph === b.first().line.textLayout.multiParagraph)
            assertTrue(lines(60f).size > a.size)
        }
    }

    @Test
    fun `末行对齐复用相同自然排版并区分限宽和原显示串`() {
        withFixture("甲，乙", "white-space:nowrap") { fixture ->
            val measured = fixture.layout.measure(fixture.inline, fixture.p.style, FlowBox(0f, 100f, 400f, false)).single()
            val line = measured.line
            assertNotNull(line.spacing)
            val css = fixture.p.style.copy(textAlignLast = CssTextAlign.Left)
            val justification = CjkJustification(fixture.measurer)
            fun align(source: ReaderLine) = justification.apply(listOf(measured.copy(line = source)),
                css, 100f, fixture.inline).single().line

            val reused = align(line)
            assertSame(line.textLayout, reused.textLayout)
            val sameDisplay = align(line.copy(originalDisplayText = line.textLayout.layoutInput.text))
            assertSame(line.textLayout, sameDisplay.textLayout)

            val annotated = AnnotatedString.Builder(line.textLayout.layoutInput.text.text).apply {
                addStyle(SpanStyle(letterSpacing = 1.sp), 0, length)
            }.toAnnotatedString()
            val changedAnnotations = align(line.copy(originalDisplayText = annotated))
            assertNotSame(line.textLayout, changedAnnotations.textLayout)
            assertEquals(annotated, changedAnnotations.textLayout.layoutInput.text)

            val input = line.textLayout.layoutInput
            val bounded = fixture.measurer.measure(input.text, input.style, overflow = input.overflow,
                softWrap = false, maxLines = 1, constraints = Constraints(maxWidth = 100), density = input.density)
            val remeasured = align(line.copy(textLayout = bounded))
            assertNotSame(bounded, remeasured.textLayout)
            assertEquals(reused.rect, remeasured.rect)
            assertEquals(reused.firstCfi to reused.endCfi, remeasured.firstCfi to remeasured.endCfi)

            val original = AnnotatedString("甲，丙")
            val restored = align(line.copy(originalDisplayText = original))
            assertNotSame(line.textLayout, restored.textLayout)
            assertEquals(original, restored.textLayout.layoutInput.text)
        }
    }

    @Test
    fun `单行测量复用显示串与样式而忽略段落文字和宽度`() {
        withFixture("甲，乙", "white-space:nowrap") { fixture ->
            val input = fixture.pages.single().lines.single().textLayout.layoutInput
            val display = input.text
            val justification = CjkJustification(fixture.measurer)
            val first = justification.measureLine(display, input)
            val differentParagraph = input.copy(text = AnnotatedString("另一段落输入"))
            assertSame(first, justification.measureLine(display, differentParagraph))
            val differentWidth = input.copy(constraints = Constraints(maxWidth = 80))
            assertSame(first, justification.measureLine(display, differentWidth))
            val differentSize = input.copy(style = input.style.copy(fontSize = 21.sp))
            assertNotSame(first, justification.measureLine(display, differentSize))
        }
    }

    @Test
    fun `单脚注短行共享塑形并保留各自图片位置与原文命中`() {
        val parts = listOf(Triple("first", 12, "top"), Triple("second", 12, "bottom"), Triple("wider", 18, "top"))
        val body = parts.joinToString("</p><p>") { (name, width, alignment) ->
            "甲，乙<sup><a href='#tip'><img src='$name.png' " +
                "style='width:${width}px;height:10px;vertical-align:$alignment'/></a></sup>"
        }
        withFixture(body, "white-space:nowrap") { fixture ->
            val page = fixture.pages.single()
            val (first, second, wider) = page.lines.map { line ->
                assertNotNull(line.spacing)
                line.textLayout
            }
            assertEquals(first.layoutInput.text, wider.layoutInput.text)
            assertSame(first.multiParagraph, second.multiParagraph)
            assertEquals(first.placeholderRects, second.placeholderRects)
            assertNotSame(first.multiParagraph, wider.multiParagraph)
            assertEquals(12f, assertNotNull(first.placeholderRects.single()).width)
            assertEquals(18f, assertNotNull(wider.placeholderRects.single()).width)
            val relativeTops = page.images.zip(page.lines).map { (image, line) -> image.rect.top - line.baseline }
            assertNotEquals(relativeTops[0], relativeTops[1])
            assertEquals(listOf("first.png", "second.png", "wider.png"), page.images.map { it.resourcePath?.substringAfterLast('/') })
            assertEquals(3, page.images.map { it.cfi }.toSet().size)
            page.images.forEach { image ->
                assertEquals(assertNotNull(image.cfi), page.hitTest(image.contentRect.center, fixture.index)?.cfi)
            }
        }
    }

    @Test
    fun `标点扩边反复试宽仍按各段宽度分行并保留脚注占位和来源`() {
        val body = "甲乙丙，丁戊<sup><a href='#tip'><img src='note.png' style='width:12px;height:10px'/></a></sup>。己庚辛"
        withFixture("$body</p><p style='width:126px;text-align:right'>$body", "width:74px") { fixture ->
            val page = fixture.pages.single()
            val depth = assertNotNull(fixture.p.sourcePath).size
            val blocks = page.lines.groupBy { line ->
                assertNotNull(fixture.index.resolve(assertNotNull(line.firstCfi))).sourcePath.take(depth)
            }.values.toList()
            assertEquals(2, blocks.size)
            assertTrue(blocks[0].first().layoutEnd < blocks[1].first().layoutEnd)
            assertTrue(blocks[1].any { it.layoutOrigin.x > 0f })
            for (lines in blocks) {
                assertTrue(lines.all { it.spacing != null })
                for (line in lines) {
                    val bounds = line.textLayout.lineRect(0, line.layoutOrigin.x, {}, trimWhitespace = false, usePlaceholders = true)
                    assertEquals(bounds.left.toRawBits(), line.rect.left.toRawBits())
                    assertEquals(bounds.right.toRawBits(), line.rect.right.toRawBits())
                }
                assertEquals("甲乙丙，丁戊\uFFFC。己庚辛", lines.joinToString("") { line ->
                    line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)
                })
                val layout = lines.single { it.textLayout.layoutInput.placeholders.isNotEmpty() }.textLayout
                val slot = layout.layoutInput.placeholders.single()
                assertEquals('\uFFFC', layout.layoutInput.text[slot.start])
                assertEquals(12f, assertNotNull(layout.placeholderRects.single()).width, .01f)
            }
            assertEquals(2, page.images.map { it.cfi }.toSet().size)
            page.images.forEach { image ->
                assertEquals(assertNotNull(image.cfi), page.hitTest(image.contentRect.center, fixture.index)?.cfi)
            }
        }
    }

    @Test
    fun `最大行尾回收量只扫描一次段内样式`() {
        var reads = 0
        val style = SpacingStyle(CssStyle(textSpacingTrim = CssTextSpacingTrim.TrimAll), SpanStyle(fontSize = 20.sp), 0f)
        val plan = PunctuationSpacing("甲，乙。", { reads++; style },
            metricsOf = { _, _ -> PunctuationMetrics(20f, 10f, true) })
        assertEquals(4f, plan.maxEndReduction, .01f)
        val first = reads
        repeat(100) { assertEquals(4f, plan.maxEndReduction, .01f) }
        assertEquals(first, reads)
    }

    @Test
    fun `默认相邻压缩只解析成对标点的样式`() {
        val reads = mutableSetOf<Int>()
        val style = SpacingStyle(CssStyle(), SpanStyle(fontSize = 20.sp), 0f)
        val plan = PunctuationSpacing("甲，乙（丙。」丁", { offset ->
            reads += offset
            style
        }, metricsOf = { _, _ -> PunctuationMetrics(20f, 10f, true) }, mayTrimIsolated = false)
        assertFalse(plan.hasEdgeAdjustments)
        assertFalse(plan.canTrimEnd(1))
        assertEquals(0f, plan.maxEndReduction)
        val edges = SpacingEdges(firstLine = true, trimEnd = true)
        assertTrue(plan.range(3, 6, edges).glyphs.isEmpty())
        val pair = plan.range(0, 8, edges).glyphs.getValue(5)
        assertEquals(10f, pair.reduction)
        assertEquals(setOf(5, 6), reads)
    }

    @Test
    fun `默认段落保留行内单字压缩覆盖`() {
        withFixture("甲<span style='text-spacing-trim:trim-all'>，</span>乙。", "text-spacing-trim:trim-adjacent") { fixture ->
            val spacing = assertNotNull(fixture.pages.single().lines.single().spacing)
            assertEquals(setOf(1), spacing.glyphs.keys)
            assertEquals(4f, spacing.glyphs.getValue(1).reduction, .01f)
        }
    }

    @Test
    fun `默认孤立标点仅在占位屏障需要时扫描字簇`() {
        var clusterReads = 0
        val style = SpacingStyle(CssStyle(), SpanStyle(fontSize = 20.sp), 0f)
        fun plan(barriers: Set<Int>) = PunctuationSpacing("甲，乙", { style }, barriers,
            metricsOf = { _, _ -> error("孤立标点不测字形") },
            clusterEndsProvider = {
                clusterReads++
                listOf(1, 2, 3)
            }, mayTrimIsolated = false)
        val edges = SpacingEdges(firstLine = true, trimEnd = true)
        assertTrue(plan(emptySet()).range(0, 3, edges).lockedGaps.isEmpty())
        assertEquals(0, clusterReads)
        assertEquals(setOf(1), plan(setOf(2)).range(0, 3, edges).lockedGaps)
        assertEquals(1, clusterReads)
    }

    private fun assertClamped(actualIndent: Int, expectedIndent: Int) {
        val actual = pages(actualIndent)
        val expected = pages(expectedIndent)
        assertTrue(actual.size > 1)
        assertSameLines(expected, actual)
        assertEquals(expectedIndent.toFloat(), actual.first().rect.left, .01f)
        assertEquals(0f, actual[1].rect.left, .01f)
        assertTrue(actual.all { it.spacing != null })
    }

    private fun assertSameLines(expected: List<ReaderLine>, actual: List<ReaderLine>) {
        assertEquals(expected.map { it.firstOffset to it.endOffset }, actual.map { it.firstOffset to it.endOffset })
        for ((before, after) in expected.zip(actual)) {
            assertEquals(before.rect.left, after.rect.left, .01f)
            assertEquals(before.textLayout.spacingWidth(), after.textLayout.spacingWidth(), .01f)
            assertEquals(before.textLayout.layoutInput.text.text, after.textLayout.layoutInput.text.text)
        }
    }

    private fun pages(indent: Int, extra: String = ""): List<ReaderLine> {
        var result = emptyList<ReaderLine>()
        withFixture("甲乙丙！丁戊己？庚辛壬。".repeat(3), "text-indent:${indent}px;$extra") {
            result = it.pages.flatMap(ReaderPage::lines)
        }
        return result
    }

    private data class Fixture(val p: StyledElement, val inline: InlineParagraph, val layout: ParagraphLayout,
        val measurer: TextMeasurer, val pages: List<ReaderPage>, val index: ChapterCfiIndex)

    private fun withFixture(body: String, css: String, test: (Fixture) -> Unit) {
        val directory = checkNotNull(System.getenv("EPUB_READER_FONTS_DIR")) { "需要固定离线 Moyu 字体目录" }
        val bytes = File(directory, "MoyuSerif-Regular.otf").readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("31769352272eb94d5544821db34c933850eb37f534fe708c1912ff2335bf5ec8", digest)
        val reset = "@font-face{font-family:IndentMoyu;src:url(indent.otf)}" +
            "html,body,p{margin:0;padding:0}body{font:20px/32px IndentMoyu}" +
            "p{width:100px;text-align:left;text-autospace:none;text-spacing-trim:trim-all;hyphens:none;$css}"
        val entries = (progressBookEntries(listOf("<p>$body</p>"), reset) + ("OPS/indent.otf" to bytes)).toMutableMap()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='indent-font' href='indent.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val platform = desktopReaderFontPlatform()
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                fun paragraph(node: StyledElement): StyledElement? = if (node.tag == "p") node else
                    node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::paragraph)
                val p = assertNotNull(paragraph(styled.root))
                val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
                val index = ChapterCfiIndex(chapter)
                val layout = ParagraphLayout(measurer, index, lease.resolve)
                val content = InlineContent(0)
                content.setParagraphStyle(p.style, 100f)
                for (child in p.children) when (child) {
                    is StyledText -> content.addText(child.text, layout.span(p.style, null), p.style.whiteSpace, child.sourcePath)
                    is StyledElement -> if (child.tag == "br") content.addBreak(layout.span(p.style, null), child.sourcePath)
                }
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, 260, 1400, measurer,
                    fontFamilyFor = lease.resolve, trimTextEdges = false, checkCancellation = {},
                    layoutContract = ChapterLayoutContract.FrozenPublication)
                assertTrue(lease.resolutions.any { it.loaded.any { name -> name.equals("IndentMoyu", true) } })
                test(Fixture(p, content.finish(), layout, measurer, pages, index))
            } finally { lease.close(); fonts.close() }
        }
    }
}
