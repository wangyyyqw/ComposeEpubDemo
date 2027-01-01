package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.FontSize
import dev.composeepub.demo.epub.ChapterDocumentIndex
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertTrue

class CssRepeatedLeafStyleTest {
    @Test
    fun 重复的脚注图片引用复用级联并保留各自的链接与样式身份() {
        val chapter = chapter("""
            body { --size:17px; --ink:#223344 }
            p { font-size:var(--size); margin:.35em 0 }
            sup { color:var(--ink) }
            a:any-link > img.icon { width:18px; height:12px }
            p[data-md] > sup { color:blue }
            p[data-css]::first-line { font-size:1.5em }
        """, (1..18).map { reference("#note$it") } + listOf(
            reference(null), reference("#note", mapOf("data-md" to "")), reference("#note", mapOf("data-css" to "")),
        ))
        for (reader in listOf(null, CssReaderStyle(fontSize = 20f, paragraphSpacing = 7f))) {
            var reusedChecks = 0
            val reused = prepare(chapter, reader) { reusedChecks++ }
            var separateChecks = 0
            val separate = prepare(chapter, reader, withoutReuse) { separateChecks++ }
            assertEquals(separate, reused)
            assertTrue(reusedChecks < separateChecks, "$reusedChecks / $separateChecks")
            val body = reused.child(0)
            val first = body.child(0).child(1)
            val second = body.child(1).child(1)
            assertEquals(CssVerticalAlign.Superscript, first.style.verticalAlign)
            assertNotSame(first.style, second.style)
            assertNotSame(first.child(0).child(0).style, second.child(0).child(0).style)
            assertEquals("#note2", second.child(0).attributes["href"])
            assertEquals(null, body.child(18).child(1).child(0).child(0).style.width)
            assertEquals(0xFF0000FFu, body.child(19).child(1).style.color)
            assertTrue(body.child(20).child(1).style.firstLine != null)
        }
    }

    @Test
    fun 相同规则的文本块减少变量计算且仍保留独立CSS与DOM身份() {
        val chapter = chapter("""
            body { --size:17px; --ink:#223344; --gap:.35em }
            p { font-size:var(--size); color:var(--ink); margin:var(--gap) 0 }
        """, (1..24).map { paragraph("第${it}段", "p$it") })
        for (reader in listOf(null, CssReaderStyle(fontSize = 20f, paragraphSpacing = 7f))) {
            var reusedChecks = 0
            val reused = prepare(chapter, reader) { reusedChecks++ }
            var separateChecks = 0
            val separate = prepare(chapter, reader, withoutReuse) { separateChecks++ }
            assertEquals(separate, reused)
            assertTrue(reusedChecks < separateChecks, "$reusedChecks / $separateChecks")
            val first = reused.child(0).child(0)
            val next = reused.child(0).child(1)
            assertNotSame(first.style, next.style)
            assertEquals(listOf(0, 0, 0), (first.children.single() as StyledText).sourcePath)
            assertEquals(listOf(0, 1, 0), (next.children.single() as StyledText).sourcePath)
        }
    }

    @Test
    fun 同名兄弟逐个匹配结构与ID且不能穿过父级继承和内联方向差异() {
        val chapter = chapter("""
            section { --size:18px } section.alt { --size:26px }
            p { font-size:var(--size); margin:5px 0 }
            section.scope > p { line-height:1.3 }
            p:first-child { color:red } p:last-child { color:blue }
            p:nth-child(3) { font-size:24px }
            #marker + p { text-indent:3px }
            #marker ~ p { margin-bottom:4px }
            #large { font-size:21px }
        """, listOf(element("section", mapOf("class" to "scope"),
            paragraph("前", "first"), paragraph("普通", "plain"), paragraph("序号", "third"),
            paragraph("标记", "marker"), paragraph("相邻", "adjacent"), paragraph("ID", "large"),
            paragraph("内联", "inline", mapOf("dir" to "rtl", "style" to "direction:ltr;font-size:19px")),
            paragraph("方向", "direction", mapOf("dir" to "rtl")), paragraph("尾", "last")),
            element("section", mapOf("class" to "alt"), paragraph("父级", "outer"), paragraph("相同规则", "outer2"))))
        val root = prepare(chapter)
        assertEquals(prepare(chapter, diagnostics = withoutReuse), root)
        val top = root.child(0).child(0)
        val styles = (0..8).map { top.child(it).style }
        assertEquals(listOf(18f, 18f, 24f, 18f, 18f, 21f, 19f, 18f, 18f), styles.map { it.fontSize })
        assertEquals(0xFFFF0000u, styles.first().color)
        assertEquals(0xFF0000FFu, styles.last().color)
        assertEquals(3f, styles[4].textIndent)
        assertEquals(0f, styles[5].textIndent)
        assertEquals(CssLength(4f), styles[8].margin.bottom)
        assertEquals(CssDirection.Ltr, styles[6].direction)
        assertEquals(CssDirection.Rtl, styles[7].direction)
        assertEquals(23.4f, styles[1].lineHeight!!, .001f)
        assertEquals(26f, root.child(0).child(1).child(1).style.fontSize)
    }

    @Test
    fun 伪元素属性和计数器按每个源节点独立生成() {
        val chapter = chapter("""
            body { counter-reset:item }
            p { counter-increment:item }
            p[data-label]::before { content:attr(data-label) ' ' counter(item) }
        """, listOf(paragraph("无生成", "a"), paragraph("同规则", "b"),
            paragraph("原文", "c", mapOf("data-label" to "甲")), paragraph("原文", "d", mapOf("data-label" to "乙"))))
        val root = prepare(chapter)
        assertEquals(prepare(chapter, diagnostics = withoutReuse), root)
        val body = root.child(0)
        assertEquals(listOf("甲 3", "乙 4"), (2..3).map { (body.child(it).child(0).children.single() as StyledText).text })
    }

    @Test
    fun 复用作者CSS时未命中局部规则的段落共用阅读行高和段距() {
        val chapter = chapter("p { line-height:1.3 }", listOf(
            paragraph("正文", "a"), paragraph("诗文", "b", mapOf("class" to "poem")), paragraph("后文", "c"),
        ))
        val reader = CssReaderStyle(fontSize = 20f, paragraphSpacing = 7f)
        val root = prepare(chapter, reader)
        assertEquals(prepare(chapter, reader, withoutReuse), root)
        val body = root.child(0)
        assertEquals(32f, body.child(0).style.lineHeight!!, .001f)
        assertEquals(32f, body.child(1).style.lineHeight!!, .001f)
        assertEquals(32f, body.child(2).style.lineHeight!!, .001f)
        assertEquals(listOf(7f, 7f, 7f), (0..2).map { body.child(it).style.margin.top.value })
    }

    private fun prepare(
        chapter: EpubChapter, reader: CssReaderStyle? = null, diagnostics: CssStyleDiagnostics? = null,
        checkCancellation: () -> Unit = {},
    ): StyledElement = ChapterDocumentIndex(chapter, checkCancellation).prepareStyles(
        ChapterStyleOptions(readerStyle = reader, diagnostics = diagnostics), { null }, checkCancellation,
    ).root

    private fun chapter(css: String, children: List<EpubNode>): EpubChapter = EpubChapter(
        0, "Text/a.xhtml", element("html", emptyMap(), element("body", emptyMap(), *children.toTypedArray())),
        listOf(EpubStyleSheet("Text/a.css", css)),
    )

    private fun paragraph(text: String, id: String, attributes: Map<String, String> = emptyMap()) =
        element("p", attributes + ("id" to id), EpubText(text))

    private fun reference(href: String?, attributes: Map<String, String> = emptyMap()) =
        element("p", attributes, EpubText("正文"), element("sup", emptyMap(),
            element("a", if (href == null) emptyMap() else mapOf("href" to href),
                element("img", mapOf("class" to "icon", "src" to "signal.png")))))

    private fun element(tag: String, attributes: Map<String, String>, vararg children: EpubNode) =
        EpubElement(tag, attributes, children.toList())

    private fun StyledElement.child(index: Int): StyledElement = children[index] as StyledElement

    private val withoutReuse = CssStyleDiagnostics(path = listOf(0, 0), properties = setOf(FontSize)) {}
}
