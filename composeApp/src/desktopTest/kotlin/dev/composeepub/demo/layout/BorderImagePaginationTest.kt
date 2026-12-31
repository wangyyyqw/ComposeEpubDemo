package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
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
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/** 从正式 CSS、分页、资源查找一路验证九宫格边图的实际像素。 */
class BorderImagePaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `固定宽图框保留声明的内容宽和四边厚度且仅剩余空间为正时居中`() {
        fun frame(width: Int) = pages(
            "#frame { width:${width}px; height:80px; margin:auto; border:30px solid transparent; " +
                "border-image:url(images/frame.png) 25% stretch; }",
            element("div", "frame"),
        ).single().borders.single { it.borderImage != null }.rect

        val narrow = frame(200)
        assertEquals(0f, narrow.left)
        assertEquals(260f, narrow.right)
        assertEquals(140f, narrow.height)
        assertEquals(360f, frame(300).width)
        val wide = frame(140)
        assertEquals(20f, wide.left)
        assertEquals(140f, wide.height)
    }

    @Test
    fun `九宫格四角取对应象限四边repeat且不向框外泄漏`() {
        val page = pages(
            "#frame { width:160px; height:160px; border:20px solid transparent; " +
                "border-image:url(images/frame.png) 25% repeat; }",
            element("div", "frame"),
        ).single()
        val border = assertNotNull(page.borders.singleOrNull { it.borderImage != null })
        assertEquals(200f, border.rect.width)
        assertEquals(200f, border.rect.height)

        val pixels = paint(page)
        assertColor(pixels, 5, 5, Color.Red)
        assertColor(pixels, 195, 5, Color.Green)
        assertColor(pixels, 5, 195, Color.Blue)
        assertColor(pixels, 195, 195, Color.Yellow)
        // 25% 切割后源上边为 20×10；repeat 后每 40px 瓦片由 20px 红和 20px 绿组成。
        assertColor(pixels, 30, 10, Color.Red)
        assertColor(pixels, 50, 10, Color.Green)
        assertColor(pixels, 70, 10, Color.Red)
        assertColor(pixels, 100, 100, Color.White)
        assertColor(pixels, 220, 220, Color.White)
    }

    @Test
    fun `fill 补中间区域且仍不越过边框盒`() {
        val page = pages(
            "#frame { width:160px; height:160px; border:20px solid transparent; " +
                "border-image:url(images/frame.png) 25% fill repeat; }",
            element("div", "frame"),
        ).single()
        val pixels = paint(page)
        assertNotEquals(Color.White.toArgb(), pixels.getRGB(100, 100))
        assertColor(pixels, 220, 220, Color.White)
    }

    @Test
    fun `跨页默认clone每页绘制完整九宫格`() {
        val pages = pages(
            "#frame { border:10px solid transparent; " +
                "border-image:url(images/frame.png) 25% repeat; } p { margin:0; line-height:20px }",
            element("div", "frame", *Array(12) { paragraph("L$it") }),
            height = 100,
        )
        assertTrue(pages.size > 1)
        assertTrue(pages.all { page -> page.borders.any { it.borderImage != null && it.clone } })
        for (page in pages) {
            assertColor(paint(page), 2, 2, Color.Red)
        }
    }

    @Test
    fun `显式slice跨页不绘制半个九宫格也不回退普通边框`() {
        val pages = pages(
            "#frame { box-decoration-break:slice; border:10px solid transparent; " +
                "border-image:url(images/frame.png) 25% repeat; } p { margin:0; line-height:20px }",
            element("div", "frame", *Array(12) { paragraph("L$it") }),
            height = 100,
        )
        assertTrue(pages.size > 1)
        assertTrue(pages.all { page -> page.borders.any { it.borderImage != null } })
        for (page in pages) {
            assertColor(paint(page), 2, 2, Color.White)
        }
    }

    @Test
    fun `边图不改变原文分页与CFI几何`() {
        val withImage = pages(
            "#frame { border:20px solid transparent; border-image:url(images/frame.png) 25% repeat; }",
            element("div", "frame", paragraph("甲乙丙丁戊己")),
        )
        val withoutImage = pages(
            "#frame { border:20px solid transparent; }",
            element("div", "frame", paragraph("甲乙丙丁戊己")),
        )
        assertEquals(withoutImage.map { it.sourceText }, withImage.map { it.sourceText })
        assertEquals(withoutImage.map { it.firstOffset to it.endOffset }, withImage.map { it.firstOffset to it.endOffset })
        assertEquals(
            withoutImage.flatMap { it.lines }.map { it.rect to it.firstCfi to it.endCfi },
            withImage.flatMap { it.lines }.map { it.rect to it.firstCfi to it.endCfi },
        )
        val index = ChapterCfiIndex(chapterFor(
            "#frame { border:20px solid transparent; border-image:url(images/frame.png) 25% repeat; }",
            element("div", "frame", paragraph("甲乙丙丁戊己")),
        ))
        for (line in withImage.flatMap { it.lines }) {
            assertNotNull(index.resolve(assertNotNull(line.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(line.endCfi)))
        }
    }

    @Test
    fun `图片缺失时保持透明且不画普通边框`() {
        val page = pages(
            "#frame { width:120px; height:80px; border:10px solid red; " +
                "border-image:url(images/missing.png) 25% repeat; }",
            element("div", "frame"),
            image = { null },
        ).single()
        assertNotNull(page.borders.singleOrNull { it.borderImage != null })
        assertColor(paint(page), 5, 5, Color.White)
    }

    @Test
    fun `EPUB边图特殊文件名经资源入口真实解码且原文CFI和几何不变`() {
        for ((encoded, filename, color) in listOf(
            Triple("Frame%2520.PNG", "Frame%20.PNG", Color.Red),
            Triple("Frame%23.PNG", "Frame#.PNG", Color.Green),
            // 实际文件名含 ? 的条目为非合规 EPUB 兼容输入，不作全面合规认证。
            Triple("Frame%3F.PNG", "Frame?.PNG", Color.Blue),
        )) {
            val entries = encodedBorderBookEntries(encoded, filename, color)
            withEpubBook(entries) { book ->
                val chapter = book.loadChapter(0)
                val control = chapter.copy(styleSheets = chapter.styleSheets +
                    EpubStyleSheet(chapter.path, "#frame{border-image:none}"))
                val reference = paginateChapter(control, styleChapter(control, book::readResource), 240, 320,
                    measurer, trimTextEdges = false)
                assertTrue(reference.single().borders.none { it.borderImage != null })
                val lookups = mutableListOf<String>()
                var decoded: ImageBitmap? = null
                val pages = paginateChapter(chapter, styleChapter(chapter, book::readResource), 240, 320,
                    measurer, trimTextEdges = false, imageFor = { path ->
                        lookups += path
                        val bytes = assertNotNull(book.readResource(path), path)
                        assertContentEquals(entries.getValue("OPS/images/$filename"), bytes)
                        Image.makeFromEncoded(bytes).toComposeImageBitmap().also { decoded = it }
                    })
                assertEquals(listOf("OPS/images/$filename"), lookups)
                assertEquals("边图正文尾文", pages.joinToString("") { it.sourceText })
                assertEquals(reference.map { it.firstCfi to it.endCfi }, pages.map { it.firstCfi to it.endCfi })
                assertEquals(reference.flatMap { it.lines }.map { it.rect to it.firstCfi to it.endCfi },
                    pages.flatMap { it.lines }.map { it.rect to it.firstCfi to it.endCfi })
                val page = pages.single()
                val bitmap = assertNotNull(assertNotNull(page.borders.single().borderImage).bitmap)
                assertSame(decoded, bitmap)
                assertEquals(8 to 8, bitmap.width to bitmap.height)
                val pixels = paint(page)
                assertColor(pixels, 5, 5, color)
                assertColor(pixels, 100, 60, Color.White)
                val index = ChapterCfiIndex(chapter)
                for (cfi in listOf(page.firstCfi, page.endCfi)) assertNotNull(index.resolve(assertNotNull(cfi)))
            }
        }
    }

    private fun encodedBorderBookEntries(encoded: String, filename: String, color: Color): Map<String, ByteArray> = buildMap {
        put("mimetype", "application/epub+zip".encodeToByteArray())
        put("META-INF/container.xml", ("<container version='1.0' xmlns='urn:oasis:names:tc:opendocument:xmlns:container'>" +
            "<rootfiles><rootfile full-path='OPS/book.opf' media-type='application/oebps-package+xml'/>" +
            "</rootfiles></container>").encodeToByteArray())
        put("OPS/book.opf", ("<package xmlns='http://www.idpf.org/2007/opf' version='3.0' unique-identifier='book-id'>" +
            "<metadata xmlns:dc='http://purl.org/dc/elements/1.1/'>" +
            "<dc:identifier id='book-id'>urn:uuid:8b706bca-6711-4cd2-a14e-16234899b809</dc:identifier>" +
            "<dc:title>边图编码回归</dc:title><dc:language>zh-CN</dc:language>" +
            "<meta property='dcterms:modified'>2026-12-06T00:00:00Z</meta></metadata><manifest>" +
            "<item id='chapter' href='text/chapter.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='style' href='styles/border.css' media-type='text/css'/>" +
            "<item id='frame' href='images/$encoded' media-type='image/png'/>" +
            "<item id='nav' href='nav.xhtml' media-type='application/xhtml+xml' properties='nav'/>" +
            "</manifest><spine><itemref idref='chapter'/></spine></package>").encodeToByteArray())
        put("OPS/text/chapter.xhtml", ("<html xmlns='http://www.w3.org/1999/xhtml' xml:lang='zh-CN' lang='zh-CN'>" +
            "<head><title>边图正文</title><link rel='stylesheet' type='text/css' href='../styles/border.css'/></head>" +
            "<body><div id='frame'><p>边图正文</p></div><p>尾文</p></body></html>").encodeToByteArray())
        put("OPS/nav.xhtml", ("<html xmlns='http://www.w3.org/1999/xhtml' xmlns:epub='http://www.idpf.org/2007/ops' " +
            "xml:lang='zh-CN' lang='zh-CN'><head><title>目录</title></head><body><nav epub:type='toc'>" +
            "<h1>目录</h1><ol><li><a href='text/chapter.xhtml'>正文</a></li></ol></nav></body></html>").encodeToByteArray())
        put("OPS/styles/border.css", ("html,body,p{margin:0;padding:0}body{font-size:18px;line-height:24px}" +
            "#frame{width:160px;height:80px;border:20px solid transparent;" +
            "border-image:url('../images/$encoded?Version=AbC#Crop') 25% repeat}").encodeToByteArray())
        put("OPS/images/$filename", solidPng(color))
    }

    private fun solidPng(color: Color): ByteArray {
        val image = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 8) for (x in 0 until 8) image.setRGB(x, y, color.toArgb())
        return ByteArrayOutputStream().use { output ->
            check(ImageIO.write(image, "png", output))
            output.toByteArray()
        }
    }

    private fun pages(
        css: String,
        content: EpubNode,
        height: Int = 320,
        image: (String) -> ImageBitmap? = { if (it == "EPUB/images/frame.png") frameImage() else null },
    ): List<ReaderPage> {
        val chapter = chapterFor(css, content)
        return paginateChapter(
            chapter, styleChapter(chapter), 240, height, measurer,
            trimTextEdges = false, imageFor = image,
        )
    }

    private fun chapterFor(css: String, content: EpubNode): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        return EpubChapter(
            0, path,
            EpubElement("html", emptyMap(), listOf(EpubElement("body", mapOf("style" to "margin:0"), listOf(content)))),
            listOf(EpubStyleSheet("EPUB/style.css", css)),
        )
    }

    private fun element(tag: String, id: String?, vararg children: EpubNode): EpubElement =
        EpubElement(tag, id?.let { mapOf("id" to it) }.orEmpty(), children.toList())

    private fun paragraph(text: String): EpubElement = EpubElement("p", emptyMap(), listOf(EpubText(text)))

    private fun frameImage(): ImageBitmap =
        Surface.makeRasterN32Premul(40, 40).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(40f, 40f)) {
                drawRect(Color.Red, Offset.Zero, Size(20f, 20f))
                drawRect(Color.Green, Offset(20f, 0f), Size(20f, 20f))
                drawRect(Color.Blue, Offset(0f, 20f), Size(20f, 20f))
                drawRect(Color.Yellow, Offset(20f, 20f), Size(20f, 20f))
            }
            surface.makeImageSnapshot().toComposeImageBitmap()
        }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()),
            ) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { data ->
                    ImageIO.read(ByteArrayInputStream(data.bytes))
                }
            }
        }

    private fun assertColor(image: BufferedImage, x: Int, y: Int, expected: Color) {
        assertEquals(expected.toArgb(), image.getRGB(x, y), "pixel($x,$y)")
    }
}
