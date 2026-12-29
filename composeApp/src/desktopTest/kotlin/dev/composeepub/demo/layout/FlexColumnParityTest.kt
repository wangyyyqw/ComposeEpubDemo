package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FlexColumnParityTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val image = ImageBitmap(64, 32)

    @Test
    fun 弹性项自动宽度只对首行计入固定缩进() {
        val css = "div{display:flex;flex-direction:column;align-items:center}" +
            "p{text-indent:2em;text-align:center;background:red}"
        fun paragraph(text: String, extra: String = "") =
            render("<div><p>$text</p></div>", css + extra).single()
        val auto = paragraph("春风拂面")
        assertEquals(1, auto.tableLines.size)
        val width = auto.backgrounds.single().rect.width
        assertEquals(auto.tableLines.single().rect.width + 20f, width, 1f)
        assertEquals(width - 20f, paragraph("春风拂面", "p{text-indent:20%}").backgrounds.single().rect.width, .01f)
        assertEquals(width, paragraph("春<br/>春风吹拂湖面").backgrounds.single().rect.width, .01f)
        assertEquals(30f, paragraph("春风拂面", "p{width:30px}").backgrounds.single().rect.width, .01f)
    }

    @Test
    fun 各弹性行独立对齐首行基线并留足上下内外边距() {
        val css = ".row{display:flex;flex-wrap:wrap;align-items:baseline;row-gap:4px}" +
            ".row>span{width:100px;background:red}.big{font-size:20px;line-height:24px;padding-top:4px}" +
            ".small{padding-bottom:18px;margin-top:2px}"
        val pair = "<span class='small'>小</span><span class='big'>大</span>"
        val page = render("<div class='row'>$pair$pair</div><p>后</p>", css).single()
        val lines = page.tableLines
        assertEquals("小大小大后", page.sourceText)
        assertEquals(4, lines.size)
        for ((small, big) in lines.chunked(2)) {
            assertEquals(big.baseline, small.baseline, .01f)
            assertTrue(small.rect.top > big.rect.top)
        }
        val frames = page.backgrounds.map { it.rect }
        assertEquals(4f, frames[3].top - frames[0].bottom, .01f)
        assertTrue(page.lines.single().rect.top >= frames.maxOf { it.bottom } - .01f)
    }

    @Test
    fun 图文子项与嵌套卡片按各自第一行基线对齐() {
        val css = ".row{display:flex;align-items:baseline}.card{display:flex;padding-top:6px}" +
            ".card b{font-size:18px;line-height:22px}img{width:24px;height:20px}"
        val html = "<div class='row'><span>甲</span><div class='card'><b>乙</b></div>" +
            "<img src='cover.png'/><span style='align-self:flex-start'>丙</span></div>"
        val page = render(html, css).single()
        val text = page.tableLines.single { it.label == "甲" }
        assertEquals(page.tableLines.single { it.label == "乙" }.baseline, text.baseline, .01f)
        assertEquals(text.baseline, page.images.single().contentRect.bottom, .01f)
        assertTrue(page.tableLines.single { it.label == "丙" }.baseline < text.baseline)
    }

    @Test
    fun 内层弹性卡片按直接父级的确定内容宽高计算百分比() {
        val css = ".row{display:flex;width:200px;height:80px;align-items:flex-start}" +
            ".card{display:flex;width:60%;height:75%;box-sizing:border-box;padding:6px;border:2px solid blue}" +
            ".card b{width:50%;height:50%;background:red}"
        val html = "<div class='row'><div class='card'><b>书</b></div></div>"
        val page = render(html, css).single()
        val card = page.borders.single().rect
        val child = page.backgrounds.single().rect
        assertEquals(120f, card.width, .01f)
        assertEquals(60f, card.height, .01f)
        assertEquals(52f, child.width, .01f)
        assertEquals(22f, child.height, .01f)
        assertEquals(card.left + 8f, child.left, .01f)
        assertEquals(card.top + 8f, child.top, .01f)
    }

    @Test
    fun 弹性分配完成后子项内的行内盒和图片使用格位终宽与确定高() {
        val css = ".row{display:flex;width:200px;gap:8px;align-items:flex-start}.label{width:72px}" +
            ".item{flex:1;height:60px;background:blue}.item b{display:inline-block;width:50%;height:50%}" +
            "img{width:25%;height:50%;margin:0 6px;vertical-align:middle}"
        val html = "<div class='row'><span class='label'>前</span>" +
            "<span class='item'><b>甲</b><img src='cover.png'/>乙</span></div>"
        val page = render(html, css).single()
        val frame = page.backgrounds.single().rect
        val box = page.inlineBoxes.single().rect
        val image = page.images.single().contentRect
        assertEquals(120f, frame.width, .01f)
        assertEquals(60f, box.width, .01f)
        assertEquals(30f, box.height, .01f)
        assertEquals(30f, image.width, .01f)
        assertEquals(30f, image.height, .01f)
        assertEquals(6f, image.left - box.right, .01f)
        assertTrue(image.right <= frame.right && image.bottom <= frame.bottom)
    }

    @Test
    fun 块级弹性容器内的嵌套卡片保留图片和右侧标签间距() {
        for (display in listOf("flex", "inline-flex")) {
            val css = ".row{display:flex;width:200px}.card{display:$display;width:60%;justify-content:space-between}" +
                ".card img{width:25%}.card b{width:20px;background:red}"
            val html = "<div class='row'><span style='width:40px'>甲</span>" +
                "<span class='card'><img src='cover.png'/><b>乙</b></span><span>丙</span></div>"
            val page = render(html, css).single()
            assertEquals(30f, page.images.single().contentRect.width, .01f)
            assertEquals(40f, page.images.single().contentRect.left, .01f)
            assertEquals(140f, page.backgrounds.single().rect.left, .01f)
            withEpubBook(progressBookEntries(listOf(html), css)) { book ->
                val chapter = book.loadChapter(0)
                val source = ChapterTextCoordinates(chapter, styleChapter(chapter, book::readResource)).text
                assertEquals(source, page.sourceText)
                val image = page.images.single()
                assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
                assertEquals(source.indexOf('乙'), page.tableLines.single { it.label == "乙" }.firstOffset)
            }
        }
    }

    @Test
    fun 表格和弹性格内右对齐图文的左右外边距不重复也不遗漏() {
        val image = "<img src='cover.png' style='width:20px;margin:0 5px'/>"
        val css = ".row{display:flex;width:200px}table{width:200px;border-spacing:0}" +
            ".item{width:160px;text-align:right}"
        for (html in listOf(
            "<div class='row'><span class='item'>甲$image${image}乙</span></div>",
            "<table><tr><td class='item'>甲$image${image}乙</td></tr></table>",
        )) {
            val page = render(html, css).single()
            val (a, b) = page.images.map { it.contentRect }
            val line = page.tableLines.single()
            val end = line.textLayout.getBoundingBox(3).translate(line.layoutOrigin)
            assertEquals(10f, b.left - a.right, .5f)
            assertEquals(5f, end.left - b.right, .5f)
            assertEquals(20f, a.width, .01f)
        }
    }

    @Test
    fun 横向拉伸和纵向分配后按剩余内容高换算百分比图片() {
        for ((axis, rule) in listOf("row" to "margin:10px 0", "column" to "flex:1;min-height:0")) {
            val css = ".row{display:flex;flex-direction:$axis;height:80px}.head{height:20px;flex:none}" +
                ".item{$rule;padding:5px;background:red}img{width:30px;height:calc(50% - 2px)}"
            val html = "<div class='row'><span class='head'>甲</span>" +
                "<span class='item'>乙<img src='cover.png'/></span></div>"
            val page = render(html, css).single()
            assertEquals(60f, page.backgrounds.single().rect.height, .01f, axis)
            assertEquals(23f, page.images.single().contentRect.height, .01f, axis)
        }
    }

    @Test
    fun 纵向卡片分到剩余高度后重新计算嵌套弹性子项() {
        val css = ".row{display:flex;flex-direction:column;height:80px}.head{height:20px;flex:none}" +
            ".item{display:flex;flex:1;min-height:0;padding:5px}.item b{height:50%;background:red}"
        val html = "<div class='row'><span class='head'>甲</span><div class='item'><b>乙</b></div></div>"
        val page = render(html, css).single()
        assertEquals("甲乙", page.sourceText)
        val child = page.backgrounds.single().rect
        assertEquals(25f, child.top, .01f)
        assertEquals(25f, child.height, .01f)
    }

    @Test
    fun 嵌套卡片跨页保持分栏边框和连续原文且短侧栏只出现一次() {
        val labels = (1..26).map { "T$it" }
        val blocks = labels.joinToString("") { "<p>$it</p>" }
        val html = "<p>前</p><div class='row'><div class='card'>$blocks</div><div class='side'>侧</div></div><p>后</p>"
        val css = ".row{display:flex;gap:10px}.card{flex:1;padding:3px;border:2px solid red;box-decoration-break:slice}" +
            ".card p{background:yellow}.side{width:50px;background:blue}"
        val pages = render(html, css)
        assertEquals("前" + labels.joinToString("") + "侧后", pages.joinToString("") { it.sourceText })
        assertTrue(pages.zipWithNext().all { (a, b) -> a.endOffset == b.firstOffset })
        val parts = pages.filter { it.borders.isNotEmpty() }
        assertTrue(parts.size >= 3)
        val side = pages.flatMap { it.tableLines + it.lines }.single { it.label == "侧" }
        assertEquals(190f, side.rect.left, .01f)
        assertEquals(labels, pages.flatMap { it.lines }.map { it.label }.filter { it.startsWith("T") })
        for ((i, page) in parts.withIndex()) {
            val border = page.borders.single()
            assertEquals(180f, border.rect.width, .01f)
            assertTrue(!border.clone)
            assertEquals(i == 0, border.starts)
            assertEquals(i == parts.lastIndex, border.ends)
            assertTrue(border.rect.top >= 0f && border.rect.bottom <= 100f)
            assertTrue(page.lines.filter { it.label.startsWith("T") }.all {
                it.rect.left == 5f && it.rect.top >= border.rect.top && it.rect.bottom <= border.rect.bottom
            })
        }
    }

    @Test
    fun 两个嵌套图文栏可并行续页且保留每个字符的定位() {
        val left = (1..25).joinToString("") { "<p>L$it</p>" }
        val right = (1..16).joinToString("") { "<p>R$it</p>" }
        val html = "<div class='row'><section>$left</section><section>$right</section></div>"
        val css = ".row{display:flex;gap:8px}section{flex:1;padding:2px}section p{background:yellow}"
        val pages = render(html, css)
        withEpubBook(progressBookEntries(listOf(html), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            val index = ChapterCfiIndex(chapter)
            val source = ChapterTextCoordinates(chapter, styleChapter(chapter)).text
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertTrue(pages.size >= 3)
            assertTrue(pages.take(2).all { page -> page.lines.any { it.label.startsWith("R") } })
            val locations = ChapterPageIndex(chapter, pages)
            for ((number, page) in pages.withIndex()) for (line in page.lines) {
                assertEquals(number, locations.pageForCfi(assertNotNull(line.firstCfi)))
                assertEquals(if (line.label.startsWith("R")) 126f else 2f, line.rect.left, .01f)
                assertEquals(line.label, source.substring(line.firstOffset, line.endOffset))
                val hit = assertNotNull(page.hitTest(line.rect.center, index))
                assertEquals(line.sourceRuns.first().domPath, hit.point?.sourcePath)
            }
        }
    }

    @Test
    fun 跨页卡片中的浮动图片只收窄本栏且后续页恢复栏宽() {
        val text = "图文混排".repeat(120)
        val css = ".row{display:flex;gap:8px}.card{width:160px;padding:2px;border:1px solid red}" +
            ".side{flex:1}img{float:left;width:50px;height:36px;margin-right:6px}"
        val html = "<div class='row'><div class='card'><p><img src='cover.png'/>$text</p></div>" +
            "<span class='side'>旁注</span></div><p>后</p>"
        val pages = render(html, css)
        val image = pages.flatMap { it.images }.single()
        val first = pages.first()
        assertEquals(3f, image.rect.left, .01f)
        assertEquals(174f, first.tableLines.single { it.label == "旁注" }.rect.left, .01f)
        assertTrue(first.lines.first().rect.left >= 59f)
        assertTrue(first.lines.any { it.rect.top >= image.rect.bottom && it.rect.left == 3f })
        assertEquals(3f, pages[1].lines.first().rect.left, .01f)
        assertTrue(pages.all { page -> page.lines.all { it.rect.bottom <= 100f } })
        withEpubBook(progressBookEntries(listOf(html), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            val index = ChapterCfiIndex(chapter)
            val source = ChapterTextCoordinates(chapter, styleChapter(chapter)).text
            assertEquals(text + "旁注后", source)
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertEquals(image.cfi, first.hitTest(image.rect.center, index)?.cfi)
        }
    }

    @Test
    fun 多层外框预留页边空间且未拉伸的侧栏单独封边() {
        val text = (1..29).joinToString("") { "<p>X$it</p>" }
        val css = "article{padding:6px;border:1px solid blue}.row{display:flex;padding:4px;border:1px solid red;" +
            "align-items:flex-start;gap:4px}.card{flex:1;border:2px solid green;box-decoration-break:clone}" +
            ".card p{background:yellow}.side{width:40px;border:1px solid black}"
        val pages = render("<article><div class='row'><div class='card'>$text</div>" +
            "<div class='side'>短</div></div></article>", css)
        val side = pages.flatMap { it.borders }.single { it.rect.width == 42f }
        assertTrue(side.starts && side.ends)
        assertTrue(pages.size >= 4)
        for (page in pages) {
            val card = page.borders.single { it.rect.left == 12f }
            assertTrue(card.clone)
            assertTrue(card.rect.bottom <= 88f)
            assertTrue(page.lines.all { it.rect.top >= card.rect.top + 2f && it.rect.bottom <= card.rect.bottom - 2f },
                "卡片范围 ${card.rect}，行框 ${page.lines.map { it.rect }}")
        }
    }

    @Test
    fun 带浮图的短栏与长纯文字栏共同分页() {
        val text = "沿河步行".repeat(110)
        val html = "<div class='row'><div class='card'><img src='cover.png'/>短</div><div class='main'>$text</div></div>"
        val css = ".row{display:flex;gap:8px}.card{width:72px}.main{flex:1;min-width:0;padding:1px 0}" +
            "img{float:left;width:32px;height:40px}"
        val pages = render(html, css)
        assertTrue(pages.size >= 3)
        assertEquals("短" + text, pages.joinToString("") { it.sourceText })
        assertEquals(1, pages.sumOf { it.images.size })
        assertTrue(pages.flatMap { it.lines }.all { it.rect.bottom <= 100f })
        assertTrue(pages.all { page -> (page.lines + page.tableLines).any { it.rect.left == 80f } })
    }

    @Test
    fun 短段落的卡片收口包含未绕完的浮动图片() {
        val css = ".row{display:flex;align-items:flex-start}.card{width:150px;border:2px solid blue}" +
            "img{float:right;width:40px;height:48px;margin-bottom:6px}"
        val html = "<div class='row'><div class='card'><img src='cover.png'/>短</div></div><p>后</p>"
        val page = render(html, css).single()
        val bottom = page.images.single().rect.bottom
        assertEquals(bottom + 8f, page.borders.single().rect.bottom, .01f)
        assertTrue(page.lines.single { it.label == "后" }.rect.top >= bottom + 8f)
    }

    @Test
    fun 纵向嵌套卡片跨页后保留居中宽度和后文顺序() {
        val text = (1..23).joinToString("") { "<p>A$it</p>" }
        val css = ".row{display:flex;flex-direction:column;align-items:center}.card{width:120px;border:2px solid red}" +
            ".card p{background:yellow}"
        val pages = render("<div class='row'><div class='card'>$text</div><div>尾</div></div>", css)
        assertEquals((1..23).joinToString("") { "A$it" } + "尾", pages.joinToString("") { it.sourceText })
        val frames = pages.flatMap { it.borders }
        assertTrue(frames.size >= 3)
        assertTrue(frames.all { it.rect.left == 58f && it.rect.right == 182f && it.rect.bottom <= 100f })
    }

    @Test
    fun 绝对定位的整层遮罩位于卡片下方且不单独分页() {
        val css = "body{display:flex;flex-direction:column;min-height:100vh;align-items:center;" +
            "justify-content:center;position:relative;overflow:hidden}" +
            "body::before{content:'';position:absolute;top:0;left:0;width:100%;height:100%;" +
            "background:rgba(128,128,128,.7);z-index:1}" +
            "body>*{position:relative;z-index:2;width:80%;background:#321;padding:5px}"
        val page = render("<div><p>书名</p><p>简介</p></div>", css).single()
        assertEquals("书名简介", page.sourceText)
        val (mask, card) = page.backgrounds
        assertEquals(240f, mask.rect.width, .01f)
        assertEquals(100f, mask.rect.height, .01f)
        assertEquals(mask.rect.center, card.rect.center)
        assertTrue(mask.paintOrder < card.paintOrder)
        assertTrue(page.lines.all { card.rect.contains(it.rect.center) })
    }

    @Test
    fun 弹性项内的半透明卡片保留整块背景与标题分隔线() {
        val css = "body{display:flex;justify-content:center;align-items:center;min-height:100px}" +
            "*{box-sizing:border-box}.container{width:80%;padding:10px}" +
            ".card{width:100%;background:rgba(128,128,128,.3);border-radius:8px;padding:5px}" +
            "h2{border-bottom:2px solid gray}"
        val body = "<div class='container'><div class='card'><h2>标题</h2><p>书名</p></div></div>"
        val page = render(body, css).single()
        assertEquals("标题书名", page.sourceText)
        val card = page.backgrounds.single().rect
        assertEquals(172f, card.width, .1f)
        assertEquals(120f, card.center.x, .1f)
        assertEquals(50f, card.center.y, .1f)
        assertEquals(162f, page.borders.single().rect.width, .1f)
        assertEquals(2, page.lines.size)
        assertTrue(page.lines.all { card.contains(it.rect.center) })
    }

    @Test
    fun 生成计数器与匿名正文是独立弹性项且只给正文分配锚点() {
        val css = "body{counter-reset:n}.row{display:flex;justify-content:space-between;counter-increment:n}" +
            ".row::before{content:counter(n) ':'}.row::after{content:attr(data-tail)}"
        val body = "<p class='row' data-tail='后'>甲</p><p class='row' data-tail='后'>乙</p>"
        val page = render(body, css).single()
        assertEquals("甲乙", page.sourceText)
        assertEquals(listOf("1:", "甲", "后", "2:", "乙", "后"), page.tableLines.map { it.label })
        assertEquals(listOf("甲", "乙"), page.tableLines.filter { it.firstCfi != null }.map { it.label })
        for (row in page.tableLines.chunked(3)) {
            assertTrue(row[0].rect.right < row[1].rect.left && row[1].rect.right < row[2].rect.left)
            assertNull(row[0].firstCfi)
        }
    }

    @Test
    fun 弹性卡片内的块级封面按卡片内容宽度居中且不丢正文() {
        val css = "body{display:flex;justify-content:center}.card{width:80%;padding:4px}" +
            "img{display:block;width:40%;height:auto;margin:0 auto 5px}"
        val body = "<div class='card'><div><img src='cover.png'/></div><p>书名</p></div>"
        val page = render(body, css).single()
        assertEquals("书名", page.sourceText)
        val cover = page.images.single().contentRect
        assertEquals(76.8f, cover.width, .1f)
        assertEquals(120f, cover.center.x, .1f)
        assertTrue(page.lines.single().rect.top >= cover.bottom + 4.9f)
    }

    @Test
    fun 自动宽度弹性项内只有百分比块图时仍能显示() {
        val css = "body{display:flex;justify-content:center}img{display:block;width:50%;margin:auto}"
        val page = render("<div><img src='cover.png'/></div>", css).single()
        val cover = page.images.single().contentRect
        assertEquals(32f, cover.width, .1f)
        assertEquals(120f, cover.center.x, .1f)
    }

    @Test
    fun 嵌套弹性卡片的标签分列且空伪元素保留居中短线() {
        val css = "body{display:flex;justify-content:center}.card{width:180px;padding:8px}" +
            ".row{display:flex;justify-content:space-between;padding:4px 0}.row::before{content:attr(data-label)}" +
            ".title::after{content:'';display:block;width:40px;height:1px;background:red;margin:4px auto}"
        val body = "<div class='card'><h1 class='title'>标题</h1><p class='row' data-label='作者'>某人</p></div>"
        val page = render(body, css).single()
        assertEquals("标题某人", page.sourceText)
        val key = page.tableLines.single { it.label == "作者" }
        val value = page.tableLines.single { it.label == "某人" }
        assertEquals(30f, key.rect.left, .1f)
        assertEquals(210f, value.rect.right, 1f)
        assertEquals(key.rect.top, value.rect.top, .01f)
        assertEquals(120f, page.backgrounds.single().rect.center.x, .01f)
        assertEquals(1f, page.backgrounds.single().rect.height, .01f)
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val index = ChapterCfiIndex(chapter)
            assertEquals(0, assertNotNull(index.resolve(assertNotNull(value.firstCfi))).offset)
        }
    }

    @Test
    fun 浮动多栏按单列排版并允许后文绕排() {
        val body = "<div class='cols'><p>A</p><p>B</p></div><p>C</p>"
        val page = render(body, ".cols{column-count:2;column-gap:0;float:left;width:120px}").single()
        assertEquals("ABC", page.sourceText)
        assertEquals(listOf(0f, 60f, 120f), page.lines.map { it.rect.left })
        assertEquals(listOf(0f, 0f, 0f), page.lines.map { it.rect.top })
    }

    @Test
    fun 嵌套多栏独立均分父列并保留背景和后续位置() {
        val body = "<div class='outer'><div class='inner'><p>A</p><p>B</p></div><p>C</p></div><p>D</p>"
        val css = ".outer,.inner{column-count:2;column-gap:0}.inner{background:red}"
        val page = render(body, css).single()
        assertEquals("ABCD", page.sourceText)
        assertEquals(listOf(0f, 60f, 120f, 0f), page.lines.map { it.rect.left })
        assertEquals(120f, page.backgrounds.single().rect.width, .01f)
        assertEquals(10f, page.lines.last().rect.top, .01f)
    }

    @Test
    fun 带边框的栏内卡片用单列内容宽度求图片百分比() {
        val body = "<div class='outer'><div class='card'><img src='a.png'/><p>A</p></div><p>B</p></div>"
        val css = ".outer{column-count:2;column-gap:0}.card{border:1px solid blue;padding:4px}" +
            "img{display:block;width:50%;height:auto}"
        val page = render(body, css).single()
        assertEquals("AB", page.sourceText)
        assertEquals(55f, page.images.single().contentRect.width, .01f)
        assertEquals(120f, page.borders.single().rect.width, .01f)
        assertEquals(120f, page.lines.last().rect.left, .01f)
    }

    @Test
    fun 跨页末栏同时预留段落和容器底部装饰() {
        val lines = (1..27).joinToString("<br/>") { "L$it" }
        val body = "<div class='outer'><p>$lines</p></div><p>END</p>"
        val css = ".outer{column-count:2;column-gap:0;padding-bottom:10px;border-bottom:2px solid red}" +
            ".outer>p{padding-bottom:8px}"
        val pages = render(body, css)
        assertEquals(lines.replace("<br/>", "\n") + "END", pages.joinToString("") { it.sourceText })
        assertTrue(pages.first().lines.any { it.rect.left == 120f })
        assertTrue(pages.size >= 2)
        val last = pages.last { page -> page.borders.any { it.ends } }
        val frame = last.borders.last { it.ends }
        assertTrue(frame.rect.bottom <= 100.01f)
        // 左列四行、右列三行。容器底饰在最高列之后，段落内缩只作用于末行所在的右列。
        val content = last.lines.filter { it.label != "END" }
        assertTrue(frame.rect.bottom - content.maxOf { it.rect.bottom } >= 11.99f)
        assertTrue(frame.rect.bottom - content.last().rect.bottom >= 19.99f)
    }

    @Test
    fun 浮动多栏之后的整宽栏组不与浮动重叠() {
        val body = "<div class='float'><p>A</p><p>B</p></div><div class='next'><p>C</p><p>D</p></div>"
        val css = "div{column-count:2;column-gap:0}.float{float:left;width:120px}"
        val page = render(body, css).single()
        assertEquals("ABCD", page.sourceText)
        assertEquals(listOf(0f, 60f, 0f, 120f), page.lines.map { it.rect.left })
        assertTrue(page.lines[2].rect.top >= page.lines[1].rect.bottom)
    }

    @Test
    fun 三层多栏跨页保留原文和递增偏移() {
        val lines = (1..89).joinToString("<br/>") { "A" }
        val pages = render("<div><div><div><p>$lines</p></div></div></div><p>END</p>", "div{column-count:2;column-gap:0}")
        assertTrue(pages.size > 1)
        assertEquals(lines.replace("<br/>", "\n") + "END", pages.joinToString("") { it.sourceText })
        assertEquals((0..7).map { 30f * it }, pages.first().lines.map { it.rect.left }.distinct())
        assertTrue(pages.zipWithNext().all { (a, b) -> a.endOffset == b.firstOffset })
        assertTrue(pages.flatMap { it.lines }.all { it.rect.bottom <= 100.01f })
    }

    @Test
    fun 嵌套栏组在前文后的剩余高度不足时整片移到下一页() {
        val rows = (1..19).joinToString("<br/>") { "A" }
        val body = "<p>PRE</p><div><div><p>$rows</p></div></div><p>END</p>"
        val pages = render(body, "div{column-count:2;column-gap:0}")
        assertEquals("PRE" + rows.replace("<br/>", "\n") + "END", pages.joinToString("") { it.sourceText })
        assertTrue(pages.flatMap { it.lines }.all { it.rect.bottom <= 100.01f })
        assertEquals("PRE", pages.first().sourceText)
    }

    @Test
    fun 浮动多栏也可直接排入裸文本() {
        val body = "<div>A<br/>B</div><p>C</p>"
        val page = render(body, "div{column-count:2;column-gap:0;float:left;width:120px}").single()
        assertEquals("A\nBC", page.sourceText)
        assertEquals(listOf(0f, 60f, 120f), page.lines.map { it.rect.left })
        assertTrue(page.lines.all { it.rect.top == 0f })
    }

    private val ReaderLine.label get() = textLayout.layoutInput.text.text

    private val baseCss = "*{margin:0;padding:0;font-size:10px;line-height:10px;text-align:left;text-indent:0}"

    private fun render(body: String, css: String): List<ReaderPage> {
        lateinit var result: List<ReaderPage>
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            val root = styleChapter(chapter, book::readResource)
            result = paginateChapterWithImageMetadata(chapter, root, 240, 100, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication, imageFor = { image })
        }
        return result
    }
}
