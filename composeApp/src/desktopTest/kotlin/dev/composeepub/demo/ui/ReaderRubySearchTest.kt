package dev.composeepub.demo.ui

import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ReaderRubySearchTest {
    @Test
    fun `轻扫保留注音但正式会话拒绝其导航且前后重复基字CFI精确`() {
        val body = "<p>山<ruby>山<rp>(</rp><rt>shan</rt><rp>)</rp></ruby>山</p>"
        withEpubBook(progressBookEntries(listOf(body))) { book -> runBlocking {
            val job = Job(coroutineContext[Job])
            val fonts = BookFonts { null }
            val reader = ReaderSession(book, { null }, fonts, lazy { error("搜索不得借用字体") }, CoroutineScope(coroutineContext + job))
            try {
                val cfi = ChapterCfiIndex(book.loadChapter(0))
                val expected = listOf(DocumentPoint(listOf(1, 0, 0), 0), DocumentPoint(listOf(1, 0, 1, 0), 0),
                    DocumentPoint(listOf(1, 0, 2), 0))
                val base = reader.searchChapter(0, "山")
                assertEquals(3, base.size)
                assertEquals(expected, base.map { cfi.resolve(assertNotNull(reader.resolveSearchHit(it))) })
                for (query in listOf("shan", "(", ")", "山(shan)山")) {
                    val hit = reader.searchChapter(0, query).single()
                    assertNotNull(hit.sources)
                    assertNull(reader.resolveSearchHit(hit), query)
                }
            } finally { job.cancelAndJoin(); fonts.close() }
        } }
    }
}
