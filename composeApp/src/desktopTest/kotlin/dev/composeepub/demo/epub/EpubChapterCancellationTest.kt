package dev.composeepub.demo.epub

import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.position.ChapterCfiIndex
import kotlinx.coroutines.CancellationException
import okio.Buffer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 真实 EPUB 与 parser/helper 共同验证准备阶段，不用计时或固定私有检查总数。 */
class EpubChapterCancellationTest {
    @Test
    fun `旧公开入口与调用期回调保留XML修复HTML及SVG原文CFI`() {
        val cases = listOf(
            "application/xhtml+xml" to richChapter.encodeToByteArray(),
            "application/xhtml+xml" to richChapter.utf16Le(),
            "application/xhtml+xml" to "<html><body><p id='first'>前 &amp; <p>后😀</body></html>".encodeToByteArray(),
            "text/html" to "<html><body><p id='first'>前 &amp; <p>后😀</body></html>".encodeToByteArray(),
            "image/svg+xml" to "<svg xmlns='http://www.w3.org/2000/svg'><linearGradient id='first'/><text>前😀</text></svg>".encodeToByteArray(),
        )
        for ((mediaType, bytes) in cases) withEpubBook(chapterEntries(bytes, mediaType)) { book ->
            val expected = chapterSnapshot(book.loadChapter(0))
            var finished = false
            var work = 0
            val actual = book.loadChapterWithCancellation(0) {
                check(!finished) { "完成后的 DOM、CFI 和 lazy links 不得保留准备回调" }
                work++
            }
            finished = true
            assertTrue(work > 0)
            assertEquals(expected, chapterSnapshot(actual))
            assertTrue(actual.resolveFragment("first").isNotEmpty())
            assertEquals("html", actual.root.tag)
        }
        withEpubBook(chapterEntries(richChapter.encodeToByteArray())) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(listOf("OPS/base.css", "OPS/chapter.xhtml", "OPS/last.css"), chapter.styleSheets.map { it.path })
            assertEquals(listOf(EpubText("前 😀&"), EpubText("  <原>"), EpubText(" 尾\n \r")),
                chapter.root.child("body").child("p").children.filterIsInstance<EpubText>())
            assertEquals("linearGradient", (chapter.root.child("body").child("svg").children.single() as EpubElement).tag)
        }
    }

    @Test
    fun `XML与HTML节点监听中途取消后关闭并可重用parser`() {
        val repetitions = 2048
        val markup = "<html><body>" + "<p data-x='v'>前😀</p>".repeat(repetitions) + "</body></html>"
        for (parser in listOf(Parser.xmlParser(), Parser.htmlParser())) {
            val expected = parser.parseEpubMarkup(markup, "chapter.xhtml").outerHtml()
            for (error in listOf(CancellationException("节点取消"), IllegalStateException("原始异常"))) {
                var work = 0
                val actual = assertFails {
                    parser.parseEpubMarkup(markup, "chapter.xhtml") {
                        if (++work >= repetitions / 2) throw error
                    }
                }
                assertSame(error, actual)
                assertTrue(parser.getTreeBuilder().reader.isClosed())
                val stoppedAt = work
                parser.parseInput("<html><body>复用</body></html>", "")
                assertEquals(stoppedAt, work, "异常清理必须注销旧监听器")
                assertEquals(expected, parser.parseEpubMarkup(markup, "chapter.xhtml").outerHtml())
                assertTrue(parser.getTreeBuilder().reader.isClosed(), "成功后的重复清理也必须安全")
            }
        }
    }

    @Test
    fun `显式闭树验证在被过滤的原始注释节点中也可取消`() {
        val repetitions = 2048
        val markup = "<html><body>" + "<!--保留原始遍历-->".repeat(repetitions) + "<p>文</p></body></html>"
        val root = Parser.xmlParser().setTrackPosition(true).parseEpubMarkup(markup, "chapter.xhtml").children().single()
        val before = root.outerHtml()
        var completeWork = 0
        assertTrue(root.isExplicitlyClosedTree(markup) { completeWork++ })
        assertTrue(completeWork > repetitions, "不能先过滤非元素再检查")
        var work = 0
        val error = CancellationException("闭树取消")
        assertSame(error, assertFails {
            root.isExplicitlyClosedTree(markup) { if (++work >= repetitions / 2) throw error }
        })
        assertEquals(before, root.outerHtml())
        assertTrue(root.isExplicitlyClosedTree(markup) {})
        val loose = "<html><body><p>未闭合</body></html>"
        val repaired = Parser.xmlParser().setTrackPosition(true).parseEpubMarkup(loose, "chapter.xhtml").children().single()
        assertFalse(repaired.isExplicitlyClosedTree(loose))
        assertFalse(repaired.isExplicitlyClosedTree(loose) {})
    }

    @Test
    fun `DOM属性及忽略节点转换可取消且不改写原树`() {
        val repetitions = 2048
        val attributeCount = 256
        val attributes = (0 until attributeCount).joinToString(" ") { "data-n$it='$it'" }
        val bodies = listOf(
            "<p $attributes>前😀&amp;<![CDATA[  <原>]]>\r\n尾&#13;</p>" to attributeCount,
            ("<p>前" + "<!--忽略节点-->".repeat(repetitions) + "<![CDATA[😀尾]]></p>") to repetitions,
        )
        for ((body, units) in bodies) {
            val root = Parser.xmlParser().parseEpubMarkup("<html><body>$body</body></html>", "chapter.xhtml").children().single()
            val before = root.outerHtml()
            val expected = root.toEpubElement("chapter.xhtml", 1)
            var completeWork = 0
            assertEquals(expected, root.toEpubElement("chapter.xhtml", 1) { completeWork++ })
            assertTrue(completeWork > units)
            var result: EpubElement? = null
            var work = 0
            val error = IllegalArgumentException("转换取消")
            assertSame(error, assertFails {
                result = root.toEpubElement("chapter.xhtml", 1) { if (++work >= units / 2) throw error }
            })
            assertNull(result)
            assertEquals(before, root.outerHtml())
            assertEquals(expected, root.toEpubElement("chapter.xhtml", 1) {})
        }
    }

    @Test
    fun `正式章节中途取消不返回半章且同书重试完全等值`() {
        val markup = "<html><head><style>p { color: red }</style></head><body>" +
            (0 until 1024).joinToString("") { "<p id='p$it'>前😀&amp;<!--略--><![CDATA[ <原>]]>尾</p>" } + "</body></html>"
        withEpubBook(chapterEntries(markup.encodeToByteArray())) { book ->
            val expected = chapterSnapshot(book.loadChapter(0))
            var completeWork = 0
            assertEquals(expected, chapterSnapshot(book.loadChapterWithCancellation(0) { completeWork++ }))
            for (limit in listOf(completeWork / 4, completeWork / 2, completeWork * 3 / 4, completeWork - 1)) {
                var result: EpubChapter? = null
                var work = 0
                val error = CancellationException("章节取消")
                assertSame(error, assertFails {
                    result = book.loadChapterWithCancellation(0) { if (++work >= limit) throw error }
                })
                assertNull(result)
                assertEquals(expected, chapterSnapshot(book.loadChapterWithCancellation(0) {}))
                assertEquals(expected, chapterSnapshot(book.loadChapter(0)))
            }
        }
    }

    @Test
    fun `样式收集后段可取消并保留media顺序限额与缺失资源语义`() {
        val repetitions = 96
        val styles = (0 until repetitions).joinToString("") { "<style media='screen'><![CDATA[p { --n:$it }]]></style>" }
        val head = "<link rel='stylesheet' href='base.css'/>" +
            "<style media='print'>略</style><style type='text/plain'>略</style>" +
            "<link rel='alternate stylesheet' href='last.css'/><link rel='stylesheet' href='missing.css'/>" + styles +
            "<link rel='stylesheet' href='last.css'/>"
        withEpubBook(chapterEntries("<html><head>$head</head><body><p>文</p></body></html>".encodeToByteArray())) { book ->
            val expected = book.loadChapter(0)
            assertEquals(listOf("OPS/base.css") + List(repetitions) { "OPS/chapter.xhtml" } + "OPS/last.css", expected.styleSheets.map { it.path })
            assertEquals((0 until repetitions).map { "p { --n:$it }" }, expected.styleSheets.drop(1).dropLast(1).map { it.text })
            var completeWork = 0
            book.loadChapterWithCancellation(0) { completeWork++ }
            var work = 0
            val error = CancellationException("样式收集取消")
            assertSame(error, assertFails {
                // 从同输入完成点回退半个样式节点规模，落在最终收集阶段，不绑定总检查次数。
                book.loadChapterWithCancellation(0) { if (++work >= completeWork - repetitions / 2) throw error }
            })
            assertEquals(expected, book.loadChapterWithCancellation(0) {})
        }
        val capped = "<html><head>" + "<style>p{}</style>".repeat(140) + "</head><body/></html>"
        withEpubBook(chapterEntries(capped.encodeToByteArray())) { book ->
            assertEquals(128, book.loadChapterWithCancellation(0) {}.styleSheets.size)
            assertEquals(book.loadChapter(0), book.loadChapterWithCancellation(0) {})
        }
    }

    @Test
    fun `空回调保留单样式与章节总字节限额`() {
        val sheet = "a".repeat(2 * 1024 * 1024)
        val markup = "<html><head><style>${sheet}a</style><link rel='stylesheet' href='oversized.css'/>" +
            "<link rel='stylesheet' href='exact.css'/>".repeat(5) + "</head><body><p>文</p></body></html>"
        val entries = chapterEntries(markup.encodeToByteArray()) + mapOf(
            "OPS/oversized.css" to (sheet + "a").encodeToByteArray(),
            "OPS/exact.css" to sheet.encodeToByteArray(),
        )
        withEpubBook(entries) { book ->
            val actual = book.loadChapterWithCancellation(0) {}
            assertEquals(List(4) { "OPS/exact.css" }, actual.styleSheets.map { it.path })
            assertTrue(actual.styleSheets.all { it.text == sheet })
            assertEquals(book.loadChapter(0), actual)
        }
    }
}

private fun chapterSnapshot(chapter: EpubChapter): List<Any?> {
    val index = ChapterCfiIndex(chapter)
    val points = mutableListOf<Any?>()
    fun visit(node: EpubNode, path: List<Int>) {
        when (node) {
            is EpubText -> for (offset in listOf(0, node.text.length / 2, node.text.length).distinct()) {
                val cfi = index.pointAt(path, offset)
                points.add(cfi to cfi?.let { index.resolve(it) })
            }
            is EpubElement -> {
                points.add(index.pointAt(path))
                node.children.forEachIndexed { childIndex, child -> visit(child, path + childIndex) }
            }
        }
    }
    visit(chapter.root, emptyList())
    return listOf(chapter, chapter.links, points)
}

private fun EpubElement.child(tag: String): EpubElement = children.filterIsInstance<EpubElement>().first { it.tag == tag }

private fun chapterEntries(bytes: ByteArray, mediaType: String = "application/xhtml+xml"): Map<String, ByteArray> = mapOf(
    "mimetype" to "application/epub+zip".encodeToByteArray(),
    "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".encodeToByteArray(),
    "OPS/book.opf" to """
        <package xmlns:dc="http://purl.org/dc/elements/1.1/" version="3.0">
          <metadata><dc:title>取消夹具</dc:title></metadata>
          <manifest><item id="chapter" href="chapter.xhtml" media-type="$mediaType"/></manifest>
          <spine><itemref idref="chapter"/></spine>
        </package>
    """.trimIndent().encodeToByteArray(),
    "OPS/chapter.xhtml" to bytes,
    "OPS/base.css" to "p { color: blue }".encodeToByteArray(),
    "OPS/last.css" to "p { color: green }".encodeToByteArray(),
)

private fun String.utf16Le(): ByteArray {
    val buffer = Buffer().writeShortLe(0xfeff)
    for (codeUnit in this) buffer.writeShortLe(codeUnit.code)
    return buffer.readByteArray()
}

private val richChapter = """
    <?xml version="1.0"?>
    <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" xml:lang="zh">
      <head>
        <link rel="stylesheet" href="base.css"/>
        <style><![CDATA[p::before { content: '<'; }]]></style>
        <link rel="stylesheet" href="missing.css"/><link rel="stylesheet" href="last.css"/>
      </head>
      <body>
        <p id="first">前 😀&amp;<!--略--><![CDATA[  <原>]]><em> 后 </em> 尾 </p>
        <table><tr><td>格</td></tr></table><img src="image.png"/>
        <a epub:type="noteref" href="#note">1</a><aside id="note" epub:type="footnote">脚注</aside>
        <svg xmlns="http://www.w3.org/2000/svg"><linearGradient id="gradient"/></svg>
      </body>
    </html>
""".trimIndent().replace(" 尾 ", " 尾\r\n &#13;")
