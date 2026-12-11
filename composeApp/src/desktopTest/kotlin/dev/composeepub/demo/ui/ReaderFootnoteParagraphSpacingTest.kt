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
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ReaderPageHit
import java.io.File
import java.security.MessageDigest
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
import kotlin.test.assertSame

/** 正式 ZIP→会话→控制器→Dialog；量真实文字盒，不增加产品测试探针。 */
class ReaderFootnoteParagraphSpacingTest {
    @Test
    fun `分页两段三段在密度一和二只有相邻十四dp且切片保留字形颜色与UTF16`() = withSpacingSession { f ->
        for (id in listOf("two", "three")) {
            val popup = f.open(id)
            val count = if (id == "two") 2 else 3
            assertEquals(paragraphTexts.take(count), assertNotNull(popup.resolved.footnote?.displayContent).paragraphs.map {
                it.runs.joinToString("") { run -> run.text }
            })
            for (scale in listOf(1f, 2f)) withSpacingDialog(popup, f.resolver, Density(scale, 1f)) { body, paragraphs ->
                assertParagraphBoxes(body, paragraphs, scale)
                val source = assertNotNull(popup.fonts).text
                var start = 0
                paragraphs.forEach { paragraph ->
                    val end = start + paragraph.layout.layoutInput.text.length
                    assertEquals(source.subSequence(start, end), paragraph.layout.layoutInput.text)
                    assertSame(f.resolver, paragraph.layout.layoutInput.fontFamilyResolver)
                    start = end + 1
                }
                assertEquals(Color(0xff173a70), paragraphs[1].layout.layoutInput.text.spanStyles.single().item.color)
                assertBookGlyph(paragraphs[1].layout, f.fontFile, f.resolver, Density(scale, 1f))
            }
            f.dismiss()
        }
    }

    @Test
    fun `generated的pre与preWrap首尾连续newline仍由单个正式Text原样显示`() = withSpacingSession { f ->
        for (id in listOf("pre", "prewrap")) {
            val popup = f.open(id)
            assertEquals(1, assertNotNull(popup.resolved.footnote?.displayContent).paragraphs.size)
            assertEquals(preText, assertNotNull(popup.fonts).text.text)
            withSpacingDialog(popup, f.resolver, cssDensity) { body, paragraphs ->
                assertEquals(1, paragraphs.size)
                assertEquals(preText, paragraphs.single().layout.layoutInput.text.text)
                assertEquals(5, paragraphs.single().layout.lineCount)
                assertEquals(assertNotNull(popup.fonts).text, paragraphs.single().layout.layoutInput.text)
                assertParagraphBoxes(body, paragraphs, 1f)
            }
            f.dismiss()
        }
    }

    @Test
    fun `连续滚动正式控制器准备同一字体holder并显示独立样式段落`() = withSpacingSession { f ->
        f.reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        f.page()
        val popup = f.open("three", scroll = true)
        val holder = assertNotNull(popup.fonts)
        withSpacingDialog(popup, f.resolver, cssDensity) { body, paragraphs ->
            assertEquals(paragraphTexts, paragraphs.map { it.layout.layoutInput.text.text })
            assertParagraphBoxes(body, paragraphs, 1f)
            paragraphs.forEach { assertSame(f.resolver, it.layout.layoutInput.fontFamilyResolver) }
            assertSame(holder, f.scroll.popup?.fonts)
            assertBookGlyph(paragraphs[1].layout, f.fontFile, f.resolver, cssDensity)
        }
        f.dismiss()
    }
}

private val paragraphTexts = listOf("甲😀alpha", "甲beta", "甲gamma")
private const val preText = "\n甲alpha\n\n甲beta\n"
private data class SpacingParagraph(val node: SemanticsNode, val layout: TextLayoutResult)

private fun assertParagraphBoxes(body: SemanticsNode, paragraphs: List<SpacingParagraph>, scale: Float) {
    paragraphs.zipWithNext().forEach { (first, next) ->
        assertEquals(14f * scale, next.node.boundsInRoot.top - first.node.boundsInRoot.bottom, .01f)
    }
    assertEquals(body.boundsInRoot.top, paragraphs.first().node.boundsInRoot.top, .01f, "文字块没有首段前gap")
    assertEquals(body.boundsInRoot.bottom, paragraphs.last().node.boundsInRoot.bottom, .01f, "文字块没有末段后gap")
}

@OptIn(InternalComposeUiApi::class)
private suspend fun withSpacingDialog(
    popup: ReaderFootnotePopup, resolver: FontFamily.Resolver, density: Density,
    test: (SemanticsNode, List<SpacingParagraph>) -> Unit,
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
    val expected = assertNotNull(note.displayContent).paragraphs.map { it.runs.joinToString("") { run -> run.text } }
    val size = IntSize((640 * density.density).toInt(), (800 * density.density).toInt())
    val scene = CanvasLayersComposeScene(size = size, density = density,
        coroutineContext = currentCoroutineContext(), platformContext = platform)
    try {
        Surface.makeRasterN32Premul(size.width, size.height).use { surface ->
            scene.setContent { MaterialTheme { ReaderFootnoteDialog(note, popup.images, {}, popup.fonts, resolver) } }
            withTimeout(5_000) {
                do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                while (scene.hasInvalidations())
            }
            val nodes = owners.flatMap { spacingNodes(it.unmergedRootSemanticsNode) }
            val paragraphs = nodes.mapNotNull { node ->
                val text = node.config.getOrNull(SemanticsProperties.Text)?.singleOrNull() ?: return@mapNotNull null
                if (text.text !in expected) return@mapNotNull null
                val layouts = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                SpacingParagraph(node, layouts.single())
            }
            assertEquals(expected, paragraphs.map { it.layout.layoutInput.text.text })
            val body = nodes.single { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null }
            test(body, paragraphs)
        }
    } finally { scene.close() }
}

private fun spacingNodes(node: SemanticsNode): List<SemanticsNode> = listOf(node) + node.children.flatMap(::spacingNodes)

private fun assertBookGlyph(actual: TextLayoutResult, fontFile: File, resolver: FontFamily.Resolver, density: Density) {
    val reference = AnnotatedString.Builder(actual.layoutInput.text).apply {
        addStyle(SpanStyle(fontFamily = FontFamily(Font(fontFile))), 0, length)
    }.toAnnotatedString()
    val expected = TextMeasurer(resolver, density, LayoutDirection.Ltr).measure(reference,
        style = actual.layoutInput.style, constraints = actual.layoutInput.constraints)
    assertContentEquals(spacingGlyph(expected), spacingGlyph(actual), "切片后真实字形应等于独立文件字体参考")
    val defaultText = AnnotatedString.Builder(actual.layoutInput.text).apply {
        addStyle(SpanStyle(fontFamily = FontFamily.Default), 0, length)
    }.toAnnotatedString()
    val wrong = TextMeasurer(createFontFamilyResolver(), density, LayoutDirection.Ltr).measure(defaultText,
        style = actual.layoutInput.style, constraints = actual.layoutInput.constraints)
    assertFalse(spacingGlyph(actual).contentEquals(spacingGlyph(wrong)), "默认字体负控制必须与真实书内字体可区分")
}

private fun spacingGlyph(layout: TextLayoutResult): ByteArray =
    Surface.makeRasterN32Premul(layout.size.width + 16, layout.size.height + 16).use { surface ->
        surface.canvas.clear(0)
        val canvas = surface.canvas.asComposeCanvas()
        canvas.translate(8f, 8f)
        layout.multiParagraph.paint(canvas, color = Color.Black)
        surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
    }

private class SpacingFixture(val book: EpubBook, val fontFile: File, scope: CoroutineScope) {
    private val platform = desktopReaderFontPlatform()
    val resolver = platform.createResolver()
    private val owner = Job(scope.coroutineContext[Job])
    private val sessionScope = CoroutineScope(scope.coroutineContext + owner)
    val reader = ReaderSession(book, { Image.makeFromEncoded(it).toComposeImageBitmap() }, platform.bookFonts(lazyOf(resolver)),
        lazyOf(resolver), sessionScope)
    private val paged = ReaderFootnoteController(reader, PageTurn(reader, sessionScope), sessionScope)
    val scroll = ScrollFootnoteController(reader, sessionScope)
    private val chapter = book.loadChapter(0)

    suspend fun start() {
        reader.setViewport(IntSize(900, 700), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
        page()
    }

    suspend fun page(): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null || reader.currentChapterPending) delay(1)
        assertNotNull(reader.currentPage)
    }

    suspend fun open(id: String, scroll: Boolean = false): ReaderFootnotePopup {
        val page = page()
        if (scroll) {
            val visible = reader.scrollPages.first { it.chapterIndex == 0 && it.pageIndex == 0 }
            val content = visible.segment.content
            val hit = hit(content, id) { reader.hitTestScrollPage(0, 0, it) }
            this.scroll.open(visible, content, hit, centerTap = false, onOpenMenu = { error("注号不应打开菜单") })
        } else {
            val hit = hit(page, id, reader::hitTestCurrentPage)
            paged.tap(hit.rect.center, IntSize(900, 700), Offset.Zero, 1f,
                fullScreenNext = false, enabled = true, openMenu = { error("注号不应打开菜单") })
        }
        return withTimeout(5_000) {
            while ((if (scroll) this@SpacingFixture.scroll.popup else paged.popup) == null) delay(1)
            assertNotNull(if (scroll) this@SpacingFixture.scroll.popup else paged.popup)
        }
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

    fun dismiss() { paged.dismiss(); scroll.dismiss() }

    suspend fun close() {
        dismiss()
        owner.cancelAndJoin()
        reader.closeFontResources()
    }
}

private fun withSpacingSession(test: suspend (SpacingFixture) -> Unit) {
    val directory = System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")
    assumeTrue("真实脚注段落验证需要 COMPOSE_EPUB_CAPTURE_FONTS", directory != null)
    val font = File(checkNotNull(directory), "SourceHanSerifSC-Regular.otf")
    val digest = MessageDigest.getInstance("SHA-256").digest(font.readBytes()).joinToString("") { "%02x".format(it) }
    assertEquals("76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52", digest)
    withEpubBook(spacingEntries(font)) { book -> runBlocking {
        val fixture = SpacingFixture(book, font, this)
        try { fixture.start(); test(fixture) } finally { fixture.close() }
    } }
}

private fun spacingEntries(font: File): Map<String, ByteArray> {
    val styles = "@font-face{font-family:PopupSpacing;src:url('font.otf')}" +
        "html,body,p{margin:0;padding:0}aside{font-family:PopupSpacing;font-size:20px;color:#6b1830}" +
        ".second{color:#173a70}.third{color:#276538}" +
        ".pre:hover::after,.prewrap:hover::after{content:attr(reader_footer_note);font-family:PopupSpacing;font-size:20px}" +
        ".pre:hover::after{white-space:pre}.prewrap:hover::after{white-space:pre-wrap}"
    val references = "<p><a id='two' epub:type='noteref' href='#note-two'>[1]</a> " +
        "<a id='three' epub:type='noteref' href='#note-three'>[1]</a> " +
        "<a id='pre' class='pre' reader_footer_note='&#10;甲alpha&#10;&#10;甲beta&#10;'>[2]</a> " +
        "<a id='prewrap' class='prewrap' reader_footer_note='&#10;甲alpha&#10;&#10;甲beta&#10;'>[3]</a></p>"
    val notes = listOf("two", "three").joinToString("") { id ->
        "<aside id='note-$id' epub:type='footnote' style='display:none'><p>[1] ${paragraphTexts[0]}</p>" +
            "<p class='second'>${paragraphTexts[1]}</p>" +
            (if (id == "three") "<p class='third'>${paragraphTexts[2]}</p>" else "") + "</aside>"
    }
    return mapOf("mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
        "OPS/book.opf" to ("<package><metadata><title>脚注段落间距</title></metadata><manifest>" +
            "<item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
            "<item id='f' href='font.otf' media-type='font/otf'/></manifest><spine><itemref idref='c'/></spine></package>").encodeToByteArray(),
        "OPS/chapter.xhtml" to ("<html xmlns:epub='http://www.idpf.org/2007/ops'><head><link rel='stylesheet' href='style.css'/>" +
            "</head><body>$references$notes</body></html>").encodeToByteArray(),
        "OPS/style.css" to styles.encodeToByteArray(), "OPS/font.otf" to font.readBytes())
}
