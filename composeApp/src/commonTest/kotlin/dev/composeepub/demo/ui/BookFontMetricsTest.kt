package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.layout.FontRunResolver
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class BookFontMetricsTest {
    @Test
    fun `从OpenType head和OS2表读取x高度比例`() {
        assertEquals(.514f, BookFontMetrics.xHeightRatio(font(1000, 514)))
    }

    @Test
    fun `拒绝损坏字体集合和缺失度量`() {
        assertNull(BookFontMetrics.xHeightRatio(byteArrayOf(0x74, 0x74, 0x63, 0x66)))
        assertNull(BookFontMetrics.xHeightRatio(font(1000, 514).copyOf(30)))
        assertNull(BookFontMetrics.xHeightRatio(font(1000, 0)))
    }

    @Test
    fun `同族先按run字重和斜体选face再查询指标且族名不区分大小写`() {
        val faces = listOf(
            CssFontFace("Mixed", listOf(CssFontSource.Resource("regular"))),
            CssFontFace("Mixed", listOf(CssFontSource.Resource("bold-italic")), 700..700, CssFontFaceStyle.Italic),
        )
        withResolver(faces, mapOf("regular" to font(1000, 430), "bold-italic" to font(1000, 670))) { resolver ->
            assertNotNull(resolver(listOf("mIxEd", "builtin_song")))
            assertEquals(.43f, resolver.xHeightRatio(listOf("MIXED"), FontWeight.Normal, FontStyle.Normal))
            assertEquals(.67f, resolver.xHeightRatio(listOf("mixed"), FontWeight.Bold, FontStyle.Italic))
        }
    }

    @Test
    fun `首选族缺指标时不借用后续字体或内置宋体指标`() {
        val faces = listOf(
            CssFontFace("Primary", listOf(CssFontSource.Resource("missing-metrics"))),
            CssFontFace("Fallback", listOf(CssFontSource.Resource("fallback"))),
        )
        withResolver(faces, mapOf("missing-metrics" to font(1000, 0), "fallback" to font(1000, 610))) { resolver ->
            assertNotNull(resolver(listOf("Primary", "Fallback", "builtin_song")))
            assertNull(resolver.xHeightRatio(listOf("Primary", "Fallback"), FontWeight.Normal, FontStyle.Normal))
            assertNull(resolver.xHeightRatio(listOf("Unknown", "Fallback"), FontWeight.Normal, FontStyle.Normal))
            assertEquals(.61f, resolver.xHeightRatio(listOf("Fallback"), FontWeight.Normal, FontStyle.Normal))
        }
    }

    @Test
    fun `内置规范名有固定指标而输入别名未知主族和空族保持缺失`() {
        val bytes = font(1000, 514)
        val application = ApplicationFontSupply(listOf(applicationAsset(bytes))) { bytes }
        for (supply in listOf(null, application)) {
            withResolver(application = supply) { resolver ->
                assertNotNull(resolver(listOf("builtin_song")))
                for (name in listOf("builtin_song", " BUILTIN_SONG ")) {
                    assertEquals(.514f, resolver.xHeightRatio(listOf(name), FontWeight.Bold, FontStyle.Italic))
                }
                for (families in listOf(emptyList(), listOf("serif"), listOf("宋体"),
                    listOf("Unknown", "builtin_song"), listOf("serif", "builtin_song"))) {
                    assertNull(resolver.xHeightRatio(families, FontWeight.Normal, FontStyle.Normal), families.toString())
                }
            }
        }
    }

    @Test
    fun `local宋体查规范名而书内同名face保留自己的指标`() {
        val faces = listOf(
            CssFontFace("Local", listOf(CssFontSource.Local("宋体"))),
            CssFontFace("builtin_song", listOf(CssFontSource.Resource("embedded"))),
            CssFontFace("serif", listOf(CssFontSource.Resource("alias-shadow"))),
        )
        withResolver(faces, mapOf("embedded" to font(1000, 610), "alias-shadow" to font(1000, 570))) { resolver ->
            assertNotNull(resolver(listOf("Local", "builtin_song")))
            assertEquals(.514f, resolver.xHeightRatio(listOf("Local"), FontWeight.Normal, FontStyle.Normal))
            assertEquals(.61f, resolver.xHeightRatio(listOf("BUILTIN_SONG"), FontWeight.Normal, FontStyle.Normal))
            assertEquals(.57f, resolver.xHeightRatio(listOf("serif"), FontWeight.Normal, FontStyle.Normal))
        }
    }

    private fun withResolver(
        faces: List<CssFontFace> = emptyList(), resources: Map<String, ByteArray> = emptyMap(),
        application: ApplicationFontSupply? = null,
        block: (FontRunResolver) -> Unit,
    ) {
        val fonts = BookFonts(applicationFonts = application, buildChain = { FontFamily.Default },
            systemFont = { _, _, _ -> null }) { request ->
            LoadedBookFont(object : Font {
                override val weight = request.weight
                override val style = request.style
            }) {}
        }
        val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), faces)
        val lease = fonts.chapterLease(chapter) { path -> resources[path]?.let { EpubFont(path, "font/ttf", it) } }
        try { block(assertIs<FontRunResolver>(lease.resolve)) } finally { lease.close(); fonts.close() }
    }

    private fun font(unitsPerEm: Int, xHeight: Int): ByteArray {
        val bytes = ByteArray(186)
        bytes.put32(0, 0x00010000)
        bytes.put16(4, 2)
        bytes.put32(12, "head")
        bytes.put32(20, 44)
        bytes.put32(28, "OS/2")
        bytes.put32(36, 98)
        bytes.put16(62, unitsPerEm)
        bytes.put16(98, 2)
        bytes.put16(184, xHeight)
        return bytes
    }

    private fun ByteArray.put16(offset: Int, value: Int) {
        this[offset] = (value shr 8).toByte()
        this[offset + 1] = value.toByte()
    }

    private fun ByteArray.put32(offset: Int, value: Long) {
        for (shift in 0..3) this[offset + shift] = (value shr (24 - shift * 8)).toByte()
    }

    private fun ByteArray.put32(offset: Int, tag: String) {
        put32(offset, tag.encodeToByteArray().fold(0L) { value, byte -> (value shl 8) or (byte.toInt() and 0xff).toLong() })
    }
}
