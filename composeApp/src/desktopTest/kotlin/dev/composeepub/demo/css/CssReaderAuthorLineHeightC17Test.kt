package dev.composeepub.demo.css

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class CssReaderAuthorLineHeightC17Test {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 显式换行的正文覆盖通用行高并保留局部百分比() {
        for (css in listOf("p{line-height:130%}", "body{line-height:130%}", ".local{line-height:130%;font-size:1em}")) {
            chapter(css, paragraphClass = "local") { chapter ->
                val root = styleChapter(chapter, reader(1.6f), 16f, null)
                val lineHeight = assertNotNull(paragraph(root).style.lineHeight)
                val expected = if (css.startsWith(".local")) 23.4f else 28.8f
                assertEquals(expected, lineHeight, .01f, css)
                val lines = paginateChapter(chapter, root, 300, 300, measurer, trimTextEdges = false).single().lines
                assertEquals(expected, lines[1].baseline - lines[0].baseline, .5f, css)
            }
        }
    }

    @Test
    fun `只改阅读字号时仅相对单位参与行高换算`() {
        for (declaration in listOf("130%", "1.3em", "2.6ex", "calc(1em + 4.8px)", "20.8px")) {
            chapter("p { line-height:$declaration }") { chapter ->
                val authored = paragraph(prepareChapterStyles(chapter, 16f, null).root)
                val reading = paragraph(prepareChapterStyles(chapter, 16f, null, reader()).root)
                println("C17 样式：声明=$declaration；作者字号=${authored.style.fontSize}；作者行高=${authored.style.lineHeight}；阅读字号=${reading.style.fontSize}；阅读行高=${reading.style.lineHeight}")
                assertEquals(16f, authored.style.fontSize)
                assertEquals(18f, reading.style.fontSize)
                assertEquals(20.8f, authored.style.lineHeight, declaration)
                val expected = when (declaration) {
                    "calc(1em + 4.8px)" -> 22.8f
                    "20.8px" -> 20.8f
                    else -> 23.4f
                }
                assertEquals(expected, assertNotNull(reading.style.lineHeight), .001f, declaration)
                assertEquals(authored.sourcePath, reading.sourcePath)
            }
        }
    }

    @Test
    fun `正式分页消费作者绝对行高且与等值像素输入保持相同行框和CFI`() {
        chapter("p { line-height:130% }") { chapter ->
            val actualRoot = styleChapter(chapter, reader(), 16f, null)
            val actual = paginateChapter(chapter, actualRoot, 300, 300, measurer, trimTextEdges = false)
            val lines = actual.flatMap { it.lines }
            println("C17 几何：读取行高=${paragraph(actualRoot).style.lineHeight}；实际行框xywh=${lines.map { listOf(it.rect.left, it.rect.top, it.rect.width, it.rect.height) }}；基线=${lines.map { it.baseline }}；CFI=${actual.map { it.firstCfi to it.endCfi }}")
            assertEquals(3, lines.size)
            chapter("p { line-height:23.4px }") { referenceChapter ->
                val reference = paginateChapter(referenceChapter, styleChapter(referenceChapter, reader(), 16f, null),
                    300, 300, measurer, trimTextEdges = false)
                assertEquals(reference.map { it.sourceText }, actual.map { it.sourceText })
                assertEquals(reference.map { it.firstCfi to it.endCfi }, actual.map { it.firstCfi to it.endCfi })
                reference.flatMap { it.lines }.zip(lines).forEach { (expected, observed) ->
                    assertEquals(expected.rect, observed.rect)
                    assertEquals(expected.baseline, observed.baseline)
                }
            }
            assertEquals(23.4f, lines[1].baseline - lines[0].baseline, .5f)
            assertEquals(23.4f, lines[2].baseline - lines[1].baseline, .5f)
        }
    }

    @Test
    fun `阅读倍数无单位继承与局部行内百分比仍按最终字号解算`() {
        for (height in listOf(null, 1.6f)) {
            chapter("p { line-height:1.3 } span { font-size:.9em; line-height:90% }") { chapter ->
                val paragraph = paragraph(styleChapter(chapter, reader(height), 16f, null))
                assertEquals(18f * (height ?: 1.3f), assertNotNull(paragraph.style.lineHeight), .001f)
                val span = paragraph.children.filterIsInstance<StyledElement>().single { it.tag == "span" }
                assertEquals(16.2f, span.style.fontSize, .001f)
                assertEquals(14.58f, assertNotNull(span.style.lineHeight), .001f)
            }
        }
    }

    @Test
    fun `未设置阅读行高时按最终段落字号换算百分比`() {
        chapter("body { line-height:130% } p { line-height:inherit }") { chapter ->
            val root = styleChapter(chapter, reader(), 16f, null)
            assertEquals(23.4f, assertNotNull(paragraph(root).style.lineHeight), .001f)
        }
        chapter("p { font-size:.9em; line-height:130% }", paragraphClass = "local") { chapter ->
            val paragraph = paragraph(styleChapter(chapter, reader(), 16f, null))
            assertEquals(18f, paragraph.style.fontSize)
            assertEquals(23.4f, assertNotNull(paragraph.style.lineHeight), .001f)
        }
        chapter(".local { font-size:.9em; line-height:130% }", paragraphClass = "local") { chapter ->
            val paragraph = paragraph(styleChapter(chapter, reader(), 16f, null))
            assertEquals(16.2f, paragraph.style.fontSize, .001f)
            assertEquals(21.06f, assertNotNull(paragraph.style.lineHeight), .001f)
        }
    }

    @Test
    fun 固定文档基准下标题和浮图采用阅读字号且局部固定值不变() {
        val html = "<div class='box'><div>上</div><div class='local'>下</div></div>" +
            "<div class='pic'><img src='art.png'/></div><h2>标题</h2><p>小标题</p><p class='fixed'>固定</p>"
        val css = "body{font-size:16px}.box div{margin:0}.box .local{margin-bottom:-.5em}" +
            ".pic{float:right;margin-top:-4em;padding-top:4em}img{height:6em;width:auto}" +
            "h2{font-size:1.5em;line-height:130%;margin-right:-4em;padding-right:4em}" +
            "p{text-align:center;line-height:1.3em;margin-top:5%}.fixed{font-size:14px}"
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val chapter = book.loadChapter(0)
            for (size in listOf(16f, 20f, 24f)) {
                val reader = CssReaderStyle(fontSize = size, paragraphSpacing = 10f)
                val root = styleChapter(chapter, reader, 16f, null)
                val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
                val (box, pic, title, label, fixed) = body.children.filterIsInstance<StyledElement>()
                val rows = box.children.filterIsInstance<StyledElement>()
                assertEquals(10f, rows.first().style.margin.top.value)
                assertEquals(-8f, rows.last().style.margin.bottom.value)
                assertEquals(-4 * size, pic.style.margin.top.value)
                assertEquals(4 * size, pic.style.padding.top.value)
                assertEquals(6 * size, pic.children.filterIsInstance<StyledElement>().single().style.height?.value)
                assertEquals(1.5f * size, title.style.fontSize)
                assertEquals(1.95f * size, assertNotNull(title.style.lineHeight), .01f)
                assertEquals(-6 * size, title.style.margin.right.value)
                assertEquals(6 * size, title.style.padding.right.value)
                assertEquals(size, label.style.fontSize)
                assertEquals(1.3f * size, assertNotNull(label.style.lineHeight), .01f)
                assertEquals(5f, label.style.margin.top.resolve(100f))
                assertEquals(14f, fixed.style.fontSize)
            }
        }
    }

    @Test
    fun 居中短段保留默认字号外边距并与下一段折叠() {
        val html = "<p class='source'><b>来源</b></p><p class='last'>说明</p><p>${"文".repeat(41)}</p>"
        val css = "p{text-align:center;line-height:1.6}.source{font-size:14px}.last{font-size:11px;margin-bottom:5px}"
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val chapter = book.loadChapter(0)
            val reader = CssReaderStyle(fontSize = 20f, paragraphSpacing = 10f)
            val root = styleChapter(chapter, reader, 16f, null)
            val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            val (first, last, long) = body.children.filterIsInstance<StyledElement>()
            assertEquals(14f, first.style.margin.bottom.value)
            assertEquals(11f, last.style.margin.top.value)
            assertEquals(5f, last.style.margin.bottom.value)
            assertEquals(10f, long.style.margin.top.value)
            val lines = paginateChapter(chapter, root, 320, 400, measurer, trimTextEdges = false).single().lines
            assertEquals(14f, lines[1].rect.top - lines[0].rect.bottom, .01f)
        }
    }

    @Test
    fun 通用段落固定字号与缩进只对居中短段保留字号并清除通用缩进() {
        val html = "<p class='center'><b>署名</b></p><p class='center local'>作者</p><p>正文</p>"
        val css = "p{font-size:16px;text-indent:2em;line-height:130%}.center{text-align:center}.local{text-indent:1em}"
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val reader = CssReaderStyle(fontSize = 20f, paragraphSpacing = 10f)
            val root = styleChapter(book.loadChapter(0), reader, 16f, null)
            val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            val (label, local, prose) = body.children.filterIsInstance<StyledElement>().map { it.style }
            assertEquals(16f, label.fontSize)
            assertEquals(0f, label.textIndent)
            assertEquals(20.8f, assertNotNull(label.lineHeight), .01f)
            assertEquals(16f, label.margin.bottom.value)
            assertEquals(16f, local.textIndent)
            assertEquals(20f, prose.fontSize)
            assertEquals(40f, prose.textIndent)
        }
    }

    @Test
    fun 带框长段覆盖通用字号和行高且短题保留原比例() {
        val text = "文字".repeat(25)
        val html = "<p>短句</p><p>$text</p><p class='local'>$text</p>"
        val css = "p{line-height:130%;font-size:.75em;padding-left:10px;border-left:5px solid gray}" +
            ".local{line-height:1.4}"
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val root = styleChapter(book.loadChapter(0), CssReaderStyle(fontSize = 20f), 16f, null)
            val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            val (label, prose, local) = body.children.filterIsInstance<StyledElement>().map { it.style }
            assertEquals(19.5f, assertNotNull(label.lineHeight), .01f)
            assertEquals(20f, prose.fontSize)
            assertEquals(32f, assertNotNull(prose.lineHeight), .01f)
            assertEquals(10f, prose.padding.left.value)
            assertEquals(5f, prose.border.horizontal)
            assertEquals(32f, assertNotNull(local.lineHeight), .01f)
        }
    }

    @Test
    fun 居中与带框长段覆盖固定行高而短题和局部百分比保持原意() {
        for ((tag, decoration) in listOf("p" to "text-align:center", "div" to "padding-left:4px",
            "p" to "border-top:2px solid", "p" to "border-left:2px solid")) {
            val text = "文".repeat(40)
            val html = "<$tag>$text</$tag><$tag>${text}字</$tag><$tag class='local'>${text}字</$tag>"
            val css = "$tag{font-size:14px;line-height:20px!important;$decoration}.local{line-height:130%!important}"
            withEpubBook(progressBookEntries(listOf(html), css)) { book ->
                val root = styleChapter(book.loadChapter(0), CssReaderStyle(fontSize = 20f), 16f, null)
                val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
                val (short, long, local) = body.children.filterIsInstance<StyledElement>().map { it.style }
                assertEquals(20f, short.lineHeight, decoration)
                assertEquals(32f, long.lineHeight, decoration)
                assertEquals(if (tag == "p") 26f else 32f, assertNotNull(local.lineHeight), .01f, decoration)
            }
        }
    }

    @Test
    fun 有内距的短题采用通用固定字号时保留书内百分比行高() {
        val css = "p{padding-left:2px;font-size:14px;line-height:130%}"
        withEpubBook(progressBookEntries(listOf("<p>夜航</p>"), css)) { book ->
            for (size in listOf(16f, 24f)) {
                val root = styleChapter(book.loadChapter(0), CssReaderStyle(fontSize = size), 16f, null)
                val label = paragraph(root).style
                assertEquals(size, label.fontSize)
                assertEquals(18.2f, assertNotNull(label.lineHeight), .01f)
            }
        }
    }

    private fun reader(lineHeight: Float? = null) = CssReaderStyle(
        fontSize = 18f, lineHeightMultiplier = lineHeight, justifyUnspecifiedProse = false,
    )

    private fun paragraph(root: StyledElement): StyledElement = root.children.filterIsInstance<StyledElement>()
        .single { it.tag == "body" }.children.filterIsInstance<StyledElement>().single { it.tag == "p" }

    private fun chapter(css: String, paragraphClass: String = "", test: (EpubChapter) -> Unit) {
        val entries = progressBookEntries(listOf("<p class=\"$paragraphClass\">首行<br/>次行<br/><span>末行</span></p>"),
            "html,body,p { margin:0; padding:0 } $css")
        withEpubBook(entries) { book -> test(book.loadChapter(0)) }
    }

    @Test
    fun 居中长段仅覆盖行高并保留嵌套字号与短标题行高() {
        val text = "文字".repeat(25)
        val html = "<div><div>短标题</div><div>$text</div><div>$text<br/>署名</div></div>"
        val css = "div{text-align:center;font-size:.8em;line-height:1.2em}"
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val root = styleChapter(book.loadChapter(0), CssReaderStyle(fontSize = 20f), 16f, null)
            val body = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            val box = body.children.filterIsInstance<StyledElement>().single()
            val (title, prose, list) = box.children.filterIsInstance<StyledElement>().map { it.style }
            assertEquals(12.8f, prose.fontSize, .01f)
            assertEquals(20.48f, assertNotNull(prose.lineHeight), .01f)
            assertEquals(15.36f, assertNotNull(title.lineHeight), .01f)
            assertEquals(15.36f, assertNotNull(list.lineHeight), .01f)
        }
    }
}
