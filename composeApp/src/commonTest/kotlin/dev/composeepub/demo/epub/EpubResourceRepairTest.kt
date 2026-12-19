package dev.composeepub.demo.epub

import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EpubResourceRepairTest {
    @Test
    fun `包内文件名含冒号时保留封面和原书顺序并解析目录图片及样式`() {
        val cover = byteArrayOf(1, 2, 3)
        val entries = mapOf(
            "OPS/book.opf" to """
                <package version="2.0"><metadata><meta name="cover" content="pic"/></metadata>
                <manifest><item id="pic" href="Images/_*::*.jpg" media-type="image/jpeg"/>
                <item id="body" href="Text/a:b.xhtml" media-type="application/xhtml+xml"/>
                <item id="front" href="Text/z:::*.xhtml" media-type="application/xhtml+xml"/>
                <item id="ncx" href="toc.ncx" media-type="application/x-dtbncx+xml"/></manifest>
                <spine toc="ncx"><itemref idref="front"/><itemref idref="body"/></spine></package>
            """.trimIndent().encodeToByteArray(),
            "OPS/toc.ncx" to """
                <ncx><navMap><navPoint><navLabel><text>封面</text></navLabel><content src="Text/z:::*.xhtml"/></navPoint>
                <navPoint><navLabel><text>第一章</text></navLabel><content src="Text/a%3Ab.xhtml"/></navPoint></navMap></ncx>
            """.trimIndent().encodeToByteArray(),
            "OPS/Text/z:::*.xhtml" to "<html><body><img src='../Images/_*::*.jpg'/></body></html>".encodeToByteArray(),
            "OPS/Text/a:b.xhtml" to "<html><head><link rel='stylesheet' href='../css/a:b.css'/></head><body>甲</body></html>".encodeToByteArray(),
            "OPS/css/a:b.css" to "body { color: red }".encodeToByteArray(),
            "OPS/Images/_*::*.jpg" to cover,
        )
        withEpubBook(entries) { book ->
            assertEquals(EpubTocSource.Ncx, book.tocSource)
            assertEquals(listOf("封面", "第一章"), book.chapters.map { it.title })
            assertEquals(listOf(0, 1), book.toc.map { it.target?.chapterIndex })
            val front = book.loadChapter(0)
            assertEquals("/6/2[front]", front.packageCfiPath)
            assertEquals("OPS/css/a:b.css", book.loadChapter(1).styleSheets.single().path)
            assertEquals("OPS/Images/_*::*.jpg", book.coverPath)
            assertContentEquals(cover, book.readResource(assertNotNull(book.coverPath)))
            assertEquals(EpubImageReference.Archive("OPS/Images/_*::*.jpg"),
                resolveEpubImageReference(front.path, "../Images/_*::*.jpg", front.resourcePaths))
        }
    }

    @Test
    fun `冒号路径仍拒绝真实协议盘符和越界引用`() {
        val base = "OPS/Text/_*::*.xhtml"
        for (href in listOf("file:/a", "file%3A/a", "https://host/x", "C:\\a", "custom+v2.1:abc", "../../../a:b")) {
            assertNull(resolveEpubPath(base, href), href)
        }
        assertEquals("OPS/Text/a:b", resolveEpubPath(base, "./a:b"))
        assertNull(resolveEpubImageReference(base, "ftp://host/a:b", EpubResourcePaths(listOf("a:b"))))
    }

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

    @Test
    fun `推断的TrueType媒体类型支持错误目录字体别名恢复`() {
        val font = byteArrayOf(0, 1, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
        val entries = mapOf(
            "mimetype" to "application/epub+zip".encodeToByteArray(),
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
            "OPS/book.opf" to """
                <package version="3.0"><manifest>
                  <item id="chapter" href="text/chapter.xhtml" media-type="application/xhtml+xml"/>
                  <item id="font" href="missing/reader.ttf"/>
                </manifest><spine><itemref idref="chapter"/></spine></package>
            """.trimIndent().encodeToByteArray(),
            "OPS/text/chapter.xhtml" to "<html><body><p>Body</p></body></html>".encodeToByteArray(),
            "OPS/fonts/reader.bin" to font,
        )

        withEpubBook(entries) { book ->
            assertEquals(1, book.resourceRepairCount)
            assertEquals(listOf("OPS/fonts/reader.bin"), book.fonts.map(EpubFontRef::path))
            assertContentEquals(font, book.readFont("OPS/fonts/reader.bin")?.bytes)
        }
    }

    @Test
    fun `章节相对与包根精确候选优先于大小写和同名恢复且保留CFI`() {
        val root = "Root/ch.xhtml"
        val relative = "OPS/Root/ch.xhtml"
        for ((chapters, expectedPath) in listOf(
            mapOf(root to "根候选正确正文", "Other/ch.xhtml" to "同名干扰") to root,
            mapOf(relative to "相对路径正确正文", root to "包根干扰") to relative,
            mapOf(root to "根精确候选正确正文", "OPS/Root/CH.xhtml" to "大小写干扰") to root,
        )) {
            withEpubBook(candidateEntries("Root/ch.xhtml", chapters)) { book ->
                assertEquals(expectedPath, book.chapters.single().path)
                val chapter = book.loadChapter(0)
                assertEquals(expectedPath, chapter.path)
                val source = chapters.getValue(expectedPath)
                assertEquals(source, ChapterTextCoordinates(chapter, prepareChapterStyles(chapter).root).text)
                val index = ChapterCfiIndex(chapter)
                for (offset in 0..source.length) {
                    assertEquals(DocumentPoint(listOf(1, 0, 0), offset),
                        index.resolve(assertNotNull(index.pointAt(listOf(1, 0, 0), offset))))
                }
                assertEquals(EpubDocumentTarget(0, expectedPath),
                    book.resolveDocumentTarget("OPS/book.opf", "Root/ch.xhtml"))
            }
        }
    }

    @Test
    fun `章节相对及包根均缺失时拒绝歧义文件名恢复`() {
        val chapters = mapOf("A/ch.xhtml" to "候选甲", "B/ch.xhtml" to "候选乙")
        withEpubBook(candidateEntries("Missing/ch.xhtml", chapters)) { book ->
            assertEquals(listOf("OPS/Missing/ch.xhtml"), book.chapters.map { it.path })
            assertFailsWith<IOException> { book.loadChapter(0) }
        }
    }

    private fun candidateEntries(href: String, chapters: Map<String, String>): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
        "OPS/book.opf" to "<package version='3.0'><manifest>" +
            "<item id='chapter' href='$href' media-type='application/xhtml+xml'/>" +
            "</manifest><spine><itemref idref='chapter'/></spine></package>",
    ).mapValues { it.value.encodeToByteArray() } + chapters.mapValues {
        "<html xmlns='http://www.w3.org/1999/xhtml'><head></head><body><p>${it.value}</p></body></html>".encodeToByteArray()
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
