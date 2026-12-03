package dev.composeepub.demo.navigation

import dev.composeepub.demo.epub.EpubTocEntry
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ChapterTocIndexTest {
    @Test
    fun `同章目录按真实 DOM 数值顺序定位且同点优先深层项`() = withEpubBook(progressBookEntries(listOf(
        (0..11).joinToString("") { "<p id=\"s$it\">第${it}节</p>" }, "<p id=\"s0\">另一章</p>",
    ))) { book ->
        val chapter = book.loadChapter(0)
        val cfi = ChapterCfiIndex(chapter)
        fun entry(id: Int, children: List<EpubTocEntry> = emptyList()) = EpubTocEntry("第${id}节",
            assertNotNull(book.resolveDocumentTarget(chapter.path, "#s$id")), children)
        val toc = listOf(EpubTocEntry("卷", null, listOf(entry(0), entry(4, listOf(entry(4), entry(10))), entry(11))),
            EpubTocEntry("他章", assertNotNull(book.resolveDocumentTarget(chapter.path, "chapter1.xhtml#s0"))))
        val index = ChapterTocIndex(chapter, toc, 0)
        fun point(id: Int) = DocumentPoint(chapter.resolveFragment("s$id") + 0, 1)
        assertEquals(listOf(0, 0), index.activePath(cfi.pointAt(point(0).sourcePath, 1)))
        // /10 位于 /2 之后；不能按 CFI 字符串的字典序找当前项。
        assertEquals(listOf(0, 1, 0), index.activePath(cfi.pointAt(point(5).sourcePath, 1)))
        assertEquals(listOf(0, 1, 1), index.activePath(cfi.rangeAt(point(10), point(11))))
        assertEquals(listOf(0, 2), index.activePath(cfi.pointAt(point(11).sourcePath, 1)))
        assertEquals(listOf(0, 0), index.activePath(null))
        assertEquals(listOf(0, 0), index.activePath("坏 CFI"))
        assertNull(ChapterTocIndex(chapter, toc.drop(1), 0).activePath(cfi.pointAt(point(5).sourcePath, 1)))
    }

    @Test
    fun `纯图叶与 CFI 片段使用同一真实目录坐标且包下标不是原 spine 序号猜测`() = withEpubBook(progressBookEntries(listOf(
        "<img id=\"first\" src=\"a.png\"/><svg><image id=\"second\" href=\"b.png\"/></svg>",
    ))) { book ->
        val chapter = book.loadChapter(0)
        val cfi = ChapterCfiIndex(chapter)
        val first = assertNotNull(book.resolveDocumentTarget(chapter.path, "#first"))
        val secondCfi = assertNotNull(cfi.pointAt(chapter.resolveFragment("second")))
        val toc = listOf(EpubTocEntry("第一图", first), EpubTocEntry("第二图", first.copy(fragment = secondCfi)))
        assertEquals(listOf(1), ChapterTocIndex(chapter, toc, 0).activePath(secondCfi))
        assertNull(ChapterTocIndex(chapter, toc, 1).activePath(secondCfi))
    }
}
