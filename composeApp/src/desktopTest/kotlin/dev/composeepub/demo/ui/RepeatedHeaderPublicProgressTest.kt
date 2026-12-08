package dev.composeepub.demo.ui

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 仅用修复前已存在的会话入口，允许对旧产品执行同一公共合同红例。 */
class RepeatedHeaderPublicProgressTest {
    @Test
    fun `续页提交及旧String回调取真实重复表头而正文载荷不重复`() {
        val rows = (0..15).joinToString("") { "<tr><td>row${it}😀</td></tr>" }
        val entries = progressBookEntries(listOf("<p>intro</p><table><thead><tr><th id='header'>H😀</th></tr></thead><tbody>$rows</tbody></table>"),
            "html,body,p,table,th,td {margin:0;padding:0} body {font-family:monospace;font-size:16px;line-height:24px} table {border-spacing:0}")
        withEpubBook(entries) { book -> runBlocking {
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val resolver = createFontFamilyResolver()
            val positions = mutableListOf<String>()
            val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job),
                onPositionChanged = positions::add)
            try {
                reader.setViewport(IntSize(180, 100), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                withTimeout(5_000) { while (reader.currentChapterPageCount == null) delay(1) }
                val chapter = book.loadChapter(0)
                val header = assertNotNull(ChapterCfiIndex(chapter).pointAt(chapter.resolveFragment("header") + 0, 0))
                reader.commit(PageTarget(0, 2))
                val page = assertNotNull(reader.currentPage)
                assertTrue(page.firstOffset > 3)
                assertTrue(page.firstCfi != header, "正文来源不被重复的显示来源改写")
                assertEquals(header, reader.currentCfi)
                assertEquals(header, positions.last())
            } finally {
                job.cancelAndJoin()
                fonts.close()
            }
        } }
    }
}
