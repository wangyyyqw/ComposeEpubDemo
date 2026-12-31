package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.DocumentRange
import dev.composeepub.demo.position.boundsForDocumentRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 冻结正式 EPUB 已确认：块子段保留独立来源，共用一个浮动占位。 */
class BlockFloatPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val bodyText = "BODYWRAPCONTENTABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789".repeat(5)
    private val baseCss = "html,body,p,div {margin:0;padding:0} " +
        "body {font-family:monospace;font-size:16px;line-height:20px;text-align:left} p {text-indent:0} "

    @Test
    fun 跨页浮动卡片内的右浮图和清除不影响外侧栏() {
        val rows = (1..9).joinToString("") { "<p>内$it</p>" }
        val right = floatColumn("right", "R", 8)
        val css = ".card{float:left;width:140px}img{float:right;width:40px;height:40px}.caption{clear:right}"
        for (before in listOf("", "<p>首</p><p>次</p><p>末</p>")) {
            val card = "<div class='card'>$before<img src='a.png'/><p>绕排</p><p class='caption'>图注</p>$rows</div>"
            render(card + right + "<p>$bodyText</p>", css, 88, ImageBitmap(40, 40)) { chapter, pages ->
                val page = pages.single { it.images.isNotEmpty() }
                val image = page.images.single().rect
                val picture = page.images.single()
                assertEquals(assertNotNull(picture.cfi), page.hitTest(image.center, ChapterCfiIndex(chapter))?.cfi)
                assertEquals(100f, image.left, .01f)
                assertEquals(40f, image.width, .01f)
                assertTrue(page.lines.any { it.rect.left == 236f && it.rect.top < image.bottom })
                assertTrue(page.lines.any { it.rect.left == 0f && it.rect.top == image.top })
                val caption = page.lines.single { it.textLayout.layoutInput.text.text == "图注" }
                assertTrue(caption.rect.top >= image.bottom)
                val prefix = if (before.isEmpty()) "" else "首次末"
                val inside = (1..9).joinToString("") { "内$it" }
                val outside = (1..8).joinToString("") { "R$it" }
                assertSources(chapter, pages, prefix + "绕排图注" + inside + outside + bodyText)
            }
        }
    }

    @Test
    fun 文字浮动框内部的浮动标签以框内宽度定位() {
        val card = "<div style='float:left;width:140px'><div style='float:right;width:40px'>内</div>" +
            "<p>绕排</p><p style='clear:right'>下</p></div>"
        render(card + "<p>$bodyText</p>", "", 88) { chapter, pages ->
            val lines = pages.first().lines
            assertEquals(100f, lines.single { it.firstOffset == 0 }.rect.left, .01f)
            assertEquals(0f, lines.single { it.firstOffset == 1 }.rect.left, .01f)
            assertEquals(140f, lines.single { it.firstOffset == 4 }.rect.left, .01f)
            assertSources(chapter, pages, "内绕排下" + bodyText)
        }
    }

    @Test
    fun 嵌套插图和行内图注随浮动框整体换页并在图下恢复通栏() {
        val html = "<p class='prev'>PRE</p><div class='float'><figure><img src='cover.png'/>" +
            "<figcaption><span>图一</span></figcaption></figure></div><p>$bodyText</p>"
        val css = ".prev{height:80px}.float{float:left;width:100px;margin-right:8px;break-inside:avoid}" +
            "figure,figcaption{margin:0;padding:0}img{display:block;width:100%;height:40px}" +
            "span{display:inline-block;padding:2px;background:yellow}"
        render(html, css, height = 120, image = ImageBitmap(100, 40)) { chapter, pages ->
            assertEquals("PRE", pages.first().sourceText)
            val page = pages[1]
            val image = page.images.single()
            assertEquals(0f, image.rect.top, .01f)
            val caption = page.inlineBoxes.single().rect
            assertTrue(caption.top >= image.rect.bottom - .01f)
            val lines = page.lines.filter { it.firstOffset >= 5 }
            assertEquals(108f, lines.first().rect.left, .01f)
            assertTrue(lines.filter { it.rect.top < caption.bottom }.all { it.rect.left >= 107.9f })
            assertTrue(lines.any { it.rect.left < .5f && it.rect.top >= caption.bottom })
            assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
            assertSources(chapter, pages, "PRE图一$bodyText")
        }
    }

    @Test
    fun `普通块子段作为同一浮动绕排且保留独立样式来源和CFI`() {
        val first = "ONE TWO"
        val second = "THREE FOUR"
        val body = "<div class='float'><p id='one'>$first</p><p id='two'>$second</p></div><p>$bodyText</p>"
        val css = ".float {float:left;width:96px;margin-right:8px} " +
            "#one {line-height:22px;margin-bottom:7px;color:red} #two {line-height:26px;color:blue}"
        render(body, css) { chapter, pages ->
            val page = pages.single()
            val floating = page.lines.filter { it.firstOffset < first.length + second.length }
            val firstLines = floating.filter { it.textLayout.layoutInput.text.text == first }
            val secondLines = floating.filter { it.textLayout.layoutInput.text.text == second }
            assertTrue(firstLines.isNotEmpty() && secondLines.isNotEmpty())
            assertTrue(firstLines.all { it.rect.height == 22f })
            assertTrue(secondLines.all { it.rect.height == 26f })
            assertEquals(firstLines.last().rect.bottom + 7f, secondLines.first().rect.top, .01f)
            assertTrue(firstLines.all { line -> line.textLayout.layoutInput.text.spanStyles.any { it.item.color == Color.Red } })
            assertTrue(secondLines.all { line -> line.textLayout.layoutInput.text.spanStyles.any { it.item.color == Color.Blue } })
            assertWrapped(page, floating, first.length + second.length, 104f)
            assertSources(chapter, pages, first + second + bodyText)
            val firstPaths = firstLines.flatMap { it.sourceRuns }.map { it.domPath }.toSet()
            val secondPaths = secondLines.flatMap { it.sourceRuns }.map { it.domPath }.toSet()
            assertTrue(firstPaths.isNotEmpty() && secondPaths.isNotEmpty())
            assertTrue(firstPaths.intersect(secondPaths).isEmpty())
            val index = ChapterCfiIndex(chapter)
            val start = assertNotNull(index.resolve(assertNotNull(secondLines.first().firstCfi)))
            val end = assertNotNull(index.resolve(assertNotNull(secondLines.last().endCfi), preferPrevious = true))
            val range = DocumentRange(start, end)
            val rangeCfi = assertNotNull(index.rangeAt(start, end))
            assertEquals(range, index.resolveRange(rangeCfi))
            assertTrue(page.boundsForDocumentRange(range).isNotEmpty())
            assertEquals(0, ChapterPageIndex(chapter, pages).pageForCfi(rangeCfi))
            val hit = assertNotNull(page.hitTest(secondLines.first().rect.center, index))
            assertTrue(assertNotNull(index.resolve(assertNotNull(hit.cfi))).sourcePath in secondPaths)
        }
    }

    @Test
    fun `块浮动子页平移图片注音绘制组和装饰并保持绘制顺序`() {
        val first = "ONE TWO"
        val second = "THREE FOUR"
        val floatSource = first + '\uFFFC' + second
        val body = "<div class='float'><p id='one'><ruby>ONE<rt>注</rt></ruby> TWO" +
            "<img src='dot.png'/></p><p id='two'>$second</p></div><p>$bodyText</p>"
        val css = ".float {float:right;width:120px;margin-left:8px;padding:3px;border:2px solid black;" +
            "background:red;opacity:.5} #one {background:blue;border:1px solid black;opacity:.6;" +
            "clip-path:inset(0);transform:translateX(1px)} #two {background:yellow;border:1px solid black} " +
            "img {width:8px;height:8px} rt {font-size:8px}"
        render(body, css, image = ImageBitmap(8, 8)) { chapter, pages ->
            val page = pages.single()
            val outer = page.backgrounds.single { it.color == Color.Red }
            val blue = page.backgrounds.single { it.color == Color.Blue }
            val yellow = page.backgrounds.single { it.color == Color.Yellow }
            assertEquals(190f, outer.rect.left, .01f)
            assertTrue(blue.rect.left >= outer.rect.left + 5f)
            assertTrue(yellow.rect.top >= blue.rect.bottom)
            val parent = page.paintGroups.single { it.opacity == .5f }
            val child = page.paintGroups.single { it.opacity == .6f }
            assertEquals(parent.id, child.parentId)
            assertEquals(child.id, blue.paintGroupId)
            assertEquals(parent.id, yellow.paintGroupId)
            assertNotNull(child.clipPath)
            assertTrue(child.transforms.isNotEmpty())
            assertEquals(blue.rect, child.borderBox)
            assertTrue(page.borders.any { it.rect == blue.rect && it.paintGroupId == child.id })
            assertTrue(page.borders.any { it.rect == yellow.rect && it.paintGroupId == parent.id })
            val floatLines = page.lines.filter { it.firstOffset < floatSource.length }
            val firstLine = floatLines.first()
            val following = page.lines.filter { it.firstOffset >= floatSource.length }
            assertTrue(outer.paintOrder < child.order)
            assertTrue(child.order <= blue.paintOrder)
            assertTrue(blue.paintOrder <= firstLine.paintOrder)
            assertTrue(page.textSlices.any { it.paintGroupId == child.id && it.origin.x >= blue.rect.left })
            assertTrue(page.images.any { it.rect.left >= blue.rect.left && it.paintGroupId == child.id })
            assertTrue(floatLines.all { it.paintOrder < following.first().paintOrder })
            assertTrue(page.images.all { it.paintOrder < following.first().paintOrder })
            assertTrue(page.borders.all { it.paintOrder < following.first().paintOrder })
            val ruby = page.rubies.single()
            assertTrue(ruby.origin.x >= blue.rect.left)
            assertTrue(page.lines[ruby.lineIndex].firstOffset < first.length)
            assertTrue(following.takeWhile { it.rect.top < outer.rect.bottom }
                .all { it.rect.right <= outer.rect.left - 8f + .5f })
            assertSources(chapter, pages, floatSource + bodyText)
        }
    }

    @Test
    fun `仅修改子段为inline时仍沿既有文字浮动路径绕排`() {
        val first = "ONE TWO "
        val second = "THREE FOUR"
        val body = "<div class='float'><p>$first</p><p>$second</p></div><p>$bodyText</p>"
        render(body, ".float {float:left;width:96px;margin-right:8px} .float p {display:inline}") { chapter, pages ->
            val page = pages.single()
            val floating = page.lines.filter { it.firstOffset < first.length + second.length }
            assertTrue(floating.all { it.textLayout.layoutInput.text.text == first + second })
            assertWrapped(page, floating, first.length + second.length, 104f)
            assertSources(chapter, pages, first + second + bodyText)
        }
    }

    @Test
    fun `过高块浮动逐页绕排并保持来源连续`() {
        val first = "ONE TWO ".repeat(19) + "ONE TWO"
        val second = "TAIL"
        val after = bodyText.repeat(3)
        val body = "<div class='float'><p>$first</p><p>$second</p></div><p>$after</p>"
        render(body, ".float {float:left;width:96px;margin-right:8px}", height = 100) { chapter, pages ->
            assertTrue(pages.size > 1)
            val following = pages.flatMap { it.lines }.filter { it.firstOffset >= first.length + second.length }
            assertTrue(following.isNotEmpty())
            assertTrue(pages.take(2).all { page -> page.lines.any { it.rect.left >= 104f } })
            assertTrue(following.any { it.rect.left < .5f })
            val index = ChapterPageIndex(chapter, pages)
            for ((number, page) in pages.withIndex()) {
                for (line in page.lines) {
                    assertEquals(number, index.pageForCfi(assertNotNull(line.firstCfi)))
                    assertTrue(line.rect.bottom <= 100f)
                }
            }
            assertSources(chapter, pages, first + second + after)
        }
    }

    @Test
    fun 右浮动长框按净高续排并在清除浮动后恢复通栏() {
        val blocks = (1..11).joinToString("") { "<p>R$it</p>" }
        val text = (1..11).joinToString("") { "R$it" }
        val html = "<div class='float'>$blocks</div><p>正文</p><p class='end'>结束</p>"
        val css = ".float{float:right;width:90px;padding:3px;border:2px solid blue;margin-left:6px;" +
            "box-decoration-break:slice}.end{clear:right}"
        render(html, css, height = 96) { chapter, pages ->
            assertSources(chapter, pages, text + "正文结束")
            assertEquals(3, pages.size)
            for ((i, page) in pages.withIndex()) {
                val border = page.borders.single()
                assertEquals(220f, border.rect.left, .01f)
                assertEquals(i == 0, border.starts)
                assertEquals(i == 2, border.ends)
                assertTrue(border.rect.bottom <= 96f)
                assertTrue(page.lines.filter { it.firstOffset < text.length }.all { it.rect.left == 225f })
            }
            assertTrue(pages.first().lines.any { it.firstOffset == text.length && it.rect.left == 0f })
            assertTrue(pages.last().lines.last().rect.top >= pages.last().borders.single().rect.bottom)
        }
    }

    private fun floatColumn(side: String, label: String, count: Int, width: Int = 80): String {
        val rows = (1..count).joinToString("") { "<p>$label$it</p>" }
        return "<div style='float:$side;width:${width}px;padding:3px;border:1px solid blue'>$rows</div>"
    }

    @Test
    fun 左右长浮动逐页并排且短侧结束后正文恢复可用宽度() {
        val left = floatColumn("left", "L", 13)
        val right = floatColumn("right", "R", 7)
        val main = "正文逐页绕排".repeat(50)
        for (reverse in listOf(false, true)) {
            val body = (if (reverse) right + left else left + right) + "<p>$main</p>"
            render(body, "", height = 88) { chapter, pages ->
                val a = (1..13).joinToString("") { "L$it" }
                val b = (1..7).joinToString("") { "R$it" }
                assertSources(chapter, pages, (if (reverse) b + a else a + b) + main)
                val index = ChapterPageIndex(chapter, pages)
                for ((i, page) in pages.withIndex()) {
                    assertEquals(if (i < 2) 2 else if (i < 4) 1 else 0, page.borders.size)
                    for (line in page.lines) {
                        assertEquals(i, index.pageForCfi(assertNotNull(line.firstCfi)))
                        assertTrue(line.rect.bottom <= 88.01f)
                        if (line.firstOffset < a.length + b.length) {
                            val label = line.textLayout.layoutInput.text.text
                            assertEquals(if (label.startsWith("L")) 4f else 236f, line.rect.left, .01f)
                        } else {
                            assertTrue(page.borders.none { it.rect.overlaps(line.rect) })
                        }
                    }
                }
                val center = pages.first().lines.first { it.firstOffset >= a.length + b.length }
                assertEquals(88f, center.rect.left, .01f)
                assertTrue(pages[2].lines.any { it.rect.left == 88f && it.rect.right > 232f })
                assertTrue(pages.last().lines.any { it.rect.left == 0f })
            }
        }
    }

    @Test
    fun 单侧清除后另一浮动继续绕排且章尾不丢片() {
        val columns = floatColumn("right", "R", 13) + floatColumn("left", "L", 6)
        val body = columns + "<p style='clear:left'>中</p><p style='clear:both'>尾</p>"
        render(body, "", height = 88) { chapter, pages ->
            val text = (1..13).joinToString("") { "R$it" } + (1..6).joinToString("") { "L$it" }
            assertSources(chapter, pages, text + "中尾")
            assertEquals(4, pages.size)
            val mid = pages[1].lines.single { it.firstOffset == text.length }
            assertEquals(48f, mid.rect.top, .01f)
            assertEquals(0f, mid.rect.left, .01f)
            assertEquals(28f, pages.last().lines.single { it.firstOffset == text.length + 1 }.rect.top, .01f)
        }
    }

    @Test
    fun 左右总宽超出内容区时顺延至能放下的页面() {
        val columns = floatColumn("left", "L", 10, 180) + floatColumn("right", "R", 10, 160)
        render(columns, "", height = 88) { chapter, pages ->
            val text = (1..10).joinToString("") { "L$it" } + (1..10).joinToString("") { "R$it" }
            assertSources(chapter, pages, text)
            assertEquals(6, pages.size)
            assertTrue(pages.all { it.borders.single().rect.bottom <= 88f })
        }
    }

    @Test
    fun 同侧两框和对侧一框同时跨页且各自独立收尾() {
        for ((side, opposite) in listOf("left" to "right", "right" to "left")) {
            val columns = floatColumn(side, "A", 6) + floatColumn(opposite, "B", 13) + floatColumn(side, "C", 10)
            val main = "正文".repeat(5)
            val body = columns + "<p>$main</p><p style='clear:$side'>中</p><p style='clear:both'>完</p>"
            render(body, "", height = 88) { chapter, pages ->
                val text = listOf("A" to 6, "B" to 13, "C" to 10).joinToString("") { (label, n) ->
                    (1..n).joinToString("") { "$label$it" }
                }
                assertSources(chapter, pages, text + main + "中完")
                assertEquals(listOf(3, 3, 2, 1), pages.map { it.borders.size })
                val index = ChapterPageIndex(chapter, pages)
                for ((i, page) in pages.withIndex()) {
                    val borders = page.borders.sortedBy { it.rect.left }
                    assertTrue(borders.zipWithNext().all { (left, right) -> left.rect.right <= right.rect.left })
                    for (line in page.lines) {
                        assertEquals(i, index.pageForCfi(assertNotNull(line.firstCfi)))
                        if (line.firstOffset >= text.length) assertTrue(borders.none { it.rect.overlaps(line.rect) })
                    }
                }
                val center = pages.first().lines.first { it.firstOffset == text.length }
                assertEquals(if (side == "left") 176f else 88f, center.rect.left, .01f)
                val middle = pages[2].lines.single { it.firstOffset == text.length + main.length }
                assertEquals(48f, middle.rect.top, .01f)
                val end = pages.last().lines.single { it.firstOffset == text.length + main.length + 1 }
                assertEquals(28f, end.rect.top, .01f)
            }
        }
    }

    @Test
    fun 同侧超宽组合顺延且正文在狭缝不足三字时等待短框结束() {
        for (width in listOf(140, 170)) {
            val columns = floatColumn("left", "A", 10, width) + floatColumn("left", "B", 6, width)
            render(columns + "<p>正文</p>", "", height = 88) { chapter, pages ->
                val text = (1..10).joinToString("") { "A$it" } + (1..6).joinToString("") { "B$it" }
                assertSources(chapter, pages, text + "正文")
                val narrow = width == 140
                assertEquals(if (narrow) 3 else 5, pages.size)
                val page = pages[if (narrow) 1 else 3]
                val line = page.lines.single { it.firstOffset == text.length }
                assertEquals(if (narrow) 48f else 0f, line.rect.top, .01f)
                assertEquals((width + 8).toFloat(), line.rect.left, .01f)
            }
        }
    }

    @Test
    fun 窄栏换行后的高图片不会把前一行正文提前挤到下一页() {
        val first = "一<br/>二<br/>三<br/>"
        val normal = "逐行绕排文字逐行绕排文字"
        val columns = floatColumn("left", "L", 10) + floatColumn("right", "R", 7)
        val body = columns + "<p>$first$normal<img src='a.png' style='width:28px;height:36px'/>尾</p>"
        render(body, "", height = 88, image = ImageBitmap(28, 36)) { chapter, pages ->
            val labels = (1..10).joinToString("") { "L$it" } + (1..7).joinToString("") { "R$it" }
            val firstLines = pages.first().lines.filter { it.firstOffset >= labels.length }
            assertEquals(4, firstLines.size)
            assertEquals(60f, firstLines.last().rect.top, .01f)
            assertEquals(88f, firstLines.last().rect.left, .01f)
            val image = pages[1].images.single()
            assertTrue(image.rect.left >= 88f && image.rect.right <= 232f)
            assertTrue(pages.all { p -> p.lines.all { it.rect.bottom <= 88.01f } })
            assertSources(chapter, pages, labels + "一\n二\n三\n" + normal + "\uFFFC尾")
        }
    }

    @Test
    fun 等宽绕排跨页复用排版且恢复通栏后逐行可定位() {
        val float = floatColumn("left", "A", 12, 100)
        val labels = (1..12).joinToString("") { "A$it" }
        val text = "The quick brown fox jumps over the lazy dog. ".repeat(12).trimEnd()
        render(float + "<p>$text</p>", "", height = 88) { chapter, pages ->
            assertSources(chapter, pages, labels + text)
            val index = ChapterPageIndex(chapter, pages)
            val narrow = pages.take(3).flatMap { it.lines }.filter { it.firstOffset >= labels.length }
            assertEquals(12, narrow.size)
            assertTrue(narrow.all { it.textLayout === narrow.first().textLayout && it.rect.left == 108f })
            val wide = pages.drop(3).flatMap { it.lines }
            assertTrue(wide.isNotEmpty() && wide.all { it.rect.left == 0f && it.textLayout === wide.first().textLayout })
            for ((i, page) in pages.withIndex()) {
                for (line in page.lines.filter { it.firstOffset >= labels.length }) {
                    assertEquals(i, index.pageForCfi(assertNotNull(line.firstCfi)))
                    val point = assertNotNull(index.hitTest(i, line.rect.center)).point
                    val run = line.sourceRuns.single()
                    assertTrue(point.offset in run.domStart..run.domEnd)
                }
            }
        }
    }

    @Test
    fun 正文内的定宽图片等待足够的绕排宽度且不覆盖两侧浮动() {
        val columns = floatColumn("left", "L", 10) + floatColumn("right", "R", 6)
        val body = columns + "<p>前文<br/><img src='a.png' style='width:180px;height:24px'/>图注</p>"
        render(body, "", height = 88, image = ImageBitmap(180, 24)) { chapter, pages ->
            val labels = (1..10).joinToString("") { "L$it" } + (1..6).joinToString("") { "R$it" }
            assertSources(chapter, pages, labels + "前文\n\uFFFC图注")
            assertTrue(pages.first().lines.any { it.firstOffset == labels.length })
            val page = pages.single { it.images.isNotEmpty() }
            val image = page.images.single()
            assertEquals(180f, image.rect.width, .01f)
            assertTrue(page.borders.none { it.rect.overlaps(image.rect) }, image.rect.toString())
            assertEquals(1, pages.indexOf(page))
            assertTrue(image.rect.top >= 48f && image.rect.left >= 88f)
            assertEquals(1, ChapterPageIndex(chapter, pages).pageForCfi(assertNotNull(image.cfi)))
        }
    }

    @Test
    fun 定宽行内标签遇到单侧长浮动时移到框底再恢复通栏() {
        for (side in listOf("left", "right")) {
            val body = floatColumn(side, "A", 6) + "<p>前<br/><span>标签</span>后</p>"
            val css = "span{display:inline-block;width:260px;background:yellow}"
            render(body, css, height = 88) { chapter, pages ->
                val labels = (1..6).joinToString("") { "A$it" }
                assertSources(chapter, pages, labels + "前\n标签后")
                val tag = pages.last().inlineBoxes.single()
                assertEquals(260f, tag.rect.width, .01f)
                assertEquals(0f, tag.rect.left, .01f)
                assertTrue(tag.rect.top >= 48f && tag.rect.bottom <= 88f)
            }
        }
    }

    @Test
    fun 超高裸文字浮动在章尾排完且不吞正文() {
        val text = "山水相依".repeat(20)
        val css = ".float{float:left;width:96px;margin-right:8px;background:yellow}"
        render("<div class='float'>$text</div><p>后文</p>", css, height = 80) { chapter, pages ->
            assertSources(chapter, pages, text + "后文")
            assertTrue(pages.size >= 3)
            assertTrue(pages.first().lines.any { it.rect.left == 104f })
            assertTrue(pages.all { it.lines.any { line -> line.firstOffset < text.length } })
        }
    }

    @Test
    fun 旋转块与负外边距插图按固有宽度右浮动并在末尾清除() {
        val body = "<div class='pic'><img src='cover.png'/></div>" +
            "<div class='col'><p>A</p><p>BBB</p></div><div class='col'><p>C</p></div><p class='end'>Z</p>"
        val css = ".pic,.col{float:right}.pic{margin-top:-12px;padding-top:12px;border-left:2px solid black}" +
            "img{height:60px}.col{transform:rotate(-5deg);margin-right:6px}.end{clear:both}"
        render(body, css, 100, ImageBitmap(40, 80)) { _, pages ->
            val page = pages.single()
            val image = page.images.single().rect
            assertEquals(290f, image.left, .01f)
            assertEquals(0f, image.top, .01f)
            assertEquals(60f, image.height, .01f)
            assertEquals(-12f, page.borders.single().rect.top, .01f)
            assertTrue(page.borders.single().marginEdges.top)
            val columns = page.paintGroups.filter { it.transforms.isNotEmpty() }.map { it.borderBox }.sortedBy { it.left }
            assertEquals(2, columns.size)
            assertEquals(282f, columns.last().right, .01f)
            assertEquals(columns.last().left - 6f, columns.first().right, .01f)
            assertTrue(columns.last().width > columns.first().width)
            assertTrue(page.lines.last().rect.top >= image.bottom)
            assertEquals("ABBBCZ", page.sourceText)
        }
    }

    @Test
    fun 分页指令的块子树仍走普通流() {
        val css = ".float {float:left;width:96px} .float p {break-before:page}"
        render("<div class='float'><p>ONE</p><p>TWO</p></div><p>$bodyText</p>", css) { chapter, pages ->
            val following = pages.flatMap { it.lines }.filter { it.firstOffset >= 6 }
            assertTrue(following.isNotEmpty())
            assertTrue(following.all { it.rect.left < .5f })
            assertSources(chapter, pages, "ONETWO$bodyText")
        }
    }

    private fun assertWrapped(page: ReaderPage, floating: List<ReaderLine>, sourceEnd: Int, left: Float) {
        val following = page.lines.filter { it.firstOffset >= sourceEnd }
        val bottom = floating.maxOf { it.rect.bottom }
        assertEquals(0f, following.first().rect.top, .01f)
        assertEquals(left, following.first().rect.left, .01f)
        assertTrue(following.filter { it.rect.top < bottom - .5f }.all { it.rect.left >= left - .5f })
        assertTrue(following.any { it.rect.top >= bottom - .5f && it.rect.left < .5f })
    }

    private fun assertSources(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        val index = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            assertEquals(page.endOffset - page.firstOffset, page.sourceText.length)
            offset = page.endOffset
            for (line in page.lines) {
                for (cfi in listOf(line.firstCfi, line.endCfi)) {
                    val point = assertNotNull(index.resolve(assertNotNull(cfi)))
                    assertEquals(cfi, index.pointAt(point.sourcePath, point.offset))
                }
            }
        }
        assertEquals(text.length, offset)
    }

    private fun render(body: String, css: String, height: Int = 500, image: ImageBitmap? = null,
        verify: (EpubChapter, List<ReaderPage>) -> Unit) {
        withEpubBook(progressBookEntries(listOf(body), baseCss + css)) { book ->
            val chapter = book.loadChapter(0)
            verify(chapter, paginateChapterWithImageMetadata(chapter, styleChapter(chapter), 320, height, measurer,
                trimTextEdges = false, checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { image }))
        }
    }
}
