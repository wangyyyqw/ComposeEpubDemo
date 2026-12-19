package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class CssAuthorParsingCancellationTest {
    @Test
    fun `长词法扫描在终止符前取消且原异常不被包装`() {
        val length = 4096
        val cases = listOf<Pair<String, (CssCursor) -> Any?>>(
            " ".repeat(length) + "x" to { it.skipSpace() },
            "a".repeat(length) + ";" to { it.readTo(";") },
            "a".repeat(length) + " " to { it.identifier() },
            "'" + "a".repeat(length) + "'" to { it.string() },
            "(" + "a".repeat(length) + ")" to { it.group('(', ')') },
            "(" + "a".repeat(length) + ")" to { it.urlArgument() },
            "pre/*" + "a".repeat(length) + "*/post" to { it.withoutComments() },
        )
        for ((source, read) in cases) {
            val error = CancellationException("词法中途取消")
            lateinit var cursor: CssCursor
            cursor = CssCursor(source) { if (cursor.position >= length / 2) throw error }
            var result: Any? = null
            assertSame(error, assertFails { result = read(cursor) })
            assertNull(result)
            assertEquals(length / 2, cursor.position)
            assertTrue(cursor.position < source.length - 1)
            assertEquals(read(CssCursor(source)), read(CssCursor(source) {}))
        }
    }

    @Test
    fun `去注释与转义保持字符串分组和未闭合游标语义`() {
        val terminated = CssCursor("a/*首*/b/**/c/*外/*内*/d") {}
        assertEquals("abcd", terminated.withoutComments())
        assertEquals(terminated.text.length, terminated.position)
        val unfinished = CssCursor("abc/*未闭合") {}
        assertEquals("abc", unfinished.withoutComments())
        assertEquals(3, unfinished.position)
        assertEquals("'/*保留*/'xy", CssCursor("'/*保留*/'x/**/y").withoutComments())
        assertEquals("😀后", CssCursor("\\1F600 后").identifier())
        assertEquals("前后", CssCursor("'前\\\r\n后'").string())
        assertEquals(listOf("a", "'b,c'", "f(x,y)", "", "z"), "a,'b,c',f(x,y),,z".cssSplit(",") {})
        assertNull(CssCursor("'坏\n值'").string())
        assertNull(CssCursor("(缺少结束").group('(', ')'))
        val words = "  甲\\ 乙 \t '丙 丁'  f([1 2], g(3 4)) \n #fff "
        assertEquals(listOf("甲\\ 乙", "'丙 丁'", "f([1 2], g(3 4))", "#fff"), words.cssWords())
        assertTrue(" \t \n ".cssWords().isEmpty())
    }

    @Test
    fun `真实EPUB准备结果请求顺序及完成对象不保留解析检查`() =
        withEpubBook(parsingEntries(richAuthorCss)) { book ->
            val chapter = book.loadChapter(0)
            val expectedRequests = mutableListOf<String>()
            val expected = prepareChapterStyles(chapter) { expectedRequests.add(it); book.readResource(it) }
            val requests = mutableListOf<String>()
            var finished = false
            val checkCancellation = { check(!finished) { "完成后的输出不得触发解析回调" } }
            val author = CssStyleSheets(loadResource = book::readResource).readAuthor(chapter.styleSheets, checkCancellation)
            val actual = prepareChapterStylesWithCancellation(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT,
                null, { requests.add(it); book.readResource(it) }, checkCancellation)
            val expectedAuthor = CssStyleSheets(loadResource = book::readResource).readAuthor(chapter.styleSheets)
            finished = true
            assertEquals(expected, actual)
            assertEquals(expectedRequests, requests)
            assertEquals(listOf("OPS/css/common.css", "OPS/css/common.css", "missing.css"), requests)
            assertEquals(authorSnapshot(expectedAuthor), authorSnapshot(author))
            assertEquals(listOf("书体", "书体"), actual.fontFaces.map { it.family })
            assertEquals("OPS/fonts/book.ttf", actual.fontFaces.first().firstBookSource(
                loadResource = { byteArrayOf(1) }, decode = { source, _ -> source.path }))
            val reader = CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.8f)
            assertEquals(prepareChapterStyles(chapter, readerStyle = reader, loadResource = book::readResource),
                prepareChapterStylesWithCancellation(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT,
                    reader, book::readResource) {})
        }

    @Test
    fun `正式入口在导入长注释中取消而不会读取下一资源`() {
        val length = 8192
        val css = "@import 'long.css'; @import 'later.css'; p { color: red }"
        withEpubBook(parsingEntries(css)) { book ->
            val chapter = book.loadChapter(0)
            val requests = mutableListOf<String>()
            val error = CancellationException("导入后的注释扫描取消")
            var imported = false
            var work = 0
            var result: StyledChapter? = null
            assertSame(error, assertFails {
                result = prepareChapterStylesWithCancellation(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT,
                    null, { path ->
                        requests.add(path)
                        imported = true
                        ("/*" + "x".repeat(length) + "*/ p { color: blue }").encodeToByteArray()
                    }) { if (imported && ++work >= length / 2) throw error }
            })
            assertNull(result)
            assertEquals(listOf("long.css"), requests)
            assertEquals(length / 2, work)
            assertEquals(prepareChapterStyles(chapter, loadResource = book::readResource),
                prepareChapterStylesWithCancellation(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT,
                    null, book::readResource) {})
        }
    }

    @Test
    fun `规则声明与函数选择器的解析取消后新实例重试等值`() {
        val count = 1024
        val values = listOf(
            (0 until count).joinToString("\n") { ".rule$it { color: red }" },
            "p {" + "color: red; color: blue !important;".repeat(count) + "}",
            "p:is(" + (0 until count).joinToString(",") { ".item$it:not([hidden])" } + ") { color: red }",
            "@font-face {font-family:书体;src:" + (0 until count).joinToString(",") { "url(f$it.ttf) format(truetype)" } + "}",
        )
        for (css in values) {
            val sheets = listOf(EpubStyleSheet("OPS/first.css", css), EpubStyleSheet("OPS/after.css", "@import 'after.css';"))
            var work = 0
            val expected = CssStyleSheets { null }.readAuthor(sheets) { work++ }
            for (limit in listOf(work / 4, work / 2, work * 3 / 4)) {
                var done = 0
                var result: CssAuthorStyles? = null
                val error = CancellationException("解析结构取消")
                assertSame(error, assertFails {
                    result = CssStyleSheets { null }.readAuthor(sheets) { if (++done >= limit) throw error }
                })
                assertNull(result)
                assertEquals(authorSnapshot(expected), authorSnapshot(CssStyleSheets { null }.readAuthor(sheets) {}))
            }
        }
    }

    @Test
    fun `导入尝试预算保留缺失超限空表与活动环语义`() {
        val requests = mutableListOf<String>()
        val source = "@import 'https://example.invalid/x'; @import 'main.css';" +
            (0 until 129).joinToString("") { "@import '$it.css';" }
        CssStyleSheets { path -> requests.add(path); null }.readAuthor(listOf(EpubStyleSheet("OPS/main.css", source))) {}
        assertEquals((0 until 128).map { "OPS/$it.css" }, requests)
        requests.clear()
        val tooLarge = ByteArray(2 * 1024 * 1024 + 1)
        CssStyleSheets { path ->
            requests.add(path)
            when (path) {
                "OPS/large.css" -> tooLarge
                "OPS/empty.css" -> byteArrayOf()
                else -> null
            }
        }.readAuthor(listOf(EpubStyleSheet("OPS/main.css",
            "@import 'large.css'; @import 'empty.css';" + (0 until 127).joinToString("") { "@import '$it.css';" }))) {}
        assertEquals(listOf("OPS/large.css", "OPS/empty.css") + (0 until 126).map { "OPS/$it.css" }, requests)
    }

    @Test
    fun `导入字节等限接受并累计到八MiB后停止请求`() {
        val limit = 2 * 1024 * 1024
        val suffix = "p { color: red }"
        val bytes = ("/*" + "x".repeat(limit - suffix.length - 4) + "*/" + suffix).encodeToByteArray()
        assertEquals(limit, bytes.size)
        val requests = mutableListOf<String>()
        val styles = CssStyleSheets { path -> requests.add(path); bytes }.readAuthor(listOf(EpubStyleSheet(
            "OPS/main.css", (0..4).joinToString("") { "@import '$it.css';" }))) {}
        assertEquals((0..3).map { "OPS/$it.css" }, requests)
        assertEquals(4, styles.rules.size)
        assertTrue(styles.rules.all { it.declarations.single().value == 0xFFFF0000u })
    }

    @Test
    fun `入口取消和资源异常保持原对象且没有部分结果`() {
        val sheets = listOf(EpubStyleSheet("OPS/main.css", "@import 'one.css'; @import 'two.css';"))
        val error = IllegalStateException("资源读取原始异常")
        val requests = mutableListOf<String>()
        assertSame(error, assertFails {
            CssStyleSheets { path -> requests.add(path); byteArrayOf() }.readAuthor(sheets) { throw error }
        })
        assertEquals(emptyList(), requests)
        var result: CssAuthorStyles? = null
        assertSame(error, assertFails {
            result = CssStyleSheets { path -> requests.add(path); throw error }.readAuthor(sheets) {}
        })
        assertNull(result)
        assertEquals(listOf("OPS/one.css"), requests)
        requests.clear()
        CssStyleSheets { path -> requests.add(path); byteArrayOf() }.readAuthor(sheets) {}
        assertEquals(listOf("OPS/one.css", "OPS/two.css"), requests)
    }
}

private fun authorSnapshot(author: CssAuthorStyles): List<Any?> {
    val parent = CssElementContext(EpubElement("body", emptyMap(), emptyList()))
    val contexts = listOf(
        CssElementContext(EpubElement("p", mapOf("id" to "main", "class" to "lead", "data-x" to "VALUE"), listOf(EpubText("正文"))), parent),
        CssElementContext(EpubElement("p", mapOf("hidden" to ""), emptyList()), parent),
        CssElementContext(EpubElement("span", emptyMap(), emptyList()), parent),
    )
    return listOf(author.fontFaces, author.rules.map { rule ->
        val selector = rule.selector
        listOf(rule.origin, rule.declarations, selector.combinators, selector.specificity, selector.source,
            selector.locallyScoped, contexts.map(selector::matches))
    })
}

private fun parsingEntries(css: String): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip",
    "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
    "OPS/book.opf" to "<package version='3.0'><manifest><item id='chapter' href='chapter.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='chapter'/></spine></package>",
    "OPS/chapter.xhtml" to "<html xmlns='http://www.w3.org/1999/xhtml'><head><link rel='stylesheet' href='css/main.css'/><style>p::after { content:'尾' }</style></head><body><p id='main' class='lead' data-x='VALUE' style='text-indent:1em'>前😀后</p><p hidden=''>隐藏</p></body></html>",
    "OPS/css/main.css" to css,
    "OPS/css/common.css" to "@import 'main.css'; @font-face { font-family:'书体'; src:local('本机'),url('../fonts/book.ttf') format('truetype'); font-weight:400 700 } p { color: blue }",
).mapValues { (_, value) -> value.encodeToByteArray() }

private val richAuthorCss = "\uFEFF" + """
    @import 'common.css' screen;
    @import 'common.css';
    @import 'missing.css';
    @import 'print.css' print;
    /* 分隔符 ; { } */
    p:is(.lead,:unsupported):not([hidden]):where(p)[data-x='value' i] { color:red !important; font-weight:600 }
    @media screen { p::before { content:'前' attr(data-x) } @media screen { p { line-height:1.6 } } }
    @media print { p { display:none !important } }
""".trimIndent()
