package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubSpineProperties
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FullPageImagePaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val bitmap = ImageBitmap(300, 100)
    private val smallBitmap = ImageBitmap(30, 10)

    @Test
    fun `fixedPage单图默认contain忽略作者尺寸并保留有效图片CFI命中`() {
        val chapter = chapter(
            listOf(img(width = "0", height = "0")),
            layout = EpubLayoutExtension(layout = EpubLayoutType.FixedPage),
        )

        val page = paginate(chapter, imageFor = { smallBitmap }).single()
        val image = page.images.single()
        val index = ChapterCfiIndex(chapter)

        assertEquals("", page.sourceText)
        assertEquals(0, page.firstOffset)
        assertEquals(0, page.endOffset)
        assertTrue(page.lines.isEmpty())
        assertTrue(page.backgrounds.isEmpty())
        assertTrue(page.textSlices.isEmpty())
        assertEquals(0, image.anchorOffset)
        assertEquals("OPS/cover.png", image.resourcePath)
        assertEquals(null, image.sourceRect)
        assertEquals(200f, image.rect.width, 0.01f)
        assertEquals(200f / 3f, image.rect.height, 0.01f)
        assertEquals((200f - image.rect.height) / 2f, image.rect.top, 0.01f)
        assertEquals(image.cfi, page.firstCfi)
        assertEquals(image.cfi, page.endCfi)
        assertEquals(DocumentPoint(listOf(0, 0), null), index.resolve(assertNotNull(image.cfi)))
        assertEquals(image.cfi, page.hitTest(image.rect.center, index)?.cfi)
    }

    @Test
    fun `fullscreen横图以中心裁切到视口比例`() {
        val page = paginate(chapter(listOf(img()), "duokan-page-fullscreen"), imageFor = { bitmap }).single()
        val image = page.images.single()

        assertEquals(0f, image.rect.left)
        assertEquals(0f, image.rect.top)
        assertEquals(200f, image.rect.width)
        assertEquals(200f, image.rect.height)
        assertEquals(100, image.sourceRect?.left)
        assertEquals(0, image.sourceRect?.top)
        assertEquals(200, image.sourceRect?.right)
        assertEquals(100, image.sourceRect?.bottom)
    }

    @Test
    fun `fullscreenspread左右标记分别贴齐源图裁切边`() {
        val left = paginate(chapter(listOf(img()), "duokan-page-fullscreen-spread-left"), imageFor = { bitmap })
            .single().images.single().sourceRect
        val right = paginate(chapter(listOf(img()), "duokan-page-fullscreen-spread-right"), imageFor = { bitmap })
            .single().images.single().sourceRect

        assertEquals(0, left?.left)
        assertEquals(100, left?.right)
        assertEquals(200, right?.left)
        assertEquals(300, right?.right)
    }

    @Test
    fun `fitWindow与fullscreen并存时contain优先`() {
        val page = paginate(
            chapter(listOf(img()), "duokan-page-fullscreen duokan-page-fitwindow"),
            imageFor = { bitmap },
        ).single()

        assertNull(page.images.single().sourceRect)
        assertEquals(200f, page.images.single().rect.width, 0.01f)
        assertTrue(page.images.single().rect.top > 0f)
    }

    @Test
    fun `稳定页观察器一次提交图片页并标记完成`() {
        val chapter = chapter(listOf(img()), "duokan-page-fullscreen")
        val published = mutableListOf<Pair<List<ReaderPage>, Boolean>>()

        val pages = paginateChapterWithCancellation(
            chapter = chapter,
            styledRoot = styleChapter(chapter),
            viewportWidth = 200,
            viewportHeight = 200,
            textMeasurer = measurer,
            checkCancellation = {},
            onStablePages = { added, complete -> published += added to complete },
            imageFor = { bitmap },
        )

        assertEquals(1, published.size)
        assertEquals(true, published.single().second)
        assertEquals(1, published.single().first.size)
        assertSame(pages.single(), published.single().first.single())
    }

    @Test
    fun `多图或可见正文安全回退且原文图片锚点保留`() {
        val twoImages = chapter(listOf(img(), img()), "duokan-page-fullscreen")
        val textAndImage = chapter(listOf(EpubText("保留正文"), img()), "duokan-page-fullscreen")

        val multiple = paginate(twoImages, imageFor = { bitmap })
        val mixed = paginate(textAndImage, imageFor = { bitmap })

        assertEquals("", multiple.joinToString("") { it.sourceText })
        assertEquals(2, multiple.sumOf { it.images.size })
        assertTrue(multiple.flatMap { it.images }.all { it.cfi != null && it.domPath != null })
        assertEquals("保留正文", mixed.joinToString("") { it.sourceText })
        assertTrue(mixed.any { page -> page.lines.any { it.sourceRuns.isNotEmpty() } })
        assertEquals(1, mixed.sumOf { it.images.size })
    }

    @Test
    fun `资源缺失和普通reflow单图都使用原有分页`() {
        val marked = chapter(listOf(img()), "duokan-page-fullscreen")
        val missing = paginate(marked, imageFor = { null }).single()
        val reflow = paginate(chapter(listOf(img())), imageFor = { bitmap }).single()
        val verticalComic = chapter(
            listOf(img()),
            properties = "duokan-page-fullscreen",
            layout = EpubLayoutExtension(layout = EpubLayoutType.VerticalComic),
        )
        val verticalComicPage = paginate(verticalComic, imageFor = { bitmap }).single()

        assertEquals("", missing.sourceText)
        assertNull(missing.images.single().bitmap)
        assertNotNull(missing.images.single().cfi)
        assertEquals(DocumentPoint(listOf(0, 0), null), ChapterCfiIndex(marked).resolve(missing.images.single().cfi!!))
        assertEquals("", reflow.sourceText)
        assertNull(reflow.images.single().sourceRect)
        assertEquals("", verticalComicPage.sourceText)
        assertNull(verticalComicPage.images.single().sourceRect)
    }

    @Test
    fun `不可定位的图片节点回退到普通原文分页`() {
        val chapter = chapter(listOf(img()), "duokan-page-fullscreen")
        val styled = styleChapter(chapter)
        val body = styled.children.filterIsInstance<StyledElement>().single()
        val image = body.children.filterIsInstance<StyledElement>().single().copy(sourcePath = listOf(99))
        val unlocatable = styled.copy(children = listOf(body.copy(children = listOf(image))))

        val page = paginate(chapter, unlocatable, imageFor = { bitmap }).single()

        assertEquals("", page.sourceText)
        assertEquals(1, page.images.size)
        assertNull(page.images.single().cfi)
        assertNull(page.images.single().sourceRect)
    }

    private fun paginate(chapter: EpubChapter, imageFor: (String) -> ImageBitmap?): List<ReaderPage> = paginateChapter(
        chapter,
        styleChapter(chapter),
        viewportWidth = 200,
        viewportHeight = 200,
        textMeasurer = measurer,
        imageFor = imageFor,
    )

    private fun paginate(
        chapter: EpubChapter,
        styledRoot: StyledElement,
        imageFor: (String) -> ImageBitmap?,
    ): List<ReaderPage> = paginateChapter(
        chapter,
        styledRoot,
        viewportWidth = 200,
        viewportHeight = 200,
        textMeasurer = measurer,
        imageFor = imageFor,
    )

    private fun chapter(
        children: List<EpubNode>,
        properties: String? = null,
        layout: EpubLayoutExtension = EpubLayoutExtension.none,
    ): EpubChapter {
        val path = "OPS/full-page.xhtml"
        return EpubChapter(
            spineIndex = 0,
            path = path,
            root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), children))),
            styleSheets = listOf(EpubStyleSheet(path, "html,body { margin:0; padding:0 } img { display:block }")),
            spineProperties = EpubSpineProperties(properties?.split(Regex("\\s+")) ?: emptyList()),
            layoutExtension = layout,
        )
    }

    private fun img(width: String? = null, height: String? = null): EpubElement = EpubElement(
        "img",
        buildMap {
            put("src", "cover.png")
            width?.let { put("width", it) }
            height?.let { put("height", it) }
        },
        emptyList(),
    )
}
