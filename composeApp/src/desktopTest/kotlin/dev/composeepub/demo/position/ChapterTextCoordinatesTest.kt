package dev.composeepub.demo.position

import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ChapterTextCoordinatesTest {
    @Test
    fun `五百段连续正文的起止比例及段内CFI不受批量记录影响`() {
        val paragraphs = List(500) { "清晨的江水穿过城北的石桥😀第${it + 1}段" }
        val html = paragraphs.mapIndexed { index, text -> "<p id='part$index'>$text</p>" }.joinToString("")
        withEpubBook(progressBookEntries(listOf(html))) { book ->
            val chapter = book.loadChapter(0)
            val cfi = ChapterCfiIndex(chapter)
            val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
            assertEquals(paragraphs.joinToString(""), coordinates.text)
            var start = 0
            for ((index, value) in paragraphs.withIndex()) {
                val path = chapter.resolveFragment("part$index") + 0
                val contentOffset = value.indexOf('第')
                val anchor = assertNotNull(cfi.pointAt(path, contentOffset))
                val ratio = (start + contentOffset).toDouble() / coordinates.text.length
                assertEquals(ratio, coordinates.ratioForCfi(anchor), "第${index + 1}段段内比例")
                assertEquals(anchor, coordinates.cfiForRatio(ratio), "第${index + 1}段段内 CFI")
                start += value.length
                val end = assertNotNull(cfi.pointAt(path, value.length))
                assertEquals(start.toDouble() / coordinates.text.length, coordinates.ratioForCfi(end))
            }
        }
    }

    @Test
    fun `作者可见原文保留折叠空白多来源并排除生成隐藏与注释定义`() = withEpubBook(progressBookEntries(listOf(
        """<p id="p">A<span id="space"> &#9; </span> <em id="last">  B</em><b style="display:none">DROP</b><i id="hidden" style="visibility:hidden">H<b style="visibility:visible">C</b></i><a epub:type="noteref" href="#n1">1</a></p><div><span id="n1">注释</span><a epub:type="backlink" href="#p">返回</a></div><aside epub:type="footnote">定义</aside><p style="white-space:pre-wrap"> D&#10;&#10;😀E </p>""",
    ), "p::before { content: '生成'; }")) { book ->
        val chapter = book.loadChapter(0)
        val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
        val cfi = ChapterCfiIndex(chapter)
        assertEquals("A BC1 D\n\n😀E ", coordinates.text)
        for ((id, end) in listOf("space" to 3, "last" to 2)) {
            val path = chapter.resolveFragment(id) + 0
            for (offset in 0..end) {
                val point = assertNotNull(cfi.pointAt(path, offset))
                val textOffset = if (offset == end) 2 else 1
                assertEquals(textOffset.toDouble() / coordinates.text.length, coordinates.ratioForCfi(point))
            }
        }
        assertNull(coordinates.ratioForCfi(assertNotNull(cfi.pointAt(chapter.resolveFragment("hidden") + 0, 0))))
        assertNull(coordinates.ratioForCfi(assertNotNull(cfi.pointAt(chapter.resolveFragment("n1") + 0, 0))))
        assertEquals(0.0, coordinates.ratioForCfi(assertNotNull(coordinates.cfiForRatio(0.0))))
        assertEquals(1.0, coordinates.ratioForCfi(assertNotNull(coordinates.cfiForRatio(1.0))))
        assertTrue(coordinates.estimatedBytes > coordinates.text.length * 2L)
    }

    @Test
    fun `样式树逆序时原文CFI仍定位到实际显示顺序`() = withEpubBook(progressBookEntries(listOf(
        "<p id='first'>甲丙</p><p id='second'>乙丁戊</p>",
    ))) { book ->
        val chapter = book.loadChapter(0)
        val body = styleChapter(chapter).children.filterIsInstance<StyledElement>().first { it.tag == "body" }
        val coordinates = ChapterTextCoordinates(chapter, body.copy(children = body.children.reversed()))
        val cfi = ChapterCfiIndex(chapter)
        assertEquals("乙丁戊甲丙", coordinates.text)
        for ((id, start) in listOf("first" to 3, "second" to 0)) {
            val path = chapter.resolveFragment(id) + 0
            assertEquals(start / 5.0, coordinates.ratioForCfi(assertNotNull(cfi.pointAt(path, 0))))
            assertEquals((start + 1) / 5.0, coordinates.ratioForCfi(assertNotNull(cfi.pointAt(path, 1))))
        }
    }

    @Test
    fun `原文块直接拼接表格单元格内段落 trim 并以硬换行连接`() = withEpubBook(progressBookEntries(listOf(
        "<p>前</p><table><tr><td><p> A </p><p style=\"white-space:pre\"> B &#10;C </p></td><td>D</td></tr></table><p>后</p>",
    ))) { book ->
        val chapter = book.loadChapter(0)
        val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
        assertEquals("前A\nB \nCD后", coordinates.text)
        assertEquals(1.0, coordinates.ratioForCfi(assertNotNull(coordinates.cfiForRatio(1.0))))
    }

    @Test
    fun `UTF16 比例不会生成代理对内部端点且范围不充当稳定点`() = withEpubBook(progressBookEntries(listOf("<p>A😀B</p>"))) { book ->
        val chapter = book.loadChapter(0)
        val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
        val cfi = ChapterCfiIndex(chapter)
        val middle = assertNotNull(cfi.resolve(assertNotNull(coordinates.cfiForRatio(0.5))))
        assertEquals(1, middle.offset)
        assertEquals(0.25, coordinates.ratioForCfi(assertNotNull(cfi.pointAt(middle.sourcePath, middle.offset))))
        assertEquals(0.5, coordinates.ratioForCfi(assertNotNull(cfi.pointAt(middle.sourcePath, 2))))
        assertEquals(0.75, coordinates.ratioForCfi(assertNotNull(cfi.pointAt(middle.sourcePath, 3))))
        assertNull(coordinates.ratioForCfi(assertNotNull(cfi.rangeAt(middle, middle.copy(offset = 4)))))
        assertEquals(coordinates.cfiForRatio(0.0), coordinates.cfiForRatio(Double.NaN))
    }

    @Test
    fun `纯图章用可见真实叶顺序而非 SVG 外框或零长度整数页号`() = withEpubBook(progressBookEntries(listOf(
        "<img id=\"a\" src=\"a.png\"/><svg><image id=\"b\" href=\"b.png\"/></svg><img style=\"display:none\" src=\"hide.png\"/><object id=\"c\" data=\"c.svg\"/>",
    ))) { book ->
        val chapter = book.loadChapter(0)
        val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
        val cfi = ChapterCfiIndex(chapter)
        assertEquals("", coordinates.text)
        for ((index, id) in listOf("a", "b", "c").withIndex()) {
            val point = assertNotNull(cfi.pointAt(chapter.resolveFragment(id)))
            assertEquals(index / 2.0, coordinates.ratioForCfi(point))
            assertEquals(point, coordinates.cfiForRatio(index / 2.0))
            assertEquals(index / 2.0, coordinates.ratioForCfi(point.dropLast(1) + ":0)"))
            assertNull(coordinates.ratioForCfi(point.dropLast(1) + ":1)"))
        }
    }
}
