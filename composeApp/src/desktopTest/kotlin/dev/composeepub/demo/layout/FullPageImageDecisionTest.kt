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
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.EpubSpineProperties
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame

class FullPageImageDecisionTest {
    @Test
    fun 全书固定版与章节覆盖只按书脊声明生效() {
        for (fixed in listOf(true, false)) {
            val files = progressBookEntries(List(3) { "<img src='cover.png'/>" }).toMutableMap()
            val global = if (fixed) "pre-paginated" else "reflowable"
            files["OPS/book.opf"] = files.getValue("OPS/book.opf").decodeToString()
                .replace("</metadata>", "<meta property='rendition:layout'>$global</meta></metadata>")
                .replace("idref=\"chapter1\"", "idref='chapter1' properties='rendition:layout-reflowable'")
                .replace("idref=\"chapter2\"", "idref='chapter2' properties='rendition:layout-pre-paginated'")
                .encodeToByteArray()
            withEpubBook(files) { book ->
                val modes = List(3) { decision(book.loadChapter(it), root(image()))?.mode }
                val mode = FullPageImageDecisionMode.FixedLayout
                assertEquals(listOf(if (fixed) mode else null, null, mode), modes)
            }
        }
    }

    @Test
    fun 标题包图需要首章封面替代文字或标题自身的封面语义() {
        val book = chapter(EpubLayoutType.Reflow).copy(
            resourcePaths = EpubResourcePaths(listOf("EPUB/book.jpg", "EPUB/art.jpg", "EPUB/cover.jpg")),
        )
        val later = book.copy(spineIndex = 1)
        val art = image(attributes = mapOf("src" to "art.jpg", "alt" to "封面"))
        val floating = FullPageImageDecisionMode.FloatingCover
        for (tag in listOf("h1", "h2", "h3", "h4", "h5", "h6")) {
            val page = root(element(tag, listOf(art)), element("script"))
            assertEquals(floating, decision(book, page)?.mode)
            assertNull(decision(later, page))
        }
        for (marker in listOf("title" to "第二卷封面", "role" to "doc-cover", "epub:type" to "cover")) {
            val page = root(element("h2", listOf(image("art.jpg")), attributes = mapOf(marker)))
            assertEquals(floating, decision(later, page)?.mode)
        }
        for (name in listOf("id", "class")) {
            assertNull(decision(book, root(element("h2", listOf(image("art.jpg")), attributes = mapOf(name to "cover")))))
        }
        assertNull(decision(later, root(element("h1", listOf(image("book.jpg"))))))
        assertNull(decision(book, root(element("h1", listOf(image("art.jpg"))))))
        assertNull(decision(book, root(element("h1", listOf(image("cover.jpg"))))))
        val hidden = element("h1", display = CssDisplay.None, attributes = mapOf("class" to "cover"))
        assertNull(decision(later, root(hidden, element("h2", listOf(art)))))
        assertNull(decision(book, root(element("h1", listOf(art, StyledText("图注"))))))
        assertNull(decision(book, root(element("h1", listOf(element("a", listOf(art)))))))
        assertNull(decision(book, root(element("h1", listOf(art), attributes = mapOf("onclick" to "open()")))))
        assertNull(decision(book, root(element("h1", listOf(art, art)))))
        assertNull(decision(book, root(element("h1", listOf(art)), element("p", listOf(StyledText("正文"))))))
    }

    @Test
    fun 单图视框和封面路径均不指定版式() {
        val path = "EPUB/cover.jpg"
        val book = chapter(EpubLayoutType.Reflow).copy(
            resourcePaths = EpubResourcePaths(listOf(path, "EPUB/other.jpg")),
        )
        val attrs = mapOf("width" to "875", "height" to "1263", "xlink:href" to "cover.jpg")
        val image = element("image", attributes = attrs)
        fun svg(child: StyledElement) = element("svg", listOf(child), attributes = mapOf(
            "width" to "100%", "height" to "100%", "viewBox" to "0 0 875 1263", "preserveAspectRatio" to "none",
        ))
        val page = root(svg(image))
        assertNull(decision(book, page))
        for (change in listOf("x" to "12", "preserveAspectRatio" to "none")) {
            assertNull(decision(book, root(svg(image.copy(attributes = attrs + change)))))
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
    fun 多看卷封依赖明确语义且不接管普通插图和混排() {
        val flag = "duokan-page-fullscreen-spread-right"
        val book = chapter(EpubLayoutType.Reflow, listOf(flag)).copy(spineIndex = 7)
        val art = image("art.jpg")
        fun wrapped(name: String, value: String) = root(element("div", listOf(art), attributes = mapOf(name to value)))
        val cover = wrapped("epub:type", "cover")
        val mode = FullPageImageDecisionMode.FullscreenCover
        assertEquals(mode, decision(book, cover)?.mode)
        assertEquals(FullPageImageAlignment.Right, decision(book, cover)?.horizontalAlignment)
        assertEquals(mode, decision(book, wrapped("role", "doc-cover"))?.mode)
        assertEquals(mode, decision(book.copy(path = "EPUB/volume-cover2.xhtml"), root(art))?.mode)
        assertEquals(FullPageImageAlignment.Right, decision(book, wrapped("class", "cover"))?.horizontalAlignment)
        assertEquals(FullPageImageAlignment.Right, decision(book, root(cover, StyledText("题注")))?.horizontalAlignment)
        for (flag2 in listOf("duokan-page-fitwindow", "duokan-page-fullscreen-interactive")) {
            val special = chapter(EpubLayoutType.Reflow, listOf(flag, flag2))
            assertEquals(FullPageImageDecisionMode.ExplicitOpfFlag, decision(special, cover)?.mode)
        }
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
    fun 仅独立的双百分百图片可接管重排页() {
        val chapter = chapter(EpubLayoutType.Reflow)
        val full = CssLength(100f, CssLengthUnit.Percent)
        val art = image()
        val sized = art.copy(style = CssStyle(width = full, height = full, maxWidth = full))
        val hidden = element("p", listOf(StyledText("隐藏内容")), display = CssDisplay.None)
        val body = root(StyledText("  "), hidden, element("section", listOf(sized)))
        assertEquals(FullPageImageDecisionMode.CssFullPage, decision(chapter.copy(spineIndex = 7), body)?.mode)
        assertNull(decision(chapter, root(sized, StyledText("图注"))))
        assertNull(decision(chapter, root(sized, sized)))
        for (node in listOf(
            art, art.copy(style = CssStyle(width = full)), art.copy(style = CssStyle(height = full)),
            sized.copy(attributes = sized.attributes + ("width" to "100%")),
            element("a", listOf(sized), attributes = mapOf("href" to "#next")),
            element("div", listOf(sized), attributes = mapOf("class" to "duokan-image-gallery")),
            art.copy(attributes = art.attributes + ("width" to "320")),
            element("div", listOf(art), attributes = mapOf("class" to "duokan-image-gallery")),
            element("object", attributes = mapOf("data" to "cover.jpg")),
        )) assertNull(decision(chapter, root(node)))
    }

    @Test
    fun 显式固定版忽略脚本和替换元素的备用文本() {
        val item = element("object", listOf(StyledText("后备文字")), attributes = mapOf("data" to "cover.jpg"))
        val script = element("script", listOf(image("script.jpg")))
        val chapter = chapter(EpubLayoutType.FixedPage)
        assertSame(item, decision(chapter, root(item, script))?.image)
        assertNull(decision(chapter, root(item.copy(attributes = emptyMap()))))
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
    fun `标准page spread只声明跨页位置`() {
        val chapter = chapter(
            layout = EpubLayoutType.Reflow,
            properties = listOf("page-spread-left", "page-spread-right"),
        )

        val decision = decision(chapter, root(image()))

        assertNull(decision)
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
): FullPageImageDecision? = decideFullPageImage(chapter, root)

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
