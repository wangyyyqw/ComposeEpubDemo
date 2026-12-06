package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.resolveEpubImageReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BackgroundImageCssTest {
    @Test
    fun `background-image 解析 url 并保留大小写`() {
        val style = styled(".box { background-image: url('../Images/BackGround.PNG') }").find("div").style
        assertEquals("/Images/BackGround.PNG", style.backgroundImageUrl)
        assertNull(style.backgroundGradient)
    }

    @Test
    fun `body 背景图长属性进入计算样式`() {
        val style = styled("body { background-image: url(tile.png) }").find("body").style
        assertEquals("/OPS/tile.png", style.backgroundImageUrl)
    }

    @Test
    fun `background 简写解析颜色 url 重复与尺寸位置`() {
        val style = styled(
            ".box { background: #eeeeee url(bg.png) no-repeat right bottom / cover }",
        ).find("div").style
        assertEquals(0xFFEEEEEEu, style.backgroundColor)
        assertEquals("/OPS/bg.png", style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.NoRepeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Cover, style.backgroundSize)
        assertEquals(100f, style.backgroundPosition.x.value)
        assertEquals(100f, style.backgroundPosition.y.value)
    }

    @Test
    fun `background 简写允许尺寸后跟重复关键字`() {
        val style = styled(
            ".box { background: #ffffff url(bg.png) center / cover no-repeat }",
        ).find("div").style
        assertEquals("/OPS/bg.png", style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.NoRepeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Cover, style.backgroundSize)
        assertEquals(50f, style.backgroundPosition.x.value)
        assertEquals(50f, style.backgroundPosition.y.value)
    }

    @Test
    fun `background-repeat 与 background-size 长属性`() {
        val style = styled(
            ".box { background-image: url(a.png); background-repeat: repeat-x; " +
                "background-size: 50% 20px; background-position: 10px 25% }",
        ).find("div").style
        assertEquals(CssBackgroundRepeat.RepeatX, style.backgroundRepeat)
        val size = style.backgroundSize as CssBackgroundSize.Explicit
        assertEquals(50f, size.width?.value)
        assertEquals(CssLengthUnit.Percent, size.width?.unit)
        assertEquals(20f, size.height?.value)
        assertEquals(10f, style.backgroundPosition.x.value)
        assertEquals(25f, style.backgroundPosition.y.value)
        assertEquals(CssLengthUnit.Percent, style.backgroundPosition.y.unit)
    }

    @Test
    fun `background-position 单值 center 与边缘坐标`() {
        val center = styled(".box { background-position: center }").find("div").style
        assertEquals(50f, center.backgroundPosition.x.value)
        assertEquals(50f, center.backgroundPosition.y.value)
        val edge = styled(".box { background-position: right bottom }").find("div").style
        assertEquals(100f, edge.backgroundPosition.x.value)
        assertEquals(100f, edge.backgroundPosition.y.value)
        val axis = styled(".box { background-position-x: 25%; background-position-y: 5px }").find("div").style
        assertEquals(25f, axis.backgroundPosition.x.value)
        assertEquals(5f, axis.backgroundPosition.y.value)
    }

    @Test
    fun `background 简写重置重复尺寸与位置`() {
        val style = styled(
            ".box { background-image: url(a.png); background-repeat: no-repeat; " +
                "background-size: cover; background-position: center; background: red }",
        ).find("div").style
        assertEquals(0xFFFF0000u, style.backgroundColor)
        assertNull(style.backgroundImageUrl)
        assertEquals(CssBackgroundRepeat.Repeat, style.backgroundRepeat)
        assertEquals(CssBackgroundSize.Auto, style.backgroundSize)
        assertEquals(0f, style.backgroundPosition.x.value)
        assertEquals(0f, style.backgroundPosition.y.value)
    }

    @Test
    fun `多层背景与非法尺寸不覆盖已有值`() {
        val multi = styled(
            ".box { background-image: url(a.png); background-image: url(a.png), url(b.png) }",
        ).find("div").style
        assertEquals("/OPS/a.png", multi.backgroundImageUrl)
        val invalid = styled(
            ".box { background-image: url(a.png); background-size: 10px 20px 30px }",
        ).find("div").style
        assertEquals(CssBackgroundSize.Auto, invalid.backgroundSize)
        assertEquals("/OPS/a.png", invalid.backgroundImageUrl)
    }

    @Test
    fun `外部样式表与嵌套导入按各自目录解析背景图`() {
        val css = """
            body { background-image: url(../images/tile.png) }
            .box { background: url(../images/tile.png) no-repeat }
        """.trimIndent()
        val imports = mapOf(
            "OPS/styles/nested/entry.css" to "@import '../../themes/deep/background.css';",
            "OPS/themes/deep/background.css" to css,
        )
        val cases = listOf(
            Triple(css, "/OPS/images/tile.png", emptyList()),
            Triple("@import 'nested/entry.css';", "/OPS/themes/images/tile.png", imports.keys.toList()),
        )
        for ((source, expected, expectedRequests) in cases) {
            val chapter = chapter(source, "OPS/styles/background.css").copy(path = "OPS/chapter.xhtml")
            val requests = mutableListOf<String>()
            val root = prepareChapterStyles(chapter, loadResource = { path ->
                requests += path
                assertNotNull(imports[path], path).encodeToByteArray()
            }).root
            assertEquals(expectedRequests, requests)
            for (tag in listOf("body", "div")) {
                val url = assertNotNull(root.find(tag).style.backgroundImageUrl)
                assertEquals(expected, url, "$source / $tag")
                assertEquals(expected.removePrefix("/"), resolveEpubImageReference(chapter.path, url)?.key)
            }
        }
    }

    @Test
    fun `内联背景按章节目录解析并保留根路径与外部地址语义`() {
        val data = "data:image/png;base64,AbCd+/=="
        val http = "HTTP://Images.example/Tile%20Name.PNG?Token=AbC#Crop"
        val https = "https://Images.example/Tile%20Name.PNG?Token=AbC#Crop"
        val cases = listOf(
            Triple(
                "images/Tile%20Name.PNG?Version=AbC#Crop",
                "/OPS/text/images/Tile Name.PNG", "OPS/text/images/Tile Name.PNG",
            ),
            Triple(
                "/OPS/Images/Root%2520-%25-%23-%3F.PNG?Version=AbC#Crop",
                "/OPS/Images/Root%2520-%25-%23-%3F.PNG", "OPS/Images/Root%20-%-#-?.PNG",
            ),
            Triple(data, data, data),
            Triple(http, http, http.substringBefore('#')),
            Triple(https, https, https.substringBefore('#')),
        )
        for ((raw, expected, expectedKey) in cases) {
            for (property in listOf("background-image", "background")) {
                val chapter = chapter(
                    ".box { background-image: url(ignored.png) }", "OPS/styles/background.css",
                    inlineStyle = "$property: url('$raw')",
                ).copy(path = "OPS/text/chapter.xhtml")
                val style = styleChapter(chapter).find("div").style
                val url = assertNotNull(style.backgroundImageUrl)
                assertEquals(expected, url, "$property / $raw")
                assertNull(style.backgroundGradient)
                assertEquals(expectedKey, resolveEpubImageReference(chapter.path, url)?.key)
            }
        }
    }

    @Test
    fun `缺少来源路径的背景声明保留原始地址`() {
        val raw = "../Images/Tile%20Name.PNG?Version=AbC#Crop"
        for (property in listOf("background-image", "background")) {
            val image = parseCssDeclarations("$property: url('$raw')")
                .single { it.property == CssProperty.BackgroundImage }.value as CssBackgroundImage
            assertEquals(raw, image.url, property)
        }
    }

    private fun styled(css: String): StyledElement =
        styleChapter(chapter(css), baseFontSize = 16f, baseLineHeight = null)

    private fun chapter(css: String, sheetPath: String = "OPS/background.css", inlineStyle: String? = null): EpubChapter {
        val attributes = mapOf("class" to "box") + if (inlineStyle == null) emptyMap() else mapOf("style" to inlineStyle)
        val box = EpubElement("div", attributes, listOf(EpubText("背景")))
        return EpubChapter(
            0, "OPS/background.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet(sheetPath, css)),
        )
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
