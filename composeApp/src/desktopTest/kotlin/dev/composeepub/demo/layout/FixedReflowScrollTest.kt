package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.ui.DisplayBoxBookSpec
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 固定声明只作整页预判；正式 ZIP 回退普通构流后按真实流高进入连续滚动。 */
class FixedReflowScrollTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `四种固定声明含正文回退后紧凑且RawViewport仍保留原视口`() {
        for (layout in listOf("fixed-page", "comics-frame", "transverse-comic", "vertical-comic")) {
            withPages(DisplayBoxBookSpec("<p id='text'>固定声明的普通正文</p>", layout = layout)) { chapter, formal, raw ->
                assertEquals(layout, chapter.layoutExtension.layout.token)
                assertEquals("固定声明的普通正文", formal.sourceText)
                assertTrue(formal.lines.isNotEmpty())
                assertCompact(chapter, formal)
                assertTrue(raw.preserveScrollViewport)
                assertEquals(180f, ScrollChapterLayout.fromPages(0, listOf(raw)).extent)
                assertEquals(formal.flowExtent, raw.flowExtent)
                assertEquals(formal.sourceText, raw.sourceText)
            }
        }
    }

    @Test
    fun `固定版缺失单图回退后使用自然图片盒且来源不丢失`() {
        val spec = DisplayBoxBookSpec("<img src='absent.png' style='display:block;width:40px;height:24px'/>",
            flags = "duokan-page-fullscreen", layout = "fixed-page")
        withPages(spec) { chapter, formal, raw ->
            val image = formal.images.single()
            assertTrue(image.drawMissingPlaceholder)
            assertEquals(24f, image.rect.height)
            assertNotNull(image.cfi)
            assertCompact(chapter, formal)
            assertTrue(raw.preserveScrollViewport)
            assertEquals(180f, ScrollChapterLayout.fromPages(0, listOf(raw)).extent)
        }
    }

    @Test
    fun `显式OPF整页标记没有可用整页图时也按普通正文滚动`() {
        for (flags in listOf("duokan-page-fullscreen", "duokan-page-fitwindow",
            "duokan-page-fullscreen duokan-page-fitwindow")) {
            withPages(DisplayBoxBookSpec("<p>没有整页图的正文</p>", flags = flags)) { chapter, formal, raw ->
                assertTrue(chapter.spineProperties.fullScreen || chapter.spineProperties.fitWindow)
                assertCompact(chapter, formal)
                assertTrue(raw.preserveScrollViewport)
                assertEquals(180f, ScrollChapterLayout.fromPages(0, listOf(raw)).extent)
            }
        }
    }

    @Test
    fun `真实固定单图仍从独立整页路径保留视口和图片CFI`() {
        for (layout in listOf("fixed-page", "comics-frame", "transverse-comic")) {
            for (flags in listOf("", "duokan-page-fullscreen", "duokan-page-fitwindow")) {
                withPages(DisplayBoxBookSpec("<img src='picture.png'/>", flags = flags, layout = layout)) { chapter, formal, raw ->
                    for (page in listOf(formal, raw)) {
                        assertTrue(page.lines.isEmpty())
                        assertTrue(page.preserveScrollViewport)
                        assertNotNull(page.images.single().bitmap)
                        val cfi = assertNotNull(page.images.single().cfi)
                        val scroll = ScrollChapterLayout.fromPages(0, listOf(page))
                        assertEquals(180f, scroll.extent)
                        assertEquals(page.images, scroll.segments.single().content.images)
                        assertNotNull(ChapterScrollIndex(chapter, scroll).positionForCfi(cfi))
                    }
                }
            }
        }
    }

    @Test
    fun `固定声明回退和普通重排的画廊继续保留原视口`() {
        val body = "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'><p>甲</p></div>" +
            "<div class='duokan-image-gallery-cell'><p>乙</p></div></div>"
        for (layout in listOf(null, "fixed-page")) {
            withPages(DisplayBoxBookSpec(body, layout = layout)) { _, formal, raw ->
                for (page in listOf(formal, raw)) {
                    assertTrue(page.galleries.isNotEmpty())
                    val scroll = ScrollChapterLayout.fromPages(0, listOf(page))
                    assertEquals(180f, scroll.extent)
                    assertEquals(page.galleries, scroll.segments.single().content.galleries)
                }
            }
        }
    }

    @Test
    fun `普通reflow正文两种合同都保持自然流高与原文命中`() {
        withPages(DisplayBoxBookSpec("<p id='text'>普通重排正文</p>")) { chapter, formal, raw ->
            assertCompact(chapter, formal)
            assertCompact(chapter, raw)
            assertEquals(formal.flowExtent, raw.flowExtent)
        }
    }

    private fun assertCompact(chapter: EpubChapter, page: ReaderPage) {
        val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, listOf(page))
        val segment = scroll.segments.single()
        val content = segment.content
        assertEquals(page.flowExtent, segment.extent)
        assertFalse(page.preserveScrollViewport)
        assertTrue(segment.extent < 180f)
        assertEquals(page.sourceText, content.sourceText)
        assertEquals(page.firstOffset to page.endOffset, content.firstOffset to content.endOffset)
        assertEquals(page.firstCfi to page.endCfi, content.firstCfi to content.endCfi)
        assertEquals(page.lines, content.lines)
        assertEquals(page.images, content.images)
        val cfi = assertNotNull(page.firstCfi)
        assertNotNull(ChapterScrollIndex(chapter, scroll).positionForCfi(cfi))
        val index = ChapterCfiIndex(chapter)
        val ranges = page.boundsForRange(page.firstOffset, page.endOffset)
        assertEquals(ranges, content.boundsForRange(content.firstOffset, content.endOffset))
        for (rect in ranges) assertEquals(page.hitTest(rect.center, index), content.hitTest(rect.center, index))
    }

    private fun withPages(spec: DisplayBoxBookSpec, test: (EpubChapter, ReaderPage, ReaderPage) -> Unit) =
        withEpubBook(displayBoxEntries(spec)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            fun paginate(contract: ChapterLayoutContract) = paginateChapterWithImageMetadata(
                chapter, styled, 220, 180, measurer, trimTextEdges = false, checkCancellation = {},
                imageMetadataFor = { book.probeImageResource(it) }, layoutContract = contract,
                imageFor = { book.readResource(it)?.let(::decodeDisplayBoxOriginal) },
            ).single()
            test(chapter, paginate(ChapterLayoutContract.FrozenPublication), paginate(ChapterLayoutContract.RawViewport))
        }
}
