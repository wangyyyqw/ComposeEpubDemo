package dev.composeepub.demo.capture

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class CaptureQuotesTest {
    @Test
    fun `嵌套短引文继承作者两级引号且生成字符不进入正文或CFI`() {
        val body = "<p>前<q>甲<q>乙</q>丙</q>后</p>"
        val defaults = capture(body, "")
        assertEquals("前“甲‘乙’丙”后", defaults["displayText"])
        val custom = capture(body, "p{quotes:'「' '」' '『' '』'}")
        val suppressed = capture(body, "p{quotes:none}")
        assertEquals("前「甲『乙』丙」后", custom["displayText"])
        assertEquals(listOf("「", "『", "』", "」"), custom.generated().map { it["text"] })
        assertEquals(listOf(1, 3, 5, 7), custom.generated().map { it["at"] })
        assertEquals("前甲乙丙后", suppressed["displayText"])
        assertEquals(emptyList(), suppressed.generated())
        assertEquals(suppressed["sourceRanges"], custom["sourceRanges"])
        assertEquals(suppressed["startCfi"], custom["startCfi"])
        assertEquals(suppressed["endCfi"], custom["endCfi"])
    }

    @Test
    fun `作者伪元素覆盖默认引号且普通跨度不会生成引号`() {
        val record = capture("<p>前<q>甲</q><span>乙</span>丙后</p>",
            "p{quotes:'「' '」'} q::before{content:none} q::after{content:'!'}")
        assertEquals("前甲!乙丙后", record["displayText"])
        assertEquals(listOf("!"), record.generated().map { it["text"] })
    }

    private fun capture(body: String, css: String): Map<*, *> {
        lateinit var record: Map<*, *>
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapter(chapter, styled.root, 320, 200, measurer)
            val data = captureChapter(chapter, pages) { _, _ -> }
            val page = (data["pages"] as List<*>).single() as Map<*, *>
            val line = (page["lines"] as List<*>).single() as Map<*, *>
            assertEquals("前甲乙丙后", data["sourceText"])
            assertEquals(listOf(listOf(0, 5)), line["sourceRanges"])
            val index = ChapterCfiIndex(chapter)
            assertNotNull(index.resolve(assertNotNull(line["startCfi"] as? String)))
            assertNotNull(index.resolve(assertNotNull(line["endCfi"] as? String), preferPrevious = true))
            record = line
        }
        return record
    }

    private fun Map<*, *>.generated(): List<Map<*, *>> =
        (this["generated"] as List<*>).map { it as Map<*, *> }
}
