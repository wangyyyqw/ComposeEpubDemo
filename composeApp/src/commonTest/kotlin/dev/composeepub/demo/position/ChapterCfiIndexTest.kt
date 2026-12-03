package dev.composeepub.demo.position

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
