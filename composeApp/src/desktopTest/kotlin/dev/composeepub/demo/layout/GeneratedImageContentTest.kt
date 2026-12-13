package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class GeneratedImageContentTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val icon = ImageBitmap(24, 20)
    private val picture = "content:url('../art/icon%20%23.png');width:12px;height:10px"

    @Test
    fun 弹性布局生成图片以样式表目录为基准且外边距只计一次() {
        val page = page("<p>甲乙</p>", "p{display:flex}p::before{$picture;margin:0 5px 0 3px}")
        val image = page.images.single()
        assertEquals("OPS/art/icon #.png", image.resourcePath)
        assertEquals(3f, image.contentRect.left, .01f)
        assertEquals(12f, image.contentRect.width, .01f)
        assertEquals(10f, image.contentRect.height, .01f)
        assertEquals(20f, page.tableLines.single { it.firstCfi != null }.rect.left, .01f)
    }

    @Test
    fun 多栏生成图片只占显示位置不进入原文与锚点() {
        val page = page("<div><p>甲</p><p>乙</p></div>",
            "div{column-count:2;column-gap:0}p:after{$picture}")
        assertEquals(2, page.images.size)
        assertEquals(120f, page.images[1].contentRect.left - page.images[0].contentRect.left, .01f)
        assertTrue(page.lines.all { it.textLayout.layoutInput.text.text.endsWith('\uFFFC') })
    }

    @Test
    fun 混合内容与外部图片仍不可用且不恢复旧声明() {
        for (content in listOf("url('../art/icon%20%23.png') '尾'", "'前' url(icon.png)",
            "url(https://example.org/icon.png)", "url(data:image/png;base64,AA==)")) {
            val page = page("<p>甲乙</p>", "p::after{content:'早期';content:$content}")
            assertTrue(page.images.isEmpty())
            assertEquals("甲乙", page.lines.single().textLayout.layoutInput.text.text)
        }
    }

    private fun page(body: String, css: String): ReaderPage {
        val entries = progressBookEntries(listOf(body)).toMutableMap()
        val chapterKey = "OPS/chapter0.xhtml"
        entries[chapterKey] = entries.getValue(chapterKey).decodeToString().replace("</head>",
            "<link rel='stylesheet' href='styles/base.css'/></head>").encodeToByteArray()
        entries["OPS/styles/base.css"] = ("*{padding:0;margin:0;font-size:12px;line-height:20px;text-indent:0}" + css).encodeToByteArray()
        for (key in listOf("OPS/art/icon #.png", "OPS/icon #.png")) entries[key] = byteArrayOf(1)
        lateinit var page: ReaderPage
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, book::readResource)
            val index = ChapterCfiIndex(chapter)
            assertEquals("甲乙", ChapterTextCoordinates(chapter, styled).text)
            page = paginateChapterWithImageMetadata(chapter, styled, 240, 200, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { check(it == "OPS/art/icon #.png") { it }; icon }).single()
            assertEquals("甲乙", page.sourceText)
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
            for (image in page.images) {
                assertNull(image.domPath)
                assertNull(image.cfi)
            }
        }
        return page
    }
}
