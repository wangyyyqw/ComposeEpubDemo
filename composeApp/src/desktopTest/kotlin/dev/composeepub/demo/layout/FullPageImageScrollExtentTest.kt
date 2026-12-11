package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.hitTest
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.Image

/** 冻结 Flutter 的全页背景块在连续模式保留正文视口高，普通作者尺寸图仍按流高紧凑。 */
class FullPageImageScrollExtentTest {
    @Test
    fun `正式ZIP自动横竖单图保留正文视口和真实图片来源`() {
        for (size in listOf(IntSize(100, 20), IntSize(100, 200))) {
            withEpubBook(scrollImageEntries(size)) { book ->
                val chapter = book.loadChapter(0)
                val page = paginateScrollImage(book, chapter)
                val layout = ScrollChapterLayout.fromPages(0, listOf(page))
                val segment = layout.segments.single()
                assertEquals(180f, segment.extent)
                assertEquals(180, segment.content.viewportHeight)
                assertEquals(180f, layout.extent)
                assertEquals(180f, layout.offsetOfPage(1))
                assertEquals(0, layout.pageAtOffset(179.75f))
                assertTrue(page.preserveScrollViewport)
                if (size.width > size.height) assertTrue(page.images.single().rect.bottom < segment.extent)
                assertScrollImageCoordinates(chapter, page, layout)
            }
        }
    }

    @Test
    fun `正式ZIP显式适配满屏和固定页继续保留切片高度`() {
        val cases = listOf(
            "duokan-page-fitwindow" to null,
            "duokan-page-fullscreen" to null,
            "duokan-page-fullscreen duokan-page-fitwindow" to null,
            "" to "fixed-page",
        )
        for ((flags, layoutType) in cases) {
            withEpubBook(scrollImageEntries(IntSize(100, 20), flags, layoutType)) { book ->
                val chapter = book.loadChapter(0)
                val page = paginateScrollImage(book, chapter)
                val layout = ScrollChapterLayout.fromPages(0, listOf(page))
                assertTrue(page.preserveScrollViewport)
                assertEquals(180f, layout.segments.single().extent)
                assertEquals(180, layout.segments.single().content.viewportHeight)
                assertScrollImageCoordinates(chapter, page, layout)
            }
        }
    }

    @Test
    fun `普通作者尺寸图仍紧凑为60像素并保留原文命中`() = withEpubBook(
        scrollImageEntries(IntSize(100, 20), authoredSize = true),
    ) { book ->
        val chapter = book.loadChapter(0)
        val page = paginateScrollImage(book, chapter)
        val layout = ScrollChapterLayout.fromPages(0, listOf(page))
        val segment = layout.segments.single()
        val image = segment.content.images.single()
        assertFalse(page.preserveScrollViewport)
        assertNull(image.fullPagePaint)
        assertEquals(Size(300f, 60f), image.rect.size)
        assertEquals(Size(45f, 60f), assertNotNull(image.drawRect).size)
        assertEquals(image.drawRect, image.contentRect)
        assertEquals(60f, segment.extent)
        assertEquals(60, segment.content.viewportHeight)
        assertNull(segment.content.hitTest(
            Offset(image.contentRect.right + 1f, image.contentRect.center.y), ChapterCfiIndex(chapter),
        ))
        assertScrollImageCoordinates(chapter, page, layout)
    }

}

private fun paginateScrollImage(book: EpubBook, chapter: EpubChapter): ReaderPage {
    val bitmap = decodeScrollImage(assertNotNull(book.readResource("OPS/figure.png")))
    return paginateChapterWithImageMetadata(
        chapter, prepareChapterStyles(chapter).root, 300, 180,
        TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr),
        checkCancellation = {}, imageMetadataFor = { book.probeImageResource(it) },
        layoutContract = ChapterLayoutContract.FrozenPublication,
        imageFor = { assertEquals("OPS/figure.png", it); bitmap },
    ).single()
}

private fun assertScrollImageCoordinates(chapter: EpubChapter, original: ReaderPage, layout: ScrollChapterLayout) {
    val segment = layout.segments.single()
    val image = segment.content.images.single()
    val originalImage = original.images.single()
    val cfi = assertNotNull(image.cfi)
    val cfiIndex = ChapterCfiIndex(chapter)
    assertEquals(originalImage.rect, image.rect)
    assertEquals(originalImage.drawRect, image.drawRect)
    assertEquals(originalImage.domPath, image.domPath)
    assertSame(originalImage.bitmap, assertNotNull(image.bitmap))
    assertEquals(original.firstCfi, segment.content.firstCfi)
    assertEquals(original.endCfi, segment.content.endCfi)
    assertEquals(original.sourceText, segment.content.sourceText)
    assertEquals(chapter.resolveFragment("figure"), image.domPath)
    assertEquals(DocumentPoint(assertNotNull(image.domPath), null), cfiIndex.resolve(cfi))
    val hit = assertNotNull(segment.content.hitTest(image.contentRect.center, cfiIndex))
    assertEquals(cfi, hit.cfi)
    assertEquals(image.contentRect.intersect(Rect(
        0f, 0f, segment.content.viewportWidth.toFloat(), segment.content.viewportHeight.toFloat(),
    )), hit.rect)
    val index = ChapterScrollIndex(chapter, layout)
    val anchor = assertNotNull(index.positionForCfi(cfi))
    assertEquals(segment.pageIndex, anchor.pageIndex)
    assertEquals(image.rect.top, anchor.offset)
    assertEquals(anchor, index.positionForCfi(assertNotNull(index.cfiAt(anchor.pageIndex, anchor.offset))))
}

private fun scrollImageEntries(
    imageSize: IntSize,
    flags: String = "",
    layout: String? = null,
    authoredSize: Boolean = false,
): Map<String, ByteArray> = buildMap {
    val dimensions = if (authoredSize) "width='45' height='60'" else ""
    put("mimetype", "application/epub+zip".encodeToByteArray())
    put("META-INF/container.xml", "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray())
    put("OPS/book.opf", """<package><manifest><item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/><item id="image" href="figure.png" media-type="image/png"/></manifest><spine><itemref idref="chapter" properties="$flags"/></spine></package>""".encodeToByteArray())
    put("OPS/chapter.xhtml", """<html xmlns="http://www.w3.org/1999/xhtml"><head><style>body { margin:0; padding:0 } img { display:block; margin:0 }</style></head><body><img id="figure" src="figure.png" $dimensions/></body></html>""".encodeToByteArray())
    put("OPS/figure.png", ByteArrayOutputStream().also { output ->
        val image = BufferedImage(imageSize.width, imageSize.height, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until image.height) for (x in 0 until image.width) image.setRGB(x, y, 0xff386641.toInt())
        check(ImageIO.write(image, "png", output))
    }.toByteArray())
    if (layout != null) put("META-INF/duokan-extension.xml", """<duokan-extension><display-options><layout value="$layout"/></display-options></duokan-extension>""".encodeToByteArray())
}

private fun decodeScrollImage(bytes: ByteArray): ImageBitmap = Image.makeFromEncoded(bytes).toComposeImageBitmap()
