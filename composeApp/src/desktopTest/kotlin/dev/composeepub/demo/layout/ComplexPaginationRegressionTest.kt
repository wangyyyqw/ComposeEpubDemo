package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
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
import kotlin.test.assertTrue

/** 第28项：超高单行、嵌套表格、跨页浮动栏组与多页嵌套 Flex 的真实 EPUB 分页合同。 */
class ComplexPaginationRegressionTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 超出栏宽的表格回退到整行且前后正文不丢失() {
        val css = "*{margin:0;padding:0;font-size:12px;line-height:16px}" +
            ".cols{column-count:2;column-gap:20px}table{width:200px;table-layout:fixed;border-collapse:collapse}"
        val body = "<div class='cols'><p>前</p><table><tr><td>甲</td><td>乙</td></tr></table><p>后</p></div>"
        render(body, css, 96) { chapter, pages ->
            val page = pages.single()
            assertEquals("前甲乙后", page.sourceText)
            assertEquals(100f, page.tableLines.single { it.label == "乙" }.rect.left, .01f)
            assertTrue(page.lines.last().rect.top >= page.tableLines.last().rect.bottom)
            assertOffsetsAndCfis(chapter, pages)
        }
    }

    @Test
    fun 栏内段首浮图按单栏宽度绕排并保留原文命中() {
        val body = "<div class='cols'><p><img src='a.png'/>东岸</p>" +
            "<p><img class='right' src='a.png'/>西岸</p></div><p>尾</p>"
        val css = "*{margin:0;padding:0;font-size:10px;line-height:10px}" +
            ".cols{column-count:2;column-gap:20px}img{float:left;width:40%;height:30px;margin-right:6px}" +
            ".right{float:right;margin:0 0 0 6px}"
        for (copies in listOf(1, 4)) render(body.repeat(copies), css, 65, ImageBitmap(64, 32)) { chapter, pages ->
            assertEquals("\uFFFC东岸\uFFFC西岸尾".repeat(copies), pages.joinToString("") { it.sourceText })
            assertOffsetsAndCfis(chapter, pages)
            val first = pages.first()
            assertEquals(listOf(0f, 196f), first.images.map { it.contentRect.left })
            assertEquals(listOf(50f, 130f, 0f), first.lines.map { it.rect.left })
            assertEquals(30f, first.lines.last().rect.top, .01f)
            val index = ChapterCfiIndex(chapter)
            val offsets = pages.flatMap { it.images }.map { it.anchorOffset }
            assertEquals((0 until copies).flatMap { listOf(it * 7, it * 7 + 3) }, offsets)
            for (page in pages) for (image in page.images) {
                assertEquals(44f, image.contentRect.width, .01f)
                val hit = assertNotNull(page.hitTest(image.contentRect.center, index))
                assertEquals(image.anchorOffset, hit.offset)
                assertEquals(image.cfi, hit.cfi)
            }
        }
    }

    @Test
    fun 双栏内合并表格按栏宽续排并保留表头与前后段落() {
        val css = "*{margin:0;padding:0;font-size:12px;line-height:16px}" +
            ".cols{column-count:2;column-gap:20px}table{width:100%;table-layout:fixed;border-collapse:collapse}"
        for (count in listOf(1, 10)) {
            val rows = (1..count).joinToString("") {
                "<tr><td rowspan='2'>左$it</td><td>上$it</td></tr><tr><td>下$it</td></tr>"
            }
            val table = "<table><thead><tr><th colspan='2'>表头</th></tr></thead><tbody>$rows</tbody></table>"
            for (inner in listOf(table, "<div>$table</div>")) {
                render("<div class='cols'><p>前文</p>$inner<p>后文</p></div>", css, 96) { chapter, pages ->
                    assertEquals(ChapterTextCoordinates(chapter, styleChapter(chapter)).text,
                        pages.joinToString("") { it.sourceText })
                    assertOffsetsAndCfis(chapter, pages)
                    val lines = pages.flatMap { it.tableLines }
                    val left = lines.single { it.label == "左1" }
                    val right = lines.single { it.label == "上1" }
                    assertEquals(55f, right.rect.left - left.rect.left, .01f)
                    assertTrue(lines.all { it.rect.bottom <= 96f && (it.rect.right <= 110f || it.rect.left >= 130f) })
                    if (count == 1) assertEquals(1, pages.size) else {
                        assertTrue(pages.size > 1)
                        assertTrue(lines.any { it.rect.left == 130f })
                        assertTrue(lines.any { it.rect.left == 0f })
                    }
                    for (page in pages.filter { it.tableLines.isNotEmpty() }) {
                        assertTrue(page.textSlices.any { it.layout.layoutInput.text.text == "表头" })
                    }
                }
            }
        }
    }

    @Test
    fun 合并格内长短弹性项在重复表头下并排续排() {
        val rows = (1..18).joinToString("") { number ->
            if (number == 12) "<p><a href='#start'>行12</a></p>" else "<p>行$number</p>"
        }
        val picture = "<p><img src='a.png' style='width:50%;height:12px'/>图</p>"
        val cards = "<div class='cards'><div><p id='start'>开头</p>$picture$rows$picture</div><div>短栏</div></div>"
        val body = "<table><thead><tr><th colspan='2'>表头</th></tr></thead><tbody>" +
            "<tr><td rowspan='2'>$cards</td><td>旁一</td></tr><tr><td>旁二</td></tr></tbody></table>"
        val css = "*{margin:0;padding:0;font-size:12px;line-height:16px}" +
            "table{width:100%;table-layout:fixed;border-collapse:collapse}.cards{display:flex}.cards>div{flex:1;min-width:0}"
        for (height in listOf(96, 128)) {
            render(body, css, height, ImageBitmap(12, 12)) { chapter, pages ->
                val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
                assertEquals(coordinates.text, pages.joinToString("") { it.sourceText })
                val lines = pages.flatMap { it.tableLines }
                val first = lines.single { it.label == "开头" }
                val right = lines.single { it.label == "短栏" }
                assertEquals(first.rect.top, right.rect.top, .01f)
                assertEquals(60f, right.rect.left, .01f)
                assertTrue(pages.size >= 3)
                assertTrue(lines.all { it.rect.bottom <= height + .01f })
                assertTrue(pages.all { page -> page.textSlices.any { it.layout.layoutInput.text.text == "表头" } })
                assertEquals(2, pages.sumOf { it.images.size })
                val index = ChapterPageIndex(chapter, pages)
                for ((i, page) in pages.withIndex()) for (image in page.images) {
                    assertEquals(30f, image.rect.width, .01f)
                    assertEquals(assertNotNull(image.cfi), index.hitTest(i, image.rect.center)?.cfi)
                }
                assertOffsetsAndCfis(chapter, pages)
                for (i in 1..18) assertEquals(1, lines.count { it.label == "行$i" })
                for ((i, page) in pages.withIndex()) for (line in page.tableLines) {
                    val run = line.sourceRuns.first()
                    val point = line.layoutOrigin + line.textLayout.getBoundingBox(run.layoutStart).center
                    val hit = assertNotNull(index.hitTest(i, point), line.label)
                    assertEquals(run.domPath, hit.point.sourcePath, line.label)
                    if (line.label == "行12") {
                        assertTrue(i > 0)
                        assertEquals("#start", coordinates.nearestLink(hit.point.sourcePath)?.href)
                    }
                }
            }
        }
    }

    @Test
    fun 不可拆超高单行和表格行跨多页仍推进且原文只出现一次() {
        val huge = "<table class='huge'><tr><td>高</td></tr></table>"
        val body = "<p>前文</p>$huge<p>后文</p>"
        val css = "*{margin:0;padding:0;font-size:16px;line-height:20px}" +
            "table{border-collapse:collapse}td{padding:2px}.huge td{font-size:70px;line-height:70px;white-space:nowrap}"
        for (height in listOf(100, 76, 40)) {
            render(body, css, height) { chapter, pages ->
                assertEquals("前文高后文", pages.joinToString("") { it.sourceText })
                assertOffsetsAndCfis(chapter, pages)
                val line = pages.flatMap { it.tableLines }.single { it.textLayout.layoutInput.text.text == "高" }
                if (height >= 76) assertEquals(70f, line.rect.height, 1.5f)
                val glyph = line.textLayout.getBoundingBox(0).translate(line.layoutOrigin)
                assertTrue(glyph.top >= 0 && glyph.bottom <= height, "字号过大时字框仍须可见 $glyph")
                assertTrue(line.rect.bottom <= height)
                val page = pages.indexOfFirst { line in it.tableLines }
                val hit = assertNotNull(ChapterPageIndex(chapter, pages).hitTest(page, glyph.center))
                assertEquals(line.sourceRuns.single().domPath, hit.point.sourcePath)
                if (height < 96) assertTrue(pages.size >= 2, "超高行之后必须换页继续")
            }
        }
    }

    @Test
    fun 嵌套表格在三种高度下保持列位原文来源与命中() {
        val rows = (0..8).joinToString("") { "<tr><td>N$it</td><td>右边$it</td></tr>" }
        val body = "<table class='outer'><tr><td>前缀<table class='inner'>$rows</table>后缀</td>" +
            "<td>旁列</td></tr></table><p>END</p>"
        val css = "*{margin:0;padding:0;font-size:16px;line-height:20px}" +
            "table{border-collapse:collapse;width:240px;table-layout:fixed}td{padding:2px;border:1px solid #000}"
        val expected = "前缀" + (0..8).joinToString("") { "N${it}右边$it" } + "后缀旁列END"
        for (height in listOf(160, 140, 80)) {
            render(body, css, height) { chapter, pages ->
                assertEquals(expected, pages.joinToString("") { it.sourceText }.replace("\n", ""))
                val coordinates = ChapterTextCoordinates(chapter, styleChapter(chapter))
                assertEquals(coordinates.text, pages.joinToString("") { it.sourceText })
                assertOffsetsAndCfis(chapter, pages)
                assertTextHits(chapter, pages, expected)
                val lines = pages.flatMap { it.tableLines }
                assertTrue(pages.first().tableLines.any { it.label == "N0" })
                for (i in 0..8) {
                    val left = lines.single { it.label == "N$i" }
                    val right = lines.single { it.label == "右边$i" }
                    assertEquals(left.rect.top, right.rect.top, .01f)
                    assertTrue(right.rect.left > left.rect.left && right.rect.right <= 120f)
                    assertTrue(pages.any { left in it.tableLines && right in it.tableLines })
                }
                assertTrue(lines.all { it.rect.bottom <= height + .01f })
                assertEquals(1, lines.count { it.label == "旁列" })
            }
        }
    }

    @Test
    fun 内表按外格净宽分页且重复表头不重复原文() {
        val rows = (1..14).joinToString("") { "<tr><td>L$it</td><td>R$it</td></tr>" }
        val body = "<p>前</p><table><tr><td><table class='inner'><thead><tr><th>甲</th><th>乙</th></tr></thead>" +
            "<tbody>$rows</tbody></table></td><td>侧</td></tr></table><p>尾</p>"
        val css = "*{margin:0;padding:0;font-size:10px;line-height:12px}table{width:100%;table-layout:fixed;" +
            "border-collapse:collapse}td,th{padding:2px;border:1px solid red}.inner{width:80%}"
        render(body, css, 94) { chapter, pages ->
            assertEquals("前甲乙" + (1..14).joinToString("") { "L$it" + "R$it" } + "侧尾",
                pages.joinToString("") { it.sourceText })
            assertOffsetsAndCfis(chapter, pages)
            val parts = pages.filter { page -> page.tableLines.any { it.label.startsWith("L") } }
            assertTrue(parts.size >= 3)
            assertTrue(parts.first().tableLines.any { it.label == "侧" })
            assertTrue(pages.first() === parts.first())
            for (page in parts) {
                val left = page.tableLines.first { it.label.startsWith("L") }
                val right = page.tableLines.first { it.label.startsWith("R") }
                assertEquals(left.rect.top, right.rect.top, .01f)
                assertEquals(46f, right.rect.left - left.rect.left, 1f)
                assertTrue(page.textSlices.any { it.layout.layoutInput.text.text == "甲" })
                assertTrue(page.tableLines.all { it.rect.bottom <= 94f })
            }
        }
    }

    private val mergedCss = "*{margin:0;padding:0;font-size:10px;line-height:12px}" +
        "table{width:100%;table-layout:fixed;border-collapse:collapse}td,th{padding:2px;border:1px solid red}"

    private fun mergedTable(): String {
        val rows = (1..6).joinToString("") {
            "<tr><td rowspan='2'>S$it</td><td colspan='2'>M$it</td></tr>" +
                "<tr><td>L$it</td><td>R$it</td></tr>"
        }
        return "<table><thead><tr><th colspan='3'>内</th></tr></thead><tbody>$rows</tbody></table>"
    }

    @Test
    fun 内外表同时跨行跨列时保留旁格及两层表头() {
        val side = (2..12).joinToString("") { "<tr><td>A$it</td></tr>" }
        val body = "<p>引</p><table><thead><tr><th colspan='3'>外</th></tr></thead>" +
            "<tbody><tr><td rowspan='12' colspan='2'>前${mergedTable()}后</td><td>A1</td></tr>" +
            "$side<tr><td colspan='3'>合</td></tr></tbody></table><p>尾</p>"
        for (height in listOf(64, 76, 93, 120, 175)) {
            render(body, mergedCss + "table{border-collapse:separate;border-spacing:2px 3px}", height) { chapter, pages ->
                val expected = ChapterTextCoordinates(chapter, styleChapter(chapter)).text
                assertEquals(expected, pages.joinToString("") { it.sourceText }, "页高 $height")
                assertOffsetsAndCfis(chapter, pages)
                val lines = pages.flatMap { it.tableLines }
                assertTrue(lines.all { it.rect.bottom <= height + .01f }, "页高 $height")
                pages.forEach { page ->
                    assertTrue(page.lines.isNotEmpty() || page.tableLines.isNotEmpty(), "空白页 $height")
                    val regions = page.tableFlowLines
                    if (regions.size > 1) {
                        val outer = regions.last().cells.single { it.rect.left < 10 && it.rect.right in 130f..170f }
                        assertTrue(regions.first().cells.all { it.rect.bottom <= outer.rect.bottom + .01f }, "越过外格 $height")
                    }
                }
                for (i in 1..6) {
                    val merged = lines.single { it.label == "M$i" }
                    val left = lines.single { it.label == "L$i" }
                    val right = lines.single { it.label == "R$i" }
                    assertEquals(left.rect.left, merged.rect.left, .01f)
                    assertTrue(left.rect.left > lines.single { it.label == "S$i" }.rect.left)
                    assertTrue(right.rect.left > left.rect.left && right.rect.right < 160f)
                }
                for (i in 1..12) assertTrue(lines.single { it.label == "A$i" }.rect.left >= 160f)
                for (page in pages.filter { p -> p.tableLines.any { it.label.startsWith("L") } }) {
                    val labels = page.textSlices.map { it.layout.layoutInput.text.text }
                    assertEquals(1, labels.count { it == "外" })
                    if (height >= 72) assertEquals(1, labels.count { it == "内" })
                }
            }
        }
    }

    @Test
    fun 两个合并格中的内表独立续排且超高内行只封一次底边() {
        val data = (1..24).joinToString("<br/>") { "D$it" }
        val long = "<table class='long'><tr><td colspan='2'>$data</td></tr></table>"
        val body = "<table><tr><td colspan='2' rowspan='2'>${mergedTable()}</td>" +
            "<td colspan='2'>$long</td></tr><tr><td>甲</td><td>乙</td></tr>" +
            "<tr><td colspan='4'>末</td></tr></table>"
        for (height in listOf(70, 95, 145)) {
            render(body, mergedCss + ".long{border:1px solid blue}", height) { chapter, pages ->
                val expected = ChapterTextCoordinates(chapter, styleChapter(chapter)).text
                assertEquals(expected, pages.joinToString("") { it.sourceText }, "页高 $height")
                assertOffsetsAndCfis(chapter, pages)
                val index = ChapterPageIndex(chapter, pages)
                pages.forEachIndexed { pageIndex, page ->
                    for (line in page.tableLines) {
                        val hit = assertNotNull(index.hitTest(pageIndex, line.rect.center))
                        assertEquals(line.sourceRuns.first().domPath, hit.point.sourcePath)
                    }
                }
                val lines = pages.flatMap { it.tableLines }
                assertEquals((1..24).map { "D$it" }, lines.map { it.label }.filter { it.startsWith("D") })
                assertTrue(lines.all { it.rect.bottom <= height + .01f }, "页高 $height")
                val frames = pages.flatMap { it.borders }.filter { !it.tableCell && it.rect.left > 120f }
                assertTrue(frames.size >= 2)
                assertEquals(listOf(frames.first()), frames.filter { it.starts })
                assertEquals(listOf(frames.last()), frames.filter { it.ends })
                assertTrue(pages.all { it.tableLines.isNotEmpty() }, "空页 $height")
            }
        }
    }

    @Test
    fun 重复表头中的内表逐页绘制且原文只计一次() {
        val head = "<table><tr><td colspan='2'>内标题</td></tr></table>"
        val rows = (1..12).joinToString("") { "<tr><td>B$it</td><td>C$it</td></tr>" }
        val body = "<table><thead><tr><th colspan='2'>$head</th></tr></thead><tbody>$rows</tbody></table>"
        render(body, mergedCss, 92) { chapter, pages ->
            assertTrue(pages.size >= 3)
            for (page in pages) assertEquals(1, page.textSlices.count { it.layout.layoutInput.text.text == "内标题" })
            val expected = ChapterTextCoordinates(chapter, styleChapter(chapter)).text
            assertEquals(expected, pages.joinToString("") { it.sourceText })
            assertOffsetsAndCfis(chapter, pages)
            assertEquals(1, pages.flatMap { it.tableLines }.count { it.label == "内标题" })
        }
    }

    @Test
    fun 重复外框压缩页高时内表仍能逐行推进() {
        val rows = (1..5).joinToString("") { "<tr><td>X$it</td></tr>" }
        val body = "<div style='box-decoration-break:clone;border-top:14px solid blue'>" +
            "<table><tr><td colspan='2'><table>$rows</table></td></tr></table></div>"
        withEpubBook(progressBookEntries(listOf(body), mergedCss)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, book::readResource)
            var checks = 0
            val pages = paginateChapterWithCancellation(chapter, styled, 240, 31, measurer,
                trimTextEdges = false, checkCancellation = { check(++checks < 100000) })
            assertEquals((1..5).map { "X$it" }, pages.flatMap { it.tableLines }.map { it.label })
            assertEquals(5, pages.size)
            assertTrue(pages.all { it.tableLines.single().rect.bottom <= 31f })
            assertOffsetsAndCfis(chapter, pages)
        }
    }

    @Test
    fun 同侧嵌套合并表和文字栏跨页时与对侧浮动共享余宽() {
        val note = (1..13).joinToString("") { "<p>N$it</p>" }
        val side = (1..10).joinToString("") { "<p>R$it</p>" }
        val body = "<div class='box'><table><tr><td colspan='2'>${mergedTable()}</td></tr></table></div>" +
            "<div class='note'>$note</div><div class='right'>$side</div><p>正文</p><p style='clear:both'>尾</p>"
        val css = mergedCss + ".box{float:left;width:112px}.note{float:left;width:40px}" +
            ".right{float:right;width:40px}td,th{padding:1px}"
        for (height in listOf(84, 110)) {
            render(body, css, height) { chapter, pages ->
                val expected = ChapterTextCoordinates(chapter, styleChapter(chapter)).text
                assertEquals(expected, pages.joinToString("") { it.sourceText })
                assertOffsetsAndCfis(chapter, pages)
                for (page in pages.take(2)) {
                    assertTrue(page.tableLines.isNotEmpty())
                    assertTrue(page.tableFlowLines.flatMap { it.cells }.all { it.rect.right <= 112.01f })
                    assertTrue(page.lines.any { it.label.startsWith("N") && it.rect.left == 112f })
                    assertTrue(page.lines.any { it.label.startsWith("R") && it.rect.left == 200f })
                }
                assertEquals(152f, pages.first().lines.single { it.label == "正文" }.rect.left, .01f)
                assertEquals(0f, pages.last().lines.single { it.label == "尾" }.rect.left, .01f)
                assertTrue(pages.flatMap { it.lines + it.tableLines }.all { it.rect.bottom <= height + .01f })
            }
        }
    }

    @Test
    fun 右浮动框内表跨页仍保留单元格命中和左侧正文() {
        val rows = (1..16).joinToString("") { "<tr><td>A$it</td><td>B$it</td></tr>" }
        val body = "<div class='box'><table><tr><td><table>$rows</table></td></tr></table></div>" +
            "<p>正文</p><p class='end'>结束</p>"
        val css = "*{margin:0;padding:0;font-size:10px;line-height:12px}.box{float:right;width:120px}" +
            "table{border-collapse:collapse;table-layout:fixed;width:100%}td{padding:1px;border:1px solid blue}" +
            ".end{clear:both}"
        render(body, css, 82) { chapter, pages ->
            assertEquals((1..16).joinToString("") { "A$it" + "B$it" } + "正文结束", pages.joinToString("") { it.sourceText })
            assertOffsetsAndCfis(chapter, pages)
            assertTrue(pages.first().lines.any { it.label == "正文" })
            val parts = pages.filter { it.tableLines.isNotEmpty() }
            assertTrue(parts.size >= 3)
            for (page in parts) {
                assertTrue(page.tableLines.all { it.rect.left >= 120f && it.rect.bottom <= 82f })
                val cells = page.tableFlowLines.flatMap { it.cells }
                assertTrue(cells.size > 1 && cells.all { it.rect.left >= 120f && it.rect.right <= 240f })
            }
        }
    }

    @Test
    fun 跨页浮动栏组保留多栏与侧边正文且不截断不重叠() {
        val lines = (1..24).joinToString("<br/>") { "C$it" }
        val body = "<div class='cols'><p>$lines</p></div><p class='after'>AFTER</p>"
        val css = "*{margin:0;padding:0;font-size:10px;line-height:10px}" +
            ".cols{float:left;width:120px;column-count:2;column-gap:0}" +
            ".after{margin-top:4px}"
        val expected = lines.replace("<br/>", "\n") + "AFTER"
        for (height in listOf(130, 124, 70)) { // 首个子块 4px 上外边距折叠后，124 等价于原先 120 的可用高度
            render(body, css, height) { chapter, pages ->
                assertEquals(expected, pages.joinToString("") { it.sourceText })
                assertOffsetsAndCfis(chapter, pages)
                assertTrue(pages.all { page -> page.lines.all { it.rect.bottom <= height + .01f } },
                    "页高 $height，越界行 ${pages.flatMap { it.lines }.filter { it.rect.bottom > height }.map { it.label to it.rect }}")
                assertTrue(pages.flatMap { it.lines }.all { it.rect.left in 0f..120.01f })
                assertEquals(120f, pages.first().lines.single { it.label == "AFTER" }.rect.left, .01f)
            }
        }
    }

    @Test
    fun 多页嵌套Flex保留每个格位原文并跨页继续() {
        val rows = (1..12).joinToString("") { index ->
            "<div class='row'><span>标签$index</span><span>值$index</span></div>"
        }
        val body = "<div class='card'><h1>卡片标题</h1><div class='inner'>$rows</div></div>"
        val css = "*{margin:0;padding:0;font-size:10px;line-height:10px}" +
            "body{display:flex;justify-content:center}.card{width:180px;padding:4px}" +
            ".inner{display:flex;flex-direction:column}.row{display:flex;justify-content:space-between}"
        val expected = "卡片标题" + (1..12).joinToString("") { "标签${it}值$it" }
        for (height in listOf(160, 150, 80)) {
            render(body, css, height) { chapter, pages ->
                assertEquals(expected, pages.joinToString("") { it.sourceText })
                assertOffsetsAndCfis(chapter, pages)
                assertTrue(pages.all { page -> (page.lines + page.tableLines).all { it.rect.bottom <= height + .01f } },
                    "嵌套 Flex 分页文字不能越过页高：h=$height")
                val lines = pages.flatMap { it.tableLines + it.lines }
                val labels = lines.map { line ->
                    line.textLayout.layoutInput.text.text.substring(line.layoutStart, line.layoutEnd)
                }
                assertEquals((1..12).flatMap { listOf("标签$it", "值$it") }.toSet(), labels.filter { it != "卡片标题" }.toSet())
                for (index in 1..12) {
                    val label = lines.single { it.textLayout.layoutInput.text.text == "标签$index" }
                    val value = lines.single { it.textLayout.layoutInput.text.text == "值$index" }
                    assertEquals(label.rect.top, value.rect.top, .01f)
                    assertTrue(label.rect.right <= value.rect.left + .01f, "标签和值必须保持两列")
                }
            }
        }
    }

    @Test
    fun 多页Flex并排项按原列位跨页继续() {
        val left = (1..12).joinToString("<br/>") { "左$it" }
        val right = (1..12).joinToString("<br/>") { "右$it" }
        val body = "<div class='row'><div class='item'>$left</div><div class='item'>$right</div></div><p>END</p>"
        val css = "*{margin:0;padding:0;font-size:10px;line-height:10px}" +
            ".row{display:flex;gap:0}.item{flex:1 1 0;min-width:0}"
        val expected = left.replace("<br/>", "\n") + right.replace("<br/>", "\n") + "END"
        for (height in listOf(140, 125, 60)) {
            render(body, css, height) { chapter, pages ->
                assertEquals(expected, pages.joinToString("") { it.sourceText })
                assertOffsetsAndCfis(chapter, pages)
                val lines = pages.flatMap { it.tableLines + it.lines }
                assertTrue(lines.all { it.rect.bottom <= height + .01f }, "并排 Flex 文字不能越过页高：h=$height")
                val leftLines = lines.filter { it.label.startsWith("左") }
                val rightLines = lines.filter { it.label.startsWith("右") }
                assertTrue(leftLines.all { it.rect.left == 0f })
                assertTrue(rightLines.all { it.rect.left == 120f })
                for (index in 1..12) {
                    val a = lines.single { it.label == "左$index" }
                    val b = lines.single { it.label == "右$index" }
                    assertEquals(a.rect.top, b.rect.top, .01f)
                }
            }
        }
    }

    private val ReaderLine.label get() = textLayout.layoutInput.text.text
        .substring(layoutStart, layoutEnd).replace("\n", "")

    private fun render(
        body: String,
        css: String,
        height: Int,
        image: ImageBitmap? = null,
        verify: (dev.composeepub.demo.epub.EpubChapter, List<ReaderPage>) -> Unit,
    ) {
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, book::readResource)
            val pages = paginateChapterWithImageMetadata(chapter, styled, 240, height, measurer, imageFor = { image },
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication)
            verify(chapter, pages)
        }
    }

    private fun assertOffsetsAndCfis(chapter: dev.composeepub.demo.epub.EpubChapter, pages: List<ReaderPage>) {
        val cfi = ChapterCfiIndex(chapter)
        val index = ChapterPageIndex(chapter, pages)
        assertTrue(pages.zipWithNext().all { (a, b) -> a.endOffset == b.firstOffset })
        pages.forEachIndexed { pageIndex, page ->
            assertEquals(page.sourceText.length, page.endOffset - page.firstOffset)
            for (line in page.lines + page.tableLines) {
                for (run in line.sourceRuns) {
                    val value = assertNotNull(cfi.pointAt(run.domPath, run.domStart))
                    assertEquals(pageIndex, index.pageForCfi(value))
                }
            }
        }
    }

    private fun assertTextHits(chapter: dev.composeepub.demo.epub.EpubChapter, pages: List<ReaderPage>, expected: String) {
        val index = ChapterPageIndex(chapter, pages)
        val cfi = ChapterCfiIndex(chapter)
        pages.forEachIndexed { pageIndex, page ->
            for (slice in page.textSlices) {
                val text = slice.layout.layoutInput.text.text
                if (text.isEmpty()) continue
                val hit = assertNotNull(index.hitTest(pageIndex, slice.origin + Offset(2f, 2f)))
                assertNotNull(hit.point)
                assertNotNull(cfi.pointAt(hit.point.sourcePath, hit.point.offset))
            }
        }
        assertEquals(expected, pages.joinToString("") { it.sourceText }.replace("\n", ""))
    }
}
