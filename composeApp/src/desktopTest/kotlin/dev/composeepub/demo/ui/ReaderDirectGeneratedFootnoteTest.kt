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
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.prepareFootnotePopupWithCancellation
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ReaderPageHit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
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
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 固定9da4dc公开ZIP的直接脚注，仅生成成功后替换Dialog显示副本。 */
class ReaderDirectGeneratedFootnoteTest {
    @Test
    fun `没有after不把直接原文套引用CSS或before`() = checkCase(0, listOf(
        Expected("[1]", null)
    ))

    @Test
    fun `有效text与attr完整生成后转换且原始来源不变`() = checkCase(1, listOf(
        Expected("[2]", "PREFIX MIXED STRAßE TAIL")
    ))

    @Test
    fun `隐藏none空content保留原注文回退`() = checkCase(2, listOf(
        Expected("[3]", null),
        Expected("[4]", null),
        Expected("[5]", null),
        Expected("[6]", null),
        Expected("[7]", null)
    ))

    @Test
    fun `生成文字不含原注文时不使用生成显示`() = checkCase(3, listOf(
        Expected("[8]", null),
        Expected("[9]", null)
    ))

    @Test
    fun `含图片的后赢家拒绝且不能复活早期纯文字`() = checkCase(4, listOf(
        Expected("[10]", null)
    ))

    @Test
    fun `hover只沿真实引用祖先链并保留兄弟选择器身份`() = checkCase(5, listOf(
        Expected("[11]", "HOVER MIXED"),
        Expected("[12]", "base MiXeD")
    ))

    @Test
    fun `五种whiteSpace按全段转换之后规范化`() = checkCase(6, listOf(
        Expected("[13]", "MiXeD HeLLo WORLD X Y"),
        Expected("[14]", "MiXeD HeLLo WORLD X Y"),
        Expected("[15]", "  MiXeD   HeLLo\t  WORLD\n  X\u000c Y    "),
        Expected("[16]", "  MiXeD   HeLLo\t  WORLD\n  X\u000c Y    "),
        Expected("[17]", "MiXeD HeLLo WORLD\nX Y")
    ))

    @Test
    fun `纯图noteText缺席时不尝试生成`() = checkCase(7, listOf(
        Expected("[20]", null)
    ))

    @Test
    fun `脚注quote tokens使用自定义auto none继承和深度零`() = checkCase(8, listOf(
        Expected("[21]", "《MIXED》"),
        Expected("[22]", "“MIXED”"),
        Expected("[23]", "MIXED"),
        Expected("[24]", "〈MIXED〉"),
        Expected("[25]", "MIXED"),
        Expected("[26]", "「MIXED」"),
        Expected("[27]", "《0MiXeD》"),
    ))

    @Test
    fun `普通伪元素counter和URL仍拒绝而quote可生成`() = withEpubBook(entries(cases[4])) { book ->
        fun generated(node: StyledElement): List<String> = node.children.filterIsInstance<StyledElement>().flatMap {
            if (it.source != StyledElementSource.Document) listOf(it.tag) else generated(it)
        }
        assertEquals(emptyList(), generated(prepareChapterStyles(book.loadChapter(0)).root))
        val invalid = Case("<p><a class='note' reader_footer_note='MiXeD'>[1]</a></p>",
            ".note::after{content:'earlier ' attr(reader_footer_note);content:url(bad image);content:counter();content:bogus}")
        withEpubBook(entries(invalid)) { other ->
            assertEquals(listOf("::after"), generated(prepareChapterStyles(other.loadChapter(0)).root))
        }
        val quote = Case("<p><a class='note' reader_footer_note='MiXeD'>[1]</a></p>",
            ".note::after{content:open-quote attr(reader_footer_note) close-quote;quotes:'《' '》'}")
        withEpubBook(entries(quote)) { other ->
            assertEquals(listOf("::after"), generated(prepareChapterStyles(other.loadChapter(0)).root))
            val chapter = other.loadChapter(0)
            val popup = prepareFootnotePopupWithCancellation(chapter, chapter.links.single().sourcePath,
                null, other::readResource) {}
            assertEquals("《MiXeD》", readerGeneratedFootnoteDisplayText(popup?.root, "MiXeD") {})
        }
    }

    @Test
    fun `普通q与嵌套q及自身伪元素按冻结quoteDepth生成`() = withEpubBook(entries(cases[9])) { book ->
        val chapter = book.loadChapter(0)
        val styled = prepareChapterStyles(chapter).root
        val generated = mutableMapOf<String, MutableList<Pair<String, String>>>()
        fun collect(node: StyledElement) {
            for (child in node.children.filterIsInstance<StyledElement>()) {
                if (child.source != StyledElementSource.Document) {
                    generated.getOrPut(node.attributes["id"].orEmpty(), ::mutableListOf) +=
                        child.tag to child.children.filterIsInstance<StyledText>().single().text
                }
                else collect(child)
            }
        }
        collect(styled)
        assertEquals(mapOf(
            "outer" to setOf("::before" to "A", "::after" to "Z"),
            "inner" to setOf("::before" to "b", "::after" to "y"),
            "deep" to setOf("::before" to "b", "::after" to "y"),
            "" to setOf("::before" to "b", "::after" to "y"),
        ), generated.mapValues { it.value.toSet() })
        fun authoredText(node: StyledElement): String = buildString {
            for (child in node.children) when (child) {
                is StyledText -> append(child.text)
                is StyledElement -> if (child.source == StyledElementSource.Document) append(authoredText(child))
            }
        }
        fun findQ(node: StyledElement): StyledElement? = if (node.tag == "q") node else
            node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::findQ)
        val q = assertNotNull(findQ(styled))
        assertEquals("outerinnerdeeptext", authoredText(q).filterNot(Char::isWhitespace))
    }

    @Test
    fun `直接生成的上下文构造样式与转换及时传递取消且不写回原注`() = withEpubBook(entries(cases[1])) { book ->
        val chapter = book.loadChapter(0)
        val reference = chapter.links.single()
        val note = assertNotNull(book.resolveLink(chapter, reference.sourcePath)?.footnote)
        var checks = 0
        assertFailsWith<CancellationException> {
            prepareFootnotePopupWithCancellation(chapter, reference.sourcePath, null, book::readResource) {
                if (++checks == 30) throw CancellationException("测试样式取消")
            }
        }
        assertEquals(30, checks)
        val popup = prepareFootnotePopupWithCancellation(chapter, reference.sourcePath, null, book::readResource) {}
        checks = 0
        assertFailsWith<CancellationException> {
            readerGeneratedFootnoteDisplayText(popup?.root, note.text) {
                if (++checks == 4) throw CancellationException("测试生成转换取消")
            }
        }
        assertEquals(4, checks)
        assertEquals("MiXeD Straße", note.text)
        assertNull(note.displayText)
    }

    private data class Expected(val label: String, val display: String?)
    private data class Case(val body: String, val css: String)

    private fun checkCase(index: Int, expected: List<Expected>) = withEpubBook(entries(cases[index])) { book ->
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
                val original = Triple(page.sourceText, page.firstCfi, reader.currentCfi)
                for ((label, display) in expected) {
                    val link = chapter.links.single { it.label == label }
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
                if (index == 5) {
                    reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
                    val visible = reader.scrollPages.first()
                    val link = chapter.links.single { it.label == "[11]" }
                    val point = hit(visible.segment.content, link, reader) { reader.hitTestScrollPage(0, 0, it) }
                    val note = assertNotNull(reader.resolveFootnoteFromHit(point, page, 0, reader.navigationVersion)?.footnote)
                    assertEquals("HOVER MIXED", note.displayText)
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
                fun texts(node: SemanticsNode): List<String> =
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.children.flatMap(::texts)
                fun visibleTexts() = owners.flatMap { texts(it.unmergedRootSemanticsNode) }
                val visibleExpected = when {
                    expected.isNotBlank() -> expected
                    note.imagePaths.isEmpty() -> "这条注释暂无内容"
                    else -> null
                }
                withTimeout(5_000) {
                    do { scene.render(surface.canvas.asComposeCanvas(), System.nanoTime()); yield() }
                    while (visibleExpected?.let { it !in visibleTexts() } == true || owners.isEmpty())
                }
                val visible = visibleTexts()
                if (visibleExpected != null) assertTrue(visibleExpected in visible)
                else {
                    val permanentDialogText = setOf("脚注", "关闭")
                    assertEquals(permanentDialogText, visible.toSet(),
                        "纯图片注释只显示弹窗标题和关闭按钮，不得出现noteText、空态或加载失败文案；visible=$visible")
                    assertTrue(note.text.isBlank(), "纯图片注释不得生成正文noteText；visible=$visible")
                    assertNull(note.displayText, "纯图片注释不得生成显示副本；visible=$visible")
                    assertFalse("这条注释暂无内容" in visible, "不得显示空态文案；visible=$visible")
                    assertFalse("图片加载失败" in visible, "未完成图片等待时不得显示失败文案；visible=$visible")
                }
                if (note.text.isNotBlank() && expected != note.text) assertFalse(note.text in visible)
            }
        } finally { scene.close() }
    }

    private fun entries(case: Case): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
        "OPS/book.opf" to ("<package><metadata><title>direct</title></metadata><manifest>" +
            "<item id='c' href='c.xhtml' media-type='application/xhtml+xml'/></manifest>" +
            "<spine><itemref idref='c'/></spine></package>").encodeToByteArray(),
        "OPS/c.xhtml" to ("<html><head><title>direct</title><style>${case.css}</style></head>" +
            "<body>${case.body}</body></html>").encodeToByteArray(),
    )

    private companion object {
        val cases = listOf(
            Case("<p><a class=\"note\" reader_footer_note=\"MiXeD Straße\">[1]</a></p>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}.note{text-transform:uppercase}.note::before{content:\"ignored \" attr(reader_footer_note)}"),
            Case("<p><a class=\"note\" reader_footer_note=\"MiXeD Straße\">[2]</a></p>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}.note::after{content:\"prefix \" attr(reader_footer_note) \" tail\";text-transform:uppercase}"),
            Case("<p><a class=\"display\" reader_footer_note=\"MiXeD\">[3]</a> <a class=\"hidden\" reader_footer_note=\"MiXeD\">[4]</a> <a class=\"collapse\" reader_footer_note=\"MiXeD\">[5]</a> <a class=\"none\" reader_footer_note=\"MiXeD\">[6]</a> <a class=\"empty\" reader_footer_note=\"MiXeD\">[7]</a> </p>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}a::after{content:\"prefix \" attr(reader_footer_note);text-transform:uppercase}.display::after{display:none}.hidden::after{visibility:hidden}.collapse::after{visibility:collapse}.none::after{content:none}.empty::after{content:\"\"}"),
            Case("<p><a class=\"different\" reader_footer_note=\"MiXeD\">[8]</a><a class=\"case\" reader_footer_note=\"MiXeD\">[9]</a></p>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}.different::after{content:\"unrelated\";text-transform:uppercase}.case::after{content:\"mixed\";text-transform:uppercase}"),
            Case("<p><a class=\"note\" reader_footer_note=\"MiXeD\">[10]</a></p>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}.note::after{content:\"earlier \" attr(reader_footer_note);text-transform:uppercase}.note::after{content:\"image \" attr(reader_footer_note) url(note.png)}"),
            Case("<section class=\"host\"><p><b class=\"marker\">M</b><a class=\"note\" reader_footer_note=\"MiXeD\">[11]</a></p></section><section><p><b class=\"marker\">M</b><a class=\"note\" reader_footer_note=\"MiXeD\">[12]</a></p></section>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}.note::after{content:\"base \" attr(reader_footer_note)}.host:hover > p:hover > .marker + .note:hover::after{content:\"hover \" attr(reader_footer_note);text-transform:uppercase}.marker:hover + .note::after{content:\"WRONG sibling \" attr(reader_footer_note)}.host:hover .note::before{content:\"WRONG before\"}"),
            Case("<p><a class=\"normal\" reader_footer_note=\"MiXeD\" data-extra=\"  heLLo&#9;  wORLD&#10;  x&#12; Y  \">[13]</a> <a class=\"nowrap\" reader_footer_note=\"MiXeD\" data-extra=\"  heLLo&#9;  wORLD&#10;  x&#12; Y  \">[14]</a> <a class=\"pre\" reader_footer_note=\"MiXeD\" data-extra=\"  heLLo&#9;  wORLD&#10;  x&#12; Y  \">[15]</a> <a class=\"prewrap\" reader_footer_note=\"MiXeD\" data-extra=\"  heLLo&#9;  wORLD&#10;  x&#12; Y  \">[16]</a> <a class=\"preline\" reader_footer_note=\"MiXeD\" data-extra=\"  heLLo&#9;  wORLD&#10;  x&#12; Y  \">[17]</a> </p>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}.normal::after{content:\"  MiXeD \" attr(data-extra) \"  \";white-space:normal;text-transform:capitalize}.nowrap::after{content:\"  MiXeD \" attr(data-extra) \"  \";white-space:nowrap;text-transform:capitalize}.pre::after{content:\"  MiXeD \" attr(data-extra) \"  \";white-space:pre;text-transform:capitalize}.prewrap::after{content:\"  MiXeD \" attr(data-extra) \"  \";white-space:pre-wrap;text-transform:capitalize}.preline::after{content:\"  MiXeD \" attr(data-extra) \"  \";white-space:pre-line;text-transform:capitalize}"),
            Case("<p><a class=\"quotes\" reader_footer_note=\"MiXeD\">[18]</a><a class=\"counter\" reader_footer_note=\"MiXeD\">[19]</a><a class=\"imgonly\" reader_footer_note=\"note.png\">[20]</a></p>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}.quotes::after{content:open-quote attr(reader_footer_note) close-quote;quotes:\"《\" \"》\";text-transform:uppercase}.counter::after{content:counter(note) \": \" attr(reader_footer_note);text-transform:uppercase}.imgonly::after{content:\"image\"}"),
            Case("<p><a class=\"quotes\" reader_footer_note=\"MiXeD\">[21]</a><a class=\"auto\" reader_footer_note=\"MiXeD\">[22]</a><a class=\"none\" reader_footer_note=\"MiXeD\">[23]</a><span class=\"inherited\"><a class=\"inherit\" reader_footer_note=\"MiXeD\">[24]</a></span><a class=\"no-op\" reader_footer_note=\"MiXeD\">[25]</a><a class=\"winner\" reader_footer_note=\"MiXeD\">[26]</a><a class=\"blocked\" reader_footer_note=\"MiXeD\">[27]</a></p>", "html,body,p{margin:0;padding:0}p{font-size:16px;line-height:24px}.quotes::after{content:open-quote attr(reader_footer_note) close-quote;quotes:'《' '》';text-transform:uppercase}.auto::after{content:open-quote attr(reader_footer_note) close-quote;text-transform:uppercase}.none::after{content:open-quote attr(reader_footer_note) close-quote;quotes:none;text-transform:uppercase}.inherited{quotes:'〈' '〉'}.inherit::after{content:open-quote attr(reader_footer_note) close-quote;text-transform:uppercase}.no-op::after{content:no-open-quote attr(reader_footer_note) no-close-quote;text-transform:uppercase}.winner::after{content:'old ' attr(reader_footer_note);text-transform:uppercase}.winner::after{content:open-quote attr(reader_footer_note) close-quote;quotes:'「' '」';text-transform:uppercase}.winner::after{content:bogus}.blocked::after{content:'old ' attr(reader_footer_note)}.blocked::after{content:open-quote counter(note) attr(reader_footer_note) close-quote;quotes:'《' '》'}"),
            Case("<q id=\"outer\">outer <q id=\"inner\">inner <q id=\"deep\">deep <span class=\"leaf\">text</span></q></q></q>", "q#outer{quotes:'A' 'Z' 'a' 'z'}q#inner{quotes:'B' 'Y' 'b' 'y'}q#outer::before{content:open-quote}q#outer::after{content:close-quote}q#inner::before{content:open-quote}q#inner::after{content:close-quote}q#deep::before{content:open-quote}q#deep::after{content:close-quote}.leaf::before{content:open-quote}.leaf::after{content:close-quote}")
        )
    }
}
