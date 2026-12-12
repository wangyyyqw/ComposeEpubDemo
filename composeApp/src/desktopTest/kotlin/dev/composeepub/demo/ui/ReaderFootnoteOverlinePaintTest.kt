@file:OptIn(androidx.compose.ui.text.ExperimentalTextApi::class)

package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.translate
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
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubFootnoteRun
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
import kotlin.test.assertTrue

/** 正式ZIP→两控制器→正式Dialog场景，不能用multiParagraph重绘冒充modifier已消费。 */
class ReaderFootnoteOverlinePaintTest {
    @Test
    fun `分页原ZIP上划线在真实Dialog中与独立原生几何和冻结透明度逐像素比较`() =
        withOverlineSession { checkOverlineMatrix(it, scroll = false) }

    @Test
    fun `连续滚动原ZIP上划线进入同一真实Dialog并保持布局与实际字体`() =
        withOverlineSession { checkOverlineMatrix(it, scroll = true) }

    @Test
    fun `无标注与空白组合字簇RTL及复合装饰保留旧消费`() = withOverlineSession { fixture ->
        val popup = fixture.open(scroll = false)
        val note = assertNotNull(popup.resolved.footnote)
        val paragraph = assertNotNull(note.displayContent).paragraphs.single()
        val family = assertNotNull(popup.fonts).text.spanStyles.map { it.item.fontFamily }.distinct().single()
        val variants = listOf(paragraph.copy(runs = paragraph.runs.map { run ->
            run.copy(style = run.style.copy(textDecorationLines = emptySet()))
        }), paragraph.copy(runs = paragraph.runs.map { if (it.text == "OVERLINE") it.copy(text = "OVER LINE") else it }),
            paragraph.copy(runs = paragraph.runs.map { if (it.text == "OVERLINE") it.copy(text = "a\u0301") else it }),
            paragraph.copy(style = paragraph.style.copy(direction = CssDirection.Rtl)),
            paragraph.copy(runs = paragraph.runs.map { it.copy(style = it.style.copy(
                textDecorationLines = setOf(CssTextDecorationLine.Overline, CssTextDecorationLine.Underline))) }))
        // Resolver为sealed，公开API不能包计数；无marker仅验证公共返回，早返回属于静态证据。
        val measurer = TextMeasurer(fixture.resolver, cssDensity, LayoutDirection.Ltr)
        for (variant in variants) {
            val projected = projectReaderFootnoteText(assertNotNull(note.displayContent).copy(paragraphs = listOf(variant)),
                { family }, {})
            val layout = measurer.measure(projected, constraints = Constraints.fixedWidth(520))
            assertTrue(readerFootnoteOverlines(layout).isEmpty())
        }
        val complex = paragraph.copy(runs = paragraph.runs.map {
            if (it.text == "OVERLINE") it.copy(text = "a\u0301".repeat(40)) else it
        })
        val complexText = projectReaderFootnoteText(assertNotNull(note.displayContent).copy(paragraphs = listOf(complex)), { family }, {})
        val wrapped = measurer.measure(complexText, constraints = Constraints.fixedWidth(60))
        assertTrue(wrapped.lineCount > 1)
        assertTrue(readerFootnoteOverlines(wrapped).isEmpty())
    }
}

private const val overlineInputSha = "501c51a6d9db8a9876a502cdb2410b407312396e5310ca07e493b4d419b681ab"
private const val overlineFontSha = "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52"
private const val overlineOracleSha = "7f9cafdc9112e3946a5fecd919e24db73f1c601e32ae79d0be8e5694bb3c28a6"
private const val overlinePixelSha = "f7fbee8ea862dae97ec25f3a78fc6a06d2f80ed3b59610eea80417dc1c94b895"
private const val overlineText = "甲alpha OVERLINE 甲beta"
private data class OverlineCapture(val layout: TextLayoutResult, val body: ByteArray, val scene: ByteArray, val bounds: Rect)
private data class OverlinePair(val actual: OverlineCapture, val control: OverlineCapture, val density: Density)
private data class OverlineReference(val glyphs: ByteArray, val overlay: ByteArray, val baseline: Float, val height: Float)
private data class OverlineDifference(val bounds: List<Int>, val pixels: Int)

private suspend fun checkOverlineMatrix(fixture: OverlineFixture, scroll: Boolean) {
    if (scroll) fixture.setScroll()
    val popup = fixture.open(scroll)
    val note = assertNotNull(popup.resolved.footnote)
    val fonts = assertNotNull(popup.fonts)
    assertEquals(overlineText, fonts.text.text)
    assertEquals(listOf(7 to 15), fonts.text.getStringAnnotations(ReaderFootnoteOverlineTag, 0, fonts.text.length)
        .map { it.start to it.end })
    val lease = assertNotNull(fonts.presentingLease())
    // 仅移除overline marker；所有SpanStyle/ParagraphStyle及原DTO、其他装饰成员原样保留。
    val controlFonts = ReaderFootnoteFonts(AnnotatedString(fonts.text.text, fonts.text.spanStyles, fonts.text.paragraphStyles), lease::close)
    try {
        val pairs = mutableListOf<OverlinePair>()
        for (dpr in listOf(1f, 2f)) for (scale in listOf(1f, 2f)) {
            val density = Density(dpr, scale)
            pairs += OverlinePair(captureOverlineDialog(popup, fixture.resolver, density),
                captureOverlineDialog(popup.copy(fonts = controlFonts), fixture.resolver, density), density)
            writeOverlinePair(pairs.last(), if (scroll) "scroll" else "paged", null)
        }
        val mode = if (scroll) "scroll" else "paged"
        // 先保存全部真实场景，再断言；失败轮不能丢失其余尺度的原始图。
        pairs.forEach { writeOverlinePair(it, mode, null) }
        val references = pairs.map { nativeOverlineReference(it.control, note) }
        pairs.zip(references).forEach { (pair, reference) -> writeOverlinePair(pair, mode, reference) }
        pairs.zip(references).forEach { (pair, reference) -> assertOverlinePair(pair, reference) }
    } finally { controlFonts.close() }
}

private fun assertOverlinePair(pair: OverlinePair, reference: OverlineReference) {
    val actual = pair.actual.layout
    val control = pair.control.layout
    val dpr = pair.density.density
    val scale = pair.density.fontScale
    assertEquals(1, actual.lineCount)
    assertEquals((520 * dpr).toInt(), actual.size.width)
    assertEquals((40 * dpr * scale).toInt(), actual.size.height)
    assertEquals(28.65001678466797f * dpr * scale, actual.getLineBaseline(0), .01f)
    assertEquals(control.size, actual.size)
    assertEquals(control.layoutInput.text.spanStyles, actual.layoutInput.text.spanStyles)
    assertEquals(control.layoutInput.text.paragraphStyles, actual.layoutInput.text.paragraphStyles)
    assertEquals(control.getLineBaseline(0), actual.getLineBaseline(0), .01f)
    assertTrue(actual.layoutInput.text.spanStyles.all { it.item.fontSize == 20.sp })
    assertEquals(reference.baseline, actual.getLineBaseline(0), .01f)
    assertEquals(reference.height, actual.size.height.toFloat(), .01f)
    assertContentEquals(pngPixels(reference.glyphs), pngPixels(overlineGlyphRaster(control)),
        "同借用face的独立native Paragraph无装饰glyph必须先匹配实际Dialog布局重绘，避免参考字体不等")
    assertDecorationRendering(actual, pair.actual.body, pair.control.body, reference.overlay)
    val alpha = assertFrozenOverlinePixels(actual, pair.density)
    val visible = pngPixels(pair.actual.body)
    val plain = pngPixels(pair.control.body)
    assertTrue(alpha.indices.all { (alpha[it].toInt() != 0) == (visible[it] != plain[it]) },
        "正式弹窗的逐点覆盖范围必须与独立冻结透明图一致")
    val difference = overlineDifference(pair.actual.body, pair.control.body)
    assertTrue(difference.pixels > 0, "真实场景中必须实际出现上划线")
    val expected = frozenOverlineDifference(dpr, scale)
    // 原场景含背景合成的额外像素，单独报告，不用它反推透明线宽。
    if (difference != expected) println("原始弹窗与当前正文的差异框及像素数不同，密度 $dpr 字号 $scale，冻结 $expected，当前 $difference")
}

/** 原始87实际Dialog pair；bounds为正文原点物理半开框，非MAX selection top。 */
private fun frozenOverlineDifference(dpr: Float, scale: Float): OverlineDifference = when (dpr to scale) {
    1f to 1f -> OverlineDifference(listOf(78, 5, 185, 7), 213)
    1f to 2f -> OverlineDifference(listOf(157, 10, 372, 14), 853)
    2f to 1f -> OverlineDifference(listOf(157, 10, 370, 13), 639)
    2f to 2f -> OverlineDifference(listOf(315, 20, 739, 25), 2120)
    else -> error("未经冻结oracle采集的尺度")
}

@OptIn(InternalComposeUiApi::class)
private suspend fun captureOverlineDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver, density: Density): OverlineCapture {
    val owners = mutableSetOf<SemanticsOwner>()
    val size = IntSize((640 * density.density).toInt(), (3000 * density.density).toInt())
    val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = currentCoroutineContext(), platformContext = overlinePlatform(owners, size))
    try {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            scene.setContent { MaterialTheme { ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images,
                {}, popup.fonts, resolver) } }
            withTimeout(5_000) {
                do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (scene.hasInvalidations())
            }
            val node = owners.flatMap { overlineNodes(it.unmergedRootSemanticsNode) }.single { candidate ->
                candidate.config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text == overlineText
            }
            val layouts = mutableListOf<TextLayoutResult>()
            assertTrue(assertNotNull(node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action).invoke(layouts))
            val bounds = node.boundsInWindow
            assertEquals(node.size.width.toFloat(), bounds.width, .001f, "正式Dialog正文必须完整可见，不得使用被窗口裁短的宽")
            assertEquals(node.size.height.toFloat(), bounds.height, .001f)
            assertTrue(bounds.left >= 0f && bounds.top >= 0f && bounds.right <= size.width && bounds.bottom <= size.height)
            val png = surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes }
            }
            assertEquals(layouts.single().size, node.size)
            return OverlineCapture(layouts.single(), cropOverlineBody(png, bounds), png, bounds)
        }
    } finally { scene.close() }
}

@OptIn(InternalComposeUiApi::class)
private fun overlinePlatform(owners: MutableSet<SemanticsOwner>, size: IntSize): PlatformContext = object : PlatformContext by PlatformContext.Empty {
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

private fun overlineNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::overlineNodes)

private fun cropOverlineBody(png: ByteArray, bounds: Rect): ByteArray {
    val coordinates = listOf(bounds.left, bounds.top, bounds.right, bounds.bottom)
    coordinates.forEach { assertEquals(it.roundToInt().toFloat(), it, .001f, "真实scene crop不得丢失分数坐标") }
    val image = ImageIO.read(ByteArrayInputStream(png))
    assertTrue(bounds.left >= 0f && bounds.top >= 0f && bounds.right <= image.width && bounds.bottom <= image.height)
    val cropped = image.getSubimage(bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
    assertTrue(cropped.getRGB(0, 0, cropped.width, cropped.height, null, 0, cropped.width).all { it ushr 24 == 255 },
        "用于独立native叠画的Dialog正文对照必须完全不透明")
    return ByteArrayOutputStream().use { stream -> ImageIO.write(cropped, "PNG", stream); stream.toByteArray() }
}

private fun nativeOverlineReference(control: OverlineCapture, note: EpubFootnote): OverlineReference {
    val layout = control.layout
    val glyphs = withNativeOverlineParagraph(layout, note, enabled = false, transparentGlyphs = false) { native ->
        assertEquals(1, native.lineNumber)
        assertEquals(layout.getLineBaseline(0), native.lineMetrics.single().baseline.toFloat(), .01f)
        assertEquals(layout.size.height.toFloat(), native.height, .01f)
        overlineSurfacePng(layout.size, null) { native.paint(it, 0f, 0f) }
    }
    return withNativeOverlineParagraph(layout, note, enabled = true, transparentGlyphs = true) { native ->
        assertEquals(1, native.lineNumber)
        OverlineReference(glyphs, overlineSurfacePng(layout.size, control.body) { native.paint(it, 0f, 0f) },
            native.lineMetrics.single().baseline.toFloat(), native.height)
    }
}

/** 独立参考只把公开native overline位交给SkParagraph；不读取产品stroke或计算线位/厚度。 */
private fun <T> withNativeOverlineParagraph(layout: TextLayoutResult, note: EpubFootnote, enabled: Boolean,
    transparentGlyphs: Boolean, block: (Paragraph) -> T): T {
    val runs = assertNotNull(note.displayContent).paragraphs.single().runs
    assertEquals(overlineText, runs.joinToString("") { it.text })
    val input = layout.layoutInput
    val fontStyle = input.style.toSpanStyle().merge(input.text.spanStyles[0].item)
    val loaded = input.fontFamilyResolver.resolve(fontStyle.fontFamily, fontStyle.fontWeight ?: FontWeight.Normal,
        fontStyle.fontStyle ?: FontStyle.Normal, fontStyle.fontSynthesis ?: FontSynthesis.None).value as FontLoadResult
    val face = assertNotNull(loaded.typeface)
    assertTrue(overlineText.all { face.getUTF32Glyph(it.code).toInt() != 0 })
    return TypefaceFontProvider().use { provider ->
        provider.registerTypeface(face, "stage89-reference")
        FontCollection().use { collection ->
            collection.setAssetFontManager(provider).setEnableFallback(false)
            nativeOverlineStyle(layout, face, transparentGlyphs, runs[0]).use { root ->
                ParagraphStyle().use { style ->
                    style.textStyle = root
                    style.direction = Direction.LTR
                    style.alignment = Alignment.LEFT
                    style.heightMode = HeightMode.ALL
                    style.fontRastrSettings = FontRastrSettings(FontEdging.ANTI_ALIAS, FontHinting.NORMAL, true)
                    ParagraphBuilder(style, collection).use { builder ->
                        for (run in runs) nativeOverlineStyle(layout, face, transparentGlyphs, run).use { span ->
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

private fun nativeOverlineStyle(layout: TextLayoutResult, face: Typeface, transparentGlyphs: Boolean,
    run: EpubFootnoteRun): SkTextStyle = SkTextStyle().apply {
    val density = layout.layoutInput.density
    val actualSize = layout.layoutInput.text.spanStyles.map { it.item.fontSize }.distinct().single()
    typeface = face
    fontFamilies = arrayOf("stage89-reference")
    fontStyle = face.fontStyle
    fontSize = with(density) { actualSize.toPx() }
    height = with(density) { layout.layoutInput.text.paragraphStyles.single().item.lineHeight.toPx() } / fontSize
    topRatio = .5f
    color = if (transparentGlyphs) 0 else assertNotNull(run.style.color).toInt()
}

private fun overlineGlyphRaster(layout: TextLayoutResult): ByteArray = overlineSurfacePng(layout.size, null) {
    layout.multiParagraph.paint(it.asComposeCanvas(), color = layout.layoutInput.style.color)
}

private fun overlineSurfacePng(size: IntSize, background: ByteArray?, draw: (Canvas) -> Unit): ByteArray =
    Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
        surface.canvas.clear(0)
        if (background != null) Image.makeFromEncoded(background).use { surface.canvas.drawImage(it, 0f, 0f) }
        draw(surface.canvas)
        surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
    }

private fun pngPixels(png: ByteArray): IntArray = ImageIO.read(ByteArrayInputStream(png)).let {
    it.getRGB(0, 0, it.width, it.height, null, 0, it.width)
}

private fun overlineDifference(actual: ByteArray, control: ByteArray): OverlineDifference {
    val image = ImageIO.read(ByteArrayInputStream(actual))
    val pixels = pngPixels(actual)
    val old = pngPixels(control)
    val changed = pixels.indices.filter { pixels[it] != old[it] }
    if (changed.isEmpty()) return OverlineDifference(emptyList(), 0)
    return OverlineDifference(listOf(changed.minOf { it % image.width }, changed.minOf { it / image.width },
        changed.maxOf { it % image.width } + 1, changed.maxOf { it / image.width } + 1), changed.size)
}

private fun writeOverlinePair(pair: OverlinePair, mode: String, reference: OverlineReference?) {
    val root = System.getenv("COMPOSE_EPUB_FOOTNOTE_OVERLINE_OUTPUT")?.let(::File) ?: return
    root.mkdirs()
    val prefix = "$mode-d${pair.density.density.toInt()}-f${pair.density.fontScale.toInt()}"
    for ((name, capture) in listOf("actual" to pair.actual, "control" to pair.control)) {
        File(root, "$prefix-$name-scene.png").writeBytes(capture.scene)
        File(root, "$prefix-$name-body.png").writeBytes(capture.body)
    }
    if (reference != null) {
        File(root, "$prefix-native-glyphs.png").writeBytes(reference.glyphs)
        File(root, "$prefix-native-overlay.png").writeBytes(reference.overlay)
    }
    val actual = pair.actual.layout
    val style = actual.layoutInput.text.spanStyles.map { it.item }.first()
    val resolved = actual.layoutInput.fontFamilyResolver.resolve(style.fontFamily, style.fontWeight ?: FontWeight.Normal,
        style.fontStyle ?: FontStyle.Normal, style.fontSynthesis ?: FontSynthesis.None).value as FontLoadResult
    val diff = overlineDifference(pair.actual.body, pair.control.body)
    val frozen = frozenOverlineDifference(pair.density.density, pair.density.fontScale)
    File(root, "$prefix-frozen.tsv").writeText(
        "冻结差异框\t冻结像素数\t当前差异框\t当前像素数\t完全一致\n" +
            "${frozen.bounds}\t${frozen.pixels}\t${diff.bounds}\t${diff.pixels}\t${diff == frozen}\n")
    File(root, "$prefix-metrics.tsv").writeText(
        "# ZIP=$overlineInputSha font=$overlineFontSha FlutterDialog=$overlineOracleSha pixels=$overlinePixelSha\n" +
        "dpr\tfontScale\twidthPx\theightPx\tbaselinePx\tboundsWindow\tfaceFamily\tfaceId\taliases\tprimaryAllUtf16\tusedSp\tdiffBounds\tdiffCount\n" +
        listOf(pair.density.density, pair.density.fontScale, actual.size.width, actual.size.height,
            actual.getLineBaseline(0), pair.actual.bounds, resolved.typeface?.familyName, resolved.typeface?.uniqueId,
            resolved.aliases, overlineText.all { resolved.typeface?.getUTF32Glyph(it.code)?.toInt() != 0 },
            style.fontSize, diff.bounds, diff.pixels).joinToString("\t") + "\n")
}

private class OverlineFixture(val book: EpubBook, scope: CoroutineScope) {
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
        assertEquals(overlineFontSha, overlineDigest(assertNotNull(book.readResource("OPS/fonts/regular.otf"))))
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

private fun withOverlineSession(test: suspend (OverlineFixture) -> Unit) {
    check(System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) { "本段受测平台为macOS" }
    val input = checkNotNull(System.getenv("COMPOSE_EPUB_FOOTNOTE_OVERLINE_INPUT")) {
        "真实Dialog验证必须提供COMPOSE_EPUB_FOOTNOTE_OVERLINE_INPUT，不允许缺省跳过"
    }
    val file = File(input)
    assertEquals(overlineInputSha, overlineDigest(file.readBytes()), "必须使用87真实Dialog原ZIP")
    val book = EpubBook.open(file.absolutePath.toPath())
    try { runBlocking {
        val fixture = OverlineFixture(book, this)
        try { fixture.start(); test(fixture) } finally { fixture.close() }
    } } finally { book.close() }
}

private fun overlineDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
