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
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubFootnoteDisplayContent
import dev.composeepub.demo.epub.EpubFootnoteParagraph
import dev.composeepub.demo.epub.EpubFootnoteRun
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.FontRunFace
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import java.io.ByteArrayOutputStream
import java.io.File
import java.awt.image.BufferedImage
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式 ZIP、控制器和 Dialog 共同验字体；文件字形参考与默认 resolver 构成正反控制。 */
class ReaderFootnoteFontPaintTest {
    @Test
    fun `命名书内字体在正式Dialog用相同resolver真实绘制且缺字沿原生链补齐`() = withFontSession { f ->
        val popup = f.open("regular")
        val fonts = assertNotNull(popup.fonts)
        assertEquals("甲炷", fonts.text.text)
        try {
            withFontDialog(popup, f.resolver) { actual ->
                f.assertPaint(actual, heavy = false)
                withFontDialog(popup, null) { wrong ->
                    assertFalse(footnoteGlyphPng(actual).contentEquals(footnoteGlyphPng(wrong)),
                        "默认 resolver 必须不能把本 backend 的自定义链画成相同字形")
                }
            }
        } finally { f.controller.dismiss() }
    }

    @Test
    fun `隐藏定义粗斜体和direct生成回退均保留同次fontFaces并真实选face`() = withFontSession { f ->
        for (id in listOf("heavy", "missing", "generated", "fallback")) {
            val popup = f.open(id)
            val note = assertNotNull(popup.resolved.footnote)
            assertTrue(assertNotNull(note.displayContent).text.contains("甲炷"), id)
            val heavy = id == "heavy" || id == "generated"
            try {
                withFontDialog(popup, f.resolver) { actual ->
                    f.assertPaint(actual, heavy)
                    if (heavy) {
                        assertTrue(actual.layoutInput.text.spanStyles.all { it.item.fontWeight == FontWeight.Bold })
                        assertTrue(actual.layoutInput.text.spanStyles.all { it.item.fontStyle == FontStyle.Italic })
                    }
                }
            } finally { f.controller.dismiss() }
        }
    }

    @Test
    fun `分页控制器图片copy保留字体身份替换关闭准备引用且旧Dialog保持呈现`() = withFontSession { f ->
        val first = f.open("regular")
        val held = assertNotNull(first.fonts)
        f.controller.loadPopupImages()
        assertSame(held, f.controller.popup?.fonts)
        assertNotNull(f.controller.popup?.images)
        withFontDialog(first, f.resolver) { actual ->
            val replacement = f.open("heavy")
            assertNull(held.presentingLease(), "替换已归还前一弹窗的准备引用")
            f.assertPaint(actual, heavy = false)
            f.controller.dismiss()
            assertNull(assertNotNull(replacement.fonts).presentingLease(), "dismiss归还新的准备引用")
        }
    }

    @Test
    fun `连续控制器准备显示替换与dismiss沿同一字体所有权路径`() = withFontSession { f ->
        f.reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        f.page()
        val controller = ScrollFootnoteController(f.reader, f.scope)
        try {
            val first = f.openScroll("regular", controller)
            val held = assertNotNull(first.fonts)
            withFontDialog(first, f.resolver) { actual ->
                f.assertPaint(actual, heavy = false)
                val replacement = f.openScroll("generated", controller)
                assertNull(held.presentingLease())
                controller.dismiss()
                assertNull(assertNotNull(replacement.fonts).presentingLease())
            }
        } finally { controller.dismiss() }
    }

    @Test
    fun `投影消费真实xHeight与stretch且脚注不调用正文逐簇覆盖`() {
        val calls = mutableListOf<Pair<List<String>, Float>>()
        val families = listOf("作者字族", "补字族")
        val style = CssStyle(fontFamilies = families, fontSize = 30f, fontSizeAdjust = .6f, fontStretch = 120f,
            fontWeight = 700, italic = true)
        val content = EpubFootnoteDisplayContent(listOf(EpubFootnoteParagraph(style,
            listOf(EpubFootnoteRun("甲炷", style)))))
        val resolver = object : FontRunResolver {
            override val supportsFontRuns = true
            override fun invoke(names: List<String>) = error("必须透传stretch")
            override fun resolve(names: List<String>, stretch: Float): FontFamily {
                calls += names to stretch
                return FontFamily.Monospace
            }
            override fun xHeightRatio(families: List<String>, weight: FontWeight, style: FontStyle): Float {
                assertEquals(FontWeight.Bold, weight)
                assertEquals(FontStyle.Italic, style)
                return .75f
            }
            override fun clusterEnds(text: String): List<Int> = error("脚注不调用正文逐簇投影")
            override fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle): List<FontRunFace> =
                error("脚注使用完整原生回退链")
        }
        val result = projectReaderFootnoteText(content, resolver) {}
        assertEquals(listOf(families to 120f), calls)
        assertEquals(24.sp, result.spanStyles.single().item.fontSize)
        assertEquals(FontFamily.Monospace, result.spanStyles.single().item.fontFamily)
    }
}

private class FootnoteFontFixture(val book: EpubBook, val directory: File, val scope: CoroutineScope) {
    private val platform = desktopReaderFontPlatform()
    val resolver = platform.createResolver()
    private val loaded = AtomicInteger()
    private val released = AtomicInteger()
    private val fonts = BookFonts(buildChain = platform.buildChain, systemFont = platform.systemFont) { request ->
        platform.load(request, resolver)?.let { font ->
            loaded.incrementAndGet()
            LoadedBookFont(font.font) { released.incrementAndGet(); font.release() }.also { it.covers = font.covers }
        }
    }.also { it.fontRunClusters = platform.fontRunClusters }
    private val owner = Job(scope.coroutineContext[Job])
    val reader = ReaderSession(book, { Image.makeFromEncoded(it).toComposeImageBitmap() }, fonts,
        lazyOf(resolver), CoroutineScope(scope.coroutineContext + owner))
    val controller = ReaderFootnoteController(reader, PageTurn(reader, scope), scope)
    private val chapter = book.loadChapter(0)

    suspend fun start() {
        reader.setViewport(IntSize(900, 700), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
        page()
    }

    suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }

    private fun hit(page: ReaderPage, id: String, hitTest: (Offset) -> ReaderPageHit?): ReaderPageHit {
        val path = assertNotNull(chapter.resolveFragment(id))
        for (line in page.lines) for (run in line.sourceRuns) {
            if (run.domPath.take(path.size) != path) continue
            for (offset in run.layoutStart until run.layoutEnd) {
                val box = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (!box.isEmpty) hitTest(box.center)?.takeIf { it.point.sourcePath.take(path.size) == path }?.let { return it }
            }
        }
        error("没有可见注号：$id")
    }

    suspend fun open(id: String): ReaderFootnotePopup {
        val previous = controller.popup?.requestId
        val hit = hit(page(), id, reader::hitTestCurrentPage)
        controller.tap(hit.rect.center, IntSize(900, 700), Offset.Zero, 1f,
            fullScreenNext = false, enabled = true, openMenu = { error("注号不应打开菜单") })
        return withTimeout(5_000) {
            while (controller.popup == null || controller.popup?.requestId == previous) delay(1)
            assertNotNull(controller.popup)
        }
    }

    suspend fun openScroll(id: String, controller: ScrollFootnoteController): ReaderFootnotePopup {
        val visible = reader.scrollPages.first { it.chapterIndex == 0 && it.pageIndex == 0 }
        val content = visible.segment.content
        val hit = hit(content, id) { reader.hitTestScrollPage(0, 0, it) }
        val previous = controller.popup?.requestId
        controller.open(visible, content, hit, centerTap = false, onOpenMenu = { error("注号不应打开菜单") })
        return withTimeout(5_000) {
            while (controller.popup == null || controller.popup?.requestId == previous) delay(1)
            assertNotNull(controller.popup)
        }
    }

    fun assertPaint(actual: TextLayoutResult, heavy: Boolean) {
        assertSame(resolver, actual.layoutInput.fontFamilyResolver)
        val reference = AnnotatedString.Builder(actual.layoutInput.text)
        actual.layoutInput.text.text.forEachIndexed { index, char ->
            val name = if (heavy) "SourceHanSansSC-Bold.otf" else if (char == '炷') "SourceHanSansSC-Regular.otf"
                else "SourceHanSerifSC-Regular.otf"
            val family = FontFamily(Font(File(directory, name), if (heavy) FontWeight.Bold else FontWeight.Normal,
                if (heavy) FontStyle.Italic else FontStyle.Normal))
            reference.addStyle(SpanStyle(fontFamily = family), index, index + 1)
        }
        val expected = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr).measure(reference.toAnnotatedString(),
            style = actual.layoutInput.style, constraints = actual.layoutInput.constraints)
        assertContentEquals(footnoteGlyphPng(expected), footnoteGlyphPng(actual), "正式Dialog实际字形应与独立文件字体参考一致")
        val defaultText = AnnotatedString.Builder(actual.layoutInput.text).apply {
            addStyle(SpanStyle(fontFamily = FontFamily.Default), 0, length)
        }.toAnnotatedString()
        val wrong = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr).measure(
            defaultText, style = actual.layoutInput.style, constraints = actual.layoutInput.constraints)
        assertFalse(footnoteGlyphPng(actual).contentEquals(footnoteGlyphPng(wrong)), "目标字形须与默认字体可区分")
    }

    suspend fun close() {
        controller.dismiss()
        owner.cancelAndJoin()
        reader.closeFontResources()
        withTimeout(5_000) { while (loaded.get() != released.get()) delay(1) }
        assertTrue(loaded.get() > 0, "必须实际加载书内字体")
        assertEquals(loaded.get(), released.get(), "实际加载的来源最终只释放一次")
    }
}

@OptIn(InternalComposeUiApi::class)
private suspend fun withFontDialog(
    popup: ReaderFootnotePopup, resolver: FontFamily.Resolver?, test: suspend (TextLayoutResult) -> Unit,
) {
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
    val expected = assertNotNull(note.displayContent).text
    val scene = CanvasLayersComposeScene(size = IntSize(640, 800), density = cssDensity,
        coroutineContext = currentCoroutineContext(), platformContext = platform)
    try {
        Surface.makeRasterN32Premul(640, 800).use { surface ->
            scene.setContent { MaterialTheme { ReaderFootnoteDialog(note, popup.images, {}, popup.fonts, resolver) } }
            fun targetLayout() = owners.flatMap { footnoteTextLayouts(it.unmergedRootSemanticsNode) }
                .firstOrNull { it.layoutInput.text.text == expected }
            withTimeout(5_000) {
                do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (targetLayout() == null)
            }
            test(assertNotNull(targetLayout(), "正式Dialog没有目标文字布局"))
        }
    } finally { scene.close() }
}

private fun footnoteTextLayouts(node: SemanticsNode): List<TextLayoutResult> {
    val layouts = mutableListOf<TextLayoutResult>()
    node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
    return layouts + node.children.flatMap(::footnoteTextLayouts)
}

private fun footnoteGlyphPng(layout: TextLayoutResult): ByteArray = Surface.makeRasterN32Premul(512, 160).use { surface ->
    surface.canvas.clear(0)
    val canvas = surface.canvas.asComposeCanvas()
    canvas.translate(16f, 72f - layout.firstBaseline)
    layout.multiParagraph.paint(canvas, color = Color.Black)
    surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
}

private fun withFontSession(test: suspend (FootnoteFontFixture) -> Unit) {
    val directory = footnoteTestFonts()
    withEpubBook(footnoteFontEntries(directory)) { book ->
        runBlocking {
            val fixture = FootnoteFontFixture(book, directory, this)
            try { fixture.start(); test(fixture) } finally { fixture.close() }
        }
    }
}

private fun footnoteTestFonts(): File {
    val input = System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")
    assumeTrue("真实脚注字体验证需要 COMPOSE_EPUB_CAPTURE_FONTS", input != null)
    return File(checkNotNull(input)).also { directory ->
        mapOf("SourceHanSerifSC-Regular.otf" to "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52",
            "SourceHanSansSC-Regular.otf" to "f1d8611151880c6c336aabeac4640ef434fa13cbfbf1ffe82d0a71b2a5637256",
            "SourceHanSansSC-Bold.otf" to "df2b90f5bcc6d01dfc964cec5f6d535d6b6aebd26ed7fd79a9c1b3f2112fcb6b").forEach { (name, hash) ->
            val actual = MessageDigest.getInstance("SHA-256").digest(File(directory, name).readBytes())
                .joinToString("") { "%02x".format(it) }
            assertEquals(hash, actual, name)
        }
    }
}

private fun footnoteFontEntries(directory: File): Map<String, ByteArray> {
    val body = listOf("regular", "heavy", "missing").joinToString(" ") {
        "<a id='$it' epub:type='noteref' href='notes.xhtml#$it'>[1]</a>"
    } +
        " <a id='generated' class='generated' reader_footer_note='甲炷'>[4]</a>" +
        " <a id='fallback' class='regular' reader_footer_note='原始属性'><span style='color:#010101'>[5]</span> 甲炷</a>"
    val styles = "@font-face{font-family:PopupBook;src:url('../fonts/serif.otf')}" +
        "@font-face{font-family:PopupBook;src:url('../fonts/bold.otf');font-weight:700;font-style:italic}" +
        "@font-face{font-family:PopupFallback;src:url('../fonts/sans.otf')}" +
        ".regular,.heavy,.generated:hover::after,.missing{font-family:PopupBook,PopupFallback;font-size:36.8px;color:#000}" +
        ".heavy,.generated:hover::after{font-weight:700;font-style:italic}" +
        ".missing{font-family:DefinitelyMissing,PopupBook,PopupFallback}" +
        ".generated:hover::after{content:attr(reader_footer_note)}"
    val notes = listOf("regular", "heavy", "missing").joinToString("") {
        "<aside id='$it' epub:type='footnote' style='display:none'><span class='$it'>[1] 甲炷</span>" +
            (if (it == "regular") "<img src='note.png'/>" else "") + "</aside>"
    }
    val picture = ByteArrayOutputStream().also { ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it) }
    return mapOf("mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
        "OPS/book.opf" to ("<package><metadata><title>脚注真实字体</title></metadata><manifest>" +
            "<item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='n' href='notes.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='f1' href='fonts/serif.otf' media-type='font/otf'/>" +
            "<item id='f2' href='fonts/sans.otf' media-type='font/otf'/>" +
            "<item id='f3' href='fonts/bold.otf' media-type='font/otf'/>" +
            "</manifest><spine><itemref idref='c'/></spine></package>").encodeToByteArray(),
        "OPS/chapter.xhtml" to ("<html xmlns:epub='http://www.idpf.org/2007/ops'><head><link rel='stylesheet' href='styles/base.css'/>" +
            "</head><body>$body</body></html>").encodeToByteArray(),
        "OPS/notes.xhtml" to ("<html xmlns:epub='http://www.idpf.org/2007/ops'><head><link rel='stylesheet' href='styles/base.css'/>" +
            "</head><body>$notes</body></html>").encodeToByteArray(),
        "OPS/styles/base.css" to "@import 'fonts.css';html,body,p{margin:0;padding:0}".encodeToByteArray(),
        "OPS/styles/fonts.css" to styles.encodeToByteArray(),
        "OPS/fonts/serif.otf" to File(directory, "SourceHanSerifSC-Regular.otf").readBytes(),
        "OPS/fonts/sans.otf" to File(directory, "SourceHanSansSC-Regular.otf").readBytes(),
        "OPS/fonts/bold.otf" to File(directory, "SourceHanSansSC-Bold.otf").readBytes(),
        "OPS/note.png" to picture.toByteArray())
}
