@file:OptIn(androidx.compose.ui.InternalComposeUiApi::class)

package dev.composeepub.demo.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.scene.CanvasLayersComposeScene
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
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.layout.prepareReaderPagePaint
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlinx.coroutines.runBlocking
import kotlin.coroutines.coroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class ReaderPaperAppearanceTest {
    @Test
    fun `图层按尺寸和原点分别失效并在场景关闭时归还图片租约`() = withDisplayBoxBook(
        DisplayBoxBookSpec("<p>图文纸面</p><img src='picture.png' width='80' height='50'/>"),
    ) { book ->
        val directory = displayBoxCacheDirectory()
        val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
        try {
            withDisplayBoxSession(book, resources) { reader, measurer ->
                val size = IntSize(200, 180)
                reader.setEpubContentSize(size, measurer)
                val page = awaitDisplayBoxChapter(reader).single()
                assertNotNull(page.images.single().bitmap)
                val paints = PaperPaintCache(ReaderColorThemes.day.first().palette)
                val paint = paints.paint(page)
                val rightInset = mutableStateOf(0f)
                val origin = mutableStateOf(Offset.Zero)
                val marks = mutableStateOf(emptyList<Rect>())
                lateinit var layers: PaperLayers
                val scene = CanvasLayersComposeScene(size = size, density = Density(1f), coroutineContext = coroutineContext)
                try {
                    Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
                        fun frame() {
                            Snapshot.sendApplyNotifications()
                            scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                        }
                        scene.setContent {
                            layers = rememberPaperLayers(reader, paints)
                            Canvas(Modifier.fillMaxSize()) {
                                inset(0f, 0f, rightInset.value, 0f) {
                                    layers.draw(this, page, origin.value, paint, marks.value)
                                }
                            }
                        }
                        frame()
                        assertEquals(PaperLayers.Stats(1, 0, 1, 0, 0, 0), layers.stats)
                        marks.value = listOf(Rect(0f, 0f, 20f, 15f))
                        frame()
                        assertEquals(PaperLayers.Stats(1, 1, 1, 0, 0, 0), layers.stats)
                        rightInset.value = 10f
                        frame()
                        assertEquals(PaperLayers.Stats(1, 1, 2, 1, 0, 1), layers.stats)
                        origin.value = Offset(8f, 6f)
                        frame()
                        assertEquals(PaperLayers.Stats(1, 1, 3, 2, 0, 2), layers.stats)
                        assertEquals(1, reader.imageOwnershipUsage?.owners?.get(ReaderImageOwnerKind.Presenting))
                    }
                } finally { scene.close() }
                assertEquals(PaperLayers.Stats(0, 1, 3, 2, 0, 3), layers.stats)
                assertEquals(0, assertNotNull(reader.imageOwnershipUsage).owners[ReaderImageOwnerKind.Presenting] ?: 0)
            }
        } finally { resources.close(); removeDisplayBoxCache(directory) }
    }

    @Test
    fun 滚动预备邻片不会替换正在显示的纸面() = runBlocking {
        val paints = PaperPaintCache(ReaderColorThemes.day.first().palette)
        val current = page()
        val visible = paints.paint(current)
        val next = page()
        paints.prefetch(next)
        paints.prefetch(current)
        assertTrue(paints.paint(current) === visible)
        val prepared = paints.paint(next)
        paints.prefetch(next)
        assertTrue(paints.paint(next) === prepared)
    }

    @Test
    fun 短距离往返复用纸面而重排及较远旧页重新准备() {
        val paints = PaperPaintCache(ReaderColorThemes.day.first().palette)
        val first = page()
        val prepared = paints.paint(first)
        val other = page()
        assertTrue(paints.paint(other) !== prepared)
        assertTrue(paints.paint(first) === prepared)
        repeat(6) { paints.paint(page()) }
        assertTrue(paints.paint(first) !== prepared)
    }

    @Test
    fun `搜索高亮与正文一起按逻辑视口裁剪且只做一次密度换算`() {
        val page = page()
        val palette = ReaderColorThemes.day.first().palette
        val image = paper(page, ReaderAppearance(), listOf(Rect(-20f, -20f, 120f, 100f)))
        assertEquals(palette.background.toArgb(), image.getRGB(18, 32))
        assertEquals(palette.background.toArgb(), image.getRGB(222, 32))
        assertEquals(palette.background.toArgb(), image.getRGB(32, 18))
        assertEquals(palette.background.toArgb(), image.getRGB(32, 182))
        assertTrue(image.getRGB(32, 32) != palette.background.toArgb())
    }

    @Test
    fun `作者body底覆盖纸面边距一次且用户配色没有作者来源`() {
        val page = page("body { background:rgba(255,0,0,.5) }")
        val image = paper(page, ReaderAppearance())
        assertEquals(0xFFFF7F7F.toInt(), image.getRGB(2, 2))
        // 半透明整纸底只合成一次，正文区域与边距的空白像素一致。
        assertEquals(image.getRGB(2, 2), image.getRGB(30, 150))
        assertEquals(0x80FF0000u, page.authorPageBackground?.toArgb()?.toUInt())
    }

    @Test
    fun `系统日夜切换复用原页与CFI且四侧几何不变`() {
        val page = page()
        val appearance = ReaderAppearance()
        val before = Triple(page.firstCfi, page.endCfi, page.lines.map { it.rect to it.baseline })
        val preferences = ReaderPreferences()
        val geometry = readerPaperGeometry(IntSize(240, 200), 2f, preferences.margins, preferences.cornerInfo)
        for (systemDark in listOf(false, true, false)) {
            val paint = prepareReaderPagePaint(page, appearance.resolve(systemDark).palette)
            assertEquals(before, Triple(page.firstCfi, page.endCfi, page.lines.map { it.rect to it.baseline }))
            val changed = preferences.copy(appearance = appearance)
            assertEquals(geometry, readerPaperGeometry(IntSize(240, 200), 2f, changed.margins, changed.cornerInfo))
            assertEquals(page.lines.first().textLayout.getBoundingBox(0), paint.layoutFor(page.lines.first().textLayout).getBoundingBox(0))
        }
    }

    private fun page(css: String = ""): ReaderPage {
        val path = "EPUB/paper.xhtml"
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(
            EpubElement("p", emptyMap(), listOf(EpubText("ABCD"))),
        ))))
        val chapter = EpubChapter(0, path, root,
            listOf(EpubStyleSheet(path, "body,p { margin:0 } p { font-size:18px;line-height:24px } $css")))
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        return paginateChapter(chapter, styleChapter(chapter), 100, 80, measurer, trimTextEdges = false).single()
    }

    private fun paper(page: ReaderPage, appearance: ReaderAppearance, highlights: List<Rect> = emptyList()): BufferedImage =
        Surface.makeRasterN32Premul(240, 200).use { surface ->
            val paint = prepareReaderPagePaint(page, appearance.resolve(false).palette)
            CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 200f)) {
                drawPaperPage(page, 0f, Offset(20f, 20f), paint, highlights)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }
}
