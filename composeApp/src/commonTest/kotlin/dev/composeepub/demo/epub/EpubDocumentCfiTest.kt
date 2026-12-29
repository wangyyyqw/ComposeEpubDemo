package dev.composeepub.demo.epub

import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class EpubDocumentCfiTest {
    @Test
    fun `章节计数器按Flutter生成顺序求值并保留扁平counters格式`() {
        val markup = """<html><head><style>
            .card { counter-reset: row; }
            .row { counter-increment: row; }
            .row::before { content: counter(row) ":"; }
            .alpha { counter-reset: a 27; }
            .alpha::before { content: counter(a, upper-alpha) "/" counter(a, lower-latin); }
            .outer { counter-reset: n 4; }
            .outer::before { content: counters(n, ".") ":"; }
            .inner { counter-reset: n 7; counter-increment: n 2; }
            .inner::before { content: counters(n, ".") "/" counter(n, upper-roman); }
            .pseudo::before { counter-reset: x 3; counter-increment: x 2; content: counter(x); }
            .zero::before { content: counter(missing, decimal-leading-zero); }
            .set::before { counter-set: m 2; content: counter(m); }
            .url::before { content: counter(row) url(image.png); }
            </style></head><body><div class="card"><p class="row">甲</p><p class="row">乙</p></div><div class="outer"><div class="inner">内</div></div><p class="pseudo">伪</p><p class="alpha">字母</p><p class="zero">零</p><p class="set">设</p><p class="url">图</p></body></html>"""
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            fun findAll(className: String): List<StyledElement> {
                val matches = mutableListOf<StyledElement>()
                fun visit(node: StyledElement): StyledElement? {
                    if (node.attributes["class"]?.split(' ')?.contains(className) == true) matches += node
                    node.children.filterIsInstance<StyledElement>().forEach(::visit)
                    return null
                }
                visit(styled)
                return matches
            }
            fun find(className: String) = findAll(className).firstOrNull()
            fun before(node: StyledElement): String? = node.children
                ?.filterIsInstance<StyledElement>()
                ?.firstOrNull { it.source == StyledElementSource.Before }
                ?.children?.filterIsInstance<StyledText>()
                ?.joinToString("") { it.text }

            assertEquals(listOf("1:", "2:"), findAll("row").map { before(it) })
            assertEquals("4:", find("outer")?.let(::before))
            assertEquals("9/IX", find("inner")?.let(::before))
            assertEquals("5", find("pseudo")?.let(::before))
            assertEquals("AA/aa", find("alpha")?.let(::before))
            assertEquals("00", find("zero")?.let(::before))
            assertEquals("0", find("set")?.let(::before))
            assertNull(find("url")?.let(::before))
            assertEquals("甲乙内伪字母零设图", ChapterTextCoordinates(chapter, styled).text)
            assertEquals(null, find("row")?.children?.filterIsInstance<StyledElement>()
                ?.firstOrNull { it.source == StyledElementSource.Before }?.sourcePath)
        }
    }

    @Test
    fun `缺省文档结构按真实head和body生成CFI且保留ID与UTF16节点`() {
        for (markup in listOf(
            "<p id='p'>前😀后</p>",
            "<html><body><p id='p'>前😀后</p></body></html>",
            "<html><head id='meta'><title>章名</title></head><body><p id='p'>前😀后</p></body></html>",
            "<?xml version='1.0'?><!--前导--><!DOCTYPE html><HtMl><BoDy><P id='p'>前😀后</P></BoDy></HtMl>",
        )) withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(listOf("head", "body"), chapter.root.children.filterIsInstance<EpubElement>().map { it.tag }, markup)
            val index = ChapterCfiIndex(chapter)
            val path = chapter.resolveFragment("p") + 0
            val point = assertNotNull(index.pointAt(path, 3))
            assertEquals("epubcfi(/6/2!/4/2[p]/1:3)", point, markup)
            assertEquals(path, index.resolve(point)?.sourcePath)
            assertEquals(3, index.resolve(point)?.offset)
            val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
            assertEquals("前😀后", coordinates.text)
            assertEquals(1, index.resolve(assertNotNull(coordinates.cfiForRatio(.5)))?.offset)
            assertEquals(1.0, coordinates.ratioForCfi(assertNotNull(coordinates.cfiForRatio(1.0))))
            if ("meta" in markup) assertEquals(listOf(0), chapter.resolveFragment("meta"))
        }
    }

    @Test
    fun `命名空间变体按冻结type识别而非任意前缀和类名推断`() {
        withEpubBook(documentEntries("""<html xmlns:epub="http://www.idpf.org/2007/ops" xmlns:epubs="http://www.idpf.org/2007/ops"><body>
            <p><a epubs:type="noteref" href="#alias">[1]</a><a role="doc-noteref" href="#aria">[2]</a><a epubs:type="rearnote" href="#ordinary">[3]</a></p>
            <p id="alias" epubs:type="footnote">别名前缀注文</p><p id="aria" role="doc-footnote">ARIA注文</p>
            <p epub:type="rearnote">标准尾注</p><p id="ordinary">普通目标</p><aside epubs:type="footnote">未引用的别名前缀内容</aside>
            </body></html>""")) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(listOf(EpubLinkKind.Footnote, EpubLinkKind.Footnote, EpubLinkKind.Link), chapter.links.map { it.kind })
            assertEquals("[1][2][3]普通目标未引用的别名前缀内容", ChapterTextCoordinates(chapter, styleChapter(chapter)).text)
            for (link in chapter.links.take(2)) assertNotNull(book.resolveLink(chapter, link.sourcePath)?.footnote)
            assertNull(book.resolveLink(chapter, chapter.links.last().sourcePath)?.footnote)
        }
    }

    @Test
    fun `图片标记前后空白保留各自原文与折叠别名`() {
        withEpubBook(documentEntries("<p id='p'>A<span id='space'> </span> <img id='icon' src='icon.png'/> B😀</p>")) { book ->
            val chapter = book.loadChapter(0)
            val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
            val cfi = ChapterCfiIndex(chapter)
            assertEquals("A \uFFFC B😀", coordinates.text)
            val paragraph = chapter.resolveFragment("p")
            for ((path, offset, canonical) in listOf(
                Triple(chapter.resolveFragment("space") + 0, 0, 1),
                Triple(paragraph + 2, 0, 1),
                Triple(paragraph + 4, 0, 3),
            )) {
                assertEquals(canonical.toDouble() / coordinates.text.length,
                    coordinates.ratioForCfi(assertNotNull(cfi.pointAt(path, offset))))
            }
            assertEquals(2.0 / coordinates.text.length,
                coordinates.ratioForCfi(assertNotNull(cfi.pointAt(chapter.resolveFragment("icon")))))
        }
    }

    @Test
    fun `空原子盒两侧空白各自占原文坐标且保留跨DOM别名和代理对`() {
        withEpubBook(documentEntries("<p id='p'>前😀 <span style='display:inline-block' id='icon'></span> 后<span> </span> <em id='tail'> \t尾</em></p>")) { book ->
            val chapter = book.loadChapter(0)
            val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
            val cfi = ChapterCfiIndex(chapter)
            assertEquals("前😀  后 尾", coordinates.text)
            val paragraph = chapter.resolveFragment("p")
            for ((path, offset, canonical) in listOf(
                Triple(paragraph + 0, 3, 3),
                Triple(paragraph + 2, 0, 4),
                Triple(chapter.resolveFragment("tail") + 0, 1, 6),
            )) {
                val point = assertNotNull(cfi.pointAt(path, offset))
                assertEquals(canonical.toDouble() / coordinates.text.length, coordinates.ratioForCfi(point))
            }
            assertEquals(1, cfi.resolve(assertNotNull(coordinates.cfiForRatio(2.0 / coordinates.text.length)))?.offset)
            assertEquals(1.0, coordinates.ratioForCfi(assertNotNull(coordinates.cfiForRatio(1.0))))
        }
    }

    @Test
    fun 多看回链与行内注释目标只隐藏最近的定义容器() {
        val markup = """<html><body><section>
            <p id="first">开头</p>
            <p id="linked">注一<span><i xml:id="n1">目标</i></span></p>
            <div id="second">正文<blockquote id="back">注二<span><a class="x DUOKAN-footnote-back">返回</a></span></blockquote></div>
            <aside id="fn-8">注三</aside>
            <p id="last">结尾<span class="duokan-footnote-item">引用</span></p>
            </section></body></html>"""
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val link = EpubLink(chapter.resolveFragment("first"), "#n1", "1", EpubLinkKind.Footnote)
            val hidden = ChapterDocumentIndex(chapter, {}, listOf(link)).hidden
            assertEquals(setOf("linked", "back", "fn-8").mapTo(mutableSetOf(), chapter::resolveFragment), hidden)
        }
    }

    @Test
    fun 定义内误标为注号的回链保留引用段落和目标位置() {
        val body = """<p>开头<sup><a id="a" epub:type="noteref" href="#first">[1]</a></sup></p>
            <p>中间</p><p>结尾<sup><a id="b" role="doc-noteref" href="#last">[2]</a></sup></p>
            <section epub:type="footnotes">
              <aside id="first" epub:type="footnote"><p><a epub:type="noteref" href="#a">[1]</a>前注</p></aside>
              <aside id="last" epub:type="footnote"><p><a role="doc-noteref" href="chapter.xhtml#b">[2]</a>后注</p></aside>
            </section>"""
        withEpubBook(linkCancellationBookEntries(body)) { book ->
            val chapter = book.loadChapter(0)
            val text = ChapterTextCoordinates(chapter, styleChapter(chapter)).text
            assertEquals("开头[1]中间结尾[2]", text.trim())
            val links = chapter.links
            for ((index, note) in listOf("前注", "后注").withIndex()) {
                val reference = links[index]
                val back = links[index + 2]
                assertEquals(EpubLinkKind.Footnote, reference.kind)
                assertEquals(note, book.resolveLink(chapter, reference.sourcePath)?.footnote?.text)
                assertEquals(EpubLinkKind.Backlink, back.kind)
                val target = assertNotNull(book.resolveLink(chapter, back.sourcePath))
                assertNull(target.footnote)
                assertNotNull(target.destination?.cfi)
            }
        }
    }

    @Test
    fun 注释定义先于正文时区分回链和指向另一条注文的链接() {
        val body = """<aside id="one" epub:type="footnote">
              <a epub:type="noteref" href="#ref">[1]</a>参见<a epub:type="noteref" href="#two">[2]</a>
            </aside>
            <aside id="two" epub:type="footnote">第二条</aside>
            <p>正文<a id="ref" epub:type="noteref" href="#one">[1]</a></p>"""
        withEpubBook(linkCancellationBookEntries(body)) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(EpubLinkKind.Backlink, chapter.links.first().kind)
            val nested = chapter.links.single { it.href == "#two" }
            assertEquals(EpubLinkKind.Footnote, nested.kind)
            assertEquals("第二条", book.resolveLink(chapter, nested.sourcePath)?.footnote?.text)
            assertEquals("正文[1]", ChapterTextCoordinates(chapter, styleChapter(chapter)).text.trim())
        }
    }

    @Test
    fun `脚注定义内带摘录title的回链不隐藏正文段`() {
        val markup = """<html xmlns:epub="http://www.idpf.org/2007/ops"><body>
            <p class="fw">首段<sup><a class="duokan-footnote" href="#notef1" id="note1" title="注文摘录">图标</a></sup>继续。</p>
            <p id="second">从莱顿回来后不久，恩师推荐我到亚伯拉罕·潘耐尔船长手下当外科医生。</p>
            <p id="third">可是，两年之后恩师过世，我没有几个朋友。</p>
            <aside id="notes-container" epub:type="footnote"><ol class="duokan-footnote-content">
              <li class="duokan-footnote-item" id="notef1"><a href="#note1" title="从莱顿回来后不久，恩师推荐我到亚伯拉罕·潘耐尔船长手下当外科医生。">注文正文不应进入可见正文</a></li>
            </ol></aside>
            </body></html>"""
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val links = readEpubLinks(chapter) {}
            val definitionLink = links.single { it.href == "#note1" }
            assertEquals(EpubLinkKind.Backlink, definitionLink.kind)
            assertNull(definitionLink.inlineNote)
            assertEquals(EpubLinkKind.Footnote, links.single { it.href == "#notef1" }.kind)
            val hidden = ChapterDocumentIndex(chapter, checkCancellation = {}).hidden
            assertEquals(setOf(chapter.resolveFragment("notes-container")), hidden)
            val styled = styleChapter(chapter)
            fun find(node: StyledElement, id: String): StyledElement? =
                if (node.attributes["id"] == id) node else node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { find(it, id) }
            assertEquals(CssDisplay.Block, find(styled, "second")?.style?.display)
            assertEquals(CssDisplay.Block, find(styled, "third")?.style?.display)
            val text = ChapterTextCoordinates(chapter, styled).text
            assertTrue("从莱顿回来后不久" in text)
            assertTrue("可是，两年之后" in text)
            assertFalse("注文正文不应进入可见正文" in text)
        }
    }

    @Test
    fun `脚注定义对作者与阅读样式都隐藏而正式链接仍读取完整注文`() {
        val markup = """<html xmlns:epub="http://www.idpf.org/2007/ops"><body>
            <p id="p">正文😀<a href="#fn2">[2]</a><a href="#ordinary">〔23〕</a><a title="标题注文">[8]</a></p>
            <aside id="fn-epub" epub:type="footnote"><p>标准注文</p><a epub:type="backlink" href="#p">返回</a></aside>
            <aside id="fn-dpub" role="doc-footnote"><p>ARIA注文</p></aside>
            <section epub:type="endnotes"><p epub:type="rearnote">尾注</p></section>
            <ol class="reeden-footnote-content duokan-footnote-content"><li class="reeden-footnote-item duokan-footnote-item">组合注文</li></ol>
            <p id="fn2">旧式注文😀</p><p id="ordinary">普通目标</p><p id="note9">未引用正文</p>
            </body></html>"""
        withEpubBook(documentEntries(markup)) { book ->
            val chapter = book.loadChapter(0)
            val original = chapter.root
            for (reader in listOf(null, CssReaderStyle(fontSize = 18f))) {
                val styled = if (reader == null) styleChapter(chapter) else styleChapter(chapter, reader)
                assertEquals("正文😀[2]〔23〕[8]普通目标未引用正文", ChapterTextCoordinates(chapter, styled).text)
                fun find(node: StyledElement, id: String): StyledElement? =
                    if (node.attributes["id"] == id) node else node.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { find(it, id) }
                assertEquals(CssDisplay.None, find(styled, "fn2")?.style?.display)
                assertEquals(CssDisplay.None, find(styled, "fn-epub")?.style?.display)
            }
            val note = chapter.links.single { it.href == "#fn2" }
            assertEquals(EpubLinkKind.Footnote, note.kind)
            val resolved = assertNotNull(book.resolveLink(chapter, note.sourcePath))
            assertEquals("旧式注文😀", resolved.footnote?.text)
            assertEquals(chapter.resolveFragment("fn2"), resolved.footnote?.definitionPath)
            assertEquals(chapter.resolveFragment("fn2"), ChapterCfiIndex(chapter).resolve(assertNotNull(resolved.destination?.cfi))?.sourcePath)
            val ordinary = chapter.links.single { it.href == "#ordinary" }
            assertNull(book.resolveLink(chapter, ordinary.sourcePath)?.footnote)
            val title = chapter.links.single { it.label == "[8]" }
            assertEquals("标题注文", book.resolveLink(chapter, title.sourcePath)?.footnote?.text)
            assertSame(original, chapter.root)
        }
    }
}

internal fun documentEntries(markup: String): Map<String, ByteArray> = mapOf(
    "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
    "OPS/book.opf" to "<package><metadata/><manifest><item id='ch' href='chapter.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='ch'/></spine></package>",
    "OPS/chapter.xhtml" to markup,
).mapValues { it.value.encodeToByteArray() }
