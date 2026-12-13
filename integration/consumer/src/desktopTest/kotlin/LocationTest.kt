import dev.composeepub.engine.EpubLocation
import dev.composeepub.engine.EpubPageHint
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubResumeRequest
import dev.composeepub.engine.desktopEpubEngine
import dev.composeepub.engine.readWithLocation
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class LocationTest {
    @Test
    fun 旧会话与新入口双向复用完整滚动记录() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                val original = engine.withBook(file, contentRevision = "v1") { old ->
                    old.reading.scrolling.enabled = true
                    old.reading.layout(320, 360)
                    val slices = old.reading.scrolling.updates.first {
                        old.currentPosition?.pageHint?.layoutFingerprint != null
                    }
                    slices.first().stagePosition(21.5f)
                    old.reading.scrolling.flush()
                    assertNotNull(old.reading.currentLocation)
                }
                val request = EpubResumeRequest(file, original, "v1")
                val updated = engine.readWithLocation(request) { book ->
                    book.scrolling.enabled = true
                    book.layout(320, 360)
                    assertEquals(21.5f, book.scrolling.pendingRestore?.offset)
                    book.scrolling.slices.first().stagePosition(39.5f)
                    assertNotNull(book.currentLocation)
                }
                val hint = assertNotNull(updated.pageHint)
                val legacy = EpubPosition(updated.cfi, EpubPageHint(
                    hint.pageIndex, hint.contentRevision, hint.layoutFingerprint, hint.scrollOffset,
                ))
                engine.withBook(file, legacy, "v1") { old ->
                    old.reading.scrolling.enabled = true
                    old.layout(320, 360)
                    assertEquals(39.5f, old.scrollRestorePosition?.offset)
                    assertEquals(updated.cfi, old.currentPosition?.cfi)
                }
            }
        }
    }

    @Test
    fun 分页保存版本与页号且无版本时只按原文恢复() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                var saved: EpubLocation? = null
                engine.readWithLocation(EpubResumeRequest(file, contentRevision = "v1"), { saved = it }) { book ->
                    assertNull(book.currentLocation)
                    book.layout(320, 360)
                    assertTrue(book.turnPage(true))
                    assertEquals(1, book.pageIndex)
                    assertEquals(saved, book.currentLocation)
                    assertEquals(1, saved?.pageHint?.pageIndex)
                    assertEquals("v1", saved?.pageHint?.contentRevision)
                    assertNull(saved?.pageHint?.scrollOffset)
                    assertTrue(assertNotNull(book.readingProgress) in 0.0..1.0)
                }
                engine.readWithLocation(EpubResumeRequest(file, saved)) { book ->
                    book.layout(280, 340)
                    assertEquals(EpubLocation(assertNotNull(saved).cfi), book.currentLocation)
                }
            }
        }
    }

    @Test
    fun 滚动退出提交精确偏移且版本或指纹变化时回退原文() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                var saved: EpubLocation? = null
                engine.readWithLocation(EpubResumeRequest(file, contentRevision = "v1"), { saved = it }) { book ->
                    book.scrolling.enabled = true
                    book.layout(320, 360)
                    val slices = book.scrolling.updates.first { book.currentLocation?.pageHint?.layoutFingerprint != null }
                    slices.first { it.chapterIndex == 0 && it.pageIndex == 1 }.stagePosition(17.5f)
                    assertEquals(17.5f, book.currentLocation?.pageHint?.scrollOffset)
                }
                val location = assertNotNull(saved)
                val hint = assertNotNull(location.pageHint)
                assertEquals(17.5f, hint.scrollOffset)
                assertNotNull(hint.layoutFingerprint)
                val partial = location.copy(pageHint = hint.copy(layoutFingerprint = null))
                engine.readWithLocation(EpubResumeRequest(file, partial, "v1")) { book ->
                    book.scrolling.enabled = true
                    book.layout(320, 360)
                    assertEquals(location.cfi, book.currentCfi)
                    assertTrue(assertNotNull(book.scrolling.pendingRestore).offset != 17.5f)
                }
                for ((revision, width) in listOf("v1" to 320, "v2" to 320, "v1" to 280)) {
                    engine.readWithLocation(EpubResumeRequest(file, location, revision)) { book ->
                        book.scrolling.enabled = true
                        book.layout(width, 360)
                        assertEquals(location.cfi, book.currentCfi)
                        val restored = assertNotNull(book.scrolling.pendingRestore)
                        if (revision == "v1" && width == 320) assertEquals(17.5f, restored.offset)
                        else assertTrue(restored.offset != 17.5f)
                    }
                }
            }
        }
    }
}
