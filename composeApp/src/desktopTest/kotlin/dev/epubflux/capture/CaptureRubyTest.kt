package dev.epubflux.capture

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.epubflux.css.styleChapter
import dev.epubflux.epub.EpubChapter
import dev.epubflux.epub.EpubElement
import dev.epubflux.epub.EpubStyleSheet
import dev.epubflux.epub.EpubText
import dev.epubflux.layout.cssDensity
import dev.epubflux.layout.paginateChapter
import dev.epubflux.position.ChapterCfiIndex
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class CaptureRubyTest {
    @Test
    fun `采集正式注音字符框和跨rb基文来源而不把注音写入正文`() {
        val path = "EPUB/capture-ruby.xhtml"
        val ruby = EpubElement("ruby", emptyMap(), listOf(
            EpubElement("rb", emptyMap(), listOf(EpubText("山"))),
            EpubElement("rb", emptyMap(), listOf(EpubText("水"))),
            EpubElement("rt", emptyMap(), listOf(EpubText("shan shui"))),
        ))
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText("前"), ruby, EpubText("后")))
        val body = EpubElement("body", emptyMap(), listOf(paragraph))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)), listOf(EpubStyleSheet(path,
            "html,body,p {margin:0;padding:0} p {font-size:18.4px;line-height:30px} rt {font-size:9.2px;color:red;ruby-position:under}")))
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val pages = paginateChapter(chapter, styleChapter(chapter), 320, 200, measurer)
        val capture = captureChapter(chapter, pages) { _, _ -> }
        val page = (capture["pages"] as List<*>).single() as Map<*, *>
        val record = (page["objects"] as List<*>).single() as Map<*, *>
        assertEquals("前山水后", capture["sourceText"])
        assertEquals("ruby", record["kind"])
        assertEquals("shan shui", record["text"])
        assertEquals("under", record["position"])
        val cfi = ChapterCfiIndex(chapter)
        assertEquals(cfi.pointAt(listOf(0, 0, 1, 0, 0), 0), record["cfi"])
        assertEquals(cfi.pointAt(listOf(0, 0, 1, 1, 0), 1), record["endCfi"])
        assertNotNull(cfi.resolve(record["cfi"] as String))
        assertNotNull(cfi.resolve(record["endCfi"] as String, preferPrevious = true))
        assertEquals(listOf(1, 3), record["baseLayoutRange"])
        assertEquals(0, record["lineIndex"])
        val rect = record["rect"] as List<*>
        assertTrue((rect[2] as Float) > 0f && (rect[3] as Float) > 0f)
        assertNotEquals(record["baseLineRect"], rect)
        assertEquals(9.2f, (record["style"] as Map<*, *>)["usedFontSize"])
    }
}
