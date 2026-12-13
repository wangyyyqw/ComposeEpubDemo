import dev.composeepub.engine.desktopEpubEngine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class NavigationTest {
    @Test
    fun 跳转失败保留原位置且仍能继续翻页() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).withBook(file) { session ->
                    session.layout(360, 480)
                    val initial = assertNotNull(session.currentPosition)
                    session.jumpToChapter(session.chapterCount)
                    assertFailsWith<IllegalStateException> { session.awaitPage() }
                    assertEquals(initial, session.currentPosition)
                    assertTrue(session.turnPage(true))
                    assertEquals(1, session.currentPageIndex)
                    session.jumpToChapter(-1)
                    assertFailsWith<IllegalStateException> { session.awaitPage() }
                    session.layout(360, 480)
                    assertEquals(1, session.currentPageIndex)
                    assertTrue(session.turnPage(false))
                    assertEquals(initial, session.currentPosition)
                }
            }
        }
    }
}
