package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubImageMetadata
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 满页定高标题容器内，底部装饰图应留在同一页，不能因下内边距被重复计入而搬页。 */
class TitlePageOverflowPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `满页定高标题容器尾部装饰图留在同页并收口到页高`() {
        val css = "html,body{margin:0;padding:0;width:100%;height:100%}" +
            ".title-page{width:100%;height:100%;margin:0;padding:18px 0;box-sizing:border-box;text-align:center}" +
            "p{margin:0;font-size:16px;line-height:20px}" +
            ".photo{margin-top:30px;text-align:center}" +
            ".photo img{width:40px;height:auto;display:inline-block}"
        val body = "<div class='title-page'><p>甲</p><div class='photo'><img src='red.png'/></div></div>"
        val pages = pages(css, body)
        assertEquals(1, pages.size)
        val page = pages.single()
        assertEquals(120f, page.flowExtent, .01f)
        val image = page.images.single()
        assertEquals(Rect(30f, 68f, 70f, 108f), image.drawRect)
        // 装饰图底 108px 已在页内；容器下内边距只补到 120px 边框盒底。
        assertEquals(120f, page.contentBounds.bottom, .01f)
    }

    @Test
    fun `阅读样式下满页定高标题容器不随文字增高也不生成空白尾页`() {
        val css = "html,body{margin:0;padding:0;width:100%;height:100%}" +
            ".title-page{width:100%;height:100%;margin:0;padding:18px 0;box-sizing:border-box;text-align:center}" +
            "p{margin:0;font-size:16px;line-height:20px}" +
            ".photo{margin-top:30px;text-align:center}" +
            ".photo img{width:40px;height:auto;display:inline-block}"
        val body = "<div class='title-page'><p>甲</p><div class='photo'><img src='red.png'/></div></div>"
        val pages = pages(css, body, CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f, paragraphSpacing = 10f))
        assertEquals(1, pages.size)
        val page = pages.single()
        assertEquals(120f, page.flowExtent, .01f)
        val image = page.images.single()
        assertEquals(20f, page.lines.single().rect.height, .01f)
        assertEquals(Rect(30f, 68f, 70f, 108f), image.drawRect)
        val oversized = pages(css.replace("width:40px", "width:60px"), body,
            CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f, paragraphSpacing = 10f)).single()
        assertEquals(120f, oversized.flowExtent, .01f)
        assertTrue(oversized.images.single().contentRect.bottom > 120f)
    }

    @Test
    fun `装饰图本身越过页底时仍保持单页裁切而不生成空白尾页`() {
        val css = "html,body{margin:0;padding:0;width:100%;height:100%}" +
            ".title-page{width:100%;height:100%;margin:0;padding:18px 0;box-sizing:border-box;text-align:center}" +
            "p{margin:0;font-size:16px;line-height:20px}" +
            ".photo{margin-top:40px;text-align:center}" +
            ".photo img{width:60px;height:auto;display:inline-block}"
        val body = "<div class='title-page'><p>甲</p><div class='photo'><img src='red.png'/></div></div>"
        val pages = pages(css, body)
        assertEquals(1, pages.size)
        val page = pages.single()
        assertEquals(120f, page.flowExtent, .01f)
        val image = page.images.single()
        assertEquals(78f, image.drawRect?.top ?: 0f, .01f)
        assertEquals(138f, image.drawRect?.bottom ?: 0f, .01f)
    }

    private fun pages(css: String, body: String, readerStyle: CssReaderStyle? = null): List<ReaderPage> {
        val entries = progressBookEntries(listOf(body), css)
        lateinit var result: List<ReaderPage>
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, readerStyle = readerStyle, loadResource = book::readResource)
            result = paginateChapterWithImageMetadata(
                chapter, styled.root, 100, 120, measurer, trimTextEdges = true,
                checkCancellation = {},
                imageMetadataFor = { path ->
                    if (path.endsWith("red.png")) EpubImageMetadata(path, true, true, IntSize(40, 40)) else null
                },
                layoutContract = ChapterLayoutContract.FrozenPublication,
                paperBounds = Rect(-10f, -20f, 110f, 140f),
            )
        }
        return result
    }
}
