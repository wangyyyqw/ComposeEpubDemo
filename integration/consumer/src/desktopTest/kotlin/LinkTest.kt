import androidx.compose.ui.geometry.Offset
import dev.composeepub.engine.EpubLayoutMode
import dev.composeepub.engine.EpubLinkResult
import dev.composeepub.engine.EpubLinks
import dev.composeepub.engine.EpubPage
import dev.composeepub.engine.EpubScrollPage
import dev.composeepub.engine.EpubSession
import dev.composeepub.engine.desktopEpubEngine
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

private const val chapter = """
    <p id="start"><a href="b.xhtml#end">前往港湾</a></p>
    <p><a role="doc-noteref" href="b.xhtml#note">图注</a></p>
    <p><a role="doc-noteref" href="b.xhtml#tail">尾注</a></p>
    <p><a href="b.xhtml#missing">无效锚点</a></p>
    <p><a href="https://example.org/b.xhtml">站外链接</a></p>
    <p>普通正文</p>
    <p><a role="doc-noteref" href="absent.xhtml#note">缺失脚注</a></p>
"""
private const val notes = """
    <p id="end"><a href="a.xhtml#start">返回灯塔</a></p>
    <aside role="doc-footnote" id="note"><b>灯塔说明</b><img src="cover.png"/><img src="missing.png"/>
    <a role="doc-backlink" href="a.xhtml#start">返回</a></aside>
    <aside role="doc-endnote" id="tail">航线说明</aside>
"""

private fun <T> withLinkBook(read: suspend (EpubSession) -> T): T {
    val cover = ByteArrayOutputStream().apply {
        ImageIO.write(BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB), "png", this)
    }.toByteArray()
    return withFixture(cover, chapter, notes) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).withBook(file) { session ->
                    session.layout(360, 480)
                    read(session)
                }
            }
        }
    }
}

private fun EpubPage.point(line: Int): Offset = lines[line].rect.center

class LinkTest {
    @Test
    fun 书内往返并拒绝过期点击和外链() = withLinkBook { session ->
        val page = assertNotNull(session.currentPage)
        val links = session.links
        val start = session.currentPosition
        assertEquals(EpubLinkResult.Unavailable, links.openAt(page.point(6)))
        assertNull(links.footnote.value)
        assertEquals(EpubLinkResult.Unhandled, links.openAt(page.point(5)))
        assertEquals(EpubLinkResult.Unhandled, links.openAt(page.point(4)))
        assertEquals(start, session.currentPosition)
        assertEquals(EpubLinkResult.Navigated, links.openAt(page.point(0)))
        assertEquals(1, session.currentChapterIndex)
        assertEquals(EpubLinkResult.Unavailable, links.openAt(page.point(1), page))
        assertEquals(EpubLinkResult.Navigated, links.openAt(assertNotNull(session.currentPage).point(0)))
        assertEquals(0, session.currentChapterIndex)
    }

    @Test
    fun 连续滚动按切片命中并沿用缺失锚点回章首的行为() = withLinkBook { session ->
        session.setReadingLayoutMode(EpubLayoutMode.ContinuousScroll)
        val slice: EpubScrollPage = session.scrollPages.first { it.chapterIndex == 0 }
        val links = session.links
        assertEquals(EpubLinkResult.Footnote, links.openAt(slice.segment.content.point(1), slice))
        assertEquals("图注", links.footnote.value?.label)
        assertEquals(EpubLinkResult.Navigated, links.openAt(slice.segment.content.point(3), slice))
        assertNull(links.footnote.value)
        assertEquals(1, session.currentChapterIndex)
        assertEquals(0, session.currentPageIndex)
        session.layout(300, 420)
        assertEquals(EpubLinkResult.Unavailable, links.openAt(slice.segment.content.point(1), slice))
    }

    @Test
    fun 脚注显示原文与图片且关闭不改变位置() = withLinkBook { session ->
        val start = session.currentPosition
        val links = session.links
        assertEquals(EpubLinkResult.Footnote, links.openAt(assertNotNull(session.currentPage).point(1)))
        val note = assertNotNull(links.footnote.first { it != null && it.images.none { image -> image.loading } })
        assertEquals("图注", note.label)
        assertFalse(note.isEndnote)
        assertTrue("灯塔说明" in note.text && "返回" !in note.text)
        assertEquals(listOf("cover.png", "missing.png"), note.images.map { it.path })
        assertEquals(3, assertNotNull(note.images.first().bitmap).width)
        assertNull(note.images.last().bitmap)
        links.dismissFootnote()
        links.dismissFootnote()
        assertNull(links.footnote.value)
        assertEquals(start, session.currentPosition)
    }

    @Test
    fun 宿主取消或抛错时清除正在显示的脚注() {
        for (reason in listOf(CancellationException("离开阅读页"), IllegalStateException("宿主失败"))) {
            lateinit var links: EpubLinks
            val failure = assertFails {
                withLinkBook { session ->
                    links = session.links
                    links.openAt(assertNotNull(session.currentPage).point(1))
                    assertNotNull(links.footnote.value)
                    throw reason
                }
            }
            assertEquals(reason::class, failure::class)
            assertEquals(reason.message, failure.message)
            assertNull(links.footnote.value)
        }
    }

    @Test
    fun 新请求重排翻页和关书自动释放脚注() {
        val closed: EpubLinks = withLinkBook { session ->
            val links = session.links
            val page = assertNotNull(session.currentPage)
            coroutineScope {
                val pending = launch(start = CoroutineStart.UNDISPATCHED) { links.openAt(page.point(1)) }
                assertEquals(EpubLinkResult.Footnote, links.openAt(page.point(2)))
                pending.join()
                assertTrue(pending.isCancelled)
            }
            val note = assertNotNull(links.footnote.value)
            assertTrue(note.isEndnote && "航线说明" in note.text && note.images.isEmpty())
            val resized = session.layout(340, 460)
            assertNull(links.footnote.value)
            assertEquals(EpubLinkResult.Footnote, links.openAt(resized.point(1)))
            assertTrue(session.turnPage(true))
            assertNull(links.footnote.value)
            assertTrue(session.turnPage(false))
            assertEquals(EpubLinkResult.Footnote, links.openAt(assertNotNull(session.currentPage).point(1)))
            links
        }
        assertNull(closed.footnote.value)
        runBlocking { assertFailsWith<IllegalStateException> { closed.openAt(Offset.Zero) } }
    }
}
