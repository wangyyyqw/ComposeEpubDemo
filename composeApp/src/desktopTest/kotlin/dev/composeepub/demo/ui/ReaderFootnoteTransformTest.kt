package dev.composeepub.demo.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.geometry.translate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.PlatformContext
import androidx.compose.ui.scene.CanvasLayersComposeScene
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubFootnote
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.EpubResolvedLink
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ReaderPageHit
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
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
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 真实 EPUB→正式会话→Dialog 的显示合同；原始文案与目标路径另行核验。 */
class ReaderFootnoteTransformTest {
    @Test
    fun `分页弹窗读取目标章import的四种转换且原文链接CFI和图片不变`() = withSession { f ->
        val page = f.page()
        val original = page.sourceText to (page.firstCfi to page.endCfi)
        val source = f.reader.currentCfi
        for ((id, display) in displayCases) {
            val link = f.link(id)
            val raw = assertNotNull(f.book.resolveLink(f.book.loadChapter(0), link.sourcePath))
            val resolved = f.resolve(id, page)
            val note = assertNotNull(resolved.footnote)
            assertEquals(raw.reference, resolved.reference)
            assertEquals(raw.destination, resolved.destination)
            assertEquals("OPS/notes.xhtml", resolved.destination?.path)
            assertNull(resolved.destination?.chapterIndex)
            assertEquals(raw.footnote?.text, note.text)
            assertEquals("$caseSource wORLD", note.text)
            assertEquals(listOf("OPS/note.png"), note.imagePaths)
            val target = assertNotNull(note.sourceChapter)
            assertEquals(target.resolveFragment(id), note.definitionPath)
            assertNull(raw.footnote?.displayText, "通用链接解析不执行 CSS 或产生显示副本")
            assertNull(raw.footnote?.displayContent)
            assertDialogText(note, display)
            val images = f.reader.loadFootnoteImages(note, page, 0, f.reader.navigationVersion)
            assertEquals(2, assertNotNull(images.single().bitmap).height)
            assertEquals(original, page.sourceText to (page.firstCfi to page.endCfi))
            assertEquals(source, f.reader.currentCfi)
            assertEquals(link.sourcePath, ChapterCfiIndex(f.book.loadChapter(0)).resolve(
                assertNotNull(ChapterCfiIndex(f.book.loadChapter(0)).pointAt(link.sourcePath)))?.sourcePath)
        }
    }

    @Test
    fun `根隐藏仍收集但隐藏子树回链与伪元素排除且逐token重启capitalize`() = withSession { f ->
        val page = f.page()
        val resolved = f.resolve("complex", page)
        val note = assertNotNull(resolved.footnote)
        assertTrue("hide" in note.text, "原文载荷保持旧解析结果")
        val expected = "STRAßE İΣΟΣ𐐀😀 ﬃ iσοσ\nHelLo World\nnext line\na\u0085b c d"
        assertDialogText(note, expected)
        assertFalse("GENERATED" in assertNotNull(note.displayText))
        assertEquals(listOf("OPS/note.png"), note.imagePaths)
    }

    @Test
    fun `连续滚动命中使用同一准备结果且新视口拒绝旧页`() = withSession { f ->
        f.reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val original = f.page()
        val visible = f.reader.scrollPages.first { it.chapterIndex == 0 }
        val link = f.link("upper")
        val hit = f.hit(visible.segment.content, link) { point ->
            f.reader.hitTestScrollPage(visible.chapterIndex, visible.pageIndex, point)
        }
        val resolved = assertNotNull(f.reader.resolveFootnoteFromHit(hit, original, 0, f.reader.navigationVersion))
        assertDialogText(assertNotNull(resolved.footnote), displayCases.getValue("upper"))
        val version = f.reader.navigationVersion
        f.reader.setViewport(IntSize(330, 460), f.measurer)
        f.page()
        assertNull(f.reader.resolveFootnoteFromHit(hit, original, 0, version))
    }

    @Test
    fun `样式脚注保留段落与runs且分页连续和重复解析共用同一显示模型`() = withSession { f ->
        val page = f.page()
        val paged = assertNotNull(f.resolve("styled", page).footnote)
        assertStyledFootnote(paged)
        assertStyledDialog(paged)

        val repeated = assertNotNull(f.resolve("styled", page).footnote)
        assertEquals(paged.displayText, repeated.displayText)
        assertEquals(paged.displayContent, repeated.displayContent)

        f.reader.setReadingLayoutMode(ReadingLayoutMode.ContinuousScroll)
        val continuousPage = f.page()
        val visible = f.reader.scrollPages.first { it.chapterIndex == 0 }
        val link = f.link("styled")
        val hit = f.hit(visible.segment.content, link) { point ->
            f.reader.hitTestScrollPage(visible.chapterIndex, visible.pageIndex, point)
        }
        val continuous = assertNotNull(f.reader.resolveFootnoteFromHit(
            hit, continuousPage, 0, f.reader.navigationVersion)?.footnote)
        assertStyledFootnote(continuous)
        assertEquals(paged.displayContent, continuous.displayContent)
        assertStyledDialog(continuous)
    }

    @Test
    fun `无作者文字样式时保留默认CSS字号及弹窗主题色`() = withSession { f ->
        val plain = assertNotNull(f.resolve("none", f.page()).footnote)
        assertEquals(displayCases.getValue("none"), plain.displayText)
        val plainRun = assertNotNull(plain.displayContent).paragraphs.single().runs.single()
        assertFalse(plainRun.style.hasExplicitTextColor)
        assertDialogText(plain, displayCases.getValue("none")) { rendered ->
            assertEquals(Color.Unspecified, rendered.spanStyles.single().item.color)
            assertEquals(18.sp, rendered.spanStyles.single().item.fontSize)
            assertEquals(TextAlign.Start, rendered.paragraphStyles.single().item.textAlign)
        }
    }

    @Test
    fun `不同脚注段落在实际弹窗保留各自对齐方向与换行边界`() = withSession { f ->
        val note = assertNotNull(f.resolve("paragraphs", f.page()).footnote)
        val paragraphs = assertNotNull(note.displayContent).paragraphs
        assertEquals(2, paragraphs.size)
        assertEquals(dev.composeepub.demo.css.CssDirection.Rtl, paragraphs.first().style.direction)
        assertEquals("أول\nsecond", note.displayText)
        assertDialogParagraphs(note, listOf("أول", "second")) { rendered ->
            assertEquals(1, rendered.first().paragraphStyles.size)
            assertEquals(1, rendered.last().paragraphStyles.size)
            assertEquals(TextAlign.Right, rendered.first().paragraphStyles.single().item.textAlign)
            assertEquals(TextDirection.Rtl, rendered.first().paragraphStyles.single().item.textDirection)
            assertEquals(TextAlign.Left, rendered.last().paragraphStyles.single().item.textAlign)
            assertEquals(TextDirection.Ltr, rendered.last().paragraphStyles.single().item.textDirection)
        }
    }

    @Test
    fun `注号只从首个样式run剥离且成功后保留冒号并对无显示段回退原文`() = withSession { f ->
        val page = f.page()
        for ((id, expected) in mapOf("colon" to ": BODY", "split" to "[1] BODY", "punct" to "BODY", "rootHidden" to "ROOT KEEP")) {
            assertDialogText(assertNotNull(f.resolve(id, page).footnote), expected)
        }
        val empty = assertNotNull(f.resolve("empty", page).footnote)
        assertNull(empty.displayText)
        assertDialogText(empty, "hidden fallback")
    }

    @Test
    fun `直接属性注释保持原文回退且不套正文锚点转换`() = withSession { f ->
        val note = assertNotNull(f.resolve("direct", f.page()).footnote)
        assertNull(note.sourceChapter)
        assertNull(note.definitionPath)
        assertNull(note.displayText)
        assertNull(note.displayContent)
        assertEquals("MiXeD Straße", note.text)
        assertDialogText(note, "MiXeD Straße")
    }

    @Test
    fun `纯收集使用原路径与原章样式并及时传递取消`() = withSession { f ->
        val chapter = f.book.loadChapter(0)
        val resolved = assertNotNull(f.book.resolveLink(chapter, f.link("complex").sourcePath))
        val note = assertNotNull(resolved.footnote)
        val target = assertNotNull(note.sourceChapter)
        val styled = prepareChapterStyles(target, loadResource = f.book::readResource).root
        val before = note.text to note.root
        var calls = 0
        assertFailsWith<CancellationException> {
            readerFootnoteDisplayText(note, styled, resolved.reference.label) {
                if (++calls == 12) throw CancellationException("测试取消")
            }
        }
        assertEquals(12, calls)
        assertEquals(before, note.text to note.root)
        assertSame(target, note.sourceChapter)
        assertNull(readerFootnoteDisplayText(note.copy(definitionPath = listOf(Int.MAX_VALUE)), styled, "[1]"))
    }

    private class Fixture(val book: EpubBook, val reader: ReaderSession, val measurer: TextMeasurer) {
        suspend fun page(): ReaderPage = withTimeout(5_000) {
            while (reader.currentPage == null || reader.currentChapterPending) delay(1)
            assertNotNull(reader.currentPage)
        }

        fun link(id: String): EpubLink = book.loadChapter(0).links.single {
            it.href == "notes.xhtml#$id" || id == "direct" && it.inlineNote != null
        }

        suspend fun resolve(id: String, page: ReaderPage): EpubResolvedLink {
            val link = link(id)
            return assertNotNull(reader.resolveFootnoteFromHit(hit(page, link, reader::hitTestCurrentPage), page,
                0, reader.navigationVersion))
        }

        fun hit(page: ReaderPage, link: EpubLink, hitTest: (androidx.compose.ui.geometry.Offset) -> ReaderPageHit?): ReaderPageHit {
            for (line in page.lines) for (run in line.sourceRuns) {
                if (run.domPath.take(link.sourcePath.size) != link.sourcePath) continue
                for (offset in run.layoutStart until run.layoutEnd) {
                    val box = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                    if (box.isEmpty) continue
                    val hit = hitTest(box.center) ?: continue
                    if (hit.point.sourcePath.take(link.sourcePath.size) == link.sourcePath) return hit
                }
            }
            error("当前页缺脚注引用：${link.href}")
        }
    }

    private fun withSession(test: suspend (Fixture) -> Unit) = withEpubBook(entries()) { book ->
        runBlocking {
            val resolver = createFontFamilyResolver()
            val fonts = BookFonts(loadFont = { null })
            val owner = Job(coroutineContext[Job])
            val reader = ReaderSession(book, { Image.makeFromEncoded(it).toComposeImageBitmap() }, fonts,
                lazyOf(resolver), CoroutineScope(coroutineContext + owner))
            val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
            try {
                reader.setViewport(IntSize(400, 600), measurer)
                test(Fixture(book, reader, measurer))
            } finally {
                owner.cancelAndJoin()
                fonts.close()
            }
        }
    }

    private suspend fun assertDialogText(
        note: EpubFootnote,
        expected: String,
        assertAnnotated: ((AnnotatedString) -> Unit)? = null,
    ) {
        val paragraphs = note.displayContent?.paragraphs?.map { paragraph -> paragraph.runs.joinToString("") { it.text } }
            ?: listOf(expected)
        assertEquals(expected, paragraphs.joinToString("\n"))
        assertDialogParagraphs(note, paragraphs) { rendered -> assertAnnotated?.invoke(rendered.single()) }
    }

    @OptIn(InternalComposeUiApi::class)
    private suspend fun assertDialogParagraphs(
        note: EpubFootnote,
        expected: List<String>,
        assertAnnotated: (List<AnnotatedString>) -> Unit,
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
        val scene = CanvasLayersComposeScene(size = IntSize(640, 800), density = cssDensity,
            coroutineContext = currentCoroutineContext(), platformContext = platform)
        try {
            Surface.makeRasterN32Premul(640, 800).use { surface ->
                scene.setContent { MaterialTheme { ReaderFootnoteDialog(note, images = null, onClose = {}) } }
                fun texts(node: SemanticsNode): List<AnnotatedString> =
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty() + node.children.flatMap(::texts)
                fun visibleTexts() = owners.flatMap { texts(it.unmergedRootSemanticsNode) }
                fun renderedTexts() = visibleTexts().filter { it.text in expected }.map { it.text }
                withTimeout(5_000) {
                    do {
                        scene.render(surface.canvas.asComposeCanvas(), System.nanoTime())
                        yield()
                    } while (!expected.all { it in renderedTexts() })
                }
                val visible = visibleTexts()
                val rendered = visible.filter { it.text in expected }
                assertEquals(expected, rendered.map { it.text }, "正式Dialog各段文本及顺序必须完整保留")
                if (expected.joinToString("\n") != note.text) assertFalse(note.text in visible.map { it.text }, "正式Text不能继续消费原文副本")
                assertAnnotated(rendered)
            }
        } finally { scene.close() }
    }

    private fun assertStyledFootnote(note: EpubFootnote) {
        val display = assertNotNull(note.displayContent)
        assertEquals("强调说明", note.displayText)
        assertEquals(note.displayText, display.text)
        val paragraph = display.paragraphs.single()
        assertEquals(dev.composeepub.demo.css.CssTextAlign.Center, paragraph.style.textAlign)
        val emphasis = paragraph.runs.single { it.text == "强调" }
        assertEquals(listOf("Literata"), emphasis.style.fontFamilies)
        assertEquals(18.75f, emphasis.style.fontSize)
        assertEquals(0xffc74331u, emphasis.style.color)
        assertEquals(700, emphasis.style.fontWeight)
        assertTrue(emphasis.style.italic)
        assertTrue(dev.composeepub.demo.css.CssTextDecorationLine.Underline in emphasis.style.textDecorationLines)
        assertTrue(emphasis.style.hasExplicitTextColor)
        val small = paragraph.runs.single { it.text == "说明" }
        assertEquals(12f, small.style.fontSize)
    }

    private suspend fun assertStyledDialog(note: EpubFootnote) = assertDialogText(note, "强调说明") { rendered ->
        assertEquals(1, rendered.paragraphStyles.size)
        assertEquals(TextAlign.Center, rendered.paragraphStyles.single().item.textAlign)
        val emphasis = rendered.spanStyles.single { rendered.subSequence(it.start, it.end).text == "强调" }.item
        assertEquals(18.75.sp, emphasis.fontSize)
        assertEquals(Color(0xffc74331), emphasis.color)
        assertEquals(FontWeight(700), emphasis.fontWeight)
        assertEquals(FontStyle.Italic, emphasis.fontStyle)
        assertEquals(TextDecoration.Underline, emphasis.textDecoration)
        assertEquals(FontFamily.Default, emphasis.fontFamily, "纯数据调用未交付字体租约，命名族保留在模型中")
        val small = rendered.spanStyles.single { rendered.subSequence(it.start, it.end).text == "说明" }.item
        assertEquals(12.sp, small.fontSize)
    }

    private fun entries(): Map<String, ByteArray> {
        val ids = displayCases.keys + listOf("complex", "colon", "split", "punct", "empty", "rootHidden", "styled", "paragraphs")
        val links = ids.joinToString(" ") { "<a epub:type='noteref' href='notes.xhtml#$it'>[1]</a>" }
        val body = "<p>原文 $links <a href='#' reader_footer_note='MiXeD Straße' style='text-transform:uppercase'>[2]</a></p>"
        val notes = displayCases.keys.joinToString("") {
            "<aside id='$it' class='$it' epub:type='footnote'>[1] $caseSource wORLD<img src='note.png'/></aside>"
        } + "<aside id='complex' epub:type='footnote' style='display:none;text-transform:uppercase'>" +
            "[1] Straße İΣΟΣ𐐨😀 ﬃ <span style='text-transform:lowercase'>İΣΟΣ</span>" +
            "<span style='display:none'>hide</span><span style='visibility:hidden'><b style='visibility:visible'>hide-child</b></span>" +
            "<a class='footnote-backref'>back</a><br/><p style='text-transform:capitalize;white-space:pre'>hel<span>lo</span>  world</p>" +
            "<pre style='text-transform:lowercase'>NEXT\t LINE</pre><span style='text-transform:none'>a\u0085b\u00a0c\ufeffd</span>" +
            "<img src='note.png'/></aside>" +
            "<aside id='colon' epub:type='footnote'>[1]: body</aside>" +
            "<aside id='split' epub:type='footnote'><span>[</span><span>1]</span> body</aside>" +
            "<aside id='punct' epub:type='footnote'>]）:、.body</aside>" +
            "<aside id='empty' epub:type='footnote'><span style='display:none'>hidden fallback</span></aside>" +
            "<aside id='rootHidden' epub:type='footnote' style='visibility:hidden'>[1] root" +
            "<span style='visibility:visible'> keep</span><span> skip</span></aside>" +
            "<aside id='styled' class='styled' epub:type='footnote'><p class='aligned'>[1] " +
            "<span class='emphasis'>强调</span><span class='small'>说明</span></p></aside>" +
            "<aside id='paragraphs' epub:type='footnote' style='text-transform:none'>" +
            "<p style='text-align:right;direction:rtl'>[1] أول</p><p style='text-align:left'>second</p></aside>"
        val picture = ByteArrayOutputStream().also {
            ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it)
        }.toByteArray()
        return mapOf(
            "mimetype" to "application/epub+zip".encodeToByteArray(),
            "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
            "OPS/book.opf" to ("<package><metadata><title>脚注显示合同</title></metadata><manifest>" +
                "<item id='c' href='chapter.xhtml' media-type='application/xhtml+xml'/>" +
                "<item id='n' href='notes.xhtml' media-type='application/xhtml+xml'/>" +
                "<item id='i' href='note.png' media-type='image/png'/>" +
                "</manifest><spine><itemref idref='c'/></spine></package>").encodeToByteArray(),
            "OPS/chapter.xhtml" to ("<html xmlns:epub='http://www.idpf.org/2007/ops'><head><style>" +
                "html,body,p{margin:0;padding:0}body{text-transform:uppercase;font-size:16px;line-height:24px}" +
                "</style></head><body>$body</body></html>").encodeToByteArray(),
            "OPS/notes.xhtml" to ("<html xmlns:epub='http://www.idpf.org/2007/ops'><head>" +
                "<link rel='stylesheet' href='styles/notes.css'/></head><body class='notes'>$notes</body></html>").encodeToByteArray(),
            "OPS/styles/notes.css" to "@import 'imported.css'; #complex::before{content:'GENERATED'}".encodeToByteArray(),
            "OPS/styles/imported.css" to (".notes{ text-transform:uppercase }.notes>.none{text-transform:none}" +
                ".notes>.upper{text-transform:uppercase}.notes>.lower{text-transform:lowercase}" +
                ".notes>.cap{text-transform:capitalize}" +
                ".notes>.styled{text-transform:none;font-size:20px}.notes>.styled .aligned{text-align:center}" +
                ".notes>.styled .emphasis{font-family:Literata;font-size:18.75px;color:#C74331;font-weight:700;" +
                "font-style:italic;text-decoration:underline}.notes>.styled .small{font-size:12px}").encodeToByteArray(),
            "OPS/note.png" to picture,
        )
    }

    private companion object {
        const val caseSource = "Straße İΣΟΣ𐐨😀 ﬃ ȿაꭰ𐓘𞤢"
        val displayCases = linkedMapOf(
            "none" to "$caseSource wORLD",
            "upper" to "STRAßE İΣΟΣ𐐀😀 ﬃ ȿაꭰ𐓘𞤢 WORLD",
            "lower" to "straße iσοσ𐐨😀 ﬃ ȿაꭰ𐓘𞤢 world",
            "cap" to "$caseSource WORLD",
        )
    }
}
