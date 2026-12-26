package dev.composeepub.demo.layout

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import java.security.MessageDigest
import org.jetbrains.skia.FontFeature
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 同字节 Moyu 字体经真实 EPUB、章节租约和正式分页；期望来自 stage47 Flutter 9da4 oracle。 */
class TextSpacingTrimLayoutTest {
    private val harness = TextSpacingTrimHarness()

    @Test
    fun `同字节trimAll在72px回收问叹号后断于4和8和12`() {
        val text = "甲乙丙！丁戊己？庚辛壬。"
        val result = fixture("<p>$text</p>", width = 72)
        val lines = result.pages.single().lines
        assertEquals(listOf(4, 8, 12), lines.map { it.endOffset })
        assertEquals(listOf("甲乙丙！", "丁戊己？", "庚辛壬。"), lines.map(::displayText))
        for (line in lines) {
            assertEquals(72f, line.rect.width, .05f)
            assertEquals(72f, line.textLayout.spacingWidth(), .05f)
            assertEquals(32f, line.rect.height, .05f)
            val spacing = assertNotNull(line.spacing)
            assertEquals(setOf(3), spacing.glyphs.keys)
            assertEquals(setOf(2), spacing.lockedGaps)
            assertEquals(4f, spacing.endTrim, .01f)
            val glyph = spacing.glyphs.getValue(3)
            assertTrue(glyph.halfWidth)
            assertEquals(8f, glyph.reduction, .01f)
            assertEquals(2f, effectiveStyle(line, 3).letterSpacing.value, .01f)
            assertEquals(1, features(effectiveStyle(line, 3))["halt"])
        }
        assertSource(result, text)
    }

    @Test
    fun `同字节70px开括号trimBoth首行4而spaceFirst首行3`() {
        val text = "（甲乙丙丁戊己庚"
        val trimmed = fixture("<p>$text</p>", "p{text-spacing-trim:trim-both}", width = 70)
        val preserved = fixture("<p>$text</p>", "p{text-spacing-trim:space-first}", width = 70)
        assertEquals(listOf(4, 7, 8), trimmed.pages.single().lines.map { it.endOffset })
        assertEquals(listOf(3, 6, 8), preserved.pages.single().lines.map { it.endOffset })
        val first = trimmed.pages.single().lines.first()
        assertEquals(70f, first.rect.width, .05f)
        assertEquals(10f, assertNotNull(first.spacing).startTrim, .01f)
        assertEquals(1, features(effectiveStyle(first, 0))["halt"])
        assertEquals(60f, preserved.pages.single().lines.first().rect.width, .05f)
        assertEquals(0f, preserved.pages.single().lines.first().spacing?.startTrim ?: 0f)
        assertSource(trimmed, text)
        assertSource(preserved, text)
    }

    @Test
    fun `同字节六模式按冻结禁则保留断点并改变最终行宽`() {
        val text = "（甲乙丙，丁戊己。"
        // 此例首行不能停在逗号之前；不可根据首部释放的宽度自行多收一个字。
        val widths = mapOf(
            "normal" to listOf(60f, 60f, 60f),
            "trim-start" to listOf(50f, 60f, 60f),
            "trim-both" to listOf(50f, 60f, 50f),
            "space-first" to listOf(60f, 60f, 60f),
            "trim-all" to listOf(52f, 56f, 52f),
            "space-all" to listOf(60f, 60f, 60f),
        )
        for ((mode, expected) in widths) {
            val result = fixture("<p>$text</p>", "p{text-spacing-trim:$mode}", width = 70)
            val lines = result.pages.single().lines
            assertEquals(listOf(3, 6, 9), lines.map { it.endOffset }, mode)
            for ((line, width) in lines.zip(expected)) assertEquals(width, line.rect.width, .05f, mode)
            assertSource(result, text)
        }
    }

    @Test
    fun `两端对齐锁住压缩标点两侧且最终TLR仅拉伸合法间隙`() {
        val text = "甲乙，丙丁，戊己。庚辛，壬癸。"
        val result = fixture("<p>$text</p>", "p{text-align:justify}", width = 115)
        val natural = fixture("<p>$text</p>", width = 115)
        val lines = result.pages.single().lines
        assertEquals(listOf(6, 12, 15), lines.map { it.endOffset })
        for ((line, before) in lines.dropLast(1).zip(natural.pages.single().lines)) {
            assertEquals(115f, line.rect.width, .05f)
            assertEquals(115f, line.textLayout.spacingWidth(), .05f)
            assertEquals(108f, before.rect.width, .05f)
            assertEquals(setOf(1, 2, 4), assertNotNull(line.spacing).lockedGaps)
            for (offset in listOf(0, 3)) {
                assertEquals(3.5f, spacingAt(line, offset) - spacingAt(before, offset), .05f)
            }
            for (offset in listOf(1, 2, 4, 5)) {
                assertEquals(spacingAt(before, offset), spacingAt(line, offset), .01f, "锁定间隙 $offset")
            }
            for (offset in listOf(2, 5)) assertEquals(1, features(effectiveStyle(line, offset))["halt"])
        }
        assertEquals(52f, lines.last().rect.width, .05f)
        assertSource(result, text)
    }

    @Test
    fun `内在宽度使用无行边调整的同一标点计划`() {
        // 冻结 _intrinsicSpan 只应用全段内侧计划：20 + 16 + 20，最小不拆的片段为甲逗号。
        val compressed = fixture("<p>甲，乙</p>", intrinsic = true)
        val spaced = fixture("<p>甲，乙</p>", "p{text-spacing-trim:space-all}", intrinsic = true)
        assertEquals(56f, assertNotNull(compressed.intrinsic).maximum, .01f)
        assertEquals(36f, assertNotNull(compressed.intrinsic).minimum, .01f)
        assertEquals(60f, assertNotNull(spaced.intrinsic).maximum, .01f)
        assertEquals(40f, assertNotNull(spaced.intrinsic).minimum, .01f)
        assertEquals(compressed.intrinsic.maximum, compressed.pages.single().lines.single().rect.width, .05f)
        assertSource(compressed, "甲，乙")
        val mixed = fixture("<p>）<span style='font-size:20px'>（</span></p>",
            "p{font-size:40px;text-spacing-trim:trim-adjacent}", intrinsic = true)
        // 自然相邻只压40px闭括号；最小内容断开相邻后，闭括号必须恢复完整40px。
        assertEquals(40f, assertNotNull(mixed.intrinsic).maximum, .01f)
        assertEquals(40f, assertNotNull(mixed.intrinsic).minimum, .01f)
        assertSource(mixed, "）（")
    }

    @Test
    fun `40px行内标点按真实字号计算内侧8px和行尾16px压缩`() {
        val inner = fixture("<p>甲<span style='font-size:40px'>，</span>乙</p>")
        val edge = fixture("<p>甲<span style='font-size:40px'>，</span></p>")
        for ((result, reduction, width) in listOf(Triple(inner, 8f, 72f), Triple(edge, 16f, 44f))) {
            val line = result.pages.single().lines.single()
            val glyph = assertNotNull(line.spacing).glyphs.getValue(1)
            assertEquals(reduction, glyph.reduction, .01f)
            val style = effectiveStyle(line, 1)
            val size = if (style.fontSize.isEm) style.fontSize.value * line.textLayout.layoutInput.style.fontSize.value
                else style.fontSize.value
            assertEquals(40f, size, .01f)
            assertEquals(20f - reduction, style.letterSpacing.value, .01f)
            assertEquals(1, features(style)["halt"])
            // 必须读取实际原生字符框，合并后的样式值本身无法发现重复 em 叠加。
            assertEquals(40f - reduction, line.textLayout.getBoundingBox(1).width, .05f)
            assertEquals(width, line.textLayout.spacingWidth(), .05f)
            assertEquals(width, line.rect.width, .05f)
        }
        assertSource(inner, "甲，乙")
        assertSource(edge, "甲，")
    }

    @Test
    fun `第二行原子盒沿用行内局部占位且几何和来源命中一致`() {
        val text = "甲乙丙！丁，戊己庚。"
        val result = fixture("<p>甲乙丙！<span class='atom'></span>丁，戊己庚。</p>",
            ".atom{display:inline-block;width:18px;height:12px;margin:0 2px;vertical-align:baseline;background:red}",
            width = 72)
        val page = result.pages.single()
        val box = page.inlineBoxes.single()
        val line = page.lines.single { it.textLayout.layoutInput.placeholders.isNotEmpty() }
        // 盒边界阻止紧邻叹号的压缩；平台禁则把“丙！”留在第二行，盒不位于行首。
        assertEquals(1, page.lines.indexOf(line))
        assertEquals("甲乙", displayText(page.lines.first()))
        assertEquals("丙！\uFFFC", displayText(line))
        assertEquals(2 to 4, line.firstOffset to line.endOffset)
        assertEquals(0, line.layoutStart)
        val run = line.sourceRuns.single()
        assertEquals(0 to 2, run.layoutStart to run.layoutEnd)
        assertEquals(2 to 4, run.firstOffset to run.endOffset)
        val placeholder = line.textLayout.layoutInput.placeholders.single()
        assertEquals(2 to 3, placeholder.start to placeholder.end)
        val rect = assertNotNull(line.textLayout.placeholderRects.single())
        assertEquals(22f, rect.width, .01f)
        assertEquals(18f, box.rect.width, .01f)
        assertEquals(rect.left + line.layoutOrigin.x + 2f, box.rect.left, .01f)
        assertEquals(line.baseline - 12f, box.rect.top, .01f)
        assertEquals(4, box.anchorOffset)
        val cfi = ChapterCfiIndex(result.chapter)
        val hit = assertNotNull(page.hitTest(box.rect.center, cfi))
        assertEquals(box.domPath, hit.point.sourcePath)
        assertEquals(box.cfi, hit.cfi)
        assertSource(result, text)
    }

    @Test
    fun `续行末尾非空原子盒以盒内原文作为结束CFI`() {
        val source = "甲乙丙！丁戊，己庚辛。"
        val result = fixture("<p>甲乙丙！<span class='atom'>丁</span>戊，己庚辛。</p>",
            ".atom{display:inline-block;width:18px;height:28px;margin:0 2px;vertical-align:baseline}",
            width = 72)
        val page = result.pages.single()
        val box = page.inlineBoxes.single()
        val line = page.lines.single { it.textLayout.layoutInput.placeholders.isNotEmpty() }
        assertEquals(1, page.lines.indexOf(line))
        assertEquals("丙！\uFFFC", displayText(line))
        assertEquals(2, line.sourceMarkers.single { it.kind == ReaderSourceMarkerKind.InlineBox }.layoutOffset)
        val cfi = ChapterCfiIndex(result.chapter)
        val content = assertNotNull(cfi.resolve(assertNotNull(box.contentCfi)))
        assertEquals(cfi.pointAt(content.sourcePath, 1), line.endCfi)
        assertEquals(source, page.sourceText)
    }

    @Test
    fun `压缩标点续页不丢失行内局部来源和CFI`() {
        val text = "甲乙丙！丁戊己？庚辛壬。".repeat(6)
        val result = fixture("<p>$text</p>", width = 72, height = 64)
        assertTrue(result.pages.size > 1)
        assertTrue(result.pages.flatMap { it.lines }.all { it.layoutStart == 0 && it.spacing != null })
        assertSource(result, text)
    }

    private fun displayText(line: ReaderLine): String =
        line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)

    private fun effectiveStyle(line: ReaderLine, local: Int): SpanStyle {
        val input = line.textLayout.layoutInput
        val offset = line.layoutStart + local
        return input.text.spanStyles.filter { offset in it.start until it.end }
            .fold(input.style.toSpanStyle()) { style, range -> style.merge(range.item) }
    }

    private fun spacingAt(line: ReaderLine, offset: Int): Float =
        effectiveStyle(line, offset).letterSpacing.let { if (it.isSp) it.value else 0f }

    private fun features(style: SpanStyle): Map<String, Int> =
        FontFeature.parseW3(style.fontFeatureSettings.orEmpty()).associate { it.tag to it.value }

    private fun fixture(body: String, css: String = "", width: Int = 240, height: Int = 400,
        intrinsic: Boolean = false): TextSpacingTrimFixture = harness.fixture(body, css, width, height, intrinsic)

    private fun assertSource(result: TextSpacingTrimFixture, text: String) {
        assertEquals(text, ChapterTextCoordinates(result.chapter, result.styled).text)
        assertEquals(text, result.pages.joinToString("") { it.sourceText })
        assertEquals(0, result.pages.first().firstOffset)
        assertEquals(text.length, result.pages.last().endOffset)
        result.pages.zipWithNext().forEach { (before, after) -> assertEquals(before.endOffset, after.firstOffset) }
        val cfi = ChapterCfiIndex(result.chapter)
        val index = ChapterPageIndex(result.chapter, result.pages)
        for ((number, page) in result.pages.withIndex()) {
            assertEquals(number, index.pageForCfi(assertNotNull(page.firstCfi)))
            for (line in page.lines) {
                assertTrue(page.textSlices.any { it.layout === line.textLayout && it.origin == line.layoutOrigin })
                val nativeLine = line.textLayout.getLineForOffset(line.layoutStart)
                assertEquals(line.baseline, line.textLayout.getLineBaseline(nativeLine) + line.layoutOrigin.y, .01f)
                for (run in line.sourceRuns) {
                    assertEquals(text.substring(run.firstOffset, run.endOffset),
                        line.textLayout.layoutInput.text.text.substring(run.layoutStart, run.layoutEnd))
                    assertEquals(run.domStart, cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domStart)))?.offset)
                    assertEquals(run.domEnd, cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domEnd)))?.offset)
                    val bounds = assertNotNull(page.boundsForRange(run.firstOffset, run.firstOffset + 1).firstOrNull())
                    val hit = assertNotNull(page.hitTest(bounds.center, cfi))
                    assertEquals(run.firstOffset, hit.offset)
                    assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
                }
            }
        }
    }
}

/** 独立于本阶段新增字段；同一编译结果可直接对上一成品 JAR 做行为负控。 */
class TextSpacingTrimFrozenOracleTest {
    private val harness = TextSpacingTrimHarness()

    @Test
    fun `旧公共入口同字节72px断点必须为4和8和12`() {
        val text = "甲乙丙！丁戊己？庚辛壬。"
        val result = harness.fixture("<p>$text</p>", width = 72)
        val lines = result.pages.single().lines
        assertEquals(listOf(4, 8, 12), lines.map { it.endOffset })
        lines.forEach { assertEquals(72f, it.rect.width, .05f) }
        assertEquals(text, result.pages.single().sourceText)
    }

    @Test
    fun `旧公共入口70px开括号须区分trimBoth和spaceFirst`() {
        val body = "<p>（甲乙丙丁戊己庚</p>"
        val trimmed = harness.fixture(body, "p{text-spacing-trim:trim-both}", width = 70)
        val preserved = harness.fixture(body, "p{text-spacing-trim:space-first}", width = 70)
        assertEquals(4, trimmed.pages.single().lines.first().endOffset)
        assertEquals(3, preserved.pages.single().lines.first().endOffset)
        assertEquals(70f, trimmed.pages.single().lines.first().rect.width, .05f)
        assertEquals(60f, preserved.pages.single().lines.first().rect.width, .05f)
    }

    @Test
    fun `旧公共入口内在宽度须消费压缩并在新断点恢复相邻留白`() {
        val compressed = assertNotNull(harness.fixture("<p>甲，乙</p>", intrinsic = true).intrinsic)
        val plain = assertNotNull(harness.fixture("<p>甲，乙</p>",
            "p{text-spacing-trim:space-all}", intrinsic = true).intrinsic)
        assertEquals(56f, compressed.maximum, .01f)
        assertEquals(36f, compressed.minimum, .01f)
        assertEquals(60f, plain.maximum, .01f)
        assertEquals(40f, plain.minimum, .01f)
        val mixed = assertNotNull(harness.fixture("<p>）<span style='font-size:20px'>（</span></p>",
            "p{font-size:40px;text-spacing-trim:trim-adjacent}", intrinsic = true).intrinsic)
        assertEquals(40f, mixed.maximum, .01f)
        assertEquals(40f, mixed.minimum, .01f)
    }
}

private data class TextSpacingTrimFixture(
    val chapter: EpubChapter, val styled: StyledElement, val pages: List<ReaderPage>,
    val intrinsic: IntrinsicWidths?,
)

/** 只使用上一成品已有的 EPUB、BookFonts 和 ParagraphLayout 入口。 */
private class TextSpacingTrimHarness {
    private val font by lazy {
        val directory = checkNotNull(System.getenv("EPUB_READER_FONTS_DIR")) { "需要固定离线 Moyu 字体目录" }
        File(directory, "MoyuSerif-Regular.otf").readBytes().also { bytes ->
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals("31769352272eb94d5544821db34c933850eb37f534fe708c1912ff2335bf5ec8", digest)
        }
    }

    fun fixture(body: String, css: String = "", width: Int = 240, height: Int = 400,
        intrinsic: Boolean = false): TextSpacingTrimFixture {
        val reset = "@font-face{font-family:SpacingMoyu;src:url(spacing.otf)}" +
            "html,body,p{margin:0;padding:0}body{font:20px/32px SpacingMoyu}" +
            "p{width:${width}px;text-align:left;text-autospace:none;text-spacing-trim:trim-all;hyphens:none}"
        val entries = (progressBookEntries(listOf(body), reset + css) + ("OPS/spacing.otf" to font)).toMutableMap()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='spacing-font' href='spacing.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
        var fixture: TextSpacingTrimFixture? = null
        withEpubBook(entries) { book ->
            assertTrue(assertNotNull(book.readFont("OPS/spacing.otf")).bytes.contentEquals(font))
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val platform = desktopReaderFontPlatform()
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
                val widths = if (intrinsic) intrinsicWidths(chapter, styled.root, measurer, lease.resolve) else null
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, 260, height, measurer,
                    fontFamilyFor = lease.resolve, trimTextEdges = false, checkCancellation = {},
                    layoutContract = ChapterLayoutContract.FrozenPublication)
                assertTrue(lease.resolutions.any { request -> request.loaded.any { it.equals("SpacingMoyu", true) } },
                    "必须由正式章节租约实际加载同字节书内 Moyu 字体")
                fixture = TextSpacingTrimFixture(chapter, styled.root, pages, widths)
            } finally { lease.close(); fonts.close() }
        }
        return assertNotNull(fixture)
    }

    private fun intrinsicWidths(chapter: EpubChapter, root: StyledElement, measurer: TextMeasurer,
        resolve: (List<String>) -> androidx.compose.ui.text.font.FontFamily?): IntrinsicWidths {
        fun paragraph(node: StyledElement): StyledElement? = if (node.tag == "p") node else
            node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::paragraph)
        val p = assertNotNull(paragraph(root))
        val layout = ParagraphLayout(measurer, ChapterCfiIndex(chapter), resolve)
        val content = InlineContent(0)
        content.setParagraphStyle(p.style, 240f)
        fun append(node: StyledElement) {
            for (child in node.children) when (child) {
                is StyledText -> content.addText(child.text, layout.span(node.style, null),
                    node.style.whiteSpace, child.sourcePath)
                is StyledElement -> append(child)
            }
        }
        append(p)
        return layout.intrinsicWidths(content.finish(), p.style)
    }

}
