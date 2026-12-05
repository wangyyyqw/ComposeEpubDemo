package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import kotlin.test.Test
import kotlin.test.assertEquals

class CssPositionTest {
    @Test
    fun `五种position值解析且缺省不从父级继承`() {
        val values = listOf(
            "static" to CssPosition.Static,
            "relative" to CssPosition.Relative,
            "absolute" to CssPosition.Absolute,
            "fixed" to CssPosition.Fixed,
            "sticky" to CssPosition.Sticky,
        )
        val css = ".parent { position: relative } " + values.mapIndexed { index, (value, _) ->
            "img.value-$index { position: $value }"
        }.joinToString(" ")
        val classes = listOf("default") + values.indices.map { "value-$it" }
        val root = styleChapter(chapter(css, classes))

        assertEquals(CssPosition.Relative, root.findClass("parent")?.style?.position)
        assertEquals(CssPosition.Static, root.findClass("default")?.style?.position)
        values.forEachIndexed { index, (_, expected) ->
            assertEquals(expected, root.findClass("value-$index")?.style?.position)
        }
    }

    @Test
    fun `position的inherit initial unset revert与important沿现有级联计算`() {
        val css = """
            .parent { position: relative }
            img.explicit-inherit { position: inherit }
            img.initial { position: initial }
            img.unset { position: unset }
            img.revert { position: relative; position: revert }
            img.important { position: relative !important; position: fixed }
            img.invalid { position: fixed; position: nonsense }
        """.trimIndent()
        val root = styleChapter(chapter(
            css,
            listOf("explicit-inherit", "initial", "unset", "revert", "important", "invalid"),
        ))

        assertEquals(CssPosition.Relative, root.findClass("explicit-inherit")?.style?.position)
        assertEquals(CssPosition.Static, root.findClass("initial")?.style?.position)
        assertEquals(CssPosition.Static, root.findClass("unset")?.style?.position)
        assertEquals(CssPosition.Static, root.findClass("revert")?.style?.position)
        assertEquals(CssPosition.Relative, root.findClass("important")?.style?.position)
        assertEquals(CssPosition.Fixed, root.findClass("invalid")?.style?.position)
    }

    private fun chapter(css: String, classes: List<String>): EpubChapter = EpubChapter(
        spineIndex = 0,
        path = "OPS/position.xhtml",
        root = EpubElement("html", emptyMap(), listOf(EpubElement(
            "body",
            emptyMap(),
            listOf(EpubElement(
                "div",
                mapOf("class" to "parent"),
                classes.map { EpubElement("img", mapOf("class" to it), emptyList()) },
            )),
        ))),
        styleSheets = listOf(EpubStyleSheet("OPS/position.css", css)),
    )

    private fun StyledElement.findClass(name: String): StyledElement? {
        if (attributes["class"]?.split(Regex("\\s+"))?.contains(name) == true) return this
        return children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findClass(name) }
    }
}
