package dev.composeepub.demo.layout

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssReaderStyle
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
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 以同字节墨玉字体验证最终正文默认值，不把作者样式树当作分页投影结果。 */
class ProseSpacingDefaultsLayoutTest {
    private val harness = ProseSpacingDefaultsHarness()
    private val text = "甲乙，丙丁，戊己。庚辛，壬癸。"

    @Test
    fun `有无阅读预设的正式正文默认等价于显式justify和trimAll`() {
        for (reader in listOf(null, CssReaderStyle(fontSize = 16f, lineHeightMultiplier = null))) {
            val defaults = harness.fixture("<p>$text</p>", reader = reader)
            val explicit = harness.fixture("<p>$text</p>",
                "p{text-align:justify;text-spacing-trim:trim-all}", reader = reader)
            assertEquivalent(explicit, defaults)
            val lines = defaults.lines
            assertEquals(listOf(6, 12, 15), lines.map { it.endOffset })
            for ((line, width) in lines.zip(listOf(115f, 115f, 52f))) {
                assertEquals(20.sp, proseEffectiveStyle(line, 0).fontSize)
                assertEquals(width, line.rect.width, .05f)
            }
            assertEquals(listOf(0, 3), assertNotNull(lines.first().spacing).justifyGaps)
            assertEquals(setOf(1, 2, 4), assertNotNull(lines.first().spacing).lockedGaps)
            assertTrue(lines.all { assertNotNull(it.spacing).glyphs.values.any { glyph -> glyph.halfWidth } })
            assertProseSpacingSource(defaults, text)
        }
    }

    @Test
    fun `只声明对齐或挤压时另一默认独立保留`() {
        val left = harness.fixture("<p>$text</p>", "p{text-align:left}")
        assertEquivalent(harness.fixture("<p>$text</p>",
            "p{text-align:left;text-spacing-trim:trim-all}"), left)
        for ((line, width) in left.lines.zip(listOf(108f, 108f, 52f))) {
            assertEquals(width, line.rect.width, .05f)
        }
        assertTrue(left.lines.all { assertNotNull(it.spacing).justifyGaps.isEmpty() })
        val spaced = harness.fixture("<p>$text</p>", "p{text-spacing-trim:space-all}")
        assertEquivalent(harness.fixture("<p>$text</p>",
            "p{text-align:justify;text-spacing-trim:space-all}"), spaced)
        assertEquals(115f, spaced.lines.first().rect.width, .05f)
        for (line in spaced.lines.dropLast(1)) assertEquals(115f, line.rect.width, .05f)
        assertTrue(spaced.lines.dropLast(1).any { line ->
            line.textLayout.layoutInput.text.spanStyles.any { it.item.letterSpacing.isSp && it.item.letterSpacing.value > 0f }
        })
        assertTrue(spaced.lines.all { it.spacing?.glyphs.orEmpty().isEmpty() })
        assertProseSpacingSource(left, text)
        assertProseSpacingSource(spaced, text)
    }

    @Test
    fun `祖先及全局关键字的作者来源阻止相应正文默认而不串到另一属性`() {
        val cases = listOf(
            "body{text-align:left}" to "p{text-align:left;text-spacing-trim:trim-all}",
            "p{text-align:inherit}" to "p{text-align:start;text-spacing-trim:trim-all}",
            "p{text-align:initial}" to "p{text-align:start;text-spacing-trim:trim-all}",
            "body{text-spacing-trim:space-all}" to "p{text-align:justify;text-spacing-trim:space-all}",
            "p{text-spacing-trim:normal}" to "p{text-align:justify;text-spacing-trim:trim-adjacent}",
            "p{text-spacing-trim:inherit}" to "p{text-align:justify;text-spacing-trim:trim-adjacent}",
            "p{text-spacing-trim:initial}" to "p{text-align:justify;text-spacing-trim:trim-adjacent}",
            "p{text-spacing-trim:unset}" to "p{text-align:justify;text-spacing-trim:trim-adjacent}",
            "p{text-spacing-trim:invalid}" to "p{text-align:justify;text-spacing-trim:trim-adjacent}",
            "p{text-spacing-trim:trim-all}#target{text-spacing-trim:revert}" to
                "p{text-align:justify;text-spacing-trim:trim-adjacent}",
            "p{text-spacing-trim:var(--missing)}" to "p{text-align:justify;text-spacing-trim:trim-adjacent}",
        )
        for ((css, expected) in cases) {
            val actual = harness.fixture("<p id='target'>$text</p>", css)
            assertEquivalent(harness.fixture("<p id='target'>$text</p>", expected), actual, css)
            assertProseSpacingSource(actual, text)
        }
    }

    @Test
    fun `仅颜色装饰的后代继承最终默认owner并保留标点压缩`() {
        val body = "<p>甲乙<span style='color:red;text-decoration:underline;background:yellow'>，丙丁，</span>戊己。庚辛，壬癸。</p>"
        val defaults = harness.fixture(body)
        val explicit = harness.fixture(body, "p{text-align:justify;text-spacing-trim:trim-all}")
        assertEquivalent(explicit, defaults)
        val line = defaults.lines.first()
        assertEquals(4f, assertNotNull(line.spacing).glyphs.getValue(2).reduction, .01f)
        assertEquals(8f, assertNotNull(line.spacing).glyphs.getValue(5).reduction, .01f)
        assertTrue(proseEffectiveStyle(line, 2).color.red > .9f)
        assertProseSpacingSource(defaults, text)
    }

    @Test
    fun `正式正文默认跨页保持断点来源和CFI`() {
        val source = "甲乙丙！丁戊己？庚辛壬。".repeat(6)
        val defaults = harness.fixture("<p>$source</p>", width = 72, height = 64)
        val explicit = harness.fixture("<p>$source</p>",
            "p{text-align:justify;text-spacing-trim:trim-all}", width = 72, height = 64)
        assertTrue(defaults.pages.size > 1)
        assertEquivalent(explicit, defaults)
        assertEquals((4..source.length step 4).toList(), defaults.lines.map { it.endOffset })
        assertProseSpacingSource(defaults, source)
    }

    @Test
    fun `Raw保留作者初始值而正式正文消费默认且两者均尊重显式值`() {
        val raw = harness.fixture("<p>甲，乙</p>", contract = ChapterLayoutContract.RawViewport)
        val publication = harness.fixture("<p>甲，乙</p>")
        assertEquals(60f, raw.lines.single().rect.width, .05f)
        assertEquals(56f, publication.lines.single().rect.width, .05f)
        assertTrue(raw.lines.single().spacing?.glyphs.orEmpty().isEmpty())
        val explicit = harness.fixture("<p>甲，乙</p>", "p{text-spacing-trim:trim-all}",
            contract = ChapterLayoutContract.RawViewport)
        assertEquals(publication.lines.single().rect.width, explicit.lines.single().rect.width, .05f)
        assertProseSpacingSource(raw, "甲，乙")
        assertProseSpacingSource(publication, "甲，乙")
    }

    @Test
    fun `关闭阅读器默认两端对齐仍保留正式标点挤压与来源`() {
        val reader = CssReaderStyle(fontSize = 16f, lineHeightMultiplier = null, justifyUnspecifiedProse = false)
        val defaults = harness.fixture("<p>$text</p>", reader = reader)
        val explicit = harness.fixture("<p>$text</p>",
            "p{text-align:start;text-spacing-trim:trim-all}", reader = reader)
        assertEquivalent(explicit, defaults)
        assertEquals(listOf(6, 12, 15), defaults.lines.map { it.endOffset })
        for ((line, width) in defaults.lines.zip(listOf(108f, 108f, 52f))) {
            assertEquals(20.sp, proseEffectiveStyle(line, 0).fontSize)
            assertEquals(width, line.rect.width, .05f)
            assertTrue(assertNotNull(line.spacing).justifyGaps.isEmpty())
        }
        assertProseSpacingSource(defaults, text)
    }

    @Test
    fun `阅读字号覆盖与显式25px字号40px行高的断行字宽和来源一致`() {
        for (justify in listOf(true, false)) {
            val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = null,
                justifyUnspecifiedProse = justify)
            val actual = harness.fixture("<p>$text</p>", reader = reader)
            val align = if (justify) "justify" else "start"
            val explicit = harness.fixture("<p>$text</p>",
                "body{font-size:25px;line-height:40px}p{text-align:$align;text-spacing-trim:trim-all}")
            assertEquivalent(explicit, actual)
            for ((expected, line) in explicit.lines.zip(actual.lines)) {
                assertEquals(25.sp, proseEffectiveStyle(line, 0).fontSize)
                assertEquals(40f, line.rect.height)
                for (offset in 0 until line.layoutEnd - line.layoutStart) {
                    assertEquals(expected.textLayout.getBoundingBox(expected.layoutStart + offset).width,
                        line.textLayout.getBoundingBox(line.layoutStart + offset).width)
                }
            }
            assertEquals(justify, actual.lines.any { it.spacing?.justifyGaps.orEmpty().isNotEmpty() })
            assertProseSpacingSource(explicit, text)
            assertProseSpacingSource(actual, text)
        }
    }

    @Test
    fun `Raw合同在阅读覆盖后仍保留作者未声明的两项计算初值`() {
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = null)
        val defaults = harness.fixture("<p>$text</p>", reader = reader,
            contract = ChapterLayoutContract.RawViewport)
        val explicit = harness.fixture("<p>$text</p>",
            "p{text-align:start;text-spacing-trim:trim-adjacent}", reader = reader,
            contract = ChapterLayoutContract.RawViewport)
        assertEquivalent(explicit, defaults)
        assertTrue(defaults.lines.all { it.spacing?.justifyGaps.orEmpty().isEmpty() })
        assertProseSpacingSource(defaults, text)
    }

    @Test
    fun `仅显式字词距仍由正式正文独立补齐对齐和标点默认`() {
        val body = "<p>甲乙<span style='color:red'>，丙丁，</span>戊己。庚辛，壬癸。</p>"
        val spacing = "p{letter-spacing:1px;word-spacing:2px;text-justify:auto}"
        val defaults = harness.fixture(body, spacing)
        val explicit = harness.fixture(body, spacing + "p{text-align:justify;text-spacing-trim:trim-all}")
        assertEquivalent(explicit, defaults)
        assertProseSpacingSource(defaults, text)
    }

    @Test
    fun `短边框组件在阅读覆盖前分类且正式分页保留作者对齐和挤压`() {
        for (reader in listOf(null, CssReaderStyle(fontSize = 20f, lineHeightMultiplier = null))) {
            val component = "p{border:1px solid transparent}"
            val body = "<p>甲乙，丙丁，戊己。</p>"
            val defaults = harness.fixture(body, component, reader = reader)
            val explicit = harness.fixture(body,
                component + "p{text-align:start;text-spacing-trim:trim-adjacent}", reader = reader)
            assertEquivalent(explicit, defaults)
            assertTrue(defaults.lines.all { it.spacing?.justifyGaps.orEmpty().isEmpty() })
            assertProseSpacingSource(defaults, "甲乙，丙丁，戊己。")
        }
    }

    @Test
    fun `显式同一计划的内在宽度与正式默认页界相符`() {
        // 现有内在宽入口没有祖先信息；显式样式用于测量，再与正式正文默认分页比较。
        val css = "p{text-align:justify;text-spacing-trim:trim-all}"
        val measured = harness.fixture("<p>甲，乙</p>", css, intrinsic = true)
        val widths = assertNotNull(measured.intrinsic)
        assertEquals(56f, widths.maximum, .01f)
        assertEquals(36f, widths.minimum, .01f)
        val maximum = harness.fixture("<p>甲，乙</p>", width = widths.maximum.toInt())
        val minimum = harness.fixture("<p>甲，乙</p>", width = widths.minimum.toInt())
        assertEquals(widths.maximum, maximum.lines.single().rect.width, .05f)
        assertEquals(listOf(2, 3), minimum.lines.map { it.endOffset })
        assertTrue(minimum.lines.all { it.rect.width <= widths.minimum + .05f })
        assertEquivalent(harness.fixture("<p>甲，乙</p>", css, width = widths.minimum.toInt()), minimum)
        assertProseSpacingSource(maximum, "甲，乙")
        assertProseSpacingSource(minimum, "甲，乙")
    }

    private fun assertEquivalent(expected: ProseSpacingFixture, actual: ProseSpacingFixture, message: String = "") {
        assertEquals(expected.pages.map { it.firstOffset to it.endOffset },
            actual.pages.map { it.firstOffset to it.endOffset }, message)
        assertEquals(expected.pages.map { it.firstCfi to it.endCfi },
            actual.pages.map { it.firstCfi to it.endCfi }, message)
        assertEquals(expected.lines.map { it.firstOffset to it.endOffset },
            actual.lines.map { it.firstOffset to it.endOffset }, message)
        for ((before, after) in expected.lines.zip(actual.lines)) {
            assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi, message)
            assertEquals(before.rect, after.rect, message)
            assertEquals(before.spacing?.fingerprint, after.spacing?.fingerprint, message)
            assertEquals(before.textLayout.spacingWidth(), after.textLayout.spacingWidth(), .01f, message)
        }
    }
}

internal data class ProseSpacingFixture(
    val chapter: EpubChapter,
    val styled: StyledElement,
    val pages: List<ReaderPage>,
    val intrinsic: IntrinsicWidths? = null,
) {
    val lines get() = pages.flatMap { it.lines }
}

/** 资源只从离线固定目录读取，原字节通过正式书内字体租约进入原生测量。 */
internal class ProseSpacingDefaultsHarness {
    private val font by lazy {
        val directory = checkNotNull(System.getenv("EPUB_READER_FONTS_DIR")) { "需要固定离线墨玉字体目录" }
        File(directory, "MoyuSerif-Regular.otf").readBytes().also { bytes ->
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals("31769352272eb94d5544821db34c933850eb37f534fe708c1912ff2335bf5ec8", digest)
        }
    }

    fun fixture(
        body: String, css: String = "", width: Int = 115, height: Int = 400,
        reader: CssReaderStyle? = null,
        contract: ChapterLayoutContract = ChapterLayoutContract.FrozenPublication,
        intrinsic: Boolean = false,
    ): ProseSpacingFixture {
        val base = "@font-face{font-family:ProseMoyu;src:url(prose.otf)}" +
            "html,body,p,div{margin:0;padding:0}body{font:20px/32px ProseMoyu;hyphens:none}" +
            "p{width:${width}px}"
        val entries = (progressBookEntries(listOf(body), base + css) + ("OPS/prose.otf" to font)).toMutableMap()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='prose-font' href='prose.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
        var result: ProseSpacingFixture? = null
        withEpubBook(entries) { book ->
            assertTrue(assertNotNull(book.readFont("OPS/prose.otf")).bytes.contentEquals(font))
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, readerStyle = reader,
                loadResource = book::readResource)
            val platform = desktopReaderFontPlatform()
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
                val widths = if (intrinsic) widths(chapter, styled.root, measurer, lease.resolve, width) else null
                val pages = paginateChapterWithImageMetadata(chapter, styled.root, width + 20, height, measurer,
                    fontFamilyFor = lease.resolve, trimTextEdges = false, checkCancellation = {}, layoutContract = contract)
                assertTrue(lease.resolutions.any { request -> request.loaded.any { it.equals("ProseMoyu", true) } },
                    "同字节字体必须由正式章节租约实际加载")
                result = ProseSpacingFixture(chapter, styled.root, pages, widths)
            } finally {
                lease.close()
                fonts.close()
            }
        }
        return assertNotNull(result)
    }

    private fun widths(chapter: EpubChapter, root: StyledElement, measurer: TextMeasurer,
        resolve: (List<String>) -> androidx.compose.ui.text.font.FontFamily?, width: Int): IntrinsicWidths {
        fun paragraph(node: StyledElement): StyledElement? = if (node.tag == "p") node else
            node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::paragraph)
        val p = assertNotNull(paragraph(root))
        val layout = ParagraphLayout(measurer, ChapterCfiIndex(chapter), resolve, {}, projectRuns = true)
        val content = InlineContent(0)
        content.setParagraphStyle(p.style, width.toFloat())
        fun append(node: StyledElement, scope: InlineScope?) {
            for (child in node.children) when (child) {
                is StyledText -> content.addText(child.text, layout.span(node.style, null), node.style,
                    child.sourcePath, scope)
                is StyledElement -> append(child, InlineScope(child, scope, p.style, layout))
            }
        }
        append(p, null)
        return layout.intrinsicWidths(content.finish(), p.style)
    }
}

internal fun proseEffectiveStyle(line: ReaderLine, offset: Int): SpanStyle {
    val input = line.textLayout.layoutInput
    val local = line.layoutStart + offset
    return input.text.spanStyles.filter { local in it.start until it.end }
        .fold(input.style.toSpanStyle()) { style, range -> style.merge(range.item) }
}

internal fun assertProseSpacingSource(result: ProseSpacingFixture, source: String) {
    assertEquals(source, ChapterTextCoordinates(result.chapter, result.styled).text)
    assertEquals(source, result.pages.joinToString("") { it.sourceText })
    assertEquals(0, result.pages.first().firstOffset)
    assertEquals(source.length, result.pages.last().endOffset)
    result.pages.zipWithNext().forEach { (before, after) -> assertEquals(before.endOffset, after.firstOffset) }
    val cfi = ChapterCfiIndex(result.chapter)
    val index = ChapterPageIndex(result.chapter, result.pages)
    val bandTolerance = .01f
    for ((number, page) in result.pages.withIndex()) {
        assertEquals(number, index.pageForCfi(assertNotNull(page.firstCfi)))
        for (line in page.lines) {
            // 合并沿用首行原点。沿用绘制带的 0.01px 边界容差比较裁剪区域。
            assertTrue(page.textSlices.any { slice ->
                slice.layout === line.textLayout && slice.paintGroupId == line.paintGroupId &&
                    slice.origin.x == line.layoutOrigin.x &&
                    abs(slice.origin.y - line.layoutOrigin.y) < bandTolerance &&
                    slice.top - line.rect.top < bandTolerance && line.rect.bottom - slice.bottom < bandTolerance
            }, "绘制片未覆盖原文行 ${line.firstOffset}..${line.endOffset}")
            for (run in line.sourceRuns) {
                assertEquals(source.substring(run.firstOffset, run.endOffset),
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
