package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareDirectFootnoteFallbackWithCancellation
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ReaderPageHit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 固定9da4dc公开ZIP→会话→Dialog的直接脚注精简树回退合同。 */
class ReaderDirectFootnoteFallbackTest {
    @Test
    fun `没有body内id时不越过body寻找html并保持原注文`() = checkCase(0)

    @Test
    fun `自身id保留完整目标且只替换显示副本`() = checkCase(1)

    @Test
    fun `最近id祖先仅保留路径且旁支文字不会混入`() = checkCase(2)

    @Test
    fun `原外层链保留而替换根全部结构伪类失败且not成功`() = checkCase(3)

    @Test
    fun `路径兄弟stub保留标签属性和相邻选择器`() = checkCase(4)

    @Test
    fun `逐token转换空白与冻结样式身份决定标签剥离`() = checkCase(5)

    @Test
    fun `伪元素不混入回退且有效generated保持优先`() = checkCase(6)

    @Test
    fun `重复id回退沿首次现存根链而非引用当前外层`() = checkCase(7)

    @Test
    fun `精简树准备和共用文字收集及时取消且原注不被写回`() = withEpubBook(entries(cases[2])) { book ->
        val chapter = book.loadChapter(0)
        val link = chapter.links.single()
        val note = assertNotNull(book.resolveLink(chapter, link.sourcePath)?.footnote)
        val before = note.text to note.root
        var checks = 0
        assertFailsWith<CancellationException> {
            prepareDirectFootnoteFallbackWithCancellation(chapter, link.sourcePath, null, book::readResource) {
                if (++checks == 30) throw CancellationException("测试精简树取消")
            }
        }
        assertEquals(30, checks)
        val styled = assertNotNull(prepareDirectFootnoteFallbackWithCancellation(chapter, link.sourcePath,
            null, book::readResource) {})
        checks = 0
        assertFailsWith<CancellationException> {
            readerStyledFootnoteDisplayText(styled.root, link.label) {
                if (++checks == 12) throw CancellationException("测试文字收集取消")
            }
        }
        assertEquals(12, checks)
        assertEquals(before, note.text to note.root)
        assertNull(note.displayText)
        assertEquals("[3] MIXED", readerStyledFootnoteDisplayText(styled.root, link.label) {})
    }

    private data class Expected(val label: String, val display: String?)
    private data class Case(val body: String, val css: String, val htmlAttributes: String = "")

    private fun checkCase(index: Int) = withEpubBook(entries(cases[index])) { book ->
        runBlocking {
            val resolver = createFontFamilyResolver()
            val fonts = BookFonts(loadFont = { null })
            val owner = Job(coroutineContext[Job])
            val reader = ReaderSession(book, { Image.makeFromEncoded(it).toComposeImageBitmap() }, fonts,
                lazyOf(resolver), CoroutineScope(coroutineContext + owner))
            try {
                reader.setViewport(IntSize(600, 1000), TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr))
                val page = withTimeout(5_000) {
                    while (reader.currentPage == null || reader.currentChapterPending) delay(1)
                    assertNotNull(reader.currentPage)
                }
                val chapter = book.loadChapter(0)
                assertEquals(expected[index].size, chapter.links.size)
                val original = Triple(page.sourceText, page.firstCfi, reader.currentCfi)
                // 固定 ZIP 按真实 DOM 顺序选引用；原 label 的换行合同另由 raw.reference 对照保护。
                for ((wanted, link) in expected[index].zip(chapter.links)) {
                    val (label, display) = wanted
                    val raw = assertNotNull(book.resolveLink(chapter, link.sourcePath))
                    val resolved = assertNotNull(reader.resolveFootnoteFromHit(hit(page, link, reader), page,
                        0, reader.navigationVersion))
                    val note = assertNotNull(resolved.footnote)
                    assertEquals(raw.reference, resolved.reference)
                    assertEquals(raw.destination, resolved.destination)
                    assertEquals(raw.footnote?.text, note.text)
                    assertEquals(raw.footnote?.root, note.root)
                    assertEquals(raw.footnote?.imagePaths, note.imagePaths)
                    assertNull(note.sourceChapter)
                    assertNull(note.definitionPath)
                    assertNull(raw.footnote?.displayText)
                    assertEquals(display, note.displayText, label)
                    assertDialogText(note, display ?: note.text)
                    assertEquals(original, Triple(page.sourceText, page.firstCfi, reader.currentCfi))
                    val cfi = ChapterCfiIndex(chapter)
                    assertEquals(link.sourcePath, cfi.resolve(assertNotNull(cfi.pointAt(link.sourcePath)))?.sourcePath)
                }
                if (index == 3) {
                    reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                    val visible = reader.scrollPages.first()
                    val link = chapter.links.single { it.label == "[4] MiXeD" }
                    val point = hit(visible.segment.content, link, reader) { reader.hitTestScrollPage(0, 0, it) }
                    val note = assertNotNull(reader.resolveFootnoteFromHit(point, page, 0, reader.navigationVersion)?.footnote)
                    assertEquals("[4] MIXED", note.displayText)
                }
            } finally { owner.cancelAndJoin(); fonts.close() }
        }
    }

    private fun hit(page: ReaderPage, link: EpubLink, reader: ReaderSession,
                    hitTest: (Offset) -> ReaderPageHit? = reader::hitTestCurrentPage): ReaderPageHit {
        for (line in page.lines) for (run in line.sourceRuns) {
            if (run.domPath.take(link.sourcePath.size) != link.sourcePath) continue
            for (offset in run.layoutStart until run.layoutEnd) {
                val box = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (box.isEmpty) continue
                val hit = hitTest(box.center) ?: continue
                if (hit.point.sourcePath.take(link.sourcePath.size) == link.sourcePath) return hit
            }
        }
        error("当前页缺引用：${link.label}")
    }

    @OptIn(InternalComposeUiApi::class)
    private suspend fun assertDialogText(note: EpubFootnote, expected: String) {
        val owners = mutableSetOf<SemanticsOwner>()
        val platform = object : PlatformContext by PlatformContext.Empty {
            override val semanticsOwnerListener = object : PlatformContext.SemanticsOwnerListener {
                override fun onSemanticsOwnerAppended(semanticsOwner: SemanticsOwner) { owners += semanticsOwner }
                override fun onSemanticsOwnerRemoved(semanticsOwner: SemanticsOwner) { owners -= semanticsOwner }
                override fun onSemanticsChange(semanticsOwner: SemanticsOwner) = Unit
                override fun onLayoutChange(semanticsOwner: SemanticsOwner, semanticsNodeId: Int) = Unit
            }
        }
        val scene = CanvasLayersComposeScene(size = IntSize(640, 800), density = cssDensity,
            coroutineContext = currentCoroutineContext(), platformContext = platform)
        try {
            Surface.makeRasterN32Premul(640, 800).use { surface ->
                scene.setContent { MaterialTheme { ReaderFootnoteDialog(note, images = null, onClose = {}) } }
                withTimeout(5_000) {
                    do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                    while (scene.hasInvalidations())
                }
                fun texts(node: SemanticsNode): List<String> =
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::texts)
                val visible = owners.flatMap { texts(it.unmergedRootSemanticsNode) }
                assertTrue(expected.ifBlank { "（此注释没有文字内容）" } in visible)
                if (expected != note.text) assertFalse(note.text in visible)
            }
        } finally { scene.close() }
    }

    private fun entries(case: Case): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
        "OPS/book.opf" to ("<package><metadata><title>direct</title></metadata><manifest>" +
            "<item id='c' href='c.xhtml' media-type='application/xhtml+xml'/></manifest>" +
            "<spine><itemref idref='c'/></spine></package>").encodeToByteArray(),
        "OPS/c.xhtml" to ("<html ${case.htmlAttributes}><head><title>direct-fallback</title><style>${case.css}</style></head>" +
            "<body>${case.body}</body></html>").encodeToByteArray(),
    )

    private companion object {
        val expected = listOf(
            listOf(Expected("[1] MiXeD", null)),
            listOf(Expected("[2] MiXeD", "[2] MIXED")),
            listOf(Expected("[3] MiXeD", "[3] MIXED")),
            listOf(Expected("[4] MiXeD", "[4] MIXED"), Expected("[12] MiXeD", "[12] MIXED")),
            listOf(Expected("[5] MiXeD", "[5] MIXED")),
            listOf(Expected("[6]", "[6]"), Expected("helLo wORLD", "HeLLo WORLD"), Expected("[7] MiXeD A B C", "[7] MIXED A B C"), Expected("[11]", null), Expected("[13]", null), Expected("[14]", "[14]")),
            listOf(Expected("[8]", null), Expected("[9] visible", "GENERATED 原始注文"), Expected("[15] MiXeD", "[15] MIXED"), Expected("[16] MiXeD", "[16] MIXED")),
            listOf(Expected("[10] MiXeD", "[10] MIXED"))
        )
        val cases = listOf(
            Case("<p><a class=\"note\" reader_footer_note=\"原始注文\">[1] MiXeD</a></p>", "html,body,p,div,section{margin:0;padding:0}body{font-size:16px;line-height:24px}.note{text-transform:uppercase}", "id=\"html-only\""),
            Case("<p><a id=\"self\" class=\"note\" reader_footer_note=\"原始注文\">[2] MiXeD</a></p>", "html,body,p,div,section{margin:0;padding:0}body{font-size:16px;line-height:24px}.note{text-transform:uppercase}", ""),
            Case("<section id=\"nearest\">LEAK root<b>LEAK sibling</b><p>LEAK branch<i>LEAK before</i><a class=\"note\" reader_footer_note=\"原始注文\">[3] MiXeD</a><em>LEAK after</em></p><div>LEAK last</div></section>", "html,body,p,div,section{margin:0;padding:0}body{font-size:16px;line-height:24px}#nearest .note{text-transform:uppercase}", ""),
            Case("<section class=\"outer\"><b class=\"marker\">LEAK</b><div id=\"tree\"><a class=\"note\" reader_footer_note=\"原始注文\">[4] MiXeD</a></div></section><section class=\"outer\"><div id=\"not-tree\"><a class=\"note\" reader_footer_note=\"原始注文\">[12] MiXeD</a></div></section>", "html,body,p,div,section{margin:0;padding:0}body{font-size:16px;line-height:24px}.note{text-transform:lowercase}.outer #tree .note{text-transform:uppercase}.outer #not-tree:not(:first-child) .note{text-transform:uppercase}.outer #tree:first-child .note,.outer #tree:last-child .note,.outer #tree:only-child .note,.outer #tree:first-of-type .note,.outer #tree:last-of-type .note,.outer #tree:only-of-type .note,.outer #tree:nth-child(2) .note,.outer #tree:nth-last-child(1) .note,.outer #tree:nth-of-type(1) .note,.outer #tree:nth-last-of-type(1) .note{text-transform:lowercase}.outer .marker + #tree .note{text-transform:lowercase}html .outer #tree .note{text-transform:lowercase}", ""),
            Case("<div id=\"stub\"><span class=\"marker\"><b>LEAK original nonempty</b></span><a class=\"note\" reader_footer_note=\"原始注文\">[5] MiXeD</a></div>", "html,body,p,div,section{margin:0;padding:0}body{font-size:16px;line-height:24px}.note{text-transform:lowercase}#stub > .marker + .note{text-transform:uppercase}", ""),
            Case("<p><a id=\"split\" class=\"upper\" reader_footer_note=\"原始注文\"><b>[6</b><i>]</i></a> <a id=\"capitalize\" class=\"cap\" reader_footer_note=\"原始注文\">he<span>lLo</span> wORLD</a> <a id=\"space\" class=\"upper\" reader_footer_note=\"原始注文\">[7] MiXeD<em style=\"white-space:pre\"> A&#9; B&#10; C </em></a> <a id=\"same\" reader_footer_note=\"原始注文\"><span>[</span><span>11]</span></a></p><a id=\"unrelated\" reader_footer_note=\"原始注文\"><span>[</span><span>13]</span></a> <a id=\"grouped\" reader_footer_note=\"原始注文\"><i>[</i><i>14]</i></a>", "html,body,p,div,section{margin:0;padding:0}body{font-size:16px;line-height:24px}.upper{text-transform:uppercase}.cap{text-transform:capitalize}.gone{display:none}.invisible{visibility:hidden}aside:nth-child(2){color:red}#never:first-child, #grouped i{color:black}", ""),
            Case("<p><a id=\"strip\" class=\"strip\" reader_footer_note=\"原始注文\">[8]</a> <a id=\"success\" class=\"success\" reader_footer_note=\"原始注文\">[9] visible</a></p><a id=\"hidden-fallback\" class=\"hidden-fallback\" reader_footer_note=\"原始注文\">[15] MiXeD</a> <a id=\"none-fallback\" class=\"none-fallback\" reader_footer_note=\"原始注文\">[16] MiXeD</a>", "html,body,p,div,section{margin:0;padding:0}body{font-size:16px;line-height:24px}.strip::before{content:\"BEFORE\"}.strip::after{content:\"UNRELATED\"}.success{text-transform:lowercase}.success::after{content:\"generated \" attr(reader_footer_note);text-transform:uppercase}.hidden-fallback,.none-fallback{text-transform:uppercase}.hidden-fallback::after{content:attr(reader_footer_note);visibility:hidden}.none-fallback::after{content:attr(reader_footer_note);display:none}", ""),
            Case("<section class=\"first\"><div id=\"duplicate\"><b>first target</b></div></section><section class=\"second\"><div id=\"duplicate\"><a class=\"note\" reader_footer_note=\"原始注文\">[10] MiXeD</a></div></section>", "html,body,p,div,section{margin:0;padding:0}body{font-size:16px;line-height:24px}.first #duplicate .note{text-transform:uppercase}.second #duplicate .note{text-transform:lowercase}", "")
        )
    }
}
