package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssTextJustify
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxPng
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 公共 EPUB → 级联 → 分页 → 真实 TLR 绘制 → 原叶 CFI。 */
class TextJustifyProductTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val prose = "清晨的雾还没有散，石阶从村口一直铺到半山，像一条被谁轻轻放下的灰带子。".repeat(3)

    @Test
    fun `五种正式模式及normal和none真实影响首行与末行`() {
        val results = listOf("auto", "normal", "none", "inter-word", "inter-character", "distribute", "justify-all")
            .associateWith { render("<p>$prose</p>", "p{text-justify:$it}") }
        val auto = results.getValue("auto")
        val word = results.getValue("inter-word")
        assertTrue(word.lines.first().rect.width < auto.lines.first().rect.width - .5f)
        assertTrue(results.getValue("justify-all").lines.last().rect.width > auto.lines.last().rect.width + .5f)
        for ((mode, result) in results) {
            assertSameSource(auto, result)
            assertGeometry(result)
            if (mode != "inter-word") assertEquals(160f, result.lines.first().rect.width, .001f, mode)
        }
    }

    @Test
    fun `冻结gap规则覆盖混排纯Latin及Unicode字簇边界`() {
        val cjk = "中文 Abc 中文"
        assertEquals(listOf(0, 1, 2, 5, 6, 7), cjkJustifyGapOffsets(cjk))
        assertEquals(listOf(2, 6), cjkJustifyGapOffsets(cjk, CssTextJustify.InterWord))
        assertEquals((0..7).toList(), cjkJustifyGapOffsets(cjk, CssTextJustify.InterCharacter))
        for (mode in CssTextJustify.entries) {
            assertEquals(emptyList(), cjkJustifyGapOffsets("中\ufffc文\u200b字\r尾\n段", mode))
            val expected = if (mode == CssTextJustify.InterWord) emptyList() else listOf(0, 1)
            assertEquals(expected, cjkJustifyGapOffsets("中😀文", mode))
            assertEquals(if (mode == CssTextJustify.InterWord) emptyList() else listOf(0),
                cjkJustifyGapOffsets("中e\u0301文", mode))
            assertEquals(if (mode == CssTextJustify.InterWord) emptyList() else listOf(0),
                cjkJustifyGapOffsets("中👨‍👩‍👧‍👦文", mode))
        }
        assertEquals(listOf(3), cjkJustifyGapOffsets("abc def  "))
        assertEquals((0..5).toList(), cjkJustifyGapOffsets("abc def", CssTextJustify.Distribute))
        assertEquals(listOf(0, 2), cjkJustifyGapOffsets("😀😀😀", CssTextJustify.InterCharacter))
        for (space in "\u0009\u000a\u000b\u000c\u000d \u0085\u00a0\u1680\u2000\u200a\u2028\u2029\u202f\u205f\u3000\ufeff") {
            assertEquals(listOf(0), cjkJustifyGapOffsets("中文$space", CssTextJustify.InterCharacter))
        }
    }

    @Test
    fun `混排和纯Latin的真实TLR仅给模式指定的gap追加跨度`() {
        for (text in listOf("中文 AVATAR!00,01 office 山海".repeat(5), "AVATAR!00,01 office one two three ".repeat(5))) {
            for (mode in listOf("auto", "inter-word", "inter-character", "distribute")) {
                val result = render("<p>$text</p>", "p{text-justify:$mode}")
                val line = result.lines.first()
                val css = when (mode) {
                    "inter-word" -> CssTextJustify.InterWord
                    "inter-character" -> CssTextJustify.InterCharacter
                    "distribute" -> CssTextJustify.Distribute
                    else -> CssTextJustify.Auto
                }
                val gaps = cjkJustifyGapOffsets(display(line), css)
                assertEquals(gaps, addedGaps(line), mode)
                if (gaps.isNotEmpty()) assertEquals(160f, line.rect.width, .001f, "$mode：真实TLR须补齐而不能受连字拆分常量影响")
                assertGeometry(result)
            }
        }
    }

    @Test
    fun `硬换行和末行参与条件及start和center组合保持冻结行为`() {
        val body = "<p>山川海河<br/>暮云归鸟</p>"
        val auto = render(body)
        assertTrue(auto.lines.first().hardBreak)
        assertTrue(auto.lines.all { it.rect.width < 160f })
        for (css in listOf("text-justify:justify-all", "text-align-last:justify")) {
            val result = render(body, "p{$css}")
            assertTrue(result.lines.all { kotlin.math.abs(it.rect.width - 160f) < .001f })
            assertSameSource(auto, result)
            assertGeometry(result)
        }
        val start = render(body, "p{text-align:start;text-justify:justify-all}")
        assertTrue(start.lines.all { kotlin.math.abs(it.rect.width - 160f) < .001f })
        val center = render(body, "p{text-align-last:center;text-justify:justify-all}")
        assertEquals((160f - auto.lines.first().rect.width) / 2f, center.lines.first().rect.left, .001f)
        assertEquals(160f, center.lines.first().rect.width, .001f)
        assertTrue(center.lines.first().rect.right > 160f)
        assertSameSource(auto, center)
    }

    @Test
    fun `作者auto沿祖先及行内链保留独立正文对齐默认并与显式justify等价`() {
        val reader = CssReaderStyle()
        val plain = render("<p>$prose</p>", reader = reader)
        for ((body, css) in listOf("<p>$prose</p>" to "body{text-justify:auto}",
            "<p><span style='text-justify:auto'>$prose</span></p>" to "",
            "<p style='text-justify:none'>$prose</p>" to "")) {
            val result = render(body, css, reader = reader)
            val explicit = render(body, "$css p{text-align:justify}", reader = reader)
            assertEquals(160f, result.lines.first().rect.width, .001f)
            assertEquals(plain.lines.first().rect.width, result.lines.first().rect.width, .001f)
            assertSameSource(explicit, result)
            for ((before, after) in explicit.lines.zip(result.lines)) {
                assertEquals(before.rect, after.rect)
                assertEquals(addedGaps(before), addedGaps(after))
            }
            assertGeometry(result)
        }
        val explicit = render("<p>$prose</p>", "p{text-align:justify;text-justify:auto}", reader = reader)
        assertEquals(plain.lines.first().rect.width, explicit.lines.first().rect.width, .001f)
    }

    @Test
    fun `异质跨度作者字词距和RTL均进入真实模式消费者`() {
        for ((body, extra) in listOf(
            "<p><span style='font-size:24px;font-style:italic'>山间</span>$prose</p>" to "p{letter-spacing:1px;word-spacing:3px}",
            "<p>${"مرحبا بالعالم هذا نص عربي للتجربة ".repeat(6)}</p>" to "p{direction:rtl}",
            "<p>${"שלום עולם בדיקת טקסט שלום ".repeat(6)}</p>" to "p{direction:rtl}")) {
            val word = render(body, "$extra p{text-justify:inter-word}")
            val chars = render(body, "$extra p{text-justify:inter-character}")
            assertSameSource(word, chars)
            assertEquals(1, chars.lines.first().textLayout.lineCount)
            assertTrue(chars.lines.first().rect.width >= word.lines.first().rect.width - .001f)
            assertTrue(addedGaps(chars.lines.first()).size > addedGaps(word.lines.first()).size)
            assertGeometry(chars)
        }
        val authored = render("<p>山 海$prose</p>", "p{letter-spacing:1px;word-spacing:3px;text-justify:inter-character}")
        val spans = authored.lines.first().textLayout.layoutInput.text.spanStyles
        assertTrue(spans.any { it.item.letterSpacing.value == 4f })
        assertTrue(spans.any { it.start == 1 && it.item.letterSpacing.value > 4f })
    }

    @Test
    fun `emoji组合字簇不被拆距且UTF16命中保留原叶CFI`() {
        val result = render("<p>山😀e&#x301;👨‍👩‍👧‍👦海$prose</p>", "p{text-justify:inter-character}")
        val first = result.lines.first()
        assertEquals(1, first.textLayout.lineCount)
        val gaps = addedGaps(first)
        assertTrue(1 in gaps && 3 !in gaps && 4 !in gaps)
        val page = result.pages.first()
        val emoji = page.boundsForRange(1, 3).single()
        assertEquals(listOf(emoji), page.boundsForRange(2, 3))
        val index = ChapterCfiIndex(result.chapter)
        val hit = assertNotNull(page.hitTest(emoji.center, index))
        assertEquals(1, hit.offset)
        assertNotNull(index.resolve(assertNotNull(hit.cfi)))
        assertGeometry(result)
    }

    @Test
    fun `图片双框和原子盒位置来自补距后的真实placeholder且叶CFI不漂移`() {
        val body = "<p>山川海<img src='picture.png' style='width:18px;height:18px;margin:0 3px'/>" +
            "<a href='#leaf' style='display:inline-block;width:8px;height:8px;background:#386641'></a>河$prose</p>"
        val word = render(body, "p{text-justify:inter-word}")
        val chars = render(body, "p{text-justify:inter-character}")
        assertSameSource(word, chars)
        val page = chars.pages.first()
        val line = page.lines.first()
        val placeholders = line.textLayout.placeholderRects.filterNotNull()
        val image = page.images.single()
        assertEquals(18f, image.contentRect.width, .001f)
        assertEquals(18f, image.contentRect.height, .001f)
        assertEquals(placeholders[0].left + line.layoutOrigin.x + 3f, image.rect.left, .001f)
        assertEquals(image.rect, image.contentRect)
        assertEquals(placeholders[1].left + line.layoutOrigin.x, page.inlineBoxes.single().rect.left, .001f)
        assertTrue(image.rect.left > word.pages.first().images.single().rect.left)
        val index = ChapterCfiIndex(chars.chapter)
        assertEquals(DocumentPoint(assertNotNull(image.domPath), null), index.resolve(assertNotNull(image.cfi)))
        assertEquals(image.cfi, page.hitTest(image.contentRect.center, index)?.cfi)
        assertEquals(word.pages.first().images.single().cfi, image.cfi)
        val pixels = paintDisplayBoxPage(page)
        assertEquals(0xff386641.toInt(), pixels.getRGB((image.contentRect.left + 4f).toInt(), image.contentRect.center.y.toInt()))
        assertGeometry(chars)
    }

    @Test
    fun `ruby锁定内部与两侧而其他mode间隙正常分配`() {
        val result = render("<p>山海<ruby>川00寒<rt>note</rt></ruby>雪AVATAR海$prose</p>", "p{text-justify:distribute}", width = 240)
        val page = result.pages.first()
        val ruby = page.rubies.single()
        val line = page.lines[ruby.lineIndex]
        assertTrue(addedGaps(line).isNotEmpty())
        assertTrue(addedGaps(line).none { it in ruby.baseStart - 1 until ruby.baseEnd })
        assertGeometry(result)
    }

    @Test
    fun `浮动续页和首字下沉消费模式且保持每个原文字与垂直行盒`() {
        for ((body, css) in listOf(
            "<div style='float:left;width:40px;height:100px'></div><p>$prose</p>" to "",
            "<p style='initial-letter:2'>$prose</p>" to "")) {
            val word = render(body, "$css p{text-justify:inter-word}", height = 92)
            val chars = render(body, "$css p{text-justify:inter-character}", height = 92)
            assertTrue(chars.pages.size > 2)
            assertSameSource(word, chars)
            val bodyLines = if (body.contains("initial-letter")) chars.lines.drop(1) else chars.lines
            assertTrue(bodyLines.first().textLayout.lineCount == 1)
            assertTrue(bodyLines.first().rect.width > (if (body.contains("initial-letter")) word.lines[1] else word.lines[0]).rect.width + .5f)
            assertGeometry(chars)
        }
    }

    @Test
    fun `竖排不因mode或末行协同增加额外拉伸`() {
        val auto = render("<p>$prose</p>", "p{writing-mode:vertical-rl;text-justify:auto}")
        val all = render("<p>$prose</p>", "p{writing-mode:vertical-rl;text-justify:justify-all;text-align-last:justify}")
        assertEquals(auto.lines.map { it.rect }, all.lines.map { it.rect })
        assertEquals(auto.lines.map { it.verticalGlyphs.map { glyph -> glyph.rect } }, all.lines.map { it.verticalGlyphs.map { glyph -> glyph.rect } })
        assertSameSource(auto, all)
    }

    @Test
    fun `正式单行测量缓存真实键包含模式且不串用同文本结果`() {
        val line = render("<p>$prose</p>").lines.first()
        val input = line.textLayout.layoutInput
        val justification = CjkJustification(measurer)
        val auto = justification.measureLine(input.text, input, CssTextJustify.Auto)
        assertSame(auto, justification.measureLine(input.text, input, CssTextJustify.Auto))
        assertNotSame(auto, justification.measureLine(input.text, input, CssTextJustify.InterWord))
    }

    @Test
    fun 多段重复的对齐行复用排版结果并保留独立来源() {
        val repeated = "明月照在江面上风吹过树林"
        val body = (1..24).joinToString("") { "<p>$repeated</p><p>第${it}段在岸边看日出</p>" }
        val lines = render(body, "p{text-align-last:justify}", width = 279).lines.filter { display(it) == repeated }
        assertEquals(24, lines.size)
        val first = lines.first()
        assertTrue(addedGaps(first).isNotEmpty())
        for (line in lines.drop(1)) {
            assertSame(first.textLayout, line.textLayout)
            assertTrue(first.firstCfi != line.firstCfi)
            assertTrue(first.firstOffset < line.firstOffset)
        }
    }

    @Test
    fun 同章同字不同版心余量不能复用拉伸后的字距() {
        val body = "<p>明月照在江面上</p><p style='width:172px'>明月照在江面上</p>"
        val result = render(body, "p{text-align-last:justify}", width = 201)
        assertEquals(2, result.lines.size)
        val (wide, narrow) = result.lines
        assertEquals(201f, wide.rect.width, .01f)
        assertEquals(172f, narrow.rect.width, .01f)
        assertNotSame(wide.textLayout, narrow.textLayout)
        assertGeometry(result)
    }

    @Test
    fun 同字同宽含注音时单独保留不可拉伸的间隙() {
        val body = "<p>山海江河月明</p><p>山海<ruby>江河<rt>川</rt></ruby>月明</p>"
        val result = render(body, "p{text-align-last:justify}", width = 144)
        val (plain, ruby) = result.lines
        assertEquals(display(plain), display(ruby))
        assertEquals(listOf(0, 1, 2, 3, 4), addedGaps(plain))
        assertEquals(listOf(0, 4), addedGaps(ruby))
        assertGeometry(result)
    }

    private data class Rendered(val chapter: EpubChapter, val pages: List<ReaderPage>) {
        val lines get() = pages.flatMap { it.lines }
    }

    private fun render(body: String, css: String = "", width: Int = 160, height: Int = 480, reader: CssReaderStyle? = null): Rendered {
        lateinit var result: Rendered
        val alignment = if (reader == null) "text-align:justify;" else ""
        withEpubBook(progressBookEntries(listOf(body), "html,body,p,div{margin:0;padding:0}" +
            "p{font-size:18px;line-height:28.8px;$alignment}$css")) { book ->
            val chapter = book.loadChapter(0)
            val root = prepareChapterStyles(chapter, baseLineHeight = null, readerStyle = reader).root
            val image = assertNotNull(decodeDisplayBoxOriginal(displayBoxPng(18, 18)))
            val pages = paginateChapterWithImageMetadata(chapter, root, width, height, measurer,
                trimTextEdges = false, checkCancellation = {},
                layoutContract = if (reader == null) ChapterLayoutContract.RawViewport else ChapterLayoutContract.FrozenPublication,
                imageFor = { image })
            assertEquals(ChapterTextCoordinates(chapter, root).text, pages.joinToString("") { it.sourceText })
            result = Rendered(chapter, pages)
        }
        return result
    }

    private fun addedGaps(line: ReaderLine): List<Int> = line.textLayout.layoutInput.text.spanStyles
        .filter { it.item.letterSpacing.isSp && it.item.letterSpacing.value != 0f }.map { it.start }.distinct()

    private fun display(line: ReaderLine) = line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)

    private fun assertSameSource(before: Rendered, after: Rendered) {
        assertEquals(before.pages.map { it.sourceText }, after.pages.map { it.sourceText })
        assertEquals(before.lines.map(::display), after.lines.map(::display))
        assertEquals(before.lines.map { listOf(it.firstOffset, it.endOffset, it.firstCfi, it.endCfi, it.hardBreak) },
            after.lines.map { listOf(it.firstOffset, it.endOffset, it.firstCfi, it.endCfi, it.hardBreak) })
        before.lines.zip(after.lines).forEach { (old, line) ->
            assertEquals(old.baseline, line.baseline, .001f)
            assertEquals(old.rect.top, line.rect.top, .001f)
            assertEquals(old.rect.height, line.rect.height, .001f)
        }
    }

    private fun assertGeometry(result: Rendered) {
        val index = ChapterCfiIndex(result.chapter)
        for (page in result.pages) for (line in page.lines) {
            assertTrue(page.textSlices.any { it.layout === line.textLayout && it.origin == line.layoutOrigin })
            val row = line.textLayout.getLineForOffset(line.layoutStart)
            assertEquals(line.baseline, line.textLayout.getLineBaseline(row) + line.layoutOrigin.y, .001f)
            val clusters = justifyGraphemeBoundaries(display(line), {}).map { it + line.layoutStart }
            for (run in line.sourceRuns) for (offset in run.layoutStart until run.layoutEnd) {
                if (offset !in clusters) {
                    val first = clusters.last { it < offset }.coerceAtLeast(run.layoutStart)
                    val source = run.firstOffset + offset - run.layoutStart
                    val clusterSource = run.firstOffset + first - run.layoutStart
                    assertEquals(page.boundsForRange(clusterSource, clusterSource + 1), page.boundsForRange(source, source + 1))
                    continue
                }
                val source = run.firstOffset + offset - run.layoutStart
                val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin).intersect(line.rect)
                    .intersect(Rect(0f, 0f, page.viewportWidth.toFloat(), page.viewportHeight.toFloat()))
                if (bounds.isEmpty) continue
                assertEquals(listOf(bounds), page.boundsForRange(source, source + 1))
                val hit = assertNotNull(page.hitTest(bounds.center, index))
                assertEquals(source, hit.offset)
                assertEquals(DocumentPoint(run.domPath, run.domStart + offset - run.layoutStart), index.resolve(assertNotNull(hit.cfi)))
            }
        }
    }
}
