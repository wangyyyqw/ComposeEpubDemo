package dev.composeepub.demo.epub

import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EpubAttributeEntityFallbackTest {
    @Test
    fun `空单项属性和子节点加载保持内容顺序`() {
        val markup = """<html><body><section><empty/><aside><!--ignored--></aside>
            <p title="A&amp;fooBar;B">single text</p>
            <span data-first="1" title="two" data-last="3">left<em id="inner">inside</em>right<!--skip--></span>
        </section></body></html>"""
        withEpubBook(documentEntries(markup)) { book ->
            val section = book.loadChapter(0).root.children.filterIsInstance<EpubElement>()
                .single { it.tag == "body" }.children.filterIsInstance<EpubElement>().single { it.tag == "section" }
            val elements = section.children.filterIsInstance<EpubElement>()
            assertEquals(EpubElement("empty", emptyMap(), emptyList()), elements[0])
            assertEquals(EpubElement("aside", emptyMap(), emptyList()), elements[1])
            assertEquals(EpubElement("p", mapOf("title" to "A&fooBar;B"), listOf(EpubText("single text"))), elements[2])
            val span = elements[3]
            assertEquals(listOf("data-first", "title", "data-last"), span.attributes.keys.toList())
            assertEquals(listOf(EpubText("left"), EpubElement("em", mapOf("id" to "inner"), listOf(EpubText("inside"))),
                EpubText("right")), span.children)
        }
    }

    @Test
    fun `带引号title与style及id中的未知命名实体回退为空格`() {
        val unknown = "A&foo" + "Bar;B"
        val markup = """<html><body><p id="p&fooBar;" title="$unknown" style='color:&fooBar;;'>ATTR_BODY</p></body></html>"""
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val paragraph = chapter.attributeParagraph()
            assertEquals(mapOf("id" to "p ", "title" to "A B", "style" to "color: ;"), paragraph.attributes)
            assertEquals(listOf(1, 0), chapter.resolveFragment("p "))
            assertEquals(emptyList(), chapter.resolveFragment("p&fooBar;"))
            assertEquals("ATTR_BODY", ChapterTextCoordinates(chapter, styleChapter(chapter)).text)
        }
    }

    @Test
    fun `属性已知实体及不合法名称与转义字面保留既有解码`() {
        val markup = """<html><body><p id="p" title="A&foo-bar;B|C&copy;D|E&nbsp;F|G&amp;fooBar;H|I&a;J|K&fooBar;L" data-numeric="&#0;|&#x80;|&#x110000;|&fooBar;" data-legacy="&copy B|&nbsp B|&ampfooBar;|&fooBar;">BODY</p></body></html>"""
        withEpubBook(documentEntries(markup)) { book ->
            val attributes = book.loadChapter(0).attributeParagraph().attributes
            assertEquals("A&foo-bar;B|C©D|E\u00a0F|G&fooBar;H|I&a;J|K L", attributes["title"])
            assertEquals("\u0000|€|\ufffd| ", attributes["data-numeric"])
            assertEquals("© B|\u00a0 B| | ", attributes["data-legacy"])
        }
    }

    @Test
    fun `未引号属性及命名空间和空值保持原有结构`() {
        val unquotedUnknown = "A&foo" + "Bar;B"
        val markup = """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="zh-CN"><body><p id=raw&fooBar; title=$unquotedUnknown style=color:&fooBar;; data-empty="" data-bare xml:id='anchor&fooBar;' epub:type="noteref">BODY</p></body></html>"""
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(mapOf("xmlns" to "http://www.w3.org/1999/xhtml", "xmlns:epub" to "http://www.idpf.org/2007/ops",
                "xml:lang" to "zh-CN"), chapter.root.attributes)
            assertEquals(mapOf("id" to "raw&fooBar;", "title" to unquotedUnknown, "style" to "color:&fooBar;;",
                "data-empty" to "", "data-bare" to "", "xml:id" to "anchor ", "epub:type" to "noteref"),
                chapter.attributeParagraph().attributes)
            assertEquals(listOf(1, 0), chapter.resolveFragment("raw&fooBar;"))
            assertEquals(listOf(1, 0), chapter.resolveFragment("anchor "))
        }
    }

    @Test
    fun `属性长度回退不影响文本CDATA注释及相邻节点的UTF16定位`() {
        val markup = "<html>\r\n<body><p id='p' title='before&fooBar;after'>前😀&fooBar;&#x1F600;&nbsp;后<![CDATA[|CDATA&fooBar;]]><!--&fooBar;--><span id='tail' title='&amp;fooBar;'>尾&fooBar;文</span>|尾</p></body></html>"
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val paragraph = chapter.attributeParagraph()
            val firstText = "前😀 😀\u00a0后"
            assertEquals("before after", paragraph.attributes["title"])
            assertEquals(listOf(EpubText(firstText), EpubText("|CDATA&fooBar;"),
                EpubElement("span", mapOf("id" to "tail", "title" to "&fooBar;"), listOf(EpubText("尾 文"))), EpubText("|尾")),
                paragraph.children)
            val paragraphPath = chapter.resolveFragment("p")
            val firstPath = paragraphPath + 0
            val cfi = ChapterCfiIndex(chapter)
            for (offset in listOf(3, 4)) {
                assertEquals(DocumentPoint(firstPath, offset), cfi.resolve(assertNotNull(cfi.pointAt(firstPath, offset))))
            }
            val boundary = assertNotNull(cfi.pointAt(firstPath, firstText.length))
            assertEquals(boundary, cfi.pointAt(paragraphPath + 1, 0))
            assertEquals(DocumentPoint(paragraphPath + 1, 0), cfi.resolve(boundary))
            assertEquals(DocumentPoint(firstPath, firstText.length), cfi.resolve(boundary, preferPrevious = true))
            assertNull(cfi.pointAt(firstPath, firstText.length + 1))
            val tailPath = chapter.resolveFragment("tail") + 0
            assertEquals(DocumentPoint(tailPath, 3), cfi.resolve(assertNotNull(cfi.pointAt(tailPath, 3))))
            assertEquals("${firstText}|CDATA&fooBar;尾 文|尾", ChapterTextCoordinates(chapter, styleChapter(chapter)).text)
        }
    }
}

private fun EpubChapter.attributeParagraph(): EpubElement = root.children.filterIsInstance<EpubElement>()
    .single { it.tag == "body" }.children.filterIsInstance<EpubElement>().single { it.tag == "p" }
