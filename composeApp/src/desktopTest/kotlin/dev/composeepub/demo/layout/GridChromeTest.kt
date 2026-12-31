package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class GridChromeTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val image = ImageBitmap(64, 32)

    @Test
    fun 自动宽的网格项先按内容收紧再分配左右自动外距() {
        val page = render("<section><div>甲</div><div>乙</div></section>",
            "grid-template-columns:100px 100px;grid-template-rows:40px;gap:10px",
            extra = "div:first-child{margin:auto}div:last-child{margin-left:auto;margin-right:6px}").single()
        val (center, end) = page.backgrounds.map { it.rect }
        assertEquals(10f, center.width, .02f)
        assertEquals(50f, center.center.x, .02f)
        assertEquals(20f, center.center.y, .02f)
        assertEquals(10f, end.width, .02f)
        assertEquals(204f, end.right, .02f)
    }

    @Test
    fun 比例列先给定宽子项留足空间再分配余宽() {
        checkGrid("grid-template-columns:repeat(3,.25fr);gap:6px",
            listOf("width:78px", "", ""),
            listOf(0f, 0f, 78f, 10f), listOf(84f, 0f, 37.5f, 10f), listOf(127.5f, 0f, 37.5f, 10f))
        checkGrid("grid-template-columns:minmax(auto,1fr) 1fr 1fr;gap:6px",
            listOf("min-width:100px;padding:0 4px;border:1px solid;margin:0 2px", "", ""),
            listOf(2f, 0f, 110f, 12f), listOf(120f, 0f, 57f, 12f), listOf(183f, 0f, 57f, 12f))
        checkGrid("grid-template-columns:repeat(3,1fr);gap:6px",
            listOf("width:120px;max-width:90px;box-sizing:border-box;padding:0 5px", "", ""),
            listOf(0f, 0f, 90f, 10f), listOf(96f, 0f, 69f, 10f), listOf(171f, 0f, 69f, 10f))
    }

    @Test
    fun 显式零下限与格内百分比不扩大比例轨道() {
        checkGrid("grid-template-columns:minmax(0,1fr) 1fr 1fr;gap:6px",
            listOf("width:92px", "width:50%", ""),
            listOf(0f, 0f, 92f, 10f), listOf(82f, 0f, 38f, 10f), listOf(164f, 0f, 76f, 10f))
    }

    @Test
    fun 固定宽与比例列按跨度计入列距() {
        checkGrid("grid-template-columns:60px 1fr 2fr;gap:8px 6px",
            listOf("", "", "", "", "grid-column:span 2"),
            listOf(0f, 0f, 60f, 10f),
            listOf(66f, 0f, 56f, 10f),
            listOf(128f, 0f, 112f, 10f),
            listOf(0f, 18f, 60f, 10f),
            listOf(66f, 18f, 174f, 10f))
    }

    @Test
    fun 跨行跨列保留下一项空位() {
        checkGrid("grid-template-columns:repeat(3,1fr);gap:5px;grid-template-rows:20px 30px",
            listOf("grid-column:span 2;grid-row:span 2", "", "", ""),
            listOf(0f, 0f, 158.3281f, 55f),
            listOf(163.3281f, 0f, 76.6562f, 20f),
            listOf(163.3281f, 25f, 76.6562f, 30f),
            listOf(0f, 60f, 76.6562f, 10f))
    }

    @Test
    fun 显式定位优先且负行号取末线() {
        checkGrid("grid-template-columns:repeat(3,1fr);gap:5px",
            listOf("", "grid-column:1;grid-row:1", "", "grid-column:2 / -1"),
            listOf(81.6562f, 0f, 76.6719f, 10f),
            listOf(0f, 0f, 76.6562f, 10f),
            listOf(163.3281f, 0f, 76.6562f, 10f),
            listOf(81.6562f, 15f, 158.3281f, 10f))
    }

    @Test
    fun 自动适配折叠空轨道() {
        checkGrid("grid-template-columns:repeat(auto-fit,minmax(48px,1fr));gap:8px",
            listOf("", "", ""),
            listOf(0f, 0f, 74.6562f, 10f),
            listOf(82.6562f, 0f, 74.6719f, 10f),
            listOf(165.3281f, 0f, 74.6562f, 10f))
    }

    @Test
    fun 自动填充保留空轨道() {
        checkGrid("grid-template-columns:repeat(auto-fill,minmax(48px,1fr));gap:8px",
            listOf("", "", ""),
            listOf(0f, 0f, 54f, 10f),
            listOf(62f, 0f, 54f, 10f),
            listOf(124f, 0f, 54f, 10f))
    }

    @Test
    fun 定高网格按百分比和弹性行分配余高() {
        checkGrid("grid-template-columns:1fr 2fr;grid-template-rows:30% 1fr 2fr;gap:2px;height:100px",
            listOf("grid-row:span 3", "", "", ""),
            listOf(0f, 0f, 79.3281f, 100f),
            listOf(81.3281f, 0f, 158.6719f, 30f),
            listOf(81.3281f, 32f, 158.6719f, 22f),
            listOf(81.3281f, 56f, 158.6719f, 44f))
    }

    @Test
    fun 百分比高度和上下限按所在轨道与跨行间距计算() {
        checkGrid("grid-template-columns:80px 100px;grid-template-rows:40px 64px;gap:8px;height:112px",
            listOf("grid-row:span 2;height:75%;align-self:center", "height:50%;align-self:end",
                "height:10px;min-height:50%"),
            listOf(0f, 14f, 80f, 84f),
            listOf(88f, 20f, 100f, 20f),
            listOf(88f, 48f, 100f, 32f))
        checkGrid("grid-template-columns:80px 100px;grid-template-rows:40px;gap:8px",
            listOf("max-height:75%", "height:50%;margin:auto 0"),
            listOf(0f, 0f, 80f, 30f),
            listOf(88f, 10f, 100f, 20f))
    }

    @Test
    fun 拉伸格内的子块按扣除内边距的实际高度计算百分比() {
        val page = render("<section><div><p>甲</p></div></section>",
            "grid-template-columns:80px;grid-template-rows:64px",
            extra = "div{padding:4px}p{height:50%;background:blue}").single()
        val child = page.backgrounds.single { it.rect.width == 72f }
        assertEquals(4f, child.rect.top, .01f)
        assertEquals(28f, child.rect.height, .01f)
        assertEquals("甲", page.sourceText)
    }

    @Test
    fun 不定高弹性行由内容确定比例() {
        checkGrid("grid-template-columns:64px 1fr;grid-template-rows:1fr 2fr minmax(24px,auto);gap:4px",
            listOf("", "", "", "", ""),
            listOf(0f, 0f, 64f, 10f),
            listOf(68f, 0f, 172f, 10f),
            listOf(0f, 14f, 64f, 20f),
            listOf(68f, 14f, 172f, 20f),
            listOf(0f, 38f, 64f, 24f))
    }

    @Test
    fun 单项对齐计入内外边距及边框() {
        checkGrid("grid-template-columns:repeat(2,minmax(0,1fr));gap:10px",
            listOf("margin:2px;padding:4px;border:1px solid", "justify-self:center;width:30px"),
            listOf(2f, 2f, 111f, 20f),
            listOf(167.5f, 0f, 30f, 24f))
    }

    @Test
    fun 混合列先冻结超过比例的最小值() {
        checkGrid("grid-template-columns:25% minmax(100px,1fr) 2fr;gap:10px",
            listOf("", "", ""),
            listOf(0f, 0f, 60f, 10f),
            listOf(70f, 0f, 100f, 10f),
            listOf(180f, 0f, 60f, 10f))
    }

    @Test
    fun 从右向左布列保持原文() {
        checkGrid("grid-template-columns:repeat(2,1fr);gap:6px;direction:rtl",
            listOf("", "", ""),
            listOf(123f, 0f, 117f, 10f),
            listOf(0f, 0f, 117f, 10f),
            listOf(123f, 16f, 117f, 10f))
    }

    @Test
    fun 稠密排列回填跨列留下的空位() {
        checkGrid("grid-template-columns:repeat(3,1fr);grid-auto-flow:dense;gap:6px",
            listOf("grid-column:span 2", "grid-column:span 2", "", ""),
            listOf(0f, 0f, 158f, 10f),
            listOf(0f, 16f, 158f, 10f),
            listOf(164f, 0f, 76f, 10f),
            listOf(164f, 16f, 76f, 10f))
    }

    @Test
    fun 隐式行使用指定高度() {
        checkGrid("grid-template-columns:repeat(2,1fr);gap:4px;grid-auto-rows:24px",
            listOf("", "", "", "", ""),
            listOf(0f, 0f, 118f, 24f),
            listOf(122f, 0f, 118f, 24f),
            listOf(0f, 28f, 118f, 24f),
            listOf(122f, 28f, 118f, 24f),
            listOf(0f, 56f, 118f, 24f))
    }

    @Test
    fun 按列自动布置扩展隐式列() {
        checkGrid("grid-template-rows:18px 24px;grid-auto-columns:40px;grid-auto-flow:column;gap:6px",
            listOf("", "", "", "", ""),
            listOf(0f, 0f, 40f, 18f),
            listOf(0f, 24f, 40f, 24f),
            listOf(46f, 0f, 40f, 18f),
            listOf(46f, 24f, 40f, 24f),
            listOf(92f, 0f, 40f, 18f))
    }

    @Test
    fun 通栏标题和剩余列共用模板() {
        checkGrid("grid-template-columns:repeat(2,1fr);grid-template-rows:40px 60px;gap:4px",
            listOf("grid-column:1 / -1", "", ""),
            listOf(0f, 0f, 240f, 40f),
            listOf(0f, 44f, 118f, 60f),
            listOf(122f, 44f, 118f, 60f))
    }

    @Test
    fun 跨行组不拆开且新页不重复行距() {
        val body = "<p style='height:35px'>前</p><section><div style='grid-row:span 2'>A</div>" +
            "<div>B</div><div>C</div><div>D</div><div>E</div><div>F</div></section>"
        val pages = render(body, "grid-template-columns:1fr 1fr;grid-auto-rows:20px;gap:6px", 72)
        assertEquals(listOf("前", "ABCDE", "F"), pages.map { it.sourceText })
        assertEquals(46f, pages[1].backgrounds.first().rect.height)
        assertEquals(0f, pages.last().tableLines.single().rect.top)
        assertTrue(pages.zipWithNext().all { (a, b) -> a.endOffset == b.firstOffset })
    }

    @Test
    fun 逆序定位和跨列不改变跨页原文() {
        val body = "<section><div>A</div><div>B</div><div style='grid-area:1/1/2/3'>C</div>" +
            "<div style='display:none'>X</div><div>D</div><div>E</div></section>"
        val pages = render(body, "grid-template-columns:1fr 1fr;grid-auto-rows:18px;gap:4px", 40)
        assertEquals(listOf("ABC", "DE"), pages.map { it.sourceText })
        assertEquals(listOf(22f, 22f, 0f), pages.first().tableLines.map { it.rect.top })
        assertEquals(0f, pages.last().tableLines.first().rect.top)
    }

    @Test
    fun 自动重复在不同版心宽度下重算并保留原文命中() {
        val body = "<section><div>A</div><div>B</div><div>C</div></section>"
        val css = "grid-template-columns:repeat(auto-fit,minmax(70px,1fr));gap:8px"
        for ((width, count) in listOf(240 to 3, 160 to 2, 120 to 1, 240 to 3)) {
            val page = render(body, css, width = width).single()
            assertEquals(count, page.tableLines.count { it.rect.top == 0f })
            assertEquals((width + 8f) / count - 8f, page.backgrounds.first().rect.width, .01f)
        }
    }

    @Test
    fun 子网格按父项的内容盒重排() {
        val body = "<section><div style='display:grid;grid-template-columns:30px 1fr;gap:4px;padding:5px'>" +
            "<p>A</p><p>B</p></div><div>C</div></section>"
        val page = render(body, "grid-template-columns:120px 1fr;gap:8px").single()
        assertEquals(listOf(5f, 39f, 128f), page.tableLines.map { it.rect.left })
        assertEquals("ABC", page.sourceText)
    }

    @Test
    fun 超宽轨道和超高卡片降级后所有文字仍然可读() {
        val body = "<section><div>A</div><div>B</div><div>C</div></section>"
        for (rule in listOf("grid-template-columns:300px 1fr", "grid-auto-rows:500px",
            "grid-template-columns:repeat(1000000000,1fr)")) {
            val pages = render(body, rule, 60)
            assertEquals("ABC", pages.joinToString("") { it.sourceText })
            assertTrue(pages.flatMap { it.lines + it.tableLines }.all { it.rect.bottom <= 60f })
        }
    }

    @Test
    fun 生成内容和变量跨度参与布局但不写入原文() {
        val rules = "section::before{content:'首';display:block}" +
            "section::after{content:'尾';display:block}section>div:first-child{grid-column:span var(--span)}"
        val page = render("<section><div>A</div><div>B</div></section>", "--span:2;grid-template-columns:repeat(3,1fr)", extra = rules).single()
        assertEquals("AB", page.sourceText)
        val lines = (page.lines + page.tableLines).sortedBy { it.paintOrder }
        assertEquals(listOf("首", "A", "B", "尾"), lines.map { it.textLayout.layoutInput.text.text })
        assertEquals(listOf(0f, 80f, 0f, 80f), lines.map { it.rect.left })
    }

    @Test
    fun 显式列位的百分比图片按格宽计算且可命中() {
        val html = "<section><div>A</div><img style='width:50%' src='cover.png'/><div>B</div></section>"
        val page = render(html, "grid-template-columns:60px 1fr;gap:8px").single()
        val image = page.images.single()
        assertEquals(68f, image.contentRect.left, .01f)
        assertEquals(86f, image.contentRect.width, .01f)
        assertEquals(43f, image.contentRect.height, .01f)
        assertNotNull(image.cfi)
    }

    @Test
    fun 固定列和空行轨道都计入后文位置() {
        val html = "<section><div>A</div></section><p>尾</p>"
        val page = render(html, "grid-template-columns:60px 1fr;grid-template-rows:24px auto repeat(2,26px);row-gap:4px").single()
        assertEquals(88f, page.lines.last().rect.top, .01f)
    }

    @Test
    fun 多行项目撑高同行格位并推后下一行() {
        val body = "<section><div>A<br/>B<br/>C</div><div>D</div><div>E</div></section>"
        val page = render(body, "grid-template-columns:60px 1fr;row-gap:8px").single()
        assertEquals(38f, page.backgrounds.last().rect.top)
        assertEquals(30f, page.backgrounds[1].rect.height)
    }

    @Test
    fun 区域简写区分大小写并保留原文顺序() {
        checkGrid("grid-template:\"Title Title\" 32px \"L R\" 20px / 72px 1fr;gap:6px",
            listOf("grid-area:R", "grid-area:L", "grid-area:Title"),
            listOf(78f, 38f, 162f, 20f),
            listOf(0f, 38f, 72f, 20f),
            listOf(0f, 0f, 240f, 32f))
    }

    @Test
    fun 命名区域分配显式列和自动行() {
        checkGrid("grid-template-areas:\"head head\" \"body aside\";grid-template-columns:2fr 1fr;gap:3px",
            listOf("grid-area:aside", "grid-area:head", "grid-area:body"),
            listOf(161f, 13f, 79f, 10f),
            listOf(0f, 0f, 240f, 10f),
            listOf(0f, 13f, 158f, 10f))
    }

    @Test
    fun 行列百分比间距分别按确定高宽求值() {
        checkGrid("grid-template:20px 1fr/1fr 2fr;height:100px;column-gap:10%;row-gap:10%",
            listOf("", "", "", ""),
            listOf(0f, 0f, 72f, 20f),
            listOf(96f, 0f, 144f, 20f),
            listOf(0f, 30f, 72f, 70f),
            listOf(96f, 30f, 144f, 70f))
    }

    @Test
    fun 网格和项目对齐简写逐轴生效() {
        checkGrid("grid:30px 30px/100px 100px;place-items:center end;gap:8px",
            listOf("width:30px", "width:25px;place-self:end start", "width:50px;place-self:center"),
            listOf(70f, 10f, 30f, 10f),
            listOf(108f, 20f, 25f, 10f),
            listOf(25f, 48f, 50f, 10f))
    }

    @Test
    fun 显式起点对齐不拉伸自动列() {
        checkGrid("grid-template-columns:auto auto;justify-content:start;gap:6px",
            listOf("width:40px", "width:50px"),
            listOf(0f, 0f, 40f, 10f),
            listOf(46f, 0f, 50f, 10f))
    }

    @Test
    fun 命名区域扩展隐式轨道并跨行跨列() {
        checkGrid("grid-template-columns:50px 1fr;grid-template-areas:\"A B\" \"A C\" \"D D\";grid-auto-rows:20px;gap:5px",
            listOf("grid-area:A", "grid-area:B", "grid-area:C", "grid-area:D"),
            listOf(0f, 0f, 50f, 45f),
            listOf(55f, 0f, 185f, 20f),
            listOf(55f, 25f, 185f, 20f),
            listOf(0f, 50f, 240f, 20f))
    }

    @Test
    fun 定高行放不下正文时回退到普通流并保留全部文字() {
        val body = "<section><div>A</div><div>B</div><div>C</div><div>D</div></section>"
        val pages = render(body, "grid-template-columns:1fr 1fr;grid-auto-rows:3px", 30)
        assertEquals("ABCD", pages.flatMap { it.lines }.joinToString("") { it.textLayout.layoutInput.text.text })
        assertTrue(pages.all { page -> page.lines.all { it.rect.bottom <= 30f } })
    }

    @Test
    fun 网格中嵌套弹性图文标签的位图不受文字基线裁剪() {
        val page = render("<section><div><img src='s.png'/><b>甲</b></div><div>乙</div></section>",
            "grid-template-columns:1fr 1fr;gap:12px",
            extra = "section>div{padding:8px;border:2px solid}section>div:first-child{display:flex;" +
                "gap:6px;align-items:center}img{width:16px;height:16px}b{line-height:24px}").single()
        val image = page.images.single()
        assertEquals(10f, image.rect.left, .01f)
        assertEquals(14f, image.rect.top, .01f)
        assertEquals(16f, image.rect.height, .01f)
        assertEquals(image.contentRect, image.rect)
        val label = page.tableLines.first { it.textLayout.layoutInput.text.text == "甲" }
        assertEquals(image.rect.right + 6f, label.rect.left, .01f)
    }

    @Test
    fun 网格内强制分页移动整行且不在续页留下行距() {
        val body = "<section><div>A</div><div>B</div><div>C</div><div>D</div></section>"
        for (rule in listOf("div:nth-child(4){break-before:page}", "div:first-child{break-after:page}",
            "div:nth-child(2){duokan-page-break-after:always}div:nth-child(3){page-break-before:always}")) {
            val pages = render(body, "grid-template-columns:1fr 1fr;gap:12px", extra = rule)
            assertEquals(listOf("AB", "CD"), pages.map { it.sourceText }, rule)
            for (page in pages) {
                assertEquals(listOf(0f, 126f), page.backgrounds.map { it.rect.left })
                assertTrue(page.backgrounds.all { it.rect.top == 0f })
            }
        }
    }

    @Test
    fun 首尾网格项的分页传递到容器外且不生成空白页() {
        val grid = "<section><div>A</div><div>B</div></section>"
        val rule = "div:first-child{break-before:page}div:last-child{break-after:page}"
        val css = "grid-template-columns:1fr 1fr"
        assertEquals("AB", render(grid, css, extra = rule).single().sourceText)
        val pages = render("<p>前</p>$grid<p>后</p>", css, extra = rule)
        assertEquals(listOf("前", "AB", "后"), pages.map { it.sourceText })
    }

    // Chrome 在 240px 宽容器中的实际边框盒，保留子像素；每项依次为左、上、宽、高。
    private fun checkGrid(css: String, styles: List<String>, vararg expected: List<Float>) {
        val items = styles.mapIndexed { i, style -> "<div style='$style'>${'A' + i}</div>" }.joinToString("")
        val pages = render("<section>$items</section>", css)
        val page = pages.single()
        assertEquals(styles.indices.map { 'A' + it }.joinToString(""), page.sourceText)
        val actual = page.backgrounds.map { it.rect }
        assertEquals(expected.size, actual.size, actual.toString())
        for ((rect, sample) in actual.zip(expected)) {
            val values = listOf(rect.left, rect.top, rect.width, rect.height)
            values.zip(sample).forEach { (v, target) -> assertEquals(target, v, .02f, actual.toString()) }
        }
    }

    private fun render(body: String, css: String, height: Int = 180, width: Int = 240, extra: String = ""): List<ReaderPage> {
        val rules = "*{margin:0;padding:0;font-size:10px;line-height:10px;text-align:left;text-indent:0}" +
            "section{display:grid;$css}section>div{background:red}$extra"
        lateinit var result: List<ReaderPage>
        withEpubBook(progressBookEntries(listOf(body), rules)) { book ->
            val chapter = book.loadChapter(0)
            val root = styleChapter(chapter, book::readResource)
            result = paginateChapterWithImageMetadata(chapter, root, width, height, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication, imageFor = { image })
            assertEquals(ChapterTextCoordinates(chapter, root).text, result.joinToString("") { it.sourceText })
            val cfi = ChapterCfiIndex(chapter)
            for (page in result) for (picture in page.images) {
                assertEquals(assertNotNull(picture.cfi), page.hitTest(picture.contentRect.center, cfi)?.cfi)
            }
            for (page in result) for (line in page.tableLines) {
                if (line.sourceRuns.isEmpty()) continue
                val hit = assertNotNull(page.hitTest(line.rect.center, cfi))
                assertEquals(line.sourceRuns.first().domPath, hit.point.sourcePath)
            }
        }
        return result
    }
}
