package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class CssListStyleTest {
    @Test
    fun `列表类型位置和字符串由正式级联继承且作者none覆盖UA`() {
        val root = styled("ul {list-style:inside square} li {list-style-type:none}")
        val list = root.find("ul")
        val item = root.find("li")
        assertEquals(CssListStyleType.Square, list.style.listStyleType)
        assertEquals(CssListStylePosition.Inside, item.style.listStylePosition)
        assertEquals(CssListStyleType.None, item.style.listStyleType)
        assertEquals(CssListStyleType.Decimal, root.find("ol").style.listStyleType)
        val custom = styled("ul {list-style:'章\\20 节' inside}").find("li").style
        assertEquals(CssListStyleType.Custom, custom.listStyleType)
        assertEquals("章 节", custom.listStyleString)
        val variable = styled("ul{--marker:upper-alpha inside;list-style:var(--marker)}").find("li").style
        assertEquals(CssListStyleType.UpperAlpha, variable.listStyleType)
        assertEquals(CssListStylePosition.Inside, variable.listStylePosition)
    }

    @Test
    fun `简写重置缺省项且none二义性和非法声明不覆盖有效值`() {
        val reset = styled("ul {list-style: square inside;list-style: lower-roman}").find("li").style
        assertEquals(CssListStyleType.LowerRoman, reset.listStyleType)
        assertEquals(CssListStylePosition.Outside, reset.listStylePosition)
        for (invalid in listOf("square circle", "inside outside", "none none none", "'两个' '字符串'")) {
            assertEquals(CssListStyleType.Square, styled("ul {list-style:square inside;list-style:$invalid}").find("li").style.listStyleType)
        }
        assertEquals(CssListStyleType.None, styled("ul {list-style:none inside}").find("li").style.listStyleType)
        assertEquals(CssListStyleType.Square, styled("ul {list-style:square none}").find("li").style.listStyleType)
    }

    @Test
    fun `长属性与简写按特异性重要性及全局关键字处理`() {
        val root = styled("ul {list-style:square inside!important} li {list-style:inherit} li {list-style-type:initial}")
        assertEquals(CssListStyleType.Disc, root.find("li").style.listStyleType)
        assertEquals(CssListStylePosition.Inside, root.find("li").style.listStylePosition)
        val unset = styled("ul{list-style:upper-alpha inside} li{list-style:unset}").find("li").style
        assertEquals(CssListStyleType.UpperAlpha, unset.listStyleType)
        assertEquals(CssListStylePosition.Inside, unset.listStylePosition)
        val important = styled("ul{list-style:upper-roman!important;list-style-type:none}").find("li").style
        assertEquals(CssListStyleType.UpperRoman, important.listStyleType)
    }

    @Test
    fun `图片来源按CSS路径解析且none显式清除继承图片`() {
        val image = styled("ul{list-style:circle url('../images/mark.png') inside}").find("li").style
        assertEquals("/images/mark.png", image.listStyleImage)
        val cleared = styled("ul{list-style-image:url('mark.png')} li{list-style-image:none}").find("li").style
        assertNull(cleared.listStyleImage)
    }

    private fun styled(css: String): StyledElement {
        val item = EpubElement("li", emptyMap(), listOf(EpubText("正文")))
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(
            EpubElement("ul", emptyMap(), listOf(item)), EpubElement("ol", emptyMap(), listOf(item)),
        ))))
        return prepareChapterStyles(EpubChapter(0, "OPS/chapter.xhtml", root,
            listOf(EpubStyleSheet("OPS/list.css", css)))).root
    }

    private fun StyledElement.find(tag: String): StyledElement = if (this.tag == tag) this else
        children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { runCatching { it.find(tag) }.getOrNull() } ?: error("缺少$tag")
}
