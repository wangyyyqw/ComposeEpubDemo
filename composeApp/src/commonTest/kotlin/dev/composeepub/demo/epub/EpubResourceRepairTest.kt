package dev.composeepub.demo.epub

import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EpubResourceRepairTest {
    @Test
    fun `反斜杠引用按包内分隔符处理且仍拒绝外链越界和编码分隔符`() {
        val base = "OPS/text/chapter.xhtml"
        assertEquals("OPS/images/封面+1.png", resolveEpubPath(base, "..\\images\\封面+1.png?size=1#crop"))
        assertEquals("OPS/text/second.xhtml", resolveEpubPath(base, ".\\second.xhtml"))
        assertEquals("images/paper.png", resolveEpubPath(base, "\\images\\paper.png"))
        for (href in listOf("\\\\example.org\\remote.png", "..\\..\\..\\outside", "..%5csecret", "..%2fsecret")) {
            assertNull(resolveEpubPath(base, href), href)
        }
    }

    @Test
    fun `错误目录的唯一文件名修复贯通章节样式导入资源与文档链接`() {
        withEpubBook(entries()) { book ->
            assertEquals(listOf("OPS/text/chapter.xhtml", "OPS/text/second.xhtml"), book.chapters.map { it.path })
            val chapter = book.loadChapter(0)
            assertEquals("OPS/text/chapter.xhtml", chapter.path)
            assertEquals(listOf("OPS/css/author.css"), chapter.styleSheets.map { it.path })
            assertEquals("p", chapter.root.children.filterIsInstance<EpubElement>().last().children.filterIsInstance<EpubElement>().first().tag)
            val prepared = prepareChapterStyles(chapter, loadResource = book::readResource)
            val body = prepared.root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            val paragraph = body.children.filterIsInstance<StyledElement>().first()
            assertEquals(0xFF123456u, paragraph.style.color)
            assertEquals(700, paragraph.style.fontWeight)
            assertContentEquals(byteArrayOf(1, 2, 3), book.readResource("OPS/wrong/picture.png"))
            assertEquals(EpubDocumentTarget(1, "OPS/text/second.xhtml", "end"), book.resolveDocumentTarget(chapter.path, "..\\wrong\\second.xhtml#end"))
            assertEquals(EpubDocumentTarget(0, chapter.path), book.resolveDocumentTarget("OPS/book.opf", "missing/chapter.xhtml"))
        }
    }

    @Test
    fun `文件名恢复不猜测多个候选且精确路径始终优先`() {
        val imageA = "OPS/images/picture.png"
        val imageB = "OPS/other/picture.png"
        withEpubBook(entries() + (imageB to byteArrayOf(4, 5))) { book ->
            assertNull(book.readResource("OPS/wrong/picture.png"))
            assertContentEquals(byteArrayOf(1, 2, 3), book.readResource(imageA))
            assertContentEquals(byteArrayOf(4, 5), book.readResource(imageB))
            assertNull(book.readResource("OPS/wrong/Picture.png"))
            assertNull(book.readResource("../../../picture.png"))
        }
    }

    @Test
    fun `文件名恢复遵守调用方大小限额且缺失目录不冒充文件`() {
        withEpubBook(entries() + ("OPS/nested/not-file.png/readme.txt" to byteArrayOf(1))) { book ->
            assertNull(book.readResource("OPS/wrong/picture.png", 2))
            assertContentEquals(byteArrayOf(1, 2, 3), book.readResource("OPS/wrong/picture.png", 3))
            assertNull(book.readResource("OPS/wrong/not-file.png"))
            assertNull(book.readResource("OPS/wrong/missing.png"))
        }
    }

    private fun entries(): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
        "OPS/book.opf" to """
            <package version="3.0"><manifest>
              <item id="chapter" href="missing/chapter.xhtml" media-type="application/xhtml+xml"/>
              <item id="second" href="text\second.xhtml" media-type="application/xhtml+xml"/>
            </manifest><spine><itemref idref="chapter"/><itemref idref="second"/></spine></package>
        """.trimIndent(),
        "OPS/text/chapter.xhtml" to """
            <html xmlns="http://www.w3.org/1999/xhtml"><head><link rel="stylesheet" href="..\wrong\author.css"/></head>
              <body><p>正文</p><a href="..\wrong\second.xhtml#end">下一章</a></body>
            </html>
        """.trimIndent(),
        "OPS/text/second.xhtml" to "<html><body><p id='end'>第二章</p></body></html>",
        "OPS/css/author.css" to "@import 'missing/imported.css'; p { color:#123456 }",
        "OPS/css/imported.css" to "p { font-weight:700 }",
    ).mapValues { (_, text) -> text.encodeToByteArray() } + ("OPS/images/picture.png" to byteArrayOf(1, 2, 3))
}
