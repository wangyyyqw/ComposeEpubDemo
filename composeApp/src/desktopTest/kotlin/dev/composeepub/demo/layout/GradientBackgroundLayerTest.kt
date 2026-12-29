package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.ui.drawPaperPage
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 单层背景按 CSS 定位和重复；纯色内点验证既有shader，默认属性另与旧整纸入口全图比较。 */
class GradientBackgroundLayerTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val paperSize = IntSize(390, 844)
    private val viewport = IntSize(358, 812)
    private val palette = ReaderPaintPalette(Color.White, Color.Black)

    @Test
    fun 整纸色带保留现代颜色函数和双位置色标() {
        val css = "linear-gradient(to right,hwb(120 0% 0%) 0% 50%,color(srgb-linear 0 0 .5) 50% 100%)"
        withEpubBook(entries(defaultGradient = css)) { book ->
            val actual = page(book, 0)
            val samples = listOf(Sample(80, 150, lime), Sample(300, 150, 0xff0000bc.toInt()))
            for (density in listOf(1, 2, 3)) assertSamples(paper(actual, density), density, samples)
        }
    }

    @Test
    fun `真实ZIP整纸单层渐变按尺寸重复定位且默认层保持原绘制`() {
        bodySamples.forEachIndexed { index, samples -> withPages(index) { chapter, actual, plain ->
            assertNotNull(actual.authorPageGradient)
            assertSource(chapter, actual, plain)
            for (density in listOf(1, 2, 3)) assertSamples(paper(actual, density), density, samples)
        } }
        for (css in defaultGradients) withEpubBook(entries(defaultGradient = css)) { book ->
            val original = page(book, 0)
            val explicit = page(book, 8)
            for (density in listOf(1, 2, 3)) {
                val actual = paper(original, density)
                assertPixels(legacyDefault(original, density), actual)
                assertPixels(actual, paper(explicit, density))
            }
        }
    }

    @Test
    fun `真实ZIP零边框普通块四种repeat与单轴auto不改来源命中或滚动载荷`() =
        withPages(9) { chapter, actual, plain ->
            assertSource(chapter, actual, plain)
            val backgrounds = actual.backgrounds.filter { it.gradient != null }
            assertEquals(5, backgrounds.size)
            assertEquals(List(5) { Size(100f, 60f) }, backgrounds.map { it.rect.size })
            for (density in listOf(1, 2, 3)) {
                val image = paper(actual, density)
                backgrounds.forEachIndexed { index, background ->
                    assertSamples(image, density, blockSamples[index], background.rect.topLeft + Offset(7f, 13f))
                }
            }
            val segment = ScrollChapterLayout.fromPages(actual.spineIndex, listOf(actual)).segments.single()
            assertEquals(actual.sourceText, segment.content.sourceText)
            assertEquals(actual.firstCfi to actual.endCfi, segment.content.firstCfi to segment.content.endCfi)
            backgrounds.zip(segment.content.backgrounds.filter { it.gradient != null }).forEach { (before, after) ->
                assertSame(before.gradient, after.gradient)
            }
            assertHit(chapter, segment.content)
            val image = paper(segment.content, 2, Offset.Zero, IntSize(viewport.width, segment.content.viewportHeight))
            assertSamples(image, 2, blockSamples.first(), segment.content.backgrounds.first { it.gradient != null }.rect.topLeft)
        }

    @Test
    fun `真实ZIP表格行与单元格沿同一渐变载荷绘制且保留原文CFI和几何`() =
        withPages(10) { chapter, actual, plain ->
            assertSource(chapter, actual, plain)
            assertTrue(actual.tableLines.isNotEmpty())
            val backgrounds = actual.backgrounds.filter { it.gradient != null }
            assertEquals(2, backgrounds.size)
            val row = backgrounds.single { it.rect.width > 150f }
            val cell = backgrounds.single { it.rect.width <= 150f }
            assertEquals(Size(200f, 60f), row.rect.size)
            assertEquals(Size(100f, 60f), cell.rect.size)
            for (density in listOf(1, 2, 3)) {
                val image = paper(actual, density)
                assertSamples(image, density, listOf(Sample(10, 15, red), Sample(32, 15, blue), Sample(2, 2, white)), row.rect.topLeft + Offset(7f, 13f))
                assertSamples(image, density, listOf(Sample(82, 45, lime), Sample(96, 45, black), Sample(70, 45, white)), cell.rect.topLeft + Offset(7f, 13f))
            }
            val segment = ScrollChapterLayout.fromPages(actual.spineIndex, listOf(actual)).segments.single()
            assertEquals(actual.firstCfi to actual.endCfi, segment.content.firstCfi to segment.content.endCfi)
            backgrounds.zip(segment.content.backgrounds.filter { it.gradient != null }).forEach { (before, after) ->
                assertSame(before.gradient, after.gradient)
            }
            assertHit(chapter, segment.content)
            val image = paper(segment.content, 2, Offset.Zero, IntSize(viewport.width, segment.content.viewportHeight))
            val scrollRow = segment.content.backgrounds.single { it.gradient != null && it.rect.width > 150f }
            assertSamples(image, 2, listOf(Sample(10, 15, red), Sample(32, 15, blue)), scrollRow.rect.topLeft)
        }

    @Test
    fun `真实ZIP渐变在4096瓦片保留重复而4160瓦片仅降级并记录一次`() {
        withEpubBook(budgetEntries()) { book ->
            for (height in listOf(64, 65)) {
                val logical = IntSize(128, height)
                val actual = page(book, 0, logical)
                for (density in listOf(1, 2, 3)) {
                    val before = BackgroundTileDiagnostics.fallbackCount
                    val image = paper(actual, density, Offset.Zero, logical)
                    assertEquals(before + if (height == 65) 1L else 0L, BackgroundTileDiagnostics.fallbackCount)
                    if (height == 64) {
                        assertSamples(image, density, listOf(Sample(8, 32, red), Sample(9, 32, blue)))
                    } else {
                        assertSamples(image, density, listOf(Sample(9, 32, red), Sample(120, 32, blue)))
                        val diagnostic = assertNotNull(BackgroundTileDiagnostics.lastFallback)
                        assertEquals(BackgroundTileLimitDiagnostic(64f, 65f, 4096), diagnostic)
                    }
                }
            }
        }
    }

    /** 此额外预算控制来自冻结background_tiles:9,64–89的合同，未冒充r1的30组新动态输入。 */
    private fun budgetEntries(): Map<String, ByteArray> = entries().toMutableMap().apply {
        val path = "OPS/chapter0.xhtml"
        put(path, getValue(path).decodeToString().replace("</style>",
            "body{background-size:2px 1px;background-repeat:repeat;background-position:0 0}</style>").encodeToByteArray())
    }

    private fun withPages(index: Int, test: (EpubChapter, ReaderPage, ReaderPage) -> Unit) =
        withEpubBook(entries()) { decorated -> withEpubBook(entries(gradients = false)) { plain ->
            test(decorated.loadChapter(index), page(decorated, index), page(plain, index))
        } }

    private fun page(book: EpubBook, index: Int, size: IntSize = viewport): ReaderPage {
        val chapter = book.loadChapter(index)
        val root = prepareChapterStyles(chapter, loadResource = book::readResource).root
        return paginateChapterWithImageMetadata(chapter, root, size.width, size.height, measurer,
            trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication).single()
    }

    private fun assertSource(chapter: EpubChapter, actual: ReaderPage, plain: ReaderPage) {
        assertEquals(plain.sourceText, actual.sourceText)
        assertEquals(plain.firstOffset to plain.endOffset, actual.firstOffset to actual.endOffset)
        assertEquals(plain.firstCfi to plain.endCfi, actual.firstCfi to actual.endCfi)
        val lines = actual.lines + actual.tableLines
        val control = plain.lines + plain.tableLines
        assertEquals(control.map { it.rect to it.baseline }, lines.map { it.rect to it.baseline })
        assertEquals(control.map { it.sourceRuns }, lines.map { it.sourceRuns })
        val cfi = ChapterCfiIndex(chapter)
        assertNotNull(cfi.resolve(assertNotNull(actual.firstCfi)))
        assertNotNull(cfi.resolve(assertNotNull(actual.endCfi)))
        assertHit(chapter, actual)
        assertSame(actual.authorPageGradient, actual.withImages(actual.images).authorPageGradient)
    }

    private fun assertHit(chapter: EpubChapter, page: ReaderPage) {
        val line = (page.lines + page.tableLines).first { it.sourceRuns.isNotEmpty() }
        val run = line.sourceRuns.first()
        val rect = line.textLayout.getBoundingBox(run.layoutStart).translate(line.layoutOrigin).intersect(line.rect)
        assertTrue(!rect.isEmpty)
        val index = ChapterCfiIndex(chapter)
        val hit = assertNotNull(page.hitTest(rect.center, index))
        assertEquals(DocumentPoint(run.domPath, run.domStart), hit.point)
        assertEquals(run.firstOffset, hit.offset)
        assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
    }

    private fun paper(page: ReaderPage, density: Int, inset: Offset = Offset(7f, 13f), logical: IntSize = paperSize): BufferedImage =
        raster(logical, density) {
            drawPaperPage(page, 0f, inset * density.toFloat(), prepareReaderPagePaint(page, palette))
        }

    /** 默认层只画一张整纸，绕过平铺逻辑，独立提供物理缩放与完整纸面范围。 */
    private fun legacyDefault(page: ReaderPage, density: Int): BufferedImage = raster(paperSize, density) {
        drawRect(Color.White)
        scale(density.toFloat(), pivot = Offset.Zero) {
            val rect = Rect(0f, 0f, paperSize.width.toFloat(), paperSize.height.toFloat())
            val paint = assertNotNull(assertNotNull(page.authorPageGradient).gradient.prepareTile(rect))
            paint()
        }
    }

    private fun raster(logical: IntSize, density: Int, draw: DrawScope.() -> Unit): BufferedImage =
        Surface.makeRasterN32Premul(logical.width * density, logical.height * density).use { surface ->
            CanvasDrawScope().draw(Density(density.toFloat()), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(logical.width.toFloat() * density, logical.height.toFloat() * density), block = draw)
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }

    private fun assertSamples(image: BufferedImage, density: Int, samples: List<Sample>, origin: Offset = Offset.Zero) {
        for (sample in samples) {
            val x = ((origin.x + sample.x) * density).toInt() + density / 2
            val y = ((origin.y + sample.y) * density).toInt() + density / 2
            assertEquals(sample.color, image.getRGB(x, y), "DPR=$density CSS($origin)+(${sample.x},${sample.y})")
        }
    }

    private fun assertPixels(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width to expected.height, actual.width to actual.height)
        val first = expected.getRGB(0, 0, expected.width, expected.height, null, 0, expected.width)
        val second = actual.getRGB(0, 0, actual.width, actual.height, null, 0, actual.width)
        assertTrue(first.contentEquals(second), "隐式与显式默认层的全部物理像素应一致")
    }

    private data class Sample(val x: Int, val y: Int, val color: Int)
    private data class ChapterSpec(val id: String, val style: String, val body: String)
    private val red = 0xffff0000.toInt()
    private val blue = 0xff0000ff.toInt()
    private val white = 0xffffffff.toInt()
    private val lime = 0xff00ff00.toInt()
    private val black = 0xff000000.toInt()
    private val gradient = "linear-gradient(90deg,red 0%,red 50%,blue 50%,blue 100%)"
    private val cellGradient = "linear-gradient(90deg,lime 0%,lime 50%,black 50%,black 100%)"
    private val baseCss = "body{margin:0;padding:0;color:transparent;font-size:16px;line-height:24px}p{margin:0}"
    private val defaultGradients = listOf(
        gradient,
        "radial-gradient(circle at center,red 0%,blue 100%)",
        // 来自阶段84既有正式ZIP的OPS/gradient.xhtml；这里只复用原声明，不冒充该ZIP或新Flutter oracle。
        "linear-gradient(90deg, red 0px, red 20px, blue 20px, blue 100%)",
    )

    // 以 Chrome 对照每个重复轴的起点，采样点避开渐变交界。
    private val bodySamples = listOf(
        listOf(Sample(2, 2, red), Sample(200, 100, blue), Sample(388, 842, blue)),
        listOf(Sample(2, 2, white), Sample(10, 15, red), Sample(32, 15, blue), Sample(40, 15, white), Sample(10, 32, white)),
        listOf(Sample(2, 2, blue), Sample(10, 2, red), Sample(24, 842, blue)),
        listOf(Sample(2, 15, blue), Sample(10, 15, red), Sample(24, 15, blue), Sample(2, 2, white), Sample(2, 32, white)),
        listOf(Sample(10, 2, red), Sample(32, 2, blue), Sample(10, 842, red), Sample(2, 15, white), Sample(40, 15, white)),
        listOf(Sample(240, 2, red), Sample(350, 842, blue), Sample(232, 100, white)),
        listOf(Sample(10, 500, red), Sample(250, 500, blue), Sample(10, 400, white), Sample(10, 700, white)),
        listOf(Sample(2, 2, white), Sample(95, 625, red), Sample(115, 625, blue), Sample(125, 625, white), Sample(95, 645, white)),
    )
    private val blockSamples = listOf(
        listOf(Sample(9, 12, red), Sample(22, 12, blue), Sample(2, 12, white), Sample(9, 2, white), Sample(9, 32, white)),
        listOf(Sample(2, 12, blue), Sample(9, 12, red), Sample(17, 12, blue), Sample(2, 2, white), Sample(2, 32, white)),
        listOf(Sample(9, 2, red), Sample(22, 52, blue), Sample(9, 32, red), Sample(2, 12, white)),
        listOf(Sample(2, 2, blue), Sample(9, 32, red), Sample(17, 52, blue)),
        listOf(Sample(62, 4, red), Sample(90, 54, blue), Sample(2, 12, white)),
    )

    private fun chapterSpecs(): List<ChapterSpec> {
        val styles = listOf(
            "default" to "",
            "no-repeat" to "background-size:30px 20px;background-repeat:no-repeat;background-position:7px 9px",
            "repeat" to "background-size:30px 20px;background-repeat:repeat;background-position:7px 9px",
            "repeat-x" to "background-size:30px 20px;background-repeat:repeat-x;background-position:7px 9px",
            "repeat-y" to "background-size:30px 20px;background-repeat:repeat-y;background-position:7px 9px",
            "single-width" to "background-size:40% auto;background-repeat:no-repeat;background-position:right bottom",
            "single-height" to "background-size:auto 25%;background-repeat:no-repeat;background-position:25% 75%",
            "percent-position" to "background-size:30px 20px;background-repeat:no-repeat;background-position:25% 75%",
            "explicit-default" to "background-size:auto;background-repeat:repeat;background-position:0% 0%",
        )
        val bodies = styles.map { (id, style) -> ChapterSpec(id,
            "html{height:100%}body{background-color:white;background-image:$gradient;$style}", "<p id='source'>ABCD</p>") }
        val blocks = "body{background:white}.box{margin:0;padding:0;border:0;width:100px;height:60px;background-image:$gradient;" +
            "background-size:20px 20px;background-position:6px 8px}.n{background-repeat:no-repeat}.x{background-repeat:repeat-x}" +
            ".y{background-repeat:repeat-y}.r{background-repeat:repeat}.w{background-size:40% auto;background-repeat:no-repeat;background-position:right bottom}"
        val blockBody = listOf("n", "x", "y", "r", "w").joinToString("") { "<div class='box $it' id='source-$it'>ABCD</div>" }
        val table = "body{background:white}table{margin:0;padding:0;border:0;border-spacing:0;border-collapse:collapse;table-layout:fixed;width:200px}" +
            "td{margin:0;padding:0;border:0;width:100px;height:60px}.row{background-image:$gradient;background-size:30px 20px;background-repeat:no-repeat;background-position:7px 9px}" +
            ".cell{background-image:$cellGradient;background-size:20px 20px;background-repeat:no-repeat;background-position:right bottom}"
        return bodies + listOf(ChapterSpec("blocks", blocks, blockBody),
            ChapterSpec("table", table, "<table id='source'><tr class='row'><td>AB</td><td class='cell'>CD</td></tr></table>"))
    }

    /** 与仓外prepare-inputs.py相同的条目原文；ZIP容器由真实withEpubBook生成。 */
    private fun entries(gradients: Boolean = true, defaultGradient: String = gradient): Map<String, ByteArray> = buildMap {
        val chapters = chapterSpecs()
        put("mimetype", "application/epub+zip".encodeToByteArray())
        put("META-INF/container.xml", "<container xmlns=\"urn:oasis:names:tc:opendocument:xmlns:container\" version=\"1.0\"><rootfiles><rootfile full-path=\"OPS/book.opf\" media-type=\"application/oebps-package+xml\"/></rootfiles></container>".encodeToByteArray())
        val manifest = chapters.indices.joinToString("") { "<item id=\"c$it\" href=\"chapter$it.xhtml\" media-type=\"application/xhtml+xml\"/>" }
        val spine = chapters.indices.joinToString("") { "<itemref idref=\"c$it\"/>" }
        put("OPS/book.opf", ("<package xmlns=\"http://www.idpf.org/2007/opf\" version=\"3.0\" unique-identifier=\"id\"><metadata xmlns:dc=\"http://purl.org/dc/elements/1.1/\"><dc:identifier id=\"id\">stage88-gradient-layer</dc:identifier><dc:title>阶段88单层渐变</dc:title><dc:language>zh-CN</dc:language><meta property=\"dcterms:modified\">2026-12-12T00:00:00Z</meta></metadata><manifest>" + manifest +
            "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/></manifest><spine>" + spine + "</spine></package>").encodeToByteArray())
        put("OPS/nav.xhtml", "<html xmlns=\"http://www.w3.org/1999/xhtml\" xmlns:epub=\"http://www.idpf.org/2007/ops\"><head><title>TOC</title></head><body><nav epub:type=\"toc\"><ol><li><a href=\"chapter0.xhtml\">ABCD</a></li></ol></nav></body></html>".encodeToByteArray())
        chapters.forEachIndexed { index, spec ->
            val style = if (gradients) spec.style.replace(gradient, defaultGradient)
                else spec.style.replace(gradient, "none").replace(cellGradient, "none")
            put("OPS/chapter$index.xhtml", ("<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>" + spec.id + "</title><style>" + baseCss + style + "</style></head><body>" + spec.body + "</body></html>").encodeToByteArray())
        }
    }
}
