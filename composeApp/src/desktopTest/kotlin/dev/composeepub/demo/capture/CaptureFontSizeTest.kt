package dev.composeepub.demo.capture

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals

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
}
