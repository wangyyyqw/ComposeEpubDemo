package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.layout.ReaderImage
import dev.composeepub.demo.layout.ReaderPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** T2只使用旧API和真实位图引用；同来源不等于同实际分配。 */
class ChapterSharedBitmapBudgetTest {
    @Test
    fun `两章共享实际分配只计一次而独立同尺寸分配各自计费`() {
        val bitmap = ImageBitmap(10, 20)
        val first = estimate(0, bitmap)
        val second = estimate(1, bitmap)
        val expected = first.bytes + second.bytes - 800L
        val budget = ChapterCacheBudget(expected)
        assertEquals(expected, budget.usage(mapOf(0 to first, 1 to second)).estimatedBytes)
        assertEquals(setOf(0, 1), budget.retained(mapOf(0 to first, 1 to second), setOf(0), 0))
        val independent = estimate(1, ImageBitmap(10, 20))
        assertEquals(first.bytes + independent.bytes,
            budget.usage(mapOf(0 to first, 1 to independent)).estimatedBytes)
        assertEquals(setOf(0), budget.retained(mapOf(0 to first, 1 to independent), setOf(0), 0))
    }

    @Test
    fun `正式跨页三类装饰及画廊的所有批次切分与跨章唯一估算一致`() {
        val body = "<div style='background-image:url(picture.png);border:6px solid;" +
            "border-image:url(picture.png) 12 repeat'><p style='page-break-after:always'>甲</p>" +
            "<p style='page-break-after:always'>乙</p><p>丙</p></div>" +
            "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'>" +
            "<img src='picture.png' width='20'/></div></div>"
        withDisplayBoxBook(DisplayBoxBookSpec(body, bodyStyle = "background-image:url(picture.png)")) { book ->
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal)
            try {
                val chapter = book.loadChapter(0)
                val styled = dev.composeepub.demo.css.prepareChapterStyles(chapter)
                val prepared = ReaderPageImagePreparation(resources.prepareWithMetadata(chapter, styled, androidx.compose.ui.unit.IntSize(200, 250),
                    probeArchive = { book.probeImageResource(it) }, readArchive = { book.readResource(it) }))
                val pages = ownershipDrafts(book, prepared)
                assertTrue(pages.size in 3..8)
                assertTrue(pages.any { it.backgrounds.any { b -> b.image != null } })
                assertTrue(pages.any { it.borders.any { b -> b.borderImage?.bitmap != null } })
                assertTrue(pages.all { it.authorPageBackgroundImage != null })
                assertTrue(pages.any { it.galleries.isNotEmpty() })
                val images = readerPageBitmaps(pages)
                assertEquals(1, images.size, "正文/全部装饰/帧实际共享一张原图")
                for (mask in 0 until (1 shl (pages.size - 1))) {
                    val meter = ChapterPayloadMeter(chapter)
                    var start = 0
                    for (end in 1..pages.size) if (end == pages.size || mask and (1 shl (end - 1)) != 0) {
                        meter.append(pages.subList(start, end))
                        assertEquals(estimateChapterPayload(chapter, pages.take(end), emptyMap()), meter.estimate(emptyMap()))
                        start = end
                    }
                }
                val first = estimateChapterPayload(chapter, pages, emptyMap())
                val second = estimateChapterPayload(chapter.copy(spineIndex = 1), pages, emptyMap())
                val uniquePixels = images.sumOf { it.estimatedBytes }
                assertEquals(first.bytes + second.bytes - uniquePixels,
                    ChapterCacheBudget().usage(mapOf(0 to first, 1 to second)).estimatedBytes)
                val lease = resources.imageLease(ReaderImageOwnerKind.Presenting).also { it.retain(pages) }
                assertEquals(uniquePixels, resources.imageUsage.estimatedBitmapBytes)
                lease.close()
                assertEquals(0, resources.imageUsage.bitmapCount)
            } finally { resources.close(); resources.awaitClosed(); removeDisplayBoxCache(directory) }
        }
    }

    private fun estimate(index: Int, bitmap: ImageBitmap): ChapterPayloadEstimate {
        val chapter = EpubChapter(index, "OPS/c$index.xhtml", EpubElement("body", emptyMap(), emptyList()), emptyList())
        val image = ReaderImage(0, listOf(0), "image", "OPS/shared.png", Rect(0f, 0f, 10f, 20f), bitmap)
        val page = ReaderPage(index, chapter.path, 100, 100, 0, 0, "", null, null,
            emptyList(), listOf(image), emptyList(), emptyList())
        return estimateChapterPayload(chapter, listOf(page), emptyMap())
    }
}
