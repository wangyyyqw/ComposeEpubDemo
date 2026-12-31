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
import dev.composeepub.demo.css.parseFontFace
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.FontSubsetResolver
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class CaptureBookFontsTest {
    @Test
    fun 采集保留字符分片解析并记录实际基础字体请求() {
        val directory = System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")
        assumeTrue("真实采集字体验证需设置 COMPOSE_EPUB_CAPTURE_FONTS", directory != null)
        val fonts = CaptureFonts(File(checkNotNull(directory)))
        val face = assertNotNull(parseFontFace("OPS/style.css", "font-family:Probe;src:url(probe.ttf);unicode-range:U+0041"))
        val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), listOf(face))
        try {
            fonts.withChapter(chapter, { EpubFont(it, "font/ttf", syntheticTrueTypeFont()) }) { resolve ->
                val families = listOf("Probe", "serif")
                assertNotNull(resolve(families))
                val subsets = resolve as FontSubsetResolver
                val projected = assertNotNull(subsets.project("A甲", CssStyle(fontFamilies = families)))
                assertEquals(1, projected.spanStyles.first().end)
            }
            assertTrue(listOf("serif") in fonts.requests)
        } finally { fonts.close() }
    }

    @Test
    fun `冻结声明保留未命中地址且资源身份取自本章字节`() {
        val directory = System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")
        assumeTrue("真实采集字体验证需设置 COMPOSE_EPUB_CAPTURE_FONTS", directory != null)
        val fonts = CaptureFonts(File(checkNotNull(directory)))
        try {
            // 独立 Dart 结果，含非 BMP 的 OPF 路径及未收录在归档中的第一个来源。
            val original = identity(fonts, "missing", 2)
            val face = original.faces.single()
            assertEquals("bi_7149d5debd57557e242f1c54d5fd599c5be2c737985f788d446c775b8485349e_书内黑", original.family)
            assertEquals("bi_face_f9527659532e71c880bfcec43101f83b316f93932e99f6caee83bcaa3126bfce", face.alias)
            assertEquals("bi_data_03625b73e677f54c5fed061400532cd6d53658862b1fcf11b2c82a61e3884d46", face.data)
            assertEquals(false, face.decoded)
            val changed = identity(fonts, "missing", 3)
            assertNotEquals(face.data, changed.faces.single().data)
            assertNotEquals(original.family, changed.family)
            val renamed = identity(fonts, "other", 2)
            assertEquals(face.data, renamed.faces.single().data)
            assertNotEquals(face.alias, renamed.faces.single().alias)
            assertNotEquals(original.family, renamed.family)
        } finally { fonts.close() }
    }

    private fun identity(fonts: CaptureFonts, missing: String, last: Byte): CaptureFontNames {
        val face = assertNotNull(parseFontFace("OPS/reader.css",
            "font-family:书内黑;src:url('fonts/$missing.woff2') format('woff2'),url('book.otf') format('opentype')"))
        val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()),
            listOf(face), EpubResourcePaths(listOf("OPS/book.otf")))
        return fonts.withChapter(chapter, { path ->
            assertEquals("OPS/book.otf", path)
            EpubFont(path, null, byteArrayOf(0, 1, last))
        }) { resolve ->
            assertTrue(fonts.embeddedNames("OPS/潮🌊.opf", chapter, 0).isEmpty())
            resolve(listOf("书内黑"))
            fonts.embeddedNames("OPS/潮🌊.opf", chapter, 0).getValue("书内黑")
        }
    }

    @Test
    fun `冻结首个非空损坏src终止选择而非改读下一字体且章节退出释放来源`() {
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
                    assertTrue(resolve is FontRunResolver, "采集回调须保留逐字形字体能力")
                    assertTrue((resolve as FontRunResolver).supportsFontRuns)
                    val family = assertNotNull(resolve(listOf("书内黑", "serif")))
                    val actual = fonts.resolver.resolve(family, FontWeight.Normal, FontStyle.Normal, FontSynthesis.None).value as FontLoadResult
                    assertTrue(assertNotNull(actual.typeface).familyName.contains("Serif"), "损坏首来源后由追加宋体补字")
                    val request = fonts.requests.values.single()
                    assertEquals("production-desktop-application-supply", request["mode"])
                    assertEquals("builtin_song", (request["loadedFamilies"] as List<*>).first())
                    assertTrue("书内黑" in request["unresolved"] as List<*>, "原生解码失败不能伪装已加载")
                    assertNull(request["chainLimitation"])
                }
            }
            assertEquals(listOf("broken.otf", "broken.otf"), reads,
                "退出章节后必须释放 lease，下次章节重新取得来源")
        } finally { fonts.close() }
    }
}
