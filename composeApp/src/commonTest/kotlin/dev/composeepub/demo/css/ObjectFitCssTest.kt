package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import kotlin.test.Test
import kotlin.test.assertEquals

class ObjectFitCssTest {
    @Test
    fun 三值边缘偏移仅用于背景图且不覆盖已有的对象定位() {
        val root = styleChapter(chapter(
            ".box { object-position: 3px 2px; object-position: right 10px center; " +
                "background-position: right 10px center }",
            listOf("box"),
        ))
        val style = checkNotNull(root.findClass("box")).style
        assertEquals(3f, style.objectPosition.x.resolve(100f))
        assertEquals(2f, style.objectPosition.y.resolve(100f))
        assertEquals(90f, style.backgroundPosition.x.resolve(100f))
        assertEquals(50f, style.backgroundPosition.y.resolve(100f))
    }

    @Test
    fun `object-fit解析全部关键字且非法值不覆盖旧声明`() {
        val values = listOf(
            "fill" to CssObjectFit.Fill,
            "contain" to CssObjectFit.Contain,
            "cover" to CssObjectFit.Cover,
            "none" to CssObjectFit.None,
            "scale-down" to CssObjectFit.ScaleDown,
        )
        val css = ".parent { object-fit: cover; object-position: left top } " + values.mapIndexed { index, (value, _) ->
            ".value-$index { object-fit: $value }"
        }.joinToString(" ") + " .invalid { object-fit: cover; object-fit: stretch }"
        val root = styleChapter(chapter(css, listOf("default", "parent", "invalid") + values.indices.map { "value-$it" }))

        val default = root.findClass("default")
        assertEquals(CssObjectFit.Fill, default?.style?.objectFit)
        assertEquals(defaultObjectPosition, default?.style?.objectPosition)
        values.forEachIndexed { index, (_, expected) ->
            assertEquals(expected, root.findClass("value-$index")?.style?.objectFit)
        }
        assertEquals(CssObjectFit.Cover, root.findClass("invalid")?.style?.objectFit)
    }

    @Test
    fun `object-position解析关键字百分比与相对长度`() {
        val root = styleChapter(chapter(
            "html { font-size: 24px } .box { font-size: 20px; object-position: 2em 1rem }" +
                " .center { object-position: center } .corner { object-position: right bottom }" +
                " .edge { object-position: right 10px bottom 20px }",
            listOf("box", "center", "corner", "edge"),
        ))

        val box = root.findClass("box")?.style?.objectPosition
        assertEquals(40f, box?.x?.resolve(100f))
        assertEquals(24f, box?.y?.resolve(100f))
        val center = root.findClass("center")?.style?.objectPosition
        assertEquals(50f, center?.x?.resolve(100f))
        assertEquals(50f, center?.y?.resolve(100f))
        val corner = root.findClass("corner")?.style?.objectPosition
        assertEquals(100f, corner?.x?.resolve(100f))
        assertEquals(100f, corner?.y?.resolve(100f))
        val edge = root.findClass("edge")?.style?.objectPosition
        assertEquals(-10f, edge?.x?.resolve(0f))
        assertEquals(90f, edge?.x?.resolve(100f))
        assertEquals(-20f, edge?.y?.resolve(0f))
        assertEquals(80f, edge?.y?.resolve(100f))
    }

    @Test
    fun `object属性不继承但显式inherit读取父值`() {
        val root = styleChapter(chapter(
            ".parent { object-fit: contain; object-position: left top }" +
                " .inherit { object-fit: inherit; object-position: inherit }" +
                " .initial { object-fit: initial; object-position: initial }" +
                " .unset { object-fit: unset; object-position: unset }",
            listOf("parent", "inherit", "initial", "unset"),
        ))

        val inherit = root.findClass("inherit")?.style
        assertEquals(CssObjectFit.Contain, inherit?.objectFit)
        assertEquals(0f, inherit?.objectPosition?.x?.resolve(100f))
        assertEquals(0f, inherit?.objectPosition?.y?.resolve(100f))
        for (name in listOf("initial", "unset")) {
            val style = root.findClass(name)?.style
            assertEquals(CssObjectFit.Fill, style?.objectFit)
            assertEquals(defaultObjectPosition, style?.objectPosition)
        }
    }

    private fun chapter(css: String, classes: List<String>): EpubChapter = EpubChapter(
        spineIndex = 0,
        path = "OPS/object.xhtml",
        root = EpubElement("html", emptyMap(), listOf(EpubElement(
            "body",
            emptyMap(),
            listOf(EpubElement(
                "div",
                mapOf("class" to "parent"),
                classes.map { EpubElement("img", mapOf("class" to it), emptyList()) },
            )),
        ))),
        styleSheets = listOf(EpubStyleSheet("OPS/object.css", css)),
    )

    private fun StyledElement.findClass(name: String): StyledElement? {
        if (attributes["class"]?.split(Regex("\\s+"))?.contains(name) == true) return this
        return children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.findClass(name) }
    }
}
