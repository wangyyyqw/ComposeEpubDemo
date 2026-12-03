package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式分页中的最终 TLR 必须同时解释行框、绘制切片、来源与命中。 */
class CjkJustificationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val prose = "清晨的雾还没有散，石阶从村口一直铺到半山，像一条被谁轻轻放下的灰带子。"

    @Test
    fun `正负首行缩进和续行填满小数版心而段末不拉伸`() {
        for (indent in listOf(36, -20)) {
            val text = prose.repeat(2)
            val chapter = chapter("text-indent: ${indent}px", EpubText(text))
            val page = pages(chapter).single()
            val reference = pages(chapter("text-align: left; text-indent: ${indent}px", EpubText(text))).single()
            val lines = page.lines
            assertTrue(lines.size >= 3)
            assertEquals(40f + indent, lines.first().rect.left, 0.001f)
            assertEquals(40f, lines[1].rect.left, 0.001f)
            lines.dropLast(1).forEach { line ->
                assertEquals(280.6f, line.rect.right, 0.001f)
                assertEquals(0, line.layoutStart)
                assertEquals(1, line.textLayout.lineCount)
                assertFinalLayout(page, line)
                assertHit(page, line, chapter, line.layoutStart)
                assertHit(page, line, chapter, line.layoutEnd - 1)
            }
            assertTrue(lines.last().rect.right < 280.6f)
            assertEquals(reference.lines.last().rect.width, lines.last().rect.width, 0.001f)
            assertUnchangedSource(listOf(reference), listOf(page), text)
        }
    }

    @Test
    fun `全角标点间隙使用最终字距而末字之后没有新增跨度`() {
        val page = pages(chapter("", EpubText(prose.repeat(2)))).single()
        val line = page.lines.first { row ->
            row !== page.lines.last() && row.textLayout.layoutInput.text.text.contains('，')
        }
        val input = line.textLayout.layoutInput.text
        val spacing = input.spanStyles.filter { it.item.letterSpacing.value > 0f }
        assertEquals(input.length - 1, spacing.size)
        assertEquals((0 until input.length - 1).toList(), spacing.map { it.start })
        assertTrue(spacing.all { it.end == it.start + 1 })
        assertTrue(spacing.all { it.item.letterSpacing == spacing.first().item.letterSpacing })
        assertFinalLayout(page, line)
    }

    @Test
    fun `硬换行及段末保持原生宽度和原文换行`() {
        val text = "$prose\n山路。"
        val actual = pages(chapter("white-space: pre-wrap", EpubText(text))).single()
        val reference = pages(chapter("white-space: pre-wrap; text-align: left", EpubText(text))).single()
        val hard = actual.lines.single(ReaderLine::hardBreak)
        val oldHard = reference.lines.single(ReaderLine::hardBreak)
        assertEquals(oldHard.rect.width, hard.rect.width, 0.001f)
        assertEquals(reference.lines.last().rect.width, actual.lines.last().rect.width, 0.001f)
        assertEquals(text, hard.textLayout.layoutInput.text.text)
        assertUnchangedSource(listOf(reference), listOf(actual), text)
    }

    @Test
    fun `代理对混合脚本及复杂跨度保留原生排版`() {
        val cases = listOf(
            listOf(EpubText("山😀$prose$prose")),
            listOf(EpubText("山䷀$prose$prose")),
            listOf(EpubText("山ABC$prose$prose")),
            listOf(EpubText("清晨"), EpubElement("em", emptyMap(), listOf(EpubText("的雾"))), EpubText(prose.repeat(2))),
        )
        for (content in cases) {
            val chapter = chapter("", *content.toTypedArray())
            val page = pages(chapter).single()
            val first = page.lines.first()
            val text = content.joinToString("") { if (it is EpubText) it.text else "的雾" }
            assertEquals(text, first.textLayout.layoutInput.text.text)
            assertTrue(first.textLayout.lineCount > 1)
            assertFinalLayout(page, first)
            assertEquals(text, page.sourceText)
            assertNotNull(first.firstCfi)
        }
        val emojiChapter = chapter("", EpubText("山😀$prose$prose"))
        val emojiPage = pages(emojiChapter).single()
        val emoji = emojiPage.boundsForRange(1, 3).single()
        assertEquals(listOf(emoji), emojiPage.boundsForRange(2, 3))
        assertEquals(1, assertNotNull(emojiPage.hitTest(emoji.center, ChapterCfiIndex(emojiChapter))).offset)
    }

    @Test
    fun `RTL和作者字距不进入新增CJK快路径`() {
        for (css in listOf("direction: rtl", "letter-spacing: 1px", "font-style: italic")) {
            val page = pages(chapter(css, EpubText(prose.repeat(2)))).single()
            val layout = page.lines.first().textLayout
            assertTrue(layout.lineCount > 1)
            page.lines.forEach { assertSame(layout, it.textLayout) }
        }
    }

    @Test
    fun `跨页保留原LineBox自然基线原文区间与CFI`() {
        val text = prose.repeat(6)
        val chapter = chapter("text-indent: 36px; font-size: 18.4px; line-height: normal", EpubText(text))
        val reference = pages(chapter("text-align: left; text-indent: 36px; font-size: 18.4px; line-height: normal",
            EpubText(text)), 90)
        val actual = pages(chapter, 90)
        assertTrue(actual.size > 1)
        assertUnchangedSource(reference, actual, text)
        actual.forEach { page -> page.lines.forEach { assertFinalLayout(page, it) } }
    }

    private fun assertFinalLayout(page: ReaderPage, line: ReaderLine) {
        val row = line.textLayout.getLineForOffset(line.layoutStart)
        val end = line.textLayout.getLineEnd(row, visibleEnd = true)
        val boxes = (line.layoutStart until end).map { offset ->
            line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
        }.filter { it.width > 0f }
        assertEquals(boxes.minOf(Rect::left), line.rect.left, 0.001f)
        assertEquals(boxes.maxOf(Rect::right), line.rect.right, 0.001f)
        assertTrue(page.textSlices.any { it.layout === line.textLayout && it.origin == line.layoutOrigin })
        assertEquals(line.baseline, line.textLayout.getLineBaseline(row) + line.layoutOrigin.y, 0.001f)
    }

    private fun assertHit(page: ReaderPage, line: ReaderLine, chapter: EpubChapter, offset: Int) {
        val run = line.sourceRuns.single { offset in it.layoutStart until it.layoutEnd }
        val source = run.firstOffset + offset - run.layoutStart
        val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin).intersect(line.rect)
        assertEquals(listOf(bounds), page.boundsForRange(source, source + 1))
        val hit = assertNotNull(page.hitTest(bounds.center, ChapterCfiIndex(chapter)))
        assertEquals(source, hit.offset)
        assertEquals(bounds, hit.rect)
        assertNotNull(hit.cfi)
    }

    private fun assertUnchangedSource(expected: List<ReaderPage>, actual: List<ReaderPage>, text: String) {
        assertEquals(text, actual.joinToString("") { it.sourceText })
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (old, page) ->
            assertEquals(old.firstOffset to old.endOffset, page.firstOffset to page.endOffset)
            assertEquals(old.firstCfi to old.endCfi, page.firstCfi to page.endCfi)
            assertEquals(old.lines.size, page.lines.size)
            old.lines.zip(page.lines).forEach { (before, after) ->
                assertEquals(
                    before.textLayout.layoutInput.text.text.substring(before.layoutStart, before.layoutEnd),
                    after.textLayout.layoutInput.text.text.substring(after.layoutStart, after.layoutEnd),
                )
                assertEquals(before.firstOffset to before.endOffset, after.firstOffset to after.endOffset)
                assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi)
                assertEquals(before.hardBreak, after.hardBreak)
                assertEquals(before.rect.height, after.rect.height, 0.001f)
                assertEquals(before.baseline, after.baseline, 0.001f)
            }
        }
        actual.zipWithNext().forEach { (first, next) -> assertEquals(first.endOffset, next.firstOffset) }
    }

    private fun pages(chapter: EpubChapter, height: Int = 400) = paginateChapter(
        chapter, styleChapter(chapter, baseLineHeight = null), 320, height, measurer, trimTextEdges = false,
    )

    private fun chapter(css: String, vararg content: EpubNode): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), content.toList())
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path,
            "html, body, p { margin: 0; padding: 0 } p { margin-left: 40px; width: 240.6px; font-family: serif; " +
                "font-size: 18px; line-height: 32px; text-align: justify; $css }")))
    }
}
