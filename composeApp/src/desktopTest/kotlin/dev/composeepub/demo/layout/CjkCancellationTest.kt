package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.VerbatimTtsAnnotation
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 用真实 TLR 隔离 CJK 阶段；取消阈值由同输入的完整工作量推导。 */
class CjkCancellationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `同段多行重测在部分工作后取消且未取消结果严格等值`() = withFixture(2048, 240.6f) { css, lines, paragraph ->
        assertTrue(lines.size > 20)
        assertCancellable(css, lines, 240.6f, paragraph)
    }

    @Test
    fun `长行与大量ruby屏障的间隙检查可在内部取消`() = withFixture(512, 4096.6f) { css, lines, paragraph ->
        assertTrue(lines.first().line.layoutEnd - lines.first().line.layoutStart > 128)
        val style = RubyStyle(paragraph.styles.first().item, css.rubyPosition, css.rubyAlign, css.direction)
        val rubies = (0 until 512 step 2).map { InlineRuby(it, it + 1, "shan", style) }
        assertCancellable(css, lines, 4096.6f, paragraph.copy(rubies = rubies))
    }

    @Test
    fun `拉伸探针复用原文字串并保留混合注解顺序`() = withFixture(50, 240.6f) { css, lines, paragraph ->
        val measured = lines.first()
        val line = measured.line
        val input = line.textLayout.layoutInput
        val original = AnnotatedString.Builder(input.text.subSequence(line.layoutStart, line.layoutEnd)).apply {
            addLink(LinkAnnotation.Url("https://example.com/"), 1, 4)
            addStyle(SpanStyle(letterSpacing = .5.sp), 2, 5)
            addTtsAnnotation(VerbatimTtsAnnotation("语音"), 3, 6)
            addStringAnnotation("来源", "值", 4, 7)
            addStyle(ParagraphStyle(lineHeight = 24.sp), 0, length)
        }.toAnnotatedString()
        val natural = measurer.measure(original, input.style, softWrap = false, maxLines = 1, density = cssDensity)
        val target = natural.lineRect(0, 0f).width + 24f
        val source = measured.copy(line = line.copy(layoutStart = 0, layoutEnd = original.length, textLayout = natural))
        val aligned = CjkJustification(measurer).apply(listOf(source), css.copy(textAlignLast = CssTextAlign.Justify),
            target, paragraph).single().line
        val text = aligned.textLayout.layoutInput.text
        assertSame(original.text, text.text)
        assertTrue(aligned.spacing?.justifyGaps.orEmpty().isNotEmpty())
        assertTrue(aligned.rect.width > natural.lineRect(0, 0f).width)
        val preceding = annotationRanges(original)
        assertEquals(preceding, annotationRanges(text).take(preceding.size))
        assertEquals(line.firstCfi to line.endCfi, aligned.firstCfi to aligned.endCfi)
    }

    @Test
    fun `正式分页把取消贯通到CJK内部且不发布半成品`() {
        val text = "山河湖海".repeat(120)
        withEpubBook(progressBookEntries(listOf("<p>$text</p>"), baseCss + "p { text-align:justify }")) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            val left = chapter.copy(styleSheets = chapter.styleSheets + EpubStyleSheet(chapter.path, "p { text-align:left }"))
            var leftWork = 0
            paginateChapterWithCancellation(chapter, styleChapter(left),
                240, 100, measurer, checkCancellation = { leftWork++ })
            var work = 0
            var published = 0
            val cancellation = CancellationException("停止当前段落的CJK重测")
            val actual = assertFailsWith<CancellationException> {
                paginateChapterWithCancellation(chapter, styled, 240, 100, measurer,
                    checkCancellation = { if (++work > leftWork) throw cancellation },
                    onStablePages = { pages, _ -> published += pages.size })
            }
            assertSame(cancellation, actual)
            assertEquals(0, published)
        }
    }

    private fun assertCancellable(css: CssStyle, lines: List<MeasuredLine>, width: Float, paragraph: InlineParagraph) {
        val expected = CjkJustification(measurer).apply(lines, css, width, paragraph)
        var completeWork = 0
        val complete = CjkJustification(measurer, { completeWork++ }).apply(lines, css, width, paragraph)
        assertTrue(completeWork > lines.sumOf { it.line.layoutEnd - it.line.layoutStart })
        assertEquals(expected.map(::snapshot), complete.map(::snapshot))
        for (fraction in listOf(0.25, 0.5, 0.75)) {
            var partialWork = 0
            val cancellation = CancellationException("停止CJK剩余工作：$fraction")
            val actual = assertFailsWith<CancellationException> {
                CjkJustification(measurer, {
                    if (++partialWork >= completeWork * fraction) throw cancellation
                }).apply(lines, css, width, paragraph)
            }
            assertSame(cancellation, actual)
            assertTrue(partialWork in 1 until completeWork)
        }
    }

    private fun snapshot(measured: MeasuredLine): List<Any?> {
        val line = measured.line
        return listOf(measured.sourceText, measured.box, measured.images, measured.rubies,
            line.firstOffset, line.endOffset, line.firstCfi, line.endCfi, line.sourceRuns, line.sourceMarkers,
            line.rect, line.baseline, line.hardBreak, line.layoutStart, line.layoutEnd, line.layoutOrigin,
            line.textLayout.layoutInput, line.textLayout.size,
            (line.layoutStart until line.layoutEnd).map(line.textLayout::getBoundingBox))
    }

    private fun annotationRanges(text: AnnotatedString): List<AnnotatedString.Range<out AnnotatedString.Annotation>> = buildList {
        text.mapAnnotations { range ->
            add(range)
            range
        }
    }

    private fun withFixture(length: Int, width: Float, test: (CssStyle, List<MeasuredLine>, InlineParagraph) -> Unit) {
        withEpubBook(progressBookEntries(listOf("<p>${"山".repeat(length)}</p>"), baseCss)) { book ->
            val chapter = book.loadChapter(0)
            val p = checkNotNull(styleChapter(chapter).paragraph())
            val source = p.children.filterIsInstance<StyledText>().single()
            val paragraphs = ParagraphLayout(measurer, ChapterCfiIndex(chapter), { null })
            val inline = paragraphs.span(p.style, null)
            val content = InlineContent(0)
            content.addText(source.text, inline, p.style.whiteSpace, source.sourcePath)
            val paragraph = content.finish()
            val lines = paragraphs.measure(paragraph, p.style, FlowBox(0f, width, 200f, false))
            assertTrue(lines.size > 1)
            test(p.style.copy(textAlign = CssTextAlign.Justify), lines, paragraph)
        }
    }

    private fun StyledElement.paragraph(): StyledElement? =
        if (tag == "p") this else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.paragraph() }

    private val baseCss = "html,body,p { margin:0;padding:0 } p { font-size:18px;line-height:32px;text-align:left }"
}
