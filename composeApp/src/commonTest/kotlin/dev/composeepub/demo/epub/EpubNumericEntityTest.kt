package dev.composeepub.demo.epub

import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EpubNumericEntityTest {
    @Test
    fun `超界数字引用保留字面并按真实UTF16长度生成CFI`() {
        withEpubBook(documentEntries("<html>\r\n<body><p id='p'>A&#x110000;B</p></body></html>")) { book ->
            val chapter = book.loadChapter(0)
            val expected = "A&#x110000;B"
            assertEquals(EpubText(expected), chapter.numericParagraph().children.single())
            assertEquals(12, expected.length)
            val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
            assertEquals(expected, coordinates.text)
            val path = chapter.resolveFragment("p") + 0
            val cfi = ChapterCfiIndex(chapter)
            assertEquals(DocumentPoint(path, 11), cfi.resolve(assertNotNull(cfi.pointAt(path, 11))))
            assertEquals(DocumentPoint(path, 12), cfi.resolve(assertNotNull(coordinates.cfiForRatio(1.0))))
            assertNull(cfi.pointAt(path, 13))
        }
    }

    @Test
    fun `同一文本节点混排超界有效符号空白与溢出数字引用按冻结规则解码`() {
        val body = numericCases.joinToString("|") { (reference, _) -> "A${reference}B" }
        val expected = numericCases.joinToString("|") { (_, text) -> "A${text}B" }
        withEpubBook(documentEntries("<html><body><p id='p'>$body</p></body></html>")) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(EpubText(expected), chapter.numericParagraph().children.single())
            val path = chapter.resolveFragment("p") + 0
            val cfi = ChapterCfiIndex(chapter)
            assertEquals(DocumentPoint(path, expected.length), cfi.resolve(assertNotNull(cfi.pointAt(path, expected.length))))
            assertNull(cfi.pointAt(path, expected.length + 1))
        }
    }

    @Test
    fun `正文数字恢复不重解转义字面CDATA与属性且保留命名实体合同`() {
        val body = "A&#x110000;B|&#65;|&amp;#x110000;|&fooBar;|&nbsp;|&amp;fooBar;"
        val markup = "<html><body><p id='p' data-value='&amp;#x110000;'>$body<![CDATA[|&#x110000;]]></p></body></html>"
        withEpubBook(documentEntries(markup)) { book ->
            val paragraph = book.loadChapter(0).numericParagraph()
            val expected = "A&#x110000;B|A|&#x110000;| |\u00a0|&fooBar;|&#x110000;"
            assertEquals("&#x110000;", paragraph.attributes["data-value"])
            assertEquals(expected, paragraph.children.filterIsInstance<EpubText>().joinToString("") { it.text })
        }
    }
}

private fun EpubChapter.numericParagraph(): EpubElement = root.children.filterIsInstance<EpubElement>()
    .single { it.tag == "body" }.children.filterIsInstance<EpubElement>().single { it.tag == "p" }

private val numericCases = listOf(
    "&#x110000;" to "&#x110000;",
    "&#65;" to "A",
    "&#x80;" to "\u0080",
    "&#128;" to "\u0080",
    "&#x9F;" to "\u009f",
    "&#0;" to "\u0000",
    "&#xD800;" to "\ud800",
    "&#xDFFF;" to "\udfff",
    "&#xFFFE;" to "\ufffe",
    "&#x10ffff;" to "\udbff\udfff",
    "&#x10FFFF;" to "\udbff\udfff",
    "&#1114111;" to "\udbff\udfff",
    "&#X1f600;" to "😀",
    "&#1114112;" to "&#1114112;",
    "&#18446744073709551616;" to "&#18446744073709551616;",
    "&#999999999999999999999999999999999999999999999999999999999999999999;" to "&#999999999999999999999999999999999999999999999999999999999999999999;",
    "&#00000000000000000000000000000000000000065;" to "A",
    "&#x00000000000000000000000000000000000000041;" to "A",
    "&#+65;" to "A",
    "&#x+41;" to "A",
    "&#-0;" to "\u0000",
    "&#x-0;" to "\u0000",
    "&#-65;" to "&#-65;",
    "&#x-41;" to "&#x-41;",
    "&#X+110000;" to "&#X+110000;",
    "&#x-110000;" to "&#x-110000;",
    "&# 65 ;" to "A",
    "&#x 41 ;" to "A",
    "&#\u008565\u0085;" to "A",
    "&#\ufeff65\ufeff;" to "A",
    "&#0x41;" to "&#0x41;",
    "&#x0x41;" to "&#x0x41;",
    "&#x110000y;" to "&#x110000y;",
    "&#;" to "&#;",
    "&#x;" to "&#x;",
)
