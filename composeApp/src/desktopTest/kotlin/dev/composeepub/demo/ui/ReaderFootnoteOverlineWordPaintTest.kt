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

/** 新ZIP→Session→两种控制器→正式Dialog；原87的严格raw比较仍在旧测试中原样保留。 */
class ReaderFootnoteOverlineWordPaintTest {
    @Test
    fun `紧邻正文的带括号数字脚注在弹窗中按真实编号范围绘制上划线`() =
        withWordOverlineSession(wordOverlineCases.first()) { fixture ->
            val popup = fixture.open(false)
            val note = assertNotNull(popup.resolved.footnote)
            val content = assertNotNull(note.displayContent)
            val paragraph = content.paragraphs.single()
            val family = assertNotNull(popup.fonts).text.spanStyles.map { it.item.fontFamily }.distinct().single()
            for (marker in listOf("[03]", "〔22〕")) {
                val runs = paragraph.runs.map { run ->
                    val label = if (CssTextDecorationLine.Overline in run.style.textDecorationLines) marker else run.text.trim()
                    run.copy(text = label)
                }
                val changed = content.copy(paragraphs = listOf(paragraph.copy(runs = runs)))
                val text = projectReaderFootnoteText(changed, { family }, {})
                val plain = AnnotatedString(text.text, text.spanStyles, text.paragraphStyles)
                val actual = ReaderFootnoteFonts(text) {}
                val control = ReaderFootnoteFonts(plain) {}
                try {
                    for (density in listOf(Density(1f), Density(2f, 2f))) {
                        val visible = captureWordOverlineDialog(popup.copy(fonts = actual), fixture.resolver, density)
                        val blank = captureWordOverlineDialog(popup.copy(fonts = control), fixture.resolver, density)
                        val reference = wordNativeOverlineReference(blank, note.copy(displayContent = changed))
                        assertContentEquals(wordOverlinePixels(reference.overlay), wordOverlinePixels(visible.body))
                        assertTrue(!wordOverlinePixels(visible.body).contentEquals(wordOverlinePixels(blank.body)))
                    }
                } finally {
                    actual.close()
                    control.close()
                }
            }
        }

    @Test
    fun `分页小写完整词在正式Dialog中消费真实字体上划线`() =
        withWordOverlineSession(wordOverlineCases.first()) { checkWordOverlineMatrix(it, false) }

    @Test
    fun `分页中文完整词在正式Dialog中消费真实字体上划线`() =
        withWordOverlineSession(wordOverlineCases.last()) { checkWordOverlineMatrix(it, false) }

    @Test
    fun `连续滚动小写完整词进入正式Dialog且保持四尺度几何`() =
        withWordOverlineSession(wordOverlineCases.first()) { checkWordOverlineMatrix(it, true) }

    @Test
    fun `连续滚动中文完整词进入正式Dialog且保持四尺度几何`() =
        withWordOverlineSession(wordOverlineCases.last()) { checkWordOverlineMatrix(it, true) }

    @Test
    fun `混脚本标点字簇及代理字仍不进入完整词绘制`() = withWordOverlineSession(wordOverlineCases.first()) { fixture ->
        val popup = fixture.open(false)
        val content = assertNotNull(assertNotNull(popup.resolved.footnote).displayContent)
        val paragraph = content.paragraphs.single()
        val family = assertNotNull(popup.fonts).text.spanStyles.map { it.item.fontFamily }.distinct().single()
        val measurer = TextMeasurer(fixture.resolver, cssDensity, LayoutDirection.Ltr)
        for (word in listOf("[12〕", "〔A〕", "[]", "over中文", "中文over", "over.line", "中文，", "a\u0301", "😀")) {
            val changed = paragraph.copy(runs = paragraph.runs.map { run ->
                if (CssTextDecorationLine.Overline in run.style.textDecorationLines) run.copy(text = word) else run
            })
            val text = projectReaderFootnoteText(content.copy(paragraphs = listOf(changed)), { family }, {})
            val layout = measurer.measure(text, constraints = Constraints.fixedWidth(520))
            assertEquals(1, layout.lineCount)
            assertTrue(readerFootnoteOverlines(layout).isEmpty(), word)
        }
    }
}

private const val wordOverlineFontSha = "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52"
private const val wordOverlineOracleSha = "1bfc2e94ac641997c390bf98029566aee1d1fe5bb14f9d35e3de77f04d657d9b"
private data class WordOverlineCase(val word: String, val environment: String, val zipSha: String) {
    val text: String get() = "甲alpha $word 甲beta"
    val end: Int get() = 7 + word.length
}
private val wordOverlineCases = listOf(
    WordOverlineCase("overline", "COMPOSE_EPUB_FOOTNOTE_OVERLINE_LOWERCASE_INPUT",
        "93b6d577718120846c8cef83b2e2f8ac7d11b16687bd75f86c7fde0ac65ccf39"),
    WordOverlineCase("中文上划线", "COMPOSE_EPUB_FOOTNOTE_OVERLINE_CJK_INPUT",
        "23a070aad0b44daf79635af157fc3a350b995aef45b21cacb3f7338518fac6fb"),
)
private data class WordOverlineCapture(val layout: TextLayoutResult, val body: ByteArray, val scene: ByteArray, val bounds: Rect)
private data class WordOverlinePair(val actual: WordOverlineCapture, val control: WordOverlineCapture, val density: Density)
private data class WordOverlineReference(val glyphs: ByteArray, val overlay: ByteArray, val baseline: Float, val height: Float)

private suspend fun checkWordOverlineMatrix(fixture: WordOverlineFixture, scroll: Boolean) {
    if (scroll) fixture.setScroll()
    val popup = fixture.open(scroll)
    val note = assertNotNull(popup.resolved.footnote)
    val fonts = assertNotNull(popup.fonts)
    val case = fixture.case
    assertEquals(case.text, fonts.text.text)
    assertEquals(listOf(7 to case.end), fonts.text.getStringAnnotations(ReaderFootnoteOverlineTag, 0, fonts.text.length)
        .map { it.start to it.end })
    val lease = assertNotNull(fonts.presentingLease())
    // 去marker就是此功能启用前的真实消费，Span/段落/字体租约不变。
    val old = ReaderFootnoteFonts(AnnotatedString(fonts.text.text, fonts.text.spanStyles, fonts.text.paragraphStyles), lease::close)
    try {
        val mode = "${if (scroll) "scroll" else "paged"}-${if (case.word == "overline") "lowercase" else "cjk"}"
        val pairs = mutableListOf<WordOverlinePair>()
        for (dpr in listOf(1f, 2f)) for (scale in listOf(1f, 2f)) {
            val density = Density(dpr, scale)
            pairs += WordOverlinePair(captureWordOverlineDialog(popup, fixture.resolver, density),
                captureWordOverlineDialog(popup.copy(fonts = old), fixture.resolver, density), density)
            writeWordOverlinePair(pairs.last(), case, mode, null)
        }
        val references = pairs.map { wordNativeOverlineReference(it.control, note) }
        pairs.zip(references).forEach { (pair, reference) -> writeWordOverlinePair(pair, case, mode, reference) }
        pairs.zip(references).forEach { (pair, reference) ->
            assertSame(fixture.resolver, pair.actual.layout.layoutInput.fontFamilyResolver)
            assertWordOverlinePair(pair, reference, case)
        }
    } finally { old.close() }
}

private fun assertWordOverlinePair(pair: WordOverlinePair, reference: WordOverlineReference, case: WordOverlineCase) {
    val actual = pair.actual.layout
    val control = pair.control.layout
    val dpr = pair.density.density
    val scale = pair.density.fontScale
    assertEquals(1, actual.lineCount)
    assertEquals(IntSize((520 * dpr).toInt(), (40 * dpr * scale).toInt()), actual.size)
    assertEquals(28.65001678466797f * dpr * scale, actual.getLineBaseline(0), .01f)
    assertEquals(control.size, actual.size)
    assertEquals(control.getLineBaseline(0), actual.getLineBaseline(0), .01f)
    assertEquals(control.layoutInput.text.spanStyles, actual.layoutInput.text.spanStyles)
    assertEquals(control.layoutInput.text.paragraphStyles, actual.layoutInput.text.paragraphStyles)
    assertTrue(actual.layoutInput.text.spanStyles.all { it.item.fontSize == 20.sp })
    assertEquals(reference.baseline, actual.getLineBaseline(0), .01f)
    assertEquals(reference.height, actual.size.height.toFloat(), .01f)
    val expected = wordFrozenOverlineRect(case, scale)
    val stroke = readerFootnoteOverlines(actual).single().rect
    listOf(stroke.left, stroke.top, stroke.right, stroke.bottom).zip(expected).forEach { (used, oracle) ->
        assertEquals(oracle * dpr, used, .01f, "冻结正式Dialog公开range/实际字体metrics几何，不能用像素mask反推")
    }
    val selection = actual.getPathForRange(7, case.end).getBounds()
    assertEquals(expected[0] * dpr, selection.left, .01f)
    assertEquals(expected[2] * dpr, selection.right, .01f)
    assertContentEquals(wordOverlinePixels(reference.glyphs), wordOverlinePixels(wordOverlineGlyphRaster(control)),
        "独立native未装饰glyph必须先等实际Text布局的glyph，以验证相同resolved face与字号")
    assertContentEquals(wordOverlinePixels(reference.overlay), wordOverlinePixels(pair.actual.body),
        "正式Text绘制结果必须逐RGBA等独立native overline，参考不消费产品rect/厚度")
    assertTrue(!wordOverlinePixels(pair.actual.body).contentEquals(wordOverlinePixels(pair.control.body)))
}

/** word-extension-r5真实Dialog；自然ascent/公开MAX横边+同字体CoreText厚度，非原87新预期。 */
private fun wordFrozenOverlineRect(case: WordOverlineCase, scale: Float): List<Float> = when (case.word to scale) {
    "overline" to 1f -> listOf(78.91999816894531f, 5.129970550537109f, 158.3199920654297f, 6.129970550537109f)
    "overline" to 2f -> listOf(157.8400115966797f, 10.259941101074219f, 316.6400451660156f, 12.259941101074219f)
    "中文上划线" to 1f -> listOf(78.91999816894531f, 5.129970550537109f, 178.9199981689453f, 6.129970550537109f)
    "中文上划线" to 2f -> listOf(157.8400115966797f, 10.259941101074219f, 357.84002685546875f, 12.259941101074219f)
    else -> error("未经冻结正式Dialog采集的词域/尺度")
}

@OptIn(InternalComposeUiApi::class)
private suspend fun captureWordOverlineDialog(popup: ReaderFootnotePopup, resolver: FontFamily.Resolver,
    density: Density): WordOverlineCapture {
    val owners = mutableSetOf<SemanticsOwner>()
    val size = IntSize((640 * density.density).toInt(), (3000 * density.density).toInt())
    val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = currentCoroutineContext(), platformContext = wordOverlinePlatform(owners, size))
    try {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            scene.setContent { MaterialTheme { ReaderFootnoteDialog(assertNotNull(popup.resolved.footnote), popup.images,
                {}, popup.fonts, resolver) } }
            withTimeout(5_000) {
                do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (scene.hasInvalidations())
            }
            val text = assertNotNull(popup.fonts).text.text
            val node = owners.flatMap { wordOverlineNodes(it.unmergedRootSemanticsNode) }.single {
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
            return WordOverlineCapture(layouts.single(), cropWordOverlineBody(png, bounds), png, bounds)
        }
    } finally { scene.close() }
}

@OptIn(InternalComposeUiApi::class)
private fun wordOverlinePlatform(owners: MutableSet<SemanticsOwner>, size: IntSize): PlatformContext = object : PlatformContext by PlatformContext.Empty {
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

private fun wordOverlineNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::wordOverlineNodes)

private fun cropWordOverlineBody(png: ByteArray, bounds: Rect): ByteArray {
    listOf(bounds.left, bounds.top, bounds.right, bounds.bottom).forEach { assertEquals(it.roundToInt().toFloat(), it, .001f) }
    val image = ImageIO.read(ByteArrayInputStream(png))
    val cropped = image.getSubimage(bounds.left.toInt(), bounds.top.toInt(), bounds.width.toInt(), bounds.height.toInt())
    assertTrue(cropped.getRGB(0, 0, cropped.width, cropped.height, null, 0, cropped.width).all { it ushr 24 == 255 })
    return ByteArrayOutputStream().use { stream -> ImageIO.write(cropped, "PNG", stream); stream.toByteArray() }
}

private fun wordNativeOverlineReference(control: WordOverlineCapture, note: EpubFootnote): WordOverlineReference {
    val layout = control.layout
    val glyphs = withWordNativeParagraph(layout, note, false, false) { native ->
        assertEquals(1, native.lineNumber)
        assertEquals(layout.getLineBaseline(0), native.lineMetrics.single().baseline.toFloat(), .01f)
        assertEquals(layout.size.height.toFloat(), native.height, .01f)
        wordOverlineSurfacePng(layout.size, null) { native.paint(it, 0f, 0f) }
    }
    return withWordNativeParagraph(layout, note, true, true) { native ->
        assertEquals(1, native.lineNumber)
        WordOverlineReference(glyphs, wordOverlineSurfacePng(layout.size, control.body) { native.paint(it, 0f, 0f) },
            native.lineMetrics.single().baseline.toFloat(), native.height)
    }
}

/** 只给同版本SkParagraph原生overline位，不调用产品线位、厚度或range算法。 */
private fun <T> withWordNativeParagraph(layout: TextLayoutResult, note: EpubFootnote, enabled: Boolean,
    transparentGlyphs: Boolean, block: (Paragraph) -> T): T {
    val runs = assertNotNull(note.displayContent).paragraphs.single().runs
    val input = layout.layoutInput
    assertEquals(input.text.text, runs.joinToString("") { it.text })
    val fontStyle = input.style.toSpanStyle().merge(input.text.spanStyles.first().item)
    val loaded = input.fontFamilyResolver.resolve(fontStyle.fontFamily, fontStyle.fontWeight ?: FontWeight.Normal,
        fontStyle.fontStyle ?: FontStyle.Normal, fontStyle.fontSynthesis ?: FontSynthesis.None).value as FontLoadResult
    val face = assertNotNull(loaded.typeface)
    assertTrue(input.text.all { !it.isSurrogate() && face.getUTF32Glyph(it.code).toInt() != 0 })
    return TypefaceFontProvider().use { provider ->
        provider.registerTypeface(face, "stage92-reference")
        FontCollection().use { collection ->
            collection.setAssetFontManager(provider).setEnableFallback(false)
            wordNativeStyle(layout, face, transparentGlyphs, runs.first()).use { root ->
                ParagraphStyle().use { style ->
                    style.textStyle = root
                    style.direction = Direction.LTR
                    style.alignment = Alignment.LEFT
                    style.heightMode = HeightMode.ALL
                    style.fontRastrSettings = FontRastrSettings(FontEdging.ANTI_ALIAS, FontHinting.NORMAL, true)
                    ParagraphBuilder(style, collection).use { builder ->
                        for (run in runs) wordNativeStyle(layout, face, transparentGlyphs, run).use { span ->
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

private fun wordNativeStyle(layout: TextLayoutResult, face: Typeface, transparentGlyphs: Boolean,
    run: EpubFootnoteRun): SkTextStyle = SkTextStyle().apply {
    val density = layout.layoutInput.density
    val actualSize = layout.layoutInput.text.spanStyles.map { it.item.fontSize }.distinct().single()
    typeface = face
    fontFamilies = arrayOf("stage92-reference")
    fontStyle = face.fontStyle
    fontSize = with(density) { actualSize.toPx() }
    height = with(density) { layout.layoutInput.text.paragraphStyles.single().item.lineHeight.toPx() } / fontSize
    topRatio = .5f
    color = if (transparentGlyphs) 0 else assertNotNull(run.style.color).toInt()
}

private fun wordOverlineGlyphRaster(layout: TextLayoutResult): ByteArray = wordOverlineSurfacePng(layout.size, null) {
    layout.multiParagraph.paint(it.asComposeCanvas(), color = layout.layoutInput.style.color)
}

private fun wordOverlineSurfacePng(size: IntSize, background: ByteArray?, draw: (Canvas) -> Unit): ByteArray =
    Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
        surface.canvas.clear(0)
        if (background != null) Image.makeFromEncoded(background).use { surface.canvas.drawImage(it, 0f, 0f) }
        draw(surface.canvas)
        surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
    }

private fun wordOverlinePixels(png: ByteArray): IntArray = ImageIO.read(ByteArrayInputStream(png)).let {
    it.getRGB(0, 0, it.width, it.height, null, 0, it.width)
}

private fun writeWordOverlinePair(pair: WordOverlinePair, case: WordOverlineCase, mode: String, reference: WordOverlineReference?) {
    val root = System.getenv("COMPOSE_EPUB_FOOTNOTE_OVERLINE_WORD_OUTPUT")?.let(::File) ?: return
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
    val layout = pair.actual.layout
    val path = layout.getPathForRange(7, case.end).getBounds()
    val style = layout.layoutInput.text.spanStyles.first().item
    val loaded = layout.layoutInput.fontFamilyResolver.resolve(style.fontFamily, style.fontWeight ?: FontWeight.Normal,
        style.fontStyle ?: FontStyle.Normal, style.fontSynthesis ?: FontSynthesis.None).value as FontLoadResult
    File(root, "$prefix-metrics.tsv").writeText(
        "# ZIP=${case.zipSha} font=$wordOverlineFontSha FlutterDialogGeometry=$wordOverlineOracleSha\n" +
        "dpr\tfontScale\twidthPx\theightPx\tbaselinePx\tboundsWindow\tpathLeft\tpathRight\tstrokes\tfaceFamily\tfaceId\taliases\tprimaryAllUtf16\tusedSp\n" +
        listOf(pair.density.density, pair.density.fontScale, layout.size.width, layout.size.height,
            layout.getLineBaseline(0), pair.actual.bounds, path.left, path.right, readerFootnoteOverlines(layout),
            loaded.typeface?.familyName, loaded.typeface?.uniqueId, loaded.aliases,
            case.text.all { loaded.typeface?.getUTF32Glyph(it.code)?.toInt() != 0 }, style.fontSize)
            .joinToString("\t") + "\n")
}

private class WordOverlineFixture(val book: EpubBook, val case: WordOverlineCase, scope: CoroutineScope) {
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
        assertEquals(wordOverlineFontSha, wordOverlineDigest(assertNotNull(book.readResource("OPS/fonts/regular.otf"))))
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

private fun withWordOverlineSession(case: WordOverlineCase, test: suspend (WordOverlineFixture) -> Unit) {
    check(System.getProperty("os.name").startsWith("Mac", ignoreCase = true)) { "本段受测平台为macOS" }
    val input = checkNotNull(System.getenv(case.environment)) { "正式词域Dialog验证必须提供${case.environment}，不允许缺省跳过" }
    val file = File(input)
    assertEquals(case.zipSha, wordOverlineDigest(file.readBytes()), "必须使用已锁新词域ZIP，不能修改原87ZIP")
    val book = EpubBook.open(file.absolutePath.toPath())
    try { runBlocking {
        val fixture = WordOverlineFixture(book, case, this)
        try { fixture.start(); test(fixture) } finally { fixture.close() }
    } } finally { book.close() }
}

private fun wordOverlineDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
