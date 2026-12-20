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
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ReaderGallerySelection
import dev.composeepub.demo.ui.paperDescription
import dev.composeepub.demo.ui.drawPaperPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO

class GalleryPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body { margin:0; padding:0 } body { font-size:16px; line-height:20px } p { margin:0; padding:0 } img { display:block }"

    @Test
    fun 切换画廊时读屏跟随当前插图并能循环且不改原页() = withGalleryBook(
        """<div class="duokan-image-gallery">
            <div class="duokan-image-gallery-cell"><p>灰姑娘</p></div>
            <div class="duokan-image-gallery-cell"><p>白雪公主</p></div>
            <div class="duokan-image-gallery-cell"><p>睡美人</p></div>
        </div>""",
    ) { chapter ->
        val page = paginateChapter(chapter, styleChapter(chapter), 120, 120, measurer).single()
        val selection = ReaderGallerySelection()
        assertSame(page, selection.displayed(page))
        for ((direction, title) in listOf(1 to "白雪公主", 1 to "睡美人", 1 to "灰姑娘", -1 to "睡美人")) {
            selection.move(page, 0, direction)
            assertEquals(title, selection.displayed(page).paperDescription().text.trim())
            assertEquals(0, page.galleries.single().selectedFrameIndex)
        }
    }

    @Test
    fun 画框贴到正文右边时外阴影可绘入纸面边距() = withGalleryBook(
        """<div class="duokan-image-gallery">
            <div class="duokan-image-gallery-cell" style="border:1px solid;box-shadow:5px 5px red"><p>甲</p></div>
        </div>""",
    ) { chapter ->
        val page = paginateChapter(chapter, styleChapter(chapter), 100, 100, measurer).single()
        val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
        Surface.makeRasterN32Premul(120, 100).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(120f, 100f)) {
                drawPaperPage(page, 0f, Offset(10f, 0f), paint)
            }
            surface.makeImageSnapshot().use { image ->
                val pixels = checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
                assertEquals(Color.Red.toArgb(), pixels.getRGB(112, 12))
                assertEquals(Color.White.toArgb(), pixels.getRGB(116, 12))
            }
        }
    }

    @Test
    fun 画廊可见帧的外阴影延伸到右侧和底部且不混入其他帧() = withGalleryBook(
        """<div class="duokan-image-gallery" style="margin:10px">
            <div class="duokan-image-gallery-cell" style="border:1px solid;box-shadow:5px 5px red"><p>甲</p></div>
            <div class="duokan-image-gallery-cell" style="border:1px solid;box-shadow:5px 5px blue"><p>乙</p></div>
        </div>""",
    ) { chapter ->
        val page = paginateChapter(chapter, styleChapter(chapter), 120, 120, measurer).single()
        val gallery = page.galleries.single()
        for ((index, color) in listOf(Color.Red, Color.Blue).withIndex()) {
            val selected = page.withImages(page.images, listOf(gallery.copy(selectedFrameIndex = index)))
            val pixels = paint(selected)
            val clip = gallery.contentClip
            assertEquals(color.toArgb(), pixels.getRGB(clip.right.toInt() + 2, clip.center.y.toInt()))
            assertEquals(color.toArgb(), pixels.getRGB(clip.center.x.toInt(), clip.bottom.toInt() + 2))
        }
    }

    @Test
    fun `逐帧普通构流保留源序和独立CFI并在分页源文本只累计一次`() = withGalleryBook(
        "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'></div>" +
            "<div class='duokan-image-gallery-cell'><p>第一帧</p></div>" +
            "<div class='duokan-image-gallery-cell'><p>第二帧</p></div></div><p>后文</p>",
    ) { chapter ->
        val pages = paginateChapter(chapter, styleChapter(chapter), 120, 120, measurer)
        val page = pages.first()
        val gallery = page.galleries.single()
        val cfi = ChapterCfiIndex(chapter)
        val firstPath = gallery.frames[0].pages.single().lines.single().sourceRuns.first().domPath
        val secondRun = gallery.frames[1].pages.single().lines.single().sourceRuns.first()

        assertEquals(listOf("第一帧", "第二帧"), gallery.frames.map { it.pages.single().sourceText })
        assertEquals(24f, gallery.indicatorExtent)
        assertTrue(comparePaths(gallery.frames[0].sourcePath, gallery.frames[1].sourcePath) < 0)
        assertEquals(0, gallery.frameIndexForSourcePath(firstPath))
        assertEquals(1, gallery.frameIndexForSourcePath(secondRun.domPath))
        assertEquals(0, ChapterPageIndex(chapter, pages).pageForCfi(assertNotNull(cfi.pointAt(secondRun.domPath, secondRun.domStart))))
        assertEquals("第一帧第二帧后文", pages.joinToString("") { it.sourceText })
        assertEquals("第一帧第二帧", gallery.sourceText)
        assertEquals(gallery.startOffset + gallery.sourceText.length, gallery.endOffset)
        assertNull(gallery.frameIndexForSourcePath(listOf(99)))
        assertFalse(gallery.frames[0].pages.single().sourceText.contains("第二帧"))
    }

    @Test
    fun 标题和画廊只有底部外边距超高时同页() {
        val html = "<p style='height:20px;break-after:avoid'>标题</p>" +
            "<div class='duokan-image-gallery' style='width:80px;height:84px;margin:10px;padding:2px;break-inside:avoid'>" +
            "<div class='duokan-image-gallery-cell'><p>A</p></div>" +
            "<div class='duokan-image-gallery-cell'><p>B</p></div></div>"
        withGalleryBook(html) { chapter ->
            val page = paginateChapter(chapter, styleChapter(chapter), 104, 118, measurer, trimTextEdges = false).single()
            assertEquals("标题AB", page.sourceText)
            assertEquals(116f, page.galleries.single().rect.bottom, .01f)
            assertEquals(118f, page.flowExtent, .01f)
        }
    }

    @Test
    fun `精确可容纳的画廊留在当前页且超高画廊整组移页`() {
        val exactBody = "<p style='height:20px'>前</p><div class='duokan-image-gallery' style='height:40px'>" +
            "<div class='duokan-image-gallery-cell'><p>A</p></div><div class='duokan-image-gallery-cell'><p>B</p></div></div>"
        withGalleryBook(exactBody) { chapter ->
            val page = paginateChapter(chapter, styleChapter(chapter), 120, 60, measurer).single()
            assertEquals(1, page.galleries.size)
            assertEquals(40f, page.galleries.single().rect.height)
            assertEquals(.8f, page.galleries.single().scale, 0.01f)
            assertEquals("前AB", page.sourceText)
        }

        val tallFrame = (1..6).joinToString("") { "<p>高帧$it</p>" }
        val tallBody = "<p style='height:20px'>前</p><div class='duokan-image-gallery' style='height:100px'>" +
            "<div class='duokan-image-gallery-cell'>$tallFrame</div><div class='duokan-image-gallery-cell'>$tallFrame</div></div><p>后</p>"
        withGalleryBook(tallBody) { chapter ->
            val published = mutableListOf<ReaderPage>()
            val pages = paginateChapterWithCancellation(
                chapter, styleChapter(chapter), 120, 60, measurer, checkCancellation = {},
                onStablePages = { added, _ ->
                    assertTrue(added.flatMap { it.galleries }.all { it.frames.size == 2 })
                    published += added
                },
            )
            assertEquals(3, pages.size)
            assertTrue(pages[0].galleries.isEmpty())
            assertEquals(1, pages[1].galleries.size)
            assertEquals(60f, pages[1].galleries.single().rect.height)
            assertTrue(pages[1].galleries.single().scale < 1f)
            assertTrue(pages[2].galleries.isEmpty())
            assertEquals(pages.map { it.sourceText }, published.map { it.sourceText })
        }
    }

    @Test
    fun `绘制默认首帧且重复资源只准备一次缺图不解码不崩溃`() {
        val red = solidBitmap(Color.Red)
        val blue = solidBitmap(Color.Blue)
        val body = "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'><img src='red.png' width='10' height='10'/></div>" +
            "<div class='duokan-image-gallery-cell'><img src='blue.png' width='10' height='10'/></div></div>"
        withGalleryBook(body) { chapter ->
            var fetches = 0
            val pages = paginateChapter(
                chapter, styleChapter(chapter), 100, 100, measurer,
                imageFor = { fetches++; if (it.endsWith("red.png")) red else blue },
            )
            val gallery = pages.single().galleries.single()
            assertEquals(2, gallery.frames.size)
            assertEquals(2, fetches)
            assertEquals("red.png", gallery.frames.first().imageResourcePath)
            assertEquals(Color.Red.toArgb(), paint(pages.single()).getRGB(1, 1))
            val imageHit = ChapterPageIndex(chapter, pages).hitTest(
                0, Offset(gallery.rect.left + 1f, gallery.rect.top + 1f),
            )
            assertEquals(gallery.frames.first().pages.single().images.single().cfi, imageHit?.cfi)
            assertEquals(2, fetches, "绘制不得再次读取或解码图片资源")

            var missingFetches = 0
            val missingBody = "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'><img src='shared.png' width='10' height='10'/></div>" +
                "<div class='duokan-image-gallery-cell'><img src='shared.png' width='10' height='10'/></div></div>"
            withGalleryBook(missingBody) { missingChapter ->
                val missing = paginateChapter(
                    missingChapter, styleChapter(missingChapter), 100, 100, measurer,
                    imageFor = { missingFetches++; null },
                ).single()
                assertEquals(1, missingFetches)
                assertTrue(missing.galleries.single().frames.all { frame -> frame.pages.single().images.single().bitmap == null })
                paint(missing)
                assertEquals(1, missingFetches)
            }
        }
    }

    @Test
    fun `墨水屏只重绘当前绘制的画廊首帧`() = withGalleryBook(
        "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'><p style='color:red'>首帧</p></div>" +
            "<div class='duokan-image-gallery-cell'><p style='color:red'>后续帧</p></div></div>",
    ) { chapter ->
        val page = paginateChapter(chapter, styleChapter(chapter), 120, 120, measurer).single()
        val gallery = page.galleries.single()
        val first = gallery.frames.first().pages.single().textSlices.single().layout
        val unselected = gallery.frames[1].pages.single().textSlices.single().layout
        val inkPaint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black, inkMode = true))

        assertNotSame(first, inkPaint.layoutFor(first))
        assertSame(unselected, inkPaint.layoutFor(unselected))
    }

    @Test
    fun `图集切帧后只为当前帧绘制多看波浪线和标准下划线`() = withGalleryBook(
        """<div class="duokan-image-gallery">
            <div class="duokan-image-gallery-cell"><p style="text-decoration:duokan-wavyline;
                duokan-text-decoration-width:2px;duokan-text-decoration-color:red">第一帧</p></div>
            <div class="duokan-image-gallery-cell"><p style="text-decoration:underline solid blue 2px">第二帧</p></div>
        </div>""",
    ) { chapter ->
        val page = paginateChapter(chapter, styleChapter(chapter), 160, 160, measurer).single()
        val gallery = page.galleries.single()
        val colors = listOf(Color.Red, Color.Blue)
        for (index in colors.indices) {
            val selected = page.withImages(page.images, listOf(gallery.copy(selectedFrameIndex = index)))
            val prepared = prepareReaderPagePaint(selected, ReaderPaintPalette(Color.White, Color.Black))
            val image = paint(selected, prepared)
            val pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            assertTrue(colors[index].toArgb() in pixels)
            assertFalse(colors[1 - index].toArgb() in pixels)
            assertEquals(colors[index], prepared.underlines.values.single().single().color)
            assertEquals(page.firstCfi, selected.firstCfi)
        }
    }

    @Test
    fun `只有规范cell直接子节点才替换成gallery其余结构继续普通流`() = withGalleryBook(
        "<div class='duokan-image-gallery'>不是cell<div class='duokan-image-gallery-cell'><p>仍是正文</p></div></div>",
    ) { chapter ->
        val pages = paginateChapter(chapter, styleChapter(chapter), 120, 120, measurer)
        assertTrue(pages.all { it.galleries.isEmpty() })
        assertTrue(pages.joinToString("") { it.sourceText }.contains("仍是正文"))
    }

    @Test
    fun `含换行缩进的标准画廊仍按直接cell结构识别`() = withGalleryBook(
        """
            <div class="duokan-image-gallery">
              <div class="duokan-image-gallery-cell"><p>第一格</p></div>
              <div class="duokan-image-gallery-cell"><p>第二格</p></div>
            </div>
        """.trimIndent(),
    ) { chapter ->
        val pages = paginateChapter(chapter, styleChapter(chapter), 120, 120, measurer)
        assertEquals(1, pages.sumOf { it.galleries.size })
        assertEquals(listOf("第一格", "第二格"), pages.single().galleries.single().frames.map { it.pages.single().sourceText })
    }

    @Test
    fun 图集与帧只匹配完整类名且跳过相似前缀() = withGalleryBook(
        """
            <div class="duokan-image-gallery-x&#9;duokan-image-gallery">
                <div class="other duokan-image-gallery-cell end"><p>首帧</p></div>
            </div>
            <div class="xduokan-image-gallery"><div class="duokan-image-gallery-cell">正文甲</div></div>
            <div class="duokan-image-gallery"><div class="duokan-image-gallery-cell-x">正文乙</div></div>
            <div class="x&#160;duokan-image-gallery"><div class="duokan-image-gallery-cell">正文丙</div></div>
        """.trimIndent(),
    ) { chapter ->
        val pages = paginateChapter(chapter, styleChapter(chapter), 160, 200, measurer)
        val frame = pages.flatMap { it.galleries }.single().frames.single()
        assertEquals("首帧", frame.pages.single().sourceText)
        val text = pages.joinToString("") { it.sourceText }
        for (label in listOf("正文甲", "正文乙", "正文丙")) assertTrue(label in text)
    }

    @Test
    fun `未保留的浮动容器不进入画廊特殊路径`() = withGalleryBook(
        "<div class='duokan-image-gallery' style='float:left'><div class='duokan-image-gallery-cell'><p>仍普通排版</p></div></div>",
    ) { chapter ->
        val pages = paginateChapter(chapter, styleChapter(chapter), 120, 120, measurer)
        assertTrue(pages.all { it.galleries.isEmpty() })
        assertTrue(pages.joinToString("") { it.sourceText }.contains("仍普通排版"))
    }

    @Test
    fun `准备流计量包含每帧位图引用`() = withGalleryBook(
        "<div class='duokan-image-gallery' style='border:1px solid black'><div class='duokan-image-gallery-cell'><img src='a.png' width='20' height='20'/></div>" +
            "<div class='duokan-image-gallery-cell'><img src='b.png' width='20' height='20'/></div></div>",
    ) { chapter ->
        var peakBytes = 0L
        paginateChapterWithCancellation(
            chapter, styleChapter(chapter), 100, 100, measurer,
            checkCancellation = {},
            onPreparedFlowUsage = { peakBytes = maxOf(peakBytes, it.peakEstimatedBytes) },
            imageFor = { ImageBitmap(20, 20) },
        )
        assertTrue(peakBytes >= 2L * 20 * 20 * 4)
    }

    private fun withGalleryBook(body: String, block: (dev.composeepub.demo.epub.EpubChapter) -> Unit) =
        withEpubBook(progressBookEntries(listOf(body), baseCss)) { book -> block(book.loadChapter(0)) }

    private fun comparePaths(first: List<Int>, second: List<Int>): Int {
        for (index in 0 until minOf(first.size, second.size)) {
            val order = first[index].compareTo(second[index])
            if (order != 0) return order
        }
        return first.size.compareTo(second.size)
    }

    private fun solidBitmap(color: Color): ImageBitmap = Surface.makeRasterN32Premul(2, 2).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(2f, 2f)) {
            drawRect(color, Offset.Zero, Size(2f, 2f))
        }
        surface.makeImageSnapshot().toComposeImageBitmap()
    }

    private fun paint(page: ReaderPage, prepared: ReaderPagePaint? = null): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(
                cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat()),
            ) {
                drawRect(Color.White)
                drawReaderPage(page, prepared)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }
}
