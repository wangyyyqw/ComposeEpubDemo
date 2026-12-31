package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.CssViewport
import dev.composeepub.demo.css.prepareStyledChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.drawPaperPage
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface

class OverlapPaintTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val paper = Rect(-12f, -32f, 228f, 368f)
    private val tile = Surface.makeRasterN32Premul(480, 240).use {
        it.canvas.clear(Color.Green.toArgb())
        it.makeImageSnapshot().toComposeImageBitmap()
    }

    @Test
    fun `扉页负边距白底遮住先前黑框的中段且保留上下边框`() {
        val page = pages("<div class='frame'><br/></div><div class='title'><p>书名</p></div>", """
            .frame{width:80px;height:280px;margin:8% auto 0;border:1px solid black}
            .title{margin:-225px auto 0;background:white;padding-bottom:40px}
            p{text-align:center}
        """).single()
        val frame = page.borders.single().rect
        val title = page.backgrounds.single().rect
        val x = (frame.left - paper.left).toInt()
        assertEquals(frame.bottom - 225f, title.top, .01f)
        pixels(page) { color ->
            assertEquals(Color.Black, color(x, 70))
            assertEquals(Color.White, color(x, 125))
            assertEquals(Color.Black, color(x, 250))
        }
    }

    @Test
    fun `阅读字号放大时大幅负上边距仍保留扉页黑框顶部竖线段`() {
        val reader = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f)
        val page = pages("<div class='frame'><br/></div><div class='title'><p>书名</p></div>", """
            .frame{width:80px;height:280px;margin:8% auto 0;border:1px solid black}
            .title{margin:-225px auto 0;background:white;padding-bottom:40px}
            p{text-align:center}
        """, reader = reader).single()
        val frame = page.borders.single().rect
        val title = page.backgrounds.single().rect
        val x = (frame.left - paper.left).toInt()
        assertEquals(282f, frame.height, .01f)
        assertEquals(frame.bottom - 225f, title.top, .01f)
        assertEquals(57f, title.top - frame.top, .01f)
        pixels(page) { color ->
            assertEquals(Color.Black, color(x, (frame.top - paper.top).toInt() + 20))
            assertEquals(Color.White, color(x, (title.top - paper.top).toInt() + 20))
            assertEquals(Color.Black, color(x, (frame.bottom - paper.top).toInt() - 20))
        }
    }

    @Test
    fun `阅读字号覆盖后标题外框保留作者纵向内边距与百分比外边距`() {
        val page = pages("<div><h1>甲</h1></div>",
            "div{margin:25% 0 0;padding:1em 0;background:blue}h1{font-size:150%;line-height:36px}",
            CssReaderStyle(fontSize = 20f)).single()
        val frame = page.backgrounds.single().rect
        assertEquals(54f, frame.top, .01f)
        assertEquals(16f, page.lines.single().rect.top - frame.top, .01f)
        assertEquals(30f, page.lines.single().textLayout.layoutInput.style.fontSize.value)
    }

    @Test
    fun `装饰标题按相邻自然字框补足间距且首行基线不变`() {
        val body = "第一卷<br/><span>无光之海</span>"
        val css = "h1,p{font-size:30px;line-height:26px}span{font-weight:400;padding:2px 4px;border-radius:5px}"
        val red = css + "span{background:red}"
        val plain = pages("<h1>$body</h1>", css).single()
        val title = pages("<h1>$body</h1>", red).single()
        val (first, next) = title.lines
        val background = title.backgrounds.single { it.inlineMetrics != null }.rect
        assertEquals(plain.lines.first().baseline, first.baseline)
        assertTrue(next.baseline - first.baseline > 26f)
        assertTrue(background.top >= first.baseline + first.textLayout.getCursorRect(0).bottom -
            first.textLayout.firstBaseline - 1f)
        assertEquals(26f, pages("<p>$body</p>", red).single().lines.first().rect.height, .01f)
        val loose = pages("<h1>$body</h1>", red + "h1{line-height:70px}").single()
        val opening = loose.lines.first()
        assertEquals(70f, opening.rect.height + opening.textTopTrim, .01f)
    }

    @Test
    fun `后一行行内红底保留文档绘制顺序`() {
        val page = pages("<h1>甲<br/><span>乙</span></h1>", """
            h1{font-size:30px;line-height:26px;text-align:center;color:black;margin:0}
            span{background:#ff0000;color:white;padding:0}
        """).single()
        val red = page.backgrounds.single { it.color == Color.Red }
        val steps = ReaderPaintPlan(page).stepsFor(null)
        val line1 = page.lines.first()
        val line2 = page.lines.last()
        val bgIndex = steps.indexOfFirst { it is ReaderPaintStep.Background && it.item.inlineMetrics != null }
        fun textIndex(order: Int) = steps.indexOfFirst { it is ReaderPaintStep.Text && it.order == order }
        assertTrue(bgIndex >= 0)
        assertTrue(textIndex(line1.paintOrder) < bgIndex, "第一行文字应先于后一行行内背景")
        assertTrue(bgIndex < textIndex(line2.paintOrder), "第二行行内背景应先于第二行文字")
        val left = (red.rect.left - paper.left).toInt() + 1
        val right = (red.rect.right - paper.left).toInt() - 1
        val top = (red.rect.top - paper.top).toInt() + 1
        val bottom = (red.rect.bottom - paper.top).toInt() - 1
        pixels(page) { color ->
            for (y in top..bottom) for (x in left..right) {
                val c = color(x, y)
                assertTrue(maxOf(c.red, c.green, c.blue) > 0.35f, "红底内 $x,$y 不应露出第一行字芯：$c")
            }
        }
    }

    @Test
    fun 表格和行内弹性项的第二行背景不盖住本行文字() {
        val text = "<span>OOOO<br/>OO</span>"
        val css = "*{font:24px/60px monospace}span{background:lime;padding:3px 0}"
        for (body in listOf("<table><tr><td>$text</td></tr></table>",
            "<p><i style='display:inline-flex'><b>$text</b></i></p>")) {
            val page = pages(body, css).single()
            val plan = ReaderPaintPlan(page)
            val backgrounds = page.backgrounds.filter { it.color == Color.Green }
            assertEquals(2, backgrounds.size, body)
            for (box in backgrounds) {
                val steps = plan.stepsFor(box.paintGroupId)
                val bg = steps.indexOfFirst { it is ReaderPaintStep.Background && it.item === box }
                val ink = steps.indexOfFirst { it is ReaderPaintStep.Text && it.order == box.inlineOrder }
                assertTrue(bg >= 0 && ink > bg, "行内背景必须先于所属行文字：$body")
            }
        }
    }

    @Test
    fun 浮动子页平移后行内背景和底边仍跟随所属文字行() {
        val page = pages("<p>前文</p><div><p><span>OOOO<br/>OO</span></p></div>", """
            *{font:24px/60px monospace}div{float:left;width:140px}
            span{background:lime;padding:3px 0;border-bottom:1px solid red}
        """).single()
        val orders = page.lines.takeLast(2).map { it.paintOrder }
        assertEquals(orders, page.backgrounds.mapNotNull { it.inlineOrder })
        assertEquals(orders, page.borders.mapNotNull { it.inlineOrder })
    }

    @Test
    fun `负边距普通背景位于图片下方而定位盒和合成组整体覆盖图片`() {
        val body = "<img src='tile.png'/><div></div>"
        for ((extra, expected) in listOf("" to Color.Green, "position:relative" to Color.Blue,
            "transform:translateX(1px)" to Color.Blue, "position:relative;z-index:-1" to Color.Green)) {
            val page = pages(body, "img{display:block;width:160px}div{margin-top:-40px;height:80px;background:blue;$extra}").single()
            pixels(page) { color ->
                assertEquals(expected, color(80, 100), extra)
                assertEquals(Color.Blue, color(190, 100), extra)
            }
        }
    }

    @Test
    fun `同级按层级和文档序绘制且后代不能越出父合成组`() {
        val body = "<div class='a'><div class='child'></div></div><div class='b'></div>"
        for ((level, expected) in listOf(2 to Color.Red, 1 to Color.Blue, -1 to Color.Blue)) {
            val page = pages(body, """
                div{position:relative;height:80px}
                .a{z-index:$level;background:yellow}
                .child{z-index:8;background:red}
                .b{z-index:1;margin-top:-40px;background:blue}
            """).single()
            pixels(page) { color ->
                assertEquals(Color.Red, color(60, 52))
                assertEquals(expected, color(60, 92))
            }
        }
    }

    @Test
    fun `半透明高层按z-index压在不透明低层背景上合成`() {
        val page = pages("<div class='low'></div><div class='high'></div>", """
            .low{position:absolute;left:20px;top:20px;width:100px;height:100px;
                z-index:1;background:#0000ff}
            .high{position:absolute;left:60px;top:60px;width:100px;height:100px;
                z-index:2;opacity:.5;background:#ff0000}
        """).single()
        pixels(page) { color ->
            assertEquals(Color.Blue, color(45, 70), "低层盒的非重叠部分")
            val overlap = color(90, 110)
            assertTrue(abs(overlap.red - .5f) < .01f && overlap.green < .01f &&
                abs(overlap.blue - .5f) < .01f, "叠色应为半红半蓝，实际为 $overlap")
            val highOnly = color(150, 100)
            assertTrue(abs(highOnly.red - 1f) < .01f &&
                abs(highOnly.green - .5f) < .01f && abs(highOnly.blue - .5f) < .01f,
                "高层盒单独覆盖纸色后应为半透明红，实际为 $highOnly")
        }
    }

    @Test
    fun `跨页续框和负下边距在滚动与分页模式保持同序`() {
        val pages = pages("<div class='frame'></div><div class='mask'></div>", """
            .frame{height:400px;margin-bottom:-30px;border:4px solid red;box-decoration-break:clone}
            .mask{height:60px;background:blue}
        """)
        assertEquals(2, pages.size)
        val scroll = ScrollChapterLayout.fromPages(0, pages).segments.last().content
        for (page in listOf(pages.last(), scroll)) {
            val y = (page.backgrounds.single().rect.top - paper.top).toInt()
            pixels(page) { color ->
                assertEquals(Color.Red, color(14, y - 6))
                assertEquals(Color.Blue, color(14, y + 6))
            }
        }
    }

    @Test
    fun 椭圆说明框仅改变底色轮廓且保留原行宽与字号() {
        val text = "测试文字".repeat(8)
        val body = "<div><p>$text</p><p>$text</p></div>"
        val css = "div{width:80%;margin:auto;padding:6px;background:red;text-align:center}p{font-size:12px;line-height:16px}"
        val plain = pages(body, css).single()
        val page = pages(body, css + "div{border-radius:50%}").single()
        val frame = page.backgrounds.single().rect
        assertEquals(plain.backgrounds.single().rect.width, frame.width, .01f)
        assertEquals(plain.sourceText, page.sourceText)
        assertEquals(plain.lines.map { it.rect }, page.lines.map { it.rect })
        for ((original, rounded) in plain.lines.zip(page.lines)) {
            assertEquals(original.textLayout.layoutInput.style.fontSize, rounded.textLayout.layoutInput.style.fontSize)
        }
        val x = (frame.left - paper.left).toInt() + 3
        val y = (frame.top - paper.top).toInt() + 3
        pixels(plain) { color -> assertEquals(Color.Red, color(x, y)) }
        pixels(page) { color ->
            assertEquals(Color.White, color(x, y))
            assertEquals(Color.Red, color((frame.center.x - paper.left).toInt(), y))
        }
    }

    @Test
    fun 章首通栏标题按实际外距进入页眉且保留文字坐标() {
        val css = "h1,div{margin:-28px -28px 20px;padding:48px 0 16px;text-align:center;background:blue}"
        val page = pages("<h1>1</h1><p>正文</p>", css).single()
        val plain = pages("<h1>1</h1><p>正文</p>", css + "h1{background:none}").single()
        assertEquals(plain.lines.map { it.rect }, page.lines.map { it.rect })
        val flush = pages("<h1>1</h1>", css + "h1{margin-top:-32px}").single()
        for (x in listOf(4, 235)) {
            pixels(page) { color ->
                assertEquals(Color.White, color(x, 3))
                assertEquals(Color.Blue, color(x, 4))
            }
            pixels(flush) { color -> assertEquals(Color.Blue, color(x, 0)) }
        }
        for (body in listOf("<div>卡片</div>", "<h1 style='margin-right:0'>窄标题</h1>",
            "<h1 style='border:1px solid red'>边框</h1>")) {
            pixels(pages(body, css).single()) { color -> assertEquals(Color.White, color(100, 0), body) }
        }
    }

    @Test
    fun 负边距按作者盒延伸且续框不侵入页眉() {
        val pages = pages("<h1>标题</h1>", """
            h1{margin:-12px -6px 0;padding:20px;height:410px;border:3px solid red;background:blue}
        """)
        assertEquals(2, pages.size)
        pixels(pages.first()) { color ->
            assertEquals(Color.White, color(5, 50))
            assertEquals(Color.Red, color(7, 50))
            assertEquals(Color.Red, color(232, 50))
            assertEquals(Color.White, color(100, 19))
            assertEquals(Color.Red, color(100, 21))
            assertEquals(Color.Blue, color(100, 26))
        }
        pixels(pages.last()) { color ->
            assertEquals(Color.White, color(7, 25))
            assertEquals(Color.Red, color(7, 38))
        }
    }

    @Test
    fun 单侧负边距保留另一侧留白且不能越出父盒裁剪() {
        for (overflow in listOf("visible", "hidden", "clip")) {
            val page = pages("<section><div></div></section>", """
                section{margin:0 10px;border:3px solid red;overflow:$overflow}
                div{height:60px;margin-left:-20px;margin-right:10px;background:blue}
            """).single()
            pixels(page) { color ->
                val open = overflow == "visible"
                assertEquals(if (open) Color.Blue else Color.White, color(8, 50), overflow)
                assertEquals(if (open) Color.Blue else Color.Red, color(23, 50))
                assertEquals(Color.Blue, color(40, 50))
                assertEquals(Color.White, color(210, 50))
            }
        }
    }

    @Test
    fun 浮动行内块和表格的底色与内容在同一层() {
        for (box in listOf("<div class='float'></div>", "<p><span></span></p>",
            "<table><tr><td>A</td></tr></table>")) {
            val page = pages("<section>$box</section><div class='mask'></div>", """
                section{height:80px}
                .float{float:left}span{display:inline-block}
                table{width:60px;border-spacing:0;margin:0}td{padding:0}
                .float,span,td{width:60px;height:40px;background:red}
                .mask{height:60px;margin-top:-75px;background:blue}
            """).single()
            assertTrue(page.backgrounds.size == 2, "$box " + page.backgrounds.map { it.rect })
            val overlap = page.backgrounds.single { it.color == Color.Red }.rect
                .intersect(page.backgrounds.single { it.color == Color.Blue }.rect)
            assertTrue(!overlap.isEmpty, box)
            pixels(page) { color ->
                val point = overlap.center - paper.topLeft
                assertEquals(Color.Red, color(point.x.toInt(), point.y.toInt()), box)
            }
        }
    }

    @Test
    fun 章首标题负外距只让背景伸入页眉且保留文字命中() {
        for (padding in listOf(0, 6, 28)) {
            pages("<h2>序言</h2>", "h2{margin:-20px 0 0;padding-top:${padding}px;background:blue}") { page, index ->
                assertEquals(-20f, page.backgrounds.single().rect.top, .01f)
                assertEquals(maxOf(0f, padding - 20f), page.lines.single().rect.top, .01f)
                val first = page.boundsForRange(0, 1).single()
                assertTrue(first.center.y > 0f)
                assertEquals(page.lines.single().sourceRuns.single().domPath, page.hitTest(first.center, index)?.point?.sourcePath)
                pixels(page) { color -> assertEquals(Color.Blue, color(60, 14)) }
            }
        }
    }

    @Test
    fun 负上边距目录首行注音完整绘制且正文位置不变() {
        val body = "<h2><ruby>目录<rt>directory</rt></ruby></h2>"
        for (margin in listOf("0", "-1em")) {
            val page = pages(body, "h2{font-size:20px;line-height:140%;margin:$margin 0 1em}").single()
            assertTrue(page.rubies.single().origin.y < 0f)
            assertEquals(0f, page.lines.first().rect.top, .01f)
            pixels(page) { color ->
                val ink = (12..100).any { x -> (10..31).any { y -> color(x, y) != Color.White } }
                assertEquals(margin == "-1em", ink, margin)
            }
        }
    }

    @Test
    fun 负边距透明组的背景与边框只合成一次() {
        val page = pages("<div></div><section></section>", """
            div{height:90px;background:red}
            section{height:60px;margin-top:-45px;opacity:.5;border:4px solid blue;background:blue}
        """).single()
        pixels(page) { color ->
            val mixed = color(14, 90)
            assertTrue(mixed.red in 0.48f..0.52f && mixed.blue in 0.48f..0.52f && mixed.green == 0f, "$mixed")
            assertEquals(mixed, color(60, 90))
        }
    }

    @Test
    fun `表格属性进入级联且间距在格间和外沿各计一次`() {
        val rows = "<tr><td>A</td><td>B</td></tr>".repeat(2)
        for ((attr, css, spacing) in listOf(
            Triple("10px", "", 10f to 10f), Triple(" 6.5 ", "", 6.5f to 6.5f),
            Triple("0", "", 0f to 0f), Triple("-1", "", 2f to 2f), Triple("10%", "", 2f to 2f),
            Triple("10f", "", 2f to 2f), Triple("10PX", "border-spacing:bad", 10f to 10f),
            Triple("10", "border-spacing:3px 7px", 3f to 7f),
            Triple("10px", "border-spacing:0", 0f to 0f),
            Triple("10px", "border-collapse:collapse", 0f to 0f),
        )) {
            val page = pages("<table cellspacing='$attr'>$rows</table>",
                "table{margin:0 auto;background:blue;$css}td{padding:0}").single()
            val cells = page.tableFlowLines.single().cells.map { it.rect }
            val table = page.backgrounds.first().rect
            assertEquals(108f, table.center.x, .01f)
            assertEquals(spacing.first, cells[1].left - cells[0].right, .01f, "$attr $css")
            assertEquals(spacing.second, cells[2].top - cells[0].bottom, .01f)
            assertEquals(spacing.first, cells[0].left - table.left, .01f)
            assertEquals(spacing.second, cells[0].top - table.top, .01f)
        }
    }

    @Test
    fun 重叠图片按可见层级命中且父盒外不可命中() {
        val body = "<section><img id='a' src='tile.png'/><img id='b' src='tile.png'/></section>"
        val css = """
            section{margin:0 20px;overflow:hidden}
            img{position:relative;display:block;width:160px;margin-left:-16px}
            #a{z-index:2}#b{z-index:1;margin-top:-40px}
        """
        pages(body, css) { page, index ->
            assertEquals(null, page.hitTest(Offset(10f, 60f), index))
            val hit = page.hitTest(Offset(40f, 60f), index)
            assertEquals(page.images.first().domPath, hit?.point?.sourcePath)
            assertEquals(20f, hit?.rect?.left)
        }
    }

    @Test
    fun 图文重叠按祖先层级与同级顺序命中() {
        for ((level, textWins) in listOf(2 to true, 1 to true, 0 to false, -1 to false)) {
            val body = "<img src='tile.png'/><div><p>山海</p></div>"
            pages(body, """
                img{display:block;width:120px;height:40px;position:relative;z-index:1}
                div{margin-top:-40px;position:relative;z-index:$level}
                p{position:relative;z-index:8;font:20px/40px sans-serif;background:blue}
            """) { page, index ->
                val rect = page.boundsForRange(0, 1).single()
                assertTrue(page.images.single().contentRect.contains(rect.center))
                pixels(page) { color ->
                    assertEquals(if (textWins) Color.Blue else Color.Green, color(100, 50), "层级 $level")
                }
                val hit = page.hitTest(rect.center, index)
                val expected = if (textWins) page.lines.single().sourceRuns.single().domPath else page.images.single().domPath
                assertEquals(expected, hit?.point?.sourcePath, "层级 $level")
            }
        }
    }

    @Test
    fun 禁用点击的上层图文保留选区且允许子元素恢复点击() {
        val body = "<img src='tile.png'/><p><span>山</span>海</p>"
        for (child in listOf("auto", "initial", "inherit", "unset", "invalid")) {
            pages(body, """
                img{display:block;width:120px;height:40px}
                p{margin-top:-40px;position:relative;opacity:0;font:20px/40px sans-serif;
                    --target:none;pointer-events:var(--target)}
                span{pointer-events:$child}
            """) { page, index ->
                for (view in listOf(page, ScrollChapterLayout.fromPages(0, listOf(page)).segments.single().content)) {
                    val (first, second) = view.boundsForRange(0, 2)
                    val bottom = view.images.single().domPath
                    val expected = if (child == "auto" || child == "initial") view.lines.single().sourceRuns.first().domPath else bottom
                    assertEquals(expected, view.hitTest(first.center, index)?.point?.sourcePath, child)
                    assertEquals(bottom, view.hitTest(second.center, index)?.point?.sourcePath, child)
                }
            }
        }
    }

    @Test
    fun 图片透明度与点击穿透分别生效() {
        for (effect in listOf("opacity:0", "pointer-events:none", "pointer-events:invalid")) {
            pages("<p>山</p><img src='tile.png'/>", """
                p{font:20px/40px sans-serif}
                img{position:relative;display:block;width:120px;height:40px;margin-top:-40px;$effect}
            """) { page, index ->
                val center = page.boundsForRange(0, 1).single().center
                assertTrue(page.images.single().contentRect.contains(center))
                val expected = if (effect == "pointer-events:none") page.lines.single().sourceRuns.single().domPath
                    else page.images.single().domPath
                assertEquals(expected, page.hitTest(center, index)?.point?.sourcePath, effect)
            }
        }
    }

    private fun pages(
        body: String, styles: String, reader: CssReaderStyle? = null,
        verify: ((ReaderPage, ChapterCfiIndex) -> Unit)? = null,
    ): List<ReaderPage> {
        val css = "html,body,div,h1,p,section,img{margin:0;padding:0} $styles"
        lateinit var result: List<ReaderPage>
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareStyledChapter(chapter, 16f, null, reader, book::readResource, null, {},
                CssViewport(IntSize(216, 344)))
            result = paginateChapterWithImageMetadata(chapter, styled.root, 216, 344, measurer,
                checkCancellation = {}, paperBounds = paper, layoutContract = ChapterLayoutContract.FrozenPublication) { tile }
            verify?.invoke(result.single(), ChapterCfiIndex(chapter))
        }
        return result
    }

    private fun pixels(page: ReaderPage, verify: ((Int, Int) -> Color) -> Unit) {
        Surface.makeRasterN32Premul(240, 400).use { surface ->
            val palette = ReaderPaintPalette(Color.White, Color.Black)
            val paint = prepareReaderPagePaint(page, palette, Rect(4f, 10f, 236f, 390f))
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 400f)) {
                drawPaperPage(page, 0f, -paper.topLeft, paint)
            }
            Bitmap().use { pixels ->
                check(pixels.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(pixels)) }
                verify { x, y -> Color(pixels.getColor(x, y)) }
            }
        }
    }
}
