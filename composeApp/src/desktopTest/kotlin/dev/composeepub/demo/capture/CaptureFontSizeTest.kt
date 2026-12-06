package dev.composeepub.demo.capture

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CaptureFontSizeTest {
    @Test
    fun `采集记录继承与相对跨度的有效小数字号`() {
        val path = "EPUB/capture-font.xhtml"
        val large = EpubElement("span", mapOf("style" to "font-size:25.2px"), listOf(EpubText("BB")))
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText("AA"), large, EpubText("CC")))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path,
            "html,body,p {margin:0;padding:0} p {font-size:18.4px}")))
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val pages = paginateChapter(chapter, styleChapter(chapter), 320, 200, measurer)
        val capture = captureChapter(chapter, pages) { _, _ -> }
        val line = ((capture["pages"] as List<*>).single() as Map<*, *>)["lines"] as List<*>
        val record = line.single() as Map<*, *>
        val sizes = (record["runs"] as List<*>).map { ((it as Map<*, *>)["style"] as Map<*, *>)["usedFontSize"] }
        assertEquals(listOf(18.4f, 25.2f, 18.4f), sizes)
        assertEquals(18.4f, (record["style"] as Map<*, *>)["usedFontSize"])
    }

    @Test
    fun `采集继承的有序作者字族并与正式字体请求一致`() {
        val expected = listOf("Author Face", "Fallback Face", "serif")
        val inline = listOf("Inline Face", "sans-serif")
        val body = "<div><p>继承<span style=\"font-family:'Inline Face',sans-serif\">跨度</span>顺序</p></div>"
        val css = "html,body,p {margin:0;padding:0} body {font-family:\"Author Face\",'Fallback Face',serif}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val requests = mutableListOf<List<String>>()
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapter(chapter, styleChapter(chapter), 320, 200, measurer,
                fontFamilyFor = { families -> requests.add(families); FontFamily.Monospace })
            val capture = captureChapter(chapter, pages) { _, _ -> }
            val baseRequest = requests.single { it == expected }
            assertTrue(inline in requests)
            assertEquals("继承跨度顺序", capture["sourceText"])
            val record = capture.records("pages").single().records("lines").single()
            assertEquals(baseRequest, (record["style"] as Map<*, *>)["fontFamilies"])
            assertEquals(FontFamily.Monospace, pages.single().lines.single().textLayout.layoutInput.style.fontFamily)
        }
    }

    @Test
    fun `首字下沉与普通行采集基础字族并保留跨页原文和CFI`() {
        val text = "首字下沉的正文需要足够长以跨过多个页面从而验证首字和首两行不会被拆开。".repeat(3)
        val expected = listOf("Drop Cap Base", "serif")
        val body = "<p><span style=\"font-family:'Cap Face',sans-serif\">首</span>${text.drop(1)}</p>"
        val css = "html,body,p {margin:0;padding:0} " +
            "body {font-size:16px;line-height:20px;font-family:'Drop Cap Base',serif} p {initial-letter:2}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val requests = mutableListOf<List<String>>()
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapter(chapter, styleChapter(chapter), 320, 80, measurer,
                fontFamilyFor = { families -> requests.add(families); FontFamily.Monospace }, trimTextEdges = false)
            val capture = captureChapter(chapter, pages) { _, _ -> }
            val records = capture.records("pages")
            assertTrue(pages.size > 1)
            assertEquals(text, capture["sourceText"])
            assertEquals(text.length, capture["utf16Length"])
            assertEquals("首", records.first().records("lines").first()["displayText"])
            assertTrue(pages.first().lines.first().rect.height >= 39f)
            assertTrue(listOf("Cap Face", "sans-serif") in requests)
            val baseRequest = requests.single { it == expected }
            val cfi = ChapterCfiIndex(chapter)
            for ((page, record) in pages.zip(records)) {
                assertEquals(listOf(page.firstOffset, page.endOffset), record["sourceRange"])
                assertEquals(page.firstCfi, record["startCfi"])
                assertEquals(page.endCfi, record["endCfi"])
                assertNotNull(cfi.resolve(assertNotNull(record["startCfi"] as String?)))
                assertNotNull(cfi.resolve(assertNotNull(record["endCfi"] as String?), preferPrevious = true))
                for (line in record.records("lines")) {
                    assertEquals(baseRequest, (line["style"] as Map<*, *>)["fontFamilies"])
                }
            }
        }
    }

    @Test
    fun `无字族观测的行导出空值而不补造字族`() {
        val css = "html,body,p {margin:0;padding:0} body {font-family:'Observed Face',serif}"
        withEpubBook(progressBookEntries(listOf("<p>正文</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val page = paginateChapter(chapter, styleChapter(chapter), 320, 200, measurer).single()
            assertEquals(listOf("Observed Face", "serif"), page.lines.single().baseFontFamilies)
            val unobserved = ReaderPage(
                spineIndex = page.spineIndex, chapterPath = page.chapterPath,
                viewportWidth = page.viewportWidth, viewportHeight = page.viewportHeight,
                firstOffset = page.firstOffset, endOffset = page.endOffset, sourceText = page.sourceText,
                firstCfi = page.firstCfi, endCfi = page.endCfi,
                lines = page.lines.map { it.copy(baseFontFamilies = null) },
                images = page.images, backgrounds = page.backgrounds, textSlices = page.textSlices,
            )
            val capture = captureChapter(chapter, listOf(unobserved)) { _, _ -> }
            val record = capture.records("pages").single().records("lines").single()
            val style = record["style"] as Map<*, *>
            assertTrue(style.containsKey("fontFamilies"))
            assertNull(style["fontFamilies"])
            assertEquals("正文", capture["sourceText"])
        }
    }

    private fun Map<*, *>.records(key: String): List<Map<*, *>> = (this[key] as List<*>).map { it as Map<*, *> }
}
