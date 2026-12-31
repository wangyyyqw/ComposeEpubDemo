package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledNode
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 正式 EPUB 样式与原文进入同一段落测量器，验证真实列而非独立能力探针。 */
class VerticalParagraphLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p { margin:0;padding:0 } " +
        "p { writing-mode:vertical-rl;font-size:20px;line-height:28px;font-family:monospace } "

    @Test
    fun `真实TLR断行保留原来源且mixed逐scalar方向不拆增补字`() = fixture("漢 A𠮷😀。B\n次",
        "p { white-space:pre-wrap }", 120f) { f ->
        val original = f.horizontalLines()
        val columns = f.vertical.initialColumns
        assertEquals(original.map { it.line.layoutStart to it.line.layoutEnd }, columns.map { it.line.layoutStart to it.line.layoutEnd })
        assertEquals(original.map { it.line.sourceRuns }, columns.map { it.line.sourceRuns })
        assertEquals(original.map { it.sourceText }, columns.map { it.sourceText })
        val glyphs = columns.flatMap { it.line.verticalGlyphs }
        assertEquals(listOf("漢", " ", "A", "𠮷", "😀", "。", "B", "次"), glyphs.map(::text))
        assertEquals(listOf(0f, 90f, 90f, 0f, 90f, 0f, 90f, 0f), glyphs.map { it.rotationDegrees })
        assertEquals(listOf(2, 2), glyphs.filter { text(it) in listOf("𠮷", "😀") }.map { it.layoutEnd - it.layoutStart })
        assertEquals(1, columns.count { it.line.hardBreak })
        assertTrue(columns.map { it.line.rect.width }.distinct().size == 1)
        for (column in columns) {
            assertEquals(0f, column.line.rect.top)
            assertEquals(column.line.rect.height, column.line.verticalGlyphs.sumOf { it.rect.height.toDouble() }.toFloat(), .001f)
        }
    }

    @Test
    fun `内联方向字号字重颜色进入实际字形测量且不被相邻跨度吞并`() = fixture(
        "中<span style='text-orientation:upright;color:red'>AB</span>" +
            "<span style='text-orientation:sideways;font-size:12.75px;line-height:19px;font-weight:bold'>山</span>。",
        height = 400f,
    ) { f ->
        val glyphs = f.vertical.initialColumns.single().line.verticalGlyphs
        assertEquals(listOf(0f, 0f, 0f, 90f, 0f), glyphs.map { it.rotationDegrees })
        assertEquals(Color.Red, glyphs[1].layout.layoutInput.style.color)
        assertEquals(28.sp, glyphs[1].layout.layoutInput.style.lineHeight)
        assertEquals(20f, glyphs[1].rect.height)
        val small = glyphs[3]
        assertEquals(12.75.sp, small.layout.layoutInput.style.fontSize)
        assertEquals(19.sp, small.layout.layoutInput.style.lineHeight)
        assertEquals(FontWeight.Bold, small.layout.layoutInput.style.fontWeight)
        assertEquals(small.layout.getBoundingBox(0).width, small.rect.height, .001f)
        assertSame(glyphs.first().layout.layoutInput.fontFamilyResolver, small.layout.layoutInput.fontFamilyResolver)
    }

    @Test
    fun `混合英文小数字号和空格使用真实advance且旋转后保持字格居中`() = fixture(
        "次列乙B。A C<span style='font-size:12.75px'>Wi.</span>",
        "p { font-size:18.3px;line-height:28.8px;font-family:serif }", 500f,
    ) { f ->
        val column = f.vertical.initialColumns.single()
        val glyphs = column.line.verticalGlyphs
        val sideways = glyphs.filter { it.rotationDegrees == 90f }
        assertTrue(sideways.any { it.layout.multiParagraph.width - it.layout.getBoundingBox(0).width > .1f })
        assertEquals(1, sideways.count { text(it) == " " })
        assertTrue(sideways.filter { text(it) == " " }.all { it.rect.height > 0f })
        for (glyph in sideways) {
            val layout = glyph.layout
            val bounds = layout.getBoundingBox(0)
            assertEquals(bounds.width, glyph.rect.height, .001f)
            val center = Offset(bounds.center.x, layout.multiParagraph.height / 2f)
            val paintedCenter = glyph.origin + Offset(-center.y, center.x)
            assertEquals(glyph.rect.center.x, paintedCenter.x, .001f)
            assertEquals(glyph.rect.center.y, paintedCenter.y, .001f)
        }
        assertEquals(glyphs.sumOf { it.rect.height.toDouble() }.toFloat(), column.line.rect.height, .001f)
        assertEquals(f.horizontalLines().single().line.sourceRuns, column.line.sourceRuns)
        assertEquals(f.paragraph.sourceText, column.sourceText)
    }

    @Test
    fun `合并数字按真实小数行宽缩放且实际绘制框中心落在字格中心`() = fixture(
        "2024", "p { font-size:18.3px;line-height:11.25px;font-family:serif;text-combine-upright:digits }", 400f,
    ) { f ->
        val column = f.vertical.initialColumns.single().line
        val glyph = column.verticalGlyphs.single()
        val layout = glyph.layout
        val left = layout.getLineLeft(0)
        val right = layout.getLineRight(0)
        assertTrue(glyph.combined)
        assertTrue(layout.multiParagraph.width - (right - left) > .01f)
        assertEquals(column.rect.width, (right - left) * glyph.scale, .001f)
        assertEquals(glyph.rect.center.x, glyph.origin.x + (left + right) / 2f * glyph.scale, .001f)
        assertEquals(glyph.rect.center.y, glyph.origin.y + layout.multiParagraph.height / 2f * glyph.scale, .001f)
        assertEquals("2024", f.paragraph.sourceText)
    }

    @Test
    fun `明确小数行高不被混字体基线放大且混字号与图片取最大列宽`() {
        val body = "漢A<span style='font-family:serif;font-size:12.75px'>山B</span>。".repeat(8)
        fixture(body, "p { line-height:28.8px }", 120f) { f ->
            val original = f.horizontalLines()
            val columns = f.vertical.initialColumns
            assertTrue(columns.size > 1)
            assertTrue(columns.all { kotlin.math.abs(it.line.rect.width - 28.8f) < .001f })
            assertEquals(original.map { it.line.layoutStart to it.line.layoutEnd }, columns.map { it.line.layoutStart to it.line.layoutEnd })
            assertEquals(original.map { it.line.sourceRuns }, columns.map { it.line.sourceRuns })
            assertEquals(f.paragraph.sourceText, columns.joinToString("") { it.sourceText })
        }
        fixture("山<span style='font-size:30px;line-height:35.25px'>水</span>", "p { line-height:28.8px }", 400f) { f ->
            assertEquals(35.25f, f.vertical.initialColumns.single().line.rect.width, .001f)
        }
        fixture("山<img src='mark.png'/><span style='line-height:normal'></span>水", "p { line-height:28.8px }", 400f) { f ->
            val column = f.vertical.initialColumns.single()
            assertEquals(36f, column.line.rect.width, .001f)
            assertEquals(Size(36f, 12f), column.images.single().rect.size)
        }
    }

    @Test
    fun `段落或文本跨度的normal行高保留真实测量列宽`() {
        for (css in listOf("p { line-height:normal }", "p { line-height:28.8px } span { line-height:normal }")) {
            fixture("漢<span style='font-family:serif;font-size:38.75px'>山A</span>水".repeat(4), css, 120f) { f ->
                val original = f.horizontalLines()
                val columns = f.vertical.initialColumns
                val measured = original.maxOf { it.box.height }
                assertTrue(measured > 28.8f)
                assertTrue(columns.all { kotlin.math.abs(it.line.rect.width - measured) < .001f })
                assertEquals(original.map { it.line.sourceRuns }, columns.map { it.line.sourceRuns })
                assertEquals(f.paragraph.sourceText, columns.joinToString("") { it.sourceText })
            }
        }
    }

    @Test
    fun `all和digits将连续数字按四位分组并缩放真实横排TLR且none不合并`() {
        for (mode in listOf("all", "digits", "none")) fixture("202412345 山", "p { text-combine-upright:$mode }", 800f) { f ->
            val line = f.vertical.initialColumns.single().line
            val glyphs = line.verticalGlyphs
            if (mode == "none") {
                assertEquals(11, glyphs.size)
                assertTrue(glyphs.none { it.combined })
            } else {
                assertEquals(listOf("2024", "1234", "5", " ", "山"), glyphs.map(::text))
                assertEquals(2, glyphs.count { it.combined })
                for (glyph in glyphs.filter { it.combined }) {
                    assertEquals(20f, glyph.rect.height)
                    assertEquals(0f, glyph.rotationDegrees)
                    assertTrue(glyph.scale in 0f..1f)
                    val width = glyph.layout.getLineRight(0) - glyph.layout.getLineLeft(0)
                    assertTrue(width * glyph.scale <= line.rect.width + .001f)
                }
            }
        }
    }

    @Test
    fun `合并数字保留混色跨度且局部none会终止数字组`() {
        fixture("20<span style='color:red'>24</span>", "p { text-combine-upright:all }", 400f) { f ->
            val glyph = f.vertical.initialColumns.single().line.verticalGlyphs.single()
            assertEquals("2024", text(glyph))
            assertTrue(glyph.combined)
            assertTrue(glyph.layout.layoutInput.text.spanStyles.any { it.item.color == Color.Red && it.start == 2 && it.end == 4 })
        }
        fixture("2<span style='text-combine-upright:none'>0</span>24", "p { text-combine-upright:all }", 400f) { f ->
            assertEquals(listOf("2", "0", "24"), f.vertical.initialColumns.single().line.verticalGlyphs.map(::text))
        }
    }

    @Test
    fun `声明列高仅可容纳时使用且页余高重测不回写旧列`() = fixture("山".repeat(30),
        "p { height:60px }", 120f) { f ->
        val paragraph = f.vertical
        val before = paragraph.initialColumns
        val geometry = before.map { it.line.rect to it.line.verticalGlyphs }
        val room = paragraph.measure(100f)
        val short = paragraph.measure(40f)
        assertEquals(before.map { it.line.layoutStart to it.line.layoutEnd }, room.map { it.line.layoutStart to it.line.layoutEnd })
        assertTrue(short.size > before.size)
        assertEquals(geometry, before.map { it.line.rect to it.line.verticalGlyphs })
        assertNotSame(before.first().line.textLayout, short.first().line.textLayout)
        assertEquals(paragraph.sourceText, short.joinToString("") { it.sourceText })
        assertEquals(paragraph.firstOffset, short.first().line.firstOffset)
        assertEquals(paragraph.endOffset, short.last().line.endOffset)
    }

    @Test
    fun `长upright窄西文沿用TLR断行且实际advance可以超出给定列长而来源不丢失`() = fixture(
        "iiii ".repeat(80), "p { text-orientation:upright }", 120f,
    ) { f ->
        val original = f.horizontalLines()
        val columns = f.vertical.initialColumns
        assertEquals(original.map { it.line.layoutStart to it.line.layoutEnd }, columns.map { it.line.layoutStart to it.line.layoutEnd })
        assertTrue(columns.any { it.line.rect.height > f.box.height })
        assertTrue(columns.flatMap { it.line.verticalGlyphs }.all { it.rotationDegrees == 0f && it.rect.height == 20f })
        assertEquals(f.paragraph.text.text, columns.flatMap { it.line.verticalGlyphs }.joinToString("") { text(it) })
        assertEquals(f.paragraph.sourceText, columns.joinToString("") { it.sourceText })
        assertEquals(original.map { it.line.sourceRuns }, columns.map { it.line.sourceRuns })
    }

    @Test
    fun 竖排数字注音每四位合排且不拆组合键帽() = fixture(
        "<ruby>灯号<rt>1234567\uFE0F\u20E3</rt></ruby>",
        "rt {font-size:10px;text-combine-upright:digits}", 400f,
    ) { f ->
        val glyphs = f.vertical.initialColumns.single().line.verticalRubies.single().glyphs
        assertEquals(listOf("1234", "56", "7\uFE0F\u20E3"), glyphs.map(::text))
        assertEquals(listOf(true, true, false), glyphs.map { it.combined })
    }

    @Test
    fun 混合注音使用自身字向和字簇宽度且不占正文来源() = fixture(
        "前<ruby>港<rt>ga\u030cng</rt></ruby><ruby>灯台<rt>とうだい</rt></ruby>" +
            "<ruby>岬<rt style='text-orientation:sideways'>角</rt></ruby>" +
            "<ruby>塔<rt style='text-combine-upright:all'>AB</rt></ruby>后",
        "rt {font-size:10px}", 400f,
    ) { f ->
        val column = f.vertical.initialColumns.single()
        assertEquals("前港灯台岬塔后", column.sourceText)
        val (pinyin, kana, side, tower) = column.line.verticalRubies
        assertEquals(listOf("g", "a\u030c", "n", "g"), pinyin.glyphs.map(::text))
        assertEquals(listOf(0, 1, 3, 4), pinyin.glyphs.map { it.layoutStart })
        for (glyph in pinyin.glyphs) {
            assertEquals(90f, glyph.rotationDegrees)
            assertEquals(glyph.layout.getLineRight(0) - glyph.layout.getLineLeft(0), glyph.rect.height, .01f)
        }
        assertEquals(30f, (pinyin.glyphs.first().rect.top + pinyin.glyphs.last().rect.bottom) / 2f, .01f)
        assertTrue(kana.glyphs.all { it.rotationDegrees == 0f && it.rect.height == 10f })
        assertEquals(90f, side.glyphs.single().rotationDegrees)
        assertTrue(tower.glyphs.single().combined)
        assertEquals("AB", text(tower.glyphs.single()))
    }

    @Test
    fun `行内图片保留实际宽高与锚点且注音在基文对应列侧独立正立`() {
        for (position in listOf("over", "under")) fixture(
            "前<ruby>山水<rt style='font-size:10px'>shan</rt></ruby><img src='mark.png'/>後",
            "rt { ruby-position:$position; text-orientation:upright }", 400f,
        ) { f ->
            val measured = f.vertical.initialColumns.single()
            val line = measured.line
            assertEquals("前山水\uFFFC後", measured.sourceText)
            assertEquals(listOf("前", "山", "水", "後"), line.verticalGlyphs.map(::text))
            val image = measured.images.single()
            assertEquals(Size(36f, 12f), image.rect.size)
            assertNotNull(image.domPath)
            assertNotNull(image.cfi)
            val marker = line.sourceMarkers.single { it.kind == ReaderSourceMarkerKind.Image }
            assertEquals(marker.domPath, image.domPath)
            assertEquals(marker.firstOffset, image.anchorOffset)
            val ruby = line.verticalRubies.single()
            assertEquals(1, ruby.baseStart)
            assertEquals(3, ruby.baseEnd)
            assertEquals(listOf("s", "h", "a", "n"), ruby.glyphs.map(::text))
            assertTrue(ruby.glyphs.all { it.rotationDegrees == 0f && it.rect.height == 10f })
            val x = if (position == "over") line.rect.right else line.rect.left
            assertEquals(x, ruby.glyphs.first().rect.center.x)
            assertEquals(20f, ruby.glyphs.first().rect.top)
        }
    }

    @Test
    fun `生成内容折叠空白别名及换行只保留真实正文来源`() = fixture(
        "A <span>  </span><b> 𠮷</b><br/>末", "p::before { content:'引' }", 400f,
    ) { f ->
        val columns = f.vertical.initialColumns
        assertEquals("A 𠮷\n末", columns.joinToString("") { it.sourceText })
        assertEquals("引A 𠮷末", columns.flatMap { it.line.verticalGlyphs }.joinToString("") { text(it) })
        assertEquals(1, columns.first().line.sourceRuns.first().layoutStart)
        assertTrue(columns.flatMap { it.line.sourceRuns }.any { it.aliases.isNotEmpty() })
        assertEquals(f.horizontalLines().map { it.line.sourceMarkers }, columns.map { it.line.sourceMarkers })
    }

    @Test
    fun `正式列平移同时移动正文和注音字格原点且保持真实布局引用`() = fixture(
        "A<ruby>山<rt>ル</rt></ruby>2024", "p { text-combine-upright:all }", 400f,
    ) { f ->
        val source = f.vertical.initialColumns.single().line
        val delta = Offset(30f, 17f)
        val moved = source.translated(delta)
        assertEquals(source.rect.translate(delta), moved.rect)
        assertSame(source.textLayout, moved.textLayout)
        assertSame(source.sourceRuns, moved.sourceRuns)
        val before = source.verticalGlyphs + source.verticalRubies.flatMap { it.glyphs }
        val after = moved.verticalGlyphs + moved.verticalRubies.flatMap { it.glyphs }
        before.zip(after).forEach { (a, b) ->
            assertEquals(a.rect.translate(delta), b.rect)
            assertEquals(a.origin + delta, b.origin)
            assertSame(a.layout, b.layout)
            assertEquals(a.scale, b.scale)
            assertEquals(a.rotationDegrees, b.rotationDegrees)
        }
    }

    @Test
    fun `逐字真实布局阶段可协作取消且不改变已有来源行`() = fixture("山A𠮷2024".repeat(80), height = 240f) { f ->
        val lines = f.horizontalLines()
        var fullWork = 0
        VerticalParagraphLayout(measurer) { fullWork++ }.apply(f.paragraph, f.css, lines)
        val stop = CancellationException("停止竖排剩余字形测量")
        var partialWork = 0
        val actual = assertFailsWith<CancellationException> {
            VerticalParagraphLayout(measurer) {
                if (++partialWork >= fullWork / 2) throw stop
            }.apply(f.paragraph, f.css, lines)
        }
        assertSame(stop, actual)
        assertTrue(partialWork in 1 until fullWork)
        assertTrue(lines.all { it.line.verticalGlyphs.isEmpty() })
    }

    private fun fixture(body: String, css: String = "", height: Float = 120f, test: (Fixture) -> Unit) {
        withEpubBook(progressBookEntries(listOf("<p>$body</p>"), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            val p = checkNotNull(styleChapter(chapter).paragraph())
            val layout = ParagraphLayout(measurer, ChapterCfiIndex(chapter), { null })
            val content = InlineContent(0)
            p.children.forEach { append(it, p, content, layout) }
            val box = FlowBox(0f, 160f, p.style.height?.resolve(160f) ?: height, false)
            test(Fixture(layout, content.finish(), p.style, box))
        }
    }

    private fun append(node: StyledNode, owner: StyledElement, content: InlineContent, layout: ParagraphLayout) {
        if (node is StyledText) {
            content.addText(node.text, layout.span(owner.style, null), owner.style.whiteSpace, node.sourcePath)
            return
        }
        node as StyledElement
        if (node.style.display == CssDisplay.None) return
        val span = layout.span(node.style, null)
        when (node.tag) {
            "br" -> content.addBreak(span, node.sourcePath)
            "img" -> content.addImage(ResolvedImage("mark.png", null, Size(36f, 12f)), span, node.sourcePath)
            "rp" -> Unit
            "rt" -> content.captureRubyText(node.children.filterIsInstance<StyledText>().joinToString("") { it.text },
                RubyStyle(span, node.style.rubyPosition, node.style.rubyAlign, node.style.direction))
            else -> {
                if (node.tag == "ruby") content.openRuby()
                node.children.forEach { append(it, node, content, layout) }
                if (node.tag == "ruby") content.closeRuby()
            }
        }
    }

    private fun StyledElement.paragraph(): StyledElement? =
        if (tag == "p") this else children.filterIsInstance<StyledElement>().firstNotNullOfOrNull { it.paragraph() }

    private fun text(glyph: ReaderVerticalGlyph) = glyph.layout.layoutInput.text.text

    private class Fixture(val layout: ParagraphLayout, val paragraph: InlineParagraph, val css: CssStyle, val box: FlowBox) {
        val vertical = layout.vertical(paragraph, css, box)
        // 冻结初排只在作者声明 height 时使用列高，否则横排参考与竖排共用内容宽。
        fun horizontalLines() = layout.measure(paragraph, css, box.copy(width = if (css.height != null) box.height else box.width))
    }
}
