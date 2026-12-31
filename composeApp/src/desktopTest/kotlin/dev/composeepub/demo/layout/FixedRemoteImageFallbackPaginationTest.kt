package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubSpineProperties
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class FixedRemoteImageFallbackPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val bitmap = ImageBitmap(300, 100)
    private val remoteUrl = "https://example.test/cover.png"

    @Test
    fun `固定版远程单图即使加载成功仍回普通流并保留图片CFI`() {
        val chapter = chapter(
            properties = "duokan-page-fullscreen",
            layout = EpubLayoutExtension(layout = EpubLayoutType.FixedPage),
        )
        val page = paginate(chapter).single()
        val image = page.images.single()

        assertSame(bitmap, image.bitmap)
        assertEquals(remoteUrl, image.resourcePath)
        assertNull(image.drawRect)
        assertEquals(3f, image.rect.width / image.rect.height, 0.01f)
        assertTrue(image.rect.height < page.viewportHeight)
        assertEquals(DocumentPoint(listOf(0, 0), null), ChapterCfiIndex(chapter).resolve(assertNotNull(image.cfi)))
    }

    @Test
    fun `重排章节显式整页生效而仅文件名为封面的远程图留在普通流`() {
        val explicit = paginate(chapter(properties = "duokan-page-fullscreen")).single().images.single()
        val ordinary = chapter()
        val image = paginate(ordinary).single().images.single()

        assertSame(bitmap, explicit.bitmap)
        assertNotNull(explicit.drawRect)
        assertNotNull(explicit.cfi)

        assertSame(bitmap, image.bitmap)
        assertNull(image.drawRect)
        assertNull(image.fullPagePaint)
        assertEquals(0f, image.contentRect.top)
        assertEquals(200f, image.contentRect.width)
        assertEquals(200f / 3f, image.contentRect.height, 0.01f)
        assertEquals(DocumentPoint(listOf(0, 0), null), ChapterCfiIndex(ordinary).resolve(assertNotNull(image.cfi)))
    }

    private fun paginate(chapter: EpubChapter): List<ReaderPage> = paginateChapter(
        chapter = chapter,
        styledRoot = styleChapter(chapter),
        viewportWidth = 200,
        viewportHeight = 200,
        textMeasurer = measurer,
        imageFor = { path ->
            assertEquals(remoteUrl, path)
            bitmap
        },
    )

    private fun chapter(
        properties: String? = null,
        layout: EpubLayoutExtension = EpubLayoutExtension.none,
    ): EpubChapter {
        val path = "OPS/full-page.xhtml"
        return EpubChapter(
            spineIndex = 0,
            path = path,
            root = EpubElement("html", emptyMap(), listOf(
                EpubElement("body", emptyMap(), listOf(img(remoteUrl))),
            )),
            styleSheets = listOf(EpubStyleSheet(path, "html,body { margin:0; padding:0 } img { display:block }")),
            spineProperties = EpubSpineProperties(properties?.split(Regex("\\s+")) ?: emptyList()),
            layoutExtension = layout,
        )
    }

    private fun img(src: String): EpubNode = EpubElement("img", mapOf("src" to src), emptyList())
}
