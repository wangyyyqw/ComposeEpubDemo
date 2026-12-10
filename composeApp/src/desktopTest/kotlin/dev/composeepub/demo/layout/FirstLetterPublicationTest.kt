package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.math.abs

/** ::first-letter 作为原文首字 run 参与公开排版入口，不创建伪元素节点。 */
class FirstLetterPublicationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `首字作者颜色字号行高进入首行run且原文不变`() {
        val text = "首字样式应附着原文首字符并继续排版。"
        val page = paginate(chapter(text, "p::first-letter{color:#ff0000;font-size:32px;line-height:40px}"), 320, 240).single()
        assertEquals(text, page.sourceText)
        val first = page.lines.first().textLayout.layoutInput
        assertTrue(first.text.text.startsWith("首"))
        val style = first.text.spanStyles.lastOrNull { it.start <= 0 && it.end >= 1 }
        assertEquals(Color.Red, style?.item?.color)
        assertTrue(style?.item?.fontSize?.let(::isThirtyTwoPx) == true)
        assertTrue(page.lines.first().rect.height >= 20f)
        val paint = first.text.getStringAnnotations(ReaderPaintAnnotation, 0, 1)
            .lastOrNull()?.item?.let(ReaderPaintStyle::decode)
        assertEquals(Color.Red.toArgb().toUInt(), paint?.color)
        assertTrue(page.lines.none { it.textLayout.layoutInput.text.text == "::first-letter" })
    }

    @Test
    fun `单双冒号级联仅首字生效且组合字符保持原文连续`() {
        val text = " \u0065\u0301clair 首字"
        val css = "p:first-letter{color:#0000ff;font-size:28px} p::first-letter{color:#ff0000}"
        val page = paginate(chapter(text, css), 320, 240).single()
        assertEquals(text.replace(" ", ""), page.sourceText.replace(" ", ""))
        val input = page.lines.first().textLayout.layoutInput
        val first = input.text.spanStyles.lastOrNull { it.item.color == Color.Red }
        assertEquals(Color.Red, first?.item?.color)
        assertTrue((first?.end ?: 0) > (first?.start ?: 0))
        assertEquals(1, page.lines.sumOf { line -> line.textLayout.layoutInput.text.text.count { it == 'e' } })
    }

    @Test
    fun `reader17下rem首字按根字号32且无显式行高随阅读行高`() {
        val text = "首字与后续正文都应完整保留，山川草木甲乙丙丁。"
        val pages = paginate(
            chapter(text, "p::first-letter{font-size:2rem;color:#ff0000}"),
            320, 240, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f),
        )
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val line = pages.flatMap { it.lines }.first { it.textLayout.layoutInput.text.text.startsWith("首") }
        val style = line.textLayout.layoutInput.text.spanStyles.lastOrNull { it.start <= 0 && it.end >= 1 }
        assertTrue(style?.item?.fontSize?.let { isThirtyTwoPx(it, 17f) } == true)
        assertTrue(abs(line.rect.height - 51.2f) < .25f)
    }

    @Test
    fun `initial-letter与首字规则只消费一次并保持CFI端点`() {
        val text = "首字下沉与显式首字规则同时存在时仍只保留一个首字。".repeat(8)
        val chapter = chapter(text, "p{initial-letter:2} p::first-letter{font-size:17px;color:#ff0000}")
        val pages = paginate(chapter, 320, 80, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val cap = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == "首" }
        assertTrue(abs(cap.rect.height - 54.4f) < .25f)
        val capStyle = cap.textLayout.layoutInput.text.spanStyles.lastOrNull { it.start <= 0 && it.end >= 1 }
        assertTrue(capStyle?.item?.fontSize?.value?.let { abs(it - 17f) < .01f } == true)
        assertTrue(pages.all { it.firstCfi != null && it.endCfi != null })
    }

    @Test
    fun `组合字簇首字下沉消费完整e加组合标记并保持原文CFI`() {
        val text = "e\u0301字与后续正文完整保留，山川草木甲乙丙丁。"
        val chapter = chapter(text, "p{initial-letter:2} p::first-letter{font-size:32px;line-height:40px;color:#ff0000}")
        val pages = paginate(chapter, 320, 240, CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val cap = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == "e\u0301" }
        assertTrue(cap.textLayout.layoutInput.text.spanStyles.any { it.start == 0 && it.end >= 2 })
        assertTrue(pages.all { it.firstCfi != null && it.endCfi != null })
    }

    @Test
    fun `reader字号覆盖不冒充首字显式字号`() {
        val text = "首字下沉与reader字号覆盖应保留默认比例，山川草木甲乙丙丁。"
        val reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f)
        val defaultCap = dropCapFontSize(chapter(text, "p{initial-letter:2;font-size:20px}"), reader)
        val decoratedCap = dropCapFontSize(
            chapter(text, "p{initial-letter:2;font-size:20px}p::first-letter{color:#ff0000}"), reader,
        )
        assertEquals(defaultCap, decoratedCap, .01f)
        assertTrue(defaultCap > 40f)
    }

    @Test
    fun `下沉首字保留作者行内显式字号与粗体`() {
        val text = "首字下沉后正文继续完整显示，山川草木甲乙丙丁。"
        val path = "OPS/first-letter-authored-cap.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubElement("span", mapOf("style" to "font-size:14px;font-weight:bold"), listOf(EpubText("首"))),
            EpubText(text.drop(1)),
        ))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path,
            "html,body,p{margin:0;padding:0}body{font-size:16px;line-height:20px}p{initial-letter:2}")))
        val pages = paginate(chapter, 320, 240)
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val cap = pages.flatMap { it.lines }.single { it.textLayout.layoutInput.text.text == "首" }
        val style = cap.textLayout.layoutInput.text.spanStyles.single().item
        assertEquals(14f, style.fontSize.value, .01f)
        assertEquals(700, style.fontWeight?.weight)
    }

    @Test
    fun `生成前缀不会把首字作者样式错误投影到生成内容或正文`() {
        val text = "首字与后续正文都应完整保留，山川草木甲乙丙丁。"
        val pages = paginate(chapter(text, "p::before{content:'前'}p::first-letter{font-size:32px;color:#ff0000}"), 320, 240,
            CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val input = pages.first().lines.first().textLayout.layoutInput
        assertTrue(input.text.text.startsWith("前首"))
        assertTrue(input.text.spanStyles.none { it.item.color == Color.Red })
    }

    @Test
    fun `嵌套粗体首字保留行内作者样式且不错误投影首字规则`() {
        val path = "OPS/first-letter-nested.xhtml"
        val text = "  首字后续内容"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubText("  "),
            EpubElement("span", mapOf("style" to "font-weight:bold"), listOf(EpubText("首"))),
            EpubText("字后续内容"),
        ))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(paragraph)),
        )), listOf(EpubStyleSheet(path, "html,body,p{margin:0;padding:0} body{font-size:16px;line-height:20px} p::first-letter{color:#ff0000;font-size:24px}")))
        val page = paginate(chapter, 320, 240).single()
        assertEquals(text.replace(" ", ""), page.sourceText.replace(" ", ""))
        val first = page.lines.first().textLayout.layoutInput
        assertTrue(first.text.text.contains("首"))
        assertTrue(first.text.spanStyles.none { it.item.color == Color.Red })
        assertTrue(first.text.spanStyles.any { it.item.fontWeight?.weight == 700 })
        assertTrue(page.sourceText.replace(" ", "").contains("首字后续内容"))
    }

    private fun paginate(
        chapter: EpubChapter,
        width: Int,
        height: Int,
        reader: CssReaderStyle? = null,
    ): List<ReaderPage> = paginateChapter(
        chapter,
        if (reader == null) styleChapter(chapter) else styleChapter(chapter, reader, baseFontSize = 16f),
        width,
        height,
        measurer,
        trimTextEdges = false,
    )

    private fun dropCapFontSize(chapter: EpubChapter, reader: CssReaderStyle): Float =
        paginate(chapter, 320, 240, reader).flatMap { it.lines }
            .single { it.textLayout.layoutInput.text.text == "首" }
            .textLayout.layoutInput.text.spanStyles.single().item.fontSize.value

    private fun chapter(text: String, css: String): EpubChapter {
        val path = "OPS/first-letter.xhtml"
        val body = EpubElement("body", emptyMap(), listOf(EpubElement("p", emptyMap(), listOf(EpubText(text)))))
        val base = "html,body,p{margin:0;padding:0} body{font-size:16px;line-height:20px}"
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path, base + css)))
    }

    private fun isThirtyTwoPx(size: androidx.compose.ui.unit.TextUnit, relativeBase: Float = 16f): Boolean =
        (size.isSp && kotlin.math.abs(size.value - 32f) < .01f) ||
            (size.isEm && kotlin.math.abs(size.value * relativeBase - 32f) < .01f)
}
