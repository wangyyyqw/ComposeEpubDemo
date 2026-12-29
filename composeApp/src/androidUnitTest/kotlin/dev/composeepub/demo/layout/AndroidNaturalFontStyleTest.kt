package dev.composeepub.demo.layout

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.intl.LocaleList
import androidx.compose.ui.text.style.BaselineShift
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextGeometricTransform
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.epub.syntheticUpperTrueTypeFont
import java.nio.ByteBuffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** 本地 JVM 只验证可等价表达的输入；TextShaper 的实际字体范围由真机正式分页验收。 */
class AndroidNaturalFontStyleTest {
    @Test
    fun 同字号混排行盒使用横排字体上下沿并拒绝截断的字体表() {
        val data = ByteBuffer.wrap(syntheticUpperTrueTypeFont())
        for (signature in listOf(0x00010000, 0x4f54544f)) {
            data.putInt(0, signature)
            val font = data.asReadOnlyBuffer()
            val extents = assertNotNull(horizontalFontExtents(font, 13f))
            assertEquals(13.78f, extents.ascent, .001f)
            assertEquals(4.42f, extents.descent, .001f)
            assertEquals(0, font.position())
            font.limit(64)
            assertNull(horizontalFontExtents(font, 13f))
        }
    }

    @Test
    fun `基准小数字号保留而全跨度Sp字号镜像原生取整`() {
        assertEquals(18.4f, assertNotNull(input().uniformNaturalFontStyle()).fontSizePx)
        val text = styled(SpanStyle(fontSize = 18.4.sp))
        assertEquals(18f, assertNotNull(input(text).uniformNaturalFontStyle()).fontSizePx)
        assertEquals(28f, assertNotNull(input(text, density = Density(1.5f)).uniformNaturalFontStyle()).fontSizePx)
        val overlapping = AnnotatedString("AB", listOf(
            AnnotatedString.Range(SpanStyle(fontSize = 22.8.sp), 0, 2),
            AnnotatedString.Range(SpanStyle(fontSize = 18.4.sp), 0, 2),
        ))
        assertEquals(18f, assertNotNull(input(overlapping).uniformNaturalFontStyle()).fontSizePx)
    }

    @Test
    fun `继承与Em字号镜像实际相对跨度且不重复乘段落基准`() {
        assertEquals(18.4f, assertNotNull(input(styled(SpanStyle(fontSize = TextUnit.Unspecified)))
            .uniformNaturalFontStyle()).fontSizePx)
        val text = styled(SpanStyle(fontSize = (25.2f / 18.4f).em))
        assertEquals(25.2f, assertNotNull(input(text).uniformNaturalFontStyle()).fontSizePx, 0.00001f)
        assertEquals(37.8f, assertNotNull(input(text, density = Density(1.5f))
            .uniformNaturalFontStyle()).fontSizePx, 0.00001f)
        val chained = AnnotatedString("AB", listOf(
            AnnotatedString.Range(SpanStyle(fontSize = 22.8.sp), 0, 2),
            AnnotatedString.Range(SpanStyle(fontSize = 1.25.em), 0, 2),
        ))
        assertEquals(28.75f, assertNotNull(input(chained).uniformNaturalFontStyle()).fontSizePx)
    }

    @Test
    fun `同质跨度保留字体粗斜体合成语言与字距设置`() {
        val span = SpanStyle(
            fontFamily = FontFamily.SansSerif, fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic,
            fontSynthesis = FontSynthesis.None, localeList = LocaleList("ja"),
            fontFeatureSettings = "kern", letterSpacing = 0.7.sp,
        )
        val effective = assertNotNull(input(styled(span)).uniformNaturalFontStyle()).style

        assertEquals(FontFamily.SansSerif, effective.fontFamily)
        assertEquals(FontWeight.Bold, effective.fontWeight)
        assertEquals(FontStyle.Italic, effective.fontStyle)
        assertEquals(FontSynthesis.None, effective.fontSynthesis)
        assertEquals(LocaleList("ja"), effective.localeList)
        assertEquals("kern", effective.fontFeatureSettings)
        assertEquals(0.7.sp, effective.letterSpacing)
    }

    @Test
    fun `不等价局部跨度与基线位移变形均回退`() {
        val partial = AnnotatedString("AB", listOf(AnnotatedString.Range(SpanStyle(fontSize = 22.sp), 1, 2)))
        assertNull(input(partial).uniformNaturalFontStyle())
        for (span in listOf(
            SpanStyle(baselineShift = BaselineShift.Superscript),
            SpanStyle(textGeometricTransform = TextGeometricTransform(scaleX = 1.1f)),
        )) assertNull(input(styled(span)).uniformNaturalFontStyle())
        assertNull(input(style = baseStyle.copy(baselineShift = BaselineShift.Subscript)).uniformNaturalFontStyle())
        assertNull(input(style = baseStyle.copy(fontSize = 1.em)).uniformNaturalFontStyle())
    }

    @Test
    fun `占位符段落跨度和字体外边距不冒充同质自然范围`() {
        val placeholder = AnnotatedString.Range(Placeholder(12.sp, 12.sp, PlaceholderVerticalAlign.AboveBaseline), 0, 1)
        val paragraphs = AnnotatedString("AB", paragraphStyles = listOf(
            AnnotatedString.Range(ParagraphStyle(textDirection = TextDirection.Rtl), 0, 2),
        ))
        assertNull(input().let { value -> TextLayoutInput(
            value.text, value.style, listOf(placeholder), value.maxLines, value.softWrap, value.overflow,
            value.density, value.layoutDirection, value.fontFamilyResolver, value.constraints,
        ) }.uniformNaturalFontStyle())
        assertNull(input(paragraphs).uniformNaturalFontStyle())
        assertNull(input(style = baseStyle.copy(platformStyle = PlatformTextStyle(includeFontPadding = true))).uniformNaturalFontStyle())
    }

    private fun styled(span: SpanStyle) = AnnotatedString("AB", listOf(AnnotatedString.Range(span, 0, 2)))

    @Suppress("DEPRECATION")
    private fun input(
        text: AnnotatedString = AnnotatedString("AB"),
        style: TextStyle = baseStyle,
        density: Density = Density(1f),
    ) = TextLayoutInput(
        text, style, emptyList(), Int.MAX_VALUE, false, TextOverflow.Visible,
        density, LayoutDirection.Ltr, UnusedFontLoader, Constraints(),
    )

    private val baseStyle = TextStyle(fontSize = 18.4.sp, fontFamily = FontFamily.Serif, textDirection = TextDirection.Ltr)
}

// 通过公开旧构造器取得 Compose 自己的 resolver；输入检查不应真正请求字体。
@Suppress("DEPRECATION")
private object UnusedFontLoader : Font.ResourceLoader {
    override fun load(font: Font): Any = error("输入兼容性检查不应自行加载或替换字体")
}
