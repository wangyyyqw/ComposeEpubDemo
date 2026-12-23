package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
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
import dev.composeepub.demo.ui.ChapterCacheBudget
import dev.composeepub.demo.ui.ChapterPayloadMeter
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 与冻结正式链使用相同字号、尺寸、合成字体和内存位图。 */
class PaintGroupScrollTest {
    private val atom = "<span class='atom'>甲A<img src='shared.png'/>甲</span>"
    private val clipped = "<span class='atom' style='width:25px;height:12px;overflow:hidden'>甲甲甲<img src='shared.png'/>甲</span>"

    @Test
    fun `块级半透明与零透明度按不透明正文真实流高紧凑`() {
        for (opacity in listOf(".5", "0")) render("<p style='opacity:$opacity'>甲A甲</p>") {
            val actual = this
            render("<p style='opacity:1'>甲A甲</p>") { sameScroll(this, actual) }
            assertTrue(scroll.extent < 180f)
            assertEquals(pages.single().paintGroups, scroll.segments.single().content.paintGroups)
        }
    }

    @Test
    fun `块级父组与局部原子组保持一次合成父子链且不撑高`() {
        render("<div style='opacity:.5'><p><span class='atom' style='opacity:.4'>甲A<img src='shared.png'/>甲</span></p></div>") {
            val actual = this
            render("<div style='opacity:1'><p><span class='atom' style='opacity:1'>甲A<img src='shared.png'/>甲</span></p></div>") { sameScroll(this, actual) }
            val groups = scroll.segments.single().content.paintGroups
            assertEquals(2, groups.size)
            assertEquals(groups.first().id, groups.last().parentId)
            assertEquals(.5f, groups.first().opacity)
            assertEquals(.4f, groups.last().opacity)
            assertTrue(scroll.extent < 180f)
        }
    }

    @Test
    fun `纯内容裁剪保留自然内容导致的流占高并解除整页回退`() {
        render("<p>$clipped</p>") {
            val page = pages.single()
            val clip = page.paintGroups.mapNotNull { it.contentClip }.single()
            assertTrue(page.tableLines.last().rect.bottom > clip.bottom + .5f)
            assertTrue(page.flowExtent > clip.bottom + .5f, "冻结按切片和 usedHeight，不能裁到可见框")
            assertTrue(scroll.extent < 180f)
            assertEquals(page.flowExtent, scroll.extent, .5f)
            assertEquals(page.paintGroups, scroll.segments.single().content.paintGroups)
            assertEquals(page.tableLines, scroll.segments.single().content.tableLines)
            assertTrue(scroll.extent >= page.inlineBoxes.single().rect.bottom)
        }
    }

    @Test
    fun `顶底对齐裁剪盒不把不可见内部行计作滚动越界`() {
        for (align in listOf("top", "bottom")) render("<p>" + clipped.replace("height:12px", "height:12px;vertical-align:$align") + "</p>") {
            val page = pages.single()
            assertTrue(page.tableLines.last().rect.bottom > page.flowExtent + .5f)
            assertEquals(12f + 2 * (4f + 2f), page.inlineBoxes.single().rect.height, .5f)
            assertEquals(page.flowExtent, scroll.extent, .5f)
            assertEquals(12f + 2 * (4f + 2f), scroll.extent, .5f)
            assertEquals(page.paintGroups, scroll.segments.single().content.paintGroups)
        }
    }

    @Test
    fun `嵌套裁剪按所有祖先可见交集但保留外部流占位`() {
        val body = "<p><span class='atom' style='width:55px;height:12px;overflow:hidden;vertical-align:top;opacity:.5'>甲$clipped" + "甲</span></p>"
        render(body) {
            val page = pages.single()
            assertEquals(2, page.paintGroups.count { it.contentClip != null })
            assertTrue(page.tableLines.last().rect.bottom > page.flowExtent + .5f)
            assertEquals(page.flowExtent, scroll.extent, .5f)
            assertEquals(12f + 2 * (4f + 2f), scroll.extent, .5f)
            assertEquals(page.paintGroups, scroll.segments.single().content.paintGroups)
        }
    }

    @Test
    fun `内容裁剪与块级透明度组合保持原文逐字CFI命中及选区`() {
        render("<div style='opacity:.5'><p>$clipped</p></div>") {
            val actual = this
            render("<div style='opacity:1'><p>$clipped</p></div>") { sameScroll(this, actual) }
            val page = pages.single()
            val groups = page.paintGroups
            val atomGroup = groups.single { it.id == page.inlineBoxes.single().paintGroupId }
            assertEquals(groups.single { it.opacity == .5f }.id, atomGroup.parentId)
            assertEquals(atomGroup.id, groups.single { it.contentClip != null }.parentId)
            assertTrue(scroll.extent < 180f)
        }
    }

    @Test
    fun `55像素请求跨页块级组不增加片高总高或接缝`() {
        val body = (0 until 8).joinToString("") { "<p style='opacity:%s'>$atom</p>" }
        render(body.replace("%s", ".5"), height = 55) {
            val actual = this
            render(body.replace("%s", "1"), height = 55) { sameScroll(this, actual) }
            assertTrue(pages.size > 1)
            for (segment in scroll.segments) {
                assertTrue(segment.extent < 55f)
                assertEquals(segment.pageIndex, scroll.pageAtOffset(scroll.offsetOfPage(segment.pageIndex)))
            }
        }
    }

    @Test
    fun `跨页正文组恢复裁字接缝并平移组框`() {
        val text = "甲A甲A甲A甲A甲A甲A甲A甲A甲A甲A甲A甲A".repeat(5)
        render("<p style='opacity:.5'>$text</p>", height = 55) {
            val actual = this
            render("<p style='opacity:1'>$text</p>", height = 55) { sameScroll(this, actual) }
            assertTrue(pages.size > 1)
            for ((index, segment) in scroll.segments.withIndex()) {
                val before = pages[index]
                val dy = if (index == 0) 0f else before.lines.first().textTopTrim
                assertEquals(before.paintGroups.map { it.borderBox.translate(Offset(0f, dy)) }, segment.content.paintGroups.map { it.borderBox })
            }
        }
    }

    @Test
    fun `昼夜完整滚动画布遵守整体混合关系与平移零组保持空白`() {
        for (content in listOf("甲A甲", atom, clipped)) {
            render("<div style='opacity:.5'><p>$content</p></div>") {
                val half = scroll.segments.single().content
                render("<div style='opacity:1'><p>$content</p></div>") {
                    for (night in listOf(false, true)) {
                        val full = raster(scroll.segments.single().content, night)
                        val actual = raster(half, night)
                        val moved = raster(half, night, Offset(11f, 9f))
                        assertEquals(full.width, actual.width)
                        assertEquals(full.height, actual.height, "必须比较完整画布尺寸")
                        for (y in 0 until full.height) for (x in 0 until full.width) {
                            assertEquals(actual.getRGB(x, y), moved.getRGB(x + 11, y + 9))
                            for (shift in listOf(0, 8, 16)) {
                                val expected = (((full.getRGB(x, y) ushr shift) and 255) + if (night) 0 else 255) / 2.0
                                assertTrue(abs(((actual.getRGB(x, y) ushr shift) and 255) - expected) <= 2)
                            }
                        }
                    }
                }
            }
            render("<div style='opacity:0'><p>$content</p></div>") {
                val hidden = this
                render("<div style='opacity:1'><p>$content</p></div>") { sameScroll(this, hidden) }
                for (night in listOf(false, true)) {
                    val pixels = raster(scroll.segments.single().content, night)
                    for (y in 0 until pixels.height) for (x in 0 until pixels.width)
                        assertEquals(if (night) 0xff000000.toInt() else -1, pixels.getRGB(x, y))
                }
            }
        }
    }

    @Test
    fun `紧凑组仍保留真实高盒和负边距越界`() {
        render("<div style='opacity:.5'><p><span class='atom' style='height:210px;margin-top:-20px'>甲</span></p></div>") {
            val page = scroll.segments.single().content
            assertTrue(scroll.extent > 180f)
            assertTrue(scroll.extent >= page.inlineBoxes.single().rect.bottom)
            assertEquals(ceil(scroll.extent).toInt(), page.viewportHeight)
        }
    }

    @Test
    fun `组共享预算与位图去重不受紧凑高度影响`() {
        render("<div style='opacity:.5'><p>$clipped$clipped</p></div>") {
            val original = ChapterPayloadMeter(chapter).apply { append(pages) }.estimate(emptyMap())
            val compact = ChapterPayloadMeter(chapter).apply { append(scroll.segments.map { it.content }) }.estimate(emptyMap())
            assertEquals(original, compact)
            assertEquals(1, compact.bitmapBytes.size)
            assertEquals(12L * 8 * 4, compact.bitmapBytes.values.single())
            val shared = ChapterCacheBudget(Long.MAX_VALUE).usage(mapOf(0 to original, 1 to compact))
            assertEquals(original.bytes + compact.bytes - 12L * 8 * 4, shared.estimatedBytes)
            assertTrue(scroll.extent < 180f)
        }
    }

    @Test
    fun `变换滤镜与形状裁剪按自然切片高度紧凑且保留绘制载荷`() {
        for (effect in listOf("transform:translateY(170px)", "filter:blur(3px)",
            "backdrop-filter:blur(3px)", "clip-path:inset(1px)")) {
            for (content in listOf("甲A甲", clipped)) {
                render("<div style='opacity:.5;$effect'><p>$content</p></div>") {
                    val actual = this
                    render("<div style='opacity:.5'><p>$content</p></div>") { sameScroll(this, actual, effect) }
                    val page = pages.single()
                    assertTrue(page.paintGroups.any { it.transforms.isNotEmpty() || it.filters.isNotEmpty() ||
                        it.backdropFilters.isNotEmpty() || it.clipPath != null })
                    assertTrue(scroll.extent < 180f)
                    assertEquals(if (content == "甲A甲") 16f else page.flowExtent, scroll.extent, .5f)
                    assertEquals(page.paintGroups, scroll.segments.single().content.paintGroups)
                }
            }
        }
    }

    @Test
    fun `复杂效果不解除嵌套原子内容裁剪也不计入不可见内部越界`() {
        for (effect in listOf("transform:translateY(170px)", "filter:blur(3px)",
            "backdrop-filter:blur(3px)", "clip-path:inset(1px)")) {
            val body = "<div style='opacity:.5;%s'><p><span class='atom' " +
                "style='width:55px;height:12px;overflow:hidden;vertical-align:top'>甲$clipped" + "甲</span></p></div>"
            render(body.format(effect)) {
                val actual = this
                render(body.format("")) { sameScroll(this, actual, effect) }
                val page = pages.single()
                assertEquals(2, page.paintGroups.count { it.contentClip != null })
                assertTrue(page.tableLines.last().rect.bottom > page.flowExtent + .5f)
                assertEquals(page.flowExtent, scroll.extent, .5f)
                assertEquals(24f, scroll.extent, .5f)
                assertEquals(page.paintGroups, scroll.segments.single().content.paintGroups)
            }
        }
    }

    @Test
    fun `跨页复杂效果恢复文字接缝并保留全部CFI及组框平移`() {
        val text = "甲A甲A甲A甲A甲A甲A甲A甲A甲A甲A甲A甲A".repeat(5)
        for (effect in listOf("transform:translateY(2px)", "filter:grayscale(.5)", "clip-path:inset(1px)")) {
            render("<p style='opacity:.5;$effect'>$text</p>", height = 55) {
                val actual = this
                render("<p style='opacity:.5'>$text</p>", height = 55) { sameScroll(this, actual, effect) }
                assertTrue(pages.size > 1)
                for ((index, segment) in scroll.segments.withIndex()) {
                    val page = pages[index]
                    val dy = if (index == 0) 0f else page.lines.first().textTopTrim
                    assertEquals(page.paintGroups.map { it.copy(borderBox = it.borderBox.translate(Offset(0f, dy))) },
                        segment.content.paintGroups)
                }
            }
        }
    }

    @Test
    fun `固定页画廊竖排及整页图继续原策略`() {
        render("<p>$atom</p>", fixed = true) {
            assertTrue(pages.single().preserveScrollViewport)
            assertEquals(180f, scroll.extent)
        }
        render("<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'><p>甲</p></div>" +
            "<div class='duokan-image-gallery-cell'><p>A</p></div></div>") {
            assertTrue(pages.single().galleries.isNotEmpty())
            assertEquals(180f, scroll.extent)
        }
        render("<p style='writing-mode:vertical-rl;height:80px'>甲A甲</p>") {
            assertTrue(pages.single().lines.any { it.verticalGlyphs.isNotEmpty() })
            assertEquals(180f, scroll.extent)
        }
        render("<img style='display:block;width:220px;height:180px' src='shared.png'/>") {
            assertEquals(180f, scroll.extent)
        }
    }

    private class Fixture(val chapter: EpubChapter, val pages: List<ReaderPage>) {
        val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
    }

    private fun sameScroll(full: Fixture, actual: Fixture, effect: String = "") {
        assertEquals(full.pages.size, actual.pages.size)
        assertEquals(full.scroll.extent, actual.scroll.extent, .5f)
        assertEquals(full.pages.map { it.sourceText }, actual.pages.map { it.sourceText })
        val cfi = ChapterCfiIndex(full.chapter)
        val otherCfi = ChapterCfiIndex(actual.chapter)
        val index = ChapterScrollIndex(full.chapter, full.scroll)
        val otherIndex = ChapterScrollIndex(actual.chapter, actual.scroll)
        for ((a, b) in full.scroll.segments.zip(actual.scroll.segments)) {
            assertEquals(a.extent, b.extent, .5f)
            assertEquals(full.scroll.offsetOfPage(a.pageIndex), actual.scroll.offsetOfPage(b.pageIndex), .5f)
            assertEquals(geometry(a.content), geometry(b.content))
            assertScrollPositions(a.content, b.content, cfi, otherCfi, effect)
            for (line in a.content.lines + a.content.tableLines) for (run in line.sourceRuns) for (at in run.domStart..run.domEnd) {
                val point = assertNotNull(cfi.pointAt(run.domPath, at))
                assertEquals(cfi.resolve(point), otherCfi.resolve(point))
                assertEquals(index.positionForCfi(point), otherIndex.positionForCfi(point))
            }
        }
    }

    private fun geometry(page: ReaderPage): List<Any?> = listOf(page.viewportWidth, page.viewportHeight,
        page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi,
        (page.lines + page.tableLines).map { listOf(it.rect, it.baseline, it.layoutOrigin, it.sourceRuns, it.sourceMarkers) },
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
                ApplicationFontAsset("scroll-" + weight + ".ttf", "builtin_song", weight, FontStyle.Normal,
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

    private fun raster(page: ReaderPage, night: Boolean, shift: Offset = Offset.Zero): BufferedImage {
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
        return checkNotNull(ImageIO.read(png.inputStream()))
    }
}

internal fun assertScrollPositions(
    plain: ReaderPage, styled: ReaderPage, cfi: ChapterCfiIndex, otherCfi: ChapterCfiIndex, effect: String,
) {
    // 流高和锚点保持原值，点击与选区按样式平移后再裁到可见切片。
    val delta = when (effect) {
        "transform:translateY(170px)" -> Offset(0f, 170f)
        "transform:translateY(2px)" -> Offset(0f, 2f)
        else -> Offset.Zero
    }
    val viewport = Rect(0f, 0f, styled.viewportWidth.toFloat(), styled.viewportHeight.toFloat())
    val clip = if (effect == "clip-path:inset(1px)") {
        styled.paintGroups.single { it.clipPath != null }.borderBox.deflate(1f).intersect(viewport)
    } else viewport
    fun visible(rect: Rect) = rect.translate(delta).intersect(clip)
    val bounds = plain.boundsForRange(plain.firstOffset, plain.endOffset)
    val expected = bounds.map(::visible).filterNot { it.isEmpty }
    assertEquals(expected, styled.boundsForRange(styled.firstOffset, styled.endOffset), effect)
    for (rect in bounds + plain.inlineBoxes.map { it.rect }) {
        val center = rect.center + delta
        val hit = plain.hitTest(rect.center, cfi)?.takeIf { clip.contains(center) }
        assertEquals(hit?.copy(rect = visible(hit.rect)), styled.hitTest(center, otherCfi), effect)
    }
}
