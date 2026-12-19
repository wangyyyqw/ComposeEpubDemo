package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 真实 EPUB 样式准备；阈值来自输入规模或同输入工作量，不依赖计时和私有检查常数。 */
class StyleChapterCancellationTest {
    @Test
    fun `公开调用形状与作者阅读模式原文CFI严格等值且完成后不持回调`() =
        withEpubBook(styleEntries(richBody, richCss)) { book ->
            val chapter = book.loadChapter(0)
            val loader: (String) -> ByteArray? = book::readResource
            assertPublicCalls(chapter, loader)
            for (reader in listOf(null, CssReaderStyle(fontSize = 20f, paragraphSpacing = 6f))) {
                val expected = prepareChapterStyles(chapter, readerStyle = reader, loadResource = loader)
                val before = styleSnapshot(chapter, expected)
                var finished = false
                var work = 0
                val actual = prepare(chapter, reader, loader) {
                    check(!finished) { "完成后的样式、原文坐标和字体描述符不得持有准备回调" }
                    work++
                }
                finished = true
                val preparedWork = work
                assertTrue(work > 0)
                assertEquals(before, styleSnapshot(chapter, actual))
                assertEquals(listOf("书内字体"), actual.fontFaces.map { it.family })
                assertEquals("OPS/fonts/face.ttf", actual.fontFaces.single().firstBookSource(
                    loadResource = { byteArrayOf(1) },
                ) { source, _ -> source.path })
                assertEquals(preparedWork, work)
            }
        }

    @Test
    fun `规则密集的小树在构建候选索引时取消且原异常同对象`() {
        val rules = 4096
        val css = (0 until rules).joinToString("\n") { ".unmatched$it { color: red }" }
        withEpubBook(styleEntries("<p>前😀后</p>", css)) { book ->
            val chapter = book.loadChapter(0)
            val loader: (String) -> ByteArray? = book::readResource
            val expected = prepareChapterStyles(chapter, loadResource = loader)
            var parsingWork = 0
            CssStyleSheets(loadResource = loader).readAuthor(chapter.styleSheets) { parsingWork++ }
            for (error in listOf(CancellationException("规则取消"), IllegalArgumentException("原始异常"))) {
                cancelAndRetry(chapter, null, loader, expected, listOf(parsingWork + rules / 2), error)
            }
        }
    }

    @Test
    fun 大量同类候选在匹配中取消后可重试() {
        val rules = 2048
        val css = (0 until rules).joinToString("\n") { ".match { text-indent: ${it}px }" }
        withEpubBook(styleEntries("<p class='match'>正文</p>", css)) { book ->
            val chapter = book.loadChapter(0)
            val loader: (String) -> ByteArray? = book::readResource
            val expected = prepareChapterStyles(chapter, loadResource = loader)
            val work = measuredWork(chapter, null, loader)
            cancelAndRetry(chapter, null, loader, expected, listOf(work - rules / 2))
        }
    }

    @Test
    fun `原始文本child计数映射与隐藏槽取消后重试不改原文`() {
        val units = 8192
        val body = "<p id='raw'>" + "A<![CDATA[ ]]><!--原始槽-->".repeat(units) + "</p>" +
            (0 until 128).joinToString("") { " 文<span hidden=''>隐藏$it</span><b>可见$it</b>" }
        withEpubBook(styleEntries(body, "p + span { color: red } b:nth-child(2n) { font-weight: 700 }")) { book ->
            val chapter = book.loadChapter(0)
            val rawCount = chapter.root.element("body").element("p").children.size
            assertTrue(rawCount >= units, "夹具必须保留大量真实文本节点，不能先合并成单节点")
            val expected = prepareChapterStyles(chapter, loadResource = book::readResource)
            val completeWork = measuredWork(chapter, null, book::readResource)
            cancelAndRetry(chapter, null, book::readResource, expected,
                listOf(rawCount / 2, completeWork / 2, completeWork * 3 / 4))
        }
    }

    @Test
    fun `长保留换行文本在阅读后段InlineFlow字符扫描中取消`() {
        val text = "A😀".repeat(4096) + "\n尾"
        withEpubBook(styleEntries("<p style='white-space:pre-wrap'>$text</p>")) { book ->
            val chapter = book.loadChapter(0)
            val reader = CssReaderStyle(fontSize = 20f, paragraphSpacing = 8f)
            val authorWork = measuredWork(chapter, null, book::readResource)
            val readerWork = measuredWork(chapter, reader, book::readResource)
            val limit = authorWork + text.length / 2
            assertTrue(limit < readerWork, "阅读后段必须真实进入长文本换行扫描")
            val expected = prepareChapterStyles(chapter, readerStyle = reader, loadResource = book::readResource)
            cancelAndRetry(chapter, reader, book::readResource, expected, listOf(limit))
        }
    }

    @Test
    fun `阅读树与行高末段以及生成内容取消后完整等值`() {
        val units = 512
        val body = "<p data-name='生成'>" + (0 until units).joinToString("") {
            "<span> A<em style='line-height:1.2'>😀$it</em></span><rt>注音</rt>"
        } + "</p>"
        val css = "p::before { content:" + "attr(data-name) ' ' ".repeat(units) + "}"
        withEpubBook(styleEntries(body, css)) { book ->
            val chapter = book.loadChapter(0)
            val reader = CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.8f)
            val expected = prepareChapterStyles(chapter, readerStyle = reader, loadResource = book::readResource)
            val authorWork = measuredWork(chapter, null, book::readResource)
            val readerWork = measuredWork(chapter, reader, book::readResource)
            assertTrue(readerWork > authorWork + units)
            cancelAndRetry(chapter, reader, book::readResource, expected,
                listOf(authorWork / 2, authorWork + units / 2, readerWork - units / 2))
        }
    }

    @Test
    fun `导入资源异常原样传播且重试保留media字体和请求顺序`() =
        withEpubBook(styleEntries(richBody, richCss)) { book ->
            val chapter = book.loadChapter(0)
            val expected = prepareChapterStyles(chapter, loadResource = book::readResource)
            val requests = mutableListOf<String>()
            val error = IllegalStateException("资源读取原始异常")
            var result: StyledChapter? = null
            assertSame(error, assertFails {
                result = prepare(chapter, null, { path -> requests.add(path); throw error }) {}
            })
            assertNull(result)
            assertEquals(listOf("OPS/css/theme.css"), requests)
            requests.clear()
            val actual = prepare(chapter, null, { path -> requests.add(path); book.readResource(path) }) {}
            assertEquals(expected, actual)
            assertEquals(listOf("OPS/css/theme.css", "css/missing.css"), requests)
        }
}

private fun assertPublicCalls(chapter: EpubChapter, loader: (String) -> ByteArray?) {
    val authored = prepareChapterStyles(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, null, loader)
    assertEquals(authored, prepareChapterStyles(chapter) { loader(it) })
    assertEquals(authored.root, styleChapter(chapter, loader))
    assertEquals(authored.root, styleChapter(chapter) { loader(it) })
    assertEquals(authored.root, styleChapter(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, loader))
    assertEquals(authored.root, styleChapter(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT) { loader(it) })
    assertEquals(prepareChapterStyles(chapter).root, styleChapter(chapter))
    val reader = CssReaderStyle(fontSize = 20f)
    val reading = prepareChapterStyles(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, reader, loader)
    assertEquals(reading.root, styleChapter(chapter, reader, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, loader))
    assertEquals(reading.root, styleChapter(chapter, reader) { loader(it) })
}

private fun measuredWork(chapter: EpubChapter, reader: CssReaderStyle?, loader: (String) -> ByteArray?): Int {
    var work = 0
    prepare(chapter, reader, loader) { work++ }
    return work
}

private fun cancelAndRetry(
    chapter: EpubChapter, reader: CssReaderStyle?, loader: (String) -> ByteArray?, expected: StyledChapter,
    limits: List<Int>, error: Throwable = CancellationException("样式取消"),
) {
    val before = styleSnapshot(chapter, expected)
    val original = chapter.root
    for (limit in limits.distinct()) {
        var work = 0
        var result: StyledChapter? = null
        assertSame(error, assertFails {
            result = prepare(chapter, reader, loader) { if (++work >= limit) throw error }
        })
        assertNull(result, "取消不得返回半棵样式树")
        assertSame(original, chapter.root)
        assertEquals(before, styleSnapshot(chapter, expected), "旧完成对象不得被局部取消修改")
        assertEquals(before, styleSnapshot(chapter, prepare(chapter, reader, loader) {}))
    }
}

private fun prepare(
    chapter: EpubChapter, reader: CssReaderStyle?, loader: (String) -> ByteArray?, checkCancellation: () -> Unit,
): StyledChapter = prepareChapterStylesWithCancellation(
    chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, reader, loader, checkCancellation,
)

private fun styleSnapshot(chapter: EpubChapter, styled: StyledChapter): List<Any?> {
    val coordinates = ChapterTextCoordinates(chapter, styled.root)
    val cfi = ChapterCfiIndex(chapter)
    val texts = mutableListOf<Pair<List<Int>, EpubText>>()
    fun visit(node: EpubNode, path: List<Int>) {
        when (node) {
            is EpubText -> texts.add(path to node)
            is EpubElement -> node.children.forEachIndexed { index, child -> visit(child, path + index) }
        }
    }
    visit(chapter.root, emptyList())
    // 树本身完整比较；大夹具的坐标抽查首/中/尾，避免快照查询变成二次复杂度。
    val sampled = if (texts.size <= 128) texts else texts.take(8) + texts.drop(texts.size / 2).take(8) + texts.takeLast(8)
    val sources = sampled.flatMap { (path, node) ->
        listOf(0, node.text.length / 2, node.text.length).distinct().map { offset ->
            val point = cfi.pointAt(path, offset)
            listOf(point, point?.let { cfi.resolve(it) }, point?.let(coordinates::ratioForCfi))
        }
    }
    return listOf(styled, chapter.root, chapter.links, coordinates.text, coordinates.estimatedBytes, sources,
        (0..10).map { coordinates.cfiForRatio(it / 10.0) })
}

private fun EpubElement.element(tag: String): EpubElement = children.filterIsInstance<EpubElement>().first { it.tag == tag }

private fun styleEntries(body: String, css: String = ""): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip",
    "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
    "OPS/book.opf" to """
        <package version="3.0"><manifest>
          <item id="chapter" href="chapter.xhtml" media-type="application/xhtml+xml"/>
        </manifest><spine><itemref idref="chapter"/></spine></package>
    """.trimIndent(),
    "OPS/chapter.xhtml" to """
        <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
          <head><style><![CDATA[$css]]></style></head><body>$body</body>
        </html>
    """.trimIndent(),
    "OPS/css/theme.css" to "@import '../chapter.xhtml' print; p { font-weight:600 }",
).mapValues { (_, text) -> text.encodeToByteArray() }

private val richCss = """
    @import 'css/theme.css' screen;
    @import 'css/missing.css';
    @import 'css/print.css' print;
    @font-face { font-family:'书内字体'; src:url(fonts/face.ttf) format(truetype); font-weight:400 700 }
    body { color:#234; font-size:18px; line-height:1.4 }
    p { font-family:'书内字体',serif; margin-block:1em; border-inline-start:1px solid red }
    p::before { content:'前' attr(data-name) }
    p::after { content:'后'; line-height:1.2 }
    #main { color:blue !important }
    .hidden { display:none }
    .hidden + p { text-indent:1em }
    @media print { p { display:none !important } }
""".trimIndent()

private val richBody = """
    <p id="main" data-name="生成" style="color:red; line-height:1.5"> A😀 <em>B</em> C</p>
    文<span class="hidden">隐藏<b>槽</b></span><p>正文</p>
    <p dir="rtl">العربية אבג</p><p style="white-space:pre-wrap"> D&#10;E </p>
    <ruby>基文<rt style="display:block">注音</rt><rp>括号</rp></ruby>
    <table><tr><td>表格</td><td><img src="image.png"/></td></tr></table>
    <a epub:type="noteref" href="#note">1</a><aside id="note" epub:type="footnote">脚注</aside>
""".trimIndent()
