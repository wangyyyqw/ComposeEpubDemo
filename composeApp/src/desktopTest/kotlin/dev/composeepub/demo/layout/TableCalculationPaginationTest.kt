package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import dev.composeepub.demo.ui.paintDisplayBoxPage
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString

class TableCalculationPaginationTest {
    @Test
    fun 固定列区分可求值和混合百分比的比较函数() {
        for ((width, expected) in listOf("clamp(56px, 16%, 80px)" to 160f, "min(10%, 20%)" to 32f,
            "min(110px, max(144px, 72px))" to 110f)) {
            val body = "<table><colgroup><col style='width:$width'/><col/></colgroup>" +
                "<tr><td>甲</td><td>乙</td></tr></table>"
            render(body, "table{width:100%;table-layout:fixed;border-spacing:0}", "甲乙") { _, pages ->
                assertEquals(expected, cells(pages).first().width, .01f, width)
            }
        }
    }

    @Test
    fun 满宽表格默认包含左右边框并尊重作者显式盒模型() {
        val body = "<table><tr><td>甲</td><td>乙</td></tr></table>"
        for ((sizing, right) in listOf("" to 320f, "box-sizing:content-box" to 322f)) {
            val css = "table{width:100%;margin:0 auto;border-collapse:collapse;border:1px solid black;$sizing}"
            render(body, css, "甲乙") { _, pages ->
                val frame = pages.single().borders.single { !it.tableCell }
                assertEquals(0f, frame.rect.left, .01f)
                assertEquals(right, frame.rect.right, .01f)
                assertEquals(right - 1f, cells(pages).maxOf { it.right }, .01f)
            }
        }
    }

    @Test
    fun 折叠表格末列与外框共用右边线且保留列间线() {
        val body = "<table><tr><td>甲</td><td>乙</td></tr></table>"
        val css = "table{width:100%;border-collapse:collapse;border:1px solid #333;border-top-width:2px}" +
            "td{border-right:1px solid #555;border-top:1px solid #555}"
        render(body, css, "甲乙") { _, pages ->
            val borders = pages.single().borders.filter { it.tableCell }
            assertEquals(320f, borders.last().rect.right, .01f)
            assertEquals(borders.last().rect.left, borders.first().rect.right, .01f)
            assertEquals(0f, borders.first().sides.top.effectiveWidth)
        }
    }

    @Test
    fun `表宽calc及百分比只按真实父盒求值一次`() {
        for ((width, expected) in listOf("calc(75% - 20px)" to 220f, "75%" to 240f)) {
            render("<table><tr><td>甲😀</td><td>乙</td></tr></table>", "table {width:$width}", "甲😀乙") { _, pages ->
                assertEquals(expected, cells(pages).maxOf { it.right }, .01f, width)
            }
        }
        render("<div class='parent'><table><tr><td>甲😀</td><td>乙</td></tr></table></div>",
            ".parent {width:calc(100% - 40px)} table {width:calc(50% + 20px)}", "甲😀乙") { _, pages ->
            assertEquals(160f, cells(pages).maxOf { it.right }, .01f)
        }
    }

    @Test
    fun `自动布局列calc以已求值的表内容宽为百分比基准`() {
        render("""
            <table><colgroup><col style='width:calc(25% + 10px)'/><col/></colgroup>
              <tr><td>甲😀</td><td>乙</td></tr><tr><td>丙</td><td>丁</td></tr>
            </table>
        """.trimIndent(), "table {width:75%}", "甲😀乙丙丁") { _, pages ->
            assertEquals(listOf(70f, 170f, 70f, 170f), cells(pages).map { it.width })
        }
    }

    @Test
    fun `自动布局首行格宽calc补未声明列且col声明优先`() {
        for ((column, expected) in listOf("" to 100f,
            "<colgroup><col style='width:calc(25% + 10px)'/><col/></colgroup>" to 70f)) {
            render("""
                <table>$column<tr><td style='width:calc(50% - 20px)'>甲😀</td><td>乙</td></tr>
                  <tr><td style='width:200px'>丙</td><td>丁</td></tr>
                </table>
            """.trimIndent(), "table {width:75%}", "甲😀乙丙丁") { _, pages ->
                assertEquals(expected, cells(pages).first().width, .01f)
                assertEquals(expected, cells(pages)[2].width, .01f, "后续行不能重写列声明")
                assertEquals(240f, cells(pages).maxOf { it.right }, .01f)
            }
        }
    }

    @Test
    fun `首行跨列声明仅约束起始列且来源和合并区域保留`() {
        render("""
            <table><tr><td colspan='2' style='width:calc(50% - 20px)'>合😀</td><td>末</td></tr>
              <tr><td>甲</td><td>乙</td><td>丙</td></tr>
            </table>
        """.trimIndent(), "table {width:240px}", "合😀末甲乙丙") { _, pages ->
            val rects = cells(pages)
            assertEquals(100f, rects[2].width, .01f)
            assertEquals(rects[2].width + rects[3].width, rects[0].width, .01f)
            assertEquals(rects[0].right, rects[1].left, .01f)
        }
    }

    @Test
    fun `固定列calc按扣除间距后的表宽求值并保持跨页表头与原文`() {
        val value = "甲".repeat(36) + "😀"
        val rows = (0..5).joinToString("") { "<tr><td>$value</td><td>乙$it</td></tr>" }
        render("""
            <table><colgroup><col style='width:calc(50% - 10px)'/><col/></colgroup>
              <thead><tr><th style='width:999px'>列甲</th><th>列乙</th></tr></thead>
              <tbody>$rows</tbody>
            </table>
        """.trimIndent(), """
            table {width:calc(75% - 20px);table-layout:fixed;border-spacing:4px}
            td,th {padding:2px;border:1px solid black}
        """.trimIndent(), "列甲列乙" + (0..5).joinToString("") { value + "乙$it" }, height = 90) { _, pages ->
            assertTrue(pages.size > 1)
            val rects = cells(pages)
            assertEquals(setOf(4f to 94f, 102f to 114f), rects.map { it.left to it.width }.toSet())
            assertEquals(220f, rects.maxOf { it.right } + 4f, .01f)
            assertTrue(pages.drop(1).all { page -> page.textSlices.any { it.layout.layoutInput.text.text == "列甲" } })
        }
    }

    @Test
    fun `固定列百分比与等价calc使用同一可分配宽`() {
        val widths = mutableListOf<List<Float>>()
        for (width in listOf("50%", "calc(50%)")) {
            render("<table><colgroup><col style='width:$width'/><col/></colgroup><tr><td>甲😀</td><td>乙</td></tr></table>",
                "table {width:220px;table-layout:fixed;border-spacing:4px} td {padding:2px;border:1px solid black}",
                "甲😀乙") { _, pages -> widths += cells(pages).map { it.width } }
        }
        assertEquals(listOf(104f, 104f), widths[0])
        assertEquals(widths[0], widths[1])
    }

    @Test
    fun `合并边框半宽仅参与网格测量而文字按整边框定位`() {
        render("<table><tr><td>甲😀</td></tr></table>", """
            table {width:160px;border-collapse:collapse}
            td {font-size:16px;line-height:27.2px;padding:6.4px 9.6px;border:1px solid black}
        """.trimIndent(), "甲😀") { _, pages ->
            val line = pages.single().tableLines.first()
            assertEquals(10.6f, line.layoutOrigin.x, .01f)
            assertEquals(7.4f, line.rect.top, .01f)
            assertEquals(13.8f, cells(pages).single().height - line.rect.height, .01f,
                "emoji可抬高真实行框，但网格内缩仍只含半条合并边框")
        }
    }

    @Test
    fun 自动列按扣除间距后的宽度分配百分比且定宽内容格补齐内距() {
        val css = "table{width:276px;border-spacing:6px 3px}td{padding:3px 7px}"
        val row = "<tr><td>甲</td><td>乙</td><td>丙</td></tr>"
        val col = "<colgroup><col style='width:25%'/><col style='width:70px'/><col/></colgroup>"
        val first = row.replace("<td>甲", "<td style='width:25%'>甲")
            .replace("<td>乙", "<td style='width:70px'>乙")
        for ((body, expected) in listOf(
            col + row to listOf(63f, 70f, 119f),
            first to listOf(63f, 84f, 105f),
            first.replace("70px", "70px;box-sizing:border-box") to listOf(63f, 70f, 119f),
        )) {
            render("<table>$body</table>", css, "甲乙丙") { _, pages ->
                assertEquals(expected, cells(pages).map { it.width })
            }
        }
    }

    @Test
    fun 百分比合并格按列净宽分配且只在合并后补回内部间距() {
        val body = "<table><tr><td colspan='2' style='width:60%'>云层</td><td>末</td></tr>" +
            "<tr><td>甲</td><td>乙</td><td>丙</td></tr></table>"
        for (layout in listOf("fixed", "auto")) {
            val css = "table{width:276px;table-layout:$layout;border-spacing:6px 3px}td{padding:3px 7px}"
            render(body, css, "云层末甲乙丙") { _, pages ->
                val rects = cells(pages)
                assertEquals(157.2f, rects[0].width, .01f, layout)
                assertEquals(75.6f, rects[2].width, .01f, layout)
                assertEquals(rects[0].right, rects[3].right, .01f, layout)
                assertEquals(100.8f, rects[4].width, .01f, layout)
            }
        }
    }

    @Test
    fun 固定列组和首行边框盒按各自声明分配余量() {
        val css = "table{width:240px;table-layout:fixed;border-spacing:2px}td{padding:2px;border:1px solid}"
        val rows = "<tr><td>甲</td><td>乙</td><td>丙</td></tr>"
        val cases = listOf(
            "<colgroup span='2' style='width:50px'/>$rows" to listOf(50f, 50f, 132f),
            "<colgroup><col style='width:40px'/><col style='width:80px'/><col style='width:40px'/></colgroup>$rows" to
                listOf(58f, 116f, 58f),
            rows.replace("<td>乙", "<td style='width:60px;box-sizing:border-box'>乙") to listOf(86f, 60f, 86f),
        )
        for ((body, expected) in cases) render("<table>$body</table>", css, "甲乙丙") { _, pages ->
            assertEquals(expected, cells(pages).map { it.width })
        }
    }

    @Test
    fun 定高表先满足行约束再按自然高度分配剩余空间() {
        val body = "<table><tr><td>甲</td></tr><tr><td>乙<br/>丙</td></tr><tr><td>丁</td></tr></table>"
        val css = "table{width:260px;height:166px;border-spacing:6px 3px}td{line-height:24px}"
        for ((rule, expected) in listOf(
            "tr:first-child{height:40%}" to listOf(64f, 60f, 30f),
            "td{height:40%}tr+tr td{height:auto}" to listOf(64f, 60f, 30f),
            "tr:first-child{height:34px}" to listOf(34f, 80f, 40f),
            "table{height:64px}" to listOf(24f, 48f, 24f),
        )) {
            render(body, css + rule, "甲乙\n丙丁") { _, pages ->
                assertEquals(expected, cells(pages).map { it.height }, rule)
            }
        }
    }

    @Test
    fun 跨行格不锁死各行且定高表保留行间距() {
        val body = "<table><tr><td rowspan='2'>甲</td><td>乙</td></tr><tr><td>丙</td></tr>" +
            "<tr><td>丁</td><td>戊</td></tr></table>"
        val css = "table{width:260px;min-height:132px;border-spacing:6px 3px}td{line-height:24px}td[rowspan]{height:60px}"
        render(body, css, "甲乙丙丁戊") { _, pages ->
            val rects = cells(pages)
            assertEquals(87.44444f, rects.first().height, .01f)
            assertEquals(rects[1].height + rects[2].height + 3f, rects.first().height, .01f)
            assertEquals(129f, rects.last().bottom, .01f)
        }
    }

    @Test
    fun 右起表格只翻转格位且跨行合并与原文命中一致() {
        val css = "table{width:280px;table-layout:fixed;direction:rtl;border-spacing:4px}"
        val body = """<table><colgroup><col style="width:60px"/><col style="width:80px"/><col/></colgroup>
            <tr><th colspan="2">驿路</th><th>宿</th></tr>
            <tr><td rowspan="2">甲</td><td>东</td><td>渡口</td></tr>
            <tr><td colspan="2">西</td></tr></table>"""
        render(body, css, "驿路宿甲东渡口西") { chapter, pages ->
            val page = pages.single()
            val rects = cells(pages)
            assertEquals(listOf(132f, 4f, 216f, 132f, 4f, 4f), rects.map { it.left })
            assertEquals(listOf(144f, 124f, 60f, 80f, 124f, 208f), rects.map { it.width })
            val line = page.tableLines.single { it.textLayout.layoutInput.text.text == "甲" }
            assertTrue(rects[2].contains(line.rect.center))
            val index = ChapterCfiIndex(chapter)
            val hit = assertNotNull(page.hitTest(line.rect.center, index))
            assertEquals(3, hit.offset)
            assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
        }
    }

    @Test
    fun 竖排单元格按列宽参与自动分列且按书写方向换列() {
        val body = "<table><tr><td>甲乙丙丁</td><td>末</td></tr></table>"
        for ((mode, left) in listOf("vertical-rl" to listOf(20f, 0f), "vertical-lr" to listOf(0f, 20f))) {
            val css = "td:first-child{writing-mode:$mode;text-orientation:upright;font-size:16px;line-height:20px;height:32px}"
            render(body, css, "甲乙丙丁末") { chapter, pages ->
                val page = pages.single()
                val rect = cells(pages).first()
                assertEquals(40f, rect.width, .01f)
                assertEquals(32f, rect.height, .01f)
                val columns = page.tableLines.filter { it.verticalGlyphs.isNotEmpty() }
                assertEquals(left, columns.map { it.rect.left })
                assertEquals(listOf(2, 2), columns.map { it.verticalGlyphs.size })
                val cfi = ChapterCfiIndex(chapter)
                for (column in columns) for (glyph in column.verticalGlyphs) {
                    assertTrue(rect.contains(glyph.rect.center))
                    val point = assertNotNull(page.hitTest(glyph.rect.center, cfi)).point
                    assertEquals(column.sourceRuns.first().domPath, point.sourcePath)
                }
                assertTrue(page.textSlices.none { slice -> columns.any { it.textLayout === slice.layout } })
            }
        }
    }

    @Test
    fun 竖排自动高度随实际字格增长且固定宽表内靠起边排列() {
        val body = "<table><tr><td>甲乙丙丁</td><td>末</td></tr></table>"
        val css = "table{width:200px;table-layout:fixed}td:first-child{writing-mode:vertical-rl;" +
            "text-orientation:upright;font-size:16px;line-height:20px}"
        render(body, css, "甲乙丙丁末") { _, pages ->
            val line = pages.single().tableLines.first()
            assertEquals(Rect(80f, 0f, 100f, 64f), line.rect)
            assertEquals(64f, cells(pages).last().height)
        }
    }

    @Test
    fun 跨页竖排表头逐字绘制且只消费一次原文() {
        val rows = (1..8).joinToString("") { "<tr><td>行$it</td></tr>" }
        val html = "<table><thead><tr><th>甲乙</th></tr></thead><tbody>$rows</tbody></table>"
        val css = "table{width:80px;table-layout:fixed}th{writing-mode:vertical-rl;" +
            "text-orientation:upright;font-size:16px;line-height:20px}"
        render(html, css, "甲乙" + (1..8).joinToString("") { "行$it" }, height = 72) { _, pages ->
            assertTrue(pages.size > 1)
            val headers = pages.map { page -> paintDisplayBoxPage(page).getRGB(60, 0, 20, 32, null, 0, 20) }
            assertTrue(headers.first().toSet().size > 1)
            assertTrue(headers.all { it.contentEquals(headers.first()) })
        }
    }

    private fun cells(pages: List<ReaderPage>): List<Rect> = pages.flatMap { page -> page.backgrounds.map { it.rect } }

    private fun render(
        body: String, css: String, expected: String, height: Int = 812,
        test: (EpubChapter, List<ReaderPage>) -> Unit,
    ) {
        val base = "html,body,p,table,td,th {margin:0;padding:0} table {border-spacing:0} " +
            "td,th {background:white;font-size:8px;line-height:12px;text-align:left;vertical-align:top}"
        withEpubBook(progressBookEntries(listOf(body), base + css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val supply = ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("probe-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes }
            val platform = desktopReaderFontPlatform(supply)
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapter(chapter, styled.root, 320, height,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve, trimTextEdges = true)
                assertSource(chapter, pages, expected)
                test(chapter, pages)
            } finally { lease.close(); fonts.close() }
        }
    }

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, expected: String) {
        assertEquals(expected, pages.joinToString("") { it.sourceText })
        val index = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            offset = page.endOffset
            assertNotNull(index.resolve(assertNotNull(page.firstCfi, "页首 $offset，原文 ${page.sourceText}")))
            assertNotNull(index.resolve(assertNotNull(page.endCfi, "页末 $offset，原文 ${page.sourceText}")))
            for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
                assertNotNull(index.resolve(assertNotNull(index.pointAt(run.domPath, run.domStart))))
                assertNotNull(index.resolve(assertNotNull(index.pointAt(run.domPath, run.domEnd))))
            }
        }
        assertEquals(expected.length, offset)
    }
}
