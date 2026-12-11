@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.FontLoadResult
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubFootnoteRun
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.Path.Companion.toPath
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.FontEdging
import org.jetbrains.skia.FontHinting
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.jetbrains.skia.Typeface
import org.jetbrains.skia.paragraph.Alignment
import org.jetbrains.skia.paragraph.DecorationLineStyle
import org.jetbrains.skia.paragraph.DecorationStyle
import org.jetbrains.skia.paragraph.Direction
import org.jetbrains.skia.paragraph.FontCollection
import org.jetbrains.skia.paragraph.FontRastrSettings
import org.jetbrains.skia.paragraph.HeightMode
import org.jetbrains.skia.paragraph.Paragraph
import org.jetbrains.skia.paragraph.ParagraphBuilder
import org.jetbrains.skia.paragraph.ParagraphStyle
import org.jetbrains.skia.paragraph.TypefaceFontProvider
import org.jetbrains.skia.paragraph.TextStyle as SkTextStyle
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 新ZIP→Session→分页/scroll→正式Dialog；原87及92的输入、期望和容差不变。 */
class ReaderFootnoteOverlineMultilinePaintTest {
    @Test
    fun `分页长小写词逐行截取marker且尾行正文不画线`() =
        withMultilineOverlineSession(multilineOverlineCases[0]) { checkMultilineOverlineMatrix(it, false) }

    @Test
    fun `分页长汉字词保持软换行与未装饰尾行`() =
        withMultilineOverlineSession(multilineOverlineCases[1]) { checkMultilineOverlineMatrix(it, false) }

    @Test
    fun `滚动长小写词在正式Dialog保留四尺度逐行几何`() =
        withMultilineOverlineSession(multilineOverlineCases[0]) { checkMultilineOverlineMatrix(it, true) }

    @Test
    fun `滚动长汉字词在正式Dialog保留四尺度逐行几何`() =
        withMultilineOverlineSession(multilineOverlineCases[1]) { checkMultilineOverlineMatrix(it, true) }

    @Test
    fun `分页同段多个marker在同一行分别截断`() =
        withMultilineOverlineSession(multilineOverlineCases[2]) { checkMultilineOverlineMatrix(it, false) }

    @Test
    fun `滚动同段多个marker保持各行独立native装饰`() =
        withMultilineOverlineSession(multilineOverlineCases[2]) { checkMultilineOverlineMatrix(it, true) }

    @Test
    fun `多行背景阴影其他装饰及低H保留旧消费`() =
        withMultilineOverlineSession(multilineOverlineCases[0]) { checkMultilineOverlineGuards(it) }
}

private const val multilineOverlineFontSha = "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52"
private const val multilineOverlineOracleSha = "7d18718a3d1e981e3ade08457df24b2082f733ea22d5fae25f1219ae9f6b7967"
private const val multilineMultipleOracleSha = "950c53fe5b2cb5d0fcd2687007968d68da5fc45eb11b3a8d1e142e1af710f365"
private data class MultilineOverlineCase(val name: String, val environment: String, val zipSha: String,
    val text: String, val ranges: List<Pair<Int, Int>>)
private val multilineOverlineCases = listOf(
    MultilineOverlineCase("lowercase", "COMPOSE_EPUB_FOOTNOTE_OVERLINE_MULTILINE_LOWERCASE_INPUT",
        "a095c4b18893a56e3cd9e36fa0d8882a333efd75d0503dddf685377debd1ab7a",
        "甲alpha ${"overline".repeat(12)} 甲beta", listOf(7 to 103)),
    MultilineOverlineCase("cjk", "COMPOSE_EPUB_FOOTNOTE_OVERLINE_MULTILINE_CJK_INPUT",
        "4ef50e0ade4bee725bbf41086d4dc74883ff39dcf7599b657dedcd640001fb71",
        "甲alpha ${"中文上划线".repeat(12)} 甲beta", listOf(7 to 67)),
    MultilineOverlineCase("multiple", "COMPOSE_EPUB_FOOTNOTE_OVERLINE_MULTILINE_MULTIPLE_INPUT",
        "1c8ae71b9a17cdb922c0dd07cc0b73ebd2fc1c5b9fa5d62fd038bec58a8f86af",
        "甲alpha ${"overline".repeat(8)} 甲beta ${"中文上划线".repeat(6)} 甲tail", listOf(7 to 71, 78 to 108)),
)
private data class MultilineOverlineCapture(val layout: TextLayoutResult, val body: ByteArray,
    val scene: ByteArray, val bounds: Rect, val background: Int)
private data class MultilineOverlinePair(val actual: MultilineOverlineCapture, val control: MultilineOverlineCapture, val density: Density)
private data class MultilineOverlineReference(val glyphs: ByteArray, val control: ByteArray, val decorated: ByteArray)
private data class MultilineStrokeOracle(val marker: Int, val line: Int, val range: Pair<Int, Int>, val rect: Rect, val selection: Rect)
private data class MultilineGeometryOracle(val height: Int, val boundaries: List<Pair<Int, Int>>,
    val baselines: List<Float>, val strokes: List<MultilineStrokeOracle>)

private suspend fun checkMultilineOverlineMatrix(fixture: MultilineOverlineFixture, scroll: Boolean) {
    if (scroll) fixture.setScroll()
    val popup = fixture.open(scroll)
    val note = assertNotNull(popup.resolved.footnote)
    val fonts = assertNotNull(popup.fonts)
    val case = fixture.case
    assertEquals(case.text, fonts.text.text)
    assertEquals(case.ranges, fonts.text.getStringAnnotations(ReaderFootnoteOverlineTag, 0, fonts.text.length)
        .map { it.start to it.end })
    val lease = assertNotNull(fonts.presentingLease())
    // 去marker就是此功能启用前的真实消费，Span/段落/字体租约不变。
    val old = ReaderFootnoteFonts(AnnotatedString(fonts.text.text, fonts.text.spanStyles, fonts.text.paragraphStyles), lease::close)
    try {
        val mode = "${if (scroll) "scroll" else "paged"}-${case.name}"
        val pairs = mutableListOf<MultilineOverlinePair>()
        for (dpr in listOf(1f, 2f)) for (scale in listOf(1f, 2f)) {
            val density = Density(dpr, scale)
            pairs += MultilineOverlinePair(captureMultilineOverlineDialog(popup, fixture.resolver, density),
                captureMultilineOverlineDialog(popup.copy(fonts = old), fixture.resolver, density), density)
            writeMultilineOverlinePair(pairs.last(), case, mode, null)
        }
        val references = pairs.map { multilineNativeOverlineReference(it.control, note) }
        pairs.zip(references).forEach { (pair, reference) -> writeMultilineOverlinePair(pair, case, mode, reference) }
        pairs.zip(references).forEach { (pair, reference) ->
            assertSame(fixture.resolver, pair.actual.layout.layoutInput.fontFamilyResolver)
            assertMultilineOverlinePair(pair, reference, case)
        }
    } finally { old.close() }
}

private fun assertMultilineOverlinePair(pair: MultilineOverlinePair, reference: MultilineOverlineReference,
    case: MultilineOverlineCase) {
    val actual = pair.actual.layout
    val control = pair.control.layout
    val dpr = pair.density.density
    val oracle = multilineFrozenGeometry(case, pair.density.fontScale)
    assertEquals(oracle.baselines.size, actual.lineCount)
    assertEquals(IntSize((520 * dpr).toInt(), (oracle.height * dpr).toInt()), actual.size)
    assertEquals(control.size, actual.size)
    assertEquals(control.layoutInput.text.spanStyles, actual.layoutInput.text.spanStyles)
    assertEquals(control.layoutInput.text.paragraphStyles, actual.layoutInput.text.paragraphStyles)
    assertTrue(actual.layoutInput.text.spanStyles.all { it.item.fontSize == 20.sp })
    oracle.baselines.forEachIndexed { line, baseline ->
        assertEquals(baseline * dpr, actual.getLineBaseline(line), .01f)
        assertEquals(control.getLineBaseline(line), actual.getLineBaseline(line), .01f)
        assertEquals(oracle.boundaries[line], actual.getLineStart(line) to actual.getLineEnd(line))
    }
    val strokes = readerFootnoteOverlines(actual)
    assertEquals(oracle.strokes.size, strokes.size)
    oracle.strokes.zip(strokes).forEach { (expected, used) ->
        assertMultilineRect(expected.rect, used.rect, dpr)
        val range = case.ranges[expected.marker]
        val intersection = maxOf(range.first, actual.getLineStart(expected.line)) to
            minOf(range.second, actual.getLineEnd(expected.line, visibleEnd = true))
        assertEquals(expected.range, intersection)
        assertMultilineRect(expected.selection, actual.getPathForRange(intersection.first, intersection.second).getBounds(), dpr)
    }
    assertContentEquals(multilineOverlinePixels(reference.glyphs), multilineOverlinePixels(multilineOverlineGlyphRaster(control)),
        "同借用face的独立native未装饰glyph必须先匹配实际Text布局")
    assertContentEquals(multilineOverlinePixels(reference.control), multilineOverlinePixels(pair.control.body),
        "独立native完整glyph及从正式theme取得的背景必须等去marker旧消费")
    assertContentEquals(multilineOverlinePixels(reference.decorated), multilineOverlinePixels(pair.actual.body),
        "正式modifier必须逐RGBA等native完整glyph+逐行decoration；不以最后补透明线自证顺序")
    assertTrue(!multilineOverlinePixels(pair.actual.body).contentEquals(multilineOverlinePixels(pair.control.body)))
}

private fun assertMultilineRect(expected: Rect, actual: Rect, dpr: Float) {
    listOf(expected.left, expected.top, expected.right, expected.bottom).map { it * dpr }
        .zip(listOf(actual.left, actual.top, actual.right, actual.bottom)).forEach { (oracle, used) ->
            assertEquals(oracle, used, .01f, "新冻结正式Dialog逐行MAX横边、实际baseline及同字体自然ascent/厚度")
        }
}

/** 93普通macOS冻结正式Dialog的原始几何；0.01沿用既有几何门槛，旧87 raw表不变。 */
private fun multilineFrozenGeometry(case: MultilineOverlineCase, scale: Float): MultilineGeometryOracle =
    checkNotNull(multilineFrozenOracles[case.name to scale]) { "未经新冻结正式Dialog采集的多行词域/尺度" }

private val multilineFrozenOracles = mapOf(
    ("lowercase" to 1.0f) to MultilineGeometryOracle(120,
        listOf(0 to 51, 51 to 104, 104 to 109),
        listOf(28.65001678466797f, 68.65001678466797f, 108.65001678466797f), listOf(
            MultilineStrokeOracle(0, 0, 7 to 51,
                Rect(78.91999816894531f, 5.129970550537109f, 518.1998901367188f, 6.129970550537109f), Rect(78.91999816894531f, 0.0f, 518.1998901367188f, 40.0f)),
            MultilineStrokeOracle(0, 1, 51 to 103,
                Rect(0.0f, 45.12997055053711f, 513.5193481445312f, 46.12997055053711f), Rect(0.0f, 40.0f, 513.5193481445312f, 80.0f)),
        )),
    ("lowercase" to 2.0f) to MultilineGeometryOracle(400,
        listOf(0 to 24, 24 to 50, 50 to 76, 76 to 102, 102 to 109),
        listOf(57.30003356933594f, 137.30003356933594f, 217.30003356933594f, 297.300048828125f, 377.300048828125f), listOf(
            MultilineStrokeOracle(0, 0, 7 to 24,
                Rect(157.8400115966797f, 10.259941101074219f, 499.20013427734375f, 12.259941101074219f), Rect(157.8400115966797f, 0.0f, 499.20013427734375f, 80.0f)),
            MultilineStrokeOracle(0, 1, 24 to 50,
                Rect(0.0f, 90.25994110107422f, 519.4403686523438f, 92.25994110107422f), Rect(0.0f, 80.0f, 519.4403686523438f, 160.0f)),
            MultilineStrokeOracle(0, 2, 50 to 76,
                Rect(0.0f, 170.25994110107422f, 507.11962890625f, 172.25994110107422f), Rect(0.0f, 160.0f, 507.11962890625f, 240.0f)),
            MultilineStrokeOracle(0, 3, 76 to 102,
                Rect(0.0f, 250.25995635986328f, 515.7193603515625f, 252.25995635986328f), Rect(0.0f, 240.0f, 515.7193603515625f, 320.0f)),
            MultilineStrokeOracle(0, 4, 102 to 103,
                Rect(0.0f, 330.2599563598633f, 21.9599609375f, 332.2599563598633f), Rect(0.0f, 320.0f, 21.9599609375f, 400.0f)),
        )),
    ("cjk" to 1.0f) to MultilineGeometryOracle(120,
        listOf(0 to 29, 29 to 55, 55 to 73),
        listOf(28.65001678466797f, 68.65001678466797f, 108.65001678466797f), listOf(
            MultilineStrokeOracle(0, 0, 7 to 29,
                Rect(78.91999816894531f, 5.129970550537109f, 518.9199829101562f, 6.129970550537109f), Rect(78.91999816894531f, 0.0f, 518.9199829101562f, 40.0f)),
            MultilineStrokeOracle(0, 1, 29 to 55,
                Rect(0.0f, 45.12997055053711f, 520.0f, 46.12997055053711f), Rect(0.0f, 40.0f, 520.0f, 80.0f)),
            MultilineStrokeOracle(0, 2, 55 to 67,
                Rect(0.0f, 85.12997055053711f, 240.0f, 86.12997055053711f), Rect(0.0f, 80.0f, 240.0f, 120.0f)),
        )),
    ("cjk" to 2.0f) to MultilineGeometryOracle(480,
        listOf(0 to 16, 16 to 29, 29 to 42, 42 to 55, 55 to 68, 68 to 73),
        listOf(57.30003356933594f, 137.30003356933594f, 217.30003356933594f, 297.300048828125f, 377.300048828125f, 457.300048828125f), listOf(
            MultilineStrokeOracle(0, 0, 7 to 16,
                Rect(157.8400115966797f, 10.259941101074219f, 517.8400268554688f, 12.259941101074219f), Rect(157.8400115966797f, 0.0f, 517.8400268554688f, 80.0f)),
            MultilineStrokeOracle(0, 1, 16 to 29,
                Rect(0.0f, 90.25994110107422f, 520.0f, 92.25994110107422f), Rect(0.0f, 80.0f, 520.0f, 160.0f)),
            MultilineStrokeOracle(0, 2, 29 to 42,
                Rect(0.0f, 170.25994110107422f, 520.0f, 172.25994110107422f), Rect(0.0f, 160.0f, 520.0f, 240.0f)),
            MultilineStrokeOracle(0, 3, 42 to 55,
                Rect(0.0f, 250.25995635986328f, 520.0f, 252.25995635986328f), Rect(0.0f, 240.0f, 520.0f, 320.0f)),
            MultilineStrokeOracle(0, 4, 55 to 67,
                Rect(0.0f, 330.2599563598633f, 480.0f, 332.2599563598633f), Rect(0.0f, 320.0f, 480.0f, 400.0f)),
        )),
    ("multiple" to 1.0f) to MultilineGeometryOracle(120,
        listOf(0 to 51, 51 to 90, 90 to 114),
        listOf(28.65001678466797f, 68.65001678466797f, 108.65001678466797f), listOf(
            MultilineStrokeOracle(0, 0, 7 to 51,
                Rect(78.91999816894531f, 5.129970550537109f, 518.1998901367188f, 6.129970550537109f), Rect(78.91999816894531f, 0.0f, 518.1998901367188f, 40.0f)),
            MultilineStrokeOracle(0, 1, 51 to 71,
                Rect(0.0f, 45.12997055053711f, 195.91973876953125f, 46.12997055053711f), Rect(0.0f, 40.0f, 195.91973876953125f, 80.0f)),
            MultilineStrokeOracle(1, 1, 78 to 90,
                Rect(267.8797607421875f, 45.12997055053711f, 507.8797607421875f, 46.12997055053711f), Rect(267.8797607421875f, 40.0f, 507.8797607421875f, 80.0f)),
            MultilineStrokeOracle(1, 2, 90 to 108,
                Rect(0.0f, 85.12997055053711f, 360.0f, 86.12997055053711f), Rect(0.0f, 80.0f, 360.0f, 120.0f)),
        )),
    ("multiple" to 2.0f) to MultilineGeometryOracle(480,
        listOf(0 to 24, 24 to 50, 50 to 73, 73 to 88, 88 to 101, 101 to 114),
        listOf(57.30003356933594f, 137.30003356933594f, 217.30003356933594f, 297.300048828125f, 377.300048828125f, 457.300048828125f), listOf(
            MultilineStrokeOracle(0, 0, 7 to 24,
                Rect(157.8400115966797f, 10.259941101074219f, 499.20013427734375f, 12.259941101074219f), Rect(157.8400115966797f, 0.0f, 499.20013427734375f, 80.0f)),
            MultilineStrokeOracle(0, 1, 24 to 50,
                Rect(0.0f, 90.25994110107422f, 519.4403686523438f, 92.25994110107422f), Rect(0.0f, 80.0f, 519.4403686523438f, 160.0f)),
            MultilineStrokeOracle(0, 2, 50 to 71,
                Rect(0.0f, 170.25994110107422f, 409.5997314453125f, 172.25994110107422f), Rect(0.0f, 160.0f, 409.5997314453125f, 240.0f)),
            MultilineStrokeOracle(1, 3, 78 to 88,
                Rect(93.60002136230469f, 250.25995635986328f, 493.60003662109375f, 252.25995635986328f), Rect(93.60002136230469f, 240.0f, 493.60003662109375f, 320.0f)),
            MultilineStrokeOracle(1, 4, 88 to 101,
                Rect(0.0f, 330.2599563598633f, 520.0f, 332.2599563598633f), Rect(0.0f, 320.0f, 520.0f, 400.0f)),
            MultilineStrokeOracle(1, 5, 101 to 108,
                Rect(0.0f, 410.2599563598633f, 280.0f, 412.2599563598633f), Rect(0.0f, 400.0f, 280.0f, 480.0f)),
        )),
)

@OptIn(InternalComposeUiApi::class)
private suspend fun captureMultilineOverlineDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver,
    density: Density): MultilineOverlineCapture {
    val owners = mutableSetOf<SemanticsOwner>()
    val size = IntSize((640 * density.density).toInt(), (3000 * density.density).toInt())
    val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = currentCoroutineContext(), platformContext = multilineOverlinePlatform(owners, size))
    try {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            var background = 0
            scene.setContent { MaterialTheme {
                background = MaterialTheme.colorScheme.surfaceColorAtElevation(6.dp).toArgb()
                ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images, {}, popup.fonts, resolver)
            } }
            withTimeout(5_000) {
                do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (scene.hasInvalidations())
            }
            val text = assertNotNull(popup.fonts).text.text
            val node = owners.flatMap { multilineOverlineNodes(it.unmergedRootSemanticsNode) }.single {
                it.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == text
            }
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(assertNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action).invoke(layouts))
            val bounds = node.boundsInWindow
            assertEquals(node.size.width.toFloat(), bounds.width, .001f)
            assertEquals(node.size.height.toFloat(), bounds.height, .001f)
            assertEquals(layouts.single().size, node.size)
            assertTrue(bounds.left >= 0f && bounds.top >= 0f && bounds.right <= size.width && bounds.bottom <= size.height)
            val png = surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
            }
            return MultilineOverlineCapture(layouts.single(), cropMultilineOverlineBody(png, bounds), png, bounds, background)
        }
    } finally { scene.close() }
}

@OptIn(InternalComposeUiApi::class)
private fun multilineOverlinePlatform(owners: MutableSet<SemanticsOwner>, size: IntSize): PlatformContext = object : PlatformContext by PlatformContext.Empty {
    override val windowInfo = object : WindowInfo by PlatformContext.Empty.windowInfo {
        override val containerSize: IntSize = size
    }
    override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
        override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
        override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
        override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
        override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
    }
}

private fun multilineOverlineNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::multilineOverlineNodes)

private fun cropMultilineOverlineBody(png: ByteArray, bounds: Rect): ByteArray {
    listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).forEach { assertEquals(it.roundToInt().toFloat(), it, .001f) }
    val image = ImageIO.read(ByteArrayInputStream(png))
    val cropped = image.getSubimage(bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
    assertTrue(cropped.getRGB(0, 0, cropped.width, cropped.height, null, 0, cropped.width).all { it ushr 24 == 255 })
    return ByteArrayOutputStream().use { stream -> ImageIO.write(cropped, "PNG", stream); stream.toByteArray() }
}

private fun multilineNativeOverlineReference(control: MultilineOverlineCapture, note: EpubFootnote): MultilineOverlineReference {
    val layout = control.layout
    val background = multilineOverlineSurfacePng(layout.size, null) { it.clear(control.background) }
    return withMultilineNativeParagraph(layout, note, false) { native ->
        assertMultilineNativeLayout(layout, native)
        val glyphs = multilineOverlineSurfacePng(layout.size, null) { native.paint(it, 0f, 0f) }
        val old = multilineOverlineSurfacePng(layout.size, background) { native.paint(it, 0f, 0f) }
        withMultilineNativeParagraph(layout, note, true) { decorated ->
            assertMultilineNativeLayout(layout, decorated)
            MultilineOverlineReference(glyphs, old,
                multilineOverlineSurfacePng(layout.size, background) { decorated.paint(it, 0f, 0f) })
        }
    }
}

private fun assertMultilineNativeLayout(layout: TextLayoutResult, native: Paragraph) {
    assertEquals(layout.lineCount, native.lineNumber)
    assertEquals(layout.size.height.toFloat(), native.height, .01f)
    native.lineMetrics.forEachIndexed { line, metrics ->
        assertEquals(layout.getLineBaseline(line), metrics.baseline.toFloat(), .01f)
    }
}

/** 只给同版本SkParagraph原生overline位，不调用产品线位、厚度或range算法。 */
private fun <T> withMultilineNativeParagraph(layout: TextLayoutResult, note: EpubFootnote, enabled: Boolean,
    block: (Paragraph) -> T): T {
    val runs = assertNotNull(note.displayContent).paragraphs.single().runs
    val input = layout.layoutInput
    assertEquals(input.text.text, runs.joinToString("") { it.text })
    val fontStyle = input.style.toSpanStyle().merge(input.text.spanStyles.first().item)
    val loaded = input.fontFamilyResolver.resolve(fontStyle.fontFamily, fontStyle.fontWeight ?: FontWeight.Normal,
        fontStyle.fontStyle ?: FontStyle.Normal, fontStyle.fontSynthesis ?: FontSynthesis.None).value as FontLoadResult
    val face = assertNotNull(loaded.typeface)
    assertTrue(input.text.all { !it.isSurrogate() && face.getUTF32Glyph(it.code).toInt() != 0 })
    return TypefaceFontProvider().use { provider ->
        provider.registerTypeface(face, "stage93-reference")
        FontCollection().use { collection ->
            collection.setAssetFontManager(provider).setEnableFallback(false)
            multilineNativeStyle(layout, face, runs.first()).use { root ->
                ParagraphStyle().use { style ->
                    style.textStyle = root
                    style.direction = Direction.LTR
                    style.alignment = Alignment.LEFT
                    style.heightMode = HeightMode.ALL
                    style.fontRastrSettings = FontRastrSettings(FontEdging.ANTI_ALIAS, FontHinting.NORMAL, true)
                    ParagraphBuilder(style, collection).use { builder ->
                        for (run in runs) multilineNativeStyle(layout, face, run).use { span ->
                            if (enabled && CssTextDecorationLine.Overline in run.style.textDecorationLines) {
                                span.decorationStyle = DecorationStyle(false, true, false, false,
                                    (run.style.textDecorationColor ?: run.style.color)!!.toInt(), DecorationLineStyle.SOLID, 1f)
                            }
                            builder.pushStyle(span).addText(run.text).popStyle()
                        }
                        builder.build().use { paragraph -> paragraph.layout(layout.size.width.toFloat()); block(paragraph) }
                    }
                }
            }
        }
    }
}

private fun multilineNativeStyle(layout: TextLayoutResult, face: Typeface, run: EpubFootnoteRun): SkTextStyle = SkTextStyle().apply {
    val density = layout.layoutInput.density
    val actualSize = layout.layoutInput.text.spanStyles.map { it.item.fontSize }.distinct().single()
    typeface = face
    fontFamilies = arrayOf("stage93-reference")
    fontStyle = face.fontStyle
    fontSize = with(density) { actualSize.toPx() }
    height = with(density) { layout.layoutInput.text.paragraphStyles.single().item.lineHeight.toPx() } / fontSize
    topRatio = .5f
    color = assertNotNull(run.style.color).toInt()
}

private fun multilineOverlineGlyphRaster(layout: TextLayoutResult): ByteArray = multilineOverlineSurfacePng(layout.size, null) {
    layout.multiParagraph.paint(it.asComposeCanvas(), color = layout.layoutInput.style.color)
}

private fun multilineOverlineSurfacePng(size: IntSize, background: ByteArray?, draw: (Canvas) -> Unit): ByteArray =
    Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
        surface.canvas.clear(0)
        if (background != null) Image.makeFromEncoded(background).use { surface.canvas.drawImage(it, 0f, 0f) }
        draw(surface.canvas)
        surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
    }

private fun multilineOverlinePixels(png: ByteArray): IntArray = ImageIO.read(ByteArrayInputStream(png)).let {
    it.getRGB(0, 0, it.width, it.height, null, 0, it.width)
}

private fun writeMultilineOverlinePair(pair: MultilineOverlinePair, case: MultilineOverlineCase, mode: String, reference: MultilineOverlineReference?) {
    val root = System.getenv("COMPOSE_EPUB_FOOTNOTE_OVERLINE_MULTILINE_OUTPUT")?.let(::File) ?: return
    root.mkdirs()
    val prefix = "$mode-d${pair.density.density.toInt()}-f${pair.density.fontScale.toInt()}"
    for ((name, capture) in listOf("actual" to pair.actual, "control" to pair.control)) {
        File(root, "$prefix-$name-scene.png").writeBytes(capture.scene)
        File(root, "$prefix-$name-body.png").writeBytes(capture.body)
    }
    if (reference != null) {
        File(root, "$prefix-native-glyphs.png").writeBytes(reference.glyphs)
        File(root, "$prefix-native-control.png").writeBytes(reference.control)
        File(root, "$prefix-native-decorated.png").writeBytes(reference.decorated)
    }
    val layout = pair.actual.layout
    val paths = case.ranges.map { layout.getPathForRange(it.first, it.second).getBounds() }
    val style = layout.layoutInput.text.spanStyles.first().item
    val loaded = layout.layoutInput.fontFamilyResolver.resolve(style.fontFamily, style.fontWeight ?: FontWeight.Normal,
        style.fontStyle ?: FontStyle.Normal, style.fontSynthesis ?: FontSynthesis.None).value as FontLoadResult
    File(root, "$prefix-metrics.tsv").writeText(
        "# ZIP=${case.zipSha} font=$multilineOverlineFontSha FlutterDialogGeometry=$multilineOverlineOracleSha multiple=$multilineMultipleOracleSha\n" +
        "dpr\tfontScale\twidthPx\theightPx\tbaselinesPx\tboundsWindow\twholeMarkerPaths\tstrokes\tfaceFamily\tfaceId\taliases\tprimaryAllUtf16\tusedSp\n" +
        listOf(pair.density.density, pair.density.fontScale, layout.size.width, layout.size.height,
            (0 until layout.lineCount).map(layout::getLineBaseline), pair.actual.bounds, paths, readerFootnoteOverlines(layout),
            loaded.typeface?.familyName, loaded.typeface?.uniqueId, loaded.aliases,
            case.text.all { loaded.typeface?.getUTF32Glyph(it.code)?.toInt() != 0 }, style.fontSize)
            .joinToString("\t") + "\n")
}

private suspend fun checkMultilineOverlineGuards(fixture: MultilineOverlineFixture) {
    val popup = fixture.open(false)
    val fonts = assertNotNull(popup.fonts)
    val variants = listOf(multilineGuardText(fonts.text, { it.copy(background = Color.Yellow) }),
        multilineGuardText(fonts.text, { it.copy(shadow = Shadow(Color.Red, Offset(0f, -40f), 2f)) }),
        multilineGuardText(fonts.text, { it.copy(textDecoration = TextDecoration.Underline) }),
        // H21实测通过间隔守卫；H1只验证既有低H准入，不冒充外缘隔离分支的负控。
        multilineGuardText(fonts.text, { it }, height = 1f))
    for (text in variants) {
        val lease = assertNotNull(fonts.presentingLease())
        val changed = ReaderFootnoteFonts(text, lease::close)
        val oldLease = assertNotNull(fonts.presentingLease())
        val old = ReaderFootnoteFonts(AnnotatedString(text.text, text.spanStyles, text.paragraphStyles), oldLease::close)
        try {
            val actual = captureMultilineOverlineDialog(popup.copy(fonts = changed), fixture.resolver, cssDensity)
            val control = captureMultilineOverlineDialog(popup.copy(fonts = old), fixture.resolver, cssDensity)
            assertTrue(actual.layout.lineCount > 1)
            assertTrue(readerFootnoteOverlines(actual.layout).isEmpty())
            assertContentEquals(multilineOverlinePixels(control.body), multilineOverlinePixels(actual.body),
                "未准入的多行必须保留去marker旧消费，不产生补线")
        } finally { changed.close(); old.close() }
    }
    val measurer = TextMeasurer(fixture.resolver, cssDensity, LayoutDirection.Ltr)
    val rootShadow = measurer.measure(fonts.text, style = androidx.compose.ui.text.TextStyle(
        shadow = Shadow(Color.Red, Offset(0f, -40f), 2f)), constraints = Constraints.fixedWidth(520))
    assertTrue(rootShadow.lineCount > 1)
    assertTrue(readerFootnoteOverlines(rootShadow).isEmpty(), "root shadow同样不得交换绘制顺序")
}

private fun multilineGuardText(text: AnnotatedString, mutation: (SpanStyle) -> SpanStyle, height: Float? = null): AnnotatedString =
    buildAnnotatedString {
        append(text.text)
        text.spanStyles.forEach { addStyle(mutation(it.item), it.start, it.end) }
        text.paragraphStyles.forEach { addStyle(if (height == null) it.item else it.item.copy(lineHeight = height.sp), it.start, it.end) }
        text.getStringAnnotations(ReaderFootnoteOverlineTag, 0, text.length).forEach {
            addStringAnnotation(it.tag, it.item, it.start, it.end)
        }
    }

private class MultilineOverlineFixture(val book: EpubBook, val case: MultilineOverlineCase, scope: CoroutineScope) {
    private val platform = desktopReaderFontPlatform()
    val resolver = platform.createResolver()
    private val owner = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + owner)
    val reader = ReaderSession(book, { Image.makeFromEncoded(it).toComposeImageBitmap() }, platform.bookFonts(lazyOf(resolver)),
        lazyOf(resolver), sessionScope)
    private val paged = ReaderFootnoteController(reader, PageTurn(reader, sessionScope), sessionScope)
    private val continuous = ScrollFootnoteController(reader, sessionScope)
    private val chapter = book.loadChapter(0)

    suspend fun start() {
        assertEquals(multilineOverlineFontSha, multilineOverlineDigest(assertNotNull(book.readResource("OPS/fonts/regular.otf"))))
        reader.setViewport(IntSize(900, 1400), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
        page()
    }

    suspend fun setScroll() { reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll); page() }

    private suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }

    suspend fun open(scroll: Boolean): ReaderFootnotePopup {
        val page = page()
        val path = chapter.links.single { it.href == "#overline" }.sourcePath
        if (scroll) {
            val visible = reader.scrollPages.first { it.chapterIndex == 0 && it.pageIndex == 0 }
            val content = visible.segment.content
            val hit = hit(content, path) { reader.hitTestScrollPage(0, 0, it) }
            continuous.open(visible, content, hit, centerTap = false, onOpenMenu = { error("注号不应打开菜单") })
        } else {
            val hit = hit(page, path, reader::hitTestCurrentPage)
            paged.tap(hit.rect.center, IntSize(900, 1400), Offset.Zero, 1f,
                fullScreenNext = false, enabled = true, openMenu = { error("注号不应打开菜单") })
        }
        return withTimeout(5_000) {
            while ((if (scroll) continuous.popup else paged.popup) == null) delay(1)
            assertNotNull(if (scroll) continuous.popup else paged.popup)
        }
    }

    private fun hit(page: ReaderPage, path: List<Int>, hitTest: (Offset) -> ReaderPageHit?): ReaderPageHit {
        for (line in page.lines) for (run in line.sourceRuns) {
            if (run.domPath.take(path.size) != path) continue
            for (offset in run.layoutStart until run.layoutEnd) {
                val box = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (!box.isEmpty) hitTest(box.center)?.takeIf { it.point.sourcePath.take(path.size) == path }?.let { return it }
            }
        }
        error("正式页面找不到注号路径：$path")
    }

    suspend fun close() {
        paged.dismiss(); continuous.dismiss()
        owner.cancelAndJoin()
        reader.closeFontResources()
    }
}

private fun withMultilineOverlineSession(case: MultilineOverlineCase, test: suspend (MultilineOverlineFixture) -> Unit) {
    check(System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) { "本段受测平台为macOS" }
    val input = checkNotNull(System.getenv(case.environment)) { "正式词域Dialog验证必须提供${case.environment}，不允许缺省跳过" }
    val file = File(input)
    assertEquals(case.zipSha, multilineOverlineDigest(file.readBytes()), "必须使用已锁新词域ZIP，不能修改原87ZIP")
    val book = EpubBook.open(file.absolutePath.toPath())
    try { runBlocking {
        val fixture = MultilineOverlineFixture(book, case, this)
        try { fixture.start(); test(fixture) } finally { fixture.close() }
    } } finally { book.close() }
}

private fun multilineOverlineDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
