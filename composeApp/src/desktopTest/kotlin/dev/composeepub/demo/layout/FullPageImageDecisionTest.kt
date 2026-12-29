package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssLengthUnit
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTransform
import dev.composeepub.demo.css.CssTransformKind
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.EpubSpineProperties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class FullPageImageDecisionTest {
    @Test
    fun 首章封面替代文字和标题自身的封面标记允许单图标题() {
        val book = chapter(EpubLayoutType.Reflow).copy(
            resourcePaths = EpubResourcePaths(listOf("EPUB/book.jpg", "EPUB/art.jpg", "EPUB/cover.jpg"),
                declaredCoverPath = "EPUB/book.jpg"),
        )
        val later = book.copy(spineIndex = 1)
        val art = image(attributes = mapOf("src" to "art.jpg", "alt" to "封面"))
        for (tag in listOf("h1", "h2", "h3", "h4", "h5", "h6")) {
            val page = root(element(tag, listOf(art)), element("script"))
            assertEquals(true, decision(book, page)?.cover)
            assertNull(decision(later, page))
        }
        for (marker in listOf("title" to "第二卷封面", "class" to "chapter front-cover", "id" to "cover",
            "role" to "doc-cover", "epub:type" to "cover")) {
            val page = root(element("h2", listOf(image("art.jpg")), attributes = mapOf(marker)))
            assertEquals(true, decision(later, page)?.cover)
        }
        assertEquals(true, decision(later, root(element("h1", listOf(image("book.jpg")))))?.cover)
        assertNull(decision(book, root(element("h1", listOf(image("art.jpg"))))))
        assertNull(decision(book, root(element("h1", listOf(image("cover.jpg"))))))
        val hidden = element("h1", display = CssDisplay.None, attributes = mapOf("class" to "cover"))
        assertNull(decision(later, root(hidden, element("h2", listOf(art)))))
        assertNull(decision(book, root(element("h1", listOf(art, StyledText("图注"))))))
        assertNull(decision(book, root(element("h1", listOf(element("a", listOf(art)))))))
        assertNull(decision(book, root(element("h1", listOf(art), attributes = mapOf("onclick" to "open()")))))
    }

    @Test
    fun 仅声明封面的单图外层允许关闭视框比例约束() {
        val path = "EPUB/cover.jpg"
        fun book(cover: String) = chapter(EpubLayoutType.Reflow).copy(
            resourcePaths = EpubResourcePaths(listOf(path, "EPUB/other.jpg"), declaredCoverPath = cover),
        )
        val attrs = mapOf("width" to "875", "height" to "1263", "xlink:href" to "cover.jpg")
        val image = element("image", attributes = attrs)
        fun svg(child: StyledElement) = element("svg", listOf(child), attributes = mapOf(
            "width" to "100%", "height" to "100%", "viewBox" to "0 0 875 1263", "preserveAspectRatio" to "none",
        ))
        val page = root(svg(image))
        assertEquals(true, decision(book(path), page)?.cover)
        assertNull(decision(book("EPUB/other.jpg"), page))
        for (change in listOf("x" to "12", "preserveAspectRatio" to "none")) {
            assertNull(decision(book(path), root(svg(image.copy(attributes = attrs + change)))))
        }
    }

    @Test
    fun `固定版唯一非空图片无可见正文返回固定模式`() {
        val cover = image()

        val decision = decision(chapter(), root(cover))

        assertSame(cover, decision?.image)
        assertEquals(FullPageImageDecisionMode.FixedLayout, decision?.mode)
        assertEquals(true, decision?.contain)
        assertEquals(FullPageImageAlignment.Center, decision?.horizontalAlignment)
    }

    @Test
    fun `固定版要求唯一图片和无可见正文`() {
        assertNull(decision(chapter(), root(image(), image("second.jpg"))))
        assertNull(decision(chapter(), root(image(), StyledText("正文"))))
        assertNull(decision(chapter(), root(image(attributes = emptyMap()))))
    }

    @Test
    fun `固定版不以gallery或图片尺寸和样式约束阻止候选`() {
        val cover = image(
            attributes = mapOf("src" to "cover.jpg", "width" to "320"),
            style = CssStyle(
                width = CssLength(320f),
                margin = CssInsets(left = CssLength(8f)),
                transforms = listOf(CssTransform(CssTransformKind.Translate, x = CssLength(1f))),
            ),
        )
        val gallery = element(
            "div",
            attributes = mapOf("class" to "duokan-image-gallery"),
            children = listOf(cover),
        )

        assertEquals(FullPageImageDecisionMode.FixedLayout, decision(chapter(), root(gallery))?.mode)
    }

    @Test
    fun `固定版isRendered跳过display none和本身hidden节点内容`() {
        val hidden = element(
            "div",
            visibility = CssVisibility.Hidden,
            children = listOf(element(
                "span",
                visibility = CssVisibility.Hidden,
                children = listOf(StyledText("hidden")),
            )),
        )
        val displayNone = element(
            "div",
            display = CssDisplay.None,
            children = listOf(image("hidden.jpg"), StyledText("hidden")),
        )
        val cover = image()

        val decision = decision(chapter(), root(cover, hidden, displayNone))

        assertSame(cover, decision?.image)
    }

    @Test
    fun `固定版isRendered在hidden祖先处剪掉显式可见后代`() {
        val hiddenAncestor = element(
            "div",
            visibility = CssVisibility.Hidden,
            children = listOf(element("span", children = listOf(StyledText("visible override")))),
        )
        val cover = image()

        assertSame(cover, decision(chapter(), root(cover, hiddenAncestor))?.image)
    }

    @Test
    fun `OPF全页标记reflow只要求唯一非空图片并可丢弃正文`() {
        val cover = image(
            attributes = mapOf("src" to "cover.jpg", "width" to "320"),
            style = CssStyle(width = CssLength(320f)),
        )
        val gallery = element(
            "div",
            attributes = mapOf("class" to "duokan-image-gallery"),
            children = listOf(cover, StyledText("正文")),
        )
        val markedChapter = chapter(
            layout = EpubLayoutType.Reflow,
            properties = listOf("duokan-page-fullscreen"),
        )

        val decision = decision(markedChapter, root(gallery))

        assertSame(cover, decision?.image)
        assertEquals(FullPageImageDecisionMode.ExplicitOpfFlag, decision?.mode)
        assertEquals(false, decision?.contain)
    }

    @Test
    fun `OPF全页标记仍要求唯一图片和非空source`() {
        val markedChapter = chapter(
            layout = EpubLayoutType.Reflow,
            properties = listOf("duokan-page-fullscreen"),
        )

        assertNull(decision(markedChapter, root(image(), image("second.jpg"))))
        assertNull(decision(markedChapter, root(image(attributes = mapOf("src" to "")))))
        assertNull(decision(
            markedChapter,
            root(image(attributes = mapOf("src" to "", "href" to "fallback.jpg"))),
        ))
    }

    @Test
    fun `fitwindow优先于fullscreen且spread冲突居中`() {
        val markedChapter = chapter(
            layout = EpubLayoutType.Reflow,
            properties = listOf(
                "duokan-page-fullscreen",
                "duokan-page-fitwindow",
                "duokan-page-fullscreen-spread-left",
                "duokan-page-fullscreen-spread-right",
            ),
        )

        val decision = decision(markedChapter, root(image()))

        assertEquals(FullPageImageDecisionMode.ExplicitOpfFlag, decision?.mode)
        assertEquals(true, decision?.contain)
        assertEquals(FullPageImageAlignment.Center, decision?.horizontalAlignment)
    }

    @Test
    fun `fitwindow单独标记contain且全屏spread分别决定裁切对齐`() {
        val fitWindow = decision(
            chapter(layout = EpubLayoutType.Reflow, properties = listOf("duokan-page-fitwindow")),
            root(image()),
        )
        val left = decision(
            chapter(layout = EpubLayoutType.Reflow, properties = listOf("duokan-page-fullscreen-spread-left")),
            root(image()),
        )
        val right = decision(
            chapter(layout = EpubLayoutType.Reflow, properties = listOf("duokan-page-fullscreen-spread-right")),
            root(image()),
        )

        assertEquals(true, fitWindow?.contain)
        assertEquals(FullPageImageAlignment.Center, fitWindow?.horizontalAlignment)
        assertEquals(false, left?.contain)
        assertEquals(FullPageImageAlignment.Left, left?.horizontalAlignment)
        assertEquals(false, right?.contain)
        assertEquals(FullPageImageAlignment.Right, right?.horizontalAlignment)
    }

    @Test
    fun `未标记reflow无约束单图满足自动结构与可见分析`() {
        val cover = image()

        val decision = decision(chapter(layout = EpubLayoutType.Reflow), root(cover))

        assertSame(cover, decision?.image)
        assertEquals(FullPageImageDecisionMode.AutomaticReflow, decision?.mode)
        assertEquals(true, decision?.contain)
        assertEquals(FullPageImageAlignment.Center, decision?.horizontalAlignment)
    }

    @Test
    fun `自动reflow结构首扫包含display none内容并阻止二扫资格`() {
        val hiddenImage = element(
            "div",
            display = CssDisplay.None,
            children = listOf(image("hidden.jpg")),
        )
        val hiddenText = element(
            "div",
            display = CssDisplay.None,
            children = listOf(StyledText("hidden text")),
        )
        val hiddenVisibilityText = element(
            "span",
            visibility = CssVisibility.Hidden,
            children = listOf(StyledText("hidden text")),
        )
        val chapter = chapter(layout = EpubLayoutType.Reflow)

        assertNull(decision(chapter, root(image(), hiddenImage)))
        assertNull(decision(chapter, root(image(), hiddenText)))
        assertNull(decision(chapter, root(image(), hiddenVisibilityText)))
    }

    @Test
    fun `冻结解析器省略的非显示HTML节点不参与结构首扫`() {
        val script = element(
            "script",
            children = listOf(image("script.jpg"), StyledText("script text")),
        )

        val decision = decision(chapter(layout = EpubLayoutType.Reflow), root(image(), script))

        assertEquals(FullPageImageDecisionMode.AutomaticReflow, decision?.mode)
        assertEquals("cover.jpg", decision?.image?.attributes?.get("src"))
    }

    @Test
    fun `自动reflow任一非空HTML宽高属性阻止满屏`() {
        val chapter = chapter(layout = EpubLayoutType.Reflow)
        val width = image(attributes = mapOf("src" to "cover.jpg", "width" to "320"))
        val height = image(attributes = mapOf("src" to "cover.jpg", "height" to "200"))

        assertNull(decision(chapter, root(width)))
        assertNull(decision(chapter, root(height)))
        assertEquals(FullPageImageDecisionMode.AutomaticReflow, decision(
            chapter,
            root(image(attributes = mapOf("src" to "cover.jpg", "width" to " "))),
        )?.mode)
    }

    @Test
    fun `自动reflow排除冻结算法中的CSS尺寸margin及transform`() {
        val chapter = chapter(layout = EpubLayoutType.Reflow)
        val candidates = listOf(
            image(style = CssStyle(width = CssLength(320f))),
            image(style = CssStyle(height = CssLength(200f))),
            image(style = CssStyle(margin = CssInsets(left = CssLength(8f)))),
            image(style = CssStyle(maxWidth = CssLength(80f, CssLengthUnit.Percent))),
            image(style = CssStyle(maxHeight = CssLength(200f))),
            image(style = CssStyle(transforms = listOf(CssTransform(CssTransformKind.Translate, x = CssLength(1f))))),
        )

        candidates.forEach { candidate ->
            assertNull(decision(chapter, root(candidate)))
        }
    }

    @Test
    fun `自动reflow保留100乘100百分比和max-width百分百例外`() {
        val fullPercent = CssLength(100f, CssLengthUnit.Percent)
        val cover = image(style = CssStyle(width = fullPercent, height = fullPercent, maxWidth = fullPercent))

        val decision = decision(chapter(layout = EpubLayoutType.Reflow), root(cover))

        assertSame(cover, decision?.image)
        assertEquals(FullPageImageDecisionMode.AutomaticReflow, decision?.mode)
    }

    @Test
    fun `百分比margin按视口宽解析且正负相消`() {
        val percent = CssLengthUnit.Percent
        val chapter = chapter(layout = EpubLayoutType.Reflow)
        val cancelling = image(style = CssStyle(margin = CssInsets(
            top = CssLength(5f, percent),
            right = CssLength(-10f, percent),
            bottom = CssLength(-5f, percent),
            left = CssLength(10f, percent),
        )))
        val nonCancelling = image(style = CssStyle(margin = CssInsets(
            top = CssLength(5f, percent),
            right = CssLength(-5f, percent),
            bottom = CssLength(-5f, percent),
            left = CssLength(10f, percent),
        )))

        assertEquals(
            FullPageImageDecisionMode.AutomaticReflow,
            decision(chapter, root(cancelling), viewportWidth = 200f)?.mode,
        )
        assertNull(decision(chapter, root(nonCancelling), viewportWidth = 200f))
    }

    @Test
    fun `自动reflow只把block gallery token计为画廊`() {
        val gallery = element(
            "div",
            attributes = mapOf("class" to "frame duokan-image-gallery end"),
            children = listOf(image()),
        )
        val inlineGallery = element(
            "span",
            display = CssDisplay.Inline,
            attributes = mapOf("class" to "duokan-image-gallery"),
            children = listOf(image()),
        )
        val blockStyledInlineTag = inlineGallery.copy(style = CssStyle(display = CssDisplay.Block))
        val similarlyNamed = element(
            "div",
            attributes = mapOf("class" to "duokan-image-galleryish"),
            children = listOf(image()),
        )
        val chapter = chapter(layout = EpubLayoutType.Reflow)

        assertNull(decision(chapter, root(gallery)))
        assertEquals(
            FullPageImageDecisionMode.AutomaticReflow,
            decision(chapter, root(inlineGallery))?.mode,
        )
        assertEquals(
            FullPageImageDecisionMode.AutomaticReflow,
            decision(chapter, root(blockStyledInlineTag))?.mode,
        )
        assertEquals(FullPageImageDecisionMode.AutomaticReflow, decision(chapter, root(similarlyNamed))?.mode)
    }

    @Test
    fun `伪元素内容不参与自动单图分析`() {
        val generated = element("::before", children = listOf(StyledText("generated")))
            .copy(source = StyledElementSource.Before)
        val cover = image()

        val decision = decision(chapter(layout = EpubLayoutType.Reflow), root(cover, generated))

        assertSame(cover, decision?.image)
        assertEquals(FullPageImageDecisionMode.AutomaticReflow, decision?.mode)
    }

    @Test
    fun `object data作为图片替换叶且无data时递归备用内容`() {
        val objectImage = StyledElement(
            tag = "object",
            attributes = mapOf("data" to "cover.jpg"),
            style = CssStyle(),
            children = listOf(StyledText("fallback text")),
        )
        val objectDecision = decision(chapter(layout = EpubLayoutType.Reflow), root(objectImage))
        val fallbackObject = objectImage.copy(attributes = emptyMap())

        assertSame(objectImage, objectDecision?.image)
        assertEquals(FullPageImageDecisionMode.AutomaticReflow, objectDecision?.mode)
        assertNull(decision(chapter(layout = EpubLayoutType.Reflow), root(fallbackObject)))
    }

    @Test
    fun `vertical comic标记后继续OPF通用分支`() {
        val decision = decision(
            chapter(
                layout = EpubLayoutType.VerticalComic,
                properties = listOf("duokan-page-fullscreen"),
            ),
            root(image(), StyledText("正文")),
        )

        assertEquals(FullPageImageDecisionMode.ExplicitOpfFlag, decision?.mode)
    }

    @Test
    fun `标准page spread不作为OPF标记且自动单图仍contain`() {
        val chapter = chapter(
            layout = EpubLayoutType.Reflow,
            properties = listOf("page-spread-left", "page-spread-right"),
        )

        val decision = decision(chapter, root(image()))

        assertEquals(FullPageImageDecisionMode.AutomaticReflow, decision?.mode)
        assertEquals(true, decision?.contain)
        assertEquals(FullPageImageAlignment.Center, decision?.horizontalAlignment)
    }

    @Test
    fun `交互全屏仅接管可见单图并保留图集`() {
        val chapter = chapter(EpubLayoutType.Reflow, listOf("duokan-page-fullscreen-interactive"))
        val cover = image(style = CssStyle(width = CssLength(30f)))
        val hidden = element("div", listOf(StyledText("备用"), image()), display = CssDisplay.None)
        val gallery = element("div", listOf(cover), attributes = mapOf("class" to "duokan-image-gallery"))
        val page = decision(chapter, root(hidden, cover))

        assertSame(cover, page?.image)
        assertEquals(false, page?.contain)
        assertNull(decision(chapter, root(hidden)))
        assertNull(decision(chapter, root(gallery)))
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

private fun decision(
    chapter: EpubChapter,
    root: StyledElement,
    viewportWidth: Float = 200f,
): FullPageImageDecision? = decideFullPageImage(chapter, root, viewportWidth)

private fun image(
    src: String = "cover.jpg",
    attributes: Map<String, String> = mapOf("src" to src),
    style: CssStyle = CssStyle(),
): StyledElement = StyledElement(
    tag = "img",
    attributes = attributes,
    style = style,
    children = emptyList(),
)

private fun element(
    tag: String,
    children: List<StyledNode> = emptyList(),
    display: CssDisplay = CssDisplay.Block,
    visibility: CssVisibility = CssVisibility.Visible,
    attributes: Map<String, String> = emptyMap(),
): StyledElement = StyledElement(
    tag = tag,
    attributes = attributes,
    style = CssStyle(display = display, visibility = visibility),
    children = children,
)
