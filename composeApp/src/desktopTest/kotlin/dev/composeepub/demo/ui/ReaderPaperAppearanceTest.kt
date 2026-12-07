package dev.composeepub.demo.ui

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.SkiaGraphicsContext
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
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.layout.prepareReaderPagePaint
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.math.roundToInt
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
        val currentKey = snapshotKey(current, prepareReaderPagePaint(current, palette))
        val adjacentKey = snapshotKey(adjacent, prepareReaderPagePaint(adjacent, palette))

        val forward = besselPaper(currentKey, adjacentKey, geometry, false)
        assertEquals(0xFFFF0000.toInt(), forward.getRGB(100, 100))
        assertRedTint(forward.getRGB(160, 100))
        assertEquals(0xFF0000FF.toInt(), forward.getRGB(205, 100))

        val backward = besselPaper(currentKey, adjacentKey, geometry, true)
        assertEquals(0xFF0000FF.toInt(), backward.getRGB(30, 100))
        assertRedTint(backward.getRGB(80, 100))
        assertEquals(0xFFFF0000.toInt(), backward.getRGB(180, 100))
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `真实Skia快照沿用贝塞尔正反向颜色层级`() = runBlocking {
        val current = page("body { background: red }")
        val adjacent = page("body { background: blue }")
        val palette = ReaderAppearance().resolve(false).palette
        val geometry = requireNotNull(
            PageTurnBesselGeometry.resolve(Size(240f, 200f), Offset(140f, 100f), horizontal = true),
        )
        val currentKey = snapshotKey(current, prepareReaderPagePaint(current, palette))
        val adjacentKey = snapshotKey(adjacent, prepareReaderPagePaint(adjacent, palette))
        val context = SkiaGraphicsContext()
        val cache = ReaderPageSnapshotCache()
        try {
            val snapshots = cache.capturePages(currentKey, adjacentKey, context)

            val forward = besselPaper(currentKey, adjacentKey, geometry, false, snapshots)
            assertEquals(0xFFFF0000.toInt(), forward.getRGB(100, 100))
            assertRedTint(forward.getRGB(160, 100))
            assertEquals(0xFF0000FF.toInt(), forward.getRGB(205, 100))

            val backward = besselPaper(currentKey, adjacentKey, geometry, true, snapshots)
            assertEquals(0xFF0000FF.toInt(), backward.getRGB(30, 100))
            assertRedTint(backward.getRGB(80, 100))
            assertEquals(0xFFFF0000.toInt(), backward.getRGB(180, 100))

            assertEquals(0, context.activeGraphicsLayersCount)
        } finally {
            cache.clear()
            context.dispose()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `真实Skia快照绘制圆柱纹理与纸色纸背透印`() = runBlocking {
        val current = page("body { background: red }")
        val adjacent = page("body { background-image: linear-gradient(to right, red, blue) }")
        val palette = ReaderAppearance().resolve(false).palette
        val geometry = requireNotNull(
            PageTurnCurl3dGeometry.resolve(Size(240f, 200f), Offset(240f, 100f), Offset(80f, 100f)),
        )
        assertTrue(geometry.active)
        val currentKey = snapshotKey(current, prepareReaderPagePaint(current, palette))
        val adjacentKey = snapshotKey(adjacent, prepareReaderPagePaint(adjacent, palette))
        val context = SkiaGraphicsContext()
        val cache = ReaderPageSnapshotCache()
        try {
            val snapshots = cache.capturePages(currentKey, adjacentKey, context)
            val image = curl3dPaper(currentKey, adjacentKey, geometry, false, snapshots)

            assertEquals(0xFFFF0000.toInt(), image.getRGB(30, 100))
            val backFace = Color(image.getRGB(85, 100))
            assertTrue(backFace.red > backFace.green, "纸背应以纸色为底并少量透印当前页，得到 $backFace")
            val bottomPage = Color(image.getRGB(220, 100))
            assertTrue(bottomPage.blue > bottomPage.red, "底页应保持其渐变纹理，得到 $bottomPage")

            val mirrored = curl3dPaper(currentKey, adjacentKey, geometry, true, snapshots)
            assertEquals(0xFFFF0000.toInt(), mirrored.getRGB(210, 100))
            val mirroredBottom = Color(mirrored.getRGB(85, 100))
            assertTrue(mirroredBottom.red > mirroredBottom.blue, "反向底页内容不应随纸张镜像，得到 $mirroredBottom")
            assertEquals(0, context.activeGraphicsLayersCount)
        } finally {
            cache.clear()
            context.dispose()
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `真实Skia接续整页回退按前后方向移动并保留纸底`() = runBlocking {
        val current = page("body { background: red }")
        val adjacent = page("body { background: blue }")
        val palette = ReaderAppearance().resolve(false).palette
        val currentPaint = prepareReaderPagePaint(current, palette)
        val adjacentPaint = prepareReaderPagePaint(adjacent, palette)
        val currentKey = snapshotKey(current, currentPaint)
        val adjacentKey = snapshotKey(adjacent, adjacentPaint)
        val size = Size(240f, 200f)
        val originGeometry = PageTurnContinuationGeometry.resolve(current, size, currentKey.contentOrigin, 2f)
        val targetGeometry = PageTurnContinuationGeometry.resolve(adjacent, size, adjacentKey.contentOrigin, 2f)
        assertEquals(1, originGeometry.parts.size, "作者整页背景需整页安全回退")
        val context = SkiaGraphicsContext()
        val cache = ReaderPageSnapshotCache()
        try {
            val snapshots = cache.capturePages(currentKey, adjacentKey, context)

            val forward = continuationPaper(
                currentKey, adjacentKey, originGeometry, targetGeometry, progress = 0.5f, direction = 1f,
                snapshots = snapshots,
            )
            assertEquals(0xFFFF0000.toInt(), forward.getRGB(30, 100))
            assertEquals(0xFF0000FF.toInt(), forward.getRGB(210, 100))

            val backward = continuationPaper(
                currentKey, adjacentKey, originGeometry, targetGeometry, progress = 0.5f, direction = -1f,
                snapshots = snapshots,
            )
            assertEquals(0xFF0000FF.toInt(), backward.getRGB(30, 100))
            assertEquals(0xFFFF0000.toInt(), backward.getRGB(210, 100))
            assertEquals(0, context.activeGraphicsLayersCount)
        } finally {
            cache.clear()
            context.dispose()
        }
    }

    @Test
    fun `Skia正文墨迹不跨接续行带分界`() {
        val page = wrappedPage()
        val palette = ReaderAppearance().resolve(false).palette
        val geometry = PageTurnContinuationGeometry.resolve(page, Size(240f, 200f), Offset(20f, 20f), 2f)
        val image = paper(page, ReaderAppearance())

        assertTrue(page.lines.size >= 2)
        assertTrue(geometry.parts.size >= 2)
        for (part in geometry.parts.dropLast(1)) {
            val boundary = part.clip.bottom.roundToInt()
            for (x in geometry.body.left.toInt() until geometry.body.right.toInt()) {
                assertEquals(
                    palette.background.toArgb(), image.getRGB(x, boundary),
                    "接续分界 y=$boundary 不应裁到或穿过 Skia 正文墨迹（x=$x）",
                )
            }
        }
    }

    @OptIn(InternalComposeUiApi::class)
    @Test
    fun `贝塞尔高亮换键立即回退且捕获中清理不会回填旧图`() = runBlocking {
        val palette = ReaderAppearance().resolve(false).palette
        val current = page("body { background: red }")
        val adjacent = page("body { background: blue }")
        val currentKey = snapshotKey(current, prepareReaderPagePaint(current, palette))
        val adjacentKey = snapshotKey(adjacent, prepareReaderPagePaint(adjacent, palette))
        val highlightedKey = snapshotKey(current, currentKey.paint, listOf(Rect(0f, 0f, 100f, 80f)))
        val geometry = requireNotNull(PageTurnBesselGeometry.resolve(Size(240f, 200f), Offset(140f, 100f), horizontal = true))
        val context = SkiaGraphicsContext()
        val cache = ReaderPageSnapshotCache()
        try {
            val snapshots = cache.capturePages(currentKey, adjacentKey, context)
            for (mirrored in listOf(false, true)) {
                val fallback = besselPaper(highlightedKey, adjacentKey, geometry, mirrored, snapshots)
                val direct = besselPaper(highlightedKey, adjacentKey, geometry, mirrored)
                for (x in listOf(30, 80, 100, 160, 180, 205)) assertEquals(direct.getRGB(x, 100), fallback.getRGB(x, 100))
            }
            assertTrue(besselPaper(highlightedKey, adjacentKey, geometry, false, snapshots).getRGB(100, 100) != Color.Red.toArgb())
            cache.retain(setOf(highlightedKey, adjacentKey))
            assertNull(cache.get(currentKey))
            assertNull(cache.capture(highlightedKey, context) {
                drawPaperPage(current, 0f, highlightedKey.contentOrigin, highlightedKey.paint, highlightedKey.highlights)
                cache.clear()
            })
            assertNull(cache.get(highlightedKey))
            assertEquals(0, cache.usage.entries)
            assertEquals(0, context.activeGraphicsLayersCount)
        } finally {
            cache.clear()
            context.dispose()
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

    private fun wrappedPage(): ReaderPage {
        val path = "EPUB/wrapped-paper.xhtml"
        val text = "这是一段很长的普通中文正文，强制在同一个段落内部自动换行，并用真实的 Skia 绘制检查接续条带的水平分界不会切到汉字墨迹。"
        val root = EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(
            EpubElement("p", emptyMap(), listOf(EpubText(text))),
        ))))
        val chapter = EpubChapter(0, path, root,
            listOf(EpubStyleSheet(path, "body,p { margin:0 } p { font-size:18px;line-height:32px }")))
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        return paginateChapter(chapter, styleChapter(chapter), 100, 80, measurer, trimTextEdges = false).first()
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
        current: ReaderPageSnapshotKey,
        adjacent: ReaderPageSnapshotKey,
        geometry: PageTurnBesselGeometry,
        mirrored: Boolean,
        snapshots: PageTurnSnapshots? = null,
    ): BufferedImage = Surface.makeRasterN32Premul(240, 200).use { surface ->
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 200f)) {
            drawBesselPageTurn(
                current.page, adjacent.page, current.contentOrigin, current.paint, adjacent.paint, current.paint.palette,
                current.highlights, geometry, mirrored, snapshots,
            )
        }
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
        }
    }

    private fun curl3dPaper(
        current: ReaderPageSnapshotKey,
        adjacent: ReaderPageSnapshotKey,
        geometry: PageTurnCurl3dGeometry,
        mirrored: Boolean,
        snapshots: PageTurnSnapshots,
    ): BufferedImage = Surface.makeRasterN32Premul(240, 200).use { surface ->
        var painted = false
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 200f)) {
            painted = drawCurl3dPageTurn(
                current.page,
                adjacent.page,
                current.paint,
                adjacent.paint,
                current.contentOrigin,
                current.highlights,
                geometry,
                mirrored,
                snapshots,
            )
        }
        assertTrue(painted, "匹配快照应绘制 3D 纹理网格")
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
        }
    }

    private fun continuationPaper(
        current: ReaderPageSnapshotKey,
        adjacent: ReaderPageSnapshotKey,
        originGeometry: PageTurnContinuationGeometry,
        targetGeometry: PageTurnContinuationGeometry,
        progress: Float,
        direction: Float,
        snapshots: PageTurnSnapshots,
    ): BufferedImage = Surface.makeRasterN32Premul(240, 200).use { surface ->
        var painted = false
        CanvasDrawScope().draw(Density(2f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 200f)) {
            painted = drawContinuationPageTurn(
                current = current.page,
                adjacent = adjacent.page,
                currentPaint = current.paint,
                adjacentPaint = adjacent.paint,
                inset = current.contentOrigin,
                highlights = current.highlights,
                progress = progress,
                direction = direction,
                originGeometry = originGeometry,
                targetGeometry = targetGeometry,
                snapshots = snapshots,
            )
        }
        assertTrue(painted, "匹配快照应绘制接续条带")
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
        }
    }

    private suspend fun ReaderPageSnapshotCache.capturePages(
        current: ReaderPageSnapshotKey,
        adjacent: ReaderPageSnapshotKey,
        context: GraphicsContext,
    ): PageTurnSnapshots {
        retain(setOf(current, adjacent))
        val currentImage = assertNotNull(capture(current, context) {
            drawPaperPage(current.page, 0f, current.contentOrigin, current.paint, current.highlights)
        })
        val adjacentImage = assertNotNull(capture(adjacent, context) {
            drawPaperPage(adjacent.page, 0f, adjacent.contentOrigin, adjacent.paint, adjacent.highlights)
        })
        return PageTurnSnapshots(current, currentImage, adjacent, adjacentImage)
    }

    private fun snapshotKey(page: ReaderPage, paint: ReaderPagePaint, highlights: List<Rect> = emptyList()) = ReaderPageSnapshotKey(
        page, paint, IntSize(240, 200), Density(2f), LayoutDirection.Ltr, Offset(20f, 20f), highlights,
    )

    private fun assertRedTint(argb: Int) {
        val red = argb ushr 16 and 0xff
        val green = argb ushr 8 and 0xff
        val blue = argb and 0xff
        assertTrue(red > green + 40 && red > blue + 40, "expected reflected red content, got 0x${argb.toUInt().toString(16)}")
    }
}
