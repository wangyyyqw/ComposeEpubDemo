@file:Suppress("INVISIBLE_MEMBER", "INVISIBLE_REFERENCE")
@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.FontLoadResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.layout.FontRunResolver
import java.io.File
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Typeface
import org.junit.Assume.assumeTrue

/** 字体只读自本机；测试不复制、下载或提交系统字体。 */
class DesktopFontStretchTest {
    @Test
    fun `普通固定字重的书内SFNS在同一resolver中75到125再75保留真实宽度`() {
        DesktopStretchFixture().use { fixture ->
            val font = fixture.load(stretchFont())
            val narrow = fixture.chain(listOf(listOf(font)), 75f)
            val narrowAdvance = fixture.advance(narrow)
            val wide = fixture.chain(listOf(listOf(font)), 125f)
            assertTrue(fixture.advance(wide) > narrowAdvance + 1f)
            val repeated = fixture.chain(listOf(listOf(font)), 75f)
            assertEquals(narrowAdvance, fixture.advance(repeated), .0001f)
            assertEquals(fixture.result(narrow).aliases, fixture.result(repeated).aliases)
            assertNotEquals(fixture.result(narrow).aliases, fixture.result(wide).aliases)
            repeat(24) { assertEquals(narrowAdvance, fixture.advance(narrow), .0001f) }
            assertFalse(fixture.native(narrow).isClosed, "注册时的临时 clone 关闭后，返回的原生引用仍须存活")
            assertEquals(75f, fixture.native(narrow).axis("wdth"), .001f)
            val normal = fixture.chain(listOf(listOf(font)), 100f)
            assertEquals(fixture.advance(FontFamily(font)), fixture.advance(normal), .0001f)
            assertTrue(fixture.result(normal).aliases.none { it.startsWith("epub:wdth:") })
        }
    }

    @Test
    fun `范围字重已生效的wght在追加宽度时不重置`() {
        DesktopStretchFixture().use { fixture ->
            val weight = FontWeight(523)
            val font = fixture.load(stretchFont(), weight, variable = true)
            val original = fixture.native(FontFamily(font), weight)
            assertEquals(523f, original.axis("wght"), .001f)
            for (width in listOf(75f, 125f, 75f)) {
                val family = fixture.chain(listOf(listOf(font)), width, weight = weight)
                val native = fixture.native(family, weight)
                assertEquals(523f, native.axis("wght"), .001f)
                assertEquals(width, native.axis("wdth"), .001f)
                for (axis in original.variations.orEmpty().filterNot { it.tag == "wdth" }) {
                    assertEquals(axis.value, native.axis(axis.tag), .001f, "追加宽度不能重置 ${axis.tag}")
                }
                assertTrue(fixture.advance(family, weight) > 0f)
            }
        }
    }

    @Test
    fun `固定思源宋体不被几何拉伸`() {
        val directory = System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")?.takeIf { it.isNotBlank() }
        val message = "固定思源宋体验证需设置 COMPOSE_EPUB_CAPTURE_FONTS，指向包含 SourceHanSerifSC-Regular.otf 的目录"
        if (java.lang.Boolean.getBoolean("portableDesktopTests")) assumeTrue(message, directory != null)
        val file = File(checkNotNull(directory) { message }, "SourceHanSerifSC-Regular.otf")
        assertTrue(file.isFile, "$message，当前缺少 $file")
        assertNoStretch(file, variable = false)
    }

    @Test
    fun `只有wght的可变字体不被几何拉伸`() {
        val file = macFont("COMPOSE_EPUB_STRETCH_WEIGHT_FONT", "/System/Library/Fonts/Supplemental/STIXTwoText.ttf")
        assertNoStretch(file, variable = true)
    }

    private fun assertNoStretch(file: File, variable: Boolean) {
        DesktopStretchFixture().use { fixture ->
            val font = fixture.load(file, variable = variable)
            assertTrue(fixture.native(FontFamily(font)).variationAxes.orEmpty().none { it.tag == "wdth" })
            val expected = fixture.advance(FontFamily(font))
            for (width in listOf(75f, 125f, 100f, 75f)) {
                assertEquals(expected, fixture.advance(fixture.chain(listOf(listOf(font)), width)), .0001f, file.name)
            }
        }
    }

    @Test
    fun `百分百不覆盖非百分比字体的默认轴而其它值原样交给Skia`() {
        DesktopStretchFixture().use { fixture ->
            val font = fixture.load(macFont("COMPOSE_EPUB_STRETCH_DEFAULT_FONT", "/System/Library/Fonts/Supplemental/Skia.ttf"))
            val original = fixture.native(FontFamily(font))
            val axis = assertNotNull(original.variationAxes?.singleOrNull { it.tag == "wdth" })
            assertNotEquals(100f, axis.defaultValue, "此负控必须具有非百分比默认轴")
            val expected = fixture.advance(FontFamily(font))
            val normal = fixture.chain(listOf(listOf(font)), 100f)
            assertEquals(expected, fixture.advance(normal), .0001f)
            val stretched = fixture.chain(listOf(listOf(font)), 75f)
            assertEquals(axis.maxValue, fixture.native(stretched).axis("wdth"), .001f,
                "冻结传入 75，不除以 100；原生字体自行夹到其轴上界")
            assertEquals(expected, fixture.advance(normal), .0001f)
        }
    }

    @Test
    fun `应用文件及local宋和空声明默认链均在同一后端保留宽度`() {
        val bytes = stretchFont().readBytes()
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val supply = ApplicationFontSupply(listOf(ApplicationFontAsset("SFNS.ttf", "builtin_song", 400,
            FontStyle.Normal, bytes.size.toLong(), digest))) { bytes }
        DesktopStretchFixture(supply).use { fixture ->
            val fonts = fixture.platform.bookFonts(lazyOf(fixture.resolver))
            val chapter = StyledChapter(StyledElement("body", emptyMap(), CssStyle(), emptyList()), listOf(
                CssFontFace("本地宋", listOf(CssFontSource.Local("宋体"))),
            ))
            val lease = fonts.chapterLease(chapter) { error("应用和 local 链不应读取书内资源") }
            try {
                val resolver = assertIs<FontRunResolver>(lease.resolve)
                for (names in listOf(emptyList(), listOf("builtin_song"), listOf("本地宋"))) {
                    val narrow = assertNotNull(resolver.resolve(names, 75f))
                    val expected = fixture.advance(narrow)
                    val wide = assertNotNull(resolver.resolve(names, 125f))
                    assertTrue(fixture.advance(wide) > expected + 1f, names.toString())
                    assertEquals(expected, fixture.advance(assertNotNull(resolver.resolve(names, 75f))), .0001f)
                    assertEquals(75f, fixture.native(narrow).axis("wdth"), .001f)
                }
                assertTrue(lease.sourceBytes.keys.all { it.domain == FontSourceDomain.Application })
                assertEquals(setOf("SFNS.ttf"), lease.sourceBytes.keys.mapTo(hashSetOf()) { it.path })
            } finally { lease.close(); fonts.close() }
        }
    }

    @Test
    fun `系统local黑generic及无选中字体的默认尾链逐别名注册宽度`() {
        macFont("COMPOSE_EPUB_STRETCH_DEFAULT_FONT", "/System/Library/Fonts/Supplemental/Skia.ttf")
        DesktopStretchFixture().use { fixture ->
            val system = assertNotNull(fixture.platform.systemFont?.invoke("Skia", FontWeight.Normal, FontStyle.Normal))
            val local = LocalBookFont(BookFontLocalResolution("本地黑", "builtin_hei", 400..400,
                CssFontFaceStyle.Normal, emptyList(), true), emptyList(), FontWeight.Normal, FontStyle.Normal)
            val cases = listOf(
                listOf(listOf(system.font)) to null,
                listOf(listOf(local)) to null,
                emptyList<List<Font>>() to "sans-serif",
                emptyList<List<Font>>() to null,
            )
            for ((families, tail) in cases) {
                val base = fixture.chain(families, 100f, tail)
                val narrow = fixture.chain(families, 75f, tail)
                val result = fixture.result(narrow)
                assertEquals(fixture.result(base).aliases.size, result.aliases.size, "不能丢掉 generic 的后续别名")
                assertTrue(result.aliases.any { it.startsWith("epub:wdth:75.0:") })
                assertFalse(fixture.native(narrow).isClosed)
                assertTrue(fixture.advance(narrow) > 0f)
                assertEquals(fixture.advance(narrow), fixture.advance(fixture.chain(families, 75f, tail)), .0001f)
            }
        }
    }
}

private class DesktopStretchFixture(application: ApplicationFontSupply? = null) : AutoCloseable {
    val platform = desktopReaderFontPlatform(application)
    val resolver = platform.createResolver()
    private val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
    private val loaded = mutableListOf<LoadedBookFont>()

    fun load(file: File, weight: FontWeight = FontWeight.Normal, variable: Boolean = false): Font =
        assertNotNull(platform.load(BookFontRequest(FontResourceData(file.readBytes()), weight, FontStyle.Normal, variable), resolver))
            .also(loaded::add).font

    fun chain(families: List<List<Font>>, width: Float, tail: String? = null, weight: FontWeight = FontWeight.Normal): FontFamily =
        assertNotNull(checkNotNull(platform.buildChain).invoke(BookFontChain(families, tail,
            setOf(weight to FontStyle.Normal), stretch = width)))

    fun result(family: FontFamily, weight: FontWeight = FontWeight.Normal): FontLoadResult =
        assertIs<FontLoadResult>(resolver.resolve(family, weight, FontStyle.Normal, FontSynthesis.None).value)

    fun native(family: FontFamily, weight: FontWeight = FontWeight.Normal): Typeface = assertNotNull(result(family, weight).typeface)

    fun advance(family: FontFamily, weight: FontWeight = FontWeight.Normal): Float = measurer.measure(
        AnnotatedString("Hamburgefontsiv 012345"), TextStyle(fontFamily = family, fontWeight = weight,
            fontStyle = FontStyle.Normal, fontSynthesis = FontSynthesis.None, fontSize = 36.sp),
        softWrap = false, skipCache = true,
    ).multiParagraph.getLineWidth(0)

    override fun close() { loaded.forEach { it.release() } }
}

private fun Typeface.axis(tag: String): Float = assertNotNull(variations?.singleOrNull { it.tag == tag }, "缺少 $tag 轴").value

private fun stretchFont(): File = macFont("COMPOSE_EPUB_STRETCH_FONT", "/System/Library/Fonts/SFNS.ttf")

private fun macFont(environment: String, fallback: String): File {
    assumeTrue("真实宽度轴验收仅适用于 macOS", System.getProperty("os.name").startsWith("Mac", ignoreCase = true))
    return File(System.getenv(environment) ?: fallback).also { assertTrue(it.isFile, "离线字体缺失：$it") }
}
