package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 所有 ruby 均经过真实 EPUB、正式级联、分页与最终 TLR，不借能力探针代替生产。 */
class HorizontalRubyLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val base = "html,body,p,div { margin:0;padding:0 } p { font-size:20px;line-height:40px;font-family:monospace } "

    @Test
    fun 紧行高下多组上方注音不压前行且同一行只补一次间距() {
        val body = "<p>春夏秋冬<br/>山川日月<br/><ruby>东海<rt>云</rt></ruby><ruby>西山<rt>云</rt></ruby></p>"
        val css = "p{line-height:130%;text-align:center}rt{font-size:.5em}"
        val f = fixture(body, Options(css = css))
        val page = f.pages.single()
        val (first, previous) = page.lines
        assertEquals(26f, previous.baseline - first.baseline, .01f)
        assertEquals(2, page.rubies.size)
        val input = previous.textLayout.layoutInput
        val raw = measurer.measure(input.text.subSequence(previous.layoutStart, previous.layoutEnd - 1),
            style = input.style.copy(lineHeight = TextUnit.Unspecified), softWrap = false)
        val previousBottom = previous.baseline + raw.naturalFontExtents().descent
        for (ruby in page.rubies) {
            val top = ruby.origin.y + ruby.layout.firstBaseline - ruby.layout.naturalFontExtents().ascent
            assertEquals(previousBottom, top, .01f)
            assertEquals(10.sp, ruby.layout.layoutInput.style.fontSize)
        }
        val loose = fixture(body, Options(css = "p{line-height:60px}rt{font-size:.5em}")).pages.single()
        assertEquals(60f, loose.lines[2].baseline - loose.lines[1].baseline, .01f)
        assertSources(f)
    }

    @Test
    fun `独立多rt用空格合并且首个非空最终样式统领整串`() {
        val f = fixture("<p><ruby>山<rt> </rt><rt class='first'>shan</rt>水<rt class='last'>shui</rt></ruby></p>",
            Options(css = "rt.first { font-size:9px;color:red } rt.last { font-size:12.75px;color:blue }"))
        val ruby = f.pages.single().rubies.single()
        assertEquals("shan shui", ruby.layout.layoutInput.text.text)
        assertEquals(9.sp, ruby.layout.layoutInput.style.fontSize)
        assertEquals(Color.Red, ruby.layout.layoutInput.style.color)
        assertEquals("山水", f.text)
        assertSources(f)
    }

    @Test
    fun `单rtc内rt直接连接并采用rtc有效样式不采用子rt跨度`() {
        val f = fixture("<p><ruby><rb>星</rb><rb>河</rb><rtc><rt>xing</rt><rt class='last'>he</rt></rtc></ruby></p>",
            Options(css = "rtc { font-size:9px;color:red } rt.last { font-size:12.75px;color:blue }"))
        val ruby = f.pages.single().rubies.single()
        assertEquals("xinghe", ruby.layout.layoutInput.text.text)
        assertEquals(9.sp, ruby.layout.layoutInput.style.fontSize)
        assertEquals(Color.Red, ruby.layout.layoutInput.style.color)
        assertEquals("星河", f.text)
        assertSources(f)
    }

    @Test
    fun `rp隐藏与孤立注音不进入正文且孤立注音附着下一非空基文`() {
        val body = "<p>A<rt>orphan</rt><rp>(</rp><ruby>山<rt style='display:none'>hidden</rt>" +
            "<rp>)</rp></ruby><ruby><rt>empty</rt></ruby><ruby>水<rt> </rt></ruby>B</p>"
        val f = fixture(body)
        assertEquals("A山水B", f.text)
        // 冻结 TextAggregator.captureRubyText/closeRuby 保留 orphan，隐藏与空基文不产生额外对象。
        val ruby = f.pages.single().rubies.single()
        assertEquals("orphan", ruby.layout.layoutInput.text.text)
        assertEquals(1 to 2, ruby.baseStart to ruby.baseEnd)
        val withoutOrphan = fixture(body.replace("<rt>orphan</rt>", ""))
        assertEquals(f.text, withoutOrphan.text)
        assertTrue(withoutOrphan.pages.single().rubies.isEmpty())
        assertSources(f)
        assertSources(withoutOrphan)
    }

    @Test
    fun `显式block的rt及rtc和rp先提升正文而普通行内形式保留注音`() {
        val body = "<p>A<ruby>山<rp>(</rp><rt>shan</rt><rp>)</rp></ruby>" +
            "<ruby>水<rtc><rt>shui</rt></rtc></ruby>B</p>"
        val f = fixture(body, Options(css = "rt,rtc,rp { display:block }"))
        // 冻结 TextAggregator 在注音分支前处理 display:block；括号和注音文字均成为正文。
        assertEquals("A山(shan)水shuiB", f.text)
        assertTrue(f.pages.all { it.rubies.isEmpty() })
        val inline = fixture(body)
        assertEquals("A山水B", inline.text)
        assertEquals(listOf("shan", "shui"), inline.pages.single().rubies.map { it.layout.layoutInput.text.text })
        assertSources(f)
        assertSources(inline)
    }

    @Test
    fun `ruby内外待定空格不改变折叠来源且尾空格不进入基文范围`() {
        val f = fixture("<p>A <ruby> 漢 <rt>kan</rt></ruby> B</p>")
        val plain = fixture("<p>A <span> 漢 </span> B</p>")
        assertEquals("A 漢 B", f.text)
        assertEquals(plain.text, f.text)
        val page = f.pages.single()
        val ruby = page.rubies.single()
        assertEquals("漢", page.lines[ruby.lineIndex].textLayout.layoutInput.text.text.substring(ruby.baseStart, ruby.baseEnd))
        assertEquals(plain.pages.single().lines.map { it.sourceRuns }, page.lines.map { it.sourceRuns })
        val empty = fixture("<p>A <ruby><rt>x</rt></ruby> B</p>")
        assertEquals("A B", empty.text)
        assertTrue(empty.pages.single().rubies.isEmpty())
        assertSources(f)
        assertSources(empty)
    }

    @Test
    fun `生成前缀只影响布局坐标注音和基文不重编号`() {
        val f = fixture("<p><ruby>山<rt>shan</rt></ruby>後</p>", Options(css = "p::before { content:'引';color:blue }"))
        val page = f.pages.single()
        val ruby = page.rubies.single()
        assertEquals("山後", f.text)
        assertEquals(1, ruby.baseStart)
        assertEquals(2, ruby.baseEnd)
        assertEquals(0, page.lines.single().sourceRuns.first().firstOffset)
        assertSources(f)
    }

    @Test
    fun `over和under贴自身自然内容框且忽略注音行高`() {
        for (position in listOf("over", "under")) {
            val body = "<p><span style='font-size:40px'>大</span><ruby>山<rt>shan</rt></ruby></p>"
            val a = fixture(body, Options(css = "rt { ruby-position:$position;font-size:9.2px;line-height:normal }"))
            val b = fixture(body, Options(css = "rt { ruby-position:$position;font-size:9.2px;line-height:100px }"))
            val page = a.pages.single()
            val ruby = page.rubies.single()
            assertEquals(ruby.origin, b.pages.single().rubies.single().origin)
            assertEquals(TextUnit.Unspecified, ruby.layout.layoutInput.style.lineHeight)
            val host = page.lines[ruby.lineIndex]
            val baseRaw = naturalBase(host, ruby)
            val noteRaw = ruby.layout.naturalFontExtents()
            val baseline = host.textLayout.getLineBaseline(host.textLayout.getLineForOffset(host.layoutStart))
            val localY = if (position == "over") baseline - baseRaw.ascent - (ruby.layout.lastBaseline + noteRaw.descent)
                else baseline + baseRaw.descent - (ruby.layout.firstBaseline - noteRaw.ascent)
            assertEquals(localY + host.layoutOrigin.y, ruby.origin.y)
            assertTrue(baseRaw.ascent < host.baseline - host.rect.top)
        }
    }

    @Test
    fun `start按有效方向定位其余三种align镜像冻结居中行为`() {
        for (direction in listOf("ltr", "rtl")) for (align in listOf("start", "center", "space-between", "space-around")) {
            val f = fixture("<p><ruby>山水<rt>note</rt></ruby></p>",
                Options(css = "rt { direction:$direction;ruby-align:$align }"))
            val page = f.pages.single()
            val ruby = page.rubies.single()
            val host = page.lines[ruby.lineIndex]
            val left = host.textLayout.getBoundingBox(ruby.baseStart).left + host.layoutOrigin.x
            val right = host.textLayout.getBoundingBox(ruby.baseEnd - 1).right + host.layoutOrigin.x
            val slack = right - left - ruby.layout.multiParagraph.width
            val dx = if (align != "start") slack / 2f else if (direction == "rtl") slack else 0f
            assertEquals(left + dx, ruby.origin.x)
        }
    }

    @Test
    fun `分数注音用正式字体resolver及根Sp不重新整数化且不改变原行`() {
        val f = fixture("<p>A<ruby>BB<rt>HHH</rt></ruby>C</p>", Options(css = "rt { font-size:12.75px;font-style:italic;font-weight:bold }"))
        val plain = fixture("<p>A<span>BB</span>C</p>")
        val page = f.pages.single()
        val ruby = page.rubies.single()
        val input = ruby.layout.layoutInput
        assertEquals(12.75.sp, input.style.fontSize)
        assertTrue(input.text.spanStyles.isEmpty())
        assertSame(page.lines.single().textLayout.layoutInput.fontFamilyResolver, input.fontFamilyResolver)
        assertEquals(FontFamily.Monospace, input.style.fontFamily)
        assertEquals(plain.pages.single().lines.map { it.rect to it.baseline }, page.lines.map { it.rect to it.baseline })
        assertSources(f)
    }

    @Test
    fun `CJK快路径锁住ruby内部两侧gap并保留正负缩进及全字覆盖`() {
        for (indent in listOf(24, -12)) {
            val f = fixture("<p>山<ruby>川寒<rt>note</rt></ruby>雪石階前後映晨光山川寒雪石階前後映晨光</p>",
                Options(css = "p { text-align:justify;text-indent:${indent}px }", width = 187))
            val page = f.pages.first()
            val ruby = page.rubies.single()
            val host = page.lines[ruby.lineIndex]
            assertEquals(0, host.layoutStart)
            assertEquals(host.layoutEnd, host.textLayout.getLineEnd(0))
            val spacing = host.textLayout.layoutInput.text.spanStyles.filter { it.item.letterSpacing.value > 0f }
            assertTrue(spacing.isNotEmpty())
            assertTrue(spacing.none { it.start in ruby.baseStart - 1 until ruby.baseEnd })
            assertEquals(indent.toFloat(), host.rect.left)
            assertSources(f)
        }
    }

    @Test
    fun `跨行跨页注音仅起始行绘一次且不扩宽不扩高`() {
        val source = "山川寒雪石階前後映晨光".repeat(6)
        val f = fixture("<p><ruby>$source<rt>long note</rt></ruby></p>", Options(width = 100, height = 70))
        val plain = fixture("<p>$source</p>", Options(width = 100, height = 70))
        assertTrue(f.pages.size > 2)
        assertEquals(1, f.pages.sumOf { it.rubies.size })
        assertTrue(f.pages.drop(1).all { it.rubies.isEmpty() })
        assertEquals(plain.pages.map { it.firstOffset to it.endOffset }, f.pages.map { it.firstOffset to it.endOffset })
        assertEquals(plain.pages.flatMap { it.lines }.map { it.rect to it.baseline }, f.pages.flatMap { it.lines }.map { it.rect to it.baseline })
        assertSources(f)
    }

    @Test
    fun `硬换行只首行绘注音且嵌套和竖排保留各自真实注音载荷`() {
        val f = fixture("<p><ruby>山<br/>水<rt>note</rt></ruby>後</p>")
        assertEquals(2, f.pages.single().lines.size)
        assertEquals(1, f.pages.single().rubies.size)
        assertEquals(0, f.pages.single().rubies.single().lineIndex)
        assertEquals("山\n水後", f.text)
        val nested = fixture("<p><ruby>山<ruby>水<rt>inner</rt></ruby><rt>outer</rt></ruby></p>")
        assertEquals("山水", nested.text)
        val annotations = nested.pages.single().rubies
        assertEquals(listOf("inner", "outer"), annotations.map { it.layout.layoutInput.text.text })
        assertEquals(listOf(1 to 2, 0 to 2), annotations.map { it.baseStart to it.baseEnd })
        val unannotated = fixture("<p><ruby>山<ruby>水</ruby></ruby></p>")
        assertEquals(nested.text, unannotated.text)
        assertTrue(unannotated.pages.single().rubies.isEmpty())
        val vertical = fixture("<p><ruby>山<rt>note</rt></ruby></p>", Options(css = "p { writing-mode:vertical-rl }"))
        assertEquals("山", vertical.text)
        assertTrue(vertical.pages.single().rubies.isEmpty())
        assertEquals("note", vertical.pages.single().lines.flatMap { it.verticalRubies }
            .flatMap { it.glyphs }.joinToString("") { it.layout.layoutInput.text.text })
        assertSources(f)
        assertSources(nested)
        assertSources(unannotated)
        assertSources(vertical)
    }

    @Test
    fun `注音真实绘制主题重测像素变化且隐藏透明不复活`() {
        val f = fixture("<p><ruby>山<rt>HHH</rt></ruby></p>", Options(css = "p { padding-top:30px }"))
        val page = f.pages.single()
        val ruby = page.rubies.single()
        val palette = ReaderPaintPalette(Color.Black, Color.White)
        val paint = prepareReaderPagePaint(page, palette)
        val painted = paint.layoutFor(ruby.layout)
        assertNotSame(ruby.layout.multiParagraph, painted.multiParagraph)
        assertGeometry(ruby.layout, painted)
        assertTrue(notePixels(page, ruby, paint) > 0)
        for (hidden in listOf("visibility:hidden", "color:transparent")) {
            val hiddenPage = fixture("<p><ruby>山<rt style='$hidden'>HHH</rt></ruby></p>",
                Options(css = "p { padding-top:30px }" )).pages.single()
            val hiddenRuby = hiddenPage.rubies.single()
            val themed = prepareReaderPagePaint(hiddenPage, palette)
            assertEquals(0f, themed.layoutFor(hiddenRuby.layout).layoutInput.style.color.alpha)
            assertEquals(0, notePixels(hiddenPage, hiddenRuby, themed))
        }
        assertSources(f)
    }

    @Test
    fun `作者整页背景仍保留注音显式颜色策略`() {
        val f = fixture("<p><ruby>山<rt style='color:black'>HHH</rt></ruby></p>",
            Options(css = "body { background:black } p { padding-top:30px }"))
        val page = f.pages.single()
        val ruby = page.rubies.single()
        val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.White))
        assertSame(ruby.layout, paint.layoutFor(ruby.layout))
        assertEquals(Color.Black, paint.layoutFor(ruby.layout).layoutInput.style.color)
    }

    @Test
    fun `连续ruby与补充平面基文保持UTF16及不同视口的同一DOM锚点`() {
        val body = "<p>前<ruby>𠮷山<rt>yoshi</rt></ruby><ruby>水😀<rt>water</rt></ruby>" + "後".repeat(18) + "</p>"
        val narrow = fixture(body, Options(width = 100, height = 70))
        val wide = fixture(body, Options(width = 200, height = 70))
        assertEquals("前𠮷山水😀" + "後".repeat(18), narrow.text)
        assertEquals(narrow.text, wide.text)
        assertEquals(2, narrow.pages.sumOf { it.rubies.size })
        assertEquals(2, wide.pages.sumOf { it.rubies.size })
        val index = ChapterCfiIndex(narrow.chapter)
        val path = listOf(1, 0, 1, 0)
        val anchor = assertNotNull(index.pointAt(path, 2))
        assertNotNull(narrow.coordinates.ratioForCfi(anchor))
        assertEquals(narrow.coordinates.ratioForCfi(anchor), wide.coordinates.ratioForCfi(anchor))
        assertSources(narrow)
        assertSources(wide)
    }

    @Test
    fun `仅注音空ruby和仅rp不产生正文或悬空绘制对象`() {
        for (body in listOf("<p><ruby><rt>note</rt></ruby></p>", "<p><ruby/></p>", "<p><rp>(</rp><rt>note</rt><rp>)</rp></p>")) {
            val f = fixture(body)
            assertEquals("", f.text)
            assertTrue(f.pages.single().rubies.isEmpty())
            assertTrue(f.pages.single().lines.isEmpty())
        }
    }

    private fun naturalBase(host: ReaderLine, ruby: ReaderRuby): NaturalFontExtents {
        val input = host.textLayout.layoutInput
        return measurer.measure(input.text.subSequence(ruby.baseStart, ruby.baseEnd),
            style = input.style.copy(lineHeight = TextUnit.Unspecified), softWrap = false,
            density = input.density, layoutDirection = input.layoutDirection).naturalFontExtents()
    }

    private fun assertSources(f: Fixture) {
        assertEquals(f.coordinates.text, f.text)
        val cfi = ChapterCfiIndex(f.chapter)
        for (page in f.pages) {
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            for (offset in page.firstOffset until page.endOffset) {
                val rect = page.boundsForRange(offset, offset + 1).singleOrNull() ?: continue
                val hit = assertNotNull(page.hitTest(rect.center, cfi))
                val expected = if (offset > 0 && f.text[offset].isLowSurrogate() && f.text[offset - 1].isHighSurrogate()) offset - 1 else offset
                assertEquals(expected, hit.offset)
                assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
            }
            for (ruby in page.rubies) {
                val host = page.lines[ruby.lineIndex]
                assertTrue(ruby.baseStart in host.layoutStart until host.layoutEnd)
                assertTrue(ruby.baseEnd <= host.layoutEnd)
            }
        }
    }

    private fun assertGeometry(a: TextLayoutResult, b: TextLayoutResult) {
        assertEquals(a.layoutInput.text.text, b.layoutInput.text.text)
        assertEquals(a.lineCount, b.lineCount)
        for (line in 0 until a.lineCount) {
            assertEquals(a.getLineStart(line), b.getLineStart(line))
            assertEquals(a.getLineEnd(line), b.getLineEnd(line))
            assertEquals(a.getLineBaseline(line), b.getLineBaseline(line))
        }
        for (offset in a.layoutInput.text.indices) assertEquals(a.getBoundingBox(offset), b.getBoundingBox(offset))
    }

    private fun notePixels(page: ReaderPage, ruby: ReaderRuby, paint: ReaderPagePaint): Int {
        val image = render(page, paint)
        val raw = ruby.layout.naturalFontExtents()
        val top = (ruby.origin.y + ruby.layout.firstBaseline - raw.ascent).toInt().coerceAtLeast(0)
        val bottom = (ruby.origin.y + ruby.layout.lastBaseline + raw.descent).toInt().coerceAtMost(image.height)
        return (top until bottom).sumOf { y -> (0 until image.width).count { x -> image.getRGB(x, y) != Color.Black.toArgb() } }
    }

    private fun render(page: ReaderPage, paint: ReaderPagePaint): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(paint.palette.background)
                drawReaderPage(page, paint)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }

    private fun fixture(body: String, options: Options = Options()): Fixture {
        lateinit var result: Fixture
        withEpubBook(progressBookEntries(listOf(body), base + options.css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            result = Fixture(chapter, paginateChapter(chapter, styled, options.width, options.height, measurer, trimTextEdges = false),
                ChapterTextCoordinates(chapter, styled))
        }
        return result
    }

    private data class Options(val css: String = "", val width: Int = 240, val height: Int = 200)
    private data class Fixture(val chapter: EpubChapter, val pages: List<ReaderPage>, val coordinates: ChapterTextCoordinates) {
        val text get() = pages.joinToString("") { it.sourceText }
    }
}
