package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssBackgroundPosition
import dev.composeepub.demo.css.CssBackgroundRepeat
import dev.composeepub.demo.css.CssBackgroundSize
import dev.composeepub.demo.css.CssBorderImage
import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.layout.ReaderBackground
import dev.composeepub.demo.layout.ReaderBackgroundImage
import dev.composeepub.demo.layout.ReaderBorder
import dev.composeepub.demo.layout.ReaderBorderImage
import dev.composeepub.demo.layout.ReaderImage
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ChapterDecorationBudgetTest {
    private val chapter = EpubChapter(0, "OPS/chapter.xhtml", EpubElement("html", emptyMap(), emptyList()), emptyList())
    private val rect = Rect(0f, 0f, 10f, 20f)
    private val borderSpec = CssBorderImage("OPS/frame.png", 2f, 2f, 2f, 2f)

    @Test
    fun `块背景独自持有的位图按RGBA计费`() {
        val empty = estimate(listOf(page()))
        val small = estimate(listOf(page(backgrounds = listOf(background(ImageBitmap(1, 1))))))
        val large = estimate(listOf(page(backgrounds = listOf(background(ImageBitmap(10, 20))))))
        assertEquals(44L, small.bytes - empty.bytes)
        assertEquals(796L, large.bytes - small.bytes)
    }

    @Test
    fun `作者整页背景独自持有的位图按RGBA计费`() {
        val empty = estimate(listOf(page()))
        val small = estimate(listOf(page(authorBackground = backgroundImage(ImageBitmap(1, 1)))))
        val large = estimate(listOf(page(authorBackground = backgroundImage(ImageBitmap(10, 20)))))
        assertEquals(44L, small.bytes - empty.bytes)
        assertEquals(796L, large.bytes - small.bytes)
    }

    @Test
    fun `边框图独自持有的位图包括未绘制的slice续框仍计费`() {
        val missing = estimate(listOf(page(borders = listOf(border(null)))))
        val loaded = estimate(listOf(page(borders = listOf(border(ImageBitmap(10, 20))))))
        assertEquals(800L, loaded.bytes - missing.bytes)
        val empty = estimate(listOf(page()))
        assertEquals(96L, missing.bytes - empty.bytes)
    }

    @Test
    fun `正文图和三种装饰共用位图只计一次且补计各自规格`() {
        val bitmap = ImageBitmap(10, 20)
        val ordinary = estimate(listOf(page(images = listOf(image(bitmap)))))
        val decorated = estimate(listOf(page(
            images = listOf(image(bitmap)), backgrounds = listOf(background(bitmap)),
            authorBackground = backgroundImage(bitmap), borders = listOf(border(bitmap)),
        )))
        assertEquals(40L + 40L + 96L, decorated.bytes - ordinary.bytes)
    }

    @Test
    fun `同尺寸同像素的独立位图跨四种持有入口分别计费`() {
        val bitmaps = List(4) { ImageBitmap(10, 20) }
        bitmaps.drop(1).forEach { assertNotSame(bitmaps.first(), it) }
        val shared = estimate(listOf(page(
            images = listOf(image(bitmaps[0])), backgrounds = listOf(background(bitmaps[0])),
            authorBackground = backgroundImage(bitmaps[0]), borders = listOf(border(bitmaps[0])),
        )))
        val separate = estimate(listOf(page(
            images = listOf(image(bitmaps[0])), backgrounds = listOf(background(bitmaps[1])),
            authorBackground = backgroundImage(bitmaps[2]), borders = listOf(border(bitmaps[3])),
        )))
        assertEquals(3 * 800L, separate.bytes - shared.bytes)
    }

    @Test
    fun `装饰和正文跨稳定批次共享位图及规格仍与整章估算等值`() {
        val bitmap = ImageBitmap(10, 20)
        val background = backgroundImage(bitmap)
        val frame = border(bitmap)
        val independent = ImageBitmap(10, 20)
        val pages = listOf(
            page(backgrounds = listOf(ReaderBackground(null, rect, image = background))),
            page(authorBackground = background, borders = listOf(frame)),
            page(images = listOf(image(bitmap)), borders = listOf(frame)),
            page(authorBackground = backgroundImage(independent), borders = listOf(border(independent))),
        )
        for (mask in 0 until (1 shl (pages.size - 1))) {
            val meter = ChapterPayloadMeter(chapter)
            var start = 0
            for (end in 1..pages.size) if (end == pages.size || mask and (1 shl (end - 1)) != 0) {
                meter.append(emptyList())
                meter.append(pages.subList(start, end))
                assertEquals(estimate(pages.take(end)), meter.estimate(emptyMap()), "分批掩码 $mask，第 $end 页")
                start = end
            }
        }
    }

    @Test
    fun `装饰位图增载改变邻章准入但不拒绝超预算的固定当前章`() {
        val current = estimate(listOf(page()))
        val missing = estimate(listOf(page(borders = listOf(border(null)))))
        val loaded = estimate(listOf(page(borders = listOf(border(ImageBitmap(10, 20))))))
        val budget = ChapterCacheBudget(current.bytes + missing.bytes)
        assertEquals(setOf(0, 1), budget.retained(mapOf(0 to current, 1 to missing), setOf(0), 0))
        val chapters = mapOf(0 to current, 1 to loaded)
        assertEquals(setOf(0), budget.retained(chapters, setOf(0), 0))
        assertEquals(setOf(0, 1), ChapterCacheBudget(current.bytes + loaded.bytes).retained(chapters, setOf(0), 0))
        val tight = ChapterCacheBudget(loaded.bytes - 1)
        assertEquals(setOf(0), tight.retained(mapOf(0 to loaded, 1 to current), setOf(0), 0))
        assertTrue(tight.usage(mapOf(0 to loaded)).overBudget)
    }

    @Test
    fun `正式布局效果组中的正文图背景和边图共用同一位图计量入口`() {
        val content = EpubElement("div", emptyMap(), listOf(EpubElement(
            "img", mapOf("src" to "shared.png", "width" to "10", "height" to "20"), emptyList(),
        )))
        val actualChapter = EpubChapter(0, chapter.path,
            EpubElement("html", emptyMap(), listOf(EpubElement("body", emptyMap(), listOf(content)))),
            listOf(EpubStyleSheet(chapter.path, """
                body { margin:0; background-image:url(shared.png) }
                div { height:40px; background-image:url(shared.png); border:2px solid transparent;
                    border-image:url(shared.png) 25%; opacity:0.5; filter:blur(1px) }
            """.trimIndent())))
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        fun pages(bitmap: ImageBitmap) = paginateChapter(
            actualChapter, styleChapter(actualChapter), 240, 320, measurer, trimTextEdges = false, imageFor = { bitmap },
        )
        val bitmap = ImageBitmap(10, 20)
        val decorated = pages(bitmap)
        val page = decorated.single()
        assertSame(bitmap, assertNotNull(page.authorPageBackgroundImage).bitmap)
        assertTrue(page.backgrounds.any { it.image?.bitmap === bitmap })
        assertTrue(page.borders.any { it.borderImage?.bitmap === bitmap })
        assertSame(bitmap, page.images.single().bitmap)
        assertTrue(page.paintGroups.any { it.filters.isNotEmpty() })
        val small = estimateChapterPayload(actualChapter, pages(ImageBitmap(1, 1)), emptyMap())
        val large = estimateChapterPayload(actualChapter, decorated, emptyMap())
        assertEquals(796L, large.bytes - small.bytes)
    }

    private fun estimate(pages: List<ReaderPage>) = estimateChapterPayload(chapter, pages, emptyMap())

    private fun backgroundImage(bitmap: ImageBitmap) = ReaderBackgroundImage(
        bitmap, CssBackgroundRepeat.Repeat, CssBackgroundSize.Auto, CssBackgroundPosition(),
    )

    private fun background(bitmap: ImageBitmap) = ReaderBackground(null, rect, image = backgroundImage(bitmap))

    private fun border(bitmap: ImageBitmap?) = ReaderBorder(
        CssBorders(), rect, starts = false, ends = true, borderImage = ReaderBorderImage(borderSpec, bitmap),
    )

    private fun image(bitmap: ImageBitmap) = ReaderImage(0, listOf(0, 0), "image-cfi", "OPS/image.png", rect, bitmap)

    private fun page(
        images: List<ReaderImage> = emptyList(),
        backgrounds: List<ReaderBackground> = emptyList(),
        authorBackground: ReaderBackgroundImage? = null,
        borders: List<ReaderBorder> = emptyList(),
    ) = ReaderPage(0, chapter.path, 100, 100, 0, 0, "", null, null,
        emptyList(), images, backgrounds, emptyList(), borders, authorPageBackgroundImage = authorBackground)
}
