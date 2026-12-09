package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import org.jetbrains.skia.FontFeature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 正式 EPUB 的两端对齐必须保留每个 gap 的有效作者特性、原生字节与来源。 */
class CjkFontFeatureSettingsTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val disabled = mapOf("liga" to 0, "clig" to 0)
    private val enabled = mapOf("liga" to 1, "clig" to 1)

    @Test
    fun `段落作者开启连字在最终gap覆盖临时关闭且标签保留四字节`() {
        val text = "山office海fi"
        val body = "<p>$text</p>"
        val css = "p{font-feature-settings:'liga' 1,'clig' 1,'a,b ' 2147483648}"
        val result = render(body, css)
        val expected = enabled + ("a,b " to Int.MIN_VALUE)
        assertGaps(result, (0 until text.lastIndex).associateWith { expected })
        assertSourceAndGeometry(result, render(body, css, justify = false), text)
    }

    @Test
    fun `隐式和直接显式继承保持开启而normal子跨度只保留采样默认`() {
        val body = "<p>山<span>川</span><span class='inherit'>海</span>" +
            "<span class='normal'>河</span>岳</p>"
        val css = "p{font-feature-settings:'liga' 1,'clig' 1}" +
            ".inherit{font-feature-settings:inherit}.normal{font-feature-settings:normal}"
        val result = render(body, css)
        assertGaps(result, mapOf(0 to enabled, 1 to enabled, 2 to enabled, 3 to disabled))
        assertSourceAndGeometry(result, render(body, css, justify = false), "山川海河岳")
    }

    @Test
    fun `连字none生成值继续关闭而作者开启仍在真实混排gap最后胜出`() {
        val body = "<p>山<span class='enabled'>川海</span>河</p>"
        val css = "p{font-variant-ligatures:none}.enabled{font-feature-settings:'liga' 1,'clig' 1}"
        val result = render(body, css)
        assertGaps(result, mapOf(0 to disabled, 1 to enabled, 2 to enabled))
        assertSourceAndGeometry(result, render(body, css, justify = false), "山川海河")
    }

    @Test
    fun `caps和字偶距在真实gap保留作者覆盖及未覆盖推导值`() {
        val body = "<p>山<span>川</span>海河</p>"
        val css = "p{font-variant-caps:all-small-caps;font-kerning:none;font-feature-settings:'smcp' 0,'kern' 1}"
        val result = render(body, css)
        val expected = disabled + mapOf("smcp" to 0, "c2sc" to 1, "kern" to 1)
        assertGaps(result, (0..2).associateWith { expected })
        assertSourceAndGeometry(result, render(body, css, justify = false), "山川海河")
    }

    @Test
    fun `缺省空特性仍固定采样连字且最终字符串不含空逗号分组`() {
        val body = "<p>山office川海</p>"
        val result = render(body)
        assertGaps(result, (0 until "山office川海".lastIndex).associateWith { disabled })
        assertSourceAndGeometry(result, render(body, justify = false), "山office川海")
    }

    private fun assertGaps(result: Rendered, expected: Map<Int, Map<String, Int>>) {
        val layout = result.page.lines.single().textLayout
        val gaps = layout.layoutInput.text.spanStyles.filter {
            it.item.letterSpacing.isSp && it.item.letterSpacing.value > 0f
        }
        assertEquals(expected.keys.toList(), gaps.map { it.start })
        for (gap in gaps) {
            assertEquals(gap.start + 1, gap.end)
            val encoded = assertNotNull(effectiveFeatures(layout, gap.start))
            assertTrue(encoded.split(',').all { it.trim().isNotEmpty() }, "空特性不能生成非法空组：$encoded")
            assertEquals(expected.getValue(gap.start), FontFeature.parseW3(encoded).associate { it.tag to it.value },
                "最终 gap ${gap.start}")
        }
    }

    private fun effectiveFeatures(layout: TextLayoutResult, offset: Int): String? {
        val input = layout.layoutInput
        return input.text.spanStyles.filter { offset >= it.start && offset < it.end }
            .fold(input.style.toSpanStyle()) { style, span -> style.merge(span.item) }.fontFeatureSettings
    }

    private fun assertSourceAndGeometry(actual: Rendered, reference: Rendered, source: String) {
        val page = actual.page
        val line = page.lines.single()
        val before = reference.page.lines.single()
        val layout = line.textLayout
        assertEquals(source, page.sourceText)
        assertEquals(reference.page.sourceText, page.sourceText)
        assertEquals(source, layout.layoutInput.text.text)
        assertEquals(before.firstOffset to before.endOffset, line.firstOffset to line.endOffset)
        assertEquals(before.firstCfi to before.endCfi, line.firstCfi to line.endCfi)
        assertEquals(reference.page.firstCfi to reference.page.endCfi, page.firstCfi to page.endCfi)
        assertEquals(before.sourceRuns, line.sourceRuns)
        assertEquals(before.baseline, line.baseline, .001f)
        assertEquals(before.rect.height, line.rect.height, .001f)
        assertEquals(320f, line.rect.width, .001f)
        assertEquals(1, layout.lineCount)
        assertEquals(line.baseline, layout.firstBaseline + line.layoutOrigin.y, .001f)
        assertTrue(page.textSlices.any { it.layout === layout && it.origin == line.layoutOrigin })
        val boxes = source.indices.map { layout.getBoundingBox(it).translate(line.layoutOrigin) }.filter { it.width > 0f }
        assertEquals(line.rect.left, boxes.minOf { it.left }, .001f)
        assertEquals(line.rect.right, boxes.maxOf { it.right }, .001f)

        val run = line.sourceRuns.first { 0 in it.layoutStart until it.layoutEnd }
        val offset = run.firstOffset - run.layoutStart
        val bounds = layout.getBoundingBox(0).translate(line.layoutOrigin).intersect(line.rect)
            .intersect(Rect(0f, 0f, page.viewportWidth.toFloat(), page.viewportHeight.toFloat()))
        assertEquals(listOf(bounds), page.boundsForRange(offset, offset + 1))
        val index = ChapterCfiIndex(actual.chapter)
        val hit = assertNotNull(page.hitTest(bounds.center, index))
        assertEquals(offset, hit.offset)
        assertEquals(DocumentPoint(run.domPath, run.domStart - run.layoutStart), index.resolve(assertNotNull(hit.cfi)))
    }

    private fun render(body: String, css: String = "", justify: Boolean = true): Rendered {
        var result: Rendered? = null
        val base = "html,body,p{margin:0;padding:0}body{font:18px/30px serif}" +
            "p{text-align:justify;text-align-last:justify;text-justify:inter-character}"
        val alignment = if (justify) "" else "p{text-align:left;text-align-last:start}"
        withEpubBook(progressBookEntries(listOf(body), base + css + alignment)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapterWithImageMetadata(chapter, styleChapter(chapter, baseLineHeight = null),
                320, 180, measurer, trimTextEdges = false, checkCancellation = {},
                layoutContract = ChapterLayoutContract.FrozenPublication)
            result = Rendered(chapter, pages.single())
        }
        return assertNotNull(result)
    }

    private data class Rendered(val chapter: EpubChapter, val page: ReaderPage)
}
