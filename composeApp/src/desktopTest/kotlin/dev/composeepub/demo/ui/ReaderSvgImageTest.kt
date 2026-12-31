package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.readEpubImageSize
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.engine.EpubImageDecoder
import dev.composeepub.engine.EpubImageOptions
import java.util.Base64
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReaderSvgImageTest {
    private fun withSvgBook(entries: Map<String, ByteArray>, test: suspend (EpubBook) -> Unit) =
        withEpubBook(entries) { book -> runBlocking { test(book) } }

    private fun svg(attributes: String, body: String = "") =
        "<?xml version='1.0'?><!--封面--><svg xmlns='http://www.w3.org/2000/svg' $attributes>$body</svg>".encodeToByteArray()

    private val picture = svg("width='80' height='40' viewBox='10 10 40 20'",
        "<rect x='10' y='10' width='40' height='20' fill='red'/>" +
            "<g transform='translate(30 10)' fill='blue'><path d='M0 0H20V20H0Z'/></g>")

    @Test
    fun 仅探测根元素并按浏览器默认视口换算自然尺寸() {
        val cases = listOf(
            "width='600' height='800'" to IntSize(600, 800),
            "viewBox='0 0 80 40'" to IntSize(300, 150),
            "width='50' viewBox='0 0 80 40'" to IntSize(50, 25),
            "height='50' viewBox='0 0 80 40'" to IntSize(100, 50),
            "width='100%' height='100%' viewBox='0 0 300 600'" to IntSize(75, 150),
            "width='1in' height='12pt'" to IntSize(96, 16),
        )
        for ((attrs, size) in cases) assertEquals(size, readEpubImageSize(svg(attrs)), attrs)
        assertNull(readEpubImageSize(svg("width='0' height='10'")))
        assertNull(readEpubImageSize("<html>".encodeToByteArray() + picture))
        assertNull(readEpubImageSize("<!--".encodeToByteArray() + picture))
        assertNull(readEpubImageSize("<svg width='80' height='40'/>".encodeToByteArray()))
    }

    @Test
    fun 采样解码按目标尺寸和视框偏移绘制真实像素() {
        val plan = assertNotNull(planSvgImage(picture, 20, true))
        assertEquals(IntSize(80, 40), plan.sourceSize)
        assertEquals(IntSize(20, 10), plan.outputSize)
        assertEquals(800L, plan.peakEstimatedPixelBytes)
        val pixels = assertNotNull(plan.decode(picture)).toPixelMap()
        assertEquals(Color.Red, pixels[3, 4])
        assertEquals(Color.Blue, pixels[16, 4])
    }

    @Test
    fun 默认等比居中保留透明边而指定拉伸铺满() {
        for (mode in listOf("xMidYMid meet", "none")) {
            val bytes = svg("width='40' height='20' viewBox='0 0 10 10' preserveAspectRatio='$mode'",
                "<circle cx='5' cy='5' r='5' style='fill: red'/>")
            val pixels = assertNotNull(planSvgImage(bytes, null, false)?.decode(bytes)).toPixelMap()
            assertEquals(Color.Red, pixels[20, 10])
            assertEquals(if (mode == "none") Color.Red else Color.Transparent, pixels[5, 10])
        }
    }

    @Test
    fun 组变换和局部矩阵叠加时描边与百分比透明度保留() {
        val bytes = svg("width='80' height='40'", """
            <g transform="translate(10 0)" fill="red" fill-opacity="50%">
              <path transform="matrix(1 0 0 1 40 0)" d="M0 0H20V40H0Z"/>
              <path transform="rotate(90 20 20)" d="M10 20H30" stroke="blue" stroke-width="6"/>
            </g>""")
        val pixels = assertNotNull(planSvgImage(bytes, null, false)?.decode(bytes)).toPixelMap()
        assertEquals(.5f, pixels[60, 20].alpha, .01f)
        assertEquals(Color.Blue, pixels[30, 12])
        assertEquals(Color.Transparent, pixels[22, 20])
        assertEquals(Color.Transparent, pixels[10, 30])
    }

    @Test
    fun 包内和内嵌矢量图共用受管采样并保留命中() = runBlocking {
        val uri = "data:image/svg+xml;base64," + Base64.getEncoder().encodeToString(picture)
        val body = "<p>前</p><img src='shape.svg' width='20'/><img src='$uri' width='20'/><p>后</p>"
        val entries = displayBoxEntries(DisplayBoxBookSpec(body)) + ("OPS/shape.svg" to picture)
        val dir = displayBoxCacheDirectory()
        val resources = ReaderImageResources(dir, { null }, sampleImage = { _, _ -> null }, planImageDecode = { _, _ -> null })
        val lease = resources.imageLease(ReaderImageOwnerKind.Preparing)
        try {
            withSvgBook(entries) { book ->
                val prepared = ownershipPreparation(book, resources, lease)
                val pages = ownershipBind(book, prepared)
                val page = pages.single()
                assertEquals(2, page.images.size)
                val cfi = ChapterCfiIndex(book.loadChapter(0))
                for (image in page.images) {
                    val bitmap = assertNotNull(image.bitmap)
                    assertEquals(20, bitmap.width)
                    assertEquals(Color.Blue, bitmap.toPixelMap()[15, 5])
                    assertEquals(assertNotNull(image.cfi), page.hitTest(image.contentRect.center, cfi)?.cfi)
                }
                prepared.displayBoxes?.clear()
            }
        } finally {
            lease.close()
            resources.close()
            resources.awaitClosed()
            removeDisplayBoxCache(dir)
        }
    }

    @Test
    fun 不支持的内容和损坏路径保留缺图占位且不请求外部资源() = runBlocking {
        val invalid = listOf("<script/>", "<image href='https://example.invalid/x.png'/>", "<path d='M ?'/>", "<g>")
        val keys = invalid.indices.map { "bad$it.svg" }
        val entries = displayBoxEntries(DisplayBoxBookSpec("<p>前</p>" + keys.joinToString("") { "<img src='$it'/>" } + "<p>后</p>")) +
            keys.mapIndexed { index, name -> "OPS/$name" to svg("width='24' height='12'", invalid[index]) }
        val dir = displayBoxCacheDirectory()
        val resources = ReaderImageResources(dir, { null })
        try {
            withSvgBook(entries) { book ->
                val prepared = ownershipPreparation(book, resources, null)
                val page = ownershipDrafts(book, prepared).single()
                assertEquals(keys.size, page.images.size)
                assertTrue(page.images.all { it.bitmap == null && it.cfi != null },
                    page.images.map { Triple(it.resourcePath, it.bitmap != null, it.cfi) }.toString())
                assertEquals("前后", page.sourceText.replace("\uFFFC", ""))
            }
        } finally { resources.close(); removeDisplayBoxCache(dir) }
    }

    @Test
    fun 显式宿主拒绝或超出像素限额时不回退解码() = runBlocking {
        val options = EpubImageOptions(decoder = EpubImageDecoder({ null }))
        for (policy in listOf(ReaderImagePolicy(options), ReaderImagePolicy(maxEstimatedPixelBytes = 8))) {
            val dir = displayBoxCacheDirectory()
            val resources = ReaderImageResources(dir, { null }, policy)
            try {
                withSvgBook(displayBoxEntries(DisplayBoxBookSpec("<img src='picture.png'/>", picture))) { book ->
                    val chapter = book.loadChapter(0)
                    val images = resources.prepare(chapter.path, prepareChapterStyles(chapter)) { book.readResource(it) }
                    assertTrue(images.isEmpty())
                }
            } finally { resources.close(); removeDisplayBoxCache(dir) }
        }
    }
}
