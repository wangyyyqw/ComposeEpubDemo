package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CssAliasParityTest {
    @Test
    fun 多看渐变保留最前面的命名颜色和函数颜色() {
        assertEquals(0xFFFF0000u, paragraph("duokan-text-fill:linear-gradient(to right, red 30%, #fff)").color)
        assertEquals(0xFF00FF00u, paragraph("-duokan-text-fill:linear-gradient(hwb(120 0% 0%)30%, #fff)").color)
        assertEquals(0xFF00BC00u, paragraph("--a:color(srgb-linear 0 .5 0);duokan-text-fill:linear-gradient(var(--a),blue)").color)
    }

    @Test
    fun 多看正文间距与对齐按标准盒模型解析() {
        val style = paragraph("""
            -duokan-text-indent:2em; duokan-paragraph-align:center; -duokan-margin-before:12px;
            duokan-margin-after:6px; duokan-padding-before:3px; -duokan-padding-after:4px;
            duokan-break-inside:avoid; duokan-line-height:1.5; duokan-letter-spacing:1px;
            -duokan-font-weight:bold; vertical-align:duokan-middle-line
        """)
        assertEquals(32f, style.textIndent)
        assertEquals(CssTextAlign.Center, style.textAlign)
        assertEquals(12f, style.margin.top.value)
        assertEquals(6f, style.margin.bottom.value)
        assertEquals(3f, style.padding.top.value)
        assertEquals(4f, style.padding.bottom.value)
        assertTrue(style.breakInsideAvoid)
        assertEquals(24f, style.lineHeight)
        assertEquals(1f, style.letterSpacing)
        assertEquals(700, style.fontWeight)
        assertEquals(CssVerticalAlign.Middle, style.verticalAlign)
    }

    @Test
    fun 同槽级联保留重要性与声明顺序() {
        assertEquals(CssTextAlign.Right, paragraph("duokan-paragraph-align:center; text-align:right").textAlign)
        assertEquals(CssTextAlign.Center, paragraph("text-align:right; -DUOKAN-PARAGRAPH-ALIGN:center").textAlign)
        assertEquals(CssTextAlign.Left, paragraph("duokan-text-align:left!important; text-align:right").textAlign)
        assertEquals(8f, paragraph("margin:8px!important;duokan-margin-before:1px").margin.top.value)
        assertEquals(5f, paragraph("direction:rtl; -webkit-padding-start:5px").padding.right.value)
        assertEquals(7f, paragraph("webkit-margin-end:7px").margin.right.value)
    }

    @Test
    fun 多看填色取首色且兼容变量和标准颜色覆盖() {
        assertEquals(0xffffd700u, paragraph("-duokan-text-fill:linear-gradient(#ffd700, #b0904d)").color)
        assertEquals(0xff010203u, paragraph("duokan-text-fill:linear-gradient(30deg, rgb(1,2,3), #fff)").color)
        val css = "--Color:#024;duokan-text-fill:linear-gradient(var(--Color), #eed)!important; color:red"
        assertEquals(0xff002244u, paragraph(css).color)
        assertEquals(0xff112233u, paragraph("duokan-text-color:#000; color:#123").color)
    }

    @Test
    fun 旧方向与字向分别参与级联且保留标准属性语义() {
        for ((value, expected) in listOf("rl" to CssWritingMode.VerticalRl,
            "lr" to CssWritingMode.VerticalLr, "tb" to CssWritingMode.HorizontalTb)) {
            val style = paragraph("-duokan-block-progression:$value; duokan-text-orientation:upright")
            assertEquals(expected, style.writingMode)
            assertEquals(CssTextOrientation.Upright, style.textOrientation)
        }
        assertEquals(CssWritingMode.HorizontalTb, paragraph("writing-mode:lr").writingMode)
        assertEquals(CssWritingMode.VerticalRl, paragraph("writing-mode:tb").writingMode)
        assertEquals(CssWritingMode.VerticalLr, paragraph("--Mode:lr;-epub-writing-mode:var(--Mode)").writingMode)
        assertEquals(CssWritingMode.VerticalRl, paragraph("webkit-writing-mode:vertical").writingMode)
        val vertical = paragraph("-epub-writing-mode:vertical-rl;-webkit-text-combine:all;-epub-text-orientation:sideways")
        assertEquals(CssWritingMode.VerticalRl, vertical.writingMode)
        assertEquals(CssTextCombineUpright.All, vertical.textCombineUpright)
        assertEquals(CssTextOrientation.Sideways, vertical.textOrientation)
    }

    @Test
    fun 多看与旧前缀的着重号及变换使用标准解析器() {
        val standard = parseCssDeclarations("text-emphasis:open circle #135;text-emphasis-position:under")
        for (prefix in listOf("-duokan-", "epub-", "-webkit-")) {
            assertEquals(standard, parseCssDeclarations("${prefix}text-emphasis:open circle #135;${prefix}text-emphasis-position:under"))
        }
        val transform = "transform:translateX(10px);transform-origin:50% 20%;filter:grayscale(1)"
        assertEquals(parseCssDeclarations(transform), parseCssDeclarations("-webkit-" + transform.replace(";", ";-webkit-")))
    }

    @Test
    fun 多看填色和标准颜色共用色彩空间解析与无效值回退() {
        val tone = "oklch(60% 25% .5turn)"
        assertEquals(0xFF239382u, paragraph("color:red;--ink:$tone;duokan-text-fill:var(--ink)").color)
        assertEquals(0xFF239382u, paragraph("color:$tone;color:rgb(12f 0 0)!important").color)
        val fill = "linear-gradient(color(display-p3 .7 .4 .2), lab(60 25 -25))"
        assertEquals(0xFFBF6123u, paragraph("-duokan-text-fill:$fill").color)
    }

    @Test
    fun 展开变量后颜色分量和透明度分别参与计算() {
        val style = paragraph("--red:109;--alpha:12;--pair:175,175;" +
            "color:rgb(calc(var(--red) * 2 + 1) 175 175 / calc(var(--alpha) / 100));" +
            "background:rgba(calc(var(--red) + 110),var(--pair),calc(var(--alpha) * 1%))")
        assertEquals(0x1FDBAFAFu, style.color)
        assertEquals(style.color, style.backgroundColor)
    }

    @Test
    fun 标题纠错不影响复用相同规则的正文() {
        val nodes = listOf("cover kt", "kt", "kt SubTitle2", "kt", "chapter-title kt", "preface-title kt", "kt uncovered")
            .map { EpubElement("p", mapOf("class" to it), listOf(EpubText("文字"))) }
        val root = EpubElement("body", emptyMap(), nodes)
        val sheet = EpubStyleSheet("c.css", "body{text-align:justify}.kt{text-align:ENNTER}")
        val styled = styleChapter(EpubChapter(0, "c.xhtml", root, listOf(sheet)), baseFontSize = 16f)
        for ((index, child) in styled.children.withIndex()) {
            val expected = if (index in listOf(1, 3, 6)) CssTextAlign.Justify else CssTextAlign.Center
            assertEquals(expected, (child as StyledElement).style.textAlign, nodes[index].attributes.toString())
        }
    }

    @Test
    fun 标题只在缺少有效声明且方向唯一时纠错() {
        fun alignment(inline: String, rule: String = "text-align:ennter!important"): CssTextAlign {
            val heading = EpubElement("h2", mapOf("style" to inline), listOf(EpubText("标题")))
            val root = EpubElement("body", emptyMap(), listOf(heading))
            val sheet = EpubStyleSheet("c.css", "body{text-align:justify}h2{$rule}")
            val styled = styleChapter(EpubChapter(0, "c.xhtml", root, listOf(sheet)), baseFontSize = 16f)
            return (styled.children.single() as StyledElement).style.textAlign
        }
        assertEquals(CssTextAlign.Right, alignment("text-align:right"))
        assertEquals(CssTextAlign.Justify, alignment("text-align:rihgt"))
        assertEquals(CssTextAlign.Center, alignment("text-align:cenetr"))
        assertEquals(CssTextAlign.Justify, alignment("text-align:leftr", ""))
        assertEquals(CssTextAlign.Right, alignment("text-align:rihgt", ""))
        for (typo in listOf("letf", "lrft", "lft")) {
            assertEquals(CssTextAlign.Left, alignment("text-align:$typo", ""))
        }
        for (typo in listOf("cener", "cenetr", "centre")) {
            assertEquals(CssTextAlign.Center, alignment("text-align:$typo", ""))
        }
    }

    private fun paragraph(declarations: String): CssStyle {
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText("正文")))
        val root = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, "c.xhtml", root, listOf(EpubStyleSheet("c.css", "p { $declarations }")))
        return (styleChapter(chapter, baseFontSize = 16f).children.single() as StyledElement).style
    }
}
