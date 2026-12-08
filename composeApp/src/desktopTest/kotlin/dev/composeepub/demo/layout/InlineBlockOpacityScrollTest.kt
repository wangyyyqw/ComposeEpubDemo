package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.*
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 只以正式 ZIP、合成 TTF、内存蓝图验证连续滚动的公共几何与画布。 */
class InlineBlockOpacityScrollTest {
    private val atom = "<p><span class='atom' style='opacity:%s'>甲A<img src='shared.png'/>甲</span></p>"

    @Test
    fun `普通原子组半透明不增加真实片高且原文CFI命中保留`() {
        render(atom.format(".5")) {
            val half = this
            render(atom.format("1")) { assertSameScroll(this, half) }
            assertTrue(scroll.extent < 180f)
            assertEquals(pages.single().paintGroups, scroll.segments.single().content.paintGroups)
        }
    }

    @Test
    fun `零透明度非空与空原子盒仍有相同布局和可命中CFI`() {
        for (body in listOf(atom, "<p><span class='atom' style='height:20px;opacity:%s'></span></p>")) {
            render(body.format("0")) {
                val hidden = this
                render(body.format("1")) { assertSameScroll(this, hidden) }
                val page = scroll.segments.single().content
                assertNotNull(page.hitTest(page.inlineBoxes.single().rect.center, ChapterCfiIndex(chapter)))
                for (night in listOf(false, true)) {
                    val pixels = raster("zero-$night", page, night)
                    val paper = if (night) 0xff000000.toInt() else -1
                    for (y in 0 until pixels.height) for (x in 0 until pixels.width) assertEquals(paper, pixels.getRGB(x, y))
                }
            }
        }
    }

    @Test
    fun `跨页原子透明度不改变55像素输入的章节总高接缝或滚动定位`() {
        val body = (0 until 8).joinToString("") { atom }
        render(body.replace("%s", "0.5"), height = 55) {
            val half = this
            assertEquals(8, pages.size)
            render(body.replace("%s", "1.0"), height = 55) { assertSameScroll(this, half) }
            for ((index, segment) in scroll.segments.withIndex()) {
                assertEquals(index, scroll.pageAtOffset(scroll.offsetOfPage(index)))
                assertTrue(segment.extent < 55f)
            }
        }
    }

    @Test
    fun `嵌套局部原子组不撑高且保持父子一次合成链`() {
        val body = "<p><span class='atom' style='opacity:%s;width:100px'>甲" +
            "<span class='atom' style='opacity:%s;width:35px;background:blue;border-color:blue'>A<img src='shared.png'/></span>甲</span></p>"
        render(body.format(".5", ".5")) {
            val half = this
            render(body.format("1", "1")) { assertSameScroll(this, half) }
            val page = scroll.segments.single().content
            assertEquals(page.paintGroups.first().id, page.paintGroups.last().parentId)
            assertTrue(scroll.extent < 180f)
        }
    }

    @Test
    fun `昼夜连续画布完整尺寸和整体半透明关系及平移均与不透明参照一致`() {
        render(atom.format(".5")) {
            val half = scroll.segments.single().content
            render(atom.format("1")) {
                val full = scroll.segments.single().content
                assertEquals(full.viewportHeight, half.viewportHeight, "不能只比较共同范围来隐藏多余占高")
                for (night in listOf(false, true)) {
                    val opaque = raster("opaque-$night", full, night)
                    val actual = raster("half-$night", half, night)
                    val moved = raster("shift-$night", half, night, Offset(11f, 9f))
                    val paper = if (night) 0 else 255
                    for (y in 0 until opaque.height) for (x in 0 until opaque.width) {
                        assertEquals(actual.getRGB(x, y), moved.getRGB(x + 11, y + 9))
                        for (shift in listOf(0, 8, 16)) {
                            val expected = (((opaque.getRGB(x, y) ushr shift) and 255) + paper) / 2.0
                            val value = (actual.getRGB(x, y) ushr shift) and 255
                            assertTrue(abs(value - expected) <= 2, "完整滚动画布像素($x,$y)通道$shift：$value／$expected")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `解除局部透明度回退后仍包含真实高盒和负边距越界`() {
        val body = "<p><span class='atom' style='opacity:%s;height:210px;margin-top:-20px'>甲</span></p>"
        render(body.format(".5")) {
            val half = this
            render(body.format("1")) { assertSameScroll(this, half) }
            val page = scroll.segments.single().content
            assertTrue(scroll.extent >= page.inlineBoxes.single().rect.bottom)
            assertTrue(scroll.extent > 180f)
        }
    }

    @Test
    fun `块级绘制效果按真实流高紧凑且固定页保留原视口`() {
        for (effect in listOf("opacity:.8", "opacity:.8;transform:translateY(170px)",
            "opacity:.8;filter:blur(3px)", "opacity:.8;clip-path:inset(1px)")) {
            render("<p style='$effect'>甲A甲</p>") {
                val actual = this
                render("<p>甲A甲</p>") { assertSameScroll(this, actual) }
                assertTrue(pages.single().paintGroups.isNotEmpty())
                assertEquals(16f, pages.single().lines.single().rect.bottom, .5f)
                assertEquals(pages.single().lines.single().rect.bottom, scroll.extent, .5f)
                assertTrue(scroll.extent < 180f)
                assertEquals(pages.single().paintGroups, scroll.segments.single().content.paintGroups)
            }
        }
        val clipped = "<p><span class='atom' style='opacity:%s;height:12px'>甲甲甲甲甲<img src='shared.png'/></span></p>"
        render(clipped.format(".5")) {
            val actual = this
            render(clipped.format("1")) { assertSameScroll(this, actual) }
            assertTrue(pages.single().paintGroups.any { it.contentClip != null })
            assertEquals(pages.single().flowExtent, scroll.extent, .5f)
            assertTrue(scroll.extent < 180f)
        }
        render(atom.format(".5"), fixed = true) {
            assertTrue(pages.single().preserveScrollViewport)
            assertEquals(180f, scroll.extent)
        }
    }

    private class Fixture(val chapter: EpubChapter, val pages: List<ReaderPage>) {
        val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
    }

    private fun assertSameScroll(full: Fixture, other: Fixture) {
        assertEquals(full.scroll.segments.size, other.scroll.segments.size)
        assertEquals(full.scroll.extent, other.scroll.extent, .5f)
        assertEquals(full.pages.map { it.sourceText }, other.pages.map { it.sourceText })
        for ((normal, changed) in full.scroll.segments.zip(other.scroll.segments)) {
            assertEquals(normal.extent, changed.extent, .5f)
            assertEquals(full.scroll.offsetOfPage(normal.pageIndex), other.scroll.offsetOfPage(changed.pageIndex), .5f)
            val a = normal.content
            val b = changed.content
            assertEquals(geometry(a), geometry(b))
            val cfiA = ChapterCfiIndex(full.chapter)
            val cfiB = ChapterCfiIndex(other.chapter)
            val indexA = ChapterScrollIndex(full.chapter, full.scroll)
            val indexB = ChapterScrollIndex(other.chapter, other.scroll)
            for (line in a.lines + a.tableLines) for (run in line.sourceRuns) {
                for (at in run.domStart until run.domEnd) {
                    val cfi = assertNotNull(cfiA.pointAt(run.domPath, at))
                    assertEquals(cfiA.resolve(cfi), cfiB.resolve(cfi))
                    assertEquals(indexA.positionForCfi(cfi), indexB.positionForCfi(cfi))
                }
            }
            assertEquals(a.boundsForRange(a.firstOffset, a.endOffset), b.boundsForRange(b.firstOffset, b.endOffset))
            for (rect in a.boundsForRange(a.firstOffset, a.endOffset)) assertEquals(a.hitTest(rect.center, cfiA), b.hitTest(rect.center, cfiB))
            for (box in a.inlineBoxes) assertEquals(a.hitTest(box.rect.center, cfiA), b.hitTest(box.rect.center, cfiB))
        }
    }

    private fun geometry(page: ReaderPage): List<Any?> = listOf(page.viewportWidth, page.viewportHeight,
        page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi,
        (page.lines + page.tableLines).map { listOf(it.rect, it.baseline, it.layoutOrigin,
            it.firstCfi, it.endCfi, it.sourceRuns, it.sourceMarkers) },
        page.images.map { listOf(it.rect, it.drawRect, it.domPath, it.cfi, it.anchorOffset) },
        page.inlineBoxes.map { listOf(it.rect, it.domPath, it.cfi, it.anchorOffset) })

    private fun render(body: String, height: Int = 180, fixed: Boolean = false, test: Fixture.() -> Unit) {
        val css = "html,body,p,div{margin:0;padding:0}body{font-size:16px;line-height:24px}" +
            ".atom{display:inline-block;width:70px;padding:4px;border:2px solid red;background:yellow;color:black}" +
            "img{width:12px;height:8px}"
        val entries = progressBookEntries(listOf(body), css).toMutableMap()
        if (fixed) entries["META-INF/duokan-extension.xml"] =
            "<duokan-extension><display-options><layout>fixed-page</layout></display-options></duokan-extension>".encodeToByteArray()
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 16f, lineHeightMultiplier = 1.5f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val platform = desktopReaderFontPlatform(ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("inline-scroll-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes })
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val bitmap = ImageBitmap(12, 8)
                CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(bitmap), Size(12f, 8f)) { drawRect(Color.Blue) }
                val pages = paginateChapterWithCancellation(chapter, styled.root, 220, height,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                    trimTextEdges = true, checkCancellation = {}, imageFor = { bitmap })
                assertEquals(ChapterTextCoordinates(chapter, styled.root).text, pages.joinToString("") { it.sourceText })
                test(Fixture(chapter, pages))
            } finally { lease.close(); fonts.close() }
        }
    }

    private fun raster(label: String, page: ReaderPage, night: Boolean, shift: Offset = Offset.Zero): BufferedImage {
        val width = page.viewportWidth + shift.x.toInt()
        val height = page.viewportHeight + shift.y.toInt()
        val palette = if (night) ReaderPaintPalette(Color.Black, Color.White) else ReaderPaintPalette(Color.White, Color.Black)
        val png = Surface.makeRasterN32Premul(width, height).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(width.toFloat(), height.toFloat())) {
                drawRect(palette.background)
                withTransform({ translate(shift.x, shift.y) }) { drawReaderPage(page, prepareReaderPagePaint(page, palette)) }
            }
            surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
        }
        System.getenv("B18_EVIDENCE")?.let { root ->
            File(root).mkdirs()
            File(root, "$label-${png.toByteString().sha256().hex().take(12)}.png").writeBytes(png)
        }
        return checkNotNull(ImageIO.read(png.inputStream()))
    }
}
