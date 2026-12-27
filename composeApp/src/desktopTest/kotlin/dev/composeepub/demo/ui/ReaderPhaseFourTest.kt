package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.layout.prepareReaderPagePaint
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.position.progressBookEntries
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderPhaseFourTest {
    @Test
    fun `分页键同值复用且视口样式DPR纸面日夜测量器逐项失效`() {
        val entries = progressBookEntries(listOf("<p>${"参数变化正文 ".repeat(180)}</p>"), "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:20px}")
        withEpubBook(entries) { book ->
            runBlocking {
                val job = Job(coroutineContext[Job])
                val resolver = createFontFamilyResolver()
                val fonts = BookFonts { null }
                val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
                try {
                    val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
                    val style = ReaderPreferences().readerStyle()
                    var viewport = IntSize(180, 120)
                    var activeMeasurer = measurer
                    var activeStyle = style
                    var dpr = 1f
                    var paper: Rect? = null
                    var dark = false
                    fun apply() = reader.setEpubContentSize(viewport, activeMeasurer, activeStyle, dpr, paper, dark)
                    apply()
                    awaitReady(reader, 0)
                    var page = assertNotNull(reader.currentPage)
                    var version = reader.navigationVersion
                    apply()
                    assertEquals(version, reader.navigationVersion)
                    assertSame(page, reader.currentPage)

                    val otherMeasurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
                    val changes: List<() -> Unit> = listOf(
                        { viewport = IntSize(190, 120) },
                        { activeStyle = style.copy(fontSize = (style.fontSize ?: 16f) + 1f) },
                        { dpr = 2f },
                        { paper = Rect(-8f, -6f, 188f, 126f) },
                        { dark = true },
                        { activeMeasurer = otherMeasurer },
                    )
                    for (change in changes) {
                        change()
                        apply()
                        assertEquals(version + 1, reader.navigationVersion)
                        awaitReady(reader, 0)
                        val changedPage = assertNotNull(reader.currentPage)
                        assertNotSame(page, changedPage)
                        version = reader.navigationVersion
                        page = changedPage
                        apply()
                        assertEquals(version, reader.navigationVersion)
                        assertSame(page, reader.currentPage)
                    }

                    reader.setEpubContentSize(viewport, activeMeasurer, activeStyle, dpr, paper, dark)
                    val frozenVersion = reader.navigationVersion
                    reader.setViewport(viewport, activeMeasurer, activeStyle, dpr)
                    assertEquals(frozenVersion + 1, reader.navigationVersion, "相同几何但布局合同不同也应失效")
                    awaitReady(reader, 0)
                    val rawViewportPage = assertNotNull(reader.currentPage)
                    val rawViewportVersion = reader.navigationVersion
                    reader.setViewport(viewport, activeMeasurer, activeStyle, dpr)
                    assertEquals(rawViewportVersion, reader.navigationVersion)
                    assertSame(rawViewportPage, reader.currentPage)
                } finally {
                    job.cancelAndJoin()
                    fonts.close()
                }
            }
        }
    }

    @Test
    fun `相同排版条件切换模式复用页面而纸面或测量器实变才重排`() {
        val entries = progressBookEntries(
            listOf("<p>${"模式切换正文 ".repeat(120)}</p>"),
            "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:20px}",
        )
        withEpubBook(entries) { book ->
            runBlocking {
                val job = Job(coroutineContext[Job])
                val resolver = createFontFamilyResolver()
                val fonts = BookFonts { null }
                val reader = ReaderSession(book, { null }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
                try {
                    val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
                    val style = ReaderPreferences().readerStyle()
                    reader.setEpubContentSize(IntSize(180, 120), measurer, style, 1f, null, false)
                    awaitReady(reader, 0)
                    val before = chapterPages(reader)
                    reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                    val switchedVersion = reader.navigationVersion
                    reader.setEpubContentSize(IntSize(180, 120), measurer, style, 1f, null, false)
                    assertEquals(switchedVersion, reader.navigationVersion)
                    assertSame(before.first(), reader.pageAt(PageTarget(0, 0)))
                    assertEquals(before, chapterPages(reader))
                    reader.setReadingLayoutMode(ReadingLayoutMode.Paged)
                    reader.setEpubContentSize(IntSize(180, 120), measurer, style, 1f, null, false)
                    assertSame(before.first(), reader.pageAt(PageTarget(0, 0)))

                    val otherMeasurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
                    reader.setEpubContentSize(IntSize(180, 120), otherMeasurer, style, 1f, null, false)
                    awaitReady(reader, 0)
                    assertNotEquals(switchedVersion, reader.navigationVersion)
                    assertTrue(before.first() !== reader.pageAt(PageTarget(0, 0)))
                    assertNotNull(reader.currentPage)
                } finally {
                    job.cancelAndJoin()
                    fonts.close()
                }
            }
        }
    }

    @Test
    fun `正文层与高亮层分开绘制后逐像素等同于原单次纸面绘制`() {
        val page = simplePage()
        val palette = ReaderColorThemes.day.first().palette
        val paint = prepareReaderPagePaint(page, palette)
        val highlights = listOf(Rect(12f, 14f, 88f, 32f), Rect(-10f, -10f, 160f, 140f), Rect(300f, 300f, 340f, 340f))
        val original = raster { drawPaperPage(page, 0f, Offset(20f, 20f), paint, highlights) }
        val layered = raster {
            drawPaperPage(page, 0f, Offset(20f, 20f), paint)
            drawPaperHighlights(page, 0f, Offset(20f, 20f), highlights)
        }
        assertEquals(original.width, layered.width)
        assertEquals(original.height, layered.height)
        for (y in 0 until original.height) for (x in 0 until original.width) {
            assertEquals(original.getRGB(x, y), layered.getRGB(x, y), "像素($x,$y)不应因分层绘制改变")
        }
    }

    private fun simplePage(): ReaderPage {
        val path = "EPUB/phase-four.xhtml"
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(
            EpubElement("p", mapOf("id" to "target"), listOf(EpubText("分层高亮正文"))),
        ))))
        val chapter = EpubChapter(0, path, root, listOf(EpubStyleSheet(path, "body,p{margin:0} p{font-size:18px;line-height:24px}")))
        return paginateChapter(chapter, styleChapter(chapter), 100, 80,
            TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr), trimTextEdges = false).single()
    }

    private fun raster(draw: androidx.compose.ui.graphics.drawscope.DrawScope.() -> Unit): BufferedImage =
        Surface.makeRasterN32Premul(240, 200).use { surface ->
            CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 200f), draw)
            surface.makeImageSnapshot().use { image ->
                ImageIO.read(ByteArrayInputStream(checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).bytes))
            }
        }

    private fun chapterPages(reader: ReaderSession): List<ReaderPage> = buildList {
        var index = 0
        while (true) add(reader.pageAt(PageTarget(0, index++)) ?: break)
    }

    private suspend fun awaitReady(reader: ReaderSession, index: Int) {
        withTimeout(5_000) {
            while (reader.pageAt(PageTarget(index, null)) == null || reader.navigationState is ReaderNavigationState.Loading) delay(1)
        }
    }

}
