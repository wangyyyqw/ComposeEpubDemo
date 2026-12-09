package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.ceil

class CssTextAutospaceLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `显式自动间距参与正式断行测量且绘制文本和来源保持一致`() {
        val text = "中A中A中A中A中A中A中A中A中A中A中A中A中A中A中A中A"
        val plain = pages(text, "none")
        val spaced = pages(text, "normal")

        assertTrue(spaced.sumOf { it.lines.size } > plain.sumOf { it.lines.size })
        assertEquals(text, spaced.joinToString("") { it.sourceText })
        assertEquals(plain.joinToString("") { it.sourceText }, spaced.joinToString("") { it.sourceText })
        assertTrue(spaced.flatMap { it.lines }.any { line ->
            line.textLayout.layoutInput.text.spanStyles.any { it.item.letterSpacing.isSp && it.item.letterSpacing.value == 2.25f }
        })
    }

    @Test
    fun `自动间距边界换行后不把间距计入行尾`() {
        val style = TextStyle(fontFamily = FontFamily.Serif, fontSize = 18.sp)
        val cjk = measurer.measure(AnnotatedString("中"), style = style, softWrap = false)
        val maxWidth = ceil(cjk.getLineRight(0)).toInt()
        val lines = pages("中A", "normal", maxWidth.toFloat()).flatMap { it.lines }

        assertEquals(2, lines.size)
        assertEquals("中", lines.first().textLayout.layoutInput.text.text)
        assertEquals(cjk.getLineRight(0), lines.first().rect.width, 0.01f)
        assertEquals("中A", pages("中A", "normal", maxWidth.toFloat()).joinToString("") { it.sourceText })
        for (alignment in listOf("center", "right")) {
            val width = maxWidth + 7f
            val referenceLines = pages("中A", "none", width, alignment).flatMap { it.lines }
            val adjustedLines = pages("中A", "normal", width, alignment).flatMap { it.lines }
            assertEquals(2, referenceLines.size)
            assertEquals(2, adjustedLines.size)
            val reference = referenceLines.first()
            val adjusted = adjustedLines.first()
            assertEquals(reference.rect.left, adjusted.rect.left, 0.01f,
                "$alignment ref=${reference.rect}, auto=${adjusted.rect}, origins=${reference.layoutOrigin}/${adjusted.layoutOrigin}")
        }
    }

    @Test
    fun `自动间距跳过 Ruby 基文范围两端并保留相邻普通边界`() {
        val path = "EPUB/chapter.xhtml"
        val ruby = EpubElement("ruby", emptyMap(), listOf(
            EpubText("A"), EpubElement("rt", emptyMap(), listOf(EpubText("エー"))),
        ))
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText("中"), ruby, EpubText("文B")))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(
            EpubStyleSheet(path, "html,body,p{margin:0;padding:0} p{width:200px;font-family:serif;font-size:18px;line-height:24px;text-autospace:normal}"),
        ))

        val lines = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 240, 800, measurer,
            trimTextEdges = false).flatMap { it.lines }

        assertEquals(1, lines.size)
        val text = lines.single().textLayout.layoutInput.text
        assertEquals("中A文B", text.text)
        val autoSpacedRanges = text.spanStyles
            .filter { it.item.letterSpacing.isSp && it.item.letterSpacing.value == 2.25f }
            .map { it.start to it.end }
        assertEquals(listOf(2 to 3), autoSpacedRanges)
    }

    @Test
    fun `混合字号关闭整段自动间距且保留作者字距`() {
        val body = "<p>中A中A<span style='font-size:24px'>文B</span>中A中A</p>"
        val css = "p{letter-spacing:1.5px}"
        val spaced = authoredPages(body, css)
        val plain = authoredPages(body, css, "none")

        assertSameLines(plain.flatMap { it.lines }, spaced.flatMap { it.lines })
        assertEquals("中A中A文B中A中A", spaced.joinToString("") { it.sourceText })
        assertTrue(spaced.flatMap { it.lines }.flatMap { it.textLayout.layoutInput.text.spanStyles }
            .all { it.item.letterSpacing.value == 1.5f })
    }

    @Test
    fun `纯延迟空白的字号标记不关闭自动间距而真实正文run仍关闭`() {
        val body = "<p>中A<span style='font-size:24px'> </span>中A</p>"
        val spaced = authoredPages(body).single()
        val plain = authoredPages(body, autospace = "none").single()
        val line = spaced.lines.single()
        val text = line.textLayout.layoutInput.text

        assertEquals("中A 中A", spaced.sourceText)
        assertEquals("中A 中A", text.text)
        assertEquals(listOf(0 to 1, 3 to 4), text.spanStyles
            .filter { it.item.letterSpacing.isSp && it.item.letterSpacing.value == 2.25f }
            .map { it.start to it.end })
        assertTrue(line.rect.width > plain.lines.single().rect.width)
        assertEquals(plain.lines.single().sourceRuns, line.sourceRuns)

        val mixed = "<p>中A<span style='font-size:24px'> 文B </span>中A</p>"
        val mixedSpaced = authoredPages(mixed).flatMap { it.lines }
        assertSameLines(authoredPages(mixed, autospace = "none").flatMap { it.lines }, mixedSpaced)
        assertTrue(mixedSpaced.flatMap { it.textLayout.layoutInput.text.spanStyles }
            .none { it.item.letterSpacing.value == 2.25f })
    }

    @Test
    fun `覆盖全文的字号run仍与段落根比较且续页不恢复自动间距`() {
        val body = "<p><span style='font-size:24px'>${"中A".repeat(40)}</span></p>"
        val spaced = authoredPages(body, width = 70, height = 80)
        val plain = authoredPages(body, autospace = "none", width = 70, height = 80)

        assertTrue(spaced.size > 1)
        assertSameLines(plain.flatMap { it.lines }, spaced.flatMap { it.lines })
        assertEquals("中A".repeat(40), spaced.joinToString("") { it.sourceText })
        assertTrue(spaced.flatMap { it.lines }.flatMap { it.textLayout.layoutInput.text.spanStyles }
            .none { it.item.letterSpacing.value == 3f })
    }

    @Test
    fun `只有颜色装饰背景的run保留自动间距`() {
        val body = "<p>中A<span style='color:red;text-decoration:underline;background-color:yellow'>中A</span>中A</p>"
        val spaced = authoredPages(body, "p{letter-spacing:1.5px}").single().lines.single()
        val plain = authoredPages(body, "p{letter-spacing:1.5px}", "none").single().lines.single()

        assertTrue(spaced.rect.width > plain.rect.width)
        assertTrue(spaced.textLayout.layoutInput.text.spanStyles.any { it.item.letterSpacing.value == 3.75f })
        assertEquals(plain.sourceRuns, spaced.sourceRuns)
    }

    @Test
    fun `普通span与显式display inline按冻结默认值分别判定`() {
        val ordinary = authoredPages("<p>中A<span>中A</span>中A</p>").single().lines.single()
        val explicitBody = "<p>中A<span style='display:inline;color:red'>中A</span>中A</p>"
        val explicit = authoredPages(explicitBody).single().lines.single()
        val plain = authoredPages(explicitBody, autospace = "none").single().lines.single()

        assertTrue(ordinary.textLayout.layoutInput.text.spanStyles.any { it.item.letterSpacing.value == 2.25f })
        assertSameLines(listOf(plain), listOf(explicit))
        assertTrue(explicit.textLayout.layoutInput.text.spanStyles.none { it.item.letterSpacing.value == 2.25f })
    }

    @Test
    fun `字重字距行高基线及其他布局声明关闭整段自动间距`() {
        val declarations = listOf(
            "font-weight:700", "font-style:italic", "font-family:sans-serif", "letter-spacing:1px",
            "word-spacing:3px", "line-height:30px", "vertical-align:2px", "font-stretch:120%",
            "font-size-adjust:0.6", "text-align:right", "text-indent:2px", "text-transform:uppercase",
            "white-space:nowrap", "tab-size:4", "word-break:break-all", "overflow-wrap:anywhere",
            "line-break:loose", "text-autospace:none",
        )
        for (declaration in declarations) {
            val body = "<p>中A<span style='$declaration'>文B</span>中A</p>"
            val spaced = authoredPages(body).flatMap { it.lines }
            assertTrue(spaced.isNotEmpty(), declaration)
            assertTrue(spaced.flatMap { it.textLayout.layoutInput.text.spanStyles }
                .none { it.item.letterSpacing.value == 2.25f }, declaration)
        }
    }

    @Test
    fun `表格格内段落同样区分布局run与绘制run`() {
        fun body(style: String) = "<table><tr><td><p>中A<span style='$style'>文B</span>中A</p></td></tr></table>"
        val mixed = body("font-size:24px")
        val spaced = authoredPages(mixed).flatMap { it.tableLines }
        val plain = authoredPages(mixed, autospace = "none").flatMap { it.tableLines }
        assertTrue(spaced.isNotEmpty())
        assertSameLines(plain, spaced)
        assertTrue(spaced.flatMap { it.textLayout.layoutInput.text.spanStyles }
            .none { it.item.letterSpacing.value == 2.25f || it.item.letterSpacing.value == 3f })

        val paint = authoredPages(body("color:red;text-decoration:underline;background-color:yellow"))
            .flatMap { it.tableLines }
        assertTrue(paint.flatMap { it.textLayout.layoutInput.text.spanStyles }
            .any { it.item.letterSpacing.value == 2.25f })
    }

    @Test
    fun `同字节正式正文未声明自动间距为none而显式normal进入最终字距`() {
        val harness = ProseSpacingDefaultsHarness()
        val source = "中A中A中A"
        val defaults = harness.fixture("<p>$source</p>", width = 200)
        val disabled = harness.fixture("<p>$source</p>", "p{text-autospace:none}", width = 200)
        val normal = harness.fixture("<p>$source</p>", "p{text-autospace:normal}", width = 200)
        val before = defaults.lines.single()
        val after = normal.lines.single()
        assertEquals(disabled.lines.single().rect, before.rect)
        assertEquals(before.rect.width + 5 * 2.5f, after.rect.width, .05f)
        for (offset in 0..4) {
            assertEquals(0f, proseEffectiveStyle(before, offset).letterSpacing.value, .01f)
            assertEquals(2.5f, proseEffectiveStyle(after, offset).letterSpacing.value, .01f)
        }
        assertEquals(before.sourceRuns, after.sourceRuns)
        assertProseSpacingSource(defaults, source)
        assertProseSpacingSource(normal, source)
    }

    @Test
    fun `仅改变挤压模式的真实run关闭整段自动间距且别名和绘制run保持资格`() {
        val harness = ProseSpacingDefaultsHarness()
        val source = "中A文B中A"
        val css = "p{text-autospace:normal;text-spacing-trim:normal}"
        val mixed = "<p>中A<span style='text-spacing-trim:trim-all'>文B</span>中A</p>"
        val disabled = harness.fixture(mixed, "$css p{text-autospace:none}", width = 200)
        val actual = harness.fixture(mixed, css, width = 200)
        assertEquals(disabled.lines.single().rect, actual.lines.single().rect)
        for (offset in source.indices) {
            assertEquals(0f, proseEffectiveStyle(actual.lines.single(), offset).letterSpacing.value, .01f)
        }
        val aliases = harness.fixture(
            "<p>中A<span style='text-spacing-trim:trim-adjacent;color:red;text-decoration:underline'>文B</span>中A</p>",
            css, width = 200)
        assertEquals(actual.lines.single().rect.width + 5 * 2.5f, aliases.lines.single().rect.width, .05f)
        assertEquals(2.5f, proseEffectiveStyle(aliases.lines.single(), 2).letterSpacing.value, .01f)
        val whole = "<p><span style='text-spacing-trim:trim-all'>${"中A".repeat(40)}</span></p>"
        val continued = harness.fixture(whole, css, width = 70, height = 64)
        val plain = harness.fixture(whole, "$css p{text-autospace:none}", width = 70, height = 64)
        assertTrue(continued.pages.size > 1)
        assertSameLines(plain.lines, continued.lines)
        assertEquals(plain.lines.map { it.spacing?.fingerprint }, continued.lines.map { it.spacing?.fingerprint })
        assertProseSpacingSource(actual, source)
        assertProseSpacingSource(aliases, source)
        assertProseSpacingSource(continued, "中A".repeat(40))
    }

    private fun assertSameLines(expected: List<ReaderLine>, actual: List<ReaderLine>) {
        assertEquals(expected.size, actual.size)
        for ((before, after) in expected.zip(actual)) {
            assertEquals(before.firstOffset to before.endOffset, after.firstOffset to after.endOffset)
            assertEquals(before.rect.width, after.rect.width, .001f)
            assertEquals(before.rect.left, after.rect.left, .001f)
        }
    }

    private fun authoredPages(body: String, css: String = "", autospace: String = "normal",
        width: Int = 450, height: Int = 800): List<ReaderPage> {
        val baseCss = "html,body,p,table,tr,td{margin:0;padding:0} " +
            "p,td{font-family:serif;font-size:18px;line-height:24px;text-autospace:$autospace} " +
            "p{width:${width}px} table{width:${width}px;border-spacing:0;table-layout:fixed} "
        var result = emptyList<ReaderPage>()
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), width + 20, height,
                measurer, trimTextEdges = false)
        }
        return result
    }

    private fun pages(text: String, autospace: String, width: Float = 90f, alignment: String = "left"): List<ReaderPage> {
        val path = "EPUB/chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text)))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(
            EpubStyleSheet(path, "html,body,p{margin:0;padding:0} p{width:${width}px;font-family:serif;font-size:18px;line-height:24px;text-autospace:$autospace;text-align:$alignment}"),
        ))
        return paginateChapter(chapter, styleChapter(chapter, baseLineHeight = null), 100, 800, measurer, trimTextEdges = false)
    }
}
