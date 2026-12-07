package dev.composeepub.demo.ui

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.position.ChapterCfiIndex
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.yield
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EpubSpecialAxisSessionTest {
    @Test
    fun `同尺寸切换正式合同也重排且实际producePages消费整章slice`() {
        val samples = AtomicInteger()
        val body = "<p style='height:70px'>前</p><div style='border:1px solid red;padding:2px;break-inside:avoid'>" +
            "<div style='border:1px solid red;padding:2px;break-inside:avoid'><p style='writing-mode:vertical-rl'>甲乙丙丁戊己" +
            "<img src='picture.png' style='width:10px;height:12px'/></p></div></div><p>后</p>"
        withDisplayBoxBook(DisplayBoxBookSpec(body)) { book ->
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal, sampleImage = { bytes, width ->
                samples.incrementAndGet(); sampleDisplayBoxBitmap(bytes, width)
            })
            try { withDisplayBoxSession(book, resources) { reader, measurer ->
                reader.setViewport(IntSize(100, 120), measurer)
                val raw = awaitDisplayBoxChapter(reader)
                assertTrue(raw.flatMap { it.borders }.all { it.clone })
                val version = reader.navigationVersion
                reader.setEpubContentSize(IntSize(100, 100), measurer)
                val formal = awaitDisplayBoxChapter(reader)
                assertEquals(version + 1, reader.navigationVersion, "合同必须参与Pagination相等比较")
                assertNotSame(raw.first(), formal.first())
                assertTrue(formal.flatMap { it.borders }.all { !it.clone })
                assertTrue(formal.all { it.viewportWidth == 100 && it.viewportHeight == 120 })
                assertEquals(raw.joinToString("") { it.sourceText }, formal.joinToString("") { it.sourceText })
                val page = assertNotNull(reader.currentPage)
                val sameVersion = reader.navigationVersion
                val reads = samples.get()
                reader.setEpubContentSize(IntSize(100, 120), measurer)
                yield()
                assertEquals(sameVersion, reader.navigationVersion)
                assertSame(page, reader.currentPage)
                assertEquals(reads, samples.get())
                formal.flatMap { it.lines }.forEach { line ->
                    line.firstCfi?.let { assertNotNull(ChapterCfiIndex(book.loadChapter(0)).resolve(it)) }
                }
                reader.setViewport(IntSize(100, 100), measurer)
                val original = awaitDisplayBoxChapter(reader)
                assertTrue(original.all { it.viewportHeight == 100 })
                assertTrue(original.flatMap { it.borders }.all { it.clone })
            } } finally { resources.close(); removeDisplayBoxCache(directory) }
        }
    }
}
