package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertNull

class AutoMarginLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val image = ImageBitmap(120, 160)

    @Test
    fun 百分宽居中面板只收紧内距造成的溢出且尊重最小宽度() {
        val body = "<section>甲</section>"
        fun panel(extra: String) = layout(body,
            "section{width:95%;margin:0 auto;border:1px solid;padding:0 20px;$extra}", 320).first.borders.single().rect
        val fitted = panel("")
        assertEquals(320f, fitted.width, .01f)
        assertEquals(160f, fitted.center.x, .01f)
        assertEquals(352f, panel("min-width:310px").width, .01f)
        assertEquals(346f, panel("margin-left:0").width, .01f)
        assertEquals(304f, panel("box-sizing:border-box").width, .01f)
    }

    @Test
    fun 窄屏只放宽收紧面板内的自动布局标签列约束() {
        val body = "<div><table><tr><td>标签</td><td>说明文字需要留出足够宽度供窄屏阅读</td></tr></table></div>"
        val css = "div{width:95%;margin:auto;padding:0 20px}table{width:100%;border-collapse:collapse}" +
            "td:first-child{min-width:150px;white-space:nowrap}"
        fun label(width: Int, extra: String = "") = layout(body, css + extra, width).first
            .tableFlowLines.single().cells.first().rect.width
        assertTrue(label(320) < 140f)
        assertTrue(label(320, "div{width:80%}") >= 150f)
        assertTrue(label(320, "td:first-child{white-space:normal}") >= 150f)
        assertTrue(label(900) >= 150f)
    }

    @Test
    fun 仅超宽居中面板按标签自然宽度为说明腾出空间() {
        val body = "<div><table><tr><td colspan='2'>属性表现</td></tr>" +
            "<tr><td class='label'>斗气强度</td><td>4<span>每一点体质提升100点气血，1点攻击，2点防御。</span></td></tr></table></div>"
        val css = "div{width:95%;max-width:450px;margin:0 auto;padding:20px;border:1px solid;font-size:.9em;line-height:1.8}" +
            "table{width:100%;border-collapse:collapse}td{padding:10px 15px;font-size:.95em;word-break:break-all}" +
            ".label{min-width:120px;white-space:nowrap}span{display:block;font-size:.8em}"
        for (width in listOf(320, 600)) {
            val page = layout(body, css, width).first
            val cells = page.tableFlowLines.single().cells
            val lines = page.tableLines
            // 表格沿用书内基准，窄屏只调整列宽，不缩小单元格文字。
            val size = 18f * .9f * .95f
            assertEquals(size, lines.first().textLayout.layoutInput.style.fontSize.value, .01f)
            assertEquals(size * .8f, lines.last().textLayout.layoutInput.style.fontSize.value, .01f)
            val label = cells[1].rect
            val description = cells[2].rect
            assertEquals(label.right, description.left, .01f)
            assertEquals(if (width == 320) 278f else 450f, label.width + description.width, .01f)
            if (width == 320) {
                assertTrue(label.width < description.width)
                assertEquals(5, lines.size)
            } else {
                // 自动列还会按自然宽度分配余量，min-width 只规定内容下限。
                assertTrue(label.width >= 120f + 2 * 15f)
                assertEquals(4, lines.size)
            }
        }
    }

    @Test
    fun 阅读模式下超宽居中面板保留内边距并按净宽排表() {
        val body = "<div><table><tr><td>属性</td></tr></table></div>"
        val css = "div{width:95%;max-width:450px;margin:0 auto;border:1px solid;border-radius:19px;" +
            "padding:20px;background:blue}table{width:100%;border-collapse:collapse}"
        for (width in listOf(320, 420, 600)) {
            val page = layout(body, css, width).first
            val panel = page.backgrounds.single().rect
            val cell = page.tableFlowLines.single().cells.single().rect
            val inset = 20f + 1f
            val expected = minOf(width.toFloat(), 450f + 2 * inset)
            assertEquals(expected, panel.width, .01f)
            assertEquals(width / 2f, panel.center.x, .01f)
            assertEquals(inset, cell.left - panel.left, .01f)
            assertEquals(inset, panel.right - cell.right, .01f)
            assertTrue(page.backgrounds.single().backgroundBox?.radius != null)
        }
    }

    @Test
    fun 多行标题和文字标签在不同屏幕密度下与完整单行字形逐像素一致() {
        val css = "h2,p{margin:16px 0 0;font-size:1em;line-height:130%;text-align:left}" +
            "b{font-size:1.2em}span{display:inline-block;padding:.2em .6em;font-size:.9em}"
        val cases = listOf(
            "<h2>第1章<br/><b>野画眉</b></h2>",
            "<h2>第1章<b>山林中的野画眉和春天的故事</b></h2>",
            "<h2>第1章<br/><br/><b>野画眉</b></h2>",
            "<h2 style='line-height:95%'>第1章<br/>野画眉</h2>",
            "<h2 style='text-align:center'>第1章<br/><b style='font-size:149%'>棺裂</b></h2>",
            "<p><span>地区</span> 美国 / 英国 - 剧情 / 科幻 / 悬疑</p>",
            "<p>电影 <span>地区</span> 美国 / 英国<br/>分类 <span>类型</span> 剧情 / 科幻</p>",
        )
        for (body in cases) {
            val page = layout(body, css, 256).first
            assertTrue(page.lines.size >= 2, body)
            assertTrue(page.textSlices.all { it.layout.lineCount == 1 }, body)
            assertEquals(page.lines.size + page.tableLines.size, page.textSlices.size, body)
            assertEquals(page.tableLines.size, page.textSlices.sumOf { it.layout.placeholderRects.size }, body)
            val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
            for (density in listOf(1f, 1.875f, 3f)) {
                val expected = ink(page, paint, density, true)
                assertTrue(expected.any { it != 0.toByte() })
                assertTrue(expected.contentEquals(ink(page, paint, density, false)), "$body 密度 $density")
            }
        }
    }

    private fun ink(page: ReaderPage, paint: ReaderPagePaint, factor: Float, reference: Boolean): ByteArray {
        val width = (page.viewportWidth * factor).toInt()
        val height = (page.viewportHeight * factor).toInt()
        return Surface.makeRasterN32Premul(width, height).use { surface ->
            CanvasDrawScope().draw(Density(factor), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(width.toFloat(), height.toFloat())) {
                scale(factor, pivot = Offset.Zero) {
                    // 参考图直接绘制完整单行，不经过引擎的行带裁剪。
                    if (reference) for (slice in page.textSlices) {
                        drawText(paint.layoutFor(slice.layout), topLeft = slice.origin + Offset(0f, slice.paintShiftYAt(density)))
                    } else drawReaderPage(page, paint)
                }
            }
            Bitmap().use { bitmap ->
                check(bitmap.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
                checkNotNull(bitmap.readPixels())
            }
        }
    }

    @Test
    fun 行首标签后的文字换行时续行不重复绘制首行笔画() {
        val value = " 美国 / 英国 - 剧情 / 科幻 / 悬疑"
        val css = "p{margin:0;line-height:1.6}span{display:inline-block;background:blue;color:white;" +
            "font-size:.9em;padding:.2em .6em;margin-right:.5em;border-radius:.4em}"
        for (align in listOf("left", "justify")) {
            val page = layout("<p><span>地区</span>$value</p>", css + "p{text-align:$align}", 256).first
            val slices = page.textSlices.filterNot { it.layout.layoutInput.text.text == "地区" }
            assertEquals(2, slices.size)
            assertEquals(1, slices.first().layout.placeholderRects.size)
            assertTrue(slices.last().layout.placeholderRects.isEmpty())
            assertEquals("地区$value", page.sourceText)
            for ((line, slice) in page.lines.zip(slices)) {
                assertEquals(1, slice.layout.lineCount)
                val original = line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)
                assertEquals(original, slice.layout.layoutInput.text.text)
                assertEquals(line.baseline, slice.origin.y + slice.layout.firstBaseline, .01f)
            }
        }
    }

    @Test
    fun 弹性卡片和行内标签按各自阅读字号换算内边距() {
        val body = "<div><section><h2>电影</h2><p><span>年份</span> 2010</p></section></div>"
        val css = "body,div{display:flex}div{width:100%;padding:1.5em}" +
            "section{background:white;padding:1.2em;border-radius:.8em;max-width:25em}p{margin:0}" +
            "h2{border-bottom:2px solid green;padding-bottom:.3em;font-size:1.4em}" +
            "span{display:inline-block;font-size:.9em;padding:.2em .6em;background:red;border-radius:.4em}"
        val page = layout(body, css).first
        val (card, label) = page.backgrounds.sortedBy { it.rect.left }
        assertEquals(30f, card.rect.left, .1f)
        assertEquals(24f, label.rect.left - card.rect.left, .1f)
        assertEquals(16f, card.backgroundBox?.radius?.insetRadiiX?.first()?.value)
        assertEquals(7.2f, checkNotNull(label.backgroundBox?.radius).insetRadiiX.first().value, .1f)
        val heading = page.lines.first()
        assertEquals(10.4f, page.borders.single().rect.bottom - heading.rect.bottom, .1f)
        val text = page.tableLines.single { it.textLayout.layoutInput.text.text == "年份" }
        assertEquals(10.8f, text.rect.left - label.rect.left, .1f)
        assertEquals(3.6f, text.rect.top - label.rect.top, .1f)
    }

    @Test
    fun 相对字号标题卡的边框留白和行内装饰按最终字号排布() {
        val css = """
            .card { margin:3.8em 0 2.5em; padding:.9em 1em .95em 1.1em; border-top:1px solid black;
                border-left:.24em solid #1598cf; font-size:1.35em; line-height:1.55; letter-spacing:.1em }
            .card::before { content:"ISAAC ASIMOV"; display:block; margin:0 0 .9em;
                font-size:.46em; line-height:1.2; letter-spacing:.16em }
            .card::after { content:""; display:block; width:3.2em; margin:.85em 0 0;
                border-top:.18em solid #d8a21b }
            .mark { display:inline-block; width:1em; height:1em; background:blue }
        """.trimIndent()
        val page = layout("<h2 class='card'>过去已死<span class='mark'></span></h2><p>正文</p>", css).first
        val card = page.borders.single { it.rect.width > 300f }.rect
        val rule = page.borders.single { it.rect.width < 100f }.rect
        assertEquals(102.6f, card.top, .01f)
        assertEquals(146.7f, card.height, .05f)
        assertEquals(36.18f, rule.left, .01f)
        assertEquals(86.4f, rule.width, .01f)
        assertEquals(4.86f, rule.height, .01f)
        val mark = page.backgrounds.single().rect
        assertEquals(27f, mark.width, .01f)
        assertEquals(27f, mark.height, .01f)
    }

    @Test
    fun 放大首字的软换行正文按原基线独绘且不裁掉首行() {
        val body = "<p><span>春</span>风穿过山谷来到河畔，屋檐下的燕子飞向远方。</p>"
        for (align in listOf("justify", "left")) {
            val css = "p{text-align:$align;text-indent:2em;line-height:1.6}span{font-size:2em;color:red}"
            val page = layout(body, css, 320).first
            assertTrue(page.lines.size > 1)
            assertEquals(40f, page.lines.first().rect.left, .51f)
            assertEquals(page.lines.size, page.textSlices.size)
            assertEquals(page.sourceText, page.textSlices.joinToString("") { it.layout.layoutInput.text.text })
            for ((line, slice) in page.lines.zip(page.textSlices)) {
                assertEquals(1, slice.layout.lineCount)
                assertEquals(line.baseline, slice.origin.y + slice.layout.firstBaseline, .01f)
            }
            val first = page.lines.first().rect
            assertTrue(page.textSlices.first().top <= first.top + .01f)
            assertTrue(page.textSlices.first().bottom >= first.bottom - .01f)
        }
    }

    @Test
    fun 混合字号的分行标题不按对齐方式或行数裁切字形() {
        val css = "h2{font-size:1em;line-height:130%;font-weight:900}h2 b{font-size:1.2em;color:#8a1111}"
        for (align in listOf("left", "right", "center")) {
            for (suffix in listOf("", "<br/>下篇")) {
                val page = layout("<h2>第1章<br/><b>野画眉</b>$suffix</h2>", css + "h2{text-align:$align}").first
                val names = if (suffix.isEmpty()) listOf("第1章", "野画眉") else listOf("第1章", "野画眉", "下篇")
                assertEquals(names, page.textSlices.map { it.layout.layoutInput.text.text })
                for ((line, slice) in page.lines.zip(page.textSlices)) {
                    assertEquals(line.rect.left, slice.origin.x, .01f)
                    assertEquals(line.baseline, slice.origin.y + slice.layout.firstBaseline, .01f)
                    assertTrue(slice.top <= slice.origin.y + slice.layout.getLineTop(0))
                    assertTrue(slice.bottom >= slice.origin.y + slice.layout.getLineBottom(0))
                }
            }
        }
    }

    @Test
    fun 混合字号标题自动换行也只绘制本行文字() {
        val page = layout("<h3>第一章<b>春天里的野画眉</b></h3>",
            "h3{font-size:1em;line-height:130%;text-align:left}b{font-size:1.2em}", 110).first
        assertTrue(page.lines.size > 1)
        assertTrue(page.textSlices.all { it.layout.lineCount == 1 })
        assertEquals(page.sourceText, page.textSlices.joinToString("") { it.layout.layoutInput.text.text })
    }

    @Test
    fun 章名大于行高时两行独绘并保留原段落基线() {
        val body = "<h2>第1章<br/> <b>棺裂</b></h2>"
        val css = "h2{font-size:.75em;line-height:130%;text-align:center}h2 b{font-size:149%;color:red}"
        val page = layout(body, css).first
        assertEquals(listOf("第1章", "棺裂"), page.textSlices.map { it.layout.layoutInput.text.text })
        for ((line, slice) in page.lines.zip(page.textSlices)) {
            assertTrue(slice.sourceLayout === line.textLayout)
            assertEquals(line.baseline, slice.origin.y + slice.layout.firstBaseline, .01f)
            assertTrue(slice.top <= slice.origin.y)
            assertTrue(slice.bottom >= slice.origin.y + slice.layout.size.height)
        }
        val normal = layout(body, css + "h2 b{font-size:100%}").first
        assertTrue(normal.textSlices.all { it.sourceLayout == null })
    }

    @Test
    fun 分行居中标题忽略正文继承缩进但保留自身缩进() {
        val body = "<h2>第一章<br/><b>压缩四千万</b></h2><p>正文</p>"
        val css = "body{text-indent:2em}h2{text-align:center;font-size:.9em}h2 b{font-size:1.3em}"
        val lines = layout(body, css).first.lines
        assertEquals(180f, lines[0].rect.center.x, .51f)
        assertEquals(180f, lines[1].rect.center.x, .51f)
        assertEquals(40f, lines[2].rect.left, .51f)
        val explicit = layout(body, css + "h2{text-indent:12px}").first.lines
        assertEquals(186f, explicit[0].rect.center.x, .51f)
        assertEquals(180f, explicit[1].rect.center.x, .51f)
        val inherited = layout(body, css + "h2{text-indent:inherit}").first.lines
        assertEquals(200f, inherited[0].rect.center.x, .51f)
        val left = layout(body, css + "h2{text-align:left}").first.lines
        assertEquals(40f, left[0].rect.left, .51f)
    }

    @Test
    fun 空标题的百分比上边距为背景书名留位且不累加正文段距() {
        val css = "h2{margin:70% auto auto}p{margin:1em 10%}"
        val page = layout("<h2 title='内容简介'></h2><p>简介</p>", css, 300).first
        assertEquals(210f, page.lines.single().rect.top, .1f)
        assertEquals("简介", page.sourceText)
    }

    @Test
    fun 右对齐段落的首行缩进只减少可用宽度() {
        val css = "p{margin:0 10%;text-align:right;text-indent:2em}"
        val page = layout("<p>—— Archer</p>", css, 300).first
        assertEquals(270f, page.lines.single().rect.right, .1f)
    }

    @Test
    fun 单字列卷名和外框按各自字号计算宽度与边距() {
        val css = "body{font-size:97%}div{width:4em;margin:0 1em 0 auto;border:1px dashed black}" +
            "h1{width:1em;font-size:.9em;margin:1em .6em 0 auto;line-height:100%}" +
            "p{width:1em;font-size:1.5em;margin:-1em 1.5em .5em auto;line-height:100%;text-align:right}"
        val page = layout("<div><h1>第一卷</h1><p>正文</p></div>", css).first
        val frame = page.borders.single().rect
        val authorSize = 18f * .97f
        assertEquals(4 * authorSize + 2f, frame.width, .01f)
        assertEquals(360f - authorSize, frame.right, .01f)
        assertEquals(5, page.lines.size)
        for (line in page.lines.takeLast(2)) {
            assertEquals(frame.left + 1f, line.rect.left, .01f)
            assertEquals(30f, line.rect.width, .01f)
        }
    }

    @Test
    fun 页首空格保留留白且居中扉页的空表格保留换行高度() {
        val body = "<p>  </p><div><table><tr><td><br/><br/><br/></td></tr></table>" +
            "<p>POLICE ACADEMY<br/>警校风云</p><table><tr><td>吕<br/>铮<br/>◎<br/>著</td></tr></table></div>"
        val css = "div{width:600px;height:800px;margin:auto}p{margin:0;text-align:center;text-indent:0}" +
            "table{margin:0 auto;border:1px solid black;border-collapse:collapse}td{padding:0;line-height:20px}"
        for (width in listOf(320, 640)) {
            val page = layout(body, css, width).first
            val (top, bottom) = page.borders
            assertTrue(top.rect.top > 0f)
            assertTrue(top.rect.height >= 60f)
            assertEquals(width / 2f, top.rect.center.x, .1f)
            assertEquals(width / 2f, bottom.rect.center.x, .1f)
            assertTrue(page.lines.all { it.rect.left >= 0f && it.rect.right <= width })
            assertEquals("POLICE ACADEMY\n警校风云吕\n铮\n◎\n著", page.sourceText.trim())
        }
    }

    @Test
    fun 居中定宽先扣边框内距再限宽且保留最小宽度与单侧溢出() {
        val css = "section{width:600px;margin:auto;padding:0 8px;border:2px solid}div{margin:0 5%;background:blue}"
        val body = "<section><div>甲</div></section>"
        val narrow = layout(body, css, 320).first
        assertEquals(320f, narrow.borders.single().rect.width, .01f)
        assertEquals(25f, narrow.backgrounds.single().rect.left, .01f)
        assertEquals(295f, narrow.backgrounds.single().rect.right, .01f)
        assertEquals(40f, layout(body, css, 700).first.borders.single().rect.left, .01f)
        for ((extra, expected) in listOf("min-width:350px" to 370f, "margin-left:0" to 620f, "width:110%" to 372f)) {
            val page = layout(body, css + "section{$extra}", 320).first
            assertEquals(expected, page.borders.single().rect.width, .01f, extra)
        }
    }

    @Test
    fun 定高流式外框多余补白不挤走末行且可容纳的定高仍留位() {
        val css = "section{height:800px}div{margin:12% 5%;padding:4px;border:1px solid}" +
            "p{margin:0;line-height:20px}"
        val body = "<section><div><p>甲</p><p>乙</p></div></section>"
        val page = layout(body, css, 320).first
        assertEquals("甲乙", page.sourceText)
        assertEquals(page.lines.last().rect.bottom + 5f, page.borders.single().rect.bottom, .1f)
        val short = layout(body + "<p>丙</p>", css + "section{height:200px}div{margin:0}", 320).first
        assertEquals(200f, short.lines.last().rect.top, .1f)
    }

    @Test
    fun 超宽居中页面外框随屏宽重排且不按固定高度追加空页() {
        val text = "制作说明中的文字应当完整显示在页面内。".repeat(3)
        val body = "<div class='frame'><div class='panel'>$text</div></div>"
        val css = ".frame{width:600px;height:800px;margin:auto}.panel{margin:12% 5%;background:blue}"
        val page = layout(body, css, 320).first
        assertEquals(text, page.sourceText)
        assertEquals(16f, page.backgrounds.single().rect.left, .1f)
        assertEquals(304f, page.backgrounds.single().rect.right, .1f)
        assertEquals(38.4f, page.backgrounds.single().rect.top, .1f)
        assertTrue(page.lines.size > 3)
        assertTrue(page.lines.all { it.rect.right <= 305f })
    }

    @Test
    fun 绝对定位标题内的卷号块按自身阅读字号换算列宽() {
        val css = "h1{position:absolute;top:35%;font-size:1.2em;text-align:center}" +
            "h1 span{display:block;width:1.2em;padding-right:.1em;font-size:.8em;background:orange}"
        val page = layout("<h1><span>第一卷</span>旧篇</h1>", css).first
        val badge = page.backgrounds.single().rect
        assertEquals(20f * 1.2f * .8f * 1.3f, badge.width, .01f)
        assertEquals(4, page.lines.size)
        assertEquals(badge.left, page.lines.last().rect.left, .51f)
    }

    @Test
    fun 单字宽标题的相对列宽和内边距跟随阅读字号() {
        val css = "h1{font-size:1em;width:1.1em;text-align:center;margin:0 auto;" +
            "padding:5em .1em 4em;background:black;color:white}"
        val page = layout("<h1>内容简介</h1>", css).first
        val rect = page.backgrounds.single().rect
        assertEquals(4, page.lines.size)
        assertEquals(26f, rect.width, .01f)
        assertEquals(180f, rect.center.x, .01f)
        assertEquals(100f, page.lines.first().rect.top - rect.top, .01f)
        assertEquals(80f, rect.bottom - page.lines.last().rect.bottom, .01f)
    }

    @Test
    fun 节号最大宽度按内容收紧且保留显式宽度和最小宽度() {
        val css = "h4{text-align:center;color:white;background:#7a5012;padding:8px 10px;" +
            "border-radius:5px;margin:0 auto;max-width:fit-content}"
        val body = "<h4>二</h4>"
        val page = layout(body, css).first
        val badge = page.backgrounds.single().rect
        assertEquals(180f, badge.center.x, .1f)
        assertEquals(page.lines.single().rect.width + 20f, badge.width, 1f)
        for (prefix in listOf("-moz-", "-webkit-")) {
            val style = css.replace("fit-content", "${prefix}fit-content") + "h4{box-sizing:border-box;width:100%}"
            assertEquals(badge, layout(body, style).first.backgrounds.single().rect)
        }
        fun width(rule: String) = layout(body, css + "h4{$rule}").first.backgrounds.single().rect.width
        assertEquals(32f, width("width:12px"), .1f)
        assertEquals(100f, width("min-width:80px"), .1f)
        assertEquals(360f, width("max-width:none"), .1f)
    }

    @Test
    fun 内容宽度的节号按文字和内边距居中且受最大宽度约束() {
        val css = "h2{display:block;width:fit-content;margin:2em auto 0;padding:2px 8px;" +
            "text-indent:0;font-size:1.3em;background:#8B4513;color:white}"
        val page = layout("<h2>一</h2>", css).first
        val badge = page.backgrounds.single().rect
        val line = page.lines.single().rect
        assertEquals(180f, badge.center.x, .1f)
        assertEquals(line.width + 16f, badge.width, 1f)
        assertEquals(badge.left + 8f, line.left, .1f)
        val limited = layout("<h2>一二三四五六</h2>", css + "h2{max-width:64px}").first
        assertEquals(80f, limited.backgrounds.single().rect.width, .1f)
        assertEquals("一二三四五六", limited.sourceText)
    }

    @Test
    fun `咸的玩笑单图按正文宽度居中且点击范围与绘制一致`() {
        val css = ".custom-image{width:80%;height:auto;display:block;margin:2em auto}"
        for (width in listOf(240, 360)) {
            val (page, index) = layout("<img class='custom-image' src='pic.jpg'/>", css, width)
            val rect = page.images.single().contentRect
            assertEquals(width * .1f, rect.left, .01f)
            assertEquals(rect.left, width - rect.right, .01f)
            assertEquals(rect.width * 4 / 3, rect.height, .01f)
            assertEquals(rect, page.hitTest(rect.center, index)?.rect)
            assertNull(page.hitTest(Offset(rect.left - 1f, rect.center.y), index))
        }
    }

    @Test
    fun `提升为独立块的自然宽图片优先分配自动边距而文中小图保留行内位置`() {
        val css = "p{text-indent:0;text-align:left;margin:0}img{display:inline;margin:0 auto;max-width:100%}"
        val body = "<p><img src='a.png'/></p><p><img src='b.png'/>文中</p>"
        val images = layout(body, css).first.images
        assertEquals(listOf(120f, 0f), images.map { it.contentRect.left })
    }

    @Test
    fun `嵌套标题和图片按父内容盒居中且背景边框随文字一起移动`() {
        val css = """
            div{width:240px;box-sizing:border-box;padding:18px;border:2px solid red;margin:0 auto}
            h2{width:calc(80% - 20px);margin-inline:auto;background:blue;text-align:left;text-indent:0}
            img{display:block;margin:0 auto}
        """.trimIndent()
        val page = layout("<div><h2>标题</h2><img src='pic.jpg'/></div>", css).first
        assertEquals(60f, page.borders.single().rect.left)
        assertEquals(110f, page.backgrounds.single().rect.left)
        assertEquals(110f, page.lines.single().rect.left, .01f)
        assertEquals(120f, page.images.single().contentRect.left)
    }

    @Test
    fun `单侧自动边距吸收剩余空间且逻辑方向和覆盖生效`() {
        val css = """
            div{width:100px;height:12px;margin:0 auto;background:blue}
            .a{margin-right:10%}
            .b{margin-left:12px}
            .c{direction:rtl;margin-inline-start:20px}
            .d{margin-left:0!important}
        """.trimIndent()
        val body = listOf("a", "b", "c", "d").joinToString("") { "<div class='$it'></div>" }
        assertEquals(listOf(224f, 12f, 240f, 0f), layout(body, css).first.backgrounds.map { it.rect.left })
    }

    @Test
    fun `按最终宽度和边框计算余量且不移动超宽或绝对定位块`() {
        val css = """
            div{height:12px;margin:0 auto;background:blue;position:relative}
            .a{width:90%;max-width:200px;border:2px solid red;padding:0 8px}
            .b{width:10%;min-width:100px}
            .c{width:400px}
            .d{width:200px;position:absolute}
        """.trimIndent()
        val body = listOf("a", "b", "c", "d").joinToString("") { "<div class='$it'></div>" }
        assertEquals(listOf(70f, 130f, 0f, 0f), layout(body, css).first.backgrounds.map { it.rect.left })
    }

    @Test
    fun `定宽表格和弹性容器只计算一次内外边距`() {
        val css = """
            table,div{width:180px;padding:0 10px;margin:0 auto;background:red;border-spacing:0}
            td{padding:0}
            table{margin-left:18px}
            div{display:flex}
        """.trimIndent()
        val page = layout("<table><tr><td>A</td></tr></table><div><span>B</span></div>", css).first
        assertEquals(listOf(28f, 90f), page.tableLines.map { it.rect.left })
    }

    @Test
    fun `继承自动外边距时按自己的包含块重算且不影响浮动和行内图`() {
        val css = """
            div{width:240px;margin:0 auto}
            h2{width:120px;margin:inherit;background:red}
            img{width:60px;margin:0 auto}
            .float{display:block;float:left}
        """.trimIndent()
        val body = "<div><h2>标题</h2></div><p><img src='a.png'/>A</p><img src='b.png' class='float'/>"
        val page = layout(body, css + "p{margin:0;text-indent:0;text-align:left}").first
        assertEquals(120f, page.backgrounds.single().rect.left)
        assertEquals(listOf(0f, 0f), page.images.map { it.contentRect.left })
    }

    @Test
    fun `横向弹性布局先分配自动外边距并保留独立图片`() {
        val body = "<div><h2>标题</h2><img src='pic.jpg'/></div>"
        val css = "div{display:flex;justify-content:flex-end}h2{width:80px;font-size:16px}" +
            "img{display:block;width:120px;margin:0 auto}"
        val (page, index) = layout(body, css)
        assertEquals(0f, page.tableLines.first().rect.left)
        val rect = page.images.single().contentRect
        assertEquals(160f, rect.left)
        assertEquals(rect, page.hitTest(rect.center, index)?.rect)
    }

    @Test
    fun `纵向弹性容器内定宽标题和图片可分别居中和靠右`() {
        val body = "<div><h2>标题</h2><img src='pic.jpg'/></div>"
        val css = "div{display:flex;flex-direction:column}h2{width:120px;margin:0 auto}" +
            "img{display:block;width:90px;margin-left:auto}"
        val page = layout(body, css).first
        assertEquals(120f, page.tableLines.first().rect.left)
        assertEquals(270f, page.images.single().contentRect.left)
    }

    @Test
    fun `标题和百分比图片同列时缩小图片并保留比例`() {
        val body = "<div><h2>正文一</h2><img src='pic.jpg'/></div>"
        val css = "div{display:flex;align-items:center;justify-content:center;text-align:center}" +
            "h2{font-size:44px;width:120px}img{display:block;width:80%;margin:2em auto}"
        val rect = layout(body, css).first.images.single().contentRect
        assertEquals(360f, rect.right, .02f)
        assertEquals(rect.width * 4 / 3, rect.height, .02f)
    }

    private fun layout(body: String, css: String, width: Int = 360): Pair<ReaderPage, ChapterCfiIndex> {
        val reset = "html,body,div,h2,img{margin:0;padding:0}"
        lateinit var result: Pair<ReaderPage, ChapterCfiIndex>
        withEpubBook(progressBookEntries(listOf(body), reset + css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, readerStyle = CssReaderStyle(fontSize = 20f),
                loadResource = book::readResource)
            val pages = paginateChapterWithImageMetadata(chapter, styled.root, width, 760, measurer,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication, imageFor = { image })
            result = pages.single() to ChapterCfiIndex(chapter)
        }
        return result
    }
}
