package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** ::first-letter 只保存起源元素首字样式，不生成伪元素子树。 */
class FirstLetterCssTest {
    @Test
    fun `双冒号与单冒号级联保留首字计算样式`() {
        val styled = styled(
            "p:first-letter{color:#0000ff;font-size:28px} p::first-letter{color:#ff0000;line-height:40px}",
        )
        val paragraph = styled.find("p")
        val first = assertNotNull(paragraph.firstLetterStyle)
        assertEquals(0xFFFF0000u, first.color)
        assertEquals(28f, first.fontSize)
        assertEquals(40f, first.lineHeight)
        assertTrue(paragraph.children.none { it is StyledElement && it.source == StyledElementSource.FirstLetter })
        assertTrue(paragraph.children.none { it is StyledElement && it.source == StyledElementSource.Before })
    }

    @Test
    fun `无首字声明时保持空样式且正文树和原文子路径不变`() {
        val styled = styled("p{color:#112233}")
        val paragraph = styled.find("p")
        assertEquals(null, paragraph.firstLetterStyle)
        assertEquals(listOf(0, 0), paragraph.sourcePath)
        assertEquals("首字与后续正文", paragraph.children.filterIsInstance<StyledText>().single().text)
        assertFalse(paragraph.children.any { it is StyledElement && it.source != StyledElementSource.Document })
    }

    @Test
    fun 首字继承已覆盖的正文字号且首行存在时以首行为基准() {
        val reader = CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.6f)
        fun size(rule: String): Float {
            val p = styled("body{font-size:16px}$rule", reader).find("p")
            return assertNotNull(p.firstLetterStyle).fontSize
        }
        assertEquals(22f, size("p::first-letter{color:red}"), .01f)
        assertEquals(44f, size("p::first-letter{font-size:2em}"), .01f)
        assertEquals(22f, size("p{font-size:.8em}p::first-letter{font-size:inherit}"), .01f)
        assertEquals(17.6f, size("p:first-child{font-size:.8em}p::first-letter{font-size:inherit}"), .01f)
        assertEquals(41.25f, size("p::first-line{font-size:125%}p::first-letter{font-size:1.5em}"), .01f)
    }

    @Test
    fun `首字按阅读根字号计算相对长度且固定像素保持原值`() {
        val rem = styled("p::first-letter{font-size:2rem;color:#ff0000}", reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        assertEquals(34f, assertNotNull(rem.find("p").firstLetterStyle).fontSize)
        val same = styled("p{initial-letter:2}p::first-letter{font-size:17px;color:#ff0000}", reader = CssReaderStyle(fontSize = 17f, lineHeightMultiplier = 1.6f))
        assertEquals(17f, assertNotNull(same.find("p").firstLetterStyle).fontSize)
    }

    private fun styled(css: String, reader: CssReaderStyle? = null): StyledElement {
        val path = "OPS/first-letter.xhtml"
        val root = EpubElement(
            "html", emptyMap(), listOf(
                EpubElement("body", emptyMap(), listOf(
                    EpubElement("p", emptyMap(), listOf(EpubText("首字与后续正文"))),
                )),
            ),
        )
        val chapter = EpubChapter(0, path, root, listOf(EpubStyleSheet(path, css)))
        return if (reader == null) styleChapter(chapter, baseFontSize = 16f, baseLineHeight = 20f)
        else styleChapter(chapter, reader, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findOrNull(tag) }
            ?: error("缺少 $tag")

    private fun StyledElement.findOrNull(tag: String): StyledElement? =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findOrNull(tag) }
}
