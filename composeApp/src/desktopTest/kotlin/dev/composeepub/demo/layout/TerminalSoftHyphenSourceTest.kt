package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterTextCoordinates
import kotlin.test.Test
import kotlin.test.assertEquals

class TerminalSoftHyphenSourceTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `段尾软连字符留在分页原文和UTF16范围`() {
        for (mode in listOf("auto", "manual", "none")) {
            checkTerminal(mode, "hyphen\u00AD")
            checkTerminal(mode, "internationalization\u00AD")
        }
    }

    private fun checkTerminal(mode: String, text: String) {
        val path = "EPUB/chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(EpubText(text)))
        val chapter = EpubChapter(0, path,
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(paragraph)))),
            listOf(EpubStyleSheet(path, "html,body,p{margin:0}body{font-size:16px}p{hyphens:$mode}")))
        val styled = styleChapter(chapter, baseLineHeight = null)
        val pages = paginateChapter(chapter, styled, 240, 320, measurer, trimTextEdges = false)

        assertEquals(text, ChapterTextCoordinates(chapter, styled).text)
        assertEquals(text, pages.joinToString("") { it.sourceText }, mode)
        assertEquals(text.length, pages.single().endOffset)
        assertEquals(null, pages.last().lines.last().hyphenTail)
    }
}
