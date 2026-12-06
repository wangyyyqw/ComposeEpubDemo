package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.resolveEpubImageReference
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BorderImageCssTest {
    @Test
    fun `border-image 解析四边切割填充与重复方式`() {
        val style = styled(
            ".box { border: 20px solid transparent; " +
                "border-image: url('images/frame.PNG') 10 20 30 40 round fill }",
        ).find("div").style
        val spec = assertNotNull(style.borderImage)
        assertEquals("/OPS/images/frame.PNG", spec.url)
        assertEquals(10f, spec.sliceTop)
        assertEquals(20f, spec.sliceRight)
        assertEquals(30f, spec.sliceBottom)
        assertEquals(40f, spec.sliceLeft)
        assertFalse(spec.slicePercent)
        assertEquals(CssBorderImageRepeat.Round, spec.repeat)
        assertTrue(spec.fill)
    }

    @Test
    fun `border-image 百分比切割与简写省略值`() {
        val one = styled(".box { border-image: url(frame.png) 25% }").find("div").style.borderImage
        assertNotNull(one)
        assertTrue(one.slicePercent)
        assertEquals(0.25f, one.sliceTop)
        assertEquals(0.25f, one.sliceRight)
        assertEquals(0.25f, one.sliceBottom)
        assertEquals(0.25f, one.sliceLeft)
        assertEquals(CssBorderImageRepeat.Stretch, one.repeat)
        assertFalse(one.fill)

        val three = styled(".box { border-image: url(frame.png) 10 20% 30 repeat }").find("div").style.borderImage
        assertNotNull(three)
        assertEquals(10f, three.sliceTop)
        assertEquals(20f, three.sliceRight)
        assertEquals(30f, three.sliceBottom)
        assertEquals(20f, three.sliceLeft)
    }

    @Test
    fun `border-image 层叠后者胜出且 source 别名可用`() {
        val style = styled(
            ".box { border-image: url(first.png) 10 10 10 10; " +
                "border-image: url(second.png) 5% space; }",
        ).find("div").style
        val spec = assertNotNull(style.borderImage)
        assertTrue(spec.url.endsWith("second.png"))
        assertTrue(spec.slicePercent)
        assertEquals(CssBorderImageRepeat.Space, spec.repeat)

        val source = styled(".box { border-image-source: url(alias.png) 50 50 }")
            .find("div").style.borderImage
        assertNotNull(source)
        assertEquals("/OPS/alias.png", source.url)
    }

    @Test
    fun `border-image 非法值不覆盖已有有效声明`() {
        val style = styled(
            ".box { border-image: url(valid.png) 10; border-image: url(broken.png); }",
        ).find("div").style
        val spec = assertNotNull(style.borderImage)
        assertTrue(spec.url.endsWith("valid.png"))
        assertNull(styled(".box { border-image: none }").find("div").style.borderImage)
    }

    @Test
    fun `外部样式表与嵌套导入的边图保留编码文件名直到资源入口`() {
        val css = ".box { border-image: url('../images/Frame%2520-%25-%23-%3F.PNG?Version=AbC#Crop') 25% repeat }"
        val imports = mapOf(
            "OPS/styles/nested/entry.css" to "@import '../../themes/deep/border.css';",
            "OPS/themes/deep/border.css" to css,
        )
        val cases = listOf(
            Triple(css, "OPS/images", emptyList()),
            Triple("@import 'nested/entry.css';", "OPS/themes/images", imports.keys.toList()),
        )
        for ((source, directory, expectedRequests) in cases) {
            val chapter = chapter(source, "OPS/styles/border.css").copy(path = "OPS/text/chapter.xhtml")
            val requests = mutableListOf<String>()
            val root = styleChapter(chapter, loadResource = { path ->
                requests += path
                assertNotNull(imports[path], path).encodeToByteArray()
            })
            assertEquals(expectedRequests, requests)
            val url = assertNotNull(root.find("div").style.borderImage).url
            assertEquals("/$directory/Frame%2520-%25-%23-%3F.PNG", url, source)
            assertEquals("$directory/Frame%20-%-#-?.PNG", resolveEpubImageReference(chapter.path, url)?.key)
        }
    }

    @Test
    fun `内联边图保留根路径特殊文件名及外部地址语义`() {
        val data = "data:image/png;base64,AbCd+/=="
        val http = "HTTP://Images.example/Frame%20Name.PNG?Token=AbC#Crop"
        val https = "https://Images.example/Frame%20Name.PNG?Token=AbC#Crop"
        val cases = listOf(
            Triple("images/Frame%20Name.PNG?Version=AbC#Crop", "/OPS/text/images/Frame Name.PNG", "OPS/text/images/Frame Name.PNG"),
            Triple("images/Frame%2520.PNG", "/OPS/text/images/Frame%2520.PNG", "OPS/text/images/Frame%20.PNG"),
            Triple("images/Frame%23.PNG", "/OPS/text/images/Frame%23.PNG", "OPS/text/images/Frame#.PNG"),
            Triple("images/Frame%3F.PNG", "/OPS/text/images/Frame%3F.PNG", "OPS/text/images/Frame?.PNG"),
            Triple(
                "/OPS/Images/Root%2520-%25-%23-%3F.PNG?Version=AbC#Crop",
                "/OPS/Images/Root%2520-%25-%23-%3F.PNG", "OPS/Images/Root%20-%-#-?.PNG",
            ),
            Triple(data, data, data),
            Triple(http, http, http.substringBefore('#')),
            Triple(https, https, https.substringBefore('#')),
        )
        for ((raw, expected, expectedKey) in cases) {
            for (property in listOf("border-image", "border-image-source")) {
                val chapter = chapter(
                    ".box { border-image: url(ignored.png) 10 }", "OPS/styles/border.css",
                    inlineStyle = "$property: url('$raw') 25% repeat",
                ).copy(path = "OPS/text/chapter.xhtml")
                val url = assertNotNull(styleChapter(chapter).find("div").style.borderImage).url
                assertEquals(expected, url, "$property / $raw")
                assertEquals(expectedKey, resolveEpubImageReference(chapter.path, url)?.key, "$property / $raw")
            }
        }
    }

    @Test
    fun `缺少来源路径的边图声明保留原始地址供资源入口解析`() {
        val raw = "../Images/Frame%2520-%25-%23-%3F.PNG?Version=AbC#Crop"
        for (property in listOf("border-image", "border-image-source")) {
            val image = parseCssDeclarations("$property: url('$raw') 25% repeat")
                .single { it.property == CssProperty.BorderImage }.value as CssBorderImage
            assertEquals(raw, image.url, property)
            assertEquals("OPS/Images/Frame%20-%-#-?.PNG", resolveEpubImageReference("OPS/text/chapter.xhtml", image.url)?.key)
        }
    }

    private fun styled(css: String): StyledElement =
        styleChapter(chapter(css), baseFontSize = 16f, baseLineHeight = null)

    private fun chapter(css: String, sheetPath: String = "OPS/style.css", inlineStyle: String? = null): EpubChapter {
        val attributes = mapOf("class" to "box") + if (inlineStyle == null) emptyMap() else mapOf("style" to inlineStyle)
        val box = EpubElement("div", attributes, listOf(EpubText("边框")))
        return EpubChapter(
            0,
            "OPS/book.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet(sheetPath, css)),
        )
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
