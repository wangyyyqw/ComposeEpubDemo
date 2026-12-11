package dev.composeepub.demo.epub

import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EpubUnterminatedNamedEntityTest {
    @Test
    fun `缺分号copy与nbsp按作者字面保留`() {
        for (text in listOf("A&copy B", "A&nbsp B", "&copy", "&nbsp")) {
            withEpubBook(documentEntries("<html><body><p id='p'>$text</p></body></html>")) { book ->
                val chapter = book.loadChapter(0)
                assertEquals(EpubText(text), chapter.unterminatedParagraph().children.single(), text)
                assertEquals(text, ChapterTextCoordinates(chapter, styleChapter(chapter)).text, text)
            }
        }
    }

    @Test
    fun `缺分号文本不吞掉同节点后续未知数字转义及已知实体修正`() {
        val body = "A&copy B|N&nbsp O|C&fooBar;D|E&#x110000;F|G&amp;copy;H|I&NotEqualTilde;J|K&nbsp;L"
        val expected = "A&copy B|N&nbsp O|C D|E&#x110000;F|G&copy;H|I≂̸J|K\u00a0L"
        withEpubBook(documentEntries("<html><body><p id='p'>$body</p></body></html>")) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(EpubText(expected), chapter.unterminatedParagraph().children.single())
            val path = chapter.resolveFragment("p") + 0
            val cfi = ChapterCfiIndex(chapter)
            assertEquals(DocumentPoint(path, expected.length), cfi.resolve(assertNotNull(cfi.pointAt(path, expected.length))))
            assertNull(cfi.pointAt(path, expected.length + 1))
        }
    }

    @Test
    fun `CRLF范围恢复保留UTF16文本长度和相邻节点来源CFI`() {
        val markup = "<html>\r\n<body><p id='p'>前😀&copy 后&fooBar;&#x110000;<span id='tail'>尾&nbsp 文</span>|&amp;copy|&copy;</p></body></html>"
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val first = "前😀&copy 后 &#x110000;"
            assertEquals(listOf(EpubText(first), EpubElement("span", mapOf("id" to "tail"), listOf(EpubText("尾&nbsp 文"))),
                EpubText("|&copy|©")), chapter.unterminatedParagraph().children)
            val path = chapter.resolveFragment("p") + 0
            val cfi = ChapterCfiIndex(chapter)
            for (offset in listOf(3, 8, first.length)) {
                assertEquals(DocumentPoint(path, offset), cfi.resolve(assertNotNull(cfi.pointAt(path, offset))))
            }
            assertNull(cfi.pointAt(path, first.length + 1))
            val tailPath = chapter.resolveFragment("tail") + 0
            assertEquals(DocumentPoint(tailPath, 8), cfi.resolve(assertNotNull(cfi.pointAt(tailPath, 8))))
            val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
            assertEquals("${first}尾&nbsp 文|&copy|©", coordinates.text)
            assertEquals(1.0, coordinates.ratioForCfi(assertNotNull(coordinates.cfiForRatio(1.0))))
        }
    }
}

private fun EpubChapter.unterminatedParagraph(): EpubElement = root.children.filterIsInstance<EpubElement>()
    .single { it.tag == "body" }.children.filterIsInstance<EpubElement>().single { it.tag == "p" }
