package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TextShadowCssTest {
    @Test
    fun 背景简写继承和覆盖不重置文字阴影定位裁剪或图片适配() {
        val tree = style("""
            body { background:blue; text-shadow:1px 2px red }
            p { position:relative; left:7px; z-index:4; overflow:hidden; object-fit:contain }
            .inherit { background:inherit }
            .none { background:none }
            .alias { background:red; background-position:30% 40% }
        """)
        val original = tree.findTag("p").style
        assertEquals(1, original.textShadows.size)
        assertEquals(CssLength(7f), original.positionOffsets?.left)
        assertEquals(4, original.zIndex)
        assertTrue(original.clipOverflow)
        assertEquals(CssObjectFit.Contain, original.objectFit)
        assertEquals(0xff0000ffu, tree.findClass("inherit").style.backgroundColor)
        assertEquals(0xffff0000u, tree.findClass("alias").style.backgroundColor)
        for (name in listOf("inherit", "none", "alias")) {
            val changed = tree.findClass(name).style
            assertEquals(original.textShadows, changed.textShadows)
            assertEquals(original.positionOffsets, changed.positionOffsets)
            assertEquals(original.zIndex, changed.zIndex)
            assertEquals(original.clipOverflow, changed.clipOverflow)
            assertEquals(original.objectFit, changed.objectFit)
        }
    }

    @Test
    fun `text-shadow保留全部层并按字号解算长度`() {
        val style = style(
            "p { font-size: 20px; text-shadow: .3em 3px 0 red, -6px -4px 2px rgba(0, 0, 255, .5) }",
        )
        val shadows = style.findTag("p").style.textShadows
        assertEquals(2, shadows.size)
        assertEquals(6f, shadows[0].x)
        assertEquals(3f, shadows[0].y)
        assertEquals(0f, shadows[0].blur)
        assertEquals(0xFFFF0000u, shadows[0].color)
        assertEquals(-6f, shadows[1].x)
        assertEquals(-4f, shadows[1].y)
        assertEquals(2f, shadows[1].blur)
        assertEquals(0x800000FFu, shadows[1].color)
    }

    @Test
    fun `none清除继承且非法层列表不覆盖既有声明`() {
        val root = style(
            "body { text-shadow: 1px 2px red; text-shadow: 1px red, 2px 3px blue }" +
                " .inherit { text-shadow: inherit } .none { text-shadow: none }" +
                " .alias { duokan-text-shadow: 2px 1px green, -2px -1px blue }",
        )
        val paragraph = root.findTag("p").style
        assertEquals(1, paragraph.textShadows.size)
        assertEquals(0xFFFF0000u, paragraph.textShadows.single().color)
        assertEquals(paragraph.textShadows, root.findClass("inherit").style.textShadows)
        assertTrue(root.findClass("none").style.textShadows.isEmpty())
        val alias = root.findClass("alias").style.textShadows
        assertEquals(listOf(0xFF008000u, 0xFF0000FFu), alias.map { it.color })
        assertTrue(alias[0].x == 2f && alias[0].y == 1f)
        assertTrue(alias[1].x == -2f && alias[1].y == -1f)
    }

    @Test
    fun 继承阴影只更新当前色并保留原字号计算出的偏移() {
        for (name in listOf("text-shadow", "duokan-text-shadow", "-duokan-text-shadow")) {
            val root = style("""
                body { color:red; font-size:10px; $name:1em 0, -5px 0 red, currentColor 0 1em;
                       box-shadow:1em 0 currentColor, -5px 0 red, inset 0 1em }
                p { font-size:20px; color:blue }
                .inherit { text-shadow:inherit; box-shadow:inherit }
            """)
            val plain = root.findTag("p").style
            val inherited = root.findClass("inherit").style
            val colors = listOf(0xFF0000FFu, 0xFFFF0000u, 0xFF0000FFu)
            assertEquals(colors, plain.textShadows.map { it.color })
            assertEquals(plain.textShadows, inherited.textShadows)
            assertEquals(10f, plain.textShadows.first().x)
            assertEquals(10f, plain.textShadows.last().y)
            assertTrue(plain.backgroundPosition.area.decoration == null)
            val box = inherited.backgroundPosition.area.decoration?.shadows.orEmpty()
            assertEquals(colors, box.map { it.color })
            assertEquals(10f, box.first().x)
            assertTrue(box.last().inset)
        }
    }

    @Test
    fun 非法文字阴影不覆盖多看声明() {
        for (bad in listOf("8px red 0", "8px 0 red, 1px blue", "8px 0 red,", "8px 0 -1px red")) {
            val root = style("p{duokan-text-shadow:1px 0 blue;text-shadow:$bad}")
            assertEquals(0xFF0000FFu, root.findTag("p").style.textShadows.single().color, bad)
        }
    }

    private fun style(css: String): StyledElement {
        val chapter = EpubChapter(
            0, "OPS/shadow.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(
                EpubElement("p", emptyMap(), emptyList()),
                EpubElement("p", mapOf("class" to "inherit"), emptyList()),
                EpubElement("p", mapOf("class" to "none"), emptyList()),
                EpubElement("p", mapOf("class" to "alias"), emptyList()),
            )))),
            listOf(EpubStyleSheet("OPS/style.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.findTag(tag: String): StyledElement {
        if (this.tag == tag) return this
        return children.filterIsInstance<StyledElement>().firstNotNullOf { it.findOrNull { node -> node.tag == tag } }
    }

    private fun StyledElement.findClass(name: String): StyledElement =
        findOrNull { node -> node.attributes["class"]?.split(Regex("\\s+"))?.contains(name) == true }
            ?: error("missing class $name")

    private fun StyledElement.findOrNull(match: (StyledElement) -> Boolean): StyledElement? {
        if (match(this)) return this
        for (child in children) if (child is StyledElement) child.findOrNull(match)?.let { return it }
        return null
    }
}
