package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubSpineProperties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class FullPageImageDecisionTest {
    @Test
    fun `固定版唯一可见图片返回contain候选`() {
        val cover = image()

        val decision = decideFullPageImage(chapter(), root(cover))

        assertSame(cover, decision?.image)
        assertEquals(true, decision?.contain)
        assertEquals(FullPageImageAlignment.Center, decision?.horizontalAlignment)
    }

    @Test
    fun `多图和可见正文均安全回退`() {
        assertNull(decideFullPageImage(chapter(), root(image(), image("second.jpg"))))
        assertNull(decideFullPageImage(chapter(), root(image(), StyledText("正文"))))
    }

    @Test
    fun `没有图片或图片引用时不返回候选`() {
        assertNull(decideFullPageImage(chapter(), root(StyledText(" "))))
        assertNull(decideFullPageImage(chapter(), root(image(attributes = emptyMap()))))
    }

    @Test
    fun `隐藏图片不参与唯一性且隐藏文字不阻止候选`() {
        val cover = image()
        val hiddenImage = image(visibility = CssVisibility.Hidden)
        val hiddenText = element(
            "span",
            children = listOf(StyledText("隐藏")),
            visibility = CssVisibility.Collapse,
        )

        val decision = decideFullPageImage(chapter(), root(cover, hiddenImage, hiddenText))

        assertSame(cover, decision?.image)
    }

    @Test
    fun `display none跳过整棵子树中的图和文字`() {
        val cover = image()
        val displayNone = element(
            "div",
            children = listOf(image("hidden.jpg"), StyledText("不显示")),
            display = CssDisplay.None,
        )

        val decision = decideFullPageImage(chapter(), root(cover, displayNone))

        assertSame(cover, decision?.image)
    }

    @Test
    fun `fitwindow优先于fullscreen且spread冲突居中`() {
        val chapter = chapter(
            properties = listOf(
                "duokan-page-fullscreen",
                "duokan-page-fitwindow",
                "duokan-page-fullscreen-spread-left",
                "duokan-page-fullscreen-spread-right",
            ),
        )

        val decision = decideFullPageImage(chapter, root(image()))

        assertEquals(true, decision?.contain)
        assertEquals(FullPageImageAlignment.Center, decision?.horizontalAlignment)
    }

    @Test
    fun `单独fitwindow标记也触发contain候选`() {
        val decision = decideFullPageImage(
            chapter(
                layout = EpubLayoutType.Reflow,
                properties = listOf("duokan-page-fitwindow"),
            ),
            root(image()),
        )

        assertEquals(true, decision?.contain)
        assertEquals(FullPageImageAlignment.Center, decision?.horizontalAlignment)
    }

    @Test
    fun `全屏左右跨页标记分别传递裁切对齐`() {
        val left = decideFullPageImage(
            chapter(
                layout = EpubLayoutType.Reflow,
                properties = listOf("duokan-page-fullscreen-spread-left"),
            ),
            root(image()),
        )
        val right = decideFullPageImage(
            chapter(
                layout = EpubLayoutType.Reflow,
                properties = listOf("duokan-page-fullscreen-spread-right"),
            ),
            root(image()),
        )

        assertEquals(false, left?.contain)
        assertEquals(FullPageImageAlignment.Left, left?.horizontalAlignment)
        assertEquals(false, right?.contain)
        assertEquals(FullPageImageAlignment.Right, right?.horizontalAlignment)
    }

    @Test
    fun `contain模式的spread对齐保持居中`() {
        val decision = decideFullPageImage(
            chapter(
                layout = EpubLayoutType.Reflow,
                properties = listOf("duokan-page-fitwindow", "duokan-page-fullscreen-spread-left"),
            ),
            root(image()),
        )

        assertEquals(true, decision?.contain)
        assertEquals(FullPageImageAlignment.Center, decision?.horizontalAlignment)
    }

    @Test
    fun `标准page spread不触发整页`() {
        val chapter = chapter(
            layout = EpubLayoutType.Reflow,
            properties = listOf("page-spread-left", "page-spread-right"),
        )

        assertNull(decideFullPageImage(chapter, root(image())))
    }

    @Test
    fun `伪元素可见文本阻止候选`() {
        val generated = element("::before", children = listOf(StyledText("generated")))
            .copy(source = StyledElementSource.Before)

        assertNull(decideFullPageImage(chapter(), root(image(), generated)))
    }

    @Test
    fun `vertical comic即使有整页标记也回退`() {
        val chapter = chapter(
            layout = EpubLayoutType.VerticalComic,
            properties = listOf("duokan-page-fullscreen"),
        )

        assertNull(decideFullPageImage(chapter, root(image())))
    }

    @Test
    fun `未标记reflow单图回退`() {
        val chapter = chapter(layout = EpubLayoutType.Reflow)

        assertNull(decideFullPageImage(chapter, root(image())))
    }
}

private fun chapter(
    layout: EpubLayoutType = EpubLayoutType.FixedPage,
    properties: List<String> = emptyList(),
): EpubChapter = EpubChapter(
    spineIndex = 0,
    path = "EPUB/chapter.xhtml",
    root = EpubElement("html", emptyMap(), emptyList()),
    styleSheets = emptyList(),
    spineProperties = EpubSpineProperties(properties),
    layoutExtension = EpubLayoutExtension(layout = layout),
)

private fun root(vararg children: StyledNode): StyledElement = element("body", children = children.toList())

private fun image(
    src: String = "cover.jpg",
    attributes: Map<String, String> = mapOf("src" to src),
    visibility: CssVisibility = CssVisibility.Visible,
): StyledElement = StyledElement(
    tag = "img",
    attributes = attributes,
    style = CssStyle(visibility = visibility),
    children = emptyList(),
)

private fun element(
    tag: String,
    children: List<StyledNode> = emptyList(),
    display: CssDisplay = CssDisplay.Block,
    visibility: CssVisibility = CssVisibility.Visible,
): StyledElement = StyledElement(
    tag = tag,
    attributes = emptyMap(),
    style = CssStyle(display = display, visibility = visibility),
    children = children,
)
