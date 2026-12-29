package dev.composeepub.demo.ui

import androidx.compose.ui.geometry.translate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubLink
import dev.composeepub.demo.epub.EpubLinkKind
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.navigation.ReaderNavigationState
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ReaderPageHit
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.imageio.ImageIO
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.Image

/** 以真实包与正式 ReaderSession 覆盖脚注引用命中和迟到图片结果。 */
class ReaderFootnoteSessionTest {
    @Test
    fun 纯文字脚注一次发布且不因空图片结果替换弹窗() = withFootnoteSession(entries = sameChapterEntries()) { fixture ->
        val reader = fixture.reader
        reader.setViewport(IntSize(360, 500), fixture.measurer)
        val page = awaitCurrentPage(reader)
        val link = fixture.book.loadChapter(0).links.first { it.href == "#note_1" }
        val point = hitFor(reader, page, link).rect.center
        val scope = CoroutineScope(currentCoroutineContext())
        val controller = ReaderFootnoteController(reader, PageTurn(reader, scope), scope)
        try {
            controller.tap(point, IntSize(360, 500), Offset.Zero, 1f, fullScreenNext = false,
                enabled = true, openMenu = { error("误开菜单") })
            withTimeout(5_000) { while (controller.popup == null) delay(1) }
            val popup = assertNotNull(controller.popup)
            assertEquals("第一条", popup.resolved.footnote?.displayText)
            assertTrue(assertNotNull(popup.images).values.isEmpty())
            controller.loadPopupImages()
            assertSame(popup, controller.popup)
        } finally { controller.dismiss() }
    }

    @Test
    fun 多看图片注号共用标题时分别显示目标注文及其作者样式() {
        val entries = Fixture.entries() + ("OPS/chapter0.xhtml" to """
            <html xmlns:epub="http://www.idpf.org/2007/ops"><head><style>
              sup img { height:1em; width:auto; vertical-align:text-top }
              .duokan-footnote-item { font-size:80%; text-align:left; line-height:100% }
              li.duokan-footnote-item a { font-family:fzfs,sans-serif }
              a { color:#050006; font-size:1em; font-weight:bold }
            </style></head><body><p>甲<sup><a class="duokan-footnote" href="#n1" id="r1" title="甲注 乙注"><img src="note.png"/></a></sup>
            乙<sup><a class="duokan-footnote" href="#n2" id="r2" title="甲注 乙注"><img src="note.png"/></a></sup></p>
            <aside epub:type="footnote"><ol class="duokan-footnote-content">
              <li class="duokan-footnote-item" id="n1"><a href="#r1">甲注</a></li>
              <li class="duokan-footnote-item" id="n2"><a href="#r2" title="正文摘录">乙注</a></li>
            </ol></aside></body></html>
        """.trimIndent().encodeToByteArray())
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(364, 683), fixture.measurer, CssReaderStyle(fontSize = 20f))
            val page = awaitCurrentPage(reader)
            assertEquals(2, page.images.size)
            for ((index, expected) in listOf("甲注", "乙注").withIndex()) {
                val hit = assertNotNull(reader.hitTestCurrentPage(page.images[index].contentRect.center))
                val popup = assertNotNull(reader.prepareFootnoteFromHit(hit, page, 0, reader.navigationVersion) {})
                val fonts = assertNotNull(popup.fonts)
                val text = try { fonts.text.dialogText() } finally { fonts.close() }
                assertEquals(expected, text.text)
                val note = assertNotNull(popup.resolved.footnote)
                assertEquals(expected, note.text)
                assertTrue(note.imagePaths.isEmpty())
                val run = assertNotNull(note.displayContent).paragraphs.single().runs.single()
                assertEquals("fzfs", run.style.fontFamilies.first())
                val span = text.spanStyles.single().item
                assertEquals(16f, span.fontSize.value)
                assertEquals(Color(0xff050006), span.color)
            }
        }
    }

    @Test
    fun 章末数字回链按注号弹出且正文仅移除注释和专用分隔线() {
        val entries = sameChapterEntries() + ("OPS/chapter0.xhtml" to """
            <html><head><style>hr{height:2px;border:1px solid gray}</style></head><body>
            <p>开头</p><hr/><p>甲<a href="chapter0.xhtml#zhu1" id="zw1"><sup>[1]</sup></a>
            乙<a href="#zhu2" id="zw2"><sup>[2]</sup></a><a href="#ordinary">[3]</a></p>
            <p id="ordinary">普通段落</p><hr/>
            <p class="fncontent"><a href="chapter0.xhtml#zw1" id="zhu1">[1]</a>第一条注释</p>
            <p><a href="#zw2" id="zhu2">[2]</a>第二条注释</p>
            </body></html>
        """.trimIndent().encodeToByteArray())
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val links = fixture.book.loadChapter(0).links.take(3)
            assertEquals(listOf(EpubLinkKind.Footnote, EpubLinkKind.Footnote, EpubLinkKind.Link), links.map { it.kind })
            assertTrue("普通段落" in page.sourceText && "[1]" in page.sourceText && "[2]" in page.sourceText)
            assertFalse("注释" in page.sourceText)
            assertEquals(1, page.borders.size)
            for ((index, expected) in listOf("第一条注释", "第二条注释").withIndex()) {
                val hit = hitFor(reader, page, links[index])
                val popup = assertNotNull(reader.prepareFootnoteFromHit(hit, page, 0, reader.navigationVersion) {})
                try { assertEquals(expected, popup.resolved.footnote?.displayText) } finally { popup.fonts?.close() }
                assertEquals(page, reader.currentPage)
            }
        }
    }

    @Test
    fun `相邻背景注号保持作者尺寸并在间隙选中最近一条且弹窗仅保留字体字号和颜色`() {
        val entries = Fixture.entries() + ("OPS/chapter0.xhtml" to """
            <html><head><style>
              body{display:flex;flex-direction:column}p{font-size:12px;margin:0}
              span{display:inline-block;width:19px;height:19px;background:url(note.png) no-repeat}
              span:hover:after{content:attr(data-wr-footernote);color:white;background:black;
                padding:0.5em;border-radius:0.25em}
            </style></head><body><div>
              <p>甲<span data-wr-footernote="第一条"></span></p>
              <p>乙<span data-wr-footernote="第二条"></span></p>
            </div></body></html>
        """.trimIndent().encodeToByteArray())
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val boxes = page.inlineBoxes.map { it.rect }
            assertEquals(2, boxes.size)
            assertEquals(19f, boxes.first().width, .01f)
            val point = boxes.last().center + Offset(14f, -6f)
            assertFalse(boxes.any { it.contains(point) })
            val hit = assertNotNull(reader.hitTestNoteTap(page, 0, point, reader::hitTestCurrentPage))
            val note = assertNotNull(reader.resolveFootnoteFromHit(hit, page, 0, reader.navigationVersion)?.footnote)
            assertEquals("第二条", note.displayText)
            val prepared = assertNotNull(reader.prepareFootnoteFromHit(hit, page, 0, reader.navigationVersion) {})
            val fonts = assertNotNull(prepared.fonts)
            val text = try { fonts.text.dialogText() } finally { fonts.close() }
            val style = text.spanStyles.single().item
            assertEquals(12f, style.fontSize.value)
            assertEquals(Color.White, style.color)
            assertEquals(Color.Unspecified, style.background)
            assertTrue(text.paragraphStyles.isEmpty())
            assertTrue(useInverseNoteSurface(text, Color.White, Color.DarkGray))
            assertFalse(useInverseNoteSurface(text, Color.Black, Color.White))
        }
    }

    @Test
    fun 字形映射的括号注号按上标和同编号双向回链弹注() {
        val entries = Fixture.entries() + mapOf(
            "OPS/chapter0.xhtml" to """
                <html><body><p>序<sup><a href="#jiaoji_1" id="jiaobiao_1">〔耀〕</a></sup>。
                <sup><a href="#d10" id="r10">〔耀〇〕</a></sup><sup><a href="#d3" id="r2">〔图〕</a></sup></p>
                <p class="nt0"><a href="#jiaobiao_1" id="jiaoji_1">〔耀〕</a> 此据词话本。</p>
                <p><a href="#r10" id="d10">〔耀〇〕</a> 第二条。</p>
                <p><a href="#r2" id="d3">〔图〕</a>保留图文</p></body></html>
            """.trimIndent().encodeToByteArray(),
        )
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val links = fixture.book.loadChapter(0).links
            assertEquals(listOf(EpubLinkKind.Footnote, EpubLinkKind.Footnote, EpubLinkKind.Link,
                EpubLinkKind.Backlink, EpubLinkKind.Backlink, EpubLinkKind.Link), links.map { it.kind })
            assertTrue("保留图文" in page.sourceText)
            for ((index, text) in listOf("此据词话本。", "第二条。").withIndex()) {
                assertFalse(text in page.sourceText)
                val hit = hitFor(reader, page, links[index])
                val note = reader.resolveFootnoteFromHit(hit, page, 0, reader.navigationVersion)?.footnote
                assertEquals(text, assertNotNull(note).displayText)
                assertEquals(page, reader.currentPage)
            }
        }
    }

    @Test
    fun 上标与段首回链前各有空锚点时弹注并隐藏注文() {
        val entries = Fixture.entries() + mapOf(
            "OPS/chapter0.xhtml" to """
                <html><body><p>平地木<a id="w2"></a><a href="#m2"><span class="super">[2]</span></a></p>
                <p>参见<a id="w3"></a><a href="#m3"><span class="super">[3]</span></a></p>
                <p><a id="m3"></a><a href="#w2">[3]</a>普通链接</p>
                <hr/><p class="note"><a id="m2"></a><a href="#w2">[2]</a> 平地木即紫金牛。</p></body></html>
            """.trimIndent().encodeToByteArray(),
        )
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val links = fixture.book.loadChapter(0).links
            assertEquals(listOf(EpubLinkKind.Footnote, EpubLinkKind.Link, EpubLinkKind.Link, EpubLinkKind.Backlink),
                links.map { it.kind })
            assertEquals("平地木[2]参见[3][3]普通链接", page.sourceText)
            val hit = hitFor(reader, page, links.first())
            val note = reader.resolveFootnoteFromHit(hit, page, 0, reader.navigationVersion)?.footnote
            assertEquals("平地木即紫金牛。", assertNotNull(note).displayText)
            assertEquals(page, reader.currentPage)
        }
    }

    @Test
    fun 上标外层和注释段落持有编号时按同号双向链接弹注() {
        val entries = Fixture.entries() + mapOf(
            "OPS/chapter0.xhtml" to """
                <html><body><p>守夜人<sup><small id="r"><a href="chapter1.xhtml#d"><span>[2]</span></a></small></sup>
                <sup><small id="other"><a href="chapter1.xhtml#ordinary">[3]</a></small></sup></p></body></html>
            """.trimIndent().encodeToByteArray(),
            "OPS/chapter1.xhtml" to """
                <html><body><p>保留正文</p><p id="d"><a href="chapter0.xhtml#r">[2]</a>守夜人释义</p>
                <p id="ordinary"><a href="chapter0.xhtml#r">[3]</a>普通链接</p></body></html>
            """.trimIndent().encodeToByteArray(),
        )
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val links = fixture.book.loadChapter(0).links
            assertEquals(listOf(EpubLinkKind.Footnote, EpubLinkKind.Link), links.map { it.kind })
            val hit = hitFor(reader, page, links.first())
            assertTrue(reader.isFootnoteHit(hit))
            val note = reader.resolveFootnoteFromHit(hit, page, 0, reader.navigationVersion)?.footnote
            assertEquals("守夜人释义", assertNotNull(note).displayText)
            assertEquals(page, reader.currentPage)
            val chapter = fixture.book.loadChapter(1)
            val styled = dev.composeepub.demo.css.prepareChapterStyles(chapter)
            assertEquals("保留正文[3]普通链接", dev.composeepub.demo.position.ChapterTextCoordinates(chapter, styled.root).text)
        }
    }

    @Test
    fun 跨章成对上标只在来源页弹出且目标章节保留普通正文() {
        val entries = Fixture.entries() + mapOf(
            "OPS/chapter0.xhtml" to """<html><body><p>正文<sup><a id="r" href="chapter1.xhtml#d">1</a></sup></p></body></html>""".encodeToByteArray(),
            "OPS/chapter1.xhtml" to """
                <html><body><p>保留的正文</p><hr/>
                <p><a id="d" href="chapter0.xhtml#r">1</a>跨章注文</p></body></html>
            """.trimIndent().encodeToByteArray(),
        )
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val hit = hitFor(reader, page, fixture.book.loadChapter(0).links.single())
            assertTrue(reader.isFootnoteHit(hit))
            val note = reader.resolveFootnoteFromHit(hit, page, 0, reader.navigationVersion)?.footnote
            assertEquals("跨章注文", note?.displayText)
            val chapter = fixture.book.loadChapter(1)
            val styled = dev.composeepub.demo.css.prepareChapterStyles(chapter)
            assertEquals("保留的正文", dev.composeepub.demo.position.ChapterTextCoordinates(chapter, styled.root).text)
        }
    }

    @Test
    fun `跨文件伪片段按双向同号链接恢复逐字符注号并保留普通跳转`() {
        fun marker(file: String, target: String, number: Int, type: String) =
            "[$number]".map { "<a id='x$file.xhtml_${type}_$number' href='#$target.xhtml_${type}_$number'>$it</a>" }
                .joinToString("")
        val entries = Fixture.entries().mapValues { (path, bytes) ->
            if (path == "OPS/book.opf") bytes.decodeToString().replace("chapter", "xchapter").encodeToByteArray() else bytes
        } + mapOf(
            "OPS/xchapter0.xhtml" to ("""<html><body><p>大学<sup>${marker("chapter0", "chapter1", 12, "note")}</sup>"""
                + """${marker("chapter0", "chapter1", 3, "note")}</p></body></html>""").encodeToByteArray(),
            "OPS/xchapter1.xhtml" to ("""<html><body><p><span id="xchapter1.xhtml_noteBack_12"><span>"""
                + marker("chapter1", "chapter0", 12, "noteBack") + "</span>伦敦大学</span></p><p>"
                + marker("chapter1", "other", 3, "noteBack") + "普通链接</p></body></html>").encodeToByteArray(),
        )
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val chapter = fixture.book.loadChapter(0)
            assertEquals("大学[12][3]", page.sourceText)
            assertEquals(List(4) { EpubLinkKind.Footnote } + List(3) { EpubLinkKind.Link }, chapter.links.map { it.kind })
            for (link in chapter.links.take(4)) {
                val hit = hitFor(reader, page, link)
                val resolved = assertNotNull(reader.resolveFootnoteFromHit(hit, page, 0, reader.navigationVersion))
                assertEquals("伦敦大学", resolved.footnote?.text)
                assertEquals("伦敦大学", resolved.footnote?.displayText)
                assertEquals(1, resolved.destination?.chapterIndex)
            }
            val notes = fixture.book.loadChapter(1)
            val styled = dev.composeepub.demo.css.prepareChapterStyles(notes)
            assertEquals("[3]普通链接", dev.composeepub.demo.position.ChapterTextCoordinates(notes, styled.root).text)
        }
    }

    @Test
    fun `拆章后误指插图的注号仅在相邻注释章完整配对时弹出同号连续段落`() {
        val source = """<html><body><div id="pic"><img src="cover.jpg"/></div>
            <p>正文<span class="super"><a href="#pic" id="noteBack_1">[1]</a></span>
            松明<span class="super"><a href="#pic" id="noteBack_2">[2]</a></span>
            <a href="#pic">[3]</a></p></body></html>"""
        val notes = """<html><body><div data-chapter-title="注释"><h1 id="title">注释</h1>
            <p class="desc"><a href="#title" id="note_1">[1]</a>首段</p>
            <p class="desc">续段</p><div>插图说明</div>
            <p class="desc"><a href="#title" id="note_2">[2]</a>松明释义</p></div></body></html>"""
        fun entries(text: String) = Fixture.entries() + mapOf(
            "OPS/chapter0.xhtml" to source.encodeToByteArray(), "OPS/chapter1.xhtml" to text.encodeToByteArray(),
        )
        withFootnoteSession(entries = entries(notes)) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 700), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val links = fixture.book.loadChapter(0).links
            assertEquals(listOf(EpubLinkKind.Footnote, EpubLinkKind.Footnote, EpubLinkKind.Link), links.map { it.kind })
            for ((index, expected) in listOf("首段\n续段", "松明释义").withIndex()) {
                val hit = hitFor(reader, page, links[index])
                val note = reader.resolveFootnoteFromHit(hit, page, 0, reader.navigationVersion)?.footnote
                assertEquals(expected, assertNotNull(note).displayText)
            }
            val chapter = fixture.book.loadChapter(1)
            val styled = dev.composeepub.demo.css.prepareChapterStyles(chapter)
            assertEquals("注释插图说明", dev.composeepub.demo.position.ChapterTextCoordinates(chapter, styled.root).text)
        }
        withEpubBook(entries(notes.replace("[2]", "[9]"))) { book ->
            assertTrue(book.loadChapter(0).links.all { it.kind == EpubLinkKind.Link })
        }
    }

    @Test
    fun `跨章数字注号只显示对应的隐藏注释段落并保留普通数字链接`() {
        val entries = Fixture.entries() + mapOf(
            "OPS/chapter0.xhtml" to """
                <html><body><h2>标题<span style="vertical-align:super">
                <a id="noteBack_1" href="chapter1.xhtml#note_1">[1]</a></span></h2>
                <p><a href="chapter1.xhtml#target">[2]</a></p></body></html>
            """.trimIndent().encodeToByteArray(),
            "OPS/chapter1.xhtml" to """
                <html><head><style>p.kindle-cn-note{display:none} #target + p:nth-child(2){font-size:13px}</style></head><body>
                <p id="target">普通正文</p>
                <p class="kindle-cn-note"><a id="note_1" href="chapter0.xhtml#noteBack_1">[1]</a>版权说明</p>
                <p class="kindle-cn-note" style="display:block"><a id="note_2">[2]</a>另一条注释</p></body></html>
            """.trimIndent().encodeToByteArray(),
        )
        withFootnoteSession(entries = entries) { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val links = fixture.book.loadChapter(0).links
            assertEquals(listOf(EpubLinkKind.Footnote, EpubLinkKind.Link), links.map { it.kind })
            val hit = hitFor(reader, page, links.first())
            val note = reader.resolveFootnoteFromHit(hit, page, 0, reader.navigationVersion)?.footnote
            assertEquals("版权说明", assertNotNull(note).displayText)
            assertEquals(13f, note.displayContent?.paragraphs?.single()?.runs?.single()?.style?.fontSize)
            val chapter = fixture.book.loadChapter(1)
            val styled = dev.composeepub.demo.css.prepareChapterStyles(chapter)
            assertEquals("普通正文", dev.composeepub.demo.position.ChapterTextCoordinates(chapter, styled.root).text)
            assertEquals(page, reader.currentPage)
        }
    }

    @Test
    fun `同章脚注复用分页样式缓存并沿用当前视口样式`() = withEpubBook(sameChapterEntries()) { book ->
        runBlocking {
            val resolver = createFontFamilyResolver()
            val fonts = BookFonts(loadFont = { null })
            val job = Job(coroutineContext[Job])
            val reader = ReaderSession(book, ::decodeImage, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
            try {
                val measurer = TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)
                reader.setViewport(IntSize(360, 500), measurer)
                val page = awaitCurrentPage(reader)
                val links = book.loadChapter(0).links.filter { it.href?.startsWith("#note_") == true }
                assertEquals(2, links.size)
                val before = reader.contentCacheStats
                val notes = links.map { link ->
                    assertNotNull(reader.resolveFootnoteFromHit(hitFor(reader, page, link), page, 0,
                        reader.navigationVersion)?.footnote)
                }
                val after = reader.contentCacheStats
                assertEquals(listOf("第一条", "第二条"), notes.map { it.displayText })
                assertEquals(10.8f, notes.first().displayContent?.paragraphs?.single()?.runs?.single()?.style?.fontSize)
                assertEquals(before.preparedMisses, after.preparedMisses)
                assertEquals(before.preparedHits + 2, after.preparedHits)
            } finally {
                job.cancelAndJoin()
                fonts.close()
            }
        }
    }

    @Test
    fun `翻页区点小图标下方优先打开脚注且不改变精确命中`() =
        withFootnoteSession("""<img src="note.png" style="width:10px;height:10px"/>""") { fixture ->
            val reader = fixture.reader
            reader.setViewport(IntSize(360, 500), fixture.measurer)
            val page = awaitCurrentPage(reader)
            val point = page.images.single().contentRect.center + Offset(0f, 14f)
            assertFalse(reader.hitTestCurrentPage(point)?.let { reader.isFootnoteHit(it) } == true)
            val scope = CoroutineScope(currentCoroutineContext())
            val controller = ReaderFootnoteController(reader, PageTurn(reader, scope), scope)
            val version = reader.navigationVersion
            controller.tap(point * 2f, IntSize(720, 1000), Offset.Zero, 2f,
                fullScreenNext = true, enabled = true, openMenu = { error("误开菜单") })
            withTimeout(5_000) { while (controller.popup == null) delay(1) }
            assertEquals("真实脚注正文。", controller.popup?.resolved?.footnote?.text)
            assertEquals(version, reader.navigationVersion)
            controller.dismiss()
            val outside = point + Offset(0f, 12f)
            assertEquals(reader.hitTestCurrentPage(outside),
                reader.hitTestNoteTap(page, 0, outside, reader::hitTestCurrentPage))
        }

    @Test
    fun `正式脚注尾注载荷显示文字和包内图片且正文与普通链接不识别`() = withFootnoteSession { fixture ->
        fixture.reader.setViewport(IntSize(360, 500), fixture.measurer)
        val page = awaitCurrentPage(fixture.reader)
        val chapter = fixture.book.loadChapter(0)
        val noteLinks = chapter.links.filter { it.kind == EpubLinkKind.Footnote || it.kind == EpubLinkKind.Endnote }
        assertEquals(2, noteLinks.size)

        val footnoteLink = noteLinks.single { it.href?.endsWith("#fn") == true }
        val footnoteHit = hitFor(fixture.reader, page, footnoteLink)
        val resolvedFootnote = assertNotNull(fixture.reader.resolveFootnoteFromHit(
            footnoteHit, page, 0, fixture.reader.navigationVersion,
        ))
        assertEquals(EpubLinkKind.Footnote, resolvedFootnote.footnote?.kind)
        assertEquals("真实脚注正文。", resolvedFootnote.footnote?.text)
        assertEquals(listOf("OPS/note.png"), resolvedFootnote.footnote?.imagePaths)
        val images = fixture.reader.loadFootnoteImages(assertNotNull(resolvedFootnote.footnote), page, 0,
            fixture.reader.navigationVersion)
        assertEquals(1, images.size)
        assertEquals("OPS/note.png", images.single().path)
        assertEquals(2, images.single().bitmap?.width)
        assertEquals(2, images.single().bitmap?.height)

        val endnoteLink = noteLinks.single { it.href?.endsWith("#en") == true }
        val resolvedEndnote = assertNotNull(fixture.reader.resolveFootnoteFromHit(
            hitFor(fixture.reader, page, endnoteLink), page, 0, fixture.reader.navigationVersion,
        ))
        assertEquals(EpubLinkKind.Endnote, resolvedEndnote.footnote?.kind)
        assertEquals("真实尾注正文。", resolvedEndnote.footnote?.text)

        val ordinaryLink = chapter.links.single { it.href?.endsWith("#ordinary") == true }
        assertNull(fixture.reader.resolveFootnoteFromHit(
            hitFor(fixture.reader, page, ordinaryLink), page, 0, fixture.reader.navigationVersion,
        ))
        val bodyHit = hitForText(fixture.reader, page, "正文文字")
        assertNull(fixture.reader.resolveFootnoteFromHit(
            bodyHit, page, 0, fixture.reader.navigationVersion,
        ))

        val scope = CoroutineScope(currentCoroutineContext())
        val controller = ReaderFootnoteController(fixture.reader, PageTurn(fixture.reader, scope), scope)
        var menuOpened = false
        controller.tap(footnoteHit.rect.center, IntSize(360, 500), Offset.Zero, 1f,
            fullScreenNext = false, enabled = true, openMenu = { menuOpened = true })
        withTimeout(5_000) { while (controller.popup == null) delay(1) }
        assertEquals("真实脚注正文。", controller.popup?.resolved?.footnote?.text)
        assertEquals(listOf("OPS/note.png"), controller.popup?.resolved?.footnote?.imagePaths)
        assertFalse(menuOpened, "脚注触点不能打开正文区域菜单")
        controller.dismiss()
        val bodyPoint = bodyHit.rect.center
        controller.tap(bodyPoint, IntSize((bodyPoint.x * 2).toInt().coerceAtLeast(1), 500), Offset.Zero, 1f,
            fullScreenNext = false, enabled = true, openMenu = { menuOpened = true })
        assertTrue(menuOpened, "普通正文触点仍按菜单热区处理")
    }

    @Test
    fun 同一脚注图片流在重排前可读且重排后再次收集为空() = withFootnoteSession { fixture ->
        val reader = fixture.reader
        reader.setViewport(IntSize(360, 500), fixture.measurer)
        val page = awaitCurrentPage(reader)
        val version = reader.navigationVersion
        val link = fixture.book.loadChapter(0).links.single { it.href?.endsWith("#fn") == true }
        val note = assertNotNull(reader.resolveFootnoteFromHit(hitFor(reader, page, link), page, 0, version)?.footnote)
        val images = reader.footnoteImageUpdates(note, page, 0, version, owner = null)
        val first = images.toList().single()
        assertEquals("OPS/note.png", first.path)
        assertEquals(2, first.bitmap?.width)

        reader.setViewport(IntSize(300, 440), fixture.measurer)
        awaitCurrentPage(reader)
        assertTrue(images.toList().isEmpty())
        assertTrue(reader.loadFootnoteImages(note, page, 0, version).isEmpty())
    }

    @Test
    fun `重排后新页继续命中脚注和站内链接且旧页请求失效`() = withFootnoteSession { fixture ->
        fixture.reader.setViewport(IntSize(360, 500), fixture.measurer)
        val oldPage = awaitCurrentPage(fixture.reader)
        val links = fixture.book.loadChapter(0).links
        val footnote = links.single { it.href?.endsWith("#fn") == true }
        val document = links.single { it.href?.endsWith("chapter1.xhtml#target") == true }
        val oldHit = hitFor(fixture.reader, oldPage, footnote)
        assertTrue(fixture.reader.isFootnoteHit(oldHit))
        fixture.reader.setViewport(IntSize(300, 440), fixture.measurer)
        val page = awaitCurrentPage(fixture.reader)
        assertTrue(page !== oldPage)
        assertNull(fixture.reader.resolveFootnoteFromHit(oldHit, oldPage, 0, fixture.reader.navigationVersion))
        val hit = hitFor(fixture.reader, page, footnote)
        assertTrue(fixture.reader.isFootnoteHit(hit))
        assertNull(fixture.reader.documentTargetFromHit(hit))
        assertEquals("真实脚注正文。", fixture.reader.resolveFootnoteFromHit(
            hit, page, 0, fixture.reader.navigationVersion,
        )?.footnote?.text)
        val target = assertNotNull(fixture.reader.documentTargetFromHit(hitFor(fixture.reader, page, document)))
        assertEquals(1, target.chapterIndex)
        assertEquals("target", target.fragment)
        assertFalse(fixture.reader.isFootnoteHit(hitFor(fixture.reader, page, document)))
    }

    @Test
    fun `图片解码取消及换章后迟到载荷均不返回`() = withEpubBook(Fixture.entries()) { book ->
        runBlocking {
            val started = CompletableDeferred<Unit>()
            val release = CountDownLatch(1)
            val resolver = createFontFamilyResolver()
            val fonts = BookFonts(loadFont = { null })
            val owner = Job(coroutineContext[Job])
            val reader = ReaderSession(book, { bytes ->
                started.complete(Unit)
                check(release.await(5, TimeUnit.SECONDS))
                Image.makeFromEncoded(bytes).toComposeImageBitmap()
            }, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + owner))
            try {
                reader.setViewport(IntSize(360, 500), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                val page = awaitCurrentPage(reader)
                val chapter = book.loadChapter(0)
                val link = chapter.links.single { it.href?.endsWith("#fn") == true }
                val resolved = assertNotNull(reader.resolveFootnoteFromHit(hitFor(reader, page, link), page, 0,
                    reader.navigationVersion))
                val footnote = assertNotNull(resolved.footnote)

                val cancelled = async { reader.loadFootnoteImages(footnote, page, 0, reader.navigationVersion) }
                withTimeout(5_000) { started.await() }
                cancelled.cancel()
                release.countDown()
                cancelled.join()
                assertTrue(cancelled.isCancelled)

                val staleStarted = CompletableDeferred<Unit>()
                val staleRelease = CountDownLatch(1)
                val staleOwner = Job(coroutineContext[Job])
                val staleFonts = BookFonts(loadFont = { null })
                val staleReader = ReaderSession(book, { bytes ->
                    staleStarted.complete(Unit)
                    check(staleRelease.await(5, TimeUnit.SECONDS))
                    Image.makeFromEncoded(bytes).toComposeImageBitmap()
                }, staleFonts, lazyOf(resolver), CoroutineScope(coroutineContext + staleOwner))
                try {
                    staleReader.setViewport(IntSize(360, 500), TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr))
                    val stalePage = awaitCurrentPage(staleReader)
                    val staleLink = book.loadChapter(0).links.single { it.href?.endsWith("#fn") == true }
                    val staleFootnote = assertNotNull(staleReader.resolveFootnoteFromHit(
                        hitFor(staleReader, stalePage, staleLink), stalePage, 0, staleReader.navigationVersion,
                    )?.footnote)
                    val request = async {
                        staleReader.loadFootnoteImages(staleFootnote, stalePage, 0, staleReader.navigationVersion)
                    }
                    withTimeout(5_000) { staleStarted.await() }
                    staleReader.jumpToChapter(1)
                    awaitNavigation(staleReader)
                    assertEquals(1, staleReader.currentChapterIndex)
                    staleRelease.countDown()
                    request.join()
                    assertTrue(request.isCancelled, "换章后不能发布旧注释图片")
                } finally {
                    staleRelease.countDown()
                    staleOwner.cancelAndJoin()
                    staleFonts.close()
                }
            } finally {
                release.countDown()
                owner.cancelAndJoin()
                fonts.close()
            }
        }
    }

    @Test
    fun `正文站内链接导航到 spine 目标并保留外链回退行为`() = withFootnoteSession { fixture ->
        fixture.reader.setViewport(IntSize(360, 500), fixture.measurer)
        val page = awaitCurrentPage(fixture.reader)
        val chapter = fixture.book.loadChapter(0)
        val internalLink = chapter.links.single { it.href?.endsWith("chapter1.xhtml#target") == true }
        val internalHit = hitFor(fixture.reader, page, internalLink)
        val target = assertNotNull(fixture.reader.documentTargetFromHit(internalHit))
        assertEquals(1, target.chapterIndex)
        assertEquals("OPS/chapter1.xhtml", target.path)
        assertEquals("target", target.fragment)

        val externalLink = chapter.links.single { it.href?.startsWith("https://") == true }
        val externalHit = hitFor(fixture.reader, page, externalLink)
        assertNull(fixture.reader.documentTargetFromHit(externalHit))
        val nonSpineLink = chapter.links.single { it.href?.endsWith("notes.xhtml#ordinary") == true }
        val nonSpineHit = hitFor(fixture.reader, page, nonSpineLink)
        assertNull(fixture.reader.documentTargetFromHit(nonSpineHit))

        val scope = CoroutineScope(currentCoroutineContext())
        val controller = ReaderFootnoteController(fixture.reader, PageTurn(fixture.reader, scope), scope)
        var menuOpened = false
        for (hit in listOf(externalHit, nonSpineHit)) {
            val point = hit.rect.center
            controller.tap(
                point,
                IntSize((point.x * 2).toInt().coerceAtLeast(1), (point.y * 2).toInt().coerceAtLeast(1)),
                Offset.Zero,
                1f,
                fullScreenNext = false,
                enabled = true,
                openMenu = { menuOpened = true },
            )
            assertTrue(menuOpened, "外链与非 spine 链接均应保留原点击热区行为")
            menuOpened = false
        }

        val noneZones = ReaderTapZones(List(9) { ReaderTapAction.None })
        val bodyHit = hitForText(fixture.reader, page, "正文文字")
        val bodyPoint = bodyHit.rect.center
        val navigationBeforeBodyTap = fixture.reader.navigationVersion
        controller.tap(
            bodyPoint,
            IntSize((bodyPoint.x * 2).toInt().coerceAtLeast(1), (bodyPoint.y * 2).toInt().coerceAtLeast(1)),
            Offset.Zero,
            1f,
            fullScreenNext = false,
            tapZones = noneZones,
            enabled = true,
            openMenu = { menuOpened = true },
        )
        assertFalse(menuOpened, "普通正文应由自定义无动作区域控制")
        assertEquals(navigationBeforeBodyTap, fixture.reader.navigationVersion)

        val footnoteHit = hitFor(fixture.reader, page, chapter.links.single { it.href?.endsWith("#fn") == true })
        val footnotePoint = footnoteHit.rect.center
        controller.tap(
            footnotePoint,
            IntSize((footnotePoint.x * 2).toInt().coerceAtLeast(1), (footnotePoint.y * 2).toInt().coerceAtLeast(1)),
            Offset.Zero,
            1f,
            fullScreenNext = false,
            tapZones = noneZones,
            enabled = true,
            openMenu = { menuOpened = true },
        )
        withTimeout(5_000) { while (controller.popup == null) delay(1) }
        assertEquals("真实脚注正文。", controller.popup?.resolved?.footnote?.text,
            "脚注命中应优先于自定义无动作区域")
        assertFalse(menuOpened)
        controller.dismiss()

        controller.tap(
            internalHit.rect.center,
            IntSize(360, 500),
            Offset.Zero,
            1f,
            fullScreenNext = false,
            tapZones = noneZones,
            enabled = true,
            openMenu = { menuOpened = true },
        )
        awaitNavigation(fixture.reader)
        assertFalse(menuOpened, "有效站内链接应优先于自定义无动作区域并导航")
        assertEquals(1, fixture.reader.currentChapterIndex)
        val expectedCfi = assertNotNull(ChapterCfiIndex(fixture.book.loadChapter(1)).cfiForFragment("target"))
        assertEquals(expectedCfi, fixture.reader.readingCfi, "导航应落到链接片段而不是目标章首")
        assertEquals(ReaderNavigationState.Idle, fixture.reader.navigationState)
        controller.dismiss()
    }

    private suspend fun awaitCurrentPage(reader: ReaderSession): ReaderPage = withTimeout(5_000) {
        while (reader.currentPage == null) delay(1)
        assertNotNull(reader.currentPage)
    }

    private suspend fun awaitNavigation(reader: ReaderSession) = withTimeout(5_000) {
        while (reader.navigationState is dev.composeepub.demo.navigation.ReaderNavigationState.Loading) delay(1)
    }

    private fun hitFor(reader: ReaderSession, page: ReaderPage, link: EpubLink): ReaderPageHit {
        for (line in page.lines) for (run in line.sourceRuns) {
            if (run.domPath.size < link.sourcePath.size ||
                run.domPath.take(link.sourcePath.size) != link.sourcePath) continue
            for (offset in run.layoutStart until run.layoutEnd) {
                val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (bounds.isEmpty) continue
                val hit = reader.hitTestCurrentPage(bounds.center) ?: continue
                if (hit.point.sourcePath.take(link.sourcePath.size) == link.sourcePath) return hit
            }
        }
        error("脚注引用没有出现在当前阅读页：${link.href}, ${page.sourceText}")
    }

    private fun hitForText(reader: ReaderSession, page: ReaderPage, value: String): ReaderPageHit {
        for (line in page.lines) for (run in line.sourceRuns) {
            val text = line.textLayout.layoutInput.text.text
            val start = text.substring(run.layoutStart, run.layoutEnd).indexOf(value)
            if (start < 0) continue
            for (offset in run.layoutStart + start until run.layoutStart + start + value.length) {
                val bounds = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin)
                if (bounds.isEmpty) continue
                return reader.hitTestCurrentPage(bounds.center) ?: continue
            }
        }
        error("正文文字没有出现在当前阅读页：$value")
    }

    private fun withFootnoteSession(
        marker: String = "[1]", entries: Map<String, ByteArray> = Fixture.entries(marker), test: suspend (Fixture) -> Unit,
    ) =
        withEpubBook(entries) { book ->
            runBlocking {
                val resolver = createFontFamilyResolver()
                val fonts = BookFonts(loadFont = { null })
                val job = Job(coroutineContext[Job])
                val reader = ReaderSession(book, ::decodeImage, fonts, lazyOf(resolver), CoroutineScope(coroutineContext + job))
                try {
                    test(Fixture(book, reader, TextMeasurer(resolver, Density(1f), LayoutDirection.Ltr)))
                } finally {
                    job.cancelAndJoin()
                    fonts.close()
                }
            }
        }

    private fun sameChapterEntries(): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>"
            .encodeToByteArray(),
        "OPS/book.opf" to ("<package xmlns:epub='http://www.idpf.org/2007/ops'><metadata><title>同章脚注</title></metadata>" +
            "<manifest><item id='c' href='chapter0.xhtml' media-type='application/xhtml+xml'/></manifest>" +
            "<spine><itemref idref='c'/></spine></package>").encodeToByteArray(),
        "OPS/chapter0.xhtml" to """
            <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
              <head><style>html,body,p,ol{margin:0;padding:0}.note{font-size:3vw}</style></head>
              <body><p>前<a epub:type="noteref" href="#note_1">[1]</a>后<a epub:type="noteref" href="#note_2">[2]</a></p>
                <ol><li id="note_1" class="note" epub:type="footnote">第一条</li>
                <li id="note_2" class="note" epub:type="footnote">第二条</li></ol></body>
            </html>
        """.trimIndent().encodeToByteArray(),
    )

    private class Fixture(
        val book: EpubBook,
        val reader: ReaderSession,
        val measurer: TextMeasurer,
    ) {
        companion object {
            fun entries(marker: String = "[1]"): Map<String, ByteArray> = mapOf(
                "mimetype" to "application/epub+zip".encodeToByteArray(),
                "META-INF/container.xml" to """
                    <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                      <rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                    </container>
                """.trimIndent().encodeToByteArray(),
                "OPS/book.opf" to """
                    <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                      <metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:title>脚注测试</dc:title></metadata>
                      <manifest>
                        <item id="c0" href="chapter0.xhtml" media-type="application/xhtml+xml"/>
                        <item id="c1" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
                        <item id="notes" href="notes.xhtml" media-type="application/xhtml+xml"/>
                        <item id="image" href="note.png" media-type="image/png"/>
                      </manifest>
                      <spine><itemref idref="c0"/><itemref idref="c1"/></spine>
                    </package>
                """.trimIndent().encodeToByteArray(),
                "OPS/chapter0.xhtml" to """
                    <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                      <head><style>html,body,p{margin:0;padding:0}p{font-size:16px;line-height:22px;text-align:left}</style></head>
                      <body><p>正文文字 <a epub:type="noteref" href="notes.xhtml#fn">$marker</a> 普通正文。
                        <a epub:type="noteref" href="notes.xhtml#en">[2]</a>
                        <a href="notes.xhtml#ordinary">普通链接</a>
                        <a href="chapter1.xhtml#target">站内链接</a>
                        <a href="https://example.org/book#outside">外部链接</a></p></body>
                    </html>
                """.trimIndent().encodeToByteArray(),
                "OPS/chapter1.xhtml" to "<html><body><p id=\"target\">换章后的正文。</p></body></html>".encodeToByteArray(),
                "OPS/notes.xhtml" to """
                    <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><body>
                      <aside id="fn" epub:type="footnote"><p>真实脚注正文。<img src="note.png"/></p></aside>
                      <aside id="en" epub:type="endnote"><p>真实尾注正文。</p></aside>
                      <p id="ordinary">普通目标，不是注释。</p>
                    </body></html>
                """.trimIndent().encodeToByteArray(),
                "OPS/note.png" to testPng(),
            )
        }
    }

    private companion object {
        fun decodeImage(bytes: ByteArray): ImageBitmap? = runCatching {
            Image.makeFromEncoded(bytes).toComposeImageBitmap()
        }.getOrNull()

        fun testPng(): ByteArray = ByteArrayOutputStream().also { output ->
            val image = BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB)
            image.setRGB(0, 0, 0xff3578c4.toInt())
            image.setRGB(1, 0, 0xff3578c4.toInt())
            image.setRGB(0, 1, 0xff3578c4.toInt())
            image.setRGB(1, 1, 0xff3578c4.toInt())
            check(ImageIO.write(image, "png", output))
        }.toByteArray()
    }
}
