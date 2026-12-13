import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.engine.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class PublicApiTest {
    @Test
    fun 独立读取书架信息和原始封面再按目录跳转() {
        val cover = ByteArrayOutputStream().apply {
            ImageIO.write(BufferedImage(2, 3, BufferedImage.TYPE_INT_RGB), "png", this)
        }.toByteArray()
        val metadata = withFixture(cover) { file, cache ->
            runBlocking {
                withTimeout(30_000) {
                    val info = readEpubMetadata(file)
                    assertEquals("cover.png", info.coverPath)
                    assertNull(info.coverBytes)
                    assertEquals(EpubTocSource.Nav, info.tocSource)
                    assertEquals(listOf("灯塔", "港湾"), info.toc.map { it.title })
                    val destination: EpubTocEntry = info.toc.last()
                    val chapter: EpubChapterRef = info.chapters.last()
                    assertEquals(chapter.path, destination.target?.path)
                    desktopEpubEngine(cache).withBook(file) { session ->
                        assertEquals(info.chapters, session.metadata.chapters)
                        assertNull(session.metadata.coverBytes)
                        session.layout(360, 480)
                        session.jumpToTocEntry(destination)
                        session.awaitPage()
                        assertEquals(1, session.currentChapterIndex)
                    }
                    readEpubMetadata(file, includeCover = true)
                }
            }
        }
        assertEquals("山海行记", metadata.title)
        assertEquals("林海", metadata.author)
        assertEquals("zh-CN", metadata.language)
        assertEquals(listOf("a.xhtml", "b.xhtml"), metadata.chapters.map { it.path })
        assertContentEquals(cover, metadata.coverBytes)
    }

    @Test
    fun 没有目录或封面时仍能读取章节() = withFixture { file, _ ->
        runBlocking {
            val info = readEpubMetadata(file, includeCover = true)
            assertNull(info.coverBytes)
            assertNull(info.coverPath)
            assertEquals(EpubTocSource.Spine, info.tocSource)
            assertEquals(2, info.chapters.size)
        }
    }

    @Test
    fun 自建界面全文搜索定位绘页与命中() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).withBook(file) { session ->
                    session.layout(360, 480, EpubReaderStyle(fontSize = 18f))
                    val steps = mutableListOf<EpubSearchProgress>()
                    EpubSearch(session).scan("港湾") { steps += it }
                    assertEquals(listOf(1, 2), steps.map { it.scanned })
                    val hit: EpubSearchHit = steps.last().results.single()
                    val cfi = assertNotNull(session.resolveSearchHit(hit))
                    session.jumpToCfi(cfi)
                    val page: EpubPage = session.awaitPage()
                    assertEquals(1, session.currentChapterIndex)
                    assertEquals(cfi, session.readingCfi)
                    val point: EpubPageHit = assertNotNull(session.hitTestCurrentPage(page.lines.first().rect.center))
                    assertNotNull(point.cfi)
                    val bitmap = ImageBitmap(360, 480)
                    CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(360f, 480f)) {
                        drawEpubPage(page)
                    }
                    val pixels = bitmap.toPixelMap()
                    assertTrue((0 until 480).any { y -> (0 until 360).any { x -> pixels[x, y].alpha > 0f } })
                    session.jumpToCfi("invalid")
                    assertFailsWith<IllegalStateException> { session.awaitPage() }
                    assertEquals(cfi, session.readingCfi)
                }
            }
        }
    }
}
