package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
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
import dev.composeepub.demo.layout.ReaderPagePaint
import dev.composeepub.demo.layout.ReaderPaintPalette
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.layout.prepareReaderPagePaint
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ReaderPaperAppearanceTest {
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

    @Test
    fun `贝塞尔纸背反射当前页且翻向镜像不反转目标页`() {
        val current = page("body { background: red }")
        val adjacent = page("body { background: blue }")
        val palette = ReaderAppearance().resolve(false).palette
        val geometry = requireNotNull(
            PageTurnBesselGeometry.resolve(Size(240f, 200f), Offset(140f, 100f), horizontal = true),
        )
        val currentPaint = prepareReaderPagePaint(current, palette)
        val adjacentPaint = prepareReaderPagePaint(adjacent, palette)

        val forward = besselPaper(current, adjacent, geometry, false, palette, currentPaint, adjacentPaint)
        assertEquals(0xFFFF0000.toInt(), forward.getRGB(100, 100))
        assertRedTint(forward.getRGB(160, 100))
        assertEquals(0xFF0000FF.toInt(), forward.getRGB(205, 100))

        val backward = besselPaper(current, adjacent, geometry, true, palette, currentPaint, adjacentPaint)
        assertEquals(0xFF0000FF.toInt(), backward.getRGB(30, 100))
        assertRedTint(backward.getRGB(80, 100))
        assertEquals(0xFFFF0000.toInt(), backward.getRGB(180, 100))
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

    private fun besselPaper(
        current: ReaderPage,
        adjacent: ReaderPage,
        geometry: PageTurnBesselGeometry,
        mirrored: Boolean,
        palette: ReaderPaintPalette,
        currentPaint: ReaderPagePaint,
        adjacentPaint: ReaderPagePaint,
    ): BufferedImage = Surface.makeRasterN32Premul(240, 200).use { surface ->
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 200f)) {
            drawBesselPageTurn(
                current, adjacent, Offset(20f, 20f), currentPaint, adjacentPaint, palette,
                emptyList(), geometry, mirrored,
            )
        }
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
        }
    }

    private fun assertRedTint(argb: Int) {
        val red = argb ushr 16 and 0xff
        val green = argb ushr 8 and 0xff
        val blue = argb and 0xff
        assertTrue(red > green + 40 && red > blue + 40, "expected reflected red content, got 0x${argb.toUInt().toString(16)}")
    }
}
