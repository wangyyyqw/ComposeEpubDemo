package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class InlineStyleCancellationTest {
    @Test
    fun `真实EPUB长内联注释在结束前取消且异常同对象重试等值`() {
        val length = 32768
        val inline = "/*" + "x".repeat(length) + "*/" + inlineTail
        // 无长注释的同声明整章工作也计入阈值，排除在声明之后或外围末次检查才取消。
        val outside = inlineOutsideWorkBound(inlineTail)
        val limit = outside + length / 2
        assertTrue(limit < length, "取消阈值必须早于长注释自身的最少扫描工作量")
        withEpubBook(inlineEntries(inline)) { book ->
            val chapter = book.loadChapter(0)
            assertEquals(inline, inlineParagraph(prepareChapterStyles(chapter)).attributes["style"])
            cancelInlineAndRetry(chapter, book::readResource, listOf(limit))
        }
    }

    @Test
    fun `真实EPUB大量内联声明在去注释后及声明展开中途取消`() {
        val inline = "color:#abcdef;color:#fedcba;".repeat(4096) + inlineTail
        val outside = inlineOutsideWorkBound()
        var scanning = 0
        val clean = CssCursor(inline) { scanning++ }.withoutComments()
        var rawParsing = 0
        rawCssDeclarations(clean) { rawParsing++ }
        var parsing = 0
        parseCssDeclarations(clean, { parsing++ }, basePath = "OPS/text/chapter.xhtml")
        val expansion = parsing - rawParsing
        assertTrue(outside < rawParsing / 2, "外围工作上界必须小于声明扫描区间的一半")
        assertTrue(outside < expansion / 2, "外围工作上界必须小于声明展开区间的一半")
        // 外围总工作作为前缀上界；阈值越过去注释，并分别落在声明扫描与展开内部。
        val limits = listOf(
            outside + scanning + rawParsing / 2,
            outside + scanning + rawParsing + expansion / 2,
        )
        withEpubBook(inlineEntries(inline)) { book ->
            cancelInlineAndRetry(book.loadChapter(0), book::readResource, limits)
        }
    }

    @Test
    fun `旧公开入口兼容且完成样式树和字体不再调用准备回调`() =
        withEpubBook(inlineEntries("/*内联注释*/$inlineTail")) { book ->
            val chapter = book.loadChapter(0)
            val loader: (String) -> ByteArray? = book::readResource
            val expected = prepareChapterStyles(chapter, loadResource = loader)
            assertInlineSemantics(expected, loader)
            assertEquals(expected, prepareChapterStyles(chapter) { loader(it) })
            assertEquals(expected, prepareChapterStyles(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, null, loader))
            assertEquals(expected.root, styleChapter(chapter))
            assertEquals(expected.root, styleChapter(chapter, loader))
            assertEquals(expected.root, styleChapter(chapter) { loader(it) })
            assertEquals(expected.root, styleChapter(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, loader))
            assertEquals(expected.root, styleChapter(chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT) { loader(it) })
            val reader = CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.8f)
            val reading = prepareChapterStyles(chapter, readerStyle = reader, loadResource = loader)
            assertEquals(reading.root, styleChapter(chapter, reader, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, loader))
            assertEquals(reading.root, styleChapter(chapter, reader) { loader(it) })
            for ((mode, completed) in listOf(null to expected, reader to reading)) {
                var finished = false
                var work = 0
                val actual = prepareInlineStyles(chapter, loader, mode) {
                    check(!finished) { "完成对象不得持有准备回调" }
                    work++
                }
                finished = true
                val preparedWork = work
                assertTrue(preparedWork > 0)
                assertEquals(completed, actual)
                assertEquals(completed.hashCode(), actual.hashCode())
                assertEquals(completed.toString(), actual.toString())
                assertEquals("OPS/fonts/book.ttf", actual.fontFaces.single().firstBookSource(
                    loadResource = loader, decode = { source, _ -> source.path },
                ))
                if (mode == null) assertInlineSemantics(actual, loader)
                assertEquals(preparedWork, work)
            }
        }
}

/** 同形短内联章节包含全部外围及少量内联检查，是外围工作量的保守上界。 */
private fun inlineOutsideWorkBound(inline: String = ";"): Int {
    var work = 0
    withEpubBook(inlineEntries(inline)) { book ->
        prepareInlineStyles(book.loadChapter(0), book::readResource) { work++ }
    }
    return work
}

private fun cancelInlineAndRetry(
    chapter: EpubChapter, loader: (String) -> ByteArray?, limits: List<Int>,
) {
    val expected = prepareChapterStyles(chapter, loadResource = loader)
    assertInlineSemantics(expected, loader)
    val original = chapter.root
    for (limit in limits) {
        for (error in listOf(CancellationException("内联准备取消"), IllegalStateException("原始检查异常"))) {
            var work = 0
            var result: StyledChapter? = null
            assertSame(error, assertFails {
                result = prepareInlineStyles(chapter, loader) { if (++work >= limit) throw error }
            })
            assertNull(result, "取消不得返回部分样式树")
            assertEquals(limit, work)
            assertSame(original, chapter.root)
            val retried = prepareInlineStyles(chapter, loader) {}
            assertEquals(expected, retried)
            assertInlineSemantics(retried, loader)
        }
    }
}

private fun prepareInlineStyles(
    chapter: EpubChapter,
    loader: (String) -> ByteArray?,
    reader: CssReaderStyle? = null,
    checkCancellation: () -> Unit,
): StyledChapter = prepareChapterStylesWithCancellation(
    chapter, DEFAULT_FONT_SIZE, DEFAULT_LINE_HEIGHT, reader, loader, checkCancellation,
)

private fun inlineParagraph(styled: StyledChapter): StyledElement = styled.root.children
    .filterIsInstance<StyledElement>().single { it.tag == "body" }.children
    .filterIsInstance<StyledElement>().single { it.attributes["id"] == "main" }

/** 字面期望独立验证层叠、相对地址、字体、生成内容和原文路径，避免只比较同一实现。 */
private fun assertInlineSemantics(styled: StyledChapter, loader: (String) -> ByteArray?) {
    val paragraph = inlineParagraph(styled)
    assertEquals(0xFF123456u, paragraph.style.color)
    assertEquals(0xFF0000FFu, paragraph.style.backgroundColor)
    assertEquals(24f, paragraph.style.fontSize)
    assertEquals(30f, paragraph.style.lineHeight)
    assertEquals(listOf("行内书体", "serif"), paragraph.style.fontFamilies)
    assertEquals(CssTextAlign.Right, paragraph.style.textAlign)
    assertEquals("/OPS/images/frame.png", paragraph.style.borderImage?.url)
    assertEquals(listOf(1, 0), paragraph.sourcePath)
    assertEquals(3, paragraph.children.size)
    val before = paragraph.children.first() as StyledElement
    assertEquals(StyledElementSource.Before, before.source)
    assertNull(before.sourcePath)
    assertEquals(listOf(StyledText("前生成")), before.children)
    assertEquals(StyledText("前😀后", listOf(1, 0, 0)), paragraph.children[1])
    val after = paragraph.children.last() as StyledElement
    assertEquals(StyledElementSource.After, after.source)
    assertNull(after.sourcePath)
    assertEquals(listOf(StyledText("尾")), after.children)
    val body = styled.root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
    val peer = body.children.filterIsInstance<StyledElement>().last()
    assertEquals(0xFF654321u, peer.style.color)
    assertEquals(listOf(1, 1), peer.sourcePath)
    assertEquals(listOf("行内书体"), styled.fontFaces.map { it.family })
    assertEquals("OPS/fonts/book.ttf", styled.fontFaces.single().firstBookSource(
        loadResource = loader, decode = { source, _ -> source.path },
    ))
}

private fun inlineEntries(inline: String): Map<String, ByteArray> {
    val attribute = inline.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;")
    return mapOf(
        "mimetype" to "application/epub+zip",
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>",
        "OPS/book.opf" to "<package version='3.0'><manifest><item id='chapter' href='text/chapter.xhtml' media-type='application/xhtml+xml'/></manifest><spine><itemref idref='chapter'/></spine></package>",
        "OPS/text/chapter.xhtml" to "<html xmlns='http://www.w3.org/1999/xhtml'><head><link rel='stylesheet' href='../css/author.css'/></head><body><p id='main' class='lead' data-name='生成' style=\"$attribute\">前😀后</p><p>相邻</p></body></html>",
        "OPS/css/author.css" to """
            @font-face { font-family:'行内书体'; src:url('../fonts/book.ttf') format(truetype) }
            #main { color:green !important; background-color:blue !important; font-size:16px }
            p[style] { text-align:right }
            .lead + p { color:#654321 }
            #main::before { content:'前' attr(data-name) }
            #main::after { content:'尾' }
        """.trimIndent(),
        "OPS/fonts/book.ttf" to "测试字体字节",
    ).mapValues { (_, text) -> text.encodeToByteArray() }
}

private val inlineTail = """
    color:#123456 !important; color:red; background-color:red;
    font-size:24px; line-height:1.25; font-family:'行内书体',serif;
    border-image:url('../images/frame.png') 10 fill; content:'不得覆盖正文';
""".trimIndent().replace('\n', ' ')
