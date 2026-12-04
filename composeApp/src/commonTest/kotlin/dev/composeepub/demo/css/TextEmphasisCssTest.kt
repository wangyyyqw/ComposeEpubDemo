package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class TextEmphasisCssTest {
    @Test
    fun `默认值为无着重号随文字色并位于上方右侧`() {
        for (style in listOf(CssStyle(), emphasis().style)) {
            assertEquals(CssTextEmphasisStyle.None, style.textEmphasisStyle)
            assertNull(style.textEmphasisString)
            assertNull(style.textEmphasisColor)
            assertEquals(CssTextEmphasisPosition.Over, style.textEmphasisPosition)
        }
    }

    @Test
    fun `五种形状支持单独声明填充和双向顺序`() {
        val shapes = listOf(
            Triple("dot", CssTextEmphasisStyle.Dot, CssTextEmphasisStyle.OpenDot),
            Triple("circle", CssTextEmphasisStyle.Circle, CssTextEmphasisStyle.OpenCircle),
            Triple("double-circle", CssTextEmphasisStyle.DoubleCircle, CssTextEmphasisStyle.OpenDoubleCircle),
            Triple("triangle", CssTextEmphasisStyle.Triangle, CssTextEmphasisStyle.OpenTriangle),
            Triple("sesame", CssTextEmphasisStyle.Sesame, CssTextEmphasisStyle.OpenSesame),
        )
        for ((shape, filled, open) in shapes) {
            for (value in listOf(shape, "filled $shape", "$shape filled")) {
                assertEquals(filled, emphasis("text-emphasis-style:$value").style.textEmphasisStyle, value)
            }
            for (value in listOf("OPEN ${shape.uppercase()}", "$shape open")) {
                assertEquals(open, emphasis("text-emphasis-style:$value").style.textEmphasisStyle, value)
            }
        }
    }

    @Test
    fun `省略形状在计算时解析且后代继承已计算形状`() {
        assertEquals(CssTextEmphasisStyle.OpenCircle, emphasis("text-emphasis:open").style.textEmphasisStyle)
        for (mode in listOf("vertical-rl", "vertical-lr")) {
            assertEquals(CssTextEmphasisStyle.OpenSesame,
                emphasis("text-emphasis:open;writing-mode:$mode").style.textEmphasisStyle, mode)
            assertEquals(CssTextEmphasisStyle.Sesame,
                emphasis("text-emphasis:filled;writing-mode:$mode").style.textEmphasisStyle, mode)
        }
        val sideways = emphasis("text-emphasis:open;writing-mode:vertical-rl;text-orientation:sideways")
        assertEquals(CssTextEmphasisStyle.OpenCircle, sideways.style.textEmphasisStyle)
        val vertical = emphasis("text-emphasis:open;writing-mode:vertical-rl")
        assertEquals(CssTextEmphasisStyle.OpenSesame,
            emphasis("writing-mode:horizontal-tb", vertical).style.textEmphasisStyle)
        val horizontal = emphasis("text-emphasis:open")
        assertEquals(CssTextEmphasisStyle.OpenCircle,
            emphasis("writing-mode:vertical-rl", horizontal).style.textEmphasisStyle)
        assertEquals(CssTextEmphasisStyle.OpenSesame,
            emphasis("writing-mode:vertical-rl;text-emphasis-style:open", horizontal).style.textEmphasisStyle)
    }

    @Test
    fun `简写缺项重置样式和颜色但不重置位置`() {
        val parent = emphasis("text-emphasis:dot red;text-emphasis-position:under left")
        val full = emphasis("text-emphasis:rgba(12, 34, 56, .5) triangle open", parent).style
        assertEquals(CssTextEmphasisStyle.OpenTriangle, full.textEmphasisStyle)
        assertEquals(0x800C2238u, full.textEmphasisColor)
        assertEquals(CssTextEmphasisPosition.UnderLeft, full.textEmphasisPosition)
        val styleOnly = emphasis("text-emphasis:circle", parent).style
        assertEquals(CssTextEmphasisStyle.Circle, styleOnly.textEmphasisStyle)
        assertNull(styleOnly.textEmphasisColor)
        assertEquals(CssTextEmphasisPosition.UnderLeft, styleOnly.textEmphasisPosition)
        val colorOnly = emphasis("text-emphasis:#ABC", parent).style
        assertEquals(CssTextEmphasisStyle.None, colorOnly.textEmphasisStyle)
        assertEquals(0xFFAABBCCu, colorOnly.textEmphasisColor)
        assertEquals(CssTextEmphasisPosition.UnderLeft, colorOnly.textEmphasisPosition)
    }

    @Test
    fun `自定义字符串保留大小写空串和CSS转义`() {
        for ((declaration, expected) in listOf(
            "text-emphasis-style:'AbC😀'" to "AbC😀",
            """text-emphasis:"MiX\41 \1F600 \'\"" red;""" to "MiXA😀'\"",
            """text-emphasis:"A;! B";""" to "A;! B",
            """text-emphasis-style:'\4E2D \1F600 '""" to "中😀",
            "text-emphasis-style:''" to "",
        )) {
            val style = emphasis(declaration).style
            assertEquals(CssTextEmphasisStyle.Custom, style.textEmphasisStyle, declaration)
            assertEquals(expected, style.textEmphasisString, declaration)
        }
    }

    @Test
    fun `继承none和全局关键字同步维护样式字符串与颜色`() {
        val parent = emphasis("text-emphasis:'MiX' orange;text-emphasis-position:under left")
        for (keyword in listOf("inherit", "unset")) {
            val child = emphasis("text-emphasis:$keyword;text-emphasis-position:$keyword", parent).style
            assertEquals(parent.style.textEmphasisStyle, child.textEmphasisStyle, keyword)
            assertEquals("MiX", child.textEmphasisString, keyword)
            assertEquals(parent.style.textEmphasisColor, child.textEmphasisColor, keyword)
            assertEquals(CssTextEmphasisPosition.UnderLeft, child.textEmphasisPosition, keyword)
        }
        assertEquals("MiX", emphasis(parent = parent).style.textEmphasisString)
        val initial = emphasis("text-emphasis:initial;text-emphasis-position:initial", parent).style
        assertEquals(CssTextEmphasisStyle.None, initial.textEmphasisStyle)
        assertNull(initial.textEmphasisString)
        assertNull(initial.textEmphasisColor)
        assertEquals(CssTextEmphasisPosition.Over, initial.textEmphasisPosition)
        val none = emphasis("text-emphasis-style:none", parent).style
        assertEquals(CssTextEmphasisStyle.None, none.textEmphasisStyle)
        assertNull(none.textEmphasisString)
        assertEquals(parent.style.textEmphasisColor, none.textEmphasisColor)
        val reset = emphasis("text-emphasis:none", parent).style
        assertEquals(CssTextEmphasisStyle.None, reset.textEmphasisStyle)
        assertNull(reset.textEmphasisString)
        assertNull(reset.textEmphasisColor)
        assertEquals(CssTextEmphasisPosition.UnderLeft, reset.textEmphasisPosition)
    }

    @Test
    fun `currentcolor继承后仍跟随当前文字色显式颜色独立继承`() {
        val current = emphasis("color:red;text-emphasis:dot currentcolor")
        val blue = emphasis("color:blue", current).style
        assertEquals(0xFF0000FFu, blue.color)
        assertNull(blue.textEmphasisColor)
        val explicit = emphasis("text-emphasis-color:#123456", current)
        assertEquals(0xFF123456u, emphasis("color:blue", explicit).style.textEmphasisColor)
        assertNull(emphasis("text-emphasis-color:CURRENTCOLOR", explicit).style.textEmphasisColor)
        assertNull(emphasis("text-emphasis-color:initial", explicit).style.textEmphasisColor)
    }

    @Test
    fun `位置单值及合法组合保留横排上下和竖排左右`() {
        val positions = listOf(
            "over" to CssTextEmphasisPosition.Over, "right" to CssTextEmphasisPosition.Over,
            "over right" to CssTextEmphasisPosition.Over, "right over" to CssTextEmphasisPosition.Over,
            "under" to CssTextEmphasisPosition.Under, "under right" to CssTextEmphasisPosition.Under,
            "right under" to CssTextEmphasisPosition.Under, "left" to CssTextEmphasisPosition.OverLeft,
            "over left" to CssTextEmphasisPosition.OverLeft, "left over" to CssTextEmphasisPosition.OverLeft,
            "UNDER LEFT" to CssTextEmphasisPosition.UnderLeft, "left under" to CssTextEmphasisPosition.UnderLeft,
        )
        for ((value, expected) in positions) {
            val position = emphasis("text-emphasis-position:$value").style.textEmphasisPosition
            assertEquals(expected, position, value)
            assertEquals(expected == CssTextEmphasisPosition.Over || expected == CssTextEmphasisPosition.OverLeft,
                position.isOver, value)
            assertEquals(!position.isOver, position.isUnder, value)
            assertEquals("left" in value.lowercase(), position.isVerticalLeft, value)
        }
    }

    @Test
    fun `非法声明不覆盖先前有效值`() {
        val valid = "text-emphasis:open dot #123456;text-emphasis-position:under left;"
        for (value in listOf("none dot", "filled filled", "open filled", "dot circle", "dot dot", "normal",
            "inherit dot", "'A' dot", "'A'filled", "unquoted", "'' ''")) {
            assertEquals(CssTextEmphasisStyle.OpenDot,
                emphasis(valid + "text-emphasis-style:$value !important").style.textEmphasisStyle, value)
        }
        for (value in listOf("dot red blue", "none dot red", "open sesame left", "'A' filled red")) {
            val style = emphasis(valid + "text-emphasis:$value !important").style
            assertEquals(CssTextEmphasisStyle.OpenDot, style.textEmphasisStyle, value)
            assertEquals(0xFF123456u, style.textEmphasisColor, value)
        }
        for (value in listOf("over under", "left right", "under under", "over over", "under left left",
            "under unknown", "unknown", "auto", "inherit left")) {
            assertEquals(CssTextEmphasisPosition.UnderLeft,
                emphasis(valid + "text-emphasis-position:$value !important").style.textEmphasisPosition, value)
        }
        for (value in listOf("notacolor", "red blue", "currentcolor red")) {
            assertEquals(0xFF123456u,
                emphasis(valid + "text-emphasis-color:$value !important").style.textEmphasisColor, value)
        }
    }

    @Test
    fun `正式章节级联处理重要性并保留原文来源`() {
        val text = EpubText("前😀后")
        val child = EpubElement("p", mapOf("id" to "child", "style" to "text-emphasis:none"), listOf(text))
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(child))))
        val css = """
            body { text-emphasis:'AbC' orange; text-emphasis-position:under left }
            #child { text-emphasis:triangle red }
            p { text-emphasis:dot blue !important }
        """.trimIndent()
        val chapter = EpubChapter(0, "OPS/emphasis.xhtml", root, listOf(EpubStyleSheet("OPS/emphasis.css", css)))
        val styled = (styleChapter(chapter).children.single() as StyledElement).children.single() as StyledElement
        assertEquals(CssTextEmphasisStyle.Dot, styled.style.textEmphasisStyle)
        assertNull(styled.style.textEmphasisString)
        assertEquals(0xFF0000FFu, styled.style.textEmphasisColor)
        assertEquals(CssTextEmphasisPosition.UnderLeft, styled.style.textEmphasisPosition)
        assertEquals(listOf(0, 0), styled.sourcePath)
        assertEquals(StyledText(text.text, listOf(0, 0, 0)), styled.children.single())
    }

    private fun emphasis(source: String = "", parent: ComputedCss = ComputedCss(CssStyle(), null)): ComputedCss {
        val cascade = CssCascade()
        cascade.add(parseCssDeclarations(source), CssOrigin.Author)
        return CssStyleComputer(cascade, parent, null, DEFAULT_FONT_SIZE).compute()
    }
}
