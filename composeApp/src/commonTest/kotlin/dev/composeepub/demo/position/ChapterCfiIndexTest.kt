package dev.composeepub.demo.position

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ChapterCfiIndexTest {
    private val index = ChapterCfiIndex(
        EpubChapter(
            spineIndex = 1,
            path = "chapter.xhtml",
            root = EpubElement("html", emptyMap(), listOf(
                EpubText("\n"),
                EpubElement("head", emptyMap(), emptyList()),
                EpubElement("body", emptyMap(), listOf(
                    EpubElement("p", mapOf("id" to "a]b!/1"), listOf(
                        EpubText("A😀"),
                        EpubText("中"),
                        EpubElement("img", mapOf("id" to "pic"), emptyList()),
                        EpubText("后"),
                    )),
                )),
            )),
            styleSheets = emptyList(),
            packageCfiPath = "/6/4[ch2]",
        ),
    )

    @Test
    fun `相邻文本共用字符槽并按 UTF-16 往返`() {
        val cfi = "epubcfi(/6/4!/4/2[a^]b!/1]/1:3)"
        assertEquals(cfi, index.pointAt(listOf(2, 0, 0), 3))
        assertEquals(cfi, index.pointAt(listOf(2, 0, 1), 0))
        assertEquals(DocumentPoint(listOf(2, 0, 1), 0), index.resolve(cfi))
        assertEquals(DocumentPoint(listOf(2, 0, 0), 3), index.resolve(cfi, preferPrevious = true))
        assertEquals(DocumentPoint(listOf(2, 0, 3), 1), index.resolve("epubcfi(/6/4!/4/2/3:1)"))
    }

    @Test
    fun `排版行端点复用与逐点编码一致`() {
        val cursor = index.TextCursor()
        val path = mutableListOf(2, 0, 0)
        // 使用同一可变列表切换相邻文本、替代来源和元素，检查前缀快照及 UTF-16 偏移。
        for (leaf in listOf(0, 1, 3, 1, 2, 9, 0)) {
            path[2] = leaf
            for (offset in listOf(0, 1, -1, 3, null, 4, 0)) {
                assertEquals(index.pointAt(path, offset), cursor.pointAt(path, offset), "$path@$offset")
            }
        }
    }

    @Test
    fun `图片位置使用元素步并校验章节与元素断言`() {
        val cfi = "epubcfi(/6/4!/4/2[a^]b!/1]/2[pic])"
        assertEquals(cfi, index.pointAt(listOf(2, 0, 2)))
        assertEquals(DocumentPoint(listOf(2, 0, 2), null), index.resolve(cfi))
        assertEquals(DocumentPoint(listOf(2, 0, 2), null), index.resolve("epubcfi(/6/4[ch2]!/4/2/2[pic])"))
        assertNull(index.resolve("epubcfi(/6/4[other]!/4/2/2[pic])"))
        assertNull(index.resolve("epubcfi(/6/2!/4/2/2[pic])"))
        assertNull(index.resolve("epubcfi(/6/4!/4/2/2[other])"))
        assertNull(index.resolve("epubcfi(/6/4!/4/2/1:5)"))
        assertNull(index.resolve("epubcfi(/6/4!/4/2/2:1)"))
        assertNull(index.pointAt(listOf(2, 0, 2), 0))
    }

    @Test
    fun `正式章节点及范围端点只接受非空ASCII数字偏移`() = withEpubBook(
        packageEntries(includeSpine = true),
    ) { book ->
        val chapter = book.loadChapter(0)
        val local = ChapterCfiIndex(chapter)
        val body = chapter.root.children.indexOfFirst { it is EpubElement && it.tag == "body" }
        val path = listOf(body, 0, 0)
        val parent = assertNotNull(local.pointAt(path.dropLast(1))).dropLast(1)
        val start = DocumentPoint(path, 0)
        val end = DocumentPoint(path, 1)

        assertEquals(start, local.resolve("$parent/1:0)"))
        assertEquals(end, local.resolve("$parent/1:1)"))
        assertEquals(DocumentRange(start, end), local.resolveRange("$parent,/1:0,/1:1)"))
        for (offset in listOf("+1", "-0", "", "2147483648", "１", "١")) {
            val point = "$parent/1:$offset)"
            assertEquals(0, book.chapterIndexForCfi(point), point)
            assertNull(local.resolve(point), point)
            assertNull(local.resolveRange("$parent,/1:$offset,/1:1)"), offset)
            assertNull(local.resolveRange("$parent,/1:0,/1:$offset)"), offset)
        }
    }

    @Test
    fun `由清单回退建立的章节仍可定位`() {
        val chapter = EpubChapter(2, "chapter.xhtml", EpubElement(
            "html", emptyMap(), listOf(
                EpubElement("head", emptyMap(), emptyList()),
                EpubElement("body", emptyMap(), listOf(EpubText("正文"))),
            ),
        ), emptyList())
        val fallback = ChapterCfiIndex(chapter)
        val cfi = "epubcfi(/6/6!/4/1:1)"
        assertEquals(cfi, fallback.pointAt(listOf(1, 0), 1))
        assertEquals(DocumentPoint(listOf(1, 0), 1), fallback.resolve(cfi))
    }

    @Test
    fun `文本与图片范围往返且保留转义断言`() {
        val start = DocumentPoint(listOf(2, 0, 0), 1)
        val end = DocumentPoint(listOf(2, 0, 3), 1)
        val range = "epubcfi(/6/4!/4/2[a^]b!/1],/1:1,/3:1)"
        assertEquals(range, index.rangeAt(start, end))
        assertEquals(DocumentRange(start, end), index.resolveRange(range))
        assertEquals(index.pointAt(start.sourcePath, start.offset), index.cfiForFragment(range))

        val image = DocumentPoint(listOf(2, 0, 2), null)
        val imageRange = index.rangeAt(image, end)
        assertEquals(DocumentRange(image, end), index.resolveRange(imageRange!!))
        assertNull(index.rangeAt(end, start))
        assertNull(index.resolveRange("epubcfi(/6/4!/4/2,/3:1,/1:1)"))
        assertNull(index.resolveRange("epubcfi(/6/2!/4/2,/1:1,/3:1)"))
        assertNull(index.resolveRange("epubcfi(/6/4!/4/2,/1:1,/3:99)"))
    }

    @Test
    fun `范围忽略断言内的逗号且文本槽边界方向正确`() {
        val root = EpubElement("html", emptyMap(), listOf(
            EpubElement("body", emptyMap(), listOf(
                EpubElement("p", mapOf("id" to "a,b^c"), listOf(EpubText("甲"), EpubText("乙"))),
                EpubElement("p", emptyMap(), listOf(EpubText("丙"))),
            )),
        ))
        val local = ChapterCfiIndex(EpubChapter(0, "chapter.xhtml", root, emptyList()))
        val range = "epubcfi(/6/2!/2/2[a^,b^^c],/1:0,/1:1)"
        assertEquals(DocumentRange(DocumentPoint(listOf(0, 0, 0), 0), DocumentPoint(listOf(0, 0, 0), 1)),
            local.resolveRange(range))
        val start = DocumentPoint(listOf(0, 0, 1), 0)
        val end = DocumentPoint(listOf(0, 1, 0), 1)
        assertEquals(DocumentRange(start, end), local.resolveRange(local.rangeAt(start, end)!!))
        assertNull(local.resolveRange("epubcfi(/6/2!/2,/2/1:0)"))
        assertNull(local.resolveRange("epubcfi(/6/2!/2,/2/1:0,/4/1:1,extra)"))
    }

    @Test
    fun `正式 EPUB 包路径保留 spine 实际步骤和断言且不读取章节`() = withEpubBook(
        packageEntries(includeSpine = true), corruptDeflate = "OPS/second.xhtml",
    ) { book ->
        assertEquals(listOf("OPS/second.xhtml", "OPS/first.xhtml"), book.chapters.map { it.path })
        val chapter = "/8/6[second^]^,^^]"
        assertEquals(0, book.chapterIndexForCfi("epubcfi($chapter!/4/2/1:1)"))
        assertEquals(0, book.chapterIndexForCfi("epubcfi(/8/6!/4/2/1:1)"))
        assertEquals(0, book.chapterIndexForCfi("epubcfi($chapter!/4/2,/1:0,/1:1)"))
        assertEquals(0, book.chapterIndexForCfi("epubcfi($chapter,!/4/2/1:0,!/4/2/1:1)"))
        assertEquals(0, book.chapterIndexForCfi("epubcfi(/8,/6!/4/2/1:0,/6!/4/2/1:1)"))
        // 正文语法和 DOM 有效性留待目标章验证，不能因此回退到另一个章节。
        assertEquals(0, book.chapterIndexForCfi("epubcfi($chapter!bad-endpoint)"))
        assertEquals(1, book.chapterIndexForCfi("epubcfi(/8/8[first]!/4/2/1:0)"))
        for (cfi in listOf(
            "epubcfi(/6/6!/4/2/1:0)",
            "epubcfi(/8/60!/4/2/1:0)",
            "epubcfi(/8/6[other]!/4/2/1:0)",
            "epubcfi(/8,/6!/4/2/1:0,/8!/4/2/1:1)",
            "epubcfi(/8/6)",
            "epubcfi(/8/-6!/4/2/1:0)",
            "不是 CFI",
        )) assertNull(book.chapterIndexForCfi(cfi), cfi)
    }

    @Test
    fun `正式 EPUB 清单回退章节使用与原文索引一致的合成包路径`() = withEpubBook(
        packageEntries(includeSpine = false),
    ) { book ->
        for (chapterIndex in book.chapters.indices) {
            val chapter = book.loadChapter(chapterIndex)
            val cfi = ChapterCfiIndex(chapter).cfiForFragment(null)!!
            assertEquals(chapterIndex, book.chapterIndexForCfi(cfi))
        }
        assertNull(book.chapterIndexForCfi("epubcfi(/6/4[not-declared]!/2)"))
    }

    private fun packageEntries(includeSpine: Boolean): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to """
            <container><rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>
        """.trimIndent(),
        "OPS/book.opf" to """
            <package version="3.0"><metadata/><extension/>
                <manifest>
                    <item id="first" href="first.xhtml" media-type="application/xhtml+xml"/>
                    <item id="second],^" href="second.xhtml" media-type="application/xhtml+xml"/>
                </manifest>
                ${if (includeSpine) "<spine><itemref idref=\"missing\"/><extension/><itemref idref=\"second],^\"/><itemref idref=\"first\"/></spine>" else ""}
            </package>
        """.trimIndent(),
        "OPS/first.xhtml" to "<html><body><p>第一章</p></body></html>",
        "OPS/second.xhtml" to "<html><body><p>第二章</p></body></html>",
    ).mapValues { (_, text) -> text.encodeToByteArray() }
}
