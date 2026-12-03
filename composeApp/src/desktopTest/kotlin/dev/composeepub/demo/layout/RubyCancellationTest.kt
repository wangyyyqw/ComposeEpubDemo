package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 真实 TLR 隔离注音后处理阶段；工作量阈值来自同输入，不依赖耗时或私有精确检查次数。 */
class RubyCancellationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `同段大量ruby处理中取消直接退出且不继续后续自然框测量`() = withFixture(80, 1) { fixture ->
        var completeWork = 0
        val complete = HorizontalRubyLayout(measurer, fixture.metrics { completeWork++ })
            .apply(fixture.paragraph, fixture.lines, fixture.lines, fixture.css.writingMode)
        assertEquals(80, complete.sumOf { it.rubies.size })

        var partialWork = 0
        val cancellation = CancellationException("停止同段剩余注音")
        val actual = assertFailsWith<CancellationException> {
            HorizontalRubyLayout(measurer, fixture.metrics { partialWork++ }, {
                if (partialWork >= completeWork / 2) throw cancellation
            }).apply(fixture.paragraph, fixture.lines, fixture.lines, fixture.css.writingMode)
        }
        assertSame(cancellation, actual)
        assertTrue(partialWork in 1 until completeWork)
    }

    @Test
    fun `超长基文在注音字符框遍历中取消而无需等注音测量完成`() = withFixture(1, 512) { fixture ->
        var naturalFrameEntered = false
        var boundsWork = 0
        val cancellation = CancellationException("停止基文字符框遍历")
        val actual = assertFailsWith<CancellationException> {
            HorizontalRubyLayout(measurer, fixture.metrics { naturalFrameEntered = true }, {
                if (naturalFrameEntered && ++boundsWork >= fixture.paragraph.text.length / 2) throw cancellation
            }).apply(fixture.paragraph, fixture.lines, fixture.lines, fixture.css.writingMode)
        }
        assertSame(cancellation, actual)
        assertTrue(boundsWork in 1 until fixture.paragraph.text.length)
    }

    @Test
    fun `原段落长行的真实字符框循环也可中途取消`() = withFixture(1, 512) { fixture ->
        val line = fixture.lines.single().line
        var boundsWork = 0
        val cancellation = CancellationException("停止正文字符框遍历")
        val actual = assertFailsWith<CancellationException> {
            line.textLayout.lineRect(0, 0f) {
                if (++boundsWork >= fixture.paragraph.text.length / 2) throw cancellation
            }
        }
        assertSame(cancellation, actual)
        assertTrue(boundsWork in 1 until fixture.paragraph.text.length)
    }

    private fun withFixture(count: Int, baseLength: Int, test: (Fixture) -> Unit) {
        val body = "<p>" + (0 until count).joinToString("") { "<ruby>${"山".repeat(baseLength)}<rt>note$it</rt></ruby>" } + "</p>"
        val css = "html,body,p { margin:0;padding:0 } p { font-size:20px;line-height:32px;white-space:nowrap }"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val p = checkNotNull(styleChapter(chapter).paragraph())
            val paragraphs = ParagraphLayout(measurer, ChapterCfiIndex(chapter), { null })
            val content = InlineContent(0)
            for (ruby in p.children.filterIsInstance<StyledElement>()) {
                val base = ruby.children.filterIsInstance<StyledText>().single()
                val rt = ruby.children.filterIsInstance<StyledElement>().single()
                content.openRuby()
                content.addText(base.text, paragraphs.span(ruby.style, null), ruby.style.whiteSpace, base.sourcePath)
                content.captureRubyText(rt.children.filterIsInstance<StyledText>().single().text, RubyStyle(
                    paragraphs.span(rt.style, null), rt.style.rubyPosition, rt.style.rubyAlign, rt.style.direction,
                ))
                content.closeRuby()
            }
            val paragraph = content.finish()
            val lines = paragraphs.measure(paragraph.copy(rubies = emptyList()), p.style, FlowBox(0f, 240f, 200f, false))
            assertEquals(1, lines.size)
            test(Fixture(paragraph, p.style, lines))
        }
    }

    private fun StyledElement.paragraph(): StyledElement? =
        if (tag == "p") this else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.paragraph() }

    private inner class Fixture(val paragraph: InlineParagraph, val css: CssStyle, val lines: List<MeasuredLine>) {
        fun metrics(checkCancellation: () -> Unit) =
            TextLineMetrics(measurer, lines.single().line.textLayout, css, false, checkCancellation)
    }
}
