package dev.composeepub.demo.layout

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssFontFeatureSetting
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.ui.FontResourceData
import dev.composeepub.demo.ui.ReaderFontPlatform
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 静态字体指标入口回归；不把未知或 CFF 字体误当作可验证轮廓。 */
class PunctuationFontMetricsTest {
    @Test
    fun `未知或CFF字体不提供轮廓指标而不影响正常解析`() {
        val directory = System.getenv("EPUB_READER_FONTS_DIR")
        if (directory == null) {
            assertNull(PunctuationFontFace.parse(byteArrayOf(0, 1, 0, 0)))
            return
        }
        val file = File(directory, "MoyuSerif-Regular.otf")
        assertTrue(file.isFile)
        val bytes = file.readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        assertEquals("31769352272eb94d5544821db34c933850eb37f534fe708c1912ff2335bf5ec8", digest)
        // 冻结指标解析器只接受可独立核实的静态 TrueType 简单轮廓，CFF 不应回退猜测。
        assertNull(PunctuationFontFace.parse(bytes))
    }

    @Test
    fun `损坏字体和空标点输入安全返回缺失`() {
        val samples = listOf(
            byteArrayOf(),
            byteArrayOf(0x74, 0x74, 0x63, 0x66),
            ByteArray(128) { it.toByte() },
        )
        for (bytes in samples) assertNull(PunctuationFontFace.parse(bytes))
    }

    @Test
    fun `同一平台跨会话按字节共享检查结果且内容变动时重新取得轮廓`() {
        val platform = desktopReaderFontPlatform()
        fun inspect(owner: ReaderFontPlatform, bytes: ByteArray): PunctuationFontFace {
            val fonts = owner.bookFonts(lazy { error("纯指标检查不能实例化原生字体") })
            try {
                return assertNotNull(fonts.inspections.inspect(FontResourceData(bytes)).punctuation)
            } finally { fonts.close() }
        }
        val first = inspect(platform, font())
        assertSame(first, inspect(platform, font()))
        assertNotSame(first, inspect(desktopReaderFontPlatform(), font()))
        val changed = inspect(platform, font(FontSpec(left = 100)))
        assertEquals(.1f, assertNotNull(changed.metrics('，'.code, 400, false)).leftBearingRatio)
        assertEquals(.25f, assertNotNull(first.metrics('，'.code, 400, false)).leftBearingRatio)
    }

    @Test
    fun `简单轮廓经cmap4两种寻址及cmap12得到同一真实字形比例`() {
        for (cmap in Cmap.entries) {
            val face = assertNotNull(PunctuationFontFace.parse(font(FontSpec(cmap = cmap))), cmap.name)
            val metrics = assertNotNull(face.metrics('，'.code, 400, false), cmap.name)
            assertEquals(1f, metrics.advanceRatio, cmap.name)
            assertEquals(.25f, metrics.leftBearingRatio, cmap.name)
            assertEquals(.25f, metrics.rightBearingRatio, cmap.name)
            assertNull(face.metrics('。'.code, 400, false), "不能把未映射的标点借给同一字形")
        }
    }

    @Test
    fun `OS2的实际粗斜face可用而普通face拒绝合成粗体和斜体`() {
        val regular = assertNotNull(PunctuationFontFace.parse(font()))
        assertNotNull(regular.metrics('，'.code, 500, false))
        assertNull(regular.metrics('，'.code, 600, false))
        assertNull(regular.metrics('，'.code, 400, true))

        val boldItalic = assertNotNull(PunctuationFontFace.parse(font(FontSpec(weight = 700, selection = 1))))
        assertNotNull(boldItalic.metrics('，'.code, 700, true))
        assertNull(boldItalic.metrics('，'.code, 700, false))
        val medium = assertNotNull(PunctuationFontFace.parse(font(FontSpec(weight = 500))))
        assertNull(medium.metrics('，'.code, 600, false))
        val semibold = assertNotNull(PunctuationFontFace.parse(font(FontSpec(weight = 600))))
        assertNotNull(semibold.metrics('，'.code, 700, false))
    }

    @Test
    fun `没有OS2时head的粗体位和斜体位独立决定face`() {
        for (macStyle in 0..3) {
            val face = assertNotNull(PunctuationFontFace.parse(font(FontSpec(weight = null, macStyle = macStyle))))
            val italic = macStyle and 2 != 0
            val weight = if (macStyle and 1 != 0) 700 else 400
            assertNotNull(face.metrics('，'.code, weight, italic), "macStyle=$macStyle")
            assertNull(face.metrics('，'.code, weight, !italic), "macStyle=$macStyle")
            if (weight == 400) assertNull(face.metrics('，'.code, 700, italic))
        }
        val os2Wins = assertNotNull(PunctuationFontFace.parse(font(FontSpec(macStyle = 3))))
        assertNotNull(os2Wins.metrics('，'.code, 400, false))
        assertNull(os2Wins.metrics('，'.code, 700, true))
    }

    @Test
    fun `布局表变化表斜置标记与复合轮廓不冒充静态简单字形`() {
        for (tag in listOf("GSUB", "GPOS", "kern", "fvar", "gvar", "avar", "HVAR", "MVAR", "cvar", "CFF ", "CFF2")) {
            assertNull(PunctuationFontFace.parse(font(FontSpec(extraTable = tag))), tag)
        }
        assertNull(PunctuationFontFace.parse(font(FontSpec(selection = 0x200))))
        assertNull(PunctuationFontFace.parse(font(FontSpec(composite = true))))
    }

    @Test
    fun `原生halt优先于轮廓回退并保留有效run字形样式`() {
        val span = SpanStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold,
            fontStyle = FontStyle.Italic, fontFeatureSettings = "liga 0, kern 1")
        val probes = mutableListOf<SpanStyle>()
        val result = PunctuationFontMetrics.measure("，", style(text = span), advanceOf = { candidate ->
            probes += candidate
            if (candidate.fontFeatureSettings.orEmpty().contains("halt")) 12f else 20f
        }, face = face())
        assertEquals(PunctuationMetrics(20f, 8f, true), result)
        assertEquals(listOf(span, span.copy(fontFeatureSettings = "liga 0, kern 1, halt")), probes)
    }

    @Test
    fun `作者显式halt零值和启用值均只测一次且不再压缩`() {
        for (value in listOf(0L, 1L)) {
            val css = CssStyle(fontFeatureSettings = listOf(CssFontFeatureSetting("halt", value)))
            val span = SpanStyle(fontSize = 20.sp, fontFeatureSettings = "halt $value")
            val probes = mutableListOf<SpanStyle>()
            val result = PunctuationFontMetrics.measure("，", style(css, span), advanceOf = {
                probes += it
                20f
            }, face = face())
            assertEquals(PunctuationMetrics(20f, 0f, false), result)
            assertEquals(listOf(span), probes)
        }
    }

    @Test
    fun `原生halt要求全角advance显著减宽并保留至少四成占宽`() {
        val cases = listOf(
            Triple(20f, 8f, PunctuationMetrics(20f, 12f, true)),
            Triple(17.99f, 10f, PunctuationMetrics(17.99f, 0f, false)),
            Triple(20f, 19.995f, PunctuationMetrics(20f, 0f, false)),
            Triple(20f, 7.99f, PunctuationMetrics(20f, 0f, false)),
        )
        for ((normal, half, expected) in cases) {
            val measured = PunctuationFontMetrics.measure("，", style(), advanceOf = {
                if (it.fontFeatureSettings.orEmpty().contains("halt")) half else normal
            })
            assertEquals(expected, measured, "normal=$normal, halt=$half")
        }
    }

    @Test
    fun `无halt时按真实简单轮廓双侧留白回退且使用最终字号`() {
        val result = PunctuationFontMetrics.measure("，", style(CssStyle(fontSize = 40f)),
            advanceOf = { 20f }, face = face())
        assertEquals(20f, result.advance)
        assertEquals(8.4f, result.reduction, .0001f)
        assertFalse(result.halfWidth)

        val shortAdvance = face(FontSpec(advance = 900, left = 225, inkWidth = 450))
        val boundary = PunctuationFontMetrics.measure("，", style(), advanceOf = { 18f }, face = shortAdvance)
        assertEquals(7.4f, boundary.reduction, .0001f)
        assertFalse(boundary.halfWidth)
    }

    @Test
    fun `轮廓回退允许百分之一em的advance误差但拒绝越界或未知字形`() {
        val large = style(text = SpanStyle(fontSize = 100.sp, fontFeatureSettings = ""))
        val inside = PunctuationFontMetrics.measure("，", large, advanceOf = { 101f }, face = face())
        assertEquals(42f, inside.reduction, .0001f)
        val outside = PunctuationFontMetrics.measure("，", large, advanceOf = { 101.01f }, face = face())
        assertEquals(0f, outside.reduction)
        assertEquals(0f, PunctuationFontMetrics.measure("。", style(), advanceOf = { 20f }, face = face()).reduction)
        assertEquals(0f, PunctuationFontMetrics.measure("，", style(), advanceOf = { 20f }).reduction)
    }

    @Test
    fun `轮廓回退拒绝有效特性负字距变化宽度和不匹配face`() {
        val disallowed = listOf(
            style(text = SpanStyle(fontSize = 20.sp, fontFeatureSettings = "smcp")),
            style(text = SpanStyle(fontSize = 20.sp, fontFeatureSettings = "liga 0")),
            style(text = SpanStyle(fontSize = 20.sp, fontFeatureSettings = "kern 0")),
            style(CssStyle(letterSpacing = -.1f)),
            style(CssStyle(fontStretch = 75f)),
            style(CssStyle(fontWeight = 700)),
            style(CssStyle(italic = true)),
            style(text = SpanStyle(fontSize = 0.sp, fontFeatureSettings = "")),
        )
        for (candidate in disallowed) {
            val result = PunctuationFontMetrics.measure("，", candidate, advanceOf = { 20f }, face = face())
            assertEquals(0f, result.reduction, candidate.toString())
            assertFalse(result.halfWidth)
        }
        val cramped = face(FontSpec(left = 30, inkWidth = 940))
        assertEquals(0f, PunctuationFontMetrics.measure("，", style(), advanceOf = { 20f }, face = cramped).reduction)
    }

    private fun face(spec: FontSpec = FontSpec()): PunctuationFontFace =
        assertNotNull(PunctuationFontFace.parse(font(spec)))

    private fun style(
        css: CssStyle = CssStyle(),
        text: SpanStyle = SpanStyle(fontSize = 20.sp, fontFeatureSettings = ""),
    ) = SpacingStyle(css, text, 0f)

    private enum class Cmap { Format4Delta, Format4GlyphArray, Format12 }

    private data class FontSpec(
        val cmap: Cmap = Cmap.Format4Delta,
        val weight: Int? = 400,
        val selection: Int = 0,
        val macStyle: Int = 0,
        val extraTable: String? = null,
        val composite: Boolean = false,
        val advance: Int = 1000,
        val left: Int = 250,
        val inkWidth: Int = 500,
    )

    /** 只在内存中生成两字形 sfnt；逗号是四点矩形，未映射字形为空。 */
    private fun font(spec: FontSpec = FontSpec()): ByteArray {
        val glyph = glyph(spec)
        val tables = linkedMapOf(
            "head" to ByteArray(54).apply {
                put32(0, 0x00010000); put32(12, 0x5F0F3CF5)
                put16(18, 1000); put16(44, spec.macStyle)
            },
            "hhea" to ByteArray(36).apply { put32(0, 0x00010000); put16(34, 2) },
            "maxp" to ByteArray(32).apply { put32(0, 0x00010000); put16(4, 2) },
            "hmtx" to ByteArray(8).apply {
                put16(0, 1000); put16(4, spec.advance); put16(6, spec.left)
            },
            "loca" to ByteArray(6).apply { put16(4, glyph.size / 2) },
            "glyf" to glyph,
            "cmap" to cmap(spec.cmap),
        )
        spec.weight?.let { weight -> tables["OS/2"] = ByteArray(64).apply {
            put16(4, weight); put16(62, spec.selection)
        } }
        spec.extraTable?.let { tables[it] = byteArrayOf(0) }
        val directoryEnd = 12 + tables.size * 16
        val bytes = ByteArray(directoryEnd + tables.values.sumOf { (it.size + 3) and -4 })
        bytes.put32(0, 0x00010000)
        bytes.put16(4, tables.size)
        var offset = directoryEnd
        tables.entries.forEachIndexed { index, (tag, data) ->
            val entry = 12 + index * 16
            tag.forEachIndexed { letter, char -> bytes[entry + letter] = char.code.toByte() }
            bytes.put32(entry + 8, offset); bytes.put32(entry + 12, data.size)
            data.copyInto(bytes, offset)
            offset += (data.size + 3) and -4
        }
        return bytes
    }

    private fun glyph(spec: FontSpec): ByteArray = ByteArray(if (spec.composite) 18 else 34).apply {
        put16(0, if (spec.composite) -1 else 1)
        put16(2, spec.left); put16(6, spec.left + spec.inkWidth); put16(8, 800)
        if (spec.composite) put16(10, 3) else {
            put16(10, 3)
            for (offset in 14..17) this[offset] = 1
            listOf(spec.left, spec.inkWidth, 0, -spec.inkWidth, 0, 0, 800, 0)
                .forEachIndexed { index, delta -> put16(18 + index * 2, delta) }
        }
    }

    private fun cmap(format: Cmap): ByteArray {
        val table = if (format == Cmap.Format12) ByteArray(28).apply {
            put16(0, 12); put32(4, size); put32(12, 1)
            put32(16, '，'.code); put32(20, '，'.code); put32(24, 1)
        } else ByteArray(if (format == Cmap.Format4Delta) 32 else 34).apply {
            put16(0, 4); put16(2, size); put16(6, 4); put16(8, 4); put16(10, 1)
            put16(14, '，'.code); put16(16, 0xffff)
            put16(20, '，'.code); put16(22, 0xffff); put16(26, 1)
            if (format == Cmap.Format4Delta) put16(24, 1 - '，'.code)
            else { put16(28, 4); put16(32, 1) }
        }
        return ByteArray(12 + table.size).apply {
            put16(2, 1); put16(4, 3); put16(6, if (format == Cmap.Format12) 10 else 1)
            put32(8, 12); table.copyInto(this, 12)
        }
    }

    private fun ByteArray.put16(offset: Int, value: Int) {
        this[offset] = (value shr 8).toByte()
        this[offset + 1] = value.toByte()
    }

    private fun ByteArray.put32(offset: Int, value: Int) {
        repeat(4) { index -> this[offset + index] = (value shr (24 - index * 8)).toByte() }
    }
}
