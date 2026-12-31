package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class FitPageHeadingExitTest {

    @Test
    fun `满页弹性标题按盒模型计算内缩且普通标题续页保留固定边线`() {
        val entries = progressBookEntries(
            listOf("<h1 id='title'>卷名</h1><p id='body'>正文</p>", "<h1 id='title' class='plain'>卷名</h1><p id='body'>正文</p>",
                "<h1 id='title' class='frame'>卷名</h1><p id='body'>正文</p>"),
            "html,body{margin:0;padding:0;height:100%}h1{display:flex;height:100%;margin:0;padding:20px 0;" +
                "border:2px solid red;font-size:16px;line-height:20px}h1.plain{display:block}h1.frame{box-sizing:border-box}p{margin:0;line-height:20px}",
        )
        withEpubBook(entries) { book ->
            val normal = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.5f)
            val base = render(book, 0, null)
            val small = render(book, 0, normal)
            val large = render(book, 0, normal.copy(fontSize = 24f))
            val settings = listOf(null, normal, normal.copy(fontSize = 24f))
            for ((index, sample) in listOf(base, small, large).withIndex()) {
                // 内容盒额外保留上下各 20px 内距和 2px 边线；边框盒在页高内扣除。
                assertEquals(2, sample.flowExtents.size)
                assertEquals(164f, sample.flowExtents.first(), .01f)
                assertEquals(listOf(164f), sample.borderHeights)
                assertEquals(base.pageCfi, sample.pageCfi)
                val framed = render(book, 2, settings[index])
                assertEquals(2, framed.flowExtents.size)
                assertEquals(120f, framed.flowExtents.first(), .01f)
                assertEquals(listOf(120f), framed.borderHeights)
            }
            assertEquals(small, render(book, 0, normal))
            assertEquals(base, render(book, 0, null))
            val plain = render(book, 1, null)
            assertEquals(listOf(120f, 44f), plain.borderHeights)
            assertEquals(listOf(120f, 44f), render(book, 1, normal).borderHeights)
            assertEquals(listOf(120f, 44f), render(book, 1, normal.copy(fontSize = 24f)).borderHeights)
            assertEquals(plain, render(book, 1, null))
        }
    }

    private fun render(book: EpubBook, chapterIndex: Int, reader: CssReaderStyle?): Snapshot {
        val chapter = book.loadChapter(chapterIndex)
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        val styled = prepareChapterStyles(chapter, readerStyle = reader, loadResource = book::readResource)
        val pages = paginateChapterWithImageMetadata(chapter, styled.root, 100, 120, measurer,
            trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication)
        val cfi = ChapterCfiIndex(chapter)
        val titlePath = chapter.resolveFragment("title") + 0
        val lines = pages.flatMap { it.lines + it.tableLines }.sortedBy { it.firstOffset }
        assertEquals(titlePath, cfi.resolve(assertNotNull(lines.first().firstCfi))?.sourcePath)
        assertEquals(chapter.resolveFragment("body") + 0, cfi.resolve(assertNotNull(lines.last().firstCfi))?.sourcePath)
        lines.forEach { line ->
            assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
        }
        return Snapshot(pages.map { it.flowExtent }, pages.flatMap { page -> page.borders.map { it.rect.height } },
            pages.map { it.firstCfi to it.endCfi }, lines.map { it.firstCfi to it.endCfi })
    }

    private data class Snapshot(
        val flowExtents: List<Float>,
        val borderHeights: List<Float>,
        val pageCfi: List<Pair<String?, String?>>,
        val lineCfi: List<Pair<String?, String?>>,
    )
}
