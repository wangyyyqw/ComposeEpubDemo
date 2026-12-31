package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FlexPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 横排子项单独对齐且拉伸尊重定高上限和自动边距() {
        val css = ".row{display:flex;height:100px}.item{width:40px;background:red}" +
            ".item:first-child{height:30px}.item:nth-child(2){align-self:center}" +
            ".item:nth-child(3){max-height:45px}.item:last-child{margin-top:auto;align-self:flex-start}"
        val boxes = pages(chapter(css, "A", "B", "C", "D")).single().backgrounds.sortedBy { it.rect.left }
        assertEquals(listOf(30f, 20f, 45f, 20f), boxes.map { it.rect.height })
        assertEquals(listOf(0f, 40f, 0f, 80f), boxes.map { it.rect.top })
    }

    @Test
    fun 纵排子项按自身对齐且自动值跟随父容器() {
        val css = ".row{display:flex;flex-direction:column;align-items:center}.item{width:40px;background:red}" +
            ".item:first-child{align-self:flex-end}.item:last-child{align-self:stretch;align-self:auto}"
        val boxes = pages(chapter(css, "A", "B")).single().backgrounds.sortedBy { it.rect.top }
        assertEquals(listOf(280f, 140f), boxes.map { it.rect.left })
    }

    @Test
    fun 反向行从主轴起点排放且不反转原文() {
        for ((mode, lefts) in listOf(
            "flex-direction:row-reverse" to listOf(280f, 230f),
            "direction:rtl" to listOf(280f, 230f),
            "direction:rtl;flex-direction:row-reverse" to listOf(0f, 50f),
            "flex-direction:row-reverse;justify-content:flex-end" to listOf(50f, 0f),
        )) {
            val css = ".row{display:flex;gap:10px;$mode}.item{width:40px;background:red}"
            val page = pages(chapter(css, "A", "B")).single()
            assertEquals("AB", page.sourceText)
            assertEquals(lefts, page.backgrounds.map { it.rect.left }, mode)
        }
    }

    @Test
    fun 窄屏下弹性项的最小宽度优先于百分比上限() {
        for (direction in listOf("row", "column")) {
            val css = ".row{display:flex;flex-direction:$direction}" +
                ".item{min-width:22em;max-width:100%;text-align:center;background:red}"
            val page = pages(chapter(css, "A")).single()
            assertEquals("A", page.sourceText)
            // 内容按最小宽度居中，底色按容器可见范围裁剪。
            assertEquals(176f, page.tableLines.single().rect.center.x, 1f)
            assertEquals(320f, page.backgrounds.single().rect.width, .01f)
        }
    }

    @Test
    fun 横向伸缩达到边框盒上下限后向其他项分配余量() {
        val css = ".row{display:flex;gap:10px}.item{background:red;box-sizing:border-box;padding:0 5px}"
        val grow = pages(chapter(css + ".item{flex:1 1 0}.item:first-child{max-width:40px}", "A", "B")).single()
        assertEquals(listOf(40f, 270f), grow.backgrounds.map { it.rect.width })
        val shrink = pages(chapter(css + ".item{flex:0 1 200px}.item:first-child{min-width:190px}", "A", "B")).single()
        assertEquals(listOf(190f, 120f), shrink.backgrounds.map { it.rect.width })
    }

    @Test
    fun 横向弹性容器按父宽扣除百分比内边距后确定最小内容高() {
        val common = ".row{display:flex;width:50%;box-sizing:border-box;min-height:100px;background:blue}" +
            ".item{width:40px;background:red}"
        val relative = pages(chapter(common + ".row{padding-top:10%}", "A")).single()
        val absolute = pages(chapter(common + ".row{padding-top:32px}", "A")).single()
        assertEquals(relative.backgrounds.map { it.rect }, absolute.backgrounds.map { it.rect })
        assertEquals(relative.tableLines.single().rect, absolute.tableLines.single().rect)
        assertEquals(100f, relative.backgrounds.single { it.color == Color.Blue }.rect.height)
        assertEquals(68f, relative.backgrounds.single { it.color == Color.Red }.rect.height)
    }

    @Test
    fun 纵向定高容器扣除间隙并按最小高度收缩() {
        val css = ".row{display:flex;flex-direction:column;height:100px;gap:10px;justify-content:center}" +
            ".item{flex:0 1 80px;min-height:0;background:red}.item:first-child{min-height:60px}"
        val page = pages(chapter(css, "A", "B")).single()
        assertEquals("AB", page.sourceText)
        assertEquals(listOf(60f, 30f), page.backgrounds.map { it.rect.height })
        assertEquals(listOf(0f, 70f), page.backgrounds.map { it.rect.top })
    }

    @Test
    fun `横向 flex 三个等分项并排且原文连续`() {
        val chapter = chapter(
            ".row { display: flex; gap: 10px } .item { flex: 1 1 0; min-width: 0 }",
            "A", "B", "C",
        )
        val page = pages(chapter).single()
        assertEquals("ABC", page.sourceText)
        assertEquals(listOf(0f, 110f, 220f), page.textSlices.map { it.origin.x })
        assertEquals(3, page.tableLines.size)
        val index = ChapterCfiIndex(chapter)
        assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
        assertNotNull(index.resolve(assertNotNull(page.endCfi)))
    }

    @Test
    fun `justify-content center 将固定宽项整体居中`() {
        val chapter = chapter(
            ".row { display: flex; justify-content: center } .item { flex: none; width: 50px }",
            "A", "B",
        )
        val page = pages(chapter).single()
        assertEquals(listOf(110f, 160f), page.textSlices.map { it.origin.x })
        assertEquals("AB", page.sourceText)
    }

    @Test
    fun `flex-wrap 在容器宽度不足时换行`() {
        val chapter = chapter(
            ".row { display: flex; flex-wrap: wrap; gap: 0 } .item { flex: none; width: 180px }",
            "A", "B",
        )
        val page = pages(chapter).single()
        val lines = page.textSlices.sortedBy { it.origin.y }
        assertEquals(2, lines.size)
        assertTrue(lines[0].origin.y < lines[1].origin.y)
        assertEquals("AB", page.sourceText)
    }

    @Test
    fun `flex-direction column 回退普通块流`() {
        val chapter = chapter(
            ".row { display: flex; flex-direction: column; height: 200px; justify-content: space-between }" +
                " .item { flex: none; height: 20px; background: #eee }",
            "", "",
        )
        val page = pages(chapter).single()
        val boxes = page.backgrounds.sortedBy { it.rect.top }
        assertEquals(2, boxes.size)
        assertEquals(0f, boxes[0].rect.top, .01f)
        assertEquals(180f, boxes[1].rect.top, .01f)
        assertEquals("", page.sourceText)
    }

    @Test
    fun `纵向 flex 支持交叉轴居中与反向顺序`() {
        val center = chapter(
            ".row { display: flex; flex-direction: column; align-items: center }" +
                " .item { flex: none; width: 100px; height: 20px; background: #eee }",
            "", "",
        )
        val centerPage = pages(center).single()
        assertEquals(listOf(110f, 110f), centerPage.backgrounds.map { it.rect.left })
        val reverse = chapter(
            ".row { display: flex; flex-direction: column-reverse }" +
                " .item { flex: none; height: 20px; background: #eee }",
            "A", "B",
        )
        val reversePage = pages(reverse).single()
        assertEquals("AB", reversePage.sourceText)
        assertEquals(listOf(20f, 0f), reversePage.backgrounds.map { it.rect.top })
        val index = ChapterCfiIndex(reverse)
        assertEquals(listOf("A", "B"), reversePage.tableLines.map { it.textLayout.layoutInput.text.text })
        for (line in reversePage.tableLines) {
            val hit = assertNotNull(reversePage.hitTest(line.rect.center, index))
            assertEquals(line.sourceRuns.first().domPath, hit.point.sourcePath)
        }
    }

    @Test
    fun 反向纵列保留物理自动边距和页底完整性() {
        val rule = ".row{display:flex;flex-direction:column-reverse;height:160px;gap:10px}" +
            ".item{height:20px;flex:none;background:red}.item:first-child{margin:auto 0 6px}" +
            ".item:last-child{margin-bottom:auto}"
        val page = pages(chapter(rule, "甲", "乙", "丙")).single()
        assertEquals("甲乙丙", page.sourceText)
        assertEquals(listOf(134f, 67f, 0f), page.backgrounds.map { it.rect.top })
    }

    @Test
    fun 超页反向纵列按原文顺序分页() {
        val css = ".row{display:flex;flex-direction:column-reverse}.item{height:80px;flex:none}"
        val result = pages(chapter(css, "甲", "乙", "丙", "丁", "戊"))
        assertEquals(listOf("甲乙丙", "丁戊"), result.map { it.sourceText })
        assertTrue(result.all { page -> page.lines.all { it.rect.bottom <= 300f } })
    }

    @Test
    fun 反向换行从底部排列且原文与点击仍按文档顺序() {
        val rule = ".row{display:flex;flex-flow:row wrap-reverse;gap:10px;height:160px}" +
            ".item{width:150px;height:30px;flex:none;background:red}"
        for ((align, tops) in listOf("flex-start" to listOf(130f, 130f, 90f, 90f),
            "flex-end" to listOf(40f, 40f, 0f, 0f))) {
            val chapter = chapter(rule + ".row{align-content:$align}", "甲", "乙", "丙", "丁")
            val page = pages(chapter).single()
            assertEquals("甲乙丙丁", page.sourceText)
            assertEquals(tops, page.backgrounds.map { it.rect.top })
            val index = ChapterCfiIndex(chapter)
            for (line in page.tableLines) {
                val hit = assertNotNull(page.hitTest(line.rect.center, index))
                assertEquals(line.sourceRuns.first().domPath, hit.point.sourcePath)
            }
        }
    }

    @Test
    fun 超页反向换行不把末行当作第一页的原文() {
        val rule = ".row{display:flex;flex-flow:row wrap-reverse;gap:10px}" +
            ".item{width:150px;height:120px;flex:none;background:red}"
        val result = pages(chapter(rule, "甲", "乙", "丙", "丁", "戊", "己"))
        assertEquals(listOf("甲乙丙丁", "戊己"), result.map { it.sourceText })
        assertEquals(listOf(0, 4), result.map { it.firstOffset })
        assertEquals(listOf(4, 6), result.map { it.endOffset })
    }

    @Test
    fun 纵向换列以各列最宽项定位且两个方向独立反转() {
        val css = ".row{display:flex;height:110px;gap:10px;align-items:center;align-content:space-between}" +
            ".item{width:80px;height:40px;flex:none;background:red}.item:nth-child(2){width:60px}" +
            ".item:nth-child(3){width:100px}"
        for (main in listOf("column", "column-reverse")) for (wrap in listOf("wrap", "wrap-reverse")) {
            val chapter = chapter(css + ".row{flex-flow:$main $wrap}", "甲", "乙", "丙", "丁")
            val page = pages(chapter).single()
            assertEquals("甲乙丙丁", page.sourceText)
            val rects = page.backgrounds.map { it.rect }
            val x = if (wrap == "wrap") listOf(0f, 10f, 220f, 230f) else listOf(240f, 250f, 0f, 10f)
            val y = if (main == "column") listOf(0f, 50f, 0f, 50f) else listOf(70f, 20f, 70f, 20f)
            assertEquals(x, rects.map { it.left })
            assertEquals(y, rects.map { it.top })
            val index = ChapterCfiIndex(chapter)
            for (line in page.tableLines) {
                val hit = assertNotNull(page.hitTest(line.rect.center, index))
                assertEquals(line.sourceRuns.first().domPath, hit.point.sourcePath)
            }
        }
    }

    @Test
    fun 纵向换列按列独立分配高度和拉伸宽度() {
        val css = ".row{display:flex;flex-flow:column wrap;height:110px;gap:10px 8px;direction:rtl}" +
            ".item{height:40px;flex:1 0 auto;background:red}.item:first-child{flex-grow:3}"
        val page = pages(chapter(css, "甲", "乙", "丙", "丁")).single()
        val rects = page.backgrounds.map { it.rect }
        assertEquals(listOf(164f, 164f, 0f, 0f), rects.map { it.left })
        assertEquals(List(4) { 156f }, rects.map { it.width })
        assertEquals(listOf(55f, 45f, 50f, 50f), rects.map { it.height })
    }

    @Test
    fun 纵向主轴的自动边距在伸缩之后均分余高并优先于对齐() {
        val base = ".row{display:flex;flex-direction:column;height:130px;row-gap:5px;justify-content:center}" +
            ".item{height:20px;flex:none;background:red}"
        fun tops(extra: String): List<Float> {
            val page = pages(chapter(base + extra, "甲", "乙", "丙")).single()
            return page.backgrounds.map { it.rect.top }.sorted()
        }
        assertEquals(listOf(0f, 25f, 110f), tops(".item:last-child{margin-top:auto}"))
        assertEquals(listOf(0f, 85f, 110f), tops(".item:first-child{margin-bottom:auto}"))
        assertEquals(listOf(20f, 45f, 90f), tops(".item:first-child{margin-top:auto}.item:last-child{margin:auto 0}"))
        assertEquals(listOf(0f, 25f, 110f), tops(".item:nth-child(2){flex-grow:1;max-height:40px}" +
            ".item:last-child{margin-top:auto}"))
    }

    @Test
    fun 纵向居中的自动宽度引文框按可用宽度换行并保留右对齐出处() {
        val quote = "引文正文".repeat(12)
        val card = EpubElement("div", mapOf("class" to "card"), listOf(
            EpubElement("p", emptyMap(), listOf(EpubText(quote))),
            EpubElement("cite", emptyMap(), listOf(EpubText("出处"))),
        ))
        val css = ".row{display:flex;flex-direction:column;align-items:center}" +
            ".card{margin:0 16px;padding:8px;border:2px solid black}" +
            "p{margin:0;text-indent:2em}cite{display:block;text-align:right}"
        val page = pages(chapterWithItems(css, card)).single()
        val frame = page.borders.single().rect
        assertEquals(16f, frame.left, .01f)
        assertEquals(304f, frame.right, .01f)
        assertEquals(quote + "出处", page.sourceText)
        assertTrue(page.tableLines.size >= 4)
        assertTrue(page.tableLines.all { it.rect.left >= 26f && it.rect.right <= 294.01f })
        assertEquals(294f, page.tableLines.last().rect.right, .01f)
    }

    @Test
    fun `页面根纵向 flex 按页高居中`() {
        val path = "OPS/flex.xhtml"
        val items = listOf(
            EpubElement("div", mapOf("class" to "item"), listOf(EpubText("A"))),
            EpubElement("div", mapOf("class" to "item"), listOf(EpubText("B"))),
        )
        val body = EpubElement("body", emptyMap(), items)
        val css = "html, body { margin: 0; padding: 0 }" +
            " body { display: flex; flex-direction: column; justify-content: center }" +
            " body { font-size: 16px; line-height: 20px } .item { flex: none; height: 20px }"
        val chapter = EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, css)),
        )
        val page = pages(chapter).single()
        assertEquals(130f, page.tableLines.first().rect.top, .01f)
        assertEquals("AB", page.sourceText)
    }

    @Test
    fun `容器高度参与交叉轴居中与 stretch`() {
        val chapter = chapterWithItems(
            ".row { display: flex; height: 60px; justify-content: center; align-items: center }" +
                " .a { flex: none; width: 36px; height: 16px; border: 2px solid #000; background: #eee }" +
                " .b { flex: none; width: 66px; height: 26px; border: 2px solid #000; background: #eee }",
            EpubElement("div", mapOf("class" to "item a"), emptyList()),
            EpubElement("div", mapOf("class" to "item b"), emptyList()),
        )
        val page = pages(chapter).single()
        val boxes = page.backgrounds.sortedBy { it.rect.left }
        assertEquals(2, boxes.size)
        assertEquals(105f, boxes[0].rect.left, .01f)
        assertEquals(145f, boxes[1].rect.left, .01f)
        assertEquals(20f, boxes[0].rect.top, .01f)
        assertEquals(15f, boxes[1].rect.top, .01f)
    }

    @Test
    fun `flex-wrap 的 align-content 在容器余高内分布行`() {
        val chapter = chapterWithItems(
            ".row { display: flex; flex-wrap: wrap; align-content: space-between;" +
                " width: 242px; height: 162px; gap: 10px 12px }" +
                " .item { flex: none; width: 110px; height: 40px; box-sizing: border-box; background: #eee }",
            *Array(5) { EpubElement("div", mapOf("class" to "item"), emptyList()) },
        )
        val page = pages(chapter).single()
        val tops = page.backgrounds.map { it.rect.top }.distinct().sorted()
        assertEquals(3, tops.size)
        assertEquals(0f, tops[0], .01f)
        assertEquals(61f, tops[1], .01f)
        assertEquals(122f, tops[2], .01f)
    }

    @Test
    fun `flex 子项内的标题与段落都进入正式格位`() {
        val card = EpubElement("div", mapOf("class" to "card"), listOf(
            EpubElement("h2", emptyMap(), listOf(EpubText("甲"))),
            EpubElement("p", emptyMap(), listOf(EpubText("第一张卡片正文"))),
        ))
        val chapter = chapterWithItems(
            ".card { flex: 1 1 0; min-width: 0; padding: 12px; background: #eef3f8 }" +
                " h2 { font-size: 18px; margin: 0 0 8px } p { margin: 0 }",
            card,
        )
        val page = pages(chapter).single()
        assertEquals("甲第一张卡片正文", page.sourceText)
        assertEquals(2, page.textSlices.size)
        assertTrue(page.textSlices[0].origin.y < page.textSlices[1].origin.y)
    }

    @Test
    fun `弹性卡片的半透明底色只绘制一次并保留文字阴影和行内高亮`() {
        val card = EpubElement("div", mapOf("class" to "card"), listOf(
            EpubElement("div", emptyMap(), listOf(EpubText("书名"))),
            EpubElement("div", emptyMap(), listOf(EpubText("作者"),
                EpubElement("span", emptyMap(), listOf(EpubText("推荐"))))),
        ))
        val chapter = chapterWithItems(
            ".row { display: flex; flex-direction: column; align-items: center }" +
                " .card { background: rgba(0,0,0,.6); color: white; text-shadow: 0 1px 3px rgba(0,0,0,.8);" +
                " border-radius: 8px; padding: 10px; width: 90%; text-align: center } span { background: yellow }",
            card,
        )
        val page = pages(chapter).single()
        val black = Color.Black.copy(alpha = .6f)
        assertEquals(1, page.backgrounds.count { it.color == black })
        val spans = page.textSlices.flatMap { it.layout.layoutInput.text.spanStyles }
        assertTrue(spans.none { it.item.background == black })
        assertTrue(spans.any { it.item.shadow != null })
        assertTrue(page.backgrounds.any { it.color == Color.Yellow })
    }

    @Test
    fun 跨页弹性子项仅首尾保留内边距且显式克隆仍逐页保留() {
        val rows = List(6) { EpubElement("div", mapOf("class" to "line"), listOf(EpubText("$it"))) }
        val item = EpubElement("div", mapOf("class" to "item"), rows)
        for ((rule, expected) in listOf("" to listOf("01234", "5"), "box-decoration-break:clone" to listOf("0123", "45"))) {
            val css = ".row{display:flex}.item{width:100%;padding:30px 0 50px;$rule}" +
                ".line{display:flex;line-height:50px}"
            val result = pages(chapterWithItems(css, item))
            assertEquals(expected, result.map { it.sourceText }, rule)
            assertEquals(if (rule.isEmpty()) 0f else 30f, result.last().tableLines.first().rect.top)
        }
    }

    @Test
    fun 居中卡片保留固定字号和内边距且真正超高时续页() {
        val css = ".row{display:flex;justify-content:center;align-items:center;min-height:300px;padding:20px;box-sizing:border-box}" +
            ".item{width:95%;padding:20px;box-sizing:border-box;background:red;overflow:hidden}" +
            ".line{font-size:16px;line-height:1.5}"
        val rows = List(8) { EpubElement("div", mapOf("class" to "line"), listOf(EpubText("$it"))) }
        val chapter = chapterWithItems(css, EpubElement("div", mapOf("class" to "item"), rows))
        for (size in listOf(16f, 20f, 21f)) {
            val reader = CssReaderStyle(fontSize = size, paragraphSpacing = 10f)
            val root = prepareChapterStyles(chapter, readerStyle = reader).root
            val page = paginateChapter(chapter, root, 320, 300, measurer, trimTextEdges = false).single()
            val card = page.backgrounds.single { it.color == Color.Red }.rect
            assertEquals(266f, card.width, .1f)
            assertEquals(160f, card.center.x, .1f)
            assertEquals("01234567", page.sourceText)
            val short = paginateChapter(chapter, root, 320, 180, measurer, trimTextEdges = false)
            assertEquals(2, short.size)
            assertEquals(page.sourceText, short.joinToString("") { it.sourceText })
        }
    }

    @Test
    fun 弹性项相对字号继承容器倍率且根字号与局部计算各用自身基准() {
        val css = ".row{display:flex;font-size:.75em}.item:nth-child(2){font-size:130%}" +
            ".item:nth-child(3){font-size:.75rem}.item:last-child{font-size:calc(1em - 2px)}"
        val root = prepareChapterStyles(chapter(css, "甲", "乙", "丙", "丁"),
            readerStyle = CssReaderStyle(fontSize = 20f)).root
        val body = root.children.single() as StyledElement
        val row = body.children.single() as StyledElement
        assertEquals(listOf(15f, 19.5f, 15f, 12.5f), row.children.map { (it as StyledElement).style.fontSize })
    }

    @Test
    fun 居中卡片保留相对字号计算且普通弹性行仍随阅读字号缩放() {
        for ((align, fixed) in listOf("center" to 16f, "flex-start" to 20f)) {
            val css = ".row{display:flex;justify-content:center;align-items:$align}" +
                ".item{font-size:16px}.item:last-child{font-size:1.5em}"
            val root = prepareChapterStyles(chapter(css, "甲", "乙"), readerStyle = CssReaderStyle(fontSize = 20f)).root
            val body = root.children.single() as StyledElement
            val row = body.children.single() as StyledElement
            assertEquals(listOf(fixed, 30f), row.children.map { (it as StyledElement).style.fontSize })
        }
    }

    private fun pages(chapter: EpubChapter): List<ReaderPage> =
        paginateChapter(chapter, styleChapter(chapter), 320, 300, measurer, trimTextEdges = false)

    private fun chapter(css: String, vararg texts: String): EpubChapter {
        val items = texts.map { EpubElement("div", mapOf("class" to "item"), listOf(EpubText(it))) }
        return chapterWithItems(css, *items.toTypedArray())
    }

    private fun chapterWithItems(css: String, vararg items: EpubNode): EpubChapter {
        val path = "OPS/flex.xhtml"
        val row = EpubElement("div", mapOf("class" to "row"), items.toList())
        val body = EpubElement("body", emptyMap(), listOf(row))
        val base = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } div { margin: 0 }"
        return EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, base + css)))
    }
}
