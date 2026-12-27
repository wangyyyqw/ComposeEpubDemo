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
import kotlin.test.assertTrue

/** 只检验真实混合跨度和全角空格，不改变原断点或来源。 */
class HeterogeneousCjkJustificationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val prose = "普通链接与正文在山间石阶前后映晨光，尾段AVATAR!00,01 office继续。"

    @Test
    fun `颜色装饰和字体族混合保留原跨度并填满小数宽度`() {
        val content = mixed()
        val actual = pages(chapter("", content))
        val reference = pages(chapter("text-align:left", content))
        val line = actual.first().lines.first()
        assertTrue(display(line).contains('\u3000'))
        assertEquals(1, line.textLayout.lineCount)
        assertEquals(319.6f, line.rect.width, .001f)
        val old = reference.first().lines.first()
        val original = old.textLayout.layoutInput.text.subSequence(old.layoutStart, old.layoutEnd)
        val final = line.textLayout.layoutInput.text
        assertEquals(original.text, final.text)
        assertEquals(original.spanStyles, final.spanStyles.take(original.spanStyles.size))
        assertTrue(original.spanStyles.map { it.item.color }.distinct().size > 1)
        assertTrue(original.spanStyles.map { it.item.textDecoration }.distinct().size > 1)
        assertTrue(original.spanStyles.map { it.item.fontFamily }.distinct().size > 1)
        assertSource(reference, actual)
        assertGeometry(actual, chapter("", content))
    }

    @Test
    fun `混合跨度全角空格跨页保留原文别名CFI和真实命中`() {
        val content = listOf(span("color:#8b4327;text-decoration:underline", "普通链接 "),
            span("font-family:sans-serif", "   \u3000"), span("color:#264d80", prose.repeat(5)))
        val chapter = chapter("", content)
        val actual = pages(chapter, 100)
        val reference = pages(chapter("text-align:left", content), 100)
        assertTrue(actual.size > 2)
        assertTrue(actual.flatMap { it.lines }.flatMap { it.sourceRuns }.any { it.aliases.isNotEmpty() })
        assertSource(reference, actual)
        assertGeometry(actual, chapter)
    }

    @Test
    fun `混合跨度末行和硬换行不拉伸也不改变原换行`() {
        val content = listOf(span("color:#8b4327;text-decoration:underline", prose.repeat(2) + "\n"),
            span("font-family:sans-serif", "尾\u3000项"))
        val actual = pages(chapter("white-space:pre-wrap", content))
        val reference = pages(chapter("white-space:pre-wrap;text-align:left", content))
        val rows = actual.flatMap { it.lines }
        val old = reference.flatMap { it.lines }
        assertTrue(rows.any { it.hardBreak })
        rows.forEachIndexed { index, line ->
            if (line.hardBreak || index == rows.lastIndex) {
                assertEquals(old[index].rect.width, line.rect.width, .001f)
                assertTrue(line.textLayout.layoutInput.text.spanStyles.none { it.item.letterSpacing.value > 0f })
            }
        }
        assertSource(reference, actual)
    }

    @Test
    fun `混合跨度仍锁住ruby内部两侧和ASCII连续词内部`() {
        val ruby = EpubElement("ruby", emptyMap(), listOf(EpubText("川00寒"),
            EpubElement("rt", emptyMap(), listOf(EpubText("note")))))
        val content = listOf(span("color:#8b4327;text-decoration:underline", "山\u3000"), ruby,
            span("color:#264d80", "雪AVATAR!00,01 海office" + prose.repeat(2)))
        val chapter = chapter("", content)
        val actual = pages(chapter)
        val page = actual.first()
        val note = page.rubies.single()
        val line = page.lines[note.lineIndex]
        val spacing = line.textLayout.layoutInput.text.spanStyles.filter { it.item.letterSpacing.value > 0f }
        assertTrue(spacing.isNotEmpty())
        assertTrue(spacing.none { it.start in note.baseStart - 1 until note.baseEnd })
        for (record in actual) for (row in record.lines) {
            if (row.textLayout.lineCount != 1) continue
            val text = row.textLayout.layoutInput.text
            val gaps = text.spanStyles.filter { it.item.letterSpacing.value > 0f }
            for (offset in 0 until text.length - 1) {
                if (text[offset] in '!'..'~' && text[offset + 1] in '!'..'~') {
                    assertTrue(gaps.none { it.start == offset }, "ASCII连续词内部不增加字距")
                }
            }
        }
        assertGeometry(actual, chapter)
    }

    @Test
    fun `复杂字符和非同量级字体跨度使用真实单行布局且保留来源度量`() {
        val cases = listOf(
            listOf(span("color:red", "山😀"), EpubText(prose.repeat(2))),
            listOf(span("color:red", "山e\u0301"), EpubText(prose.repeat(2))),
            listOf(span("font-style:italic", "山间"), EpubText(prose.repeat(2))),
            listOf(span("font-size:24px", "山间"), EpubText(prose.repeat(2))),
            listOf(span("font-weight:bold", "山间"), EpubText(prose.repeat(2))),
        )
        for (content in cases) {
            val source = chapter("", content)
            val actual = pages(source)
            assertEquals(1, actual.first().lines.first().textLayout.lineCount)
            assertSource(pages(chapter("text-align:left", content)), actual)
            assertGeometry(actual, source)
        }
    }

    @Test
    fun `嵌套字距与作者特性在代理对前后分别生成间隙跨度`() {
        val outer = EpubElement("span", mapOf("style" to "letter-spacing:2px"), listOf(
            EpubText("乙丙"), span("font-feature-settings:'kern' 0;letter-spacing:3px", "𠮷丁"), EpubText("戊己")))
        val page = pages(chapter("", listOf(EpubText("甲"), outer, EpubText("庚辛" + prose)))).first()
        val line = page.lines.first()
        val text = line.textLayout.layoutInput.text
        assertTrue(text.text.startsWith("甲乙丙𠮷丁戊己庚辛"))
        val offsets = assertNotNull(line.spacing).justifyGaps
        val gaps = text.spanStyles.takeLast(offsets.size)
        assertEquals(offsets, gaps.map { it.start })
        assertEquals(listOf(0, 1, 2, 3, 5, 6, 7, 8), gaps.take(8).map { it.start })
        val extra = gaps.first().item.letterSpacing.value
        for (gap in gaps) {
            val inner = gap.start in 3..5
            val authored = when {
                inner -> 3f
                gap.start in 1..7 -> 2f
                else -> 0f
            }
            assertEquals(extra + authored, gap.item.letterSpacing.value, .001f)
            assertEquals(if (inner) "$CjkGapFontFeatureSettings, kern 0" else CjkGapFontFeatureSettings,
                gap.item.fontFeatureSettings)
            assertEquals(gap.start + Character.charCount(text.text.codePointAt(gap.start)), gap.end)
        }
    }

    private fun mixed() = listOf(span("color:#8b4327;text-decoration:underline;font-family:serif", "普通链接：打开跨文档注释定义页"),
        span("color:black;font-family:sans-serif", "\u3000"),
        span("color:#8b4327;text-decoration:underline;font-family:serif", prose.repeat(3)))

    private fun span(css: String, text: String) = EpubElement("span", mapOf("style" to css), listOf(EpubText(text)))

    private fun chapter(css: String, content: List<EpubNode>): EpubChapter {
        val path = "EPUB/mixed.xhtml"
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(),
            listOf(EpubElement("p", emptyMap(), content)))))
        return EpubChapter(0, path, root, listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0}p{margin-left:19.2px;width:319.6px;font-family:serif;" +
                "font-size:18px;line-height:28.8px;text-align:justify;$css}")))
    }

    private fun pages(chapter: EpubChapter, height: Int = 500) = paginateChapter(
        chapter, styleChapter(chapter, baseLineHeight = null), 358, height, measurer, trimTextEdges = false)

    private fun display(line: ReaderLine) = line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)

    private fun assertSource(expected: List<ReaderPage>, actual: List<ReaderPage>) {
        assertEquals(expected.size, actual.size)
        expected.zip(actual).forEach { (before, after) ->
            assertEquals(before.sourceText, after.sourceText)
            assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi)
            assertEquals(before.lines.size, after.lines.size)
            before.lines.zip(after.lines).forEach { (old, line) ->
                assertEquals(display(old), display(line))
                assertEquals(old.firstOffset to old.endOffset, line.firstOffset to line.endOffset)
                assertEquals(old.firstCfi to old.endCfi, line.firstCfi to line.endCfi)
                assertEquals(old.hardBreak, line.hardBreak)
                assertEquals(old.baseline, line.baseline, .001f)
                assertEquals(old.rect.top, line.rect.top, .001f)
                assertEquals(old.rect.height, line.rect.height, .001f)
                val rebased = old.sourceRuns.map { run -> run.copy(layoutStart = run.layoutStart - old.layoutStart,
                    layoutEnd = run.layoutEnd - old.layoutStart,
                    aliases = run.aliases.map { it.copy(layoutOffset = it.layoutOffset - old.layoutStart) }) }
                assertEquals(rebased, line.sourceRuns.map { run -> run.copy(layoutStart = run.layoutStart - line.layoutStart,
                    layoutEnd = run.layoutEnd - line.layoutStart,
                    aliases = run.aliases.map { it.copy(layoutOffset = it.layoutOffset - line.layoutStart) }) })
            }
        }
    }

    private fun assertGeometry(pages: List<ReaderPage>, chapter: EpubChapter) {
        val cfi = ChapterCfiIndex(chapter)
        for (page in pages) for (line in page.lines) {
            assertTrue(page.textSlices.any { it.layout === line.textLayout && it.origin == line.layoutOrigin })
            val row = line.textLayout.getLineForOffset(line.layoutStart)
            assertEquals(line.baseline, line.textLayout.getLineBaseline(row) + line.layoutOrigin.y, .001f)
            val clusters = justifyGraphemeBoundaries(display(line), {}).map { it + line.layoutStart }
            for (run in line.sourceRuns) for (offset in run.layoutStart until run.layoutEnd) {
                if (offset !in clusters) continue
                val source = run.firstOffset + offset - run.layoutStart
                val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin).intersect(line.rect)
                    .intersect(Rect(0f, 0f, page.viewportWidth.toFloat(), page.viewportHeight.toFloat()))
                if (bounds.isEmpty) continue
                assertEquals(listOf(bounds), page.boundsForRange(source, source + 1))
                val hit = assertNotNull(page.hitTest(bounds.center, cfi))
                assertEquals(source, hit.offset)
                assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
            }
        }
    }
}
