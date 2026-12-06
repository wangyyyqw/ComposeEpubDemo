package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

class ComplexBackgroundImagePaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val tile = Surface.makeRasterN32Premul(8, 8).use { surface ->
        surface.canvas.clear(Color.Red.toArgb())
        surface.makeImageSnapshot().toComposeImageBitmap()
    }
    private val imageCss = "background-image:url(tile.png);background-repeat:no-repeat;" +
        "background-size:16px 16px;background-position:right bottom;"

    @Test
    fun `表格单元格和上下caption消费背景图尺寸定位且不改变CFI`() {
        for (side in listOf("top", "bottom")) {
            val body = "<table><caption>说明</caption><tr><td>甲</td><td>乙</td></tr></table><p>尾文</p>"
            val css = "td{height:60px;$imageCss} caption{height:40px;caption-side:$side;$imageCss}"
            val pages = pages(body, css)
            assertGeometryEquals(pages(body, css, bitmap = null), pages)
            val page = pages.single()
            val backgrounds = page.backgrounds.filter { it.image != null }
            assertEquals(3, backgrounds.size)
            val painted = paint(page)
            for (background in backgrounds) {
                assertSame(tile, background.image?.bitmap)
                assertEquals(Color.Red.toArgb(), painted.getRGB(
                    (background.rect.right - 4f).toInt(), (background.rect.bottom - 4f).toInt(),
                ))
                assertEquals(Color.White.toArgb(), painted.getRGB(
                    (background.rect.left + 4f).toInt(), (background.rect.bottom - 4f).toInt(),
                ))
            }
        }
    }

    @Test
    fun `跨页表格的重复表头行和跨行单元格保留背景图`() {
        val body = "<table><thead><tr><th>表头</th><th>标题</th></tr></thead><tbody>" +
            "<tr><td rowspan='4' class='span'>合并</td><td>第一行</td></tr>" +
            (2..4).joinToString("") { "<tr><td>第${it}行</td></tr>" } + "</tbody></table>"
        val css = "th{height:24px} td{height:48px} thead tr,.span{background-image:url(tile.png)}"
        val pages = pages(body, css, height = 124)
        assertTrue(pages.size > 1)
        assertGeometryEquals(pages(body, css, bitmap = null, height = 124), pages)
        for (page in pages) {
            val backgrounds = page.backgrounds.filter { it.image != null }
            assertEquals(2, backgrounds.size)
            for (background in backgrounds) {
                assertSame(tile, background.image?.bitmap)
                assertEquals(Color.Red.toArgb(), paint(page).getRGB(
                    (background.rect.right - 4f).toInt(), (background.rect.bottom - 4f).toInt(),
                ))
            }
        }
        assertEquals(1, pages.joinToString("") { it.sourceText }.windowed(2).count { it == "表头" })
    }

    @Test
    fun `横向及纵向Flex子项消费背景图`() {
        for (direction in listOf("row", "column")) {
            val body = "<div class='flex'><div>甲</div><div>乙</div></div><p>尾文</p>"
            val css = ".flex{display:flex;flex-direction:$direction} " +
                ".flex>div{width:100px;height:60px;$imageCss}"
            val pages = pages(body, css)
            assertGeometryEquals(pages(body, css, bitmap = null), pages)
            val backgrounds = pages.single().backgrounds.filter { it.image != null }
            assertEquals(2, backgrounds.size)
            for (background in backgrounds) {
                assertSame(tile, background.image?.bitmap)
                assertEquals(Color.Red.toArgb(), paint(pages.single()).getRGB(
                    (background.rect.right - 4f).toInt(), (background.rect.bottom - 4f).toInt(),
                ))
            }
        }
    }

    @Test
    fun `多栏段落背景图跟随每列片段且保留原文`() {
        val text = "多栏背景图保留每一列的正文和原文位置。".repeat(18)
        val body = "<div class='columns'><p>$text</p></div>"
        val css = ".columns{column-count:2;column-gap:20px} .columns p{background-image:url(tile.png)}"
        val pages = pages(body, css, height = 140)
        assertGeometryEquals(pages(body, css, bitmap = null, height = 140), pages)
        assertTrue(pages.size > 1)
        for (page in pages) {
            val backgrounds = page.backgrounds.filter { it.image != null }
            assertEquals(2, backgrounds.size)
            assertTrue(backgrounds[0].rect.right < backgrounds[1].rect.left)
            for (background in backgrounds) {
                assertEquals(Color.Red.toArgb(), paint(page).getRGB(
                    (background.rect.right - 4f).toInt(), (background.rect.bottom - 4f).toInt(),
                ))
            }
        }
        assertEquals(text, pages.joinToString("") { it.sourceText })
    }

    @Test
    fun `章节CSS的非零重复定位覆盖跨页多栏边缘且不改变正文行框和CFI`() {
        val text = "多栏背景图保留每一列的正文和原文位置。".repeat(18)
        val body = "<div class='columns'><p>$text</p></div>"
        val css = ".columns{column-count:2;column-gap:20px} .columns p{" +
            "background-image:url(tile.png);background-size:24px 24px;background-position:6px 10px}"
        val pages = pages(body, css, height = 140)
        assertGeometryEquals(pages(body, css, bitmap = null, height = 140), pages)
        assertTrue(pages.size > 1)
        assertEquals(text, pages.joinToString("") { it.sourceText })
        for (page in pages) {
            val backgrounds = page.backgrounds.filter { it.image != null }
            assertEquals(2, backgrounds.size)
            val painted = paint(page)
            for (background in backgrounds) {
                for (x in listOf(background.rect.left + 1f, background.rect.right - 1f)) {
                    for (y in listOf(background.rect.top + 1f, background.rect.bottom - 1f)) {
                        assertEquals(Color.Red.toArgb(), painted.getRGB(x.toInt(), y.toInt()))
                    }
                }
            }
        }
    }

    @Test
    fun `隐藏与emptyCells隐藏的格不产生背景图`() {
        val body = "<table><tr><td style='visibility:hidden'>隐</td><td></td><td>显</td></tr></table>"
        val css = "table{border-collapse:separate;empty-cells:hide} td{height:60px;$imageCss}"
        val page = pages(body, css).single()
        val background = page.backgrounds.single { it.image != null }
        assertTrue(background.rect.left >= 150f)
        assertEquals(Color.White.toArgb(), paint(page).getRGB(10, 50))
        assertEquals(Color.White.toArgb(), paint(page).getRGB(90, 50))
    }

    @Test
    fun `背景图加载失败回退底色且没有正文图片占位`() {
        val body = "<table><tr><td>甲</td></tr></table>"
        val css = "td{height:60px;background-color:#00ff00;$imageCss}"
        val page = pages(body, css, bitmap = null).single()
        assertTrue(page.backgrounds.none { it.image != null })
        assertTrue(page.images.isEmpty())
        assertEquals(Color.Green.toArgb(), paint(page).getRGB(230, 50))
    }

    @Test
    fun `画廊帧内部的表格也消费同一章节背景图资源`() {
        val body = "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'>" +
            "<table><tr><td>帧正文</td></tr></table></div></div>"
        val page = pages(body, "td{height:60px;background-image:url(tile.png)}").single()
        val frame = page.galleries.single().frames.single().pages.single()
        assertSame(tile, frame.backgrounds.single { it.image != null }.image?.bitmap)
        assertEquals(Color.Red.toArgb(), paint(frame).getRGB(230, 50))
        assertEquals("帧正文", frame.sourceText)
    }

    @Test
    fun `合法EPUB的包内背景图真实解码后降级且正文分页和CFI不变`() {
        val text = "预算背景正文"
        withEpubBook(budgetBookEntries(text)) { book ->
            val chapter = book.loadChapter(0)
            val control = chapter.copy(styleSheets = chapter.styleSheets +
                EpubStyleSheet(chapter.path, ".box{background-image:none}"))
            val reference = paginateChapter(control, styleChapter(control, book::readResource), 240, 320,
                measurer, trimTextEdges = false)
            val lookups = mutableListOf<String>()
            val pages = paginateChapter(chapter, styleChapter(chapter, book::readResource), 240, 320,
                measurer, trimTextEdges = false, imageFor = { path ->
                    lookups += path
                    Image.makeFromEncoded(assertNotNull(book.readResource(path))).toComposeImageBitmap()
                })
            assertGeometryEquals(reference, pages)
            assertTrue(reference.all { it.backgrounds.none { background -> background.image != null } })
            assertEquals(text + "尾文", pages.joinToString("") { it.sourceText })
            assertEquals(listOf("OPS/images/tile.png"), lookups)
            val page = pages.single()
            assertTrue(page.images.isEmpty())
            val background = page.backgrounds.single()
            assertEquals(Rect(0f, 0f, 128f, 65f), background.rect)
            val bitmap = assertNotNull(background.image).bitmap
            assertEquals(2, bitmap.width)
            assertEquals(1, bitmap.height)
            val cfi = ChapterCfiIndex(chapter)
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            val before = BackgroundTileDiagnostics.fallbackCount
            val painted = paint(page)
            assertEquals(before + 1, BackgroundTileDiagnostics.fallbackCount)
            assertEquals(BackgroundTileLimitDiagnostic(64f, 65f, 4096), BackgroundTileDiagnostics.lastFallback)
            assertEquals(Color.Red.toArgb(), painted.getRGB(9, 32))
            assertEquals(Color.Blue.toArgb(), painted.getRGB(120, 32))
            assertEquals(Color.White.toArgb(), painted.getRGB(128, 32))
        }
    }

    private fun budgetBookEntries(text: String): Map<String, ByteArray> = buildMap {
        put("mimetype", "application/epub+zip".encodeToByteArray())
        put("META-INF/container.xml", ("<container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'>" +
            "<rootfiles><rootfile full-path='OPS/book.opf' media-type='application/oebps-package+xml'/>" +
            "</rootfiles></container>").encodeToByteArray())
        put("OPS/book.opf", ("<package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='book-id'>" +
            "<metadata xmlns:dc='http://purl.org/dc/elements/1.1/'>" +
            "<dc:identifier id='book-id'>urn:uuid:2764f70d-6020-4b3a-aea8-0780cf77a5f8</dc:identifier>" +
            "<dc:title>瓦片预算回归</dc:title><dc:language>zh-CN</dc:language>" +
            "<meta property='dcterms:modified'>2026-12-06T00:00:00Z</meta></metadata><manifest>" +
            "<item id='chapter' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='style' href='styles/background.css' media-type='text/css'/>" +
            "<item id='tile' href='images/tile.png' media-type='image/png'/>" +
            "<item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>" +
            "</manifest><spine><itemref idref='chapter'/></spine></package>").encodeToByteArray())
        put("OPS/chapter.xhtml", ("<html xmlns='http://www.w3.org/1999/xhtml' xml:lang='zh-CN' lang='zh-CN'>" +
            "<head><title>正文</title><link rel='stylesheet' type='text/css' href='styles/background.css'/></head>" +
            "<body><p class='box'>$text</p><p>尾文</p></body></html>").encodeToByteArray())
        put("OPS/nav.xhtml", ("<html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops' " +
            "xml:lang='zh-CN' lang='zh-CN'><head><title>目录</title></head><body><nav epub:type='toc'>" +
            "<h1>目录</h1><ol><li><a href='chapter.xhtml'>正文</a></li></ol></nav></body></html>").encodeToByteArray())
        put("OPS/styles/background.css", ("html,body,p{margin:0;padding:0}" +
            "body{font-size:18px;line-height:24px;color:transparent}" +
            ".box{width:128px;height:65px;background-image:url(../images/tile.png);" +
            "background-size:2px 1px;background-repeat:repeat}").encodeToByteArray())
        put("OPS/images/tile.png", budgetPngBytes())
    }

    private fun budgetPngBytes(): ByteArray {
        val image = BufferedImage(2, 1, BufferedImage.TYPE_INT_ARGB)
        image.setRGB(0, 0, Color.Red.toArgb())
        image.setRGB(1, 0, Color.Blue.toArgb())
        return ByteArrayOutputStream().use { output ->
            check(ImageIO.write(image, "png", output))
            output.toByteArray()
        }
    }

    private fun pages(body: String, css: String, bitmap: ImageBitmap? = tile, height: Int = 320): List<ReaderPage> {
        val baseCss = "html,body,p,div,table,caption,tr,td,th{margin:0;padding:0;} " +
            "body{font-size:18px;line-height:24px;color:transparent} " +
            "table{width:240px;border-spacing:0;table-layout:fixed}"
        var result = emptyList<ReaderPage>()
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapter(chapter, styleChapter(chapter), 240, height, measurer,
                trimTextEdges = false, imageFor = { bitmap })
            val cfi = ChapterCfiIndex(chapter)
            for (page in result) {
                assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            }
        }
        return result
    }

    private fun assertGeometryEquals(expected: List<ReaderPage>, actual: List<ReaderPage>) {
        assertEquals(expected.size, actual.size)
        for ((before, after) in expected.zip(actual)) {
            assertEquals(before.sourceText, after.sourceText)
            assertEquals(before.firstCfi, after.firstCfi)
            assertEquals(before.endCfi, after.endCfi)
            assertEquals(before.lines.map { it.rect }, after.lines.map { it.rect })
            assertEquals(before.tableLines.map { it.rect }, after.tableLines.map { it.rect })
        }
    }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(Color.White)
                drawReaderPage(page, null)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }
}
