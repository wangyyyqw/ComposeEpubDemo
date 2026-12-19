package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextSpacingTrim
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

/** 对齐冻结聚合器提升子块和块伪元素触发的匿名正文片段。 */
class ProseFragmentDefaultsTest {
    private val text = "正文片段中的标点，必须保留作者排版。".repeat(4)

    @Test
    fun `提升行内span使前后正文保留作者默认而隐藏和普通span仍是正文`() {
        val span = EpubElement("span", mapOf("id" to "fragment"), listOf(EpubText("提升内容。")))
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text), span, EpubText(text)))
        for (reader in listOf(null, CssReaderStyle(fontSize = 30f))) {
            for ((declaration, defaults) in listOf("" to true, "display:none" to true, "display:block" to false)) {
                val projected = projectedParagraph(paragraph, "#fragment{$declaration}", reader)
                assertEquals(if (defaults) CssTextAlign.Justify else CssTextAlign.Start,
                    projected.style.textAlign, declaration)
                assertEquals(if (defaults) CssTextSpacingTrim.TrimAll else CssTextSpacingTrim.TrimAdjacent,
                    projected.style.textSpacingTrim, declaration)
                if (!defaults) {
                    val fragment = projected.children.filterIsInstance<StyledElement>().single()
                    assertEquals(CssTextSpacingTrim.TrimAdjacent, fragment.style.textSpacingTrim)
                }
            }
        }
    }

    @Test
    fun `块伪元素使宿主正文匿名化而行内及脱流伪元素不屏蔽正文默认`() {
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text)))
        for (reader in listOf(null, CssReaderStyle(fontSize = 30f))) {
            for (display in listOf("block", "flex", "list-item", "inline", "block;position:absolute")) {
                val projected = projectedParagraph(paragraph, "p::before{content:'前缀。';display:$display}", reader)
                val block = display in setOf("block", "flex", "list-item")
                assertEquals(if (block) CssTextAlign.Start else CssTextAlign.Justify,
                    projected.style.textAlign, display)
                assertEquals(if (block) CssTextSpacingTrim.TrimAdjacent else CssTextSpacingTrim.TrimAll,
                    projected.style.textSpacingTrim, display)
                val generated = projected.children.filterIsInstance<StyledElement>()
                    .single { it.source == StyledElementSource.Before }
                val inherited = display == "inline"
                assertEquals(if (inherited) CssTextSpacingTrim.TrimAll else CssTextSpacingTrim.TrimAdjacent,
                    generated.style.textSpacingTrim, display)
            }
        }
    }

    @Test
    fun `行内后缀的块伪元素不冒充宿主直接生成子项`() {
        val span = EpubElement("span", emptyMap(), listOf(EpubText(text)))
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text), span))
        val projected = projectedParagraph(paragraph, "span::before{content:'前缀。';display:block}", null)
        assertEquals(CssTextAlign.Justify, projected.style.textAlign)
        assertEquals(CssTextSpacingTrim.TrimAll, projected.style.textSpacingTrim)
    }

    @Test
    fun `正文空白与结构短文裁切复用Dart的NEL和BOM规则`() {
        for (reader in listOf(null, CssReaderStyle(fontSize = 30f))) {
            val empty = EpubElement("p", emptyMap(), listOf(EpubText("\u0085\ufeff")))
            val blank = projectedParagraph(empty, "", reader)
            assertEquals(CssTextAlign.Start, blank.style.textAlign)
            assertEquals(CssTextSpacingTrim.TrimAdjacent, blank.style.textSpacingTrim)
            val short = EpubElement("p", emptyMap(), listOf(EpubText("\u0085\ufeff短文\ufeff\u0085")))
            val structured = projectedParagraph(short, "p{padding-left:1px}", reader)
            assertEquals(CssTextAlign.Start, structured.style.textAlign)
            assertEquals(CssTextSpacingTrim.TrimAdjacent, structured.style.textSpacingTrim)
        }
    }

    @Test
    fun 行内伪内容和浮动只取消行尾补齐且隐藏浮动保留资格() {
        val span = EpubElement("span", emptyMap(), listOf(EpubText("侧注")))
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text), span))
        val cases = listOf(
            "" to true,
            "p::after{content:'。'}" to false,
            "span{float:right}" to false,
            "span{display:none;float:right}" to true,
        )
        for (reader in listOf(null, CssReaderStyle(fontSize = 24f))) {
            for ((css, fill) in cases) {
                val block = projectedParagraph(paragraph, css, reader)
                assertEquals(fill, block.allowsProseLineFill, css)
                assertEquals(CssTextAlign.Justify, block.style.textAlign, css)
                assertEquals(CssTextSpacingTrim.TrimAll, block.style.textSpacingTrim, css)
            }
        }
    }

    private fun projectedParagraph(content: EpubElement, css: String, reader: CssReaderStyle?): StyledElement {
        val path = "OPS/fragment.xhtml"
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(content))))
        val chapter = EpubChapter(0, path, root,
            listOf(EpubStyleSheet(path, "body{font-size:20px;line-height:32px}$css")))
        val styled = prepareChapterStyles(chapter, readerStyle = reader).root
        return applyProseSpacingDefaults(styled).children.filterIsInstance<StyledElement>().single()
            .children.filterIsInstance<StyledElement>().single()
    }
}
