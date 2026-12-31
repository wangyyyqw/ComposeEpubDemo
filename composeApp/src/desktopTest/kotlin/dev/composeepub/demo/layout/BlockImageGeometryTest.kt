package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.DocumentRange
import dev.composeepub.demo.position.boundsForDocumentRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class BlockImageGeometryTest {
    @Test
    fun 纯图段落保留行高基线偏移和图片锚点() {
        fun row(offset: Int) = "<p style='text-align:center;line-height:26px'>" +
            "<img src='known.png' style='height:12px;vertical-align:${offset}px'/></p>"
        render(row(0) + row(-2) + "<p>后</p>") { chapter, pages, source ->
            val page = pages.single()
            val (first, second) = page.images
            assertEquals("后", source)
            assertEquals(source, page.sourceText)
            assertEquals(52f, page.lines.last().rect.top, .01f)
            assertEquals(28f, second.contentRect.top - first.contentRect.top, .01f)
            val index = ChapterCfiIndex(chapter)
            for (image in page.images) {
                assertEquals(Size(12f, 12f), image.contentRect.size)
                assertEquals(110f, image.contentRect.center.x, .01f)
                assertEquals(assertNotNull(image.cfi), page.hitTest(image.contentRect.center, index)?.cfi)
            }
        }
    }

    @Test
    fun 行内图片的边框和内距参与换行与底色但不放大画心() {
        val css = "width:80px;aspect-ratio:2;box-sizing:border-box;padding:4px;border:2px solid red;background:blue"
        val image = "<img src='known.png' style='$css'/>"
        render("<figure>$image$image$image</figure>") { chapter, pages, source ->
            val page = pages.single()
            val frames = page.borders.map { it.rect }
            assertEquals(source, page.sourceText)
            assertEquals(3, frames.size)
            assertEquals(listOf(30f, 110f, 70f), frames.map { it.left })
            assertTrue(frames[2].top >= frames[0].bottom)
            assertEquals(frames, page.backgrounds.filter { it.color == Color.Blue }.map { it.rect })
            val index = ChapterCfiIndex(chapter)
            for ((imageBox, frame) in page.images.zip(frames)) {
                assertEquals(Size(80f, 40f), frame.size)
                assertEquals(frame.deflate(6f), imageBox.contentRect)
                assertEquals(assertNotNull(imageBox.cfi), page.hitTest(imageBox.contentRect.center, index)?.cfi)
            }
        }
    }

    @Test
    fun 表格和行内盒里的图框只给画心加一次非对称内距() {
        val image = "<img src='known.png' style='width:30px;height:24px;padding:1px 3px 5px 7px;border:2px solid red'/>"
        for (body in listOf("<table><tr><td>前${image}后</td></tr></table>",
            "<p>前<span style='display:inline-block'>${image}</span>后</p>")) {
            render(body) { chapter, pages, _ ->
                val page = pages.single()
                val frame = page.borders.single().rect
                val item = page.images.single()
                assertEquals(Size(44f, 34f), frame.size)
                assertEquals(Size(30f, 24f), item.contentRect.size)
                assertEquals(9f, item.contentRect.left - frame.left, .01f)
                assertEquals(3f, item.contentRect.top - frame.top, .01f)
                assertEquals(item.cfi, page.hitTest(item.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
            }
        }
    }

    @Test
    fun 两组百分比行内图片分别居中且保留边距与独立命中() {
        val image = "<img src='known.png' style='width:20%;margin:3px'/>"
        val row = "<div style='text-align:center'>" + List(4) { image }.joinToString(" ") + "</div>"
        render(row + row) { chapter, pages, source ->
            val page = pages.single()
            assertEquals(8, page.images.size)
            assertEquals("", source)
            assertEquals(source, page.sourceText)
            val cfi = ChapterCfiIndex(chapter)
            val rows = page.images.chunked(4)
            for (images in rows) {
                val boxes = images.map { it.contentRect }
                assertEquals(1, boxes.map { it.top }.distinct().size)
                assertEquals(220f, boxes.first().left + boxes.last().right, 1f)
                assertTrue(boxes.zipWithNext().all { (a, b) -> b.left - a.right > 6f })
                for (item in images) {
                    assertEquals(44f, item.contentRect.width, .01f)
                    assertEquals(assertNotNull(item.cfi), page.hitTest(item.contentRect.center, cfi)?.cfi)
                }
            }
            assertTrue(rows.last().first().contentRect.top >= rows.first().first().contentRect.bottom + 6f)
        }
    }

    @Test
    fun 连续图片按可用宽度换行且块间单图仍独立() {
        val image = "<img src='known.png' style='width:40%;height:24px'/>"
        render("<div>$image$image$image<p>注</p>$image</div>") { _, pages, _ ->
            val images = pages.single().images
            assertEquals(4, images.size)
            assertEquals(images[0].rect.top, images[1].rect.top)
            assertTrue(images[2].rect.top >= images[0].rect.bottom)
            assertEquals(220f, images[3].rect.width)
        }
    }

    @Test
    fun `figure独立图片不产生字体行盒而caption直接接实际图片高度`() {
        render("<p>前</p><figure><img width='64' height='64' src='missing.png'/>" +
            "<figcaption>图注</figcaption></figure><p>后</p>") { chapter, pages, source ->
            val page = pages.single()
            val image = page.images.single()
            assertEquals(Size(220f, 64f), image.rect.size)
            assertEquals(Size(64f, 64f), image.contentRect.size)
            assertEquals(78f, image.contentRect.left, .01f)
            assertEquals(3, page.lines.size)
            assertFalse(page.lines.any { it.sourceRuns.isEmpty() })
            assertEquals(image.contentRect.bottom, page.lines[1].rect.top, .01f)
            assertEquals("前图注后", source)
            assertEquals(source, page.sourceText)
            val cfi = ChapterCfiIndex(chapter)
            assertNotNull(cfi.resolve(assertNotNull(image.cfi)))
            assertEquals(image.contentRect, assertNotNull(page.hitTest(image.contentRect.center, cfi)).rect)
            assertEquals(null, page.hitTest(Offset(image.contentRect.right + 5f, image.contentRect.center.y), cfi))
            val imagePath = assertNotNull(image.domPath)
            assertEquals(listOf(image.contentRect), page.boundsForDocumentRange(DocumentRange(
                DocumentPoint(imagePath, null), DocumentPoint(imagePath.dropLast(1) + (imagePath.last() + 1), null),
            )))
            assertTrue(page.withImages(page.images).images.single().contentRect == image.contentRect)
        }
    }

    @Test
    fun `全宽普通图片保持单框且不建立重复内容框`() {
        render("<figure><img width='220' height='20' src='missing.png'/><figcaption>注</figcaption></figure>") { _, pages, _ ->
            val image = pages.single().images.single()
            assertEquals(Size(220f, 20f), image.rect.size)
            assertEquals(image.rect, image.contentRect)
            assertEquals(null, image.drawRect)
        }
    }

    @Test
    fun `正文行内图片仍使用一个来源占位且不提升为独立图片块`() {
        render("<p>甲<img width='18' height='18' src='missing.png'/>乙</p>") { _, pages, source ->
            val page = pages.single()
            assertEquals("甲\uFFFC乙", source)
            assertEquals(source, page.sourceText)
            assertEquals(1, page.lines.size)
            assertEquals(Size(18f, 18f), page.images.single().rect.size)
            assertEquals(page.images.single().rect, page.images.single().contentRect)
        }
    }

    @Test
    fun 自动高度中间盒切断行内图和块图的百分比高度链() {
        val cases = listOf(
            "height:40%" to 40f,
            "height:calc(30% + 8px)" to 38f,
            "max-height:20%" to 20f,
            "min-height:60%" to 60f,
        )
        for (display in listOf("block", "inline")) {
            for ((height, expected) in cases) {
                val image = "<img src='known.png' style='display:$display;width:48px;$height'/>"
                for ((parent, side) in listOf("height:auto" to 48f, "min-height:50px" to 48f, "height:80%" to expected)) {
                    val body = "<section style='height:125px'><div style='$parent'>$image</div></section><p>尾</p>"
                    render(body) { _, pages, _ ->
                        val picture = pages.single().images.single()
                        assertEquals(48f, picture.contentRect.width, .01f, "$display $parent $height")
                        assertEquals(side, picture.contentRect.height, .01f, "$display $parent $height")
                        assertEquals(125f, pages.single().lines.last().rect.top, .01f)
                    }
                }
            }
        }
    }

    @Test
    fun `作者自动尺寸覆盖图片属性并按固有比例补边`() {
        for ((css, edge) in listOf("width:80px;height:auto" to 80f, "height:35px;width:auto" to 35f)) {
            render("<p>前<img src='known.png' width='150' height='110' style='$css'/>后</p>") { _, pages, _ ->
                assertEquals(Size(edge, edge), pages.single().images.single().contentRect.size, css)
            }
        }
    }

    @Test
    fun `图片固有比例优先于自动回退且显式比例按边框盒换算`() {
        val border = "box-sizing:border-box;padding:4px;border:2px solid"
        val cases = listOf(
            "width:80px;aspect-ratio:auto 2" to Size(80f, 80f),
            "width:80px;aspect-ratio:2 auto" to Size(80f, 80f),
            "width:80px;aspect-ratio:2;aspect-ratio:auto" to Size(80f, 80f),
            "width:80px;aspect-ratio:2;$border" to Size(68f, 28f),
            "height:36px;aspect-ratio:2;$border" to Size(60f, 24f),
            "width:80px;$border" to Size(68f, 68f),
            "aspect-ratio:2;max-height:30px" to Size(60f, 30f),
        )
        for ((css, expected) in cases) {
            render("<p>前<img src='known.png' style='$css'/>后</p>") { _, pages, _ ->
                assertEquals(expected, pages.single().images.single().contentRect.size, css)
            }
        }
        render("<p>前<img src='missing.png' style='width:80px;aspect-ratio:auto 2'/>后</p>") { _, pages, _ ->
            assertEquals(Size(80f, 40f), pages.single().images.single().contentRect.size)
        }
    }

    @Test
    fun `缺图及有固有尺寸图片均按正式aspectRatio补齐缺边而显式双边保持`() {
        val cases = listOf(
            "style='width:80px;aspect-ratio:2'" to Size(80f, 40f),
            "style='height:30px;aspect-ratio:2'" to Size(60f, 30f),
            "style='aspect-ratio:2'" to Size(220f, 110f),
            "width='80' height='30' style='aspect-ratio:2'" to Size(80f, 30f),
        )
        for ((attrs, expected) in cases) render("<figure><img src='missing.png' $attrs/>" +
            "<figcaption>注</figcaption></figure>") { _, pages, _ ->
            assertEquals(expected, pages.flatMap { it.images }.single().contentRect.size, attrs)
        }
        for ((attrs, expected) in cases) render("<figure><img src='known.png' $attrs/>" +
            "<figcaption>注</figcaption></figure>") { _, pages, _ ->
            val naturalExpected = if (attrs == "style='aspect-ratio:2'") Size(100f, 50f) else expected
            assertEquals(naturalExpected, pages.flatMap { it.images }.single().contentRect.size, attrs)
        }
    }

    @Test
    fun `缺图绘制使用实际内容框而不填满布局框的空白`() {
        for (name in listOf("missing.png", "known.png")) render("<figure><img width='64' height='64' src='$name'/>" +
            "<figcaption>注</figcaption></figure>") { _, pages, _ ->
            val page = pages.single()
            val image = page.images.single()
            val pixels = Surface.makeRasterN32Premul(220, 180).use { surface ->
                CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(220f, 180f)) {
                    drawRect(Color.White)
                    drawReaderPage(page)
                }
                surface.makeImageSnapshot().use { snapshot ->
                    checkNotNull(snapshot.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
                }
            }
            val content = image.contentRect.center
            assertTrue(pixels.getRGB(content.x.toInt(), content.y.toInt()) != -1)
            assertEquals(-1, pixels.getRGB((image.contentRect.right + 10f).toInt(), content.y.toInt()))
        }
    }

    @Test
    fun `独立图片按实际高度跨页且来源和图注连续`() {
        render("<p>一</p><p>二</p><p>三</p><p>四</p><figure>" +
            "<img width='80' height='120' src='missing.png'/><figcaption>图注</figcaption></figure><p>后</p>") { _, pages, source ->
            assertEquals(2, pages.size)
            assertTrue(pages.first().images.isEmpty())
            val image = pages[1].images.single()
            assertEquals(Size(220f, 120f), image.rect.size)
            assertEquals(Size(80f, 120f), image.contentRect.size)
            assertEquals(image.contentRect.bottom, pages[1].lines.first().rect.top, .01f)
            assertEquals("一二三四图注后", source)
            assertEquals(source, pages.joinToString("") { it.sourceText })
        }
    }

    @Test
    fun `图片相邻文字和硬换行保留原行内来源`() {
        for ((body, expected) in listOf(
            "<figure>前<img width='18' height='18' src='missing.png'/><figcaption>注</figcaption></figure>" to "前\uFFFC注",
            "<p><img width='18' height='18' src='missing.png'/><br/>后</p>" to "\uFFFC\n后",
        )) render(body) { _, pages, source ->
            assertEquals(expected, source)
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertEquals(Size(18f, 18f), pages.flatMap { it.images }.single().rect.size)
        }
    }

    @Test
    fun `小数段距内的块图按分片与背景层合成上下边缘`() {
        render("<figure style='margin-top:6.25px'><img width='64' height='64' src='known.png'/></figure>") { _, pages, _ ->
            val page = pages.single().withImages(pages.single().images)
            assertEquals(Rect(78f, 6.25f, 142f, 70.25f), page.images.single().contentRect)
            val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
            Surface.makeRasterN32Premul(660, 540).use { surface ->
                CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(660f, 540f)) {
                    drawRect(Color.White)
                    scale(3f, pivot = Offset.Zero) { drawReaderPage(page, paint) }
                }
                surface.makeImageSnapshot().use { snapshot ->
                    val png = checkNotNull(snapshot.encodeToData(EncodedImageFormat.PNG))
                    val pixels = png.use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
                    // 独立 Flutter 软件画布按切片、背景层、内容盒依次裁剪后绘制红色位图。
                    for (x in 234 until 426) {
                        assertEquals(0xFFFFFBFB.toInt(), pixels.getRGB(x, 18))
                        assertEquals(0xFFFF0000.toInt(), pixels.getRGB(x, 19))
                        assertEquals(0xFFFFAEAE.toInt(), pixels.getRGB(x, 210))
                        assertEquals(-1, pixels.getRGB(x, 211))
                    }
                }
            }
        }
    }

    private fun render(body: String, test: (EpubChapter, List<ReaderPage>, String) -> Unit) {
        val css = "html,body,p,figure,figcaption {margin:0;padding:0} " +
            "body {font-size:16px;line-height:27.2px} figure {text-align:center}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val platform = desktopReaderFontPlatform(ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("block-image-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes })
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapter(chapter, styled.root, 220, 180,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve, trimTextEdges = false) {
                    if (it.endsWith("known.png")) ImageBitmap(100, 100).also { image ->
                        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr,
                            androidx.compose.ui.graphics.Canvas(image), Size(100f, 100f)) { drawRect(Color.Red) }
                    } else null
                }
                test(chapter, pages, ChapterTextCoordinates(chapter, styled.root).text)
            } finally { lease.close(); fonts.close() }
        }
    }
}
