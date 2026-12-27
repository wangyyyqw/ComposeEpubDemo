package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ChapterLayoutContract
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.layout.paginateChapterWithImageMetadata
import dev.composeepub.demo.position.progressBookEntries
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue

class FontVariantPaintControlTest {
    @Test
    fun 核对小型大写字形和压缩字宽() {
        val file = File(System.getenv("COMPOSE_EPUB_STRETCH_FONT") ?: "/System/Library/Fonts/SFNS.ttf")
        assumeTrue("缺少对照字体", file.isFile && file.canRead())
        val bytes = file.readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assumeTrue("对照字体摘要不符", digest == "44890958f3e0b997028121ed7c7a789f3f5cce227c7a93ce8f86ec0db26da571")
        val supply = ApplicationFontSupply(listOf(ApplicationFontAsset("SFNS.ttf", "builtin_song", 400,
            FontStyle.Normal, bytes.size.toLong(), digest))) { bytes }
        val platform = desktopReaderFontPlatform(supply)
        val resolver = platform.createResolver()
        val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
        val fonts = platform.bookFonts(lazyOf(resolver))
        val lower = "hamburg"
        val upper = "HAMBURG"
        val inputs = listOf("plain" to lower, "small" to lower, "plain" to upper, "small" to upper,
            "all" to upper, "small" to "<span class='reset'>$lower</span>", "condensed" to lower)
        val body = inputs.joinToString("") { (mode, content) -> "<p class='$mode'>$content</p>" }
        val css = "html,body,p{padding:0;margin:0}p{break-before:page;font-family:builtin_song;" +
            "font-size:40px;line-height:52px;text-align:left;color:black}" +
            ".small{font-variant:small-caps}.all{font-variant-caps:all-small-caps}" +
            ".reset{font-variant-caps:normal}.condensed{font-stretch:condensed}"
        try {
            withEpubBook(progressBookEntries(listOf(body), css)) { book ->
                val chapter = book.loadChapter(0)
                val root = styleChapter(chapter, baseLineHeight = null)
                val lease = fonts.chapterLease(StyledChapter(root, emptyList())) { error("对照只使用应用字体") }
                try {
                    val pages = paginateChapterWithImageMetadata(chapter, root, 360, 100, measurer,
                        fontFamilyFor = lease.resolve, trimTextEdges = false, checkCancellation = {},
                        layoutContract = ChapterLayoutContract.FrozenPublication)
                    assertEquals(listOf(lower, lower, upper, upper, upper, lower, lower), pages.map { it.sourceText })
                    assertEquals(setOf("SFNS.ttf"), lease.sourceBytes.keys.map { it.path }.toSet())
                    verifyInk(pages)
                } finally { lease.close() }
            }
        } finally { fonts.close() }
    }

    private fun verifyInk(pages: List<ReaderPage>) {
        val ink = pages.map(::inkPixels)
        assertTrue(ink.all { it.isNotEmpty() })
        assertTrue(ink[1] != ink[0], "小型大写替换小写字形")
        assertEquals(ink[2], ink[3], "小型大写保留原有大写字形")
        assertTrue(ink[4] != ink[2], "全小型大写也替换大写字形")
        assertTrue(ink[1] == ink[4], "同一单词转为小型大写后应呈现相同字形")
        assertEquals(ink[0], ink[5], "行内 normal 恢复原字形")
        assertTrue(pages[6].lines.single().rect.width < pages[0].lines.single().rect.width - 1f)
        assertTrue(ink[6].maxOf { it % 360 } < ink[0].maxOf { it % 360 } - 1, "压缩后实际墨迹应更窄")
    }

    private fun inkPixels(page: ReaderPage): Set<Int> = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            drawRect(Color.White)
            drawReaderPage(page)
        }
        Bitmap().use { bitmap ->
            check(bitmap.allocPixels(surface.imageInfo))
            surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
            buildSet {
                for (y in 0 until page.viewportHeight) for (x in 0 until page.viewportWidth) {
                    if ((bitmap.getColor(x, y) and 255) < 128) add(y * page.viewportWidth + x)
                }
            }
        }
    }
}
