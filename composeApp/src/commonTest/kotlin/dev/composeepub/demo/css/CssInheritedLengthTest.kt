package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import kotlin.test.Test
import kotlin.test.assertEquals

class CssInheritedLengthTest {
    @Test
    fun `继承变量产生的变换使用本元素字号且局部覆盖不影响兄弟`() {
        val css = """
            html { --shift: 2em; --move: translateX(var(--shift)) }
            p { font-size: 10px; transform: var(--move) }
            .first { --shift: 3em; transform: translateX(var(--shift)) }
            .last { font-size: 20px; transform: translateX(2em) }
        """.trimIndent()
        val children = listOf("first", "middle", "last").map {
            EpubElement("p", mapOf("class" to it), emptyList())
        }
        val body = EpubElement("body", emptyMap(), children)
        val chapter = EpubChapter(0, "book.xhtml", EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet("style.css", css)))
        val styled = styleChapter(chapter).children.single() as StyledElement
        val shifts = styled.children.map { (it as StyledElement).style.transforms.single().x?.value }
        assertEquals(listOf<Float?>(30f, 20f, 40f), shifts)
    }
}
