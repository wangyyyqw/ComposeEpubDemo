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
    fun 普通段落的字号宽度缩进与自动对齐随字号往返() {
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
        assertSample(panel, 20.7f, 207f, 36.5f)
        assertSample(panels[2], 27.6f, 276f, 2f)
        val size = traces.first { it.property == FontSize }
        val winner = checkNotNull(size.winner)
        assertEquals("var(--local)", assertIs<CssPendingValue>(winner.original.value).text)
        assertEquals(18.4f, assertIs<CssMeasure>(winner.resolved.value).value)
        assertEquals(CssOrigin.Author, winner.origin)
        assertEquals(CssStyleDecision.ReadingScale, size.decision)
        assertEquals(20.7f, assertIs<Float>(size.effective), .0001f)
        assertEquals(207f, assertIs<CssLength>(traces.first { it.property == Width }.effective).value, .0001f)
    }

    private fun assertSample(panel: StyledElement, fontSize: Float, contentWidth: Float, centering: Float) {
        val local = panel.child(1).style
        val parentWidth = panel.style.resolveBoxWidth(360f)
        assertEquals(280f, parentWidth)
        assertEquals(fontSize, local.fontSize, .0001f)
        assertEquals(contentWidth, local.resolveBoxWidth(parentWidth), .0001f)
        assertEquals(fontSize * 2f, local.textIndent, .0001f)
        assertEquals(fontSize, local.margin.top.value, .0001f)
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
    fun 禁用固定像素框高度策略只改变可缩放框的高度() {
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
            val disabled = prepare(source, size, CssStyleDiagnostics(listOf(0, 0), setOf(Height),
                disableFixedFrame = true, report = traces::add)).child(0)
            val frame = original.child(0).style
            val scale = (size ?: 16f) / 16f
            assertEquals(CssLength(80f), frame.width)
            assertEquals(CssLength(280f * scale), frame.height)
            assertEquals(CssLength(280f), disabled.child(0).style.height)
            assertEquals(original.child(0).copy(style = frame.copy(height = CssLength(280f))), disabled.child(0))
            assertEquals(original.children.drop(1), disabled.children.drop(1))
            assertEquals(listOf(280f, 280f, 280f), (1..3).map { original.child(it).style.height!!.value })
            assertEquals(-225f * scale, original.child(4).style.margin.top.value)
            assertEquals(if (size == null) CssStyleDecision.Declared else CssStyleDecision.FixedFrameHeight,
                traces[traces.lastIndex - 1].decision)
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
