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
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFont
import java.io.ByteArrayInputStream
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FontMgr
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue

/** 外置四款冻结字体：COMPOSE_EPUB_CAPTURE_FONTS 指向 test_fonts，不向源码仓提交资产。 */
class DesktopBookFontsTest {
    @Test
    fun `资源流长度估计偏差不改变字体字节且跨块尾部篡改仍会被拒绝`() {
        val font = applicationSfnt(1).copyOf(16385)
        val license = "许可".encodeToByteArray()
        val assets = listOf(applicationAsset(font), applicationAsset(license, "LICENSE.txt", "-", 0))
        val manifest = assets.joinToString("\n") {
            "${it.path}\t${it.family}\t${it.weight}\tnormal\t${it.byteCount}\t${it.sha256}"
        }.encodeToByteArray()
        var estimate = 0
        val loader = object : ClassLoader() {
            override fun getResourceAsStream(name: String) = when (name) {
                "reader-fonts/manifest.tsv" -> manifest.inputStream()
                "reader-fonts/LICENSE.txt" -> license.inputStream()
                "reader-fonts/shared.ttf" -> object : ByteArrayInputStream(font) {
                    override fun available() = estimate
                }
                else -> null
            }
        }
        val supply = desktopApplicationFontSupply(loader)
        for (size in listOf(0, font.size - 1, font.size, font.size + 1)) {
            estimate = size
            assertContentEquals(font, supply.readFont("shared.ttf")?.bytes)
        }
        font[font.lastIndex] = 1
        assertNull(supply.readFont("shared.ttf"))
    }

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
    fun 多看代码字体与标准等宽族使用平台等宽字形() {
        val fixture = DesktopFontFixture(frozenFonts(), withApplicationFonts = true)
        val lease = fixture.fonts.chapterLease(fixture.chapter, fixture::read)
        try {
            for (name in listOf("monospace", "DK-CODE")) {
                val family = assertNotNull(lease.resolve(listOf(name)))
                val reference = fixture.paint(FontFamily.Monospace, "MiM", FontWeight.Normal, FontStyle.Normal)
                assertContentEquals(reference, fixture.paint(family, "MiM", FontWeight.Normal, FontStyle.Normal), name)
                fixture.assertPaint(family, "书宋", "甲", FontWeight.Normal, FontStyle.Normal)
            }
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `冻结generic不截断其后显式书内族且缺字按顺序补字`() {
        val fixture = DesktopFontFixture(frozenFonts())
        val lease = fixture.fonts.chapterLease(fixture.chapter, fixture::read)
        try {
            val family = assertNotNull(lease.resolve(listOf("书宋", "monospace", "书黑")))
            for ((weight, style) in desktopFontStyles) {
                fixture.assertPaint(family, "书宋", "甲", weight, style)
                fixture.assertPaint(family, "书黑", "炷", weight, style)
            }
            assertTrue("书黑" in lease.resolutions.single().loaded)
            assertTrue(lease.resolutions.single().variants.all { "monospace" in it.loaded })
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

    @Test
    fun 表头黑体缩写使用黑体回退且不覆盖同名书内字体() {
        assertEquals(FrozenFontRequest(listOf("黑体")).sequence, FrozenFontRequest(listOf("ht")).sequence)
        assertEquals("ht", FrozenFontRequest(listOf("ht"), setOf("ht")).primary)
    }

    @Test
    fun `默认和黑体完整请求按真实系统字体记录可用及缺失族`() {
        val fixture = DesktopFontFixture(frozenFonts(), withApplicationFonts = true)
        val lease = fixture.fonts.chapterLease(fixture.chapter, fixture::read)
        try {
            for (names in listOf(emptyList(), listOf("sans-serif"), listOf("Definitely Missing Face", "Heiti SC"))) {
                val family = assertNotNull(lease.resolve(names))
                val result = lease.resolutions.last()
                assertTrue(result.variants.all { it.requested == FrozenFontRequest(names).sequence })
                if (names == listOf("sans-serif")) {
                    fixture.assertPaint(family, "书黑", "甲", FontWeight.Normal, FontStyle.Normal)
                    for (variant in result.variants) {
                        for (name in listOf("PingFang SC", "Heiti SC", "Microsoft YaHei")) {
                            assertEquals(systemFamily(name), variant.systems.single { it.requested == name }.resolved, name)
                        }
                    }
                } else if (names.isEmpty()) {
                    fixture.assertPaint(family, "书宋", "甲", FontWeight.Normal, FontStyle.Normal)
                    fixture.assertPaint(family, "书黑", "炷", FontWeight.Normal, FontStyle.Normal)
                } else {
                    assertFalse("Definitely Missing Face" in result.loaded)
                    assertTrue(result.variants.all { "Definitely Missing Face" in it.unresolved })
                    if (systemFamily(names.last()) != null) fixture.assertSystemPaint(family, names.last(), "甲")
                    else {
                        assertTrue(result.variants.all { names.last() in it.unresolved })
                        fixture.assertPaint(family, "书宋", "甲", FontWeight.Normal, FontStyle.Normal)
                    }
                }
            }
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `正式供应未注册黑体时sans链首个真实可用系统族实际绘制`() {
        val fixture = DesktopFontFixture(frozenFonts(), withApplicationFonts = true, applicationBlack = false)
        val lease = fixture.fonts.chapterLease(fixture.chapter, fixture::read)
        try {
            val family = assertNotNull(lease.resolve(listOf("sans-serif")))
            val first = FrozenFontRequest.sansChain.firstOrNull { systemFamily(it) != null }
            if (System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) assertEquals("PingFang SC", first)
            if (first != null) fixture.assertSystemPaint(family, first, "甲")
            assertTrue(lease.resolutions.single().variants.all { it.loaded.firstOrNull() == first && "builtin_hei" in it.unresolved })
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `混合URL和local的主族及尾链按每个真实字重样式选择`() {
        val fixture = DesktopFontFixture(frozenFonts(), withApplicationFonts = true)
        val chapter = fixture.chapter.copy(fontFaces = fixture.chapter.fontFaces + listOf(
            CssFontFace("混合", listOf(CssFontSource.Resource("SourceHanSerifSC-Regular.otf"))),
            CssFontFace("混合", listOf(CssFontSource.Local("黑体")), 700..700),
            CssFontFace("混合", listOf(CssFontSource.Local("宋体")), style = CssFontFaceStyle.Italic),
        ))
        val lease = fixture.fonts.chapterLease(chapter, fixture::read)
        try {
            val family = assertNotNull(lease.resolve(listOf("混合")))
            for ((weight, style) in desktopFontStyles) {
                val black = style == FontStyle.Normal && weight.weight > 400
                fixture.assertPaint(family, if (black) "书黑" else "书宋", "甲", weight, style)
                val report = lease.resolutions.single().variants.single { it.weight == weight.weight && it.style == style }
                val expected = if (black) FrozenFontRequest(listOf("sans-serif")).sequence
                    else if (style == FontStyle.Italic) FrozenFontRequest(listOf("serif")).sequence
                    else FrozenFontRequest(listOf("混合"), setOf("混合")).sequence
                assertEquals(expected, report.requested)
            }
            assertTrue(lease.resolutions.single().locals.any { it.alias == "builtin_hei" && it.sources.isNotEmpty() })
        } finally { lease.close(); fixture.fonts.close() }
    }

    @Test
    fun `正式classpath清单许可及两款Moyu字节身份可读并用于默认章节lease`() {
        assumeTrue("正式Moyu资产验收仅适用于macOS", System.getProperty("os.name").startsWith("Mac", ignoreCase = true))
        val supply = desktopApplicationFontSupply()
        assertEquals(setOf("builtin_song"), supply.faces.mapTo(hashSetOf()) { it.family })
        val platform = desktopReaderFontPlatform(supply)
        val resolver = platform.createResolver()
        val fonts = platform.bookFonts(lazyOf(resolver))
        val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), emptyList())
        val lease = fonts.chapterLease(chapter) { error("默认应用字体不能读取EPUB") }
        try {
            assertNotNull(lease.resolve(emptyList()))
            val expected = listOf("MoyuSerif-Regular.otf", "MoyuSerif-Bold.otf")
            for (name in expected) assertNotNull(supply.readFont(name), name)
            assertEquals(expected.toSet(), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.path })
            assertTrue(lease.sourceBytes.keys.all { it.domain == FontSourceDomain.Application })
        } finally { lease.close(); fonts.close() }
        assertTrue(lease.sourceBytes.isEmpty())
    }

    @Test
    fun `书内字体优先于黑体楷体和仿宋别名且共享同一来源`() {
        val fixture = DesktopFontFixture(frozenFonts(), withApplicationFonts = true)
        val faces = listOf(
            "未知" to "Definitely Missing Local", "黑" to "黑体", "楷" to "楷体",
            "仿宋" to "DK-FANGSONG",
        ).map { (name, local) ->
            CssFontFace(name, listOf(CssFontSource.Local(local), CssFontSource.Resource("SourceHanSansSC-Regular.otf")))
        }
        val reads = mutableListOf<String>()
        val lease = fixture.fonts.chapterLease(fixture.chapter.copy(fontFaces = faces)) { path -> reads += path; fixture.read(path) }
        try {
            val black = assertNotNull(lease.resolve(listOf("黑")))
            fixture.assertPaint(black, "书黑", "甲", FontWeight.Normal, FontStyle.Normal)
            assertEquals(listOf("SourceHanSansSC-Regular.otf"), reads)
            assertTrue(lease.resolutions.single().locals.isEmpty())
            fixture.assertPaint(assertNotNull(lease.resolve(listOf("楷"))), "书黑", "甲", FontWeight.Normal, FontStyle.Normal)
            fixture.assertPaint(assertNotNull(lease.resolve(listOf("仿宋"))), "书黑", "甲", FontWeight.Normal, FontStyle.Normal)
            assertEquals(listOf("SourceHanSansSC-Regular.otf"), reads)
            fixture.assertPaint(assertNotNull(lease.resolve(listOf("未知"))), "书黑", "甲", FontWeight.Normal, FontStyle.Normal)
            assertEquals(listOf("SourceHanSansSC-Regular.otf"), reads)
            assertTrue(lease.resolutions.first { it.declared == listOf("楷") }.variants.all { "楷" in it.loaded })
            assertTrue(lease.resolutions.first { it.declared == listOf("仿宋") }.variants.all { "仿宋" in it.loaded })
        } finally { lease.close(); fixture.fonts.close() }
    }
}

private val desktopFontStyles = listOf(400, 523, 700).flatMap { weight ->
    listOf(FontStyle.Normal, FontStyle.Italic).map { FontWeight(weight) to it }
}

private class DesktopFontFixture(directory: File, withApplicationFonts: Boolean = false, applicationBlack: Boolean = true) {
    private val files = listOf("书宋" to "SourceHanSerifSC", "书黑" to "SourceHanSansSC").flatMap { (family, stem) ->
        listOf(FontWeight.Normal to "Regular", FontWeight.Bold to "Bold").map { (weight, face) ->
            Triple(family, weight, File(directory, "$stem-$face.otf"))
        }
    }
    private val supply = if (!withApplicationFonts) null else ApplicationFontSupply(files.filter { applicationBlack || it.first == "书宋" }.map { (family, weight, file) ->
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

    fun assertSystemPaint(family: FontFamily, name: String, text: String) {
        val native = checkNotNull(FontMgr.default.matchFamilyStyle(name, org.jetbrains.skia.FontStyle.NORMAL))
        native.use {
            val expected = FontFamily(androidx.compose.ui.text.platform.Typeface(it, "系统参考:$name"))
            assertContentEquals(paint(expected, text, FontWeight.Normal, FontStyle.Normal),
                paint(family, text, FontWeight.Normal, FontStyle.Normal), "须真实绘制 $name")
        }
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

private fun systemFamily(name: String): String? =
    FontMgr.default.matchFamilyStyle(name, org.jetbrains.skia.FontStyle.NORMAL)?.use { it.familyName }
