package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ReaderImageResources
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxCacheDirectory
import dev.composeepub.demo.ui.displayBoxImageUsages
import dev.composeepub.demo.ui.displayBoxPng
import dev.composeepub.demo.ui.removeDisplayBoxCache
import dev.composeepub.demo.ui.drawPaperPage
import dev.composeepub.demo.ui.estimateChapterPayload
import dev.composeepub.demo.ui.readerPageBitmaps
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface

class AuthorBackgroundLayersTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val red = tile(Color.Red)
    private val blue = tile(Color.Blue)

    @Test
    fun `根元素整纸背景优先于正文背景且普通子盒仍可着色`() {
        val page = page(
            "html{background:#0000ff}body{background:#ff0000;height:80px}div{background:#00ff00;height:20px}",
            "<div></div>",
        )
        assertEquals(Color.Blue, page.authorPageBackground)
        pixels(page) { color ->
            assertEquals(Color.Blue, color(2, 2))
            assertEquals(Color.Green, color(25, 25))
            assertEquals(Color.Red, color(25, 70))
            assertEquals(Color.Blue, color(25, 119))
        }
    }

    @Test
    fun `空正文固定背景覆盖阅读边距并在滚动时保留视口`() {
        for (body in listOf("", "<p>&#160;</p>")) {
            val page = page("body{background:url(blue.png) center / cover no-repeat fixed}", body)
            assertNotNull(page.authorPageBackgroundImage)
            pixels(page) { color ->
                for (x in listOf(0, 60, 139)) for (y in listOf(0, 90, 159)) assertEquals(Color.Blue, color(x, y))
            }
            val scroll = ScrollChapterLayout.fromPages(0, listOf(page)).segments.single()
            assertEquals(120f, scroll.extent)
        }
    }

    @Test
    fun 根背景与传播的正文背景按纸宽等比缩放并在整页居中() {
        for (selector in listOf("html", "body")) {
            val css = "$selector{background:url(portrait.png) center / 100% no-repeat}" +
                "p{margin:10px 0;font-size:20px;line-height:32px}"
            val page = page(css, "<p>&#160;</p>")
            for (width in listOf(108, 126)) pixels(page, paper = IntSize(width, 240)) { color ->
                // 9∶16 的图片按纸宽缩放，空段落和段距不参与背景定位。
                val top = 120 - width * 8 / 9
                assertEquals(Color.White, color(0, top - 1))
                assertEquals(Color.Blue, color(0, top))
                assertEquals(Color.Blue, color(width - 1, 239 - top))
                assertEquals(Color.White, color(width - 1, 240 - top))
            }
        }
    }

    @Test
    fun 续页和短尾页使用相同的整纸背景坐标() {
        val css = "body{background:url(red.png) center / 100% no-repeat}p{font:16px/20px monospace}"
        val pages = pages(css, "<p>正文</p>".repeat(9))
        assertEquals(2, pages.size)
        for (page in pages) pixels(page) { color ->
            assertEquals(Color.White, color(0, 9))
            assertEquals(Color.Red, color(0, 10))
            assertEquals(Color.Red, color(139, 149))
            assertEquals(Color.White, color(139, 150))
        }
    }

    @Test
    fun 空文档的整页背景也以纸面中心定位() {
        val page = page("body{background:url(red.png) center / 100% no-repeat}")
        pixels(page) { color ->
            assertEquals(Color.White, color(40, 9))
            assertEquals(Color.Red, color(40, 10))
            assertEquals(Color.Red, color(40, 149))
            assertEquals(Color.White, color(40, 150))
        }
    }

    @Test
    fun 根盒的尺寸和内外边距不改变整纸背景位置() {
        val page = page("""html{margin:10px auto;width:60px;height:40px;padding:10px;border:2px solid transparent}
            body{background:blue url(red.png) right bottom / 12px 12px no-repeat content-box}""")
        pixels(page) { color ->
            assertEquals(Color.Blue, color(1, 1))
            assertEquals(Color.Blue, color(127, 147))
            assertEquals(Color.Red, color(128, 148))
            assertEquals(Color.Red, color(139, 159))
        }
    }

    @Test
    fun 未传播的正文背景按自身内容盒定位并按包含块宽计算内边距() {
        val page = page("""html{background:blue}
            body{width:50%;padding:10%;height:40px;
                background:lime url(red.png) right bottom / 10px 10px no-repeat content-box}""")
        pixels(page) { color ->
            // 版心宽 100，纸面偏移 20，正文内容盒从 (30,30) 至 (80,70)。
            assertEquals(Color.Blue, color(29, 29))
            assertEquals(Color.Green, color(30, 30))
            assertEquals(Color.Green, color(69, 59))
            assertEquals(Color.Red, color(70, 60))
            assertEquals(Color.Red, color(79, 69))
            assertEquals(Color.Blue, color(80, 70))
        }
    }

    @Test
    fun `整纸图片与渐变独立定位并且多层位图均预取和计量`() {
        val css = """html{
            background-image:url(red.png),linear-gradient(#00ff00,#00ff00),url(blue.png);
            background-position:right 20px center,left top,center;
            background-size:20px 30px,50% 100%,cover;
            background-repeat:no-repeat;
        }"""
        val page = page(css, "<p>正文</p>", setOf("red.png", "blue.png"))
        assertEquals(2, readerPageBitmaps(listOf(page)).size)
        pixels(page) { color ->
            assertEquals(Color.Green, color(10, 60))
            assertEquals(Color.Blue, color(83, 80))
            assertEquals(Color.Red, color(112, 80))
            assertEquals(Color.Blue, color(132, 80))
        }
    }

    @Test
    fun `块背景各层按自身内边距定位与裁剪且缺图保留其他层`() {
        val css = """div{width:80px;height:60px;padding:10px;
            background-image:url(absent.png),url(red.png),linear-gradient(#0000ff,#0000ff);
            background-origin:border-box,content-box,padding-box;
            background-clip:border-box,content-box,padding-box;
            background-repeat:no-repeat;background-size:100% 100%;}"""
        val page = page(css, "<div></div>", setOf("absent.png", "red.png"))
        pixels(page) { color ->
            assertEquals(Color.Blue, color(24, 24))
            assertEquals(Color.Red, color(31, 31))
            assertEquals(Color.Blue, color(116, 31))
            assertEquals(Color.White, color(116, 116))
        }
    }

    @Test
    fun `定位区外的平铺图片和负偏移渐变延伸到裁剪边界`() {
        val css = """div{width:60px;height:60px;padding:10px;
            background-image:linear-gradient(blue,blue),url(red.png);
            background-origin:content-box;background-clip:padding-box;
            background-size:12px 12px,20px 20px;
            background-position:-8px -8px,0 0;background-repeat:no-repeat,repeat;}"""
        pixels(page(css, "<div/>")) { color ->
            assertEquals(Color.Blue, color(24, 24))
            assertEquals(Color.Red, color(21, 21))
            assertEquals(Color.Red, color(98, 98))
            assertEquals(Color.White, color(101, 98))
        }
    }

    @Test
    fun 普通块的空内容盒仍可定位内边距区域内的图片() {
        val css = """div{width:60px;height:0;padding:10px;
            background:url(red.png) center / 8px 8px no-repeat content-box padding-box}"""
        pixels(page(css, "<div/>")) { color ->
            assertEquals(Color.White, color(60, 25))
            assertEquals(Color.Red, color(60, 26))
            assertEquals(Color.Red, color(60, 33))
            assertEquals(Color.White, color(60, 34))
        }
    }

    @Test
    fun 固定背景按整纸定位但仍裁在普通块内容盒内() {
        val fixed = page(attachmentCss("fixed"), attachmentBody)
        val scroll = page(attachmentCss("scroll"), attachmentBody)
        assertEquals(scroll.backgrounds.single().rect, fixed.backgrounds.single().rect)
        pixels(fixed) { color ->
            assertEquals(Color.Red, color(54, 51))
            assertEquals(Color.White, color(46, 51))
            assertEquals(Color.White, color(64, 51))
            assertEquals(Color.White, color(74, 70))
        }
        pixels(scroll) { color ->
            assertEquals(Color.White, color(54, 51))
            assertEquals(Color.Red, color(74, 70))
        }
    }

    @Test
    fun 滚动切片和带变换的普通块按盒定位背景() {
        fun samples(page: ReaderPage): List<Color> {
            var colors = emptyList<Color>()
            pixels(page) { color -> colors = listOf(color(54, 51), color(74, 70), color(90, 80)) }
            return colors
        }
        val modes = listOf("fixed", "scroll")
        val slices = modes.map { mode ->
            val page = page(attachmentCss(mode), attachmentBody)
            ScrollChapterLayout.fromPages(0, listOf(page)).segments.single().content
        }
        assertEquals(samples(slices[1]), samples(slices[0]))
        assertTrue(samples(slices[0]).contains(Color.Red))
        val transformed = modes.map { mode -> page(attachmentCss(mode) + "section{transform:translateX(5px)}", attachmentBody) }
        assertEquals(samples(transformed[1]), samples(transformed[0]))
        assertTrue(samples(transformed[0]).contains(Color.Red))
    }

    @Test
    fun 固定块背景在续页复用纸面位置且原文与滚动背景相同() {
        val body = "<div>" + "<p>正文</p>".repeat(9) + "</div>"
        val css = "p{font:16px/20px monospace}div{background:url(red.png) center 36px / 12px 12px no-repeat"
        val fixed = pages("$css fixed}", body)
        val scroll = pages("$css scroll}", body)
        assertEquals(2, fixed.size)
        assertEquals(scroll.map { it.sourceText }, fixed.map { it.sourceText })
        assertEquals(scroll.map { it.firstCfi to it.endCfi }, fixed.map { it.firstCfi to it.endCfi })
        for (page in fixed) pixels(page) { color ->
            assertEquals(Color.Red, color(70, 40))
            assertEquals(Color.White, color(70, 60))
        }
        for (page in scroll) pixels(page) { color ->
            assertEquals(Color.White, color(70, 40))
            assertEquals(Color.Red, color(70, 60))
        }
    }

    @Test
    fun 根固定背景覆盖整纸并随翻页预览平移和复位() {
        val page = page("html{background:url(red.png) right bottom / 20px 20px no-repeat fixed content-box}", "<p>正文</p>")
        assertNotNull(page.authorPageBackgroundImage)
        pixels(page) { color -> assertEquals(Color.Red, color(123, 149)) }
        pixels(page, shift = 12f) { color ->
            assertEquals(Color.White, color(123, 149))
            assertEquals(Color.Red, color(135, 149))
        }
        pixels(page) { color -> assertEquals(Color.Red, color(123, 149)) }
    }

    @Test
    fun `固定整纸背景随滚动视口定位而滚动背景仍随内容移动`() {
        fun scrolled(attachment: String): ReaderPage {
            val page = page("html{background:linear-gradient(to bottom,red,blue) $attachment}", "<p>正文</p>")
            return ScrollChapterLayout.fromPages(0, listOf(page)).segments.single().content
        }
        val fixed = scrolled("fixed")
        val scroll = scrolled("scroll")
        fun sample(page: ReaderPage, viewport: Rect?, y: Int): Color {
            var result = Color.Unspecified
            pixels(page, fixedViewport = viewport) { color -> result = color(70, y) }
            return result
        }
        val fixedAtTop = sample(fixed, Rect(0f, 0f, 100f, 120f), 70)
        val fixedAfterScroll = sample(fixed, Rect(0f, 40f, 100f, 160f), 110)
        assertEquals(fixedAtTop, fixedAfterScroll, "同一屏幕位置应保留 fixed 渐变颜色")
        val scrollAtTop = sample(scroll, null, 70)
        val scrollAfterScroll = sample(scroll, null, 110)
        assertTrue(scrollAtTop != scrollAfterScroll, "普通 scroll 背景应随内容位移")

        fun block(attachment: String): ReaderPage {
            val page = page("div{width:100px;height:120px;" +
                "background:linear-gradient(to bottom,red,blue) $attachment}", "<div>正文</div>")
            return ScrollChapterLayout.fromPages(0, listOf(page)).segments.single().content
        }
        val fixedBlock = block("fixed")
        val scrollBlock = block("scroll")
        assertEquals(sample(fixedBlock, Rect(0f, 0f, 100f, 120f), 70),
            sample(fixedBlock, Rect(0f, 40f, 100f, 160f), 110), "普通块 fixed 背景锚定视口")
        assertTrue(sample(scrollBlock, null, 70) != sample(scrollBlock, null, 110),
            "普通块 scroll 背景仍锚定背景盒")
    }

    private val attachmentBody = "<section><div></div></section>"

    private fun attachmentCss(attachment: String) = "div{margin:16px 0 0 20px;width:60px;height:60px;padding:10px;" +
        "background:url(red.png) 25% 25% / 34px 30px no-repeat $attachment content-box}"

    @Test
    fun `无位图渐变逆序叠加并沿两个方向独立平铺`() {
        val page = page("""body{
            background-image:linear-gradient(red,red),linear-gradient(blue,blue);
            background-size:40px 60px,100% 100%;background-repeat:space round,no-repeat;}""")
        pixels(page) { color ->
            for (y in listOf(4, 74, 151)) {
                assertEquals(Color.Red, color(3, y))
                assertEquals(Color.Blue, color(45, y))
                assertEquals(Color.Red, color(64, y))
                assertEquals(Color.Red, color(135, y))
            }
        }
    }

    @Test
    fun `普通行内渐变按字形框绘制且不覆盖整行`() {
        val body = "<p><span class='title'>ABC</span>XYZ</p>"
        val plain = page("p{color:transparent}", body)
        val page = page("p{color:transparent}.title{background:linear-gradient(red,red);padding-bottom:4px}", body)
        val rect = page.backgrounds.single { it.gradient != null }.rect.translate(Offset(20f, 20f))
        assertEquals(plain.firstCfi to plain.endCfi, page.firstCfi to page.endCfi)
        assertEquals(plain.sourceText, page.sourceText)
        pixels(page) { color ->
            assertEquals(Color.Red, color(rect.center.x.toInt(), rect.center.y.toInt()))
            assertEquals(Color.White, color(rect.right.toInt() + 4, rect.center.y.toInt()))
        }
    }

    @Test
    fun 内容盒背景按原圆角扣除边框和内边距() {
        val css = "div{width:70px;height:50px;border:5px dashed blue;padding:10px;border-radius:40px;"
        for (layer in listOf("red", "url(red.png)", "linear-gradient(red,red)")) {
            val page = page(css + "background:$layer;background-clip:content-box}", "<div/>")
            pixels(page) { color ->
                assertEquals(Color.White, color(38, 38), layer)
                assertEquals(Color.Red, color(70, 38), layer)
                assertEquals(Color.White, color(101, 81), layer)
                assertEquals(Color.Red, color(70, 81), layer)
            }
        }
    }

    @Test
    fun 多层背景在各自圆角区域内绘制且不移动定位原点() {
        val css = "div{width:70px;height:50px;border:5px solid black;padding:10px;border-radius:50%;" +
            "background:linear-gradient(red 50%, transparent 50%) content-box,blue padding-box}"
        pixels(page(css, "<div/>")) { color ->
            assertEquals(Color.Blue, color(40, 40))
            assertEquals(Color.Red, color(70, 40))
            assertEquals(Color.Blue, color(70, 61))
            assertEquals(Color.Blue, color(70, 32))
        }
    }

    @Test
    fun 行内浮动和表格图片按内容圆角绘制并仅在可见区域命中() {
        val markup = "<img src='red.png'/>"
        for (body in listOf("<p>甲${markup}乙</p>", "<p><img src='red.png' style='float:left'/>甲</p>",
            "<table><tr><td>$markup</td></tr></table>", "<p><span>$markup</span></p>", "<div>$markup</div>")) {
            val css = "span{display:inline-block;padding:4px}div img{display:block}" +
                "img{width:40px;height:40px;border-radius:50%;vertical-align:middle}"
            val page = page(css, body)
            val image = page.images.single()
            val rect = image.contentRect
            val corner = rect.topLeft + Offset(2f, 2f)
            pixels(page) { color ->
                assertEquals(Color.White, color(corner.x.toInt() + 20, corner.y.toInt() + 20), body)
                assertEquals(Color.Red, color(rect.center.x.toInt() + 20, rect.center.y.toInt() + 20), body)
            }
            withEpubBook(progressBookEntries(listOf(body), css)) { book ->
                val index = ChapterCfiIndex(book.loadChapter(0))
                val hit = assertNotNull(page.hitTest(rect.center, index), body)
                assertEquals(image.domPath, hit.point.sourcePath, body)
                assertEquals(image.cfi, hit.cfi, body)
                assertTrue(page.hitTest(corner, index)?.point?.sourcePath != image.domPath, body)
            }
        }
    }

    @Test
    fun 外框内圆角同时裁剪后代图片与原文命中() {
        val body = "<div><img src='red.png'/></div>"
        val css = "div{width:72px;overflow:hidden;border:4px solid blue;border-radius:50%}" +
            "img{display:block;width:72px;height:72px}"
        val page = page(css, body)
        pixels(page) { color ->
            assertEquals(Color.White, color(29, 29))
            assertEquals(Color.Blue, color(33, 33))
            assertEquals(Color.Red, color(36, 36))
        }
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val index = ChapterCfiIndex(book.loadChapter(0))
            val image = page.images.single()
            assertEquals(image.cfi, assertNotNull(page.hitTest(Offset(16f, 16f), index)).cfi)
            assertTrue(page.hitTest(Offset(13f, 13f), index)?.point?.sourcePath != image.domPath)
        }
    }

    @Test
    fun 圆角外不可见的字形不产生选区且不移动原文偏移() {
        val css = "div{width:80px;height:80px;border-radius:50%;overflow:hidden;transform:translateX(5px)}" +
            "p{font-size:8px;line-height:8px}"
        val body = "<div><p>春江水暖花开</p></div>"
        val page = page(css, body)
        assertTrue(page.boundsForRange(0, 1).isEmpty())
        assertEquals(page(css.replace("hidden", "visible"), body).boundsForRange(4, 5), page.boundsForRange(4, 5))
        assertTrue(page.boundsForRange(4, 5).isNotEmpty())
    }

    @Test
    fun 单轴裁剪和可见溢出保留子块直角() {
        for (mode in listOf("clip visible", "visible clip", "visible", "clip", "hidden")) {
            val css = "div{width:80px;overflow:$mode;border-radius:40px}p{height:80px;background:red}"
            pixels(page(css, "<div><p/></div>")) { color ->
                val rounded = mode == "clip" || mode == "hidden"
                assertEquals(if (rounded) Color.White else Color.Red, color(24, 24), mode)
                assertEquals(Color.Red, color(60, 60), mode)
            }
        }
    }

    @Test
    fun 图片内容圆角扣除所在盒的左右内距和边框() {
        val css = "img{display:block;width:68px;height:48px;object-fit:cover;" +
            "background:blue;border:4px solid black;padding:8px 16px 8px 8px;border-radius:36px}"
        val page = page(css, "<img src='red.png'/>")
        val image = page.images.single().contentRect
        assertEquals(Rect(12f, 12f, 80f, 60f), image)
        pixels(page) { color ->
            assertEquals(Color.Blue, color(35, 35))
            assertEquals(Color.Red, color(40, 40))
            assertEquals(Color.Red, color(92, 38))
            assertEquals(Color.Blue, color(99, 33))
        }
    }

    @Test
    fun `圆角裁剪块背景图片并仅在内容盒涂底色`() {
        val page = page("div{height:80px;width:80px;background:url(red.png);border-radius:20px}", "<div/>")
        pixels(page) { color ->
            assertEquals(Color.White, color(21, 21))
            assertEquals(Color.Red, color(60, 60))
        }
        val content = page("div{height:60px;width:60px;padding:10px;background:red;background-clip:content-box}", "<div/>")
        pixels(content) { color ->
            assertEquals(Color.White, color(24, 50))
            assertEquals(Color.Red, color(32, 50))
        }
    }

    @Test
    fun `包内外链样式按源文件解析每一层并在两条解码路径复用同图`() {
        val entries = progressBookEntries(listOf("<p>文字</p>")).toMutableMap()
        entries["OPS/chapter0.xhtml"] = """<html><head><link rel="stylesheet" href="css/main.css"/></head>
            <body><p>文字</p></body></html>""".encodeToByteArray()
        entries["OPS/css/main.css"] = """html{background-image:url(../img/a.png),url(../img/b.png)}
            p{background-image:url(../img/b.png),url(../img/a.png)}""".encodeToByteArray()
        entries["OPS/img/a.png"] = displayBoxPng(20, 10)
        entries["OPS/img/b.png"] = displayBoxPng(30, 20)
        withEpubBook(entries) { book -> runBlocking {
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            val directory = displayBoxCacheDirectory()
            val resources = ReaderImageResources(directory, ::decodeDisplayBoxOriginal,
                sampleImage = { _, _ -> error("装饰图不得按正文显示框缩小") })
            try {
                val expected = setOf("OPS/img/a.png", "OPS/img/b.png")
                val direct = resources.prepare(chapter.path, styled) { book.readResource(it) }
                assertEquals(expected, direct.keys)
                val prepared = resources.prepareForDisplayBoxes(chapter, styled, IntSize(100, 120),
                    probeArchive = { book.probeImageResource(it) }) { book.readResource(it) }
                try {
                    assertEquals(expected, prepared.images.bitmaps.keys)
                    val pages = paginateChapter(chapter, styled.root, 100, 120, measurer, imageFor = prepared.images.bitmaps::get)
                    assertEquals(2, readerPageBitmaps(pages).size)
                    assertEquals(20, pages.single().authorPageBackgroundImage?.bitmap?.width)
                    assertEquals(30, pages.single().backgrounds.single().image?.bitmap?.width)
                } finally { prepared.displayBoxes?.clear() }
            } finally {
                resources.close()
                removeDisplayBoxCache(directory)
            }
        } }
    }

    @Test
    fun 跨页单卡片保留主轴居中和左右投影() {
        val css = "body{display:flex;justify-content:center}" +
            ".card{width:80%;overflow:hidden;background:white;box-shadow:0 0 0 4px red}" +
            "p{font-size:12px;line-height:24px}"
        val result = pages(css, "<div class='card'>" + "<p>甲</p>".repeat(8) + "</div>")
        assertEquals(2, result.size)
        for (page in result) {
            val card = page.backgrounds.first { it.color == Color.White }
            assertEquals(50f, card.rect.center.x, .01f)
            pixels(page) { color ->
                assertEquals(Color.Red, color(28, 55))
                assertEquals(Color.Red, color(112, 55))
            }
        }
    }

    @Test
    fun 块图圆角裁掉四角且百分比宽度随容器等比变化() {
        for (width in listOf(80, 100)) {
            val page = page("div{width:${width}px}img{display:block;width:80%;border-radius:20px}",
                "<div><img src='red.png'/></div>")
            val rect = page.images.single().contentRect
            assertEquals(width * .8f, rect.width, .01f)
            assertEquals(rect.width, rect.height, .01f)
            pixels(page) { color ->
                assertEquals(Color.White, color(21, 21))
                assertEquals(Color.Red, color(50, 50))
            }
        }
    }

    private fun page(css: String, body: String = "", expected: Set<String>? = null): ReaderPage =
        pages(css, body, expected).single()

    private fun pages(css: String, body: String, expected: Set<String>? = null): List<ReaderPage> {
        val entries = progressBookEntries(listOf(body), "html,body,p,div{margin:0;padding:0} $css")
        lateinit var result: List<ReaderPage>
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            val usages = displayBoxImageUsages(chapter.path, styled.root, EmptyCoroutineContext, chapter.resourcePaths)
            if (expected != null) assertEquals(expected, assertNotNull(usages).map { it.reference.key.substringAfterLast('/') }.toSet())
            val pages = paginateChapterWithImageMetadata(chapter, styled.root, 100, 120, measurer,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication) { path ->
                when (path.substringAfterLast('/')) {
                    "portrait.png" -> tile(Color.Blue, 9, 16)
                    "red.png" -> red
                    "blue.png" -> blue
                    else -> null
                }
            }
            assertEquals(readerPageBitmaps(pages), estimateChapterPayload(chapter, pages, emptyMap()).bitmapBytes.keys)
            result = pages
        }
        return result
    }

    private fun tile(color: Color, width: Int = 8, height: Int = 8): ImageBitmap = Surface.makeRasterN32Premul(width, height).use { surface ->
        surface.canvas.clear(color.toArgb())
        surface.makeImageSnapshot().toComposeImageBitmap()
    }

    private fun pixels(
        page: ReaderPage, shift: Float = 0f, fixedViewport: Rect? = null,
        paper: IntSize = IntSize(140, 160),
        verify: ((Int, Int) -> Color) -> Unit,
    ) {
        Surface.makeRasterN32Premul(paper.width, paper.height).use { surface ->
            val prepared = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
            val paint = fixedViewport?.let(prepared::withFixedBackgroundViewport) ?: prepared
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(paper.width.toFloat(), paper.height.toFloat())) {
                drawPaperPage(page, shift, Offset(20f, 20f), paint)
            }
            Bitmap().use { pixels ->
                check(pixels.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(pixels)) }
                verify { x, y -> Color(pixels.getColor(x, y)) }
            }
        }
    }
}
