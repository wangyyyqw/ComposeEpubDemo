package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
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

    private fun styled(css: String): StyledElement {
        val box = EpubElement("div", mapOf("class" to "box"), listOf(EpubText("边框")))
        val chapter = EpubChapter(
            0,
            "OPS/book.xhtml",
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(box)))),
            listOf(EpubStyleSheet("OPS/style.css", css)),
        )
        return styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null)
    }

    private fun StyledElement.find(tag: String): StyledElement =
        if (this.tag == tag) this
        else children.filterIsInstance<StyledElement>().firstNotNullOf { it.find(tag) }
}
