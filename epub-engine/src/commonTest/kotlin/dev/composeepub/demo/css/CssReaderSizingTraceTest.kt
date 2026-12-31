package dev.composeepub.demo.css

import dev.composeepub.demo.css.CssProperty.*
import dev.composeepub.demo.epub.ChapterDocumentIndex
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class CssReaderSizingTraceTest {
    @Test
    fun 横排正文区未声明宽度时页边距使用书内字号而缩进随阅读字号变化() {
        val source = chapter("body{margin:2em 2.5em;padding-inline:calc(.5rem + 2px)}" +
            "p{text-indent:2em}blockquote{margin:1em 3em}",
            node("h1", null, EpubText("标题")), node("p", null, EpubText(SAMPLE)),
            node("blockquote", null, EpubText(SAMPLE)))
        for (size in listOf(16f, 18f, 24f)) {
            val body = prepare(source, size).child(0)
            assertEquals(40f, body.style.margin.left.value)
            assertEquals(32f, body.style.margin.bottom.value)
            assertEquals(10f, body.style.padding.right.value)
            assertEquals(2f * size, body.child(1).style.textIndent)
            assertEquals(48f, body.child(2).style.margin.left.value)
            assertEquals(size, body.child(2).style.fontSize)
        }
    }

    @Test
    fun 文档边距沿作者相对字号链换算并保留百分比和固定值() {
        val source = chapter("html{font-size:125%;margin:1rem}body{font-size:75%;margin:4px 10%;padding-inline:1em}",
            node("p", null, EpubText(SAMPLE)))
        val root = prepare(source, 24f)
        assertEquals(20f, root.style.margin.left.value)
        val body = root.child(0).style
        assertEquals(4f, body.margin.top.value)
        assertEquals(36f, body.margin.right.resolve(360f))
        assertEquals(15f, body.padding.left.value)
    }

    @Test
    fun 空文本块按书内字号计算外边距且不影响同样式的有内容标题() {
        val source = chapter("""
            h1, p { font-size:1.25em; margin:.67em 0 }
            .label::before { content:'序' }
        """, node("h1", null), node("h1", null, EpubText("标题")), node("h1", null, EpubText(" \n ")),
            node("h1", null, node("img", null)), node("h1", "label"), node("p", null))
        for (size in listOf(16f, 20f, 24f)) {
            val body = prepare(source, size).child(0)
            for (index in 0..5) {
                val style = body.child(index).style
                val expected = if (index in listOf(0, 2, 5)) 13.4f else size * 1.25f * .67f
                assertEquals(expected, style.margin.top.value, .001f)
                assertEquals(expected, style.margin.bottom.value, .001f)
                assertEquals(size * 1.25f, style.fontSize)
            }
        }
    }

    @Test
    fun 空标题的逻辑边距使用嵌套作者字号且百分比仍随版心变化() {
        val source = chapter("""
            html { font-size:125% } body { font-size:75% }
            h3 { font-size:2em; margin:5px 10%; margin-block-start:calc(1em + .5rem + 5%) }
        """, node("h3", null))
        val margin = prepare(source, 24f).child(0).child(0).style.margin
        assertEquals(55f, margin.top.resolve(300f), .001f)
        assertEquals(60f, margin.top.resolve(400f), .001f)
        assertEquals(5f, margin.bottom.value)
        assertEquals(40f, margin.left.resolve(400f))
    }

    @Test
    fun 容器先按书内字号居中再将阅读字号用于段落() {
        val source = chapter("""
            section { width:18em; padding:7px; border:1px solid transparent; margin:40% auto auto }
            div { border:1px solid; padding:7px }
            p { font-family:ys; line-height:130% }
        """, node("section", null, node("div", null, node("p", null, EpubText("正文")))))
        for (size in listOf(16f, 20f, 24f)) {
            val panel = prepare(source, size).child(0).child(0)
            val style = panel.style
            val width = style.resolveBoxWidth(364f)
            assertEquals(288f, width)
            val edges = style.resolveBlockMargins(364f, width + 16f, replaced = false)
            assertEquals(30f, edges.left.value)
            assertEquals(30f, edges.right.value)
            assertEquals(145.6f, edges.top.resolve(364f), .001f)
            val text = panel.child(0).child(0).style
            assertEquals(size, text.fontSize)
            assertEquals(size * 1.3f, text.lineHeight!!, .001f)
            assertEquals(listOf("ys"), text.fontFamilies)
        }
    }

    @Test
    fun 居中容器不因标题或正文顺序变化而改变宽度() {
        val source = chapter("section { inline-size:15em; margin-inline:auto }",
            node("section", null, node("h2", null, EpubText("标题")), node("p", null, EpubText("正文"))),
            node("section", null, node("p", null, EpubText("正文"))))
        val body = prepare(source, 20f).child(0)
        for (index in 0..1) assertEquals(240f, body.child(index).style.resolveBoxWidth(364f))
    }

    @Test
    fun 嵌套容器的相对尺寸使用作者父级和根字号() {
        val source = chapter("""
            html { font-size:125% } article { font-size:.75em }
            div { width:calc(10em + 1rem); max-width:12em; padding:1em; border:.2em solid; margin:1em auto }
            p { font-size:1.2em }
        """, node("article", null, node("div", null, node("p", null, EpubText("正文")))))
        val box = prepare(source, 24f).child(0).child(0).child(0)
        assertEquals(170f, box.style.resolveBoxWidth(400f))
        assertEquals(180f, box.style.maxWidth!!.value)
        assertEquals(15f, box.style.padding.left.value)
        assertEquals(15f, box.style.margin.top.value)
        assertEquals(3f, box.style.border.left.width)
        // 墨屿先按全局根比例折算阅读基准，再逐级应用局部比例。
        assertEquals(24f / 1.25f * .75f * 1.2f, box.child(0).style.fontSize, .001f)
    }

    @Test
    fun 阅读字号更新正文宽度和缩进并保留级联来源与书内外边距() {
        val source = chapter("""
            .panel { width:280px }
            .panel p { padding:0; border:0; margin:0 }
            .panel .local { font-size:var(--local); --local:18.4px; width:10em; margin:1em auto; text-indent:2em }
        """, node("div", "panel", node("p", null, EpubText("前段")), node("p", "local", EpubText(SAMPLE)),
            node("p", null, EpubText("后段"))))
        val traces = mutableListOf<CssStyleTrace>()
        val diagnostic = CssStyleDiagnostics(listOf(0, 0, 1), setOf(FontSize, Width, MarginTop), report = traces::add)
        val sizes = listOf(null, 18f, 24f, 18f, null)
        val panels = sizes.map { size -> prepare(source, size).child(0).child(0) }
        assertEquals(panels[0], panels[4])
        assertEquals(panels[1], panels[3])
        val panel = panels[1]
        assertEquals(panel, prepare(source, 18f, diagnostic).child(0).child(0))
        assertSample(panels[0], 18.4f, 184f, 48f)
        assertSample(panel, 18f, 180f, 50f)
        assertSample(panels[2], 24f, 240f, 20f)
        val size = traces.first { it.property == FontSize }
        val winner = checkNotNull(size.winner)
        assertEquals("var(--local)", assertIs<CssPendingValue>(winner.original.value).text)
        assertEquals(18.4f, assertIs<CssMeasure>(winner.resolved.value).value)
        assertEquals(CssOrigin.Author, winner.origin)
        assertEquals(CssStyleDecision.ReaderCompatibility, size.decision)
        assertEquals(18f, assertIs<Float>(size.effective), .0001f)
        assertEquals(180f, assertIs<CssLength>(traces.first { it.property == Width }.effective).value, .0001f)
    }

    private fun assertSample(panel: StyledElement, fontSize: Float, contentWidth: Float, centering: Float) {
        val local = panel.child(1).style
        val parentWidth = panel.style.resolveBoxWidth(360f)
        assertEquals(280f, parentWidth)
        assertEquals(fontSize, local.fontSize, .0001f)
        assertEquals(contentWidth, local.resolveBoxWidth(parentWidth), .0001f)
        assertEquals(fontSize * 2f, local.textIndent, .0001f)
        assertEquals(18.4f, local.margin.top.value, .0001f)
        val edges = local.resolveBlockMargins(parentWidth, local.resolveBoxWidth(parentWidth), replaced = false)
        assertEquals(centering, edges.left.value, .0001f)
        assertEquals(centering, edges.right.value, .0001f)
        assertEquals(listOf("前段", SAMPLE, "后段"), panel.children.filterIsInstance<StyledElement>()
            .map { (it.children.single() as StyledText).text })
        assertEquals(listOf(0, 0, 1), panel.child(1).sourcePath)
    }

    @Test
    fun 相对字号分开依赖父级和根级而盒尺寸等待包含块() {
        val source = chapter("""
            html { font-size:20px } .panel { font-size:24px }
            p { font-size:inherit; width:10em }
            .em { font-size:1.25em } .rem { font-size:1.25rem }
            .mixed { font-size:18px; width:calc(100% - 2em); margin:0 auto }
            .boxed { box-sizing:border-box; padding:0 1em; border:2px solid; max-width:75% }
        """, node("div", "panel", node("p", null), node("p", "em"), node("p", "rem"), node("p", "mixed"),
            node("p", "mixed boxed")))
        val panel = prepare(source).child(0).child(0)
        assertEquals(listOf(240f, 300f, 250f), (0..2).map { panel.child(it).style.resolveBoxWidth(400f) })
        val mixed = panel.child(3).style
        val boxed = panel.child(4).style
        assertEquals(listOf(164f, 244f, 164f), listOf(200f, 280f, 200f).map { mixed.resolveBoxWidth(it) })
        for ((parentWidth, expectedContent, expectedMargin) in listOf(Triple(200f, 110f, 25f), Triple(280f, 170f, 35f))) {
            val width = boxed.resolveBoxWidth(parentWidth)
            assertEquals(expectedContent, width)
            val margin = boxed.resolveBlockMargins(parentWidth, width + 40f, replaced = false)
            assertEquals(expectedMargin, margin.left.value)
            assertEquals(expectedMargin, margin.right.value)
        }
    }

    @Test
    fun 作者固定像素高度与负外边距不受阅读字号影响() {
        val source = chapter("""
            .frame { width:80px; height:280px } .percent { width:80%; height:280px }
            .inline { display:inline-block; width:80px; height:280px }
            .replaced { display:block; width:80px; height:280px } .title { margin-top:-225px }
        """, node("div", "frame"), node("div", "percent"), node("span", "inline"), node("img", "replaced"),
            node("div", "title", EpubText("书名")))
        val traces = mutableListOf<CssStyleTrace>()
        for (size in listOf(null, 20f, 24f, 20f, null)) {
            val armed = CssStyleDiagnostics(listOf(0, 0), setOf(Height), report = traces::add)
            val original = prepare(source, size, armed).child(0)
            assertEquals(CssLength(80f), original.child(0).style.width)
            assertEquals(List(4) { 280f }, (0..3).map { original.child(it).style.height!!.value })
            assertEquals(-225f, original.child(4).style.margin.top.value)
            assertEquals(CssStyleDecision.Declared, traces.last().decision)
        }
    }

    @Test
    fun 固定行高与倍率的继承沿用作者语义且忽略无效声明() {
        val source = chapter("""
            div { font-size:20px; line-height:150% } p { font-size:10px; line-height:inherit }
            .ratio { line-height:1.5 } .normal { line-height:normal } .bad { line-height:garbage }
        """, node("div", null, node("p", null), node("p", "bad")),
            node("div", "ratio", node("p", null)), node("div", "normal", node("p", null)))
        val info = mutableListOf<CssStyleTrace>()
        val root = prepare(source, diagnostics = CssStyleDiagnostics(listOf(0, 0, 1), setOf(LineHeight), report = info::add))
        val body = root.child(0)
        assertEquals(30f, body.child(0).child(0).style.lineHeight)
        assertEquals(30f, body.child(0).child(1).style.lineHeight)
        assertEquals(15f, body.child(1).child(0).style.lineHeight)
        assertEquals(null, body.child(2).child(0).style.lineHeight)
        assertEquals(CssStyleDecision.Inherited, info.single().decision)
        assertEquals(listOf(0, 0), info.single().inheritedFrom)
    }

    private fun prepare(source: EpubChapter, size: Float? = null, diagnostics: CssStyleDiagnostics? = null): StyledElement =
        ChapterDocumentIndex(source, {}).prepareStyles(ChapterStyleOptions(
            readerStyle = size?.let { CssReaderStyle(fontSize = it, lineHeightMultiplier = null) },
            baseFontSize = 16f, baseLineHeight = null, diagnostics = diagnostics,
        ), { null }, {}).root

    private fun chapter(css: String, vararg children: EpubNode): EpubChapter =
        EpubChapter(0, "OPS/a.xhtml", node("html", null, node("body", null, *children)), listOf(EpubStyleSheet("OPS/a.css", css)))

    private fun node(tag: String, name: String?, vararg children: EpubNode): EpubElement =
        EpubElement(tag, name?.let { mapOf("class" to it) }.orEmpty(), children.toList())

    private fun StyledElement.child(index: Int): StyledElement = children[index] as StyledElement

    private companion object {
        const val SAMPLE = "春水渐涨，桥下的小船在两岸灯火之间缓缓穿行。"
    }
}
