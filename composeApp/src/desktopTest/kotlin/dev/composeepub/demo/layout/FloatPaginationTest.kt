package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FloatPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `左浮图片后的文字按剩余宽度绕排且来源连续`() {
        val text = "浮动图片左侧绕排测试正文，后续文字必须避开图片矩形并保持原文顺序。".repeat(6)
        val page = pages(chapter(listOf(paragraph(img("float.png"), EpubText(text))), floatCss("left"))).single()
        val image = page.images.single()
        assertEquals(text, page.sourceText)
        assertEquals(0, page.firstOffset)
        assertEquals(text.length, page.endOffset)
        val wrapped = page.lines.filter { it.rect.bottom > image.rect.top && it.rect.top < image.rect.bottom }
        assertTrue(wrapped.isNotEmpty())
        assertTrue(wrapped.all { it.rect.left >= image.rect.right - 0.5f })
        assertTrue(page.lines.any { it.rect.top >= image.rect.bottom - 0.5f && it.rect.left < 0.5f })
        val index = ChapterCfiIndex(chapter(listOf(paragraph(img("float.png"), EpubText(text))), floatCss("left")))
        assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
        assertNotNull(index.resolve(assertNotNull(page.endCfi)))
    }

    @Test
    fun `右浮图片后的文字靠左收窄`() {
        val text = "右浮图片绕排测试正文需要足够长以覆盖图片高度的行数。".repeat(6)
        val chapter = chapter(listOf(paragraph(img("right.png"), EpubText(text))), floatCss("right"))
        val page = pages(chapter).single()
        val image = page.images.single()
        assertEquals(320f, image.rect.right)
        val wrapped = page.lines.filter { it.rect.bottom > image.rect.top && it.rect.top < image.rect.bottom }
        assertTrue(wrapped.isNotEmpty())
        assertTrue(wrapped.all { it.rect.right <= image.rect.left + 0.5f })
        assertEquals(text, page.sourceText)
    }

    @Test
    fun `clear both 将后续块推到浮动底边之下`() {
        val chapter = chapter(
            listOf(
                paragraph(img("left.png")),
                EpubElement("div", mapOf("style" to "clear: both; height: 10px"), emptyList()),
                paragraph(EpubText("清除后的正文")),
            ),
            floatCss("left"),
        )
        val page = pages(chapter).single()
        val image = page.images.single()
        val after = page.lines.single { it.textLayout.layoutInput.text.text == "清除后的正文" }
        assertTrue(after.rect.top >= image.rect.bottom - 0.5f)
    }

    @Test
    fun `页底放不下的浮动图片换页后置顶`() {
        val chapter = chapter(
            listOf(
                paragraph(EpubText("页首正文占用若干行以便浮动图片在页底放不下。".repeat(3))),
                paragraph(img("tall.png")),
            ),
            floatCss("left", height = 70),
        )
        val pages = pages(chapter, height = 100)
        assertEquals(2, pages.size)
        assertTrue(pages[0].images.isEmpty())
        assertEquals(0f, pages[1].images.single().rect.top)
    }

    @Test
    fun `浮动绕排跨页时原文只出现一次且页 CFI 可解析`() {
        val text = "浮动绕排跨页文本需要多次换行验证来源不重复不丢失。".repeat(8)
        val chapter = chapter(listOf(paragraph(img("float.png"), EpubText(text))), floatCss("left"))
        val pages = pages(chapter, height = 80)
        assertTrue(pages.size >= 2)
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val index = ChapterCfiIndex(chapter)
        for (page in pages) {
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
        }
    }

    private fun pages(chapter: EpubChapter, height: Int = 300): List<ReaderPage> = paginateChapter(
        chapter, styleChapter(chapter), 320, height, measurer, trimTextEdges = false,
    ) { ImageBitmap(80, 80) }

    private fun floatCss(side: String, height: Int = 60) =
        "img { float: $side; width: 60px; height: ${height}px; margin: 0 }"

    private fun img(src: String) = EpubElement("img", mapOf("src" to src), emptyList())

    private fun paragraph(vararg content: EpubNode) = EpubElement("p", emptyMap(), content.toList())

    private fun chapter(content: List<EpubNode>, css: String): EpubChapter {
        val path = "OPS/float.xhtml"
        val body = EpubElement("body", emptyMap(), content)
        val base = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } p { margin: 0 }"
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, base + css)),
        )
    }
}
