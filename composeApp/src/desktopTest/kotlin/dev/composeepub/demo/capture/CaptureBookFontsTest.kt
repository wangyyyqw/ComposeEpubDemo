package dev.composeepub.demo.capture

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.FontLoadResult
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.FontMgr
import org.junit.Assume.assumeTrue

class CaptureBookFontsTest {
    @Test
    fun `桌面采集实际解码书内字体并在损坏来源后续试且章节退出释放来源`() {
        val directory = System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")
        assumeTrue("真实采集字体验证需设置 COMPOSE_EPUB_CAPTURE_FONTS", directory != null)
        val root = File(checkNotNull(directory))
        val fonts = CaptureFonts(root)
        val styled = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), listOf(
            CssFontFace("书内黑", listOf(CssFontSource.Resource("broken.otf"), CssFontSource.Resource("book.otf"))),
        ))
        val reads = mutableListOf<String>()
        try {
            repeat(2) {
                fonts.withChapter(styled, { path ->
                    reads += path
                    EpubFont(path, "font/otf", if (path == "broken.otf") byteArrayOf(0, 1, 2)
                        else File(root, "SourceHanSansSC-Bold.otf").readBytes())
                }) { resolve ->
                    val family = assertNotNull(resolve(listOf("书内黑", "serif")))
                    val actual = fonts.resolver.resolve(family, FontWeight.Normal, FontStyle.Normal, FontSynthesis.None).value as FontLoadResult
                    checkNotNull(FontMgr.default.makeFromFile(File(root, "SourceHanSansSC-Bold.otf").absolutePath)).use { expected ->
                        assertEquals(expected.familyName, assertNotNull(actual.typeface).familyName,
                            "采集须实际使用书内黑体而非默认宋体")
                        assertTrue(actual.typeface!!.isBold, "书内来源应为粗体文件")
                    }
                    val request = fonts.requests.values.single()
                    assertEquals("production-desktop-application-supply", request["mode"])
                    assertEquals("书内黑", (request["loadedFamilies"] as List<*>).first())
                    assertNull(request["chainLimitation"])
                }
            }
            assertEquals(listOf("broken.otf", "book.otf", "broken.otf", "book.otf"), reads,
                "退出章节后必须释放 lease，下次章节重新取得来源")
        } finally { fonts.close() }
    }
}
