package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class PositionedPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val picture = ImageBitmap(40, 20)

    @Test
    fun `body 直属单轴 sticky 暴露滚动组且静态分页几何不变`() {
        val body = "<div id='sticky'>吸顶内容</div><p>后续正文</p>"
        val sticky = render(body, "#sticky{position:sticky;top:10%;height:20px}")
        val normal = render(body, "#sticky{height:20px}")
        assertEquals(normal.single().lines.map { it.rect }, sticky.single().lines.map { it.rect })
        assertEquals(1, sticky.single().stickyGroups.size)
        assertEquals(10f, sticky.single().stickyGroups.single().topInset)
        assertTrue(render("<section><div id='sticky'>吸顶内容</div></section>",
            "#sticky{position:sticky;top:0}").single().stickyGroups.isEmpty())
        assertTrue(render("<div id='sticky'>吸顶内容</div>",
            "#sticky{position:sticky;top:0;right:0}").single().stickyGroups.isEmpty())
    }

    @Test
    fun 悬挂标题的资料框与普通段落共用阅读行高和段距且大字保留比例() {
        val css = "*{margin:0;padding:0}p{font-size:.8em;line-height:1.35em;margin:1em 0}" +
            "strong{font-size:1.2em}.panel{position:relative;border:3px double blue}" +
            ".label{position:absolute;top:-10px;background:blue}"
        val body = "<div class='panel'><div class='label'>标题</div><p><strong>成员</strong></p></div><p>正文</p>"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f, paragraphSpacing = 10f)
            val root = styleChapter(book.loadChapter(0), reader, loadResource = book::readResource)
            val content = root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            val (panel, prose) = content.children.filterIsInstance<StyledElement>()
            val paragraph = panel.children.filterIsInstance<StyledElement>().last()
            val strong = paragraph.children.single() as StyledElement
            assertEquals(20f, paragraph.style.fontSize)
            assertEquals(32f, paragraph.style.lineHeight)
            assertEquals(24f, strong.style.fontSize)
            assertEquals(38.4f, strong.style.lineHeight)
            assertEquals(10f, paragraph.style.margin.top.value)
            assertEquals(10f, paragraph.style.margin.bottom.value)
            assertEquals(32f, prose.style.lineHeight)
            assertEquals(10f, prose.style.margin.top.value)
        }
    }

    @Test
    fun 悬挂标题只出现一次且资料框默认每页闭合并保留内边距() {
        val body = "<div class='panel'><div class='label'>标题</div>" + "<p>条目</p>".repeat(21) + "</div>"
        val css = ".panel{position:relative;border:3px double blue;padding:5px;border-radius:8px}" +
            ".label{position:absolute;left:8%;top:-5px;background:blue}"
        val pages = render(body, css)
        assertEquals(3, pages.size)
        assertEquals("标题" + "条目".repeat(21), pages.joinToString("") { it.sourceText })
        for (page in pages) {
            val border = page.borders.single()
            assertTrue(border.clone)
            assertNotNull(border.roundedBox)
            assertTrue(page.lines.last().rect.bottom <= border.rect.bottom - 8f)
        }
        assertTrue(pages.drop(1).all { it.lines.first().rect.top == 8f })
        for (rule in listOf("box-decoration-break:slice", "-webkit-box-decoration-break:slice")) {
            val sliced = render(body, css + ".panel{$rule}")
            assertTrue(sliced.none { it.borders.single().clone })
            assertEquals(0f, sliced.last().lines.first().rect.top)
        }
    }

    @Test
    fun 负层级底纹跟随自动高度且跨页沿用父框切片() {
        val body = "<div>" + "<p>笺</p>".repeat(14) + "</div>"
        val base = "div{position:relative;z-index:0;border:2px solid blue;padding:5px}"
        val underlay = "div::before{content:'';position:absolute;inset:3px;background:red;border-radius:8px;z-index:-1}"
        for (mode in listOf("clone", "slice")) {
            val css = base + "div{box-decoration-break:$mode}"
            val pages = render(body, css + underlay)
            assertEquals(render(body, css).map { it.sourceText }, pages.map { it.sourceText })
            assertEquals(2, pages.size)
            for (page in pages) {
                val outer = page.borders.single()
                val bg = page.backgrounds.single()
                val box = assertNotNull(bg.backgroundBox)
                assertEquals(outer.starts || outer.clone, box.starts)
                assertEquals(outer.ends || outer.clone, box.ends)
                assertEquals(5f, bg.rect.left, .01f)
                assertEquals(235f, bg.rect.right, .01f)
                assertEquals(outer.rect.top + if (box.starts) 5f else 0f, bg.rect.top, .01f)
                assertEquals(outer.rect.bottom - if (box.ends) 5f else 0f, bg.rect.bottom, .01f)
                assertEquals(-1, page.paintGroups.single { it.id == bg.paintGroupId }.zIndex)
            }
        }
    }

    @Test
    fun 带边框的渐变底纹按定位祖先最终尺寸解析百分比() {
        val css = """
            div{position:relative;padding:10px}
            div::after{content:'';position:absolute;inset:10% 5%;z-index:-1;
                background:linear-gradient(red,blue);border:1px solid red}
        """
        val page = render("<div><p>甲</p><p>乙</p></div>", css).single()
        val bg = page.backgrounds.single()
        assertNotNull(bg.gradient)
        assertEquals(Rect(12f, 4f, 228f, 36f), bg.rect)
        assertEquals(bg.rect, page.borders.single().rect)
        assertEquals(bg.paintGroupId, page.borders.single().paintGroupId)
    }

    @Test
    fun 负层级虚线伪元素跟随父框高度与圆角且不占用正文空间() {
        val base = ".box{position:relative;border:2px solid black;border-radius:10px;padding:5px}"
        val overlay = ".box::after{content:'';position:absolute;top:-2px;bottom:-2px;left:-2px;right:-2px;" +
            "border:2px dashed black;border-radius:inherit;box-sizing:border-box;z-index:-1}"
        val body = "<div class='box'><p>版权信息</p><p>译者</p></div>"
        val page = render(body, base + overlay).single()
        val (outer, dashed) = page.borders
        assertEquals(outer.rect, dashed.rect)
        assertEquals(assertNotNull(outer.roundedBox?.radius), dashed.roundedBox?.radius)
        val group = page.paintGroups.single { it.id == dashed.paintGroupId }
        assertEquals(-1, group.zIndex)
        assertEquals(outer.paintGroupId, group.parentId)
        assertEquals(render(body, base).single().lines.map { it.rect }, page.lines.map { it.rect })
    }

    @Test
    fun 空伪元素内框跟随定位祖先分片且不改变正文分页() {
        val css = """
            .box{position:relative;border:2px solid blue;padding:5px}
            .box::before{content:'';position:absolute;left:2px;right:2px;top:2px;bottom:2px;
                border:2px solid red;border-radius:8px}
        """
        fun pages(count: Int, rules: String) = render("<div class='box'>" + "<p>文</p>".repeat(count) + "</div>", rules)
        val single = pages(1, css).single().borders.last()
        assertEquals(Rect(4f, 4f, 236f, 20f), single.rect)
        assertNotNull(single.roundedBox?.radius)
        assertEquals(14f, pages(1, css + ".box::before{height:6px}").single().borders.last().rect.bottom)
        for (mode in listOf("clone", "slice")) {
            val rules = ".box{box-decoration-break:$mode}" + css
            val split = pages(14, rules)
            assertEquals(2, split.size)
            assertEquals(pages(14, rules.substringBefore(".box::before")).map { it.sourceText }, split.map { it.sourceText })
            for (page in split) {
                assertEquals(2, page.borders.size)
                val (outer, inner) = page.borders
                assertEquals(outer.clone, inner.clone)
                assertEquals(outer.starts, inner.starts)
                assertEquals(outer.ends, inner.ends)
                assertEquals(outer.rect.top + if (outer.starts || outer.clone) 4f else 0f, inner.rect.top)
                assertEquals(outer.rect.bottom - if (outer.ends || outer.clone) 4f else 0f, inner.rect.bottom)
            }
        }
    }

    @Test
    fun 双层框唯一固定题字只在原文位置出现一次() {
        val css = """
            .box{position:relative;border:2px solid blue;padding:5px}
            .box::before{content:'';position:absolute;left:2px;right:2px;top:2px;bottom:2px;border:2px solid red}
            c{display:block;position:fixed;top:60px;left:10px;right:10px;text-align:center;padding:5px}
        """
        val lead = "<p>前</p>".repeat(10)
        val pages = render(lead + "<div class='box'> <c>题</c> </div><p>后</p>", css)
        assertEquals(2, pages.size)
        assertEquals(1, pages.flatMap { it.lines }.count { it.textLayout.layoutInput.text.text == "题" })
        val last = pages.last()
        assertEquals(12f, last.line("题").rect.top, .01f)
        assertEquals(34f, last.borders.first().rect.bottom, .01f)
        assertEquals(34f, last.line("后").rect.top, .01f)
        val mixed = render("<div class='box'><p>文</p><c>题</c></div>", css).single()
        assertEquals(65f, mixed.line("题").rect.top, .01f)
    }

    @Test
    fun 自动宽绝对定位卷标题按卷号和卷名中较宽者收窄() {
        val body = "<h1><span>一</span>旧篇</h1>"
        val css = """
            h1{position:absolute;top:35%;padding:2px 5px;text-align:center;background:blue}
            h1 span{display:block;width:40px;padding-right:2px;margin-right:auto;background:red}
        """
        val page = render(body, css).single()
        val title = page.backgrounds.first().rect
        assertEquals(35f, title.top, .01f)
        assertEquals(52f, title.width, .01f)
        assertEquals(title.center.x, page.line("旧篇").rect.center.x, .51f)
        val small = render(body, css + "h1{font-size:24px;padding:2px 9.6px}h1 span{width:8px}").single()
        assertEquals(small.line("旧篇").rect.width + 19.2f, small.backgrounds.first().rect.width, 1f)
        val stretched = render(body, css + "h1{left:10px;right:10px}").single()
        assertEquals(220f, stretched.backgrounds.first().rect.width, .01f)
    }

    @Test
    fun 双侧定位按边框盒分配自动外距且单侧定位不居中() {
        val body = "<section><div>题</div></section><p>尾</p>"
        val css = """
            section{position:relative;width:200px;height:80px}
            div{position:absolute;inset:8px 20px 12px 10px;width:64px;height:14px;
                padding:2px 7px;border:1px solid blue;margin:auto;background:red}
        """
        for ((extra, rect) in listOf(
            "" to Rect(55f, 28f, 135f, 48f),
            "margin:4px auto auto 5px" to Rect(15f, 12f, 95f, 32f),
            "margin:auto 6px 4px auto" to Rect(94f, 44f, 174f, 64f),
            "left:auto;top:auto" to Rect(100f, 48f, 180f, 68f),
            "right:auto;bottom:auto" to Rect(10f, 8f, 90f, 28f),
        )) {
            val page = render(body, css + "div{$extra}").single()
            assertEquals(rect, page.borders.single().rect, extra)
            assertTrue(rect.contains(page.line("题").rect.center), extra)
            assertEquals(80f, page.line("尾").rect.top, .01f)
            assertEquals("题尾", page.sourceText)
        }
    }

    @Test
    fun 双侧固定偏移按包含块方向选择水平起点() {
        val body = "<section><div>题</div></section>"
        val css = """
            section{position:relative;width:200px;height:80px;direction:rtl}
            div{position:absolute;direction:ltr;inset:0 20px 0 10px;width:60px;height:20px;background:red}
        """
        for ((extra, x) in listOf("" to 120f, "margin:auto" to 65f, "width:190px;margin:auto" to -10f)) {
            val page = render(body, css + "div{$extra}").single()
            assertEquals(x, page.backgrounds.single().rect.left, .01f, extra)
        }
    }

    @Test
    fun 绝对定位按上下偏移拉伸自动高度且限高后再分配外距() {
        val body = "<section><div>题</div></section><p>尾</p>"
        val css = """
            section{position:relative;width:200px;height:80px;padding:4px 8px;border:2px solid blue}
            div{position:absolute;inset:10% 12px 20% 18px;padding:4px 8px;background:red}
        """
        for ((extra, height) in listOf("margin:2px 0" to 57.6f, "max-height:24px;margin:auto" to 32f,
            "box-sizing:border-box;max-height:24px;margin:auto" to 24f)) {
            val page = render(body, css + "div{$extra}").single()
            val panel = page.backgrounds.single().rect
            assertEquals(20f, panel.left, .01f)
            assertEquals(186f, panel.width, .01f)
            assertEquals(height, panel.height, .01f, extra)
            assertEquals(41.6f, panel.center.y, .01f, extra)
            assertEquals(92f, page.line("尾").rect.top, .01f)
        }
    }

    @Test
    fun 最近定位祖先按内边距盒定位且不撑高正文() {
        val body = "<p>前</p><div class='box'><div><div class='title'>题</div></div><p>图</p></div><p>尾</p>"
        val css = """
            .box{position:relative;width:120px;margin-left:20px;border:2px solid blue;padding:8px 10px}
            .title{position:absolute;left:50%;top:50%;width:50%;height:10px;background:red}
        """
        val page = render(body, css).single()
        // 前文 10 + 上边框 2 + (上内边距 8 + 流内文字 10 + 下内边距 8) / 2。
        assertEquals(Rect(92f, 25f, 162f, 35f), page.backgrounds.single().rect)
        assertEquals(40f, page.line("尾").rect.top, .01f)
        assertEquals(50f, page.flowExtent, .01f)
        assertEquals("前题图尾", page.sourceText)
    }

    @Test
    fun 固定多段面板按纸面定位且绘制与命中位置一致() {
        val body = "<div class='box'><span class='panel'><p>FIRST</p><p>LAST</p></span><p>FLOW</p></div>"
        val css = """
            .box{position:relative;margin-left:60px;width:80px}
            .panel{position:fixed;left:20px;right:20px;bottom:15px;padding:4px;border:1px solid blue;background:red}
        """
        val page = render(body, css, paper = Rect(-10f, -5f, 250f, 105f)).single()
        assertEquals(Rect(10f, 60f, 230f, 90f), page.backgrounds.single().rect)
        assertEquals(page.backgrounds.single().rect, page.borders.single().rect)
        assertEquals(10f, page.flowExtent, .01f)
        assertEquals("FIRSTLASTFLOW", page.sourceText)
        val first = page.line("FIRST")
        assertEquals(15f, first.rect.left, .01f)
        assertEquals(65f, first.rect.top, .01f)
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val index = ChapterCfiIndex(book.loadChapter(0))
            val hit = assertNotNull(page.hitTest(first.rect.center, index))
            assertEquals(index.resolve(assertNotNull(first.firstCfi))?.sourcePath, hit.point.sourcePath)
        }
    }

    @Test
    fun 章尾固定面板每页重放一次且不重复计入原文() {
        val panel = "<div class='panel'><p>标签</p></div>"
        val css = ".panel{position:fixed;top:15px;left:20px;width:80px;background:red}"
        val body = "<p>A</p><p style='break-before:page'>B</p>" + panel
        val pages = render(body, css)
        assertEquals(listOf("A", "B标签"), pages.map { it.sourceText })
        assertEquals(listOf(1, 4), pages.map { it.endOffset })
        for (page in pages) {
            assertEquals(Rect(20f, 15f, 100f, 25f), page.backgrounds.single().rect)
            assertEquals(15f, page.line("标签").rect.top, .01f)
            assertEquals(10f, page.flowExtent, .01f)
        }
        assertEquals(0f, render(panel, css).single().flowExtent, .01f)
    }

    @Test
    fun 画廊作为独立定位盒保留各帧和原文且不挤占正文() {
        val body = "<div class='duokan-image-gallery'><div class='duokan-image-gallery-cell'><p>A</p></div>" +
            "<div class='duokan-image-gallery-cell'><p>B</p></div></div><p>C</p>"
        val css = ".duokan-image-gallery{position:absolute;top:25px;left:10px;width:120px;height:40px}"
        val page = render(body, css).single()
        val gallery = page.galleries.single()
        assertEquals("ABC", page.sourceText)
        assertEquals(listOf("A", "B"), gallery.frames.map { it.pages.single().sourceText })
        assertEquals(Rect(10f, 25f, 130f, 65f), gallery.rect)
        assertEquals(10f, page.flowExtent, .01f)
    }

    @Test
    fun 页尾定位标签随首段跨页且不挤占卡片间距() {
        val body = "<div class='spacer'></div><div class='card'><div class='label'>A</div>" +
            "<div class='eng'>B</div><p>C</p></div><div class='card'><p>D</p></div>"
        val css = """
            .spacer{height:95px}.card{position:relative;padding:8px;border:3px double blue}
            .card+.card{margin-top:20px}
            .label{position:absolute;left:8%;top:-10px}
            .eng{position:absolute;left:60%;top:-9px}
        """
        val pages = render(body, css)
        assertEquals(listOf("", "ABCD"), pages.map { it.sourceText })
        val second = pages.last()
        assertEquals(-7f, second.line("A").rect.top, .01f)
        assertEquals(3f + 234f * .6f, second.line("B").rect.left, .01f)
        assertEquals(20f, second.borders[1].rect.top - second.borders[0].rect.bottom, .01f)
    }

    @Test
    fun 绝对图优先于浮动且双边偏移服从层叠() {
        val body = "<img src='a.png'/><p>正文</p>"
        val css = "img{position:absolute;float:left;inset:0 20px auto auto;top:2em!important;top:1px;width:40px}"
        val page = render(body, css).single()
        assertEquals(Rect(180f, 20f, 220f, 40f), page.images.single().rect)
        assertEquals(0f, page.line("正文").rect.left, .01f)
        assertEquals(10f, page.flowExtent, .01f)
    }

    @Test
    fun 浮动消息整体清除前一条气泡() {
        val bubble = "<div class='msg'><img src='a.png'/><p>昵称</p><div class='bubble'><p>内容</p></div></div>"
        val css = ".msg{clear:both}img{float:left;width:40px}.bubble{float:left;width:80px;padding:4px;background:red}"
        val page = render(bubble + bubble, css).single()
        assertEquals(2, page.images.size)
        assertEquals(2, page.backgrounds.size)
        assertTrue(page.images.last().rect.top >= page.backgrounds.first().rect.bottom)
        assertEquals(40f, page.lines.first().rect.left, .01f)
    }

    @Test
    fun 仅声明最大宽度的消息气泡沿头像侧浮动且不被消息框裁掉() {
        val bubble = "<div class='msg'><img src='a.png'/><p>昵称</p><div class='bubble'><p>短消息</p></div></div>"
        val css = """
            .msg{clear:both;overflow:hidden}
            img{float:right;width:40px;margin-left:8px}
            .bubble{float:right;max-width:65%;padding:4px 8px;background:red}
        """
        val page = render(bubble + bubble, css).single()
        assertEquals(2, page.backgrounds.size)
        val first = page.backgrounds.first()
        assertEquals(192f, first.rect.right, .01f)
        assertTrue(first.rect.width < 100f)
        assertTrue(page.images.last().rect.top >= first.rect.bottom)
        val panel = page.paintGroups.single { it.id == first.paintGroupId }
        val parent = page.paintGroups.single { it.id == panel.parentId }
        assertTrue(parent.borderBox.bottom >= first.rect.bottom)
    }

    @Test
    fun 双层提示框收口和负外边距不追加空白() {
        val body = "<div class='frame'><div class='panel'><p>A</p><p>B</p></div></div><p class='after'>C</p>"
        val css = ".frame{padding:2px;border:2px solid blue}.panel{padding:4px;border:1px solid red}.after{margin-top:-4px}"
        val page = render(body, css).single()
        assertEquals(38f, page.borders.first().rect.bottom, .01f)
        assertEquals(34f, page.line("C").rect.top, .01f)
        assertEquals(44f, page.flowExtent, .01f)
    }

    private fun ReaderPage.line(text: String) = lines.single { it.textLayout.layoutInput.text.text == text }

    private fun render(body: String, css: String, paper: Rect? = null): List<ReaderPage> {
        val base = "*{margin:0;padding:0;font-size:10px;line-height:10px;text-align:left;text-indent:0}"
        lateinit var result: List<ReaderPage>
        withEpubBook(progressBookEntries(listOf(body), base + css)) { book ->
            val chapter = book.loadChapter(0)
            val root = styleChapter(chapter, book::readResource)
            result = paginateChapterWithImageMetadata(chapter, root, 240, 100, measurer, trimTextEdges = false,
                checkCancellation = {}, paperBounds = paper, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { picture })
        }
        return result
    }
}
