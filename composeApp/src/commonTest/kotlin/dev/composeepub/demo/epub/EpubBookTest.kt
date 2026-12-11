package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.Buffer
import okio.IOException

class EpubBookTest {
    @Test
    fun opensEpub3InSpineOrderAndPreservesXhtml() = withEpubBook(epub3Entries()) { book ->
        assertEquals("资源示例", book.title)
        assertEquals(listOf("OPS/Text/次 章.xhtml", "OPS/Text/首章.xhtml"), book.chapters.map { it.path })
        assertEquals(listOf("次章目录", "首章目录"), book.chapters.map { it.title })
        val chapter = book.loadChapter(0)
        assertEquals(0, chapter.spineIndex)
        assertEquals("/8/6[second^]]", chapter.packageCfiPath)
        assertEquals("html", chapter.root.tag)
        assertEquals("zh", chapter.root.attributes["xml:lang"])
        val body = chapter.root.child("body")
        assertEquals("reading", body.attributes["class"])
        assertEquals(listOf("div", "p", "table", "img", "svg"), body.children.filterIsInstance<EpubElement>().map { it.tag })
        assertEquals("tr", body.child("table").children.filterIsInstance<EpubElement>().single().tag)
        assertEquals("gradient", body.child("svg").child("linearGradient").attributes["id"])
        val paragraph = body.child("p")
        assertEquals(
            listOf(EpubText("前 😀&"), EpubText("  <原>"), EpubText(" 尾\n \r")),
            paragraph.children.filterIsInstance<EpubText>(),
        )
        assertEquals("raw", paragraph.attributes["id"])
        assertEquals(listOf(EpubText(" 后 ")), paragraph.child("em").children)
        assertEquals(
            listOf("OPS/Styles/base.css", chapter.path, "OPS/Styles/overrides.css"),
            chapter.styleSheets.map { it.path },
        )
        assertEquals("@import 'nested.css';", chapter.styleSheets.first().text)
        assertEquals("p::before { content: '<'; }", chapter.styleSheets[1].text)
        val imported = resolveEpubPath(chapter.styleSheets.first().path, "nested.css")
        assertEquals("em { color: red; }", book.readResource(assertNotNull(imported))?.decodeToString())
        val image = resolveEpubPath(chapter.path, body.child("img").attributes.getValue("src"))
        assertEquals("OPS/Media/封面+1.svg", image)
        assertContentEquals(cover.encodeToByteArray(), book.readResource(assertNotNull(image)))
        assertNull(book.readResource("OPS/Media/missing.svg"))
    }

    @Test
    fun findsFallbackOpfAndReadsEpub2NcxAndLooseHtml() = withEpubBook(epub2Entries()) { book ->
        assertEquals("旧版目录", book.title)
        assertEquals(listOf(EpubChapterRef("OPS/Text/ch.html", "NCX 标题 😀")), book.chapters)
        val chapter = book.loadChapter(0)
        assertEquals("/6/2[primary]", chapter.packageCfiPath)
        val paragraphs = chapter.root.child("body").children.filterIsInstance<EpubElement>()
        assertEquals(listOf("p", "p"), paragraphs.map { it.tag })
        assertEquals(listOf(EpubText("一 & ")), paragraphs[0].children)
        assertEquals(listOf(EpubText("二")), paragraphs[1].children)
        assertTrue(chapter.styleSheets.isEmpty())
    }

    @Test
    fun repairsCaseAndResolvesLinksToTheChapterUsedForAnOpfFallback() {
        val entries = epub2Entries().toMutableMap()
        val actual = "OPS/text/CH.html"
        entries[actual] = entries.remove("OPS/Text/ch.html")!!
        entries["OPS/Text/missing.xhtml/readme.txt"] = "目录条目".encodeToByteArray()
        val image = "OPS/Images/Pic.png"
        entries[image] = byteArrayOf(1)
        withEpubBook(entries) { book ->
            assertEquals(actual, book.chapters.single().path)
            assertEquals(actual, book.loadChapter(0).path)
            val target = EpubDocumentTarget(0, actual, "p")
            assertEquals(target, book.toc.single().target)
            assertEquals(target, book.resolveDocumentTarget("OPS/book.opf", "Text/missing.xhtml#p"))
            assertContentEquals(byteArrayOf(1), book.readResource("OPS/IMAGES/PIC.PNG"))
            assertContentEquals(byteArrayOf(1), book.readResource("OPS/IMAGES/PIC.PNG", 1))
            assertNull(book.readResource("OPS/IMAGES/PIC.PNG", 0))
        }
        entries["OPS/Images/pic.png"] = byteArrayOf(2)
        withEpubBook(entries) { book ->
            assertContentEquals(byteArrayOf(1), book.readResource(image))
            assertNull(book.readResource("OPS/Images/PIC.PNG"))
            assertNull(book.readResource("OPS/Images/PIC.PNG", 1))
        }
    }

    @Test
    fun readsChapterBodiesOnDemandAndRejectsReadsAfterClose() {
        val tooLarge = ByteArray(MAX_EPUB_CHAPTER_BYTES.toInt() + 1) { 'a'.code.toByte() }
        val entries = epub3Entries() + ("OPS/Text/首章.xhtml" to tooLarge)
        withEpubBook(entries) { book ->
            assertEquals(2, book.chapters.size)
            assertEquals("OPS/Text/次 章.xhtml", book.loadChapter(0).path)
            val error = assertFailsWith<IOException> { book.loadChapter(1) }
            assertTrue(error.message.orEmpty().contains("超过"))
            book.close()
            book.close()
            assertFailsWith<IllegalStateException> { book.loadChapter(0) }
            assertFailsWith<IllegalStateException> { book.readResource("OPS/Styles/base.css") }
            assertFailsWith<IllegalStateException> { book.readResource("OPS/Styles/base.css", 16) }
        }
    }

    @Test
    fun isolatesCorruptAndOversizedResourcesAtReadTime() {
        val broken = "OPS/Media/broken.bin"
        val oversized = "OPS/Media/oversized.bin"
        val entries = epub3Entries() + mapOf(
            broken to byteArrayOf(1, 2, 3),
            oversized to ByteArray(MAX_EPUB_RESOURCE_BYTES.toInt() + 1),
        )
        withEpubBook(entries, corruptDeflate = broken) { book ->
            assertNull(book.readResource(broken))
            assertNull(book.readResource(oversized))
            assertNull(book.readResource(broken, MAX_EPUB_RESOURCE_BYTES))
            assertNull(book.readResource(oversized, Long.MAX_VALUE), "调用方不能放宽通用32MiB资源上限")
            assertContentEquals(cover.encodeToByteArray(), book.readResource("OPS/Media/封面+1.svg"))
            assertEquals("OPS/Text/首章.xhtml", book.loadChapter(1).path)
        }
    }

    @Test
    fun `调用方读限恰好可读且单参非图资源仍可超过图片默认限额`() {
        val path = "OPS/Media/large.bin"
        val bytes = ByteArray(20 * 1024 * 1024 + 1) { 7 }
        val entries = epub3Entries() + mapOf(path to bytes, "OPS/Media/empty.bin" to byteArrayOf())
        withEpubBook(entries) { book ->
            assertNull(book.readResource(path, bytes.size.toLong() - 1))
            assertContentEquals(bytes, book.readResource(path, bytes.size.toLong()))
            assertContentEquals(bytes, book.readResource(path), "单参通用读取不能降为图片20MiB限额")
            assertContentEquals(byteArrayOf(), book.readResource("OPS/Media/empty.bin", 0))
            assertNull(book.readResource("OPS/Media/missing.bin", bytes.size.toLong()))
            assertNull(book.readResource("../../outside.bin", bytes.size.toLong()))
            assertEquals("OPS/Text/首章.xhtml", book.loadChapter(1).path)
        }
    }

    @Test
    fun resolvesOnlyPathsInsideTheArchive() {
        val base = "OPS/Text/ch.xhtml"
        assertEquals(base, resolveEpubPath(base, "#heading"))
        assertEquals("OPS/Media/封面+1.svg", resolveEpubPath(base, "../Media/%E5%B0%81%E9%9D%A2+1.svg?format=svg#crop"))
        assertEquals("A/literal%.css", resolveEpubPath(base, "/A/literal%25.css"))
        for (reference in listOf("https://example.org/a", "//example.org/a", "data:,test", "%2e%2e/../../a", "..%2fsecret", "../%ff.css")) {
            assertNull(resolveEpubPath(base, reference), reference)
        }
    }
}

private fun EpubElement.child(tag: String): EpubElement = children.filterIsInstance<EpubElement>().first { it.tag == tag }

private fun epub3Entries(): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip",
    "META-INF/container.xml" to container("OPS/book.opf"),
    "OPS/book.opf" to """
        <package xmlns="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" version="3.0">
          <metadata><dc:title>资源示例</dc:title></metadata>
          <!-- 注释不占用 CFI 偶数序号。 -->
          <extension/>
          <manifest>
            <item id="first" href="Text/首章.xhtml" media-type="application/xhtml+xml"/>
            <item id="second]" href="Text/次%20章.xhtml" media-type="application/xhtml+xml"/>
            <item id="nav" href="Navigation/toc.xhtml" media-type="application/xhtml+xml" properties="nav"/>
          </manifest>
          <spine>
            <itemref idref="missing"/>
            <extension/>
            <itemref idref="second]"/>
            <itemref idref="first"/>
          </spine>
        </package>
    """.trimIndent(),
    "OPS/Navigation/toc.xhtml" to """
        <html xmlns:epub="http://www.idpf.org/2007/ops"><body>
          <nav epub:type="landmarks"><a href="../Text/首章.xhtml">地标</a></nav>
          <nav epub:type="toc"><ol>
            <li><a href="../Text/首章.xhtml#start">首章目录</a></li>
            <li><a href="../Text/次%20章.xhtml?from=toc#raw">次章目录</a></li>
          </ol></nav>
        </body></html>
    """.trimIndent(),
    "OPS/Text/首章.xhtml" to "<html><body><p id='start'>第一章</p></body></html>",
    "OPS/Text/次 章.xhtml" to secondChapter,
    "OPS/Styles/base.css" to "@import 'nested.css';",
    "OPS/Styles/nested.css" to "em { color: red; }",
    "OPS/Styles/overrides.css" to "p { color: blue; }",
    "OPS/Media/封面+1.svg" to cover,
).mapValues { (_, text) -> text.encodeToByteArray() }

private val secondChapter = """
    <?xml version="1.0" encoding="UTF-8"?>
    <html xmlns="http://www.w3.org/1999/xhtml" xml:lang="zh">
      <head>
        <link rel="stylesheet" href="../Styles/base.css?v=1"/>
        <style><![CDATA[p::before { content: '<'; }]]></style>
        <link rel="stylesheet" href="../Styles/missing.css"/>
        <link rel="stylesheet" href="../Styles/overrides.css"/>
      </head>
      <body class="reading">
        <div id="empty"/>
        <p id="raw">前 😀&amp;<!-- 省略 --><![CDATA[  <原>]]><em> 后 </em> 尾 </p>
        <table><tr><td>单元格</td></tr></table>
        <img src="../Media/%E5%B0%81%E9%9D%A2+1.svg?cache=1#view"/>
        <svg xmlns="http://www.w3.org/2000/svg"><linearGradient id="gradient"/></svg>
      </body>
    </html>
""".trimIndent().replace(" 尾 ", " 尾\r\n &#13;")

private val cover = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 8 8"><rect width="8" height="8"/></svg>"""

private fun epub2Entries(): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip",
    "META-INF/container.xml" to container("OPS/book.opf"),
    "OPS/book.opf" to """
        <opf:package xmlns:opf="http://www.idpf.org/2007/opf" xmlns:dc="http://purl.org/dc/elements/1.1/" version="2.0">
          <opf:metadata><dc:title>旧版目录</dc:title></opf:metadata>
          <opf:manifest>
            <opf:item id="primary" href="Text/missing.xhtml" media-type="application/xhtml+xml" fallback="html"/>
            <opf:item id="html" href="Text/ch.html" media-type="application/xhtml+xml"/>
            <opf:item id="ncx" href="Navigation/chapters.ncx" media-type="application/x-dtbncx+xml"/>
          </opf:manifest>
          <opf:spine toc="ncx"><opf:itemref idref="primary"/></opf:spine>
        </opf:package>
    """.trimIndent(),
    "OPS/Text/ch.html" to "<html><body><p>一 &amp; <p>二</body></html>",
).mapValues { (_, text) -> text.encodeToByteArray() } + ("OPS/Navigation/chapters.ncx" to """
    <?xml version="1.0" encoding="UTF-16"?>
    <n:ncx xmlns:n="http://www.daisy.org/z3986/2005/ncx/">
      <n:navMap><n:navPoint>
        <n:navLabel><n:text>NCX 标题 😀</n:text></n:navLabel>
        <n:content src="../Text/ch.html#p"/>
      </n:navPoint></n:navMap>
    </n:ncx>
""".trimIndent().utf16Le())

private fun String.utf16Le(): ByteArray {
    val bytes = Buffer().writeShortLe(0xfeff)
    for (codeUnit in this) bytes.writeShortLe(codeUnit.code)
    return bytes.readByteArray()
}

private fun container(path: String): String = """
    <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
      <rootfiles><rootfile full-path="$path" media-type="application/oebps-package+xml"/></rootfiles>
    </container>
""".trimIndent()
