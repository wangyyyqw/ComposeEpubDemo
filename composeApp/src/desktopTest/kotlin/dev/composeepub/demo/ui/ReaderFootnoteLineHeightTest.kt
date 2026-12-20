package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubFootnoteDisplayContent
import dev.composeepub.demo.epub.EpubFootnoteParagraph
import dev.composeepub.demo.epub.EpubFootnoteRun
import dev.composeepub.demo.layout.FontRunFace
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import java.io.File
import java.security.MessageDigest
import java.util.Base64
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import okio.Path.Companion.toPath
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 冻结真实 Dialog r6：ZIP和字体均锁SHA；行metrics来自与真实RenderParagraph互证的公开TextPainter。 */
class ReaderFootnoteLineHeightTest {
    @Test
    fun `分页弹窗在不同密度和缩放下均使用宿主行高`() =
        withLineHeightSession { checkLineHeightDialogs(it, scroll = false) }

    @Test
    fun `连续滚动弹窗不采用作者行高`() =
        withLineHeightSession { checkLineHeightDialogs(it, scroll = true) }

    @Test
    fun `全部实际非空run含空格须共享非空H而normal混H及全空不指定段高`() {
        val style = CssStyle(fontSize = 20f, lineHeight = 64f)
        fun project(runs: List<EpubFootnoteRun>) = projectReaderFootnoteText(
            EpubFootnoteDisplayContent(listOf(EpubFootnoteParagraph(style, runs))), { FontFamily.Serif }, {},
        )
        val h64 = EpubFootnoteRun("甲", style)
        val admitted = project(listOf(EpubFootnoteRun("", style.copy(lineHeight = null)), h64))
        assertEquals(64.sp, admitted.paragraphStyles.single().item.lineHeight)
        assertEquals(LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None),
            admitted.paragraphStyles.single().item.lineHeightStyle)
        for (runs in listOf(listOf(h64, EpubFootnoteRun(" ", style.copy(lineHeight = null))),
            listOf(h64, EpubFootnoteRun("乙", style.copy(lineHeight = 24f))),
            listOf(EpubFootnoteRun("甲", style.copy(lineHeight = null))),
            listOf(EpubFootnoteRun("", style)), emptyList())) {
            assertTrue(project(runs).paragraphStyles.all { it.item.lineHeight == TextUnit.Unspecified })
        }
    }

    @Test
    fun `低H与等H保持原段样式而不触发原生外缘回退`() {
        for (height in listOf(10f, 20f)) {
            val style = CssStyle(fontSize = 20f, lineHeight = height)
            val text = projectReaderFootnoteText(EpubFootnoteDisplayContent(listOf(EpubFootnoteParagraph(style,
                listOf(EpubFootnoteRun("甲", style))))), { FontFamily.Serif }, {})
            assertEquals(TextUnit.Unspecified, text.paragraphStyles.single().item.lineHeight)
            assertEquals(20.sp, text.spanStyles.single().item.fontSize)
        }
    }

    @Test
    fun `字体adjust安全字号准入而穿越H后保持原段样式且每run只解析一次`() {
        val style = CssStyle(fontSize = 30f, fontSizeAdjust = .6f, lineHeight = 64f)
        var familyLookups = 0
        var ratios = 0
        val resolver = object : FontRunResolver {
            override val supportsFontRuns = true
            override fun invoke(families: List<String>) = FontFamily.Serif
            override fun resolve(families: List<String>, stretch: Float): FontFamily {
                familyLookups++
                return FontFamily.Serif
            }
            override fun xHeightRatio(families: List<String>, weight: FontWeight, style: FontStyle): Float {
                ratios++
                return .75f
            }
            override fun clusterEnds(text: String): List<Int> = error("脚注不调用正文逐簇投影")
            override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle): List<FontRunFace> =
                error("脚注复用完整原生字体链")
        }
        val content = EpubFootnoteDisplayContent(listOf(EpubFootnoteParagraph(style,
            listOf(EpubFootnoteRun("甲alpha", style)))))
        val text = projectReaderFootnoteText(content, resolver) {}
        assertEquals(24.sp, text.spanStyles.single().item.fontSize)
        assertEquals(64.sp, text.paragraphStyles.single().item.lineHeight)
        val raised = style.copy(fontSize = 20f, fontSizeAdjust = 1.2f, lineHeight = 24f)
        val unsafe = projectReaderFootnoteText(EpubFootnoteDisplayContent(listOf(EpubFootnoteParagraph(raised,
            listOf(EpubFootnoteRun("甲alpha", raised))))), resolver, {})
        assertEquals(32.sp, unsafe.spanStyles.single().item.fontSize)
        assertEquals(TextUnit.Unspecified, unsafe.paragraphStyles.single().item.lineHeight)
        assertEquals(2, familyLookups)
        assertEquals(2, ratios)
    }

    @Test
    fun `起点零run实际字号覆盖宿主根字号的TextMeasurer消费控制`() = withLineHeightSession { fixture ->
        val popup = fixture.open("h24", scroll = false)
        val family = assertNotNull(assertNotNull(popup.fonts).text.spanStyles.first().item.fontFamily)
        val style = CssStyle(fontSize = 8f, lineHeight = 10f)
        val text = projectReaderFootnoteText(EpubFootnoteDisplayContent(listOf(EpubFootnoteParagraph(style,
            listOf(EpubFootnoteRun("甲alpha", style))))), { family }, {})
        // 这是同一书内真实字体的宿主控制，未新增冻结Dialog oracle或改原ZIP。
        val layouts = listOf(16f, 40f).map { rootSize ->
            TextMeasurer(fixture.resolver, cssDensity, LayoutDirection.Ltr).measure(text,
                style = TextStyle(fontSize = rootSize.sp), constraints = Constraints.fixedWidth(520))
        }
        layouts.forEach {
            assertEquals(1, it.lineCount)
            assertEquals(10, it.size.height)
            assertEquals(0f, it.lineHeightSelection(0).top, .01f)
            assertEquals(10f, it.lineHeightSelection(0).bottom, .01f)
        }
        assertEquals(layouts[0].getLineBaseline(0), layouts[1].getLineBaseline(0), .01f)
    }
}

private const val lineHeightInputSha = "501c51a6d9db8a9876a502cdb2410b407312396e5310ca07e493b4d419b681ab"
private const val lineHeightFontSha = "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52"
private const val lineHeightOracleSha = "52c2e26f64d01a1c81815504949871e053634d508ce3f22ba4099f2cc0efd7b4"
private val lineHeightIds = listOf("h24", "h64", "uniformmixed", "mixedheight", "normal", "tight")
private data class FootnoteHeightParagraph(
    val layout: TextLayoutResult, val nodeSize: IntSize, val visibleHeight: Float,
)
private data class FootnoteHeightCapture(
    val id: String, val density: Density, val paragraphs: List<FootnoteHeightParagraph>,
)

private suspend fun checkLineHeightDialogs(fixture: FootnoteHeightFixture, scroll: Boolean) {
    if (scroll) fixture.setScroll()
    val captures = mutableListOf<FootnoteHeightCapture>()
    val failures = mutableListOf<String>()
    for (id in lineHeightIds) {
        val popup = fixture.open(id, scroll)
        val position = fixture.reader.currentPosition
        val note = assertNotNull(popup.resolved.footnote)
        val source = assertNotNull(note.displayContent)
        val prepared = assertNotNull(popup.fonts, "正式会话必须准备同次字体holder").text
        for (dpr in listOf(1f, 2f)) for (fontScale in listOf(1f, 2f)) {
            val capture = captureLineHeightDialog(popup, fixture.resolver, Density(dpr, fontScale), id)
            captures += capture
            // 收齐全部原始metrics再统一断言；失败也会保留混字号等后续case的证据。
            runCatching {
                assertEquals(source.paragraphs.map { p -> p.runs.joinToString("") { it.text } },
                    capture.paragraphs.map { it.layout.layoutInput.text.text })
                var start = 0
                capture.paragraphs.forEach {
                    val end = start + it.layout.layoutInput.text.length
                    assertEquals(prepared.subSequence(start, end).dialogText(), it.layout.layoutInput.text, "只消费同次不可变字体投影")
                    assertSame(fixture.resolver, it.layout.layoutInput.fontFamilyResolver)
                    assertEquals(520f, it.layout.size.width / dpr, .01f, "必须实测正式Text内容宽")
                    assertEquals(it.layout.size.width, it.nodeSize.width)
                    assertEquals(it.layout.size.height, it.nodeSize.height, "使用未裁剪Text盒，长段可在弹窗内滚动")
                    start = end + 1
                }
                assertUnspecifiedLineHeight(capture, fixture.resolver)
                assertEquals(position, fixture.reader.currentPosition, "打开Dialog与改变宿主缩放不改变原文位置")
            }.exceptionOrNull()?.let { failures += "$id/d$dpr/f$fontScale：${it.message}" }
        }
        fixture.dismiss()
    }
    writeLineHeightCaptures(captures, scroll)
    assertTrue(failures.isEmpty(), failures.joinToString("\n"))
}

private fun TextLayoutResult.lineHeightSelection(line: Int) =
    getPathForRange(getLineStart(line), getLineEnd(line)).getBounds()

private fun assertUnspecifiedLineHeight(capture: FootnoteHeightCapture, resolver: FontFamily.Resolver) {
    for (paragraph in capture.paragraphs) {
        val actual = paragraph.layout
        assertTrue(actual.layoutInput.text.paragraphStyles.all { it.item.lineHeight == TextUnit.Unspecified },
            "normal、混H及低H保留原段样式，不能取首run或max H")
        // 独立移除段级H形成旧消费参考，以真实metrics证明原行为保留；不把它称为Flutter一致。
        val expected = oldLineHeightLayout(actual, capture.density, resolver)
        assertEquals(expected.lineCount, actual.lineCount)
        assertEquals(expected.size, actual.size)
        for (line in 0 until actual.lineCount) {
            assertEquals(expected.getLineTop(line), actual.getLineTop(line), .01f)
            assertEquals(expected.getLineBottom(line), actual.getLineBottom(line), .01f)
            assertEquals(expected.getLineBaseline(line), actual.getLineBaseline(line), .01f)
        }
        if (capture.id == "tight") {
            // targeted-r2同输入旧消费实测；这是Material宿主旧24/48，不是冻结Flutter的10/20。
            val scale = capture.density.density * capture.density.fontScale
            assertEquals(24f * scale, actual.size.height.toFloat(), .01f)
            assertEquals(20.650017f * scale, actual.getLineBaseline(0), .01f)
            val (currentPng, oldPng) = lineHeightRasterPair(actual, expected, capture.density)
            assertContentEquals(oldPng, currentPng, "低H实际Dialog布局在同原点绘制须保留旧消费像素")
        }
    }
}

private fun oldLineHeightLayout(actual: TextLayoutResult, density: Density, resolver: FontFamily.Resolver): TextLayoutResult {
    val input = actual.layoutInput.text
    val old = AnnotatedString(input.text, input.spanStyles, input.paragraphStyles.map {
        AnnotatedString.Range(it.item.copy(lineHeight = TextUnit.Unspecified, lineHeightStyle = null), it.start, it.end)
    })
    return TextMeasurer(resolver, density, LayoutDirection.Ltr).measure(old,
        style = actual.layoutInput.style, constraints = actual.layoutInput.constraints)
}

@OptIn(InternalComposeUiApi::class)
private suspend fun captureLineHeightDialog(
    popup: ReaderFootnotePopup, resolver: FontFamily.Resolver, density: Density, id: String,
): FootnoteHeightCapture {
    val owners = mutableSetOf<SemanticsOwner>()
    val platform = object : PlatformContext by PlatformContext.Empty {
        override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
            override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
            override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
            override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
            override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
        }
    }
    val note = assertNotNull(popup.resolved.footnote)
    val expected = assertNotNull(note.displayContent).paragraphs.map { p -> p.runs.joinToString("") { it.text } }
    val size = IntSize((640 * density.density).toInt(), (3000 * density.density).toInt())
    val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = currentCoroutineContext(), platformContext = platform)
    try {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            scene.setContent { MaterialTheme { ReaderFootnoteDialog(note, popup.images, {}, popup.fonts, resolver) } }
            withTimeout(5_000) {
                do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (scene.hasInvalidations())
            }
            val paragraphs = owners.flatMap { lineHeightNodes(it.unmergedRootSemanticsNode) }.mapNotNull { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull() ?: return@mapNotNull null
                if (text.text !in expected) return@mapNotNull null
                val layouts = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                FootnoteHeightParagraph(layouts.single(), node.size, node.boundsInRoot.height)
            }
            assertEquals(expected, paragraphs.map { it.layout.layoutInput.text.text })
            return FootnoteHeightCapture(id, density, paragraphs)
        }
    } finally { scene.close() }
}

private fun lineHeightNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::lineHeightNodes)

private fun writeLineHeightCaptures(captures: List<FootnoteHeightCapture>, scroll: Boolean) {
    val output = System.getenv("COMPOSE_EPUB_FOOTNOTE_LINEHEIGHT_OUTPUT")?.let(::File) ?: return
    output.mkdirs()
    val mode = if (scroll) "scroll" else "paged"
    File(output, "$mode-metrics.tsv").bufferedWriter().use { writer ->
        writer.appendLine("# EPUB=$lineHeightInputSha font=$lineHeightFontSha FlutterDialogR6=$lineHeightOracleSha")
        writer.appendLine("mode\tid\tdpr\tfontScale\tparagraph\tutf16\ttextBase64\twidthPx\theightPx\tnodeWidthPx\tnodeHeightPx\tvisibleHeightPx\tline\ttopPx\tbottomPx\tbaselinePx\tselectionPathTopPx\tselectionPathBottomPx")
        for (capture in captures) capture.paragraphs.forEachIndexed { paragraphIndex, paragraph ->
            val layout = paragraph.layout
            for (line in 0 until layout.lineCount) {
                val selection = layout.lineHeightSelection(line)
                writer.appendLine(listOf(mode, capture.id, capture.density.density, capture.density.fontScale,
                    paragraphIndex, layout.layoutInput.text.length,
                    Base64.getEncoder().encodeToString(layout.layoutInput.text.text.toByteArray()), layout.size.width,
                    layout.size.height, paragraph.nodeSize.width, paragraph.nodeSize.height, paragraph.visibleHeight,
                    line, layout.getLineTop(line), layout.getLineBottom(line), layout.getLineBaseline(line),
                    selection.top, selection.bottom).joinToString("\t"))
            }
        }
    }
    writeTightOldConsumption(captures.filter { it.id == "tight" }, output, mode)
}

/** 只记录低H与旧消费的差异；正式Dialog实际布局重绘，不能当作冻结Flutter低H已通过。 */
private fun writeTightOldConsumption(captures: List<FootnoteHeightCapture>, output: File, mode: String) {
    File(output, "$mode-tight-old.tsv").bufferedWriter().use { writer ->
        writer.appendLine("mode\tdpr\tfontScale\tparagraph\tactualHeightPx\toldHeightPx\tactualBaselinePx\toldBaselinePx\tactualRasterSha\toldRasterSha\trasterEqual")
        for (capture in captures) capture.paragraphs.forEachIndexed { index, paragraph ->
            val actual = paragraph.layout
            val old = oldLineHeightLayout(actual, capture.density, actual.layoutInput.fontFamilyResolver)
            val (actualPng, oldPng) = lineHeightRasterPair(actual, old, capture.density)
            val name = "$mode-tight-d${capture.density.density}-f${capture.density.fontScale}-p$index"
            File(output, "$name-actual.png").writeBytes(actualPng)
            File(output, "$name-old.png").writeBytes(oldPng)
            writer.appendLine(listOf(mode, capture.density.density, capture.density.fontScale, index,
                actual.size.height, old.size.height, actual.getLineBaseline(0), old.getLineBaseline(0),
                lineHeightDigest(actualPng), lineHeightDigest(oldPng), actualPng.contentEquals(oldPng)).joinToString("\t"))
        }
    }
}

private fun lineHeightRasterPair(actual: TextLayoutResult, old: TextLayoutResult, density: Density): Pair<ByteArray, ByteArray> {
    val padding = (64 * density.density * density.fontScale).toInt()
    val size = IntSize(maxOf(actual.size.width, old.size.width) + padding * 2,
        maxOf(actual.size.height, old.size.height) + padding * 2)
    return lineHeightLayoutPng(actual, size, padding) to lineHeightLayoutPng(old, size, padding)
}

private fun lineHeightLayoutPng(layout: TextLayoutResult, size: IntSize, padding: Int): ByteArray =
    Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
        surface.canvas.clear(0)
        val canvas = surface.canvas.asComposeCanvas()
        canvas.translate(padding.toFloat(), padding.toFloat())
        layout.multiParagraph.paint(canvas, color = Color.Black)
        surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
    }

private class FootnoteHeightFixture(val book: EpubBook, scope: CoroutineScope) {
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
        assertEquals(lineHeightFontSha, lineHeightDigest(assertNotNull(book.readResource("OPS/fonts/regular.otf"))))
        reader.setViewport(IntSize(900, 1400), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
        page()
    }

    suspend fun setScroll() {
        reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        page()
    }

    private suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }

    suspend fun open(id: String, scroll: Boolean): ReaderFootnotePopup {
        val page = page()
        val path = chapter.links.single { it.href == "#$id" }.sourcePath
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

    fun dismiss() { paged.dismiss(); continuous.dismiss() }

    suspend fun close() {
        dismiss()
        owner.cancelAndJoin()
        reader.closeFontResources()
    }
}

private fun withLineHeightSession(test: suspend (FootnoteHeightFixture) -> Unit) {
    val input = System.getenv("COMPOSE_EPUB_FOOTNOTE_LINEHEIGHT_INPUT")
    assumeTrue("真实脚注行高验证需要 COMPOSE_EPUB_FOOTNOTE_LINEHEIGHT_INPUT", input != null)
    val file = File(checkNotNull(input))
    assertEquals(lineHeightInputSha, lineHeightDigest(file.readBytes()), "必须使用冻结Dialog实际采集的相同ZIP")
    val book = EpubBook.open(file.absolutePath.toPath())
    try { runBlocking {
        val fixture = FootnoteHeightFixture(book, this)
        try { fixture.start(); test(fixture) } finally { fixture.close() }
    } } finally { book.close() }
}

private fun lineHeightDigest(bytes: ByteArray): String =
    MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
