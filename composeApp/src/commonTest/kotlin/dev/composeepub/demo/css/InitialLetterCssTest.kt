package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class InitialLetterCssTest {
    @Test
    fun `initial letter 只读取首值且默认不继承`() {
        val root = styled(
            """
                p { initial-letter: 2 3 }
                p span { initial-letter: inherit }
            """.trimIndent(),
        )
        assertEquals(2, root.find("p").style.initialLetterLines)
        assertEquals(2, root.find("span").style.initialLetterLines)
        assertEquals(null, root.find("em").style.initialLetterLines)
    }

    @Test
    fun `normal 与非法值不覆盖先前有效声明`() {
        val valid = "p { initial-letter: 3 }"
        for (invalid in listOf("0", "-1", "auto", "3 4 5", "2px", ".8", "2.5")) {
            val root = styled("$valid\np { initial-letter: $invalid !important }")
            assertEquals(3, root.find("p").style.initialLetterLines)
        }
        assertNull(styled("$valid\np { initial-letter: normal !important }").find("p").style.initialLetterLines)
        assertNull(styled("p { initial-letter: .8 }").find("p").style.initialLetterLines)
    }

    @Test
    fun `全局关键字对非继承属性按初始值处理`() {
        for (keyword in listOf("initial", "unset")) {
            val root = styled("p { initial-letter: 2 }\np { initial-letter: $keyword }")
            assertNull(root.find("p").style.initialLetterLines)
        }
        val root = styled("p { initial-letter: 2 }\np em { initial-letter: inherit }")
        assertEquals(2, root.find("em").style.initialLetterLines)
    }

    @Test
    fun 多看下沉与波浪线遵循级联及变量替换() {
        val style = styled("""
            p { --cap:duokan-three-line-caps; -duokan-drop-caps-style:var(--cap)!important;
                initial-letter:2; text-decoration:duokan-wavyline; duokan-text-decoration-color:#333 }
        """.trimIndent()).find("p").style
        assertEquals(3, style.initialLetterLines)
        assertEquals(setOf(CssTextDecorationLine.Underline), style.textDecorationLines)
        assertEquals(CssTextDecorationStyle.Wavy, style.textDecorationStyle)
        assertEquals(0xff333333u, style.textDecorationColor)
    }

    @Test
    fun 多看波浪线简写允许颜色与线宽且拒绝重复的线型() {
        for (name in listOf("text-decoration", "duokan-text-decoration", "-duokan-text-decoration")) {
            val style = styled("""
                p { --wave:DUOKAN-WAVYLINE; $name: #123456 var(--wave) 2px;
                    $name: solid duokan-wavyline; $name: duokan-wavyline dashed;
                    $name: underline duokan-wavyline; $name: duokan-wavyline-x }
            """.trimIndent()).find("p").style
            assertEquals(setOf(CssTextDecorationLine.Underline), style.textDecorationLines)
            assertEquals(CssTextDecorationStyle.Wavy, style.textDecorationStyle)
            assertEquals(0xff123456u, style.textDecorationColor)
            assertEquals(2f, style.backgroundPosition.area.decorationThickness)
        }
    }

    private fun styled(css: String): StyledElement {
        val body = EpubElement(
            "body",
            emptyMap(),
            listOf(
                EpubElement("p", emptyMap(), listOf(EpubText("首"), EpubElement("span", emptyMap(), listOf(EpubText("字"))), EpubElement("em", emptyMap(), listOf(EpubText("文"))))),
            ),
        )
        val chapter = EpubChapter(
            0,
            "OPS/initial-letter.xhtml",
            EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet("OPS/initial-letter.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        findOrNull(tag) ?: error("缺少 $tag")

    private fun StyledElement.findOrNull(tag: String): StyledElement? =
        if (this.tag == tag) this else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findOrNull(tag) }
}
