package dev.composeepub.demo.position

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 从真实 EPUB 的正式分页字形核对原文桥，独立于水平 TLR 的字符框。 */
class VerticalPagePositionTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `两种列向的混合字向生成内容注音图片和硬换行保持原文命中`() {
        val body = "<p>先</p><p class='v'>甲12😀<span>34</span>AB乙<br/>末" +
            "<img src='missing.png' style='width:16px;height:12px'/>尾<ruby>山<rt>note</rt></ruby>" +
            "<span style='display:none'>藏</span></p><p>终</p>"
        for ((mode, expected) in listOf("vertical-rl" to CssWritingMode.VerticalRl, "vertical-lr" to CssWritingMode.VerticalLr)) {
            val css = "html,body,p { margin:0;padding:0 } p {font-size:18px;line-height:25px} " +
                ".v {writing-mode:$mode;text-combine-upright:digits} .v::before {content:'引'} rt {font-size:9px}"
            withEpubBook(progressBookEntries(listOf(body), css)) { book ->
                val chapter = book.loadChapter(0)
                val styled = styleChapter(chapter)
                val pages = paginateChapter(chapter, styled, 180, 160, measurer, trimTextEdges = false)
                val index = ChapterCfiIndex(chapter)
                assertEquals(ChapterTextCoordinates(chapter, styled).text, pages.joinToString("") { it.sourceText })
                assertEquals("先甲12😀34AB乙\n末\uFFFC尾山终", pages.joinToString("") { it.sourceText })
                val vertical = pages.flatMap { it.lines }.filter { it.writingMode == expected }
                assertTrue(vertical.isNotEmpty())
                assertTrue(vertical.flatMap { it.verticalGlyphs }.any { it.rotationDegrees == 90f })
                assertTrue(vertical.flatMap { it.verticalGlyphs }.any { it.layout.layoutInput.text.text == "12" })
                assertTrue(vertical.flatMap { it.verticalRubies }.isNotEmpty())
                for (page in pages) {
                    assertSourceHits(page, index)
                    for (line in page.lines.filter { it.writingMode == expected }) {
                        for (glyph in line.verticalGlyphs.filter { glyph ->
                            line.sourceRuns.none { it.layoutStart < glyph.layoutEnd && it.layoutEnd > glyph.layoutStart }
                        }) assertNull(page.hitTest(glyph.rect.center, index), "生成字形不得命中原文")
                    }
                    for (image in page.images) {
                        val hit = assertNotNull(page.hitTest(image.rect.center, index))
                        assertEquals(DocumentPoint(assertNotNull(image.domPath), null), hit.point)
                        assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
                    }
                }
            }
        }
    }

    @Test
    fun `合并四位数字的内部位置等分纵向advance且代理对共用完整cell`() {
        val css = "html,body,p {margin:0;padding:0} p {font-size:20px;line-height:28px;" +
            "writing-mode:vertical-rl;text-combine-upright:digits}"
        withEpubBook(progressBookEntries(listOf("<p>1234😀甲</p>"), css)) { book ->
            val chapter = book.loadChapter(0)
            val page = paginateChapter(chapter, styleChapter(chapter), 120, 200, measurer, trimTextEdges = false).single()
            val index = ChapterCfiIndex(chapter)
            val group = page.lines.flatMap { it.verticalGlyphs }.single { it.layout.layoutInput.text.text == "1234" }
            val cells = (0..3).map { page.boundsForRange(it, it + 1).single() }
            for ((offset, rect) in cells.withIndex()) {
                assertEquals(group.rect.left, rect.left)
                assertEquals(group.rect.right, rect.right)
                assertEquals(group.rect.top + group.rect.height * offset / 4, rect.top)
                assertEquals(group.rect.top + group.rect.height * (offset + 1) / 4, rect.bottom)
                assertEquals(offset, assertNotNull(page.hitTest(rect.center, index)).offset)
            }
            val emoji = page.boundsForRange(4, 6).single()
            assertEquals(listOf(emoji), page.boundsForRange(5, 6))
            assertEquals(4, assertNotNull(page.hitTest(emoji.center, index)).offset)
            assertSourceHits(page, index)
        }
    }

    @Test
    fun `跨节点折叠空白的别名范围复用同一竖排字形且换行无虚构框`() {
        val body = "<p>甲<span id='one'> </span><b id='two'> </b>乙<br/>丙</p>"
        val css = "html,body,p {margin:0;padding:0} p {font-size:20px;line-height:28px;writing-mode:vertical-lr}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 120, 180, measurer, trimTextEdges = false)
            assertEquals("甲 乙\n丙", pages.joinToString("") { it.sourceText })
            val page = pages.first { it.firstOffset <= 1 && it.endOffset > 1 }
            val cell = page.boundsForRange(1, 2)
            assertEquals(1, cell.size)
            for (id in listOf("one", "two")) {
                val path = chapter.resolveFragment(id) + 0
                assertEquals(cell, page.boundsForDocumentRange(DocumentRange(DocumentPoint(path, 0), DocumentPoint(path, 1))))
            }
            assertTrue(pages.flatMap { it.boundsForRange(3, 4) }.isEmpty())
            val index = ChapterCfiIndex(chapter)
            pages.forEach { assertSourceHits(it, index) }
        }
    }

    private fun assertSourceHits(page: ReaderPage, index: ChapterCfiIndex) {
        for (line in page.lines) for (run in line.sourceRuns) {
            val text = line.textLayout.layoutInput.text.text
            var layout = run.layoutStart
            while (layout < run.layoutEnd) {
                val length = if (text[layout].isHighSurrogate() && text.getOrNull(layout + 1)?.isLowSurrogate() == true) 2 else 1
                val offset = run.firstOffset + layout - run.layoutStart
                val rect = page.boundsForRange(offset, offset + length).single()
                val hit = assertNotNull(page.hitTest(rect.center, index))
                assertEquals(offset, hit.offset)
                assertEquals(DocumentPoint(run.domPath, run.domStart + layout - run.layoutStart), hit.point)
                assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
                layout += length
            }
        }
    }
}
