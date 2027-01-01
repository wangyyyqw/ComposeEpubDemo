package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class FloatPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 负外边距浮动标签计入子元素内边距且与正文首行对齐() {
        val body = "<p class='row'><span class='label'><span>甲乙</span>:</span>丙丁</p>"
        val css = "html,body{margin:0}p{line-height:1.7em}.row{font-size:.9em;margin:0 0 0 5em}" +
            ".label{float:left;margin-left:-4em;border-left:3px double green;padding-left:2px}" +
            ".label span{background:green;color:white;padding:2px 5px}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f),
                baseFontSize = 16f, baseLineHeight = null)
            val page = paginateChapter(chapter, styled, 320, 400, measurer, trimTextEdges = false).single()
            val label = page.backgrounds.single { it.color == Color(0xff008000) }.rect
            val frame = page.borders.single().rect
            val text = page.lines.last().rect
            assertEquals("甲乙:丙丁", page.sourceText)
            assertEquals(frame.top, text.top, .01f)
            assertEquals(28.8f, text.height, .01f)
            assertEquals(90f, text.left, .01f)
            assertEquals(18f, frame.left, .01f)
            assertEquals(frame.left + 5f, label.left, .01f)
            assertTrue(frame.right > label.right && frame.right <= text.left)
        }
    }

    @Test
    fun 固定高框内单字宽浮动列不随正文行高溢出底框() {
        val body = "<div class='frame'>" +
            "<p>甲乙丙丁戊己</p><p>庚辛壬癸子丑</p><p>寅卯辰巳午未</p><p>申酉戌亥</p></div>"
        val css = "html,body{margin:0;padding:0;font-size:16px}" +
            ".frame{width:200px;height:7em;margin:20px auto 0;padding-top:1em;border:1px solid #000;background:#eee}" +
            "p{float:right;width:1em;margin:1em 4px 0 0;padding-left:4px;border-left:1px solid #da251d}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val reader = CssReaderStyle(fontSize = 16f, lineHeightMultiplier = 1.6f)
            val styled = styleChapter(chapter, reader, baseFontSize = 16f, baseLineHeight = null)
            val page = paginateChapter(chapter, styled, 320, 400, measurer, trimTextEdges = false).single()
            val frame = page.backgrounds.single().rect
            assertEquals(22, page.lines.size)
            page.lines.forEach {
                assertEquals(16f, it.rect.height, .01f)
                assertTrue(it.rect.bottom <= frame.bottom)
            }
            assertEquals(4, page.lines.map { it.rect.left }.distinct().size)
            assertEquals("甲乙丙丁戊己庚辛壬癸子丑寅卯辰巳午未申酉戌亥", page.sourceText)
        }
    }

    private val poems = listOf("千生心力坐销磨", "纸上烟云过眼多", "拟筑书仓今老矣", "只应说鬼以东坡",
        "前因后果验无差", "琐记搜罗鬼一车", "传语洛闽门弟子", "稗官原不入儒家")

    private fun poetryBook(extraCss: String = "", following: String = ""): Map<String, ByteArray> {
        val body = "<div class='border'><h2 class='poetry-title'>诗二首</h2>" +
            poems.joinToString("") { "<p class='poetry-text'>$it</p>" } +
            "<p class='poetry-author'>观弈道人自题<img src='seal.png'/></p></div>"
        val css = "html,body{margin:0;padding:0} body{font-size:16px}" +
            ".border{width:80%;height:10em;margin:30% auto 0;padding:1em;border:1px dashed #f5d793;background:#f5ecd7}" +
            ".poetry-title{float:right;width:1em;margin:.5em .85em .25em .5em;font-size:1.15em;text-align:center}" +
            ".poetry-text{float:right;width:1em;margin:.5em .25em 0 0;font-size:1em;line-height:1.3em;text-align:center}" +
            ".poetry-author{float:right;width:1em;margin:2.35em .85em 1em 0;padding-bottom:1em;font-size:.85em;text-align:center}" +
            "img{height:1em}"
        return progressBookEntries(listOf(body + following), css + extraCss)
    }

    @Test
    fun 诗列字格超过版心时按原文分排且外框托住印章和后文() {
        withEpubBook(poetryBook(following = "<p>后文</p>")) { book ->
            val chapter = book.loadChapter(0)
            for ((width, size) in listOf(240 to 26f, 180 to 20f, 261 to 26f)) {
                val styled = styleChapter(chapter, CssReaderStyle(fontSize = size), baseFontSize = 16f, baseLineHeight = null)
                val page = paginateChapter(chapter, styled, width, 760, measurer, trimTextEdges = false) {
                    ImageBitmap(18, 18)
                }.single()
                val frame = page.backgrounds.single().rect
                val seal = page.images.single()
                val starts = poems.map { text -> page.lines.first { it.textLayout.layoutInput.text.text == text }.rect }
                assertEquals(2, starts.map { it.top }.distinct().size)
                assertTrue(starts[4].top > starts[3].bottom)
                assertTrue(starts[4].left > starts[3].left)
                assertEquals(size, starts.last().width, .05f)
                assertTrue(seal.contentRect.right <= starts.last().left && seal.contentRect.top > starts.last().top)
                assertTrue(seal.contentRect.bottom <= frame.bottom - size)
                assertTrue(page.lines.last().rect.top >= frame.bottom)
                assertEquals("诗二首" + poems.joinToString("") + "观弈道人自题\uFFFC后文", page.sourceText)
            }
        }
    }

    @Test
    fun 超高诗框按整排续页且落款与末列同页无空白尾页() {
        withEpubBook(poetryBook()) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, CssReaderStyle(fontSize = 34f), baseFontSize = 16f, baseLineHeight = null)
            for (height in listOf(420, 460, 760, 800)) {
                val pages = paginateChapter(chapter, styled, 320, height, measurer, trimTextEdges = false) {
                    ImageBitmap(18, 18)
                }
                assertEquals(2, pages.size, "页高 $height")
                assertEquals("诗二首" + poems.take(4).joinToString(""), pages.first().sourceText)
                assertEquals(poems.drop(4).joinToString("") + "观弈道人自题\uFFFC", pages.last().sourceText)
                assertEquals(pages.first().endOffset, pages.last().firstOffset)
                for (page in pages) {
                    val frame = page.backgrounds.single().rect
                    assertTrue(page.lines.all { it.rect.top >= frame.top - .01f && it.rect.bottom <= frame.bottom + .01f })
                    assertTrue(frame.bottom <= height + .01f)
                }
                val last = pages.last()
                val seal = last.images.single()
                assertTrue(seal.contentRect.bottom <= last.backgrounds.single().rect.bottom)
                assertEquals(assertNotNull(seal.cfi), last.hitTest(seal.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
            }
        }
    }

    @Test
    fun 窄屏诗列与印章落款在放大字号后仍同排且可命中() {
        withEpubBook(poetryBook()) { book ->
            val chapter = book.loadChapter(0)
            val index = ChapterCfiIndex(chapter)
            for (size in listOf(20f, 26f)) {
                val reader = CssReaderStyle(fontSize = size, lineHeightMultiplier = 1.6f)
                val styled = styleChapter(chapter, reader, baseFontSize = 16f, baseLineHeight = null)
                val page = paginateChapter(chapter, styled, 320, 760, measurer, trimTextEdges = false) {
                    ImageBitmap(18, 18)
                }.single()
                val frame = page.backgrounds.single().rect
                val seal = page.images.single()
                assertEquals(320f, frame.width, .05f)
                assertEquals("诗二首" + poems.joinToString("") + "观弈道人自题\uFFFC", page.sourceText)
                assertEquals(12f * size + 2f, frame.height, .05f)
                val columns = page.lines.groupBy { it.textLayout.layoutInput.text.text }.values
                assertEquals(10, columns.size)
                val boxes = columns.map { it.first().rect }
                assertTrue(boxes.zipWithNext().all { (a, b) -> b.right <= a.left })
                assertEquals(1.15f * size, boxes.first().width, .05f)
                assertEquals(size, boxes[1].width, .05f)
                assertEquals(.85f * size, seal.contentRect.width, .05f)
                assertEquals(boxes.last().left, seal.contentRect.left, .05f)
                assertTrue(page.lines.all {
                    it.rect.left >= frame.left + 1f && it.rect.right <= frame.right - 1f &&
                        it.rect.top >= frame.top + 1f + size && it.rect.bottom <= frame.bottom - 1f - size
                }, "字号 $size 的诗列越框")
                assertTrue(seal.contentRect.bottom <= frame.bottom - 1f - size)
                assertEquals(assertNotNull(seal.cfi), page.hitTest(seal.contentRect.center, index)?.cfi)
            }
        }
    }

    @Test
    fun 窄屏诗框只压缩相对间距且重复分页不改写书内样式() {
        val extra = ".border{padding-left:10px}.poetry-text{margin-right:4px}"
        withEpubBook(poetryBook(extra)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, CssReaderStyle(fontSize = 26f), baseFontSize = 16f, baseLineHeight = null)
            fun page(width: Int) = paginateChapter(chapter, styled, width, 760, measurer, trimTextEdges = false) {
                ImageBitmap(18, 18)
            }.single()
            val wide = page(480)
            val narrow = page(320)
            val first = narrow.lines.first { it.textLayout.layoutInput.text.text == poems[0] }
            val second = narrow.lines.first { it.textLayout.layoutInput.text.text == poems[1] }
            assertEquals(4f, first.rect.left - second.rect.right, .05f)
            assertEquals(11f, narrow.images.single().contentRect.left, .05f)
            val restored = page(480)
            assertEquals(wide.lines.map { it.rect }, restored.lines.map { it.rect })
            // 用首列诗文的起点检查题签占宽，避开居中字形的亚像素偏移。
            val start = restored.lines.first { it.textLayout.layoutInput.text.text == poems[0] }.rect.left
            assertEquals(480f - 27f - 2.35f * 1.15f * 26f - 4f - 26f, start, .05f)
        }
    }

    @Test
    fun 放大正文字号后印章落款仍与其他竖排列同处百分宽外框() {
        withEpubBook(poetryBook()) { book ->
            val chapter = book.loadChapter(0)
            val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f)
            val styled = styleChapter(chapter, reader, baseFontSize = 16f, baseLineHeight = null)
            val page = paginateChapter(chapter, styled, 364, 718, measurer, trimTextEdges = false) {
                ImageBitmap(18, 18)
            }.single()
            val frame = page.backgrounds.single().rect
            assertEquals(364f, frame.width, .05f)
            assertEquals(242f, frame.height, .05f)
            val title = page.lines.filter { it.textLayout.layoutInput.text.text == "诗二首" }
            val author = page.lines.filter { it.textLayout.layoutInput.text.text.startsWith("观弈道人自题") }
            val poem = page.lines.filter { it.textLayout.layoutInput.text.text in poems }
            assertEquals(3, title.size)
            assertEquals(7, author.size)
            assertEquals(56, poem.size)
            title.zipWithNext().forEach { (a, b) -> assertEquals(23f, b.rect.top - a.rect.top, .05f) }
            author.zipWithNext().forEach { (a, b) -> assertEquals(17f, b.rect.top - a.rect.top, .05f) }
            assertEquals(1, author.dropLast(1).map { it.rect.left }.distinct().size)
            assertEquals(10, (title + poem + author.dropLast(1)).map { it.rect.left }.distinct().size)
            assertTrue(author.maxOf { it.rect.right } < poem.minOf { it.rect.left })
            val innerLeft = frame.left + 21f
            val innerRight = frame.right - 21f
            val innerBottom = frame.bottom - 21f
            assertTrue(page.lines.all { it.rect.left >= innerLeft && it.rect.right <= innerRight && it.rect.bottom <= innerBottom })
            assertTrue(page.images.single().contentRect.bottom <= innerBottom)
            assertEquals("诗二首" + poems.joinToString("") + "观弈道人自题\uFFFC", page.sourceText)
        }
    }

    @Test
    fun 插图与浮动大首字并排时两字宽的正文与首字齐顶() {
        val text = "愿望还能变成现实的古代有过一位国王。".repeat(5)
        val body = """<div style="float:left;width:70%;margin-right:.5em"><img src="art.png" width="100%"/></div>
            <p><span style="float:left;font-size:2em;margin-right:3px">在</span>$text</p>"""
        val css = "html,body,p,div{margin:0;padding:0}body{font-size:20px}p{line-height:1.5;text-align:justify}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 340, 700, measurer, trimTextEdges = false) {
                ImageBitmap(200, 240)
            }
            val page = pages.first()
            val cap = page.lines.first()
            val prose = page.lines.drop(1)
            assertEquals(cap.rect.top, prose.first().rect.top, .1f)
            assertTrue(prose.take(2).all { it.rect.left >= cap.rect.right + 2.9f })
            assertTrue(prose.any { it.rect.top >= cap.rect.bottom && it.rect.left < cap.rect.right })
            assertEquals("在$text", pages.joinToString("") { it.sourceText })
        }
    }

    @Test
    fun 章首负下边距插图与透明浮动占位共同环绕标题() {
        val body = """<div style="float:right;width:100%;margin-bottom:-25%">
            <img src="art.png" width="100%"/></div>
            <div style="float:left;width:55%;height:35%;margin-right:.5em;text-align:center">
            <img src="gap.png" width="30%"/></div>
            <h1>船长给亲戚的一封信</h1><p>正文</p>"""
        val css = "html,body,h1,p{margin:0;padding:0;font-size:16px;line-height:20px} h1{text-align:center}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 320, 600, measurer, trimTextEdges = false) {
                ImageBitmap(200, 300)
            }
            val page = pages.first()
            val (art, gap) = page.images
            assertEquals(480f, art.contentRect.height, .1f)
            assertEquals(400f, gap.contentRect.top, .1f)
            assertEquals(52.8f, gap.contentRect.width, .1f)
            val title = page.lines.first()
            assertEquals(400f, title.rect.top, .1f)
            assertTrue(title.rect.left >= 184f)
            assertTrue(title.rect.bottom < art.contentRect.bottom)
            assertEquals("船长给亲戚的一封信正文", pages.joinToString("") { it.sourceText })
            val index = ChapterCfiIndex(chapter)
            assertEquals(assertNotNull(art.cfi), page.hitTest(art.contentRect.center, index)?.cfi)
            assertEquals(title.sourceRuns.first().domPath, page.hitTest(title.rect.center, index)?.point?.sourcePath)
        }
    }

    @Test
    fun 负下边距不能使浮动插图在页尾被截断() {
        val art = EpubElement("div", mapOf("style" to "float:right;width:100%;margin-bottom:-25%"),
            listOf(EpubElement("img", mapOf("width" to "100%", "src" to "art.png"), emptyList())))
        val result = pages(chapter(listOf(paragraph(EpubText("前")), art, paragraph(EpubText("后"))), ""), 330)
        assertEquals(2, result.size)
        assertTrue(result.first().images.isEmpty())
        assertEquals(320f, result.last().images.single().contentRect.bottom, .1f)
        assertEquals("前后", result.joinToString("") { it.sourceText })
    }

    @Test
    fun 浮动图片只计一次上边距并按完整装饰框绕排和清除() {
        for (side in listOf("left", "right")) {
            val css = "img{float:$side;width:60px;height:40px;padding:4px;border:2px solid red;margin:5px 8px 7px 10px}" +
                ".end{clear:both}"
            val after = EpubElement("p", mapOf("class" to "end"), listOf(EpubText("清除")))
            val chapter = chapter(listOf(paragraph(img("art.png"), EpubText("绕排正文")), after), css)
            val page = pages(chapter).single()
            val image = page.images.single()
            val frame = page.borders.single().rect
            assertEquals(5f, frame.top, .01f)
            assertEquals(72f, frame.width, .01f)
            assertEquals(52f, frame.height, .01f)
            assertEquals(frame.left + 6f, image.contentRect.left, .01f)
            assertEquals(frame.top + 6f, image.contentRect.top, .01f)
            assertEquals(60f, image.contentRect.width, .01f)
            if (side == "left") assertTrue(page.lines.first().rect.left >= frame.right + 8f - .01f)
            else assertEquals(312f, frame.right, .01f)
            assertEquals(64f, page.lines.last().rect.top, .01f)
            assertEquals(image.cfi, page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.cfi)
        }
    }

    @Test
    fun 浮图碰撞后放不下时换页重新找位置且正文沿新图绕排() {
        val text = "图侧正文".repeat(8)
        val css = "img{float:left;width:200px;height:54px;margin-right:6px}"
        val input = chapter(listOf(paragraph(img("first.png"), img("second.png"), EpubText(text))), css)
        val result = pages(input, height = 100)
        val pictures = result.filter { it.images.isNotEmpty() }
        assertEquals(2, pictures.size)
        assertTrue(pictures.all { it.images.single().rect.top == 0f && it.images.single().rect.bottom <= 100f })
        assertEquals(206f, pictures.last().lines.first().rect.left, .01f)
        assertEquals(text, result.joinToString("") { it.sourceText })
        assertTrue(result.zipWithNext().all { (a, b) -> a.endOffset == b.firstOffset })
    }

    @Test
    fun 负下边距的直接浮图仍须将可见部分完整放入一页() {
        val css = "img{float:right;width:80px;height:90px;margin-bottom:-30px}"
        val input = chapter(listOf(paragraph(EpubText("前")), paragraph(img("art.png"), EpubText("后"))), css)
        val result = pages(input, height = 100)
        assertEquals(2, result.size)
        assertEquals(90f, result.last().images.single().rect.bottom, .01f)
        assertEquals("前后", result.joinToString("") { it.sourceText })
    }

    @Test
    fun `左浮图片后的文字按剩余宽度绕排且来源连续`() {
        val text = "浮动图片左侧绕排测试正文，后续文字必须避开图片矩形并保持原文顺序。".repeat(6)
        val page = pages(chapter(listOf(paragraph(img("float.png"), EpubText(text))), floatCss("left"))).single()
        val image = page.images.single()
        assertEquals(text, page.sourceText)
        assertEquals(0, page.firstOffset)
        assertEquals(text.length, page.endOffset)
        val wrapped = page.lines.filter { it.rect.bottom > image.rect.top && it.rect.top < image.rect.bottom }
        assertTrue(wrapped.isNotEmpty())
        assertTrue(wrapped.all { it.rect.left >= image.rect.right - 0.5f })
        assertTrue(page.lines.any { it.rect.top >= image.rect.bottom - 0.5f && it.rect.left < 0.5f })
        val index = ChapterCfiIndex(chapter(listOf(paragraph(img("float.png"), EpubText(text))), floatCss("left")))
        assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
        assertNotNull(index.resolve(assertNotNull(page.endCfi)))
    }

    @Test
    fun `右浮图片后的文字靠左收窄`() {
        val text = "右浮图片绕排测试正文需要足够长以覆盖图片高度的行数。".repeat(6)
        val chapter = chapter(listOf(paragraph(img("right.png"), EpubText(text))), floatCss("right"))
        val page = pages(chapter).single()
        val image = page.images.single()
        assertEquals(320f, image.rect.right)
        val wrapped = page.lines.filter { it.rect.bottom > image.rect.top && it.rect.top < image.rect.bottom }
        assertTrue(wrapped.isNotEmpty())
        assertTrue(wrapped.all { it.rect.right <= image.rect.left + 0.5f })
        assertEquals(text, page.sourceText)
    }

    @Test
    fun `clear both 将后续块推到浮动底边之下`() {
        val chapter = chapter(
            listOf(
                paragraph(img("left.png")),
                EpubElement("div", mapOf("style" to "clear: both; height: 10px"), emptyList()),
                paragraph(EpubText("清除后的正文")),
            ),
            floatCss("left"),
        )
        val page = pages(chapter).single()
        val image = page.images.single()
        val after = page.lines.single { it.textLayout.layoutInput.text.text == "清除后的正文" }
        assertTrue(after.rect.top >= image.rect.bottom - 0.5f)
    }

    @Test
    fun `页底放不下的浮动图片换页后置顶`() {
        val chapter = chapter(
            listOf(
                paragraph(EpubText("页首正文占用若干行以便浮动图片在页底放不下。".repeat(3))),
                paragraph(img("tall.png")),
            ),
            floatCss("left", height = 70),
        )
        val pages = pages(chapter, height = 100)
        assertEquals(2, pages.size)
        assertTrue(pages[0].images.isEmpty())
        assertEquals(0f, pages[1].images.single().rect.top)
    }

    @Test
    fun `浮动绕排跨页时原文只出现一次且页 CFI 可解析`() {
        val text = "浮动绕排跨页文本需要多次换行验证来源不重复不丢失。".repeat(8)
        val chapter = chapter(listOf(paragraph(img("float.png"), EpubText(text))), floatCss("left"))
        val pages = pages(chapter, height = 80)
        assertTrue(pages.size >= 2)
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        val index = ChapterCfiIndex(chapter)
        for (page in pages) {
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
        }
    }

    @Test
    fun `正式EPUB文本块左浮逐行绕排并保留UTF16来源CFI和命中`() {
        val floatText = "浮动😀文本块需要在窄列内换行并保持来源连续。".repeat(3)
        val bodyText = "后续段落逐行避开浮动文本块，越过块底后恢复整行宽度。".repeat(10)
        val css = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } " +
            "p { margin: 0 } .float { float: left; width: 92px; margin: 0 8px 0 0; font-size: 16px; line-height: 20px }"
        val body = "<div class='float'>$floatText</div><p>$bodyText</p>"

        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 320, 500, measurer, trimTextEdges = false)
            val page = pages.single()
            val index = ChapterCfiIndex(chapter)
            val floatLines = page.lines.filter { it.textLayout.layoutInput.text.text == floatText }
            val bodyLines = page.lines.filter { it.textLayout.layoutInput.text.text != floatText }
            val floatBottom = floatLines.maxOf { it.rect.bottom }
            val wrappedBody = bodyLines.filter { it.rect.top < floatBottom - 0.5f }
            val restoredBody = bodyLines.filter { it.rect.top >= floatBottom - 0.5f }

            assertTrue(floatLines.isNotEmpty())
            assertTrue(wrappedBody.isNotEmpty())
            assertTrue(wrappedBody.all { it.rect.left >= 100f - 0.5f })
            assertTrue(restoredBody.isNotEmpty())
            assertTrue(restoredBody.any { it.rect.left < 0.5f })
            assertEquals(floatText + bodyText, page.sourceText)
            assertEquals(page.sourceText.length, page.endOffset)
            assertEquals(0, floatLines.first().firstOffset)
            assertEquals(floatText.length, floatLines.last().endOffset)
            assertTrue(floatLines.all { index.resolve(assertNotNull(it.firstCfi)) != null })
            assertTrue(floatLines.all { index.resolve(assertNotNull(it.endCfi)) != null })
            val hit = assertNotNull(page.hitTest(floatLines.first().rect.center, index))
            assertTrue(hit.offset < floatText.length)
            assertNotNull(index.resolve(assertNotNull(hit.cfi)))
        }
    }

    @Test
    fun `文本块浮动后的clear both将后续块推到浮动底边下方`() {
        val floatText = "浮动文本占据多行以验证清除位置。".repeat(2)
        val wrapText = "右浮动左侧正文逐行绕排，清除之前应利用浮动左侧剩余宽度。".repeat(3)
        val afterText = "清除后的正文"
        val body = "<div id='float'>$floatText</div><p>$wrapText</p>" +
            "<div class='clear'></div><p>$afterText</p>"
        val css = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } " +
            "p { margin: 0 } div#float { float: right; width: 90px; font-size: 16px; line-height: 20px } " +
            ".clear { clear: both; height: 10px }"

        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val page = paginateChapter(chapter, styleChapter(chapter), 320, 500, measurer, trimTextEdges = false).single()
            val floatLines = page.lines.filter { it.textLayout.layoutInput.text.text == floatText }
            val wrapLines = page.lines.filter { it.textLayout.layoutInput.text.text == wrapText }
            val after = page.lines.single { it.textLayout.layoutInput.text.text == afterText }
            val floatBottom = floatLines.maxOf { it.rect.bottom }
            val wrapped = wrapLines.filter { it.rect.top < floatBottom - 0.5f }

            assertTrue(floatLines.isNotEmpty())
            assertTrue(floatLines.all { it.rect.left >= 230f - 0.5f })
            assertTrue(wrapped.isNotEmpty())
            assertTrue(wrapped.all { it.rect.right <= 230f + 0.5f })
            assertTrue(after.rect.top >= floatBottom - 0.5f)
            assertEquals(floatText + wrapText + afterText, page.sourceText)
        }
    }

    @Test
    fun `行内粗斜体换行及颜色保留在真实浮动中并保持CFI`() {
        val floatText = "AB😀C\nDE"
        val bodyText = "后续文字绕过富文本浮动并在浮动结束后恢复整行。".repeat(6)
        val body = "<div class='float'>A<strong>B😀</strong><em>C</em><br/>D<span style='color:red'>E</span></div>" +
            "<p>$bodyText</p>"
        val css = "html,body,p {margin:0;padding:0} body {font-size:16px;line-height:20px;text-align:left} " +
            ".float {float:left;width:92px;margin-right:8px}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val page = paginateChapter(chapter, styleChapter(chapter), 320, 500, measurer, trimTextEdges = false).single()
            val floating = page.lines.filter { it.textLayout.layoutInput.text.text == floatText }
            val following = page.lines.filter { it.firstOffset >= floatText.length }
            assertEquals(2, floating.size)
            val bottom = floating.maxOf { it.rect.bottom }
            val wrapped = following.filter { it.rect.top < bottom - .5f }
            assertTrue(wrapped.isNotEmpty())
            assertTrue(wrapped.all { it.rect.left >= 100f - .5f })
            assertTrue(following.any { it.rect.top >= bottom - .5f && it.rect.left < .5f })
            val spans = floating.first().textLayout.layoutInput.text.spanStyles
            assertTrue(spans.any { it.item.fontWeight == FontWeight.Bold })
            assertTrue(spans.any { it.item.fontStyle == FontStyle.Italic })
            assertTrue(spans.any { it.item.color == Color.Red })
            assertEquals(floatText + bodyText, page.sourceText)
            val cfi = ChapterCfiIndex(chapter)
            for (line in floating) {
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
            val hit = assertNotNull(page.hitTest(floating.first().rect.center, cfi))
            assertTrue(hit.offset < floatText.length)
            assertNotNull(cfi.resolve(assertNotNull(hit.cfi)))
        }
    }

    @Test
    fun `页底富文本右浮整体移至次页且padding外边距和clear进入绕排`() {
        val floatText = "AB\nC"
        val bodyText = "右浮左侧绕排正文。"
        val body = "<p class='before'>前</p><div class='float'><b>AB</b><br/><span>C</span></div>" +
            "<p>$bodyText</p><div class='clear'></div><p>清除后</p>"
        val css = "html,body,p {margin:0;padding:0} body {font-size:16px;line-height:20px;text-align:left} " +
            ".before {height:60px} .float {float:right;width:80px;padding:2px;margin:4px 6px 8px 4px} " +
            ".clear {clear:both}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 320, 100, measurer, trimTextEdges = false)
            assertEquals(2, pages.size)
            assertEquals("前", pages.first().sourceText)
            assertEquals("前$floatText${bodyText}清除后", pages.joinToString("") { it.sourceText })
            val last = pages.last()
            val floating = last.lines.filter { it.textLayout.layoutInput.text.text == floatText }
            assertEquals(2, floating.size)
            assertTrue(floating.all { it.rect.left >= 232f - .5f })
            assertEquals(6f, floating.first().rect.top, .01f)
            val wrapped = last.lines.single { it.textLayout.layoutInput.text.text == bodyText }
            assertTrue(wrapped.rect.top < floating.last().rect.bottom)
            assertTrue(wrapped.rect.right <= 226f + .5f)
            val after = last.lines.single { it.textLayout.layoutInput.text.text == "清除后" }
            assertTrue(after.rect.top >= floating.last().rect.bottom + 10f - .5f)
            val cfi = ChapterCfiIndex(chapter)
            var offset = 0
            for (page in pages) {
                assertEquals(offset, page.firstOffset)
                offset = page.endOffset
                assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            }
            assertEquals(pages.joinToString("") { it.sourceText }.length, offset)
        }
    }

    @Test
    fun `浮动含块级子树时继续按正式块流保留背景来源和分页`() {
        val floating = "块内文字😀。".repeat(6)
        val following = "后续正文。".repeat(4)
        val body = "<div class='float'><span style='display:block;background:yellow'>$floating</span></div>" +
            "<p>$following</p>"
        val css = "html,body,p {margin:0;padding:0} body {font-size:16px;line-height:20px;text-align:left} " +
            ".float {float:left;width:90px}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val pages = paginateChapter(chapter, styleChapter(chapter), 320, 100, measurer, trimTextEdges = false)
            assertTrue(pages.size > 1)
            assertEquals(floating + following, pages.joinToString("") { it.sourceText })
            assertTrue(pages.flatMap { it.backgrounds }.any { it.color == Color.Yellow })
            val cfi = ChapterCfiIndex(chapter)
            for (page in pages) {
                assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            }
        }
    }

    @Test
    fun `装饰文本浮动回退普通块流时保留文字顺序背景和边框`() {
        val floatText = "带背景边框的文本浮动必须安全回退。"
        val bodyText = "后续文字仍按文档顺序出现。"
        val beforeText = "已有图片浮动。"
        val chapter = chapter(
            listOf(
                paragraph(img("left.png"), EpubText(beforeText)),
                EpubElement("div", mapOf("id" to "float"), listOf(EpubText(floatText))),
                paragraph(EpubText(bodyText)),
            ),
            "img { float: left; width: 60px; height: 60px; margin: 0 } " +
                "div#float { float: left; width: 120px; padding: 4px; background-color: #ffeeaa; border: 1px solid #333 }",
        )

        val page = pages(chapter).single()

        assertEquals(beforeText + floatText + bodyText, page.sourceText)
        assertTrue(page.lines.any { it.textLayout.layoutInput.text.text == floatText })
        assertTrue(page.backgrounds.isNotEmpty())
        assertTrue(page.borders.isNotEmpty())
    }

    private fun pages(chapter: EpubChapter, height: Int = 300): List<ReaderPage> = paginateChapter(
        chapter, styleChapter(chapter), 320, height, measurer, trimTextEdges = false,
    ) { ImageBitmap(80, 80) }

    private fun floatCss(side: String, height: Int = 60) =
        "img { float: $side; width: 60px; height: ${height}px; margin: 0 }"

    private fun img(src: String) = EpubElement("img", mapOf("src" to src), emptyList())

    private fun paragraph(vararg content: EpubNode) = EpubElement("p", emptyMap(), content.toList())

    private fun chapter(content: List<EpubNode>, css: String): EpubChapter {
        val path = "OPS/float.xhtml"
        val body = EpubElement("body", emptyMap(), content)
        val base = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } p { margin: 0 }"
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, base + css)),
        )
    }
}
