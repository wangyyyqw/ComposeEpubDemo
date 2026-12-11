package dev.composeepub.demo.epub

import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EpubUnknownNamedEntityTest {
    @Test
    fun replacesUnknownNamedEntitiesWithoutTouchingCdataOrEscapedAmpersands() {
        val markup = """<html><body><p id="p" data-value="&fooBar;" data-escaped="&amp;fooBar;">KNOWN&nbsp;ENTITY|UNKNOWN&fooBar;ENTITY|TAIL|ESCAPED&amp;fooBar;|BAD&foo-bar;|SHORT&a;<![CDATA[|CDATA&fooBar;]]></p></body></html>"""
        withEpubBook(unknownEntityEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val paragraph = chapter.root.paragraph()
            val expected = "KNOWN\u00a0ENTITY|UNKNOWN ENTITY|TAIL|ESCAPED&fooBar;|BAD&foo-bar;|SHORT&a;|CDATA&fooBar;"
            assertEquals(" ", paragraph.attributes["data-value"])
            assertEquals("&fooBar;", paragraph.attributes["data-escaped"])
            assertEquals(expected, paragraph.children.filterIsInstance<EpubText>().joinToString("") { it.text })
            assertEquals(expected, ChapterTextCoordinates(chapter, styleChapter(chapter)).text)
        }
    }

    @Test
    fun keepsUtf16OffsetsAndNodePathsAfterNormalizedNewlinesAndEntityFallback() {
        val markup = "<html>\r\n<body><p id='p'>前😀&fooBar;&#x1F600;&nbsp;后<span>锚</span>尾&bar2;文</p></body></html>"
        withEpubBook(unknownEntityEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val paragraph = chapter.root.paragraph()
            assertEquals(listOf(EpubText("前😀 😀\u00a0后"), EpubElement("span", emptyMap(), listOf(EpubText("锚"))), EpubText("尾 文")), paragraph.children)
            val firstTextPath = chapter.resolveFragment("p") + 0
            val index = ChapterCfiIndex(chapter)
            val atEmojiEnd = assertNotNull(index.pointAt(firstTextPath, 3))
            assertEquals(DocumentPoint(firstTextPath, 3), index.resolve(atEmojiEnd))
            val afterEntity = assertNotNull(index.pointAt(firstTextPath, 4))
            assertEquals(DocumentPoint(firstTextPath, 4), index.resolve(afterEntity))
            assertNotNull(index.pointAt(firstTextPath, 8))
            assertNull(index.pointAt(firstTextPath, 9))
            assertEquals("前😀 😀\u00a0后锚尾 文", ChapterTextCoordinates(chapter, styleChapter(chapter)).text)
        }
    }
}

private fun unknownEntityEntries(chapter: String): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip".encodeToByteArray(),
    "META-INF/container.xml" to """<container><rootfiles><rootfile full-path="OPS/book.opf"/></rootfiles></container>""".encodeToByteArray(),
    "OPS/book.opf" to """<package version="3.0"><manifest><item id="chapter" href="ch.xhtml" media-type="application/xhtml+xml"/></manifest><spine><itemref idref="chapter"/></spine></package>""".encodeToByteArray(),
    "OPS/ch.xhtml" to chapter.encodeToByteArray(),
)

private fun EpubElement.paragraph(): EpubElement = children.filterIsInstance<EpubElement>()
    .single { it.tag == "body" }.children.filterIsInstance<EpubElement>().single { it.tag == "p" }
