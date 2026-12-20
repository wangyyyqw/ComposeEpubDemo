package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.layout.ParagraphLayoutCache
import dev.composeepub.demo.navigation.ChapterTocIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.layout.ReaderImage
import dev.composeepub.demo.layout.ReaderGallery
import dev.composeepub.demo.layout.ReaderGalleryFrame
import dev.composeepub.demo.layout.ReaderLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.ReaderTextSlice
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ChapterCacheBudgetTest {
    @Test
    fun `默认六十四 MiB 且固定当前与显式目标可超限其余按距离章序淘汰`() {
        assertEquals(64L * 1024 * 1024, ChapterCacheBudget().maxBytes)
        val budget = ChapterCacheBudget(100)
        val chapters = (0..3).associateWith { ChapterPayloadEstimate(40) }
        assertEquals(setOf(1, 0), budget.retained(chapters, setOf(1), 1))
        assertEquals(setOf(1, 2), budget.retained(chapters, setOf(1), 1, preferred = 2))
        assertEquals(setOf(1, 0), budget.retained(chapters, setOf(1), 1, preferred = 0))
        val expensive = chapters + (2 to ChapterPayloadEstimate(70))
        val fixed = setOf(1, 2)
        val retained = budget.retained(expensive, fixed, 1)
        assertEquals(fixed, retained)
        assertTrue(budget.usage(expensive.filterKeys { it in retained }).overBudget)
        assertFalse(budget.usage(chapters.filterKeys { it in setOf(0, 1) }).overBudget)
    }

    @Test
    fun `共享完整字体 key 只计一次不同字重及可变轴分别计费`() {
        val regular = FontSourceKey("OPS/book.otf", FontWeight.Normal, FontStyle.Normal, false)
        val bold = regular.copy(weight = FontWeight.Bold)
        val variable = regular.copy(variable = true)
        val budget = ChapterCacheBudget(200)
        val chapters = mapOf(
            0 to ChapterPayloadEstimate(10, mapOf(regular to 50L)),
            1 to ChapterPayloadEstimate(10, mapOf(regular to 50L, bold to 60L, variable to 70L)),
        )
        val usage = budget.usage(chapters, setOf(2))
        assertEquals(200L, usage.estimatedBytes)
        assertEquals(setOf(0, 1), usage.retainedChapters)
        assertEquals(setOf(2), usage.skippedChapters)
        assertFalse(usage.overBudget)
        assertEquals(setOf(0, 1), budget.retained(chapters, setOf(0), 0))
    }

    @Test
    fun 交付时预算上界包含辅助缓存且共享字体按实际占用准入() =
        withEpubBook(progressBookEntries(listOf("<p>甲</p>", "<p>乙</p>"))) { book ->
            val content = ReaderContentCache()
            val cache = ReaderChapterCache(ChapterCacheBudget(100), content, ParagraphLayoutCache(), null)
            val font = FontSourceKey("OPS/book.otf", FontWeight.Normal, FontStyle.Normal, false)
            fun publish(index: Int, bytes: Long) {
                val chapter = book.loadChapter(index)
                val estimate = ChapterPayloadEstimate(bytes, mapOf(font to 20L))
                cache.putChapter(index, ChapterPages.Ready(
                    emptyList(), chapter, ChapterPageIndex(chapter, emptyList()),
                    ChapterTextCoordinates(chapter, styleChapter(chapter)), ChapterTocIndex(chapter, book.toc, index),
                    estimate, complete = true, layoutFingerprint = null,
                ))
            }
            publish(0, 40)
            publish(1, 20)
            assertFalse(cache.mayExceedBudget())
            publish(1, 21)
            assertTrue(cache.mayExceedBudget())
            assertEquals(81L, cache.cacheUsage.estimatedBytes)
            assertTrue(cache.rejectedChapters(setOf(0), 0, 1).isEmpty())
            publish(1, 41)
            assertEquals(setOf(1), cache.rejectedChapters(setOf(0), 0, 1))
            publish(1, 20)
            content.putChapter(book.loadChapter(0))
            assertTrue(cache.mayExceedBudget())
        }

    @Test
    fun `纯图页位图按真实引用去重独立同尺寸位图仍分别计费`() {
        val chapter = EpubChapter(0, "OPS/chapter.xhtml", EpubElement("html", emptyMap(), emptyList()), emptyList())
        val bitmap = ImageBitmap(10, 20)
        fun bitmapPage(images: List<ImageBitmap>) = page(images.map {
            ReaderImage(0, listOf(1, 0), "image-cfi", "OPS/image.png", Rect(0f, 0f, 10f, 20f), it)
        })
        val shared = estimateChapterPayload(chapter, listOf(bitmapPage(listOf(bitmap, bitmap))), emptyMap())
        val separate = estimateChapterPayload(chapter, listOf(bitmapPage(listOf(bitmap, ImageBitmap(10, 20)))), emptyMap())
        assertEquals(800L, separate.bytes - shared.bytes)
        assertTrue(shared.bytes >= 800)
    }

    @Test
    fun `同一文本布局被多行与绘制切片引用时不重复计量字形负载`() {
        val chapter = EpubChapter(0, "OPS/chapter.xhtml", EpubElement("html", emptyMap(), emptyList()), emptyList())
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
        val layout = measurer.measure(AnnotatedString("甲乙"))
        val line = ReaderLine(0, 2, Rect.Zero, 0f, emptyList(), emptyList(), false, null, null, 0, 2, layout, Offset.Zero)
        val one = estimateChapterPayload(chapter, listOf(page(lines = listOf(line))), emptyMap())
        val repeated = estimateChapterPayload(chapter, listOf(page(
            lines = listOf(line, line), slices = listOf(ReaderTextSlice(layout, Offset.Zero, 0f, 20f)),
        )), emptyMap())
        // 只新增行记录与切片记录，不新增布局字形负载。
        assertEquals(192L + 40L, repeated.bytes - one.bytes)
    }

    @Test
    fun `独立原文坐标的文本和来源记录纳入同一准入预算`() = withEpubBook(progressBookEntries(listOf(
        "<p>A<span>  </span> <b> B</b></p>",
    ))) { book ->
        val chapter = book.loadChapter(0)
        val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
        val without = estimateChapterPayload(chapter, emptyList(), emptyMap())
        val with = estimateChapterPayload(chapter, emptyList(), emptyMap(), coordinates.estimatedBytes)
        assertEquals(coordinates.estimatedBytes, with.bytes - without.bytes)
        val budget = ChapterCacheBudget(with.bytes - 1)
        assertEquals(emptySet(), budget.retained(mapOf(1 to with), setOf(0), 0))
        assertEquals(setOf(1), budget.retained(mapOf(1 to with), setOf(1), 0))
        assertTrue(budget.usage(mapOf(1 to with)).overBudget)
    }

    @Test
    fun `任意分批与整章估算等值且跨批布局位图引用和增载字体只计一次`() {
        val chapter = EpubChapter(0, "OPS/chapter.xhtml", EpubElement("html", emptyMap(), emptyList()), emptyList())
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
        val layout = measurer.measure(AnnotatedString("跨页同段文字"))
        val line = ReaderLine(0, 2, Rect.Zero, 0f, emptyList(), emptyList(), false, null, null, 0, 2, layout, Offset.Zero)
        val bitmap = ImageBitmap(10, 20)
        val independent = ImageBitmap(10, 20)
        fun image(value: ImageBitmap) = ReaderImage(0, listOf(1, 0), "cfi", "OPS/a.png", Rect.Zero, value)
        val pages = listOf(
            page(lines = listOf(line)),
            page(listOf(image(bitmap)), listOf(line), listOf(ReaderTextSlice(layout, Offset.Zero, 0f, 20f))),
            page(listOf(image(bitmap), image(independent)), listOf(line)),
            page(listOf(image(independent)), slices = listOf(ReaderTextSlice(layout, Offset.Zero, 20f, 40f))),
        )
        val regular = FontSourceKey("OPS/a.otf", FontWeight.Normal, FontStyle.Normal, false)
        val bold = regular.copy(weight = FontWeight.Bold)
        for (mask in 0 until (1 shl (pages.size - 1))) {
            val meter = ChapterPayloadMeter(chapter, 1234)
            var start = 0
            for (end in 1..pages.size) if (end == pages.size || mask and (1 shl (end - 1)) != 0) {
                meter.append(emptyList())
                meter.append(pages.subList(start, end))
                val fonts = if (end <= 1) mapOf(regular to 50L) else mapOf(regular to 50L, bold to 70L)
                assertEquals(estimateChapterPayload(chapter, pages.take(end), fonts, 1234), meter.estimate(fonts))
                start = end
            }
        }
        val noBitmap = estimateChapterPayload(chapter, listOf(page()), emptyMap())
        val twoBitmaps = estimateChapterPayload(chapter, listOf(page(listOf(image(bitmap), image(independent)))), emptyMap())
        assertEquals(2 * 800L + 2 * (144L + 2 * 4L + 3 * 2L), twoBitmaps.bytes - noBitmap.bytes)
    }

    @Test
    fun `画廊缓存估算包含全部帧并按布局和位图身份去重`() {
        val chapter = EpubChapter(0, "OPS/chapter.xhtml", EpubElement("html", emptyMap(), emptyList()), emptyList())
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
        val sharedLayout = measurer.measure(AnnotatedString("frame"))
        val separateLayout = measurer.measure(AnnotatedString("frame"))
        val sharedBitmap = ImageBitmap(10, 20)
        val independentBitmap = ImageBitmap(10, 20)
        fun line(layout: androidx.compose.ui.text.TextLayoutResult) = ReaderLine(
            0, 5, Rect(0f, 0f, 20f, 20f), 16f, emptyList(), emptyList(), false,
            null, null, 0, 5, layout, Offset.Zero,
        )
        fun image(bitmap: ImageBitmap) = ReaderImage(0, listOf(1, 0), "frame-cfi", "OPS/image.png", Rect(0f, 0f, 10f, 20f), bitmap)
        fun frame(page: ReaderPage, index: Int) = ReaderGalleryFrame(
            sourcePath = listOf(1, index), pages = listOf(page), pageTops = listOf(0f),
            usedHeight = 20f, imageResourcePath = "OPS/image.png",
        )
        val firstPage = page(listOf(image(sharedBitmap)), listOf(line(sharedLayout)))
        val repeatedPage = page(listOf(image(sharedBitmap)), listOf(line(sharedLayout)))
        val independentPage = page(listOf(image(independentBitmap)), listOf(line(separateLayout)))
        fun gallery(frames: List<ReaderGalleryFrame>) = ReaderGallery(
            sourcePath = listOf(1), firstCfi = "gallery-cfi", endCfi = "end-cfi", sourceText = "frameframe",
            startOffset = 0, endOffset = 10, rect = Rect(0f, 0f, 100f, 40f), scale = 1f,
            indicatorExtent = 24f, frames = frames,
        )

        val without = estimateChapterPayload(chapter, listOf(page()), emptyMap())
        val oneGallery = gallery(listOf(frame(firstPage, 0)))
        val sharedGallery = gallery(listOf(frame(firstPage, 0), frame(repeatedPage, 1)))
        val independentGallery = gallery(listOf(frame(firstPage, 0), frame(independentPage, 1)))
        val one = estimateChapterPayload(chapter, listOf(page(galleries = listOf(oneGallery))), emptyMap())
        val shared = estimateChapterPayload(chapter, listOf(page(galleries = listOf(sharedGallery))), emptyMap())
        val independent = estimateChapterPayload(chapter, listOf(page(galleries = listOf(independentGallery))), emptyMap())

        assertTrue(shared.bytes > one.bytes)
        assertTrue(one.bytes > without.bytes)
        assertEquals(800L + 128L + sharedLayout.layoutInput.text.length * 26L + sharedLayout.lineCount * 64L,
            independent.bytes - shared.bytes)
    }

    private fun page(
        images: List<ReaderImage> = emptyList(),
        lines: List<ReaderLine> = emptyList(),
        slices: List<ReaderTextSlice> = emptyList(),
        galleries: List<ReaderGallery> = emptyList(),
    ): ReaderPage = ReaderPage(0, "OPS/chapter.xhtml", 100, 100, 0, 0, "", null, null,
        lines, images, emptyList(), slices, galleries = galleries)
}
