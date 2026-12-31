package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.ChapterPayloadMeter
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import dev.composeepub.demo.ui.paperDescription
import java.io.File
import java.util.concurrent.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import javax.imageio.ImageIO

class AtomicInlineContentPaginationTest {
    @Test
    fun 带同级块的年签按继承的阅读字号排版且固定内距不变() {
        val html = "<div style='text-align:right'><span style='background:brown;padding:0 6px'>年</span><div>归档</div></div>"
        render(html) { chapter, pages, source, _ ->
            val page = pages.single()
            val glyph = page.boundsForRange(0, 1).single()
            val box = page.backgrounds.single().rect
            assertEquals(18f, glyph.width, .01f)
            assertEquals(6f, box.right - glyph.right, .01f)
            assertEquals(30f, box.width, .01f)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 右对齐底色标签在同级块前保留两侧内边距() {
        val label = "<span style='padding:4px 6px 2px;background:brown;color:white'>1904年</span>"
        render("<div style='text-align:right'>$label<div>诞生</div></div>") { chapter, pages, source, _ ->
            val page = pages.single()
            val rect = page.backgrounds.single().rect
            val glyphs = page.boundsForRange(0, 5)
            assertEquals(220f, rect.right, 1f)
            assertEquals(6f, glyphs.first().left - rect.left, .1f)
            assertEquals(6f, rect.right - glyphs.last().right, .1f)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 独立行内标题保留上下边框和标签内边距() {
        val title = "padding:15px;border-top:1px solid white;border-bottom:1px solid white"
        val label = "padding:5px 18px;border:1.4px solid gold;border-radius:7px;background:green"
        val html = "<p style='text-align:right'><br/><b style='$title'>简介</b></p><p><b style='$label'>宁缺</b></p>"
        render(html) { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals(2, page.borders.size)
            val (heading, badge) = page.borders.sortedBy { it.rect.top }
            assertEquals(220f, heading.rect.right, 1f)
            assertEquals(1f, heading.sides.top.effectiveWidth)
            assertEquals(1f, heading.sides.bottom.effectiveWidth)
            assertEquals(0f, heading.sides.left.effectiveWidth)
            assertEquals(badge.rect, page.backgrounds.single().rect)
            assertTrue(badge.roundedBox != null)
            val start = source.indexOf("宁缺")
            val glyphs = page.boundsForRange(start, start + 2)
            assertEquals(19.4f, glyphs.first().left - badge.rect.left, .1f)
            assertEquals(19.4f, badge.rect.right - glyphs.last().right, .1f)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 正文中的多字标签保留圆角边框和两侧间距() {
        val style = "background:#f0e6d2;border:1px solid #d4b483;border-radius:3px;padding:3px 4px;margin:0 3px"
        render("<p style='text-align:center;padding-top:10px'>前<span style='$style'>多字标签</span>后</p>") {
            chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals("前多字标签后", page.sourceText)
            val frame = page.borders.single()
            assertNotNull(frame.roundedBox)
            assertEquals(frame.rect, page.backgrounds.single().rect)
            fun glyph(index: Int) = page.boundsForRange(index, index + 1).single()
            assertEquals(3f, frame.rect.left - glyph(0).right, .1f)
            assertEquals(5f, glyph(1).left - frame.rect.left, .1f)
            assertEquals(5f, frame.rect.right - glyph(4).right, .1f)
            assertEquals(3f, glyph(5).left - frame.rect.right, .1f)
            val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
            val pixels = ImageIO.read(raster(page, paint, zoom = 2).inputStream())
            val y = (frame.rect.center.y * 2).toInt()
            assertEquals(0xffd4b483.toInt(), pixels.getRGB((frame.rect.left * 2).toInt(), y), frame.rect.toString())
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 超宽带框文字回到普通换行并保留原文() {
        val label = "<b style='border:1px solid red;padding:0 5px'>一二三四五六七八</b>"
        val mixed = "前<span style='background:yellow;border:1px solid red;padding:0 5px'>一二三四五六七八</span>后"
        for (content in listOf(label, mixed)) render("<p>$content</p>", width = 65) { chapter, pages, source, _ ->
            assertTrue(pages.single().lines.size > 1)
            assertEquals(source, pages.single().sourceText)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 相邻单字行内底色按内外边距分隔且居中保留原文命中() {
        val style = "background:rgba(25,25,25,.6);padding:.2em .2em .1em;margin-left:.1em;color:white"
        val title = "内容简介".map { "<span style='$style'>$it</span>" }.joinToString("")
        render("<p style='text-align:center;font-size:20px'>$title</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals("内容简介", source)
            assertEquals(source, page.sourceText)
            assertEquals(source, page.paperDescription().text)
            val boxes = page.backgrounds.map { it.rect }.sortedBy { it.left }
            assertEquals(4, boxes.size)
            // 短题保留 20px，标签间隔为 .1em，左右内距为 .2em。
            for ((left, right) in boxes.zipWithNext()) assertEquals(2f, right.left - left.right, .1f)
            assertEquals(222f, boxes.first().left + boxes.last().right, 1f)
            for ((i, box) in boxes.withIndex()) {
                val glyph = page.boundsForRange(i, i + 1).single()
                assertEquals(4f, glyph.left - box.left, .1f)
                assertEquals(4f, box.right - glyph.right, .1f)
            }
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 纯行内盒分行居中时各行独立计算占宽和命中() {
        val labels = "甲乙丙".map { "<span class='atom'>$it</span>" }.joinToString("")
        render("<p style='text-align:center'>$labels</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals("甲乙丙", page.sourceText)
            val boxes = page.inlineBoxes.map { it.rect }
            assertEquals(listOf(32f, 114f, 73f), boxes.map { it.left })
            assertTrue(boxes.last().top >= boxes.first().bottom)
            assertEquals(listOf(164f, 82f), page.lines.map { it.rect.width })
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 单字底色在窄行换行且不影响后续正文位置() {
        val title = "内容简介".map { "<span style='background:gray;padding:0 4px;margin-left:2px'>$it</span>" }.joinToString("")
        val body = "<p style='font-size:20px'>$title</p><p>正文</p>"
        for ((width, heading) in listOf(65 to "内容\n简介", 55 to "内\n容\n简\n介")) {
            render(body, width = width) { chapter, pages, source, _ ->
                val page = pages.single()
                val boxes = page.backgrounds.map { it.rect }
                assertEquals("内容简介正文", page.sourceText)
                assertEquals("$heading\n正文", page.paperDescription().text)
                assertEquals(4, boxes.size)
                for ((first, next) in boxes.zipWithNext()) {
                    if (next.top == first.top) assertEquals(2f, next.left - first.right, .1f)
                    else assertTrue(next.top >= first.bottom)
                }
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 普通行内块自动宽度按各层字号累加文字内边距和边框() {
        val css = "display:inline-block;padding:.25em;border:.125em solid blue"
        val inner = "<span style='$css;font-size:75%'>乙丙</span>"
        render("<p>前<span style='$css;margin:0 .5em'>甲${inner}丁</span>后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val (outer, nested) = page.inlineBoxes.map { it.rect }.sortedByDescending { it.width }
            assertEquals(27f, outer.left, .01f)
            assertEquals(37.125f, nested.width, .01f)
            assertEquals(86.625f, outer.width, .01f)
            assertEquals(24.75f, nested.left - outer.left, .01f)
            assertEquals(2.25f, page.borders.single { it.rect == outer }.sides.left.width, .01f)
            assertEquals(1.6875f, page.borders.single { it.rect == nested }.sides.right.width, .01f)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 普通行内块按书内根字号换算相对根尺寸并按最终字号限制边框盒() {
        val base = "display:inline-block;border:.125rem solid blue;padding:.25rem"
        val body = "<p>前<span style='$base;width:3rem'>甲乙</span>后</p>" +
            "<p>前<span style='$base;box-sizing:border-box;min-inline-size:4em'>甲</span>后</p>" +
            "<table><tr><td>前<span style='display:inline-block;padding-inline:.25em;border:.125em solid blue'>甲乙</span>后</td></tr></table>"
        render(body) { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals(listOf(60f, 72f, 44f), page.inlineBoxes.map { it.rect.width })
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 普通行内块自动宽度保留图片实际尺寸和命中() {
        val image = "<img src='missing.png' style='width:13px;height:9px'/>"
        render("<p>前<span class='atom' style='width:auto'>甲${image}乙</span>后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals(59f, page.inlineBoxes.single().rect.width, .01f)
            val item = page.images.single()
            assertEquals(13f, item.contentRect.width, .01f)
            assertEquals(item.cfi, page.hitTest(item.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun `非空盒保留真实内部布局和背景边框且原文CFI逐字可命中`() {
        render("<p>前<span class='atom'>盒<b>内😀</b>文</span>后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val atom = page.inlineBoxes.single()
            assertEquals(74f, atom.rect.width, .01f)
            assertTrue(page.tableLines.isNotEmpty())
            assertEquals(1, page.lines.sumOf { it.textLayout.layoutInput.placeholders.size })
            assertTrue(page.lines.all { "盒" !in it.textLayout.layoutInput.text.text })
            assertEquals(atom.rect, page.backgrounds.single { it.color == Color.Yellow }.rect)
            assertEquals(atom.rect, page.borders.single().rect)
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertEquals("前盒内😀文后", source)
            assertLeafHits(chapter, pages, source)
            assertEquals(page.lines.single().baseline, page.tableLines.last().baseline, .01f)
            val index = ChapterPageIndex(chapter, pages)
            for (line in page.tableLines) assertEquals(0, index.exactPageForCfi(assertNotNull(line.firstCfi)))
        }
    }

    @Test
    fun `外部整体换行和跨页一次消费内部原文`() {
        render("<p>前前前前<span class='atom'>盒内文字盒内文字</span>后后后后后后后后</p>", width = 112, height = 47) { chapter, pages, source, _ ->
            assertEquals(1, pages.sumOf { it.inlineBoxes.size })
            val page = pages.single { it.inlineBoxes.isNotEmpty() }
            assertEquals(4f, page.inlineBoxes.single().rect.left, .01f)
            assertTrue(page.tableLines.size >= 2)
            assertEquals(source, pages.joinToString("") { it.sourceText })
            for ((a, b) in pages.zipWithNext()) assertEquals(a.endOffset, b.firstOffset)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun `真实嵌套原子盒递归测量绘制来源且硬换行不泄漏至外部`() {
        render("<p>前<span class='atom' style='width:100px'>甲<span class='atom' style='width:22px;background:red'>乙<br/>丙</span>丁</span>后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals(2, page.inlineBoxes.size)
            assertEquals(1, page.lines.size)
            assertEquals(32f, page.inlineBoxes.last().rect.width, .01f)
            assertEquals("前甲乙\n丙丁后", source)
            assertEquals(source, page.sourceText)
            assertLeafHits(chapter, pages, source)
            assertTrue(page.tableLines.any { it.hardBreak })
        }
    }

    @Test
    fun `内部图片保留内容框占位原文元素CFI并进入预算`() {
        render("<p>前<span class='atom'>甲<img src='missing.png' style='width:13px;height:9px;margin:2px 3px'/>乙</span>后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val image = page.images.single()
            assertEquals(1, page.inlineBoxes.size)
            assertEquals(13f, image.contentRect.width, .01f)
            assertEquals(9f, image.contentRect.height, .01f)
            val hit = assertNotNull(page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter)))
            assertEquals(image.domPath, hit.point.sourcePath)
            assertEquals(image.cfi, hit.cfi)
            assertEquals("前甲\uFFFC乙后", source)
            assertEquals(source, page.sourceText)
            assertEquals(image.contentRect, page.boundsForRange(image.anchorOffset, image.anchorOffset + 1).single())
            val estimate = ChapterPayloadMeter(chapter).apply { append(pages) }.estimate(emptyMap())
            assertEquals(1, estimate.bitmapBytes.size)
            assertTrue(estimate.bytes > source.length * 26L)
            assertLeafHits(chapter, pages, source)
        }
        render("<p><span class='atom'><img src='missing.png' style='width:13px;height:9px'/></span></p>") { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals("", source)
            assertEquals(source, page.sourceText)
            assertEquals(0 to 0, page.firstOffset to page.endOffset)
            val image = page.images.single()
            assertEquals(image.cfi, assertNotNull(page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))).cfi)
            assertTrue((page.lines + page.tableLines).all { it.firstOffset == 0 && it.endOffset == 0 })
            assertEquals(1, page.inlineBoxes.size)
        }
    }

    @Test
    fun `隐藏文本只保留内部占位且可见后代保持原文来源`() {
        render("<p>前<span class='atom' style='width:120px'>甲<span style='visibility:hidden'>藏<b style='visibility:visible'>乙</b></span>丙</span>后</p>") { chapter, pages, source, _ ->
            assertEquals("前甲乙丙后", source)
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun `隐藏非空盒保留作者尺寸但不添加来源或命中`() {
        for (body in listOf("<p>前<span class='atom' style='visibility:hidden'>藏</span>后</p>",
            "<p>前 <span class='atom' style='visibility:hidden'>藏</span></p>")) {
            render(body) { chapter, pages, source, _ ->
                val page = pages.single()
                val atom = page.inlineBoxes.single()
                assertEquals(74f, atom.rect.width, .01f)
                assertEquals(source, page.sourceText)
                assertTrue(page.backgrounds.isEmpty() && page.borders.isEmpty())
                assertTrue(page.hitTest(atom.rect.center, ChapterCfiIndex(chapter)) == null)
                assertLeafHits(chapter, pages, source)
            }
        }
        render("<p>前<span class='atom'>甲<img src='missing.png' style='width:13px;height:9px;visibility:hidden'/>乙</span>后</p>") { chapter, pages, source, _ ->
            assertEquals("前甲乙后", source)
            assertEquals(source, pages.single().sourceText)
            assertTrue(pages.single().images.isEmpty())
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun `盒内边界空白和段首硬换行不改变原文坐标`() {
        for (body in listOf(
            "<p>前<span class='atom'> 甲 </span>后</p>",
            "<p>前<span class='atom'><br/>甲</span>后</p>",
            "<p><span class='atom' style='white-space:pre-wrap'>\n甲</span>后</p>",
            "<p>前<span class='atom'>甲<span class='atom'> 乙 </span>丙</span>后</p>",
        )) render(body) { chapter, pages, source, _ ->
            assertEquals(source, pages.joinToString("") { it.sourceText }, body)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 单文字弹性标签在正文与表格中保持同行和居中() {
        for (display in listOf("inline-flex", "inline flex")) {
            val css = "display:$display;justify-content:center;align-items:center;width:64px;height:50px"
            val body = "前<span style='$css'>字</span>后"
            for (html in listOf("<p>$body</p>", "<table><tr><td>$body</td></tr></table>")) {
                render(html) { chapter, pages, source, _ ->
                    val page = pages.single()
                    val host = (page.lines + page.tableLines).single { it.textLayout.layoutInput.text.text == "前\uFFFC后" }
                    val rect = page.inlineBoxes.single().rect
                    val text = page.tableLines.single { it.textLayout.layoutInput.text.text == "字" }
                    assertEquals(64f, rect.width, .01f)
                    assertEquals(50f, rect.height, .01f)
                    assertEquals(rect.center.x, text.rect.center.x, 1f)
                    assertEquals(rect.center.y, text.rect.center.y, 1f)
                    assertTrue(rect.top >= host.rect.top - 1f && rect.bottom <= host.rect.bottom + 1f)
                    assertEquals("前字后", page.sourceText)
                    assertLeafHits(chapter, pages, source)
                }
            }
        }
    }

    @Test
    fun 行内弹性标签按最终字号计算内边距和间距并保留固定分量() {
        val relative = "padding:calc(.25em + 2px);gap:calc(.5em - 1px);margin-inline-start:.5em"
        for (css in listOf(relative, "padding:6.5px;gap:8px;margin-inline-start:9px")) {
            val tag = "<span style='display:inline-flex;$css'><b>甲</b><b>乙</b></span>"
            render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
                val page = pages.single()
                val frame = page.inlineBoxes.single().rect
                val (left, right) = page.tableLines
                assertEquals(27f, frame.left, .01f)
                assertEquals(57f, frame.width, .01f)
                assertEquals(6.5f, left.rect.left - frame.left, .01f)
                assertEquals(8f, right.rect.left - left.rect.right, .01f)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 嵌套弹性标签以各自字号计算间距并用分配后的内容宽度计算图片() {
        val inner = "<span style='display:inline-flex;flex:1;min-width:0;font-size:75%;padding:.5em;gap:.25em'>" +
            "<img src='missing.png' style='width:50%;height:9px'/><i>乙</i></span>"
        val tag = "<span style='display:inline-flex;width:8em;gap:.5em'><b style='flex:none;width:2em'>甲</b>$inner</span>"
        render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val (outer, nested) = page.inlineBoxes.map { it.rect }.sortedByDescending { it.width }
            assertEquals(144f, outer.width, .01f)
            assertEquals(99f, nested.width, .01f)
            val image = page.images.single()
            assertEquals(6.75f, image.contentRect.left - nested.left, .01f)
            assertEquals(42.75f, image.contentRect.width, .01f)
            assertEquals(3.375f, page.tableLines.last().rect.left - image.contentRect.right, .01f)
            assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 自动宽度的嵌套弹性标签累加小数字宽和间距() {
        val inner = "<span style='display:inline-flex;gap:.5em;padding:.25em'><b>乙</b><b>丙</b></span>"
        val tag = "<span style='display:inline-flex;font-size:75%;gap:.5em'><b>甲</b>$inner<b>丁</b></span>"
        render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val (outer, nested) = page.inlineBoxes.map { it.rect }.sortedByDescending { it.width }
            assertEquals(40.5f, nested.width, .01f)
            assertEquals(81f, outer.width, .01f)
            assertEquals(20.25f, nested.left - outer.left, .01f)
            assertEquals("前甲乙丙丁后", page.sourceText)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 多项弹性容器保留子项间距与原文顺序() {
        val children = "<b style='width:40px'>甲</b><b style='width:40px'>乙</b>"
        render("<div style='display:inline-flex;gap:8px'>$children</div>") { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals("甲乙", page.sourceText)
            val (first, second) = page.tableLines
            assertEquals(48f, second.rect.left - first.rect.left, .01f)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 多项弹性标签在正文和表格内保持同一行并分配剩余宽度() {
        val children = "<b style='width:36px;background:red'>甲</b><i style='flex:1;background:blue'>乙</i>"
        val tag = "<span style='display:inline-flex;width:100px;gap:8px;padding:4px'>$children</span>"
        for (html in listOf("<p>前${tag}后</p>", "<table><tr><td>前${tag}后</td></tr></table>")) {
            render(html) { chapter, pages, source, _ ->
                val page = pages.single()
                assertEquals("前甲乙后", page.sourceText)
                val host = (page.lines + page.tableLines).single { it.textLayout.layoutInput.text.text == "前\uFFFC后" }
                val frame = page.inlineBoxes.single().rect
                assertEquals(108f, frame.width, .01f)
                assertTrue(frame.top >= host.rect.top - 1f && frame.bottom <= host.rect.bottom + 1f)
                val (left, right) = page.backgrounds.map { it.rect }.sortedBy { it.left }
                assertEquals(frame.left + 4f, left.left, .01f)
                assertEquals(36f, left.width, .01f)
                assertEquals(8f, right.left - left.right, .01f)
                assertEquals(56f, right.width, .01f)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 行内弹性标签向宿主传递参与对齐的共同基线() {
        val tag = "<span style='display:inline-flex;align-items:first baseline;gap:3px'>" +
            "<b style='align-self:flex-start'>甲</b><i style='font-size:26px'>乙</i>" +
            "<span style='font-size:12px;align-self:baseline'>丙</span></span>"
        for (html in listOf("<p>前${tag}后</p>", "<table><tr><td>前${tag}后</td></tr></table>")) {
            render(html) { chapter, pages, source, _ ->
                val page = pages.single()
                val lines = page.lines + page.tableLines
                fun baseline(text: String) = lines.single { it.textLayout.layoutInput.text.text == text }.baseline
                assertEquals(baseline("乙"), baseline("丙"), .01f)
                assertEquals(baseline("乙"), baseline("前\uFFFC后"), .01f)
                assertTrue(baseline("甲") < baseline("乙"))
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 定高行内盒中百分比弹性标签按父内容高解析且图文可命中() {
        val inner = "<span style='display:inline-flex;width:50%;height:50%;align-items:center;background:red'>" +
            "<img style='width:50%;height:50%' src='missing.png'/><b>乙</b></span>"
        val tag = "<span style='display:inline-block;width:144px;height:96px;padding:4px'>甲${inner}丙</span>"
        for (html in listOf("<p>前${tag}后</p>", "<table><tr><td>前${tag}后</td></tr></table>")) {
            render(html) { chapter, pages, source, _ ->
                val page = pages.single()
                val frame = page.backgrounds.single().rect
                assertEquals(72f, frame.width, .01f)
                assertEquals(48f, frame.height, .01f)
                val image = page.images.single()
                assertEquals(36f, image.contentRect.width, .01f)
                assertEquals(24f, image.contentRect.height, .01f)
                assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
                assertEquals(source, page.sourceText)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 伸缩后的图文标签按最终宽度换算内层尺寸与外边距() {
        val rich = "<span style='flex:1'><span style='display:inline-flex;width:50%;background:red'>" +
            "<b>甲</b><i>乙</i></span><img src='missing.png' style='width:25%;margin:0 4px'/>丙</span>"
        val tag = "<span style='display:inline-flex;width:156px'><b style='width:36px'>序</b>$rich</span>"
        for (html in listOf("<p>前${tag}后</p>", "<table><tr><td>前${tag}后</td></tr></table>")) {
            render(html) { chapter, pages, source, _ ->
                val page = pages.single()
                val frame = page.backgrounds.single().rect
                assertEquals(60f, frame.width, .01f)
                val image = page.images.single()
                assertEquals(30f, image.contentRect.width, .01f)
                assertEquals(30f * 9f / 13f, image.contentRect.height, .01f)
                assertEquals(4f, image.contentRect.left - frame.right, .01f)
                assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
                assertEquals(source, page.sourceText)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 直接嵌套的弹性项伸缩后内部百分比图片按内容宽度重排() {
        for (width in listOf("50%", "100%")) {
            val css = "display:inline-flex;flex:1 1 auto;width:$width;min-width:0;box-sizing:border-box;" +
                "padding:4px;background:red;align-items:center"
            val tag = "<span style='display:inline-flex;width:160px'><b style='flex:none;width:40px'>甲</b>" +
                "<span style='$css'><img src='missing.png' style='width:50%'/><i>乙</i></span></span>"
            render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
                val page = pages.single()
                val frame = page.backgrounds.single().rect
                assertEquals(120f, frame.width, .01f)
                val image = page.images.single()
                assertEquals(56f, image.contentRect.width, .01f)
                assertEquals(4f, image.contentRect.left - frame.left, .01f)
                assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
                assertEquals(source, page.sourceText)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 弹性子项内的多层文字和行内盒保留样式与原文位置() {
        val item = "<span style='display:block'><b>乙<i>丙</i></b>" +
            "<span style='display:inline-block;background:red;padding:2px'>丁</span></span>"
        val tag = "<span style='display:inline-flex;gap:4px'><b>甲</b> $item<i>戊</i></span>"
        for (html in listOf("<p>前${tag}后</p>", "<table><tr><td>前${tag}后</td></tr></table>")) {
            render(html) { chapter, pages, source, _ ->
                val page = pages.single()
                assertEquals("前甲 乙丙丁戊后", page.sourceText)
                assertTrue((page.lines + page.tableLines).any { it.textLayout.layoutInput.text.text == "前\uFFFC后" })
                val (frame, inner) = page.inlineBoxes.map { it.rect }.sortedByDescending { it.width }
                assertEquals(inner, page.backgrounds.single().rect)
                assertTrue(frame.contains(inner.center))
                assertEquals(4f, page.boundsForRange(6, 7).single().left - inner.right, .01f)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 直接嵌套的弹性标签保留内外间距和图片命中() {
        val inner = "<span style='display:inline-flex;gap:4px;background:red'><i>乙</i>" +
            "<img style='width:13px;height:9px' src='missing.png'/><b>丙</b></span>"
        val tag = "<span style='display:inline-flex;gap:8px'><b>甲</b>$inner<b>丁</b></span>"
        for (html in listOf("<p>前${tag}后</p>", "<table><tr><td>前${tag}后</td></tr></table>")) {
            render(html) { chapter, pages, source, _ ->
                val page = pages.single()
                assertEquals(source, page.sourceText)
                assertTrue((page.lines + page.tableLines).any { it.textLayout.layoutInput.text.text == "前\uFFFC后" })
                val (frame, nested) = page.inlineBoxes.map { it.rect }.sortedByDescending { it.width }
                val font = if (html.startsWith("<table")) 16f else 18f
                assertEquals(2 * font + 13f + 8f, nested.width, .01f)
                assertEquals(2 * font + nested.width + 16f, frame.width, .01f)
                assertEquals(nested, page.backgrounds.single().rect)
                val image = page.images.single()
                assertEquals(nested.center.x, image.contentRect.center.x, .5f)
                assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 内层弹性容器保留自己的排列方向和在外层的独立对齐() {
        for (align in listOf("align-self:flex-end", "margin-block-start:auto")) {
            val inner = "<span style='display:flex;$align;flex-direction:row-reverse'>" +
                "<b>乙</b><i>丙</i></span>"
            val tag = "<span style='display:inline-flex;height:80px;align-items:flex-start'><b>甲</b>$inner</span>"
            render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
                val page = pages.single()
                assertEquals("前甲乙丙后", page.sourceText)
                val (frame, nested) = page.inlineBoxes.map { it.rect }.sortedByDescending { it.height }
                assertEquals(frame.bottom, nested.bottom, .5f)
                assertTrue(page.boundsForRange(2, 3).single().left > page.boundsForRange(3, 4).single().left)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 反向换行时起点在下且单独对齐仍可覆盖() {
        val tag = "<span style='display:inline-flex;flex-wrap:wrap-reverse;height:80px;align-items:flex-start'>" +
            "<b>甲</b><i style='align-self:flex-end'>乙</i></span>"
        render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val frame = page.inlineBoxes.single().rect
            val (first, second) = page.tableLines
            assertEquals(frame.bottom, first.rect.bottom, .01f)
            assertEquals(frame.top, second.rect.top, .01f)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 反向列与反向换行只改变视觉位置() {
        for (mode in listOf("flex-flow:column-reverse", "flex-flow:row wrap-reverse")) {
            val tag = "<span style='display:inline-flex;$mode;width:60px;gap:4px'>" +
                "<b style='width:40px'>甲</b><b style='width:40px'>乙</b></span>"
            render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
                val page = pages.single()
                assertEquals("前甲乙后", page.sourceText)
                assertEquals("前\uFFFC后", page.lines.single().textLayout.layoutInput.text.text)
                val (first, second) = page.tableLines
                assertEquals(listOf("甲", "乙"), page.tableLines.map { it.textLayout.layoutInput.text.text })
                assertEquals(4f, first.rect.top - second.rect.bottom, .01f)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 自动宽度的多项弹性标签保留空白原文和图片命中() {
        val tag = "<span style='display:inline flex;gap:4px'><b>甲</b> <img style='width:13px;height:9px' src='missing.png'/><b>乙</b></span>"
        render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val frame = page.inlineBoxes.single().rect
            assertEquals(57f, frame.width, .01f)
            assertEquals(source, page.sourceText)
            val image = page.images.single()
            assertEquals(13f, image.contentRect.width, .01f)
            assertEquals(9f, image.contentRect.height, .01f)
            assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 换行和纵向弹性标签按实际高度撑开父行() {
        for (mode in listOf("flex-wrap:wrap", "flex-direction:column")) {
            val tag = "<span style='display:inline-flex;$mode;width:60px;height:12px;gap:4px'>" +
                "<b style='width:40px'>甲</b><b style='width:40px'>乙</b></span>"
            render("<p>前${tag}后</p><p>下</p>") { chapter, pages, source, _ ->
                val page = pages.single()
                val (first, second) = page.tableLines
                val frame = page.inlineBoxes.single().rect
                assertEquals(4f, second.rect.top - first.rect.bottom, .01f)
                assertTrue(frame.bottom >= second.rect.bottom - .01f && page.lines.last().rect.top >= frame.bottom - .01f,
                    "$mode 外框 $frame，末项 ${second.rect}，下行 ${page.lines.last().rect}")
                assertEquals("前甲乙后下", page.sourceText)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 多项标签整组超页时按格位分页且原文连续() {
        val items = "甲乙丙丁戊己庚辛".map { "<b style='display:block;width:42px'>$it</b>" }.joinToString(" ")
        val css = "display:inline-flex;width:60px;flex-wrap:wrap;gap:3px;border:1px solid red"
        render("<p>前<span style='$css'>$items</span>后</p>", height = 100) { chapter, pages, source, _ ->
            assertTrue(pages.count { it.borders.isNotEmpty() } >= 3)
            assertEquals("前甲 乙 丙 丁 戊 己 庚 辛后", source)
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertTrue(pages.flatMap { it.tableLines }.all { it.rect.top >= 0f && it.rect.bottom <= 100f })
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 反向标签超页后按原文分页且保留嵌套盒命中() {
        val items = "甲乙丙丁戊己庚辛".map {
            "<b style='width:42px'><span style='display:inline-block;background:red'>$it</span></b>"
        }.joinToString(" ")
        for (mode in listOf("column-reverse", "row wrap-reverse")) {
            val css = "display:inline-flex;width:60px;flex-flow:$mode;gap:3px"
            render("<p>前<span style='$css'>$items</span>后</p>", height = 100) { chapter, pages, source, _ ->
                assertTrue(pages.size >= 3)
                assertEquals("前甲 乙 丙 丁 戊 己 庚 辛后", source)
                assertEquals(source, pages.joinToString("") { it.sourceText })
                val boxes = pages.flatMap { it.inlineBoxes }
                assertEquals(8, boxes.size)
                assertTrue(boxes.all { it.rect.top >= 0f && it.rect.bottom <= 100f })
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun 伪元素和折叠空白不改变弹性子项的原文命中() {
        val tag = "<span class='prefix' style='display:inline-flex;gap:4px'><b> 甲 </b> <b> 乙 </b></span>"
        render("<p>前${tag}后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            assertEquals(listOf("注", "甲", "乙"), page.tableLines.map { it.textLayout.layoutInput.text.text })
            assertEquals(source, page.sourceText)
            assertTrue("注" !in source)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 简单弹性标签使用自然宽度且定高不足时跟随阅读行高() {
        render("<p>前<span style='display:inline-flex;height:8px'>甲乙</span>后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val box = page.inlineBoxes.single().rect
            assertTrue(box.width in 34f..38f && box.height > 20f, "$box")
            assertEquals("前\uFFFC后", page.lines.single().textLayout.layoutInput.text.text)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 定高文字标签增高超过一页后正文可以跨页() {
        val text = "甲乙丙丁戊己庚辛壬癸".repeat(5)
        render("<p>前<span class='atom' style='height:12px;width:40px'>$text</span>后</p>", width = 112, height = 80) {
            chapter, pages, source, _ ->
            assertTrue(pages.size > 1)
            assertEquals("前${text}后", pages.joinToString("") { it.sourceText })
            for (index in source.indices) assertTrue(pages.any { it.boundsForRange(index, index + 1).isNotEmpty() })
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun 长标签跨页保留作者宽度和装饰片段并衔接前后空格() {
        for (mode in listOf("clone", "slice")) {
            val text = "甲乙丙丁戊己庚辛壬癸".repeat(2)
            val css = "width:54px;height:10px;box-decoration-break:$mode"
            render("<p>前 <span class='atom' style='$css'>$text</span> 后</p>", width = 150, height = 96) {
                chapter, pages, source, paginate ->
                val fragments = pages.filter { it.sourceText.any { ch -> ch in text } }
                assertTrue(fragments.size >= 3)
                for ((index, page) in fragments.withIndex()) {
                    val border = page.borders.single()
                    assertEquals(64f, border.rect.width, .01f)
                    assertEquals(border.rect, page.backgrounds.single().rect)
                    assertEquals(index == 0, border.starts)
                    assertEquals(index == fragments.lastIndex, border.ends)
                    assertEquals(mode == "clone", border.clone)
                    assertTrue(border.rect.top >= 0f && border.rect.bottom <= 96f, border.rect.toString())
                }
                assertEquals("前 $text 后", source)
                assertEquals(source, pages.joinToString("") { it.sourceText })
                assertLeafHits(chapter, pages, source)
                val stable = mutableListOf<ReaderPage>()
                paginate({}, { batch, _ -> stable += batch })
                assertEquals(pages.map { it.sourceText }, stable.map { it.sourceText })
            }
        }
    }

    @Test
    fun 生成标签按文字增高且不增加原文() {
        render("<p class='label'>正文</p>") { _, pages, _, _ ->
            val page = pages.single()
            assertTrue(page.inlineBoxes.single().rect.height > 20f)
            assertEquals("正文", page.sourceText)
        }
    }

    @Test
    fun 正文和单元格内的定高标签按内容增高且图片不缩放() {
        val tag = "<span class='atom' style='height:14px'>甲<br/>乙<img src='missing.png' style='width:13px;height:9px'/></span>"
        for (html in listOf("<p>前${tag}后</p>", "<table><tr><td>前${tag}后</td></tr></table>")) {
            render(html) { chapter, pages, source, _ ->
                val page = pages.single()
                val bounds = page.inlineBoxes.single().rect
                assertTrue(bounds.height > 60f)
                assertTrue(page.paintGroups.none { it.contentClip != null })
                val image = page.images.single()
                assertEquals(13f, image.contentRect.width, .001f)
                assertEquals(9f, image.contentRect.height, .001f)
                assertTrue(image.contentRect.bottom <= bounds.bottom)
                assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
                assertEquals(source, page.sourceText)
            }
        }
    }

    @Test
    fun 普通裁剪盒基线按下外边距和垂直偏移计算且不受内部行数影响() {
        for ((overflow, height, shift) in listOf(Triple("hidden", 14, 0), Triple("clip", 14, 3),
            Triple("auto", 64, -5), Triple("scroll", 64, 0))) {
            val css = "overflow:$overflow;height:${height}px;margin:3px 4px 7px;vertical-align:${shift}px"
            val body = "<p>前<span class='atom' style='$css'>甲</span>后</p>" +
                "<p>前<span class='atom' style='$css'>甲<br/>乙</span>后</p>"
            render(body, height = 240) { _, pages, source, _ ->
                val page = pages.single()
                assertEquals(2, page.lines.size)
                assertEquals(2, page.inlineBoxes.size)
                for ((host, box) in page.lines.zip(page.inlineBoxes)) {
                    assertEquals(height + 10f, box.rect.height, .01f)
                    assertEquals(box.rect.bottom + 7f + shift, host.baseline, .01f)
                }
                assertEquals(page.lines.first().rect.height, page.lines.last().rect.height, .01f)
                assertEquals(source, page.sourceText)
            }
        }
    }

    @Test
    fun `声明矮盒使用同一内容裁剪限制绘制字符图片命中与滚动复制`() {
        render("<p>前<span class='atom' style='width:30px;height:14px;overflow:hidden'>甲乙丙<img src='missing.png' style='width:13px;height:9px'/>丁</span>后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            val atom = page.inlineBoxes.single()
            assertEquals(24f, atom.rect.height, .01f)
            val clip = assertNotNull(page.paintGroups.single { it.contentClip != null }.contentClip)
            val interiorStart = atom.anchorOffset
            val interiorEnd = source.length - 1
            assertTrue(page.boundsForRange(interiorStart, interiorEnd).all {
                it.left >= clip.left && it.top >= clip.top && it.right <= clip.right && it.bottom <= clip.bottom
            })
            val image = page.images.single()
            assertTrue(image.contentRect.top > clip.bottom)
            val hit = page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))
            assertTrue(hit?.point?.sourcePath != image.domPath)
            val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages).segments.single().content
            assertEquals(page.paintGroups.map { it.contentClip }, scroll.paintGroups.map { it.contentClip })
            assertEquals(source, page.sourceText)
            val night = prepareReaderPagePaint(page, ReaderPaintPalette(Color.Black, Color.White))
            assertTrue(raster(page, night).isNotEmpty())
        }
    }

    @Test
    fun 纯行内盒与嵌套相对字号分别继承宿主行高和局部行高() {
        val body = "<p><span class='atom'>甲<br/>乙</span></p>" +
            "<p style='font-size:.8em;line-height:150%'>前" +
            "<span class='atom' style='font-size:75%;line-height:140%'>甲<br/>乙</span>后</p>"
        render(body) { chapter, pages, source, _ ->
            val page = pages.single()
            val (standalone, nested) = page.inlineBoxes
            assertEquals(2 * 28.8f + 10f, standalone.rect.height, .01f)
            assertEquals(2 * 15.12f + 10f, nested.rect.height, .01f)
            val host = page.lines.last().textLayout.layoutInput.style
            assertEquals(14.4f, host.fontSize.value, .01f)
            assertEquals(21.6f, host.lineHeight.value, .01f)
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun `非空盒垂直对齐以实际内部布局高度和宿主行盒放置`() {
        var reference = emptyList<ReaderLine>()
        // 同字体、同内容宽的无原子盒普通段落，独立从公开分页入口测自然行盒；不读受测盒的内部高度。
        render("<p style='width:64px'>甲<br/>乙</p>", naturalReference = true) { _, pages, _, _ ->
            val plain = pages.single()
            assertTrue(plain.inlineBoxes.isEmpty() && plain.lines.all { it.textLayout.layoutInput.placeholders.isEmpty() })
            reference = plain.lines
            assertEquals(2, reference.size)
            assertEquals(18f, reference.first().textLayout.layoutInput.style.fontSize.value, .01f)
            assertEquals(18f * 1.6f, reference.first().textLayout.layoutInput.style.lineHeight.value, .01f)
        }
        val inset = 3f + 2f // 墨屿保留固定内边距和边框，只有盒内文字继承阅读字号和行高。
        val contentHeight = reference.last().rect.bottom - reference.first().rect.top
        // 冻结 line_breaker._xHeightFor 未声明 font-size-adjust 时取宿主字号的 0.5 倍，middle 再取一半。
        val halfXHeight = reference.first().textLayout.layoutInput.style.fontSize.value * .5f / 2f
        for (alignment in listOf("baseline", "middle", "top", "bottom")) {
            render("<p>前<span class='atom' style='vertical-align:$alignment'>甲<br/>乙</span>后</p>") { chapter, pages, source, _ ->
                val page = pages.single()
                val host = page.lines.single()
                val atom = page.inlineBoxes.single().rect
                val inner = page.tableLines
                assertEquals(contentHeight + inset * 2f, atom.height, .01f)
                assertEquals(reference.size, inner.size)
                for ((expected, actual) in reference.zip(inner)) {
                    assertEquals(expected.rect.height, actual.rect.height, .01f)
                    assertEquals(atom.top + inset + expected.rect.top - reference.first().rect.top, actual.rect.top, .01f)
                    assertEquals(atom.top + inset + expected.baseline - reference.first().rect.top, actual.baseline, .01f)
                }
                when (alignment) {
                    "baseline" -> assertEquals(host.baseline, inner.last().baseline, .01f)
                    "middle" -> assertEquals(host.baseline - halfXHeight, atom.center.y, .01f)
                    "top" -> assertEquals(host.rect.top, atom.top, .01f)
                    "bottom" -> assertEquals(host.rect.bottom, atom.bottom, .01f)
                }
                assertEquals(source, page.sourceText)
                assertLeafHits(chapter, pages, source)
            }
        }
    }

    @Test
    fun `作者minmax宽度空白与隐藏后代不重复原文`() {
        render("<p>前 <span class='atom' style='width:100px;min-width:45px;max-width:50px'> 甲 <b style='display:none'>删</b>乙 </span> 后</p>") { chapter, pages, source, _ ->
            assertEquals(60f, pages.single().inlineBoxes.single().rect.width, .01f)
            assertEquals("前 甲 乙 后", source)
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertLeafHits(chapter, pages, source)
        }
        render("<p><span class='atom' style='width:auto;min-width:25px;max-width:45px;white-space:pre-wrap'>甲\n乙 丙</span></p>") { chapter, pages, source, _ ->
            assertTrue(pages.single().inlineBoxes.single().rect.width in 35f..55f)
            assertEquals(source, pages.single().sourceText)
            assertEquals(2, pages.single().tableLines.size)
            assertEquals(pages.single().inlineBoxes.single().rect.width + 8f, pages.single().lines.single().rect.width, .01f)
            assertTrue(pages.single().tableLines.any { it.hardBreak })
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun `主题真实重测保持内部字形几何且正式画布确实绘制内容`() {
        render("<p>前<span class='atom' style='width:100px'>甲<b>乙</b>丙</span>后</p>") { chapter, pages, source, _ ->
            val page = pages.single()
            assertTrue(page.tableLines.isNotEmpty())
            val day = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
            val night = prepareReaderPagePaint(page, ReaderPaintPalette(Color.Black, Color.White))
            for (line in page.tableLines) for (run in line.sourceRuns) {
                val painted = night.layoutFor(line.textLayout)
                for (offset in run.layoutStart until run.layoutEnd) {
                    assertEquals(line.textLayout.getBoundingBox(offset), painted.getBoundingBox(offset))
                }
            }
            val all = raster(page, day)
            val pixels = checkNotNull(ImageIO.read(all.inputStream()))
            val atom = page.inlineBoxes.single().rect
            for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                if (pixels.getRGB(x, y) == 0xFFFFFF00.toInt()) {
                    assertTrue(x + .5f in atom.left..atom.right && y + .5f in atom.top..atom.bottom,
                        "原生占位不得在真实盒外重复画黄色背景")
                }
            }
            val without = ReaderPage(page.spineIndex, page.chapterPath, page.viewportWidth, page.viewportHeight,
                page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi, page.lines, page.images,
                page.backgrounds, page.textSlices.filter { slice -> page.tableLines.none { it.textLayout === slice.layout } }, page.borders)
            val bare = raster(without, day)
            assertTrue(!all.contentEquals(bare))
            System.getProperty("b14.evidence")?.let { path ->
                File(path).mkdirs()
                File(path, "inline-content-day.png").writeBytes(all)
                File(path, "inline-content-without-inner-text.png").writeBytes(bare)
                File(path, "inline-content-night.png").writeBytes(raster(page, night))
            }
            assertLeafHits(chapter, pages, source)
        }
    }

    @Test
    fun `超高原子盒不拆正文且裁剪取消稳定页不改变最终来源`() {
        val body = "<p>前</p><p><span class='atom' style='width:40px;height:300px'>甲乙丙丁戊己庚辛壬癸</span>后</p><p>尾</p>"
        render(body, width = 112, height = 60) { chapter, pages, source, paginate ->
            assertEquals(1, pages.sumOf { it.inlineBoxes.size })
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertTrue(pages.all { page -> page.boundsForRange(0, source.length).all { it.bottom <= 60f && it.top >= 0f } })
            var checks = 0
            assertFailsWith<CancellationException> { paginate({ if (++checks == 24) throw CancellationException("测试取消") }, null) }
            val stable = mutableListOf<ReaderPage>()
            val again = paginate({}, { batch, _ -> stable += batch })
            assertEquals(pages.map { it.sourceText }, again.map { it.sourceText })
            assertEquals(again.map { it.sourceText }, stable.map { it.sourceText })
            assertEquals(ChapterTextCoordinates(chapter, prepareChapterStyles(chapter).root).text.length, source.length)
        }
    }

    private fun assertLeafHits(chapter: EpubChapter, pages: List<ReaderPage>, source: String) {
        val cfi = ChapterCfiIndex(chapter)
        for (page in pages) for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
            val text = line.textLayout.layoutInput.text.text
            assertEquals(source.substring(run.firstOffset, run.endOffset), text.substring(run.layoutStart, run.layoutEnd))
            for (offset in run.layoutStart until run.layoutEnd) {
                if (text[offset].isLowSurrogate() || text[offset].isWhitespace()) continue
                val global = run.firstOffset + offset - run.layoutStart
                val visible = line.textLayout.getBoundingBox(offset).translate(line.layoutOrigin).intersect(line.rect)
                    .intersect(Rect(0f, 0f, page.viewportWidth.toFloat(), page.viewportHeight.toFloat()))
                if (visible.isEmpty) continue
                val bounds = page.boundsForRange(global, global + 1).single()
                val hit = assertNotNull(page.hitTest(bounds.center, cfi))
                assertEquals(global, hit.offset)
                assertEquals(cfi.pointAt(run.domPath, run.domStart + offset - run.layoutStart), hit.cfi)
                assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    private fun raster(page: ReaderPage, paint: ReaderPagePaint, zoom: Int = 1): ByteArray {
        val surface = Surface.makeRasterN32Premul(page.viewportWidth * zoom, page.viewportHeight * zoom)
        try {
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(paint.palette.background)
                scale(zoom.toFloat(), pivot = androidx.compose.ui.geometry.Offset.Zero) { drawReaderPage(page, paint) }
            }
            return surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
        } finally { surface.close() }
    }

    private fun render(body: String, width: Int = 220, height: Int = 180, naturalReference: Boolean = false,
        test: (EpubChapter, List<ReaderPage>, String, (() -> Unit, ((List<ReaderPage>, Boolean) -> Unit)?) -> List<ReaderPage>) -> Unit) {
        val css = "html,body,p{margin:0;padding:0}body{font-size:16px;line-height:27.2px}" +
            ".prefix::before{content:'注'}" +
            ".label::before{content:'注';display:inline-block;height:6px}" +
            ".atom{display:inline-block;width:64px;padding:3px;border:2px solid blue;margin:0 4px;background:yellow}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val platform = desktopReaderFontPlatform(ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("atomic-content-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes })
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
                val bitmap = ImageBitmap(13, 9)
                val paginate = { cancel: () -> Unit, stable: ((List<ReaderPage>, Boolean) -> Unit)? ->
                    paginateChapterWithCancellation(chapter, styled.root, width, height, measurer,
                        fontFamilyFor = lease.resolve, trimTextEdges = true, checkCancellation = cancel,
                        onStablePages = stable, imageFor = { bitmap })
                }
                val pages = if (naturalReference) paginateChapter(chapter, styled.root, width, height, measurer,
                    fontFamilyFor = lease.resolve, trimTextEdges = false, imageFor = { bitmap }) else paginate({}, null)
                test(chapter, pages, ChapterTextCoordinates(chapter, styled.root).text, paginate)
            } finally { lease.close(); fonts.close() }
        }
    }
}
