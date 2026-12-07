package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue

/** 外置四款冻结字体：COMPOSE_EPUB_CAPTURE_FONTS 指向 test_fonts，不向源码仓提交资产。 */
class DesktopBookFontsTest {
    @Test
    fun `正式macOS书内链按族顺序和真实缺字绘制且保留任意字重斜体`() {
        val fixture = DesktopFontFixture(frozenFonts())
        try {
            fixture.assertCoverage()
            val lease = fixture.fonts.chapterLease(fixture.chapter, fixture::read)
            try {
                for (names in listOf(listOf("书宋", "书黑"), listOf("书黑", "书宋"))) {
                    val family = assertNotNull(lease.resolve(names))
                    for ((weight, style) in desktopFontStyles) for (text in listOf("甲", "炷")) {
                        val expected = if (text == "炷") "书黑" else names.first()
                        fixture.assertPaint(family, expected, text, weight, style)
                    }
                    assertNull(lease.resolutions.last().chainLimitation)
                }
                assertEquals(4, lease.sourceBytes.size)
            } finally { lease.close() }
            assertTrue(lease.sourceBytes.isEmpty())
        } finally { fixture.fonts.close() }
    }

    @Test
    fun `超过Compose十六项缓存后早期有序链仍绘制原补字字体`() {
        val fixture = DesktopFontFixture(frozenFonts())
        val lease = fixture.fonts.chapterLease(fixture.chapter, fixture::read)
        try {
            val first = assertNotNull(lease.resolve(listOf("书宋", "书黑")))
            repeat(24) { index ->
                val family = assertNotNull(lease.resolve(listOf("不存在$index", "书宋", "书黑")))
                fixture.paint(family, "甲", FontWeight.Normal, FontStyle.Normal)
            }
            fixture.assertPaint(first, "书宋", "甲", FontWeight.Normal, FontStyle.Normal)
            fixture.assertPaint(first, "书黑", "炷", FontWeight.Normal, FontStyle.Normal)
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `单书内族后serif和monospace按各自真实generic补字`() {
        val fixture = DesktopFontFixture(frozenFonts())
        val lease = fixture.fonts.chapterLease(fixture.chapter, fixture::read)
        try {
            val text = fixture.distinguishableGenericText()
            for ((name, reference) in listOf("serif" to FontFamily.Serif, "monospace" to FontFamily.Monospace)) {
                val family = assertNotNull(lease.resolve(listOf("书宋", name)))
                for ((weight, style) in desktopFontStyles) {
                    assertContentEquals(fixture.paint(reference, text, weight, style), fixture.paint(family, text, weight, style),
                        "书内族缺字应使用真实 $name / $weight / $style")
                }
            }
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `local宋从应用文件按字重匹配后参与正式书内回退链`() {
        val fixture = DesktopFontFixture(frozenFonts(), withApplicationFonts = true)
        val local = CssFontFace("本地宋", listOf(CssFontSource.Local("宋体")))
        val lease = fixture.fonts.chapterLease(fixture.chapter.copy(fontFaces = fixture.chapter.fontFaces + local), fixture::read)
        try {
            val family = assertNotNull(lease.resolve(listOf("本地宋", "书黑")))
            for ((weight, style) in desktopFontStyles) {
                fixture.assertPaint(family, "书宋", "甲", weight, style)
                fixture.assertPaint(family, "书黑", "炷", weight, style)
            }
            assertNull(lease.resolutions.single().chainLimitation)
            assertTrue(lease.sourceBytes.keys.any { it.domain == FontSourceDomain.Application })
        } finally { lease.close(); fixture.fonts.close() }
    }
}

private val desktopFontStyles = listOf(400, 523, 700).flatMap { weight ->
    listOf(FontStyle.Normal, FontStyle.Italic).map { FontWeight(weight) to it }
}

private class DesktopFontFixture(directory: File, withApplicationFonts: Boolean = false) {
    private val files = listOf("书宋" to "SourceHanSerifSC", "书黑" to "SourceHanSansSC").flatMap { (family, stem) ->
        listOf(FontWeight.Normal to "Regular", FontWeight.Bold to "Bold").map { (weight, face) ->
            Triple(family, weight, File(directory, "$stem-$face.otf"))
        }
    }
    private val supply = if (!withApplicationFonts) null else ApplicationFontSupply(files.map { (family, weight, file) ->
        ApplicationFontAsset(file.name, if (family == "书宋") "builtin_song" else "builtin_hei", weight.weight,
            FontStyle.Normal, file.length(), file.readBytes().desktopFontSha256())
    }) { path -> files.firstOrNull { it.third.name == path }?.third?.readBytes() }
    private val platform = desktopReaderFontPlatform(supply)
    private val resolver = platform.createResolver()
    private val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
    val fonts = platform.bookFonts(lazyOf(resolver))
    val chapter = StyledChapter(
        StyledElement("body", emptyMap(), CssStyle(), desktopFontStyles.map { (weight, style) ->
            StyledElement("span", emptyMap(), CssStyle(fontWeight = weight.weight, italic = style == FontStyle.Italic), emptyList())
        }),
        files.map { (family, weight, file) -> CssFontFace(family, listOf(CssFontSource.Resource(file.name)), weight.weight..weight.weight) },
    )
    private val reference = files.groupBy { it.first }.mapValues { (_, faces) ->
        FontFamily(faces.map { (_, weight, file) -> Font(file, weight) })
    }

    fun read(path: String): EpubFont? = files.firstOrNull { it.third.name == path }
        ?.let { EpubFont(path, "font/otf", it.third.readBytes()) }

    fun assertCoverage() {
        for ((family, _, file) in files) {
            checkNotNull(FontMgr.default.makeFromFile(file.absolutePath)).use { face ->
                assertTrue(face.getUTF32Glyph('甲'.code) != 0.toShort())
                assertEquals(family == "书黑", face.getUTF32Glyph('炷'.code) != 0.toShort(), "冻结字体缺字必须可区分")
            }
        }
        assertTrue(!paint(reference.getValue("书宋"), "甲", FontWeight.Normal, FontStyle.Normal)
            .contentEquals(paint(reference.getValue("书黑"), "甲", FontWeight.Normal, FontStyle.Normal)), "宋黑参考像素必须可区分")
    }

    fun assertPaint(family: FontFamily, expected: String, text: String, weight: FontWeight, style: FontStyle) {
        val actual = paint(family, text, weight, style)
        assertContentEquals(paint(reference.getValue(expected), text, weight, style), actual,
            "正式回退字形错误：$text / $expected / $weight / $style")
        println("真实字体像素一致：$text / $expected / ${weight.weight} / $style / ${actual.desktopFontSha256()}")
    }

    fun distinguishableGenericText(): String {
        val missing = listOf("é", "ñ", "ø", "æ", "ß", "Ω", "Ж", "€", "−", "∑").filter { text ->
            files.filter { it.first == "书宋" }.all { (_, _, file) ->
                checkNotNull(FontMgr.default.makeFromFile(file.absolutePath)).use { it.getUTF32Glyph(text[0].code) == 0.toShort() }
            }
        }
        return assertNotNull(missing.firstOrNull { text ->
            !paint(FontFamily.Serif, text, FontWeight.Normal, FontStyle.Normal)
                .contentEquals(paint(FontFamily.Monospace, text, FontWeight.Normal, FontStyle.Normal))
        }, "必须找到书内字体缺字且两种系统族的像素可区分的实际字符")
    }

    fun paint(family: FontFamily, text: String, weight: FontWeight, style: FontStyle): ByteArray {
        val layout = measurer.measure(AnnotatedString(text), TextStyle(fontFamily = family, fontWeight = weight,
            fontStyle = style, fontSynthesis = FontSynthesis.None, fontSize = 36.8.sp), softWrap = false)
        return Surface.makeRasterN32Premul(128, 128).use { surface ->
            surface.canvas.clear(0)
            val canvas = surface.canvas.asComposeCanvas()
            canvas.translate(16f, 72f - layout.firstBaseline)
            layout.multiParagraph.paint(canvas, color = Color.Black)
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
            }
        }
    }
}

private fun frozenFonts(): File {
    val path = System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")
    assumeTrue("真实字体验证需设置 COMPOSE_EPUB_CAPTURE_FONTS", path != null)
    val directory = File(checkNotNull(path))
    val expected = mapOf(
        "SourceHanSerifSC-Regular.otf" to "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52",
        "SourceHanSerifSC-Bold.otf" to "ddaaf2d67c9ad135f0d1ecf346bea8416b54b1c8c342cb7de5576a25c367a32f",
        "SourceHanSansSC-Regular.otf" to "f1d8611151880c6c336aabeac4640ef434fa13cbfbf1ffe82d0a71b2a5637256",
        "SourceHanSansSC-Bold.otf" to "df2b90f5bcc6d01dfc964cec5f6d535d6b6aebd26ed7fd79a9c1b3f2112fcb6b",
    )
    expected.forEach { (name, digest) -> assertEquals(digest, File(directory, name).readBytes().desktopFontSha256(), name) }
    return directory
}

private fun ByteArray.desktopFontSha256(): String = MessageDigest.getInstance("SHA-256").digest(this)
    .joinToString("") { "%02x".format(it) }
