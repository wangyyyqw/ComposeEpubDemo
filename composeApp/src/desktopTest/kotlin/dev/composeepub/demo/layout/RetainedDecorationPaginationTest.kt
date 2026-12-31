package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubNode
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 从计算样式、正式构流、稳定发布到真实像素验证装饰，不直接构造分页器片段。 */
class RetainedDecorationPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun 书籍简介固定尺寸不随阅读字号放大且封面始终等比自适应() {
        for (size in listOf(16f, 20f, 21f)) {
            // 上下各 30px 内距、20px 框内装饰、100px 图与七行文字恰好共 320px。
            val page = bookCard(size, height = 320).single()
            assertEquals(320f, page.flowExtent, .01f)
            val split = bookCard(size)
            assertEquals(2, split.size)
            assertEquals(page.sourceText, split.joinToString("") { it.sourceText })
            val picture = page.images.single().contentRect
            assertEquals(80f, picture.width, .1f)
            assertEquals(100f, picture.height, .1f)
            assertEquals(100f, picture.center.x, .1f)
            assertEquals(180f, page.borders.single().rect.width, .1f)
            assertEquals(20f, page.lines.first { it.textLayout.layoutInput.text.text == "书名" }.rect.height, .1f)
        }
        val narrow = bookCard(20f, width = 160).single().images.single().contentRect
        assertEquals(64f, narrow.width, .1f)
        assertEquals(80f, narrow.height, .1f)
    }

    @Test
    fun 圆角书籍简介显式切片仅首尾闭合且默认与显式克隆逐页闭合() {
        val auto = bookCard(20f, height = 180)
        assertEquals(2, auto.size)
        assertTrue(auto.all { it.borders.single().clone })
        val pages = bookCard(20f, height = 180, extra = "box-decoration-break:slice")
        assertEquals(auto.joinToString("") { it.sourceText }, pages.joinToString("") { it.sourceText })
        val borders = pages.map { it.borders.single() }
        assertEquals(listOf(true, false), borders.map { it.starts })
        assertEquals(listOf(false, true), borders.map { it.ends })
        assertTrue(borders.none { it.clone })
        val first = paint(pages.first())
        val last = paint(pages.last())
        assertEquals(Color.White.toArgb(), first.getRGB(100, borders.first().rect.bottom.toInt() - 1))
        assertEquals(Color.White.toArgb(), last.getRGB(100, 0))
        assertEquals(Color.Red.toArgb(), last.getRGB(10, 0))
        for (prefix in listOf("", "-webkit-")) {
            val cloned = bookCard(20f, height = 180, extra = "${prefix}box-decoration-break:clone")
            assertTrue(cloned.all { it.borders.single().clone })
        }
    }

    private fun bookCard(size: Float, width: Int = 200, height: Int = 300, extra: String = ""): List<ReaderPage> {
        val css = "body{padding:30px 0}#card{width:80%;margin:0 auto;text-align:center;padding:8px;border:2px solid red;" +
            "border-radius:10px;$extra}img{display:block;width:50%;height:auto;margin:0 auto}" +
            "#card p{font-size:16px;line-height:20px}"
        val cover = element("div", null, element("img", null))
        val book = chapter(css, element("div", "card", cover, paragraph("书名"), *rows(6)))
        val root = styleChapter(book, CssReaderStyle(fontSize = size))
        return paginateChapter(book, root, width, height, measurer, trimTextEdges = false) { ImageBitmap(160, 200) }
    }

    @Test
    fun `五行边框显式slice接受102而默认实际容器clone四加一`() {
        val content = element("div", "frame", *rows(5))
        val base = "#frame { border-top:1px solid red; border-bottom:1px solid blue }"
        val sliced = run(chapter(base + "#frame { box-decoration-break:slice }", content))
        assertEquals(listOf(5), sliced.pages.map { it.lines.size })
        assertEquals(102f, sliced.pages.single().borders.single().rect.height)
        assertFalse(sliced.pages.single().borders.single().clone)
        assertEquals(ChapterFitPolicy.NormalTolerance2, sliced.usage.last().policy)
        val cloned = run(chapter(base, content))
        assertEquals(listOf(4, 1), cloned.pages.map { it.lines.size })
        assertEquals(listOf(true, false), cloned.pages.map { it.borders.single().starts })
        assertEquals(listOf(false, true), cloned.pages.map { it.borders.single().ends })
        assertTrue(cloned.pages.all { it.borders.single().clone })
        assertEquals(listOf(1f, 1f), cloned.pages.map { it.lines.first().rect.top })
        assertEquals(1, cloned.usage.last().clonedContainers)
        assertEquals(0xFFFF0000.toInt(), paint(cloned.pages[1]).getRGB(100, 0))
        assertEquals(0xFF0000FF.toInt(), paint(cloned.pages[0]).getRGB(100, 99))
        assertEquals(sliced.pages.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
            cloned.pages.flatMap { it.lines }.map { it.firstCfi to it.endCfi })
    }

    @Test
    fun `嵌套clone逐层续首续尾和背景使用同一矩形`() {
        val result = run(chapter("#outer { border:2px solid red; padding:1px; background:yellow } " +
            "#inner { border:3px solid blue; padding:2px; background:white }",
            element("div", "outer", element("div", "inner", *rows(9)))))
        assertEquals(listOf(4, 4, 1), result.pages.map { it.lines.size })
        assertEquals(listOf(8f, 8f, 8f), result.pages.map { it.lines.first().rect.top })
        for (page in result.pages.take(2)) {
            assertEquals(listOf(0f, 3f), page.borders.map { it.rect.top })
            assertEquals(listOf(100f, 97f), page.borders.map { it.rect.bottom })
            assertEquals(page.borders.map { it.rect }, page.backgrounds.map { it.rect })
            val pixels = paint(page)
            assertEquals(0xFFFF0000.toInt(), pixels.getRGB(100, 99))
            assertEquals(0xFF0000FF.toInt(), pixels.getRGB(100, 95))
        }
        assertEquals(2, result.usage.last().clonedContainers)
    }

    @Test
    fun `指定作者高度不包含额外续框且真实尾部不产生装饰孤页`() {
        val result = run(chapter("#frame { height:220px; padding:3px; border:2px solid red }",
            element("div", "frame", *rows(9)), paragraph("Tail")))
        assertEquals(3, result.pages.size)
        assertEquals(70f, result.pages.last().lines.last().rect.top)
        assertEquals(70f, result.pages.last().borders.single().rect.bottom)
        assertTrue(result.pages.all { it.lines.isNotEmpty() })
        val exact = run(chapter("#frame { padding-bottom:1px; box-decoration-break:slice; border-top:1px solid red }",
            element("div", "frame", *rows(5))))
        assertEquals(1, exact.pages.size)
        assertEquals(102f, exact.pages.single().borders.single().rect.height)
    }

    @Test
    fun 纯文字块仅在显式克隆时逐页保留边框和内缩() {
        val text = (1..9).joinToString("\n") { "L$it" }
        val css = "#frame{white-space:pre;border:2px solid red;padding:4px;"
        for (tag in listOf("div", "p")) {
            val body = element(tag, "frame", EpubText(text))
            for (name in listOf("box-decoration-break", "-webkit-box-decoration-break")) {
                val result = run(chapter(css + "$name:clone}", body))
                assertEquals(listOf(4, 4, 1), result.pages.map { it.lines.size })
                assertEquals(text, result.pages.joinToString("") { it.sourceText })
                assertEquals(ChapterFitPolicy.CloneStrict0, result.usage.last().policy)
                for (page in result.pages) {
                    val frame = page.borders.single()
                    assertTrue(frame.clone)
                    assertEquals(Color.Red.toArgb(), paint(page).getRGB(100, 0))
                    assertEquals(6f, page.lines.first().rect.top - frame.rect.top, .01f)
                    // 续页前的片段铺到页底，末片才按最后一行的实际位置收口。
                    val bottom = if (page === result.pages.last()) page.lines.last().rect.bottom + 6f else 100f
                    assertEquals(bottom, frame.rect.bottom, .01f)
                }
            }
            val sliced = run(chapter(css + "box-decoration-break:slice;-webkit-box-decoration-break:clone}", body))
            assertEquals(0, sliced.usage.last().clonedContainers)
            assertFalse(sliced.pages[1].borders.single().starts)
        }
    }

    @Test
    fun `叶子与页根边框不会凭DOM成为实际保留容器`() {
        for (tag in listOf("p", "div", "nav")) {
            val result = run(chapter("#frame { border-top:1px solid red; border-bottom:1px solid red; white-space:pre }",
                element(tag, "frame", EpubText((0..4).joinToString("\n") { "L$it" }))))
            assertEquals(listOf(5), result.pages.map { it.lines.size })
            assertEquals(0, result.usage.last().retainedContainers)
            assertEquals(0, result.usage.last().clonedContainers)
        }
        val root = run(chapter("body { border-top:1px solid red; border-bottom:1px solid red }", *rows(5)))
        assertEquals(0, root.usage.last().retainedContainers)
        assertEquals(listOf(5), root.pages.map { it.lines.size })
    }

    @Test
    fun `真实提升子块保留父盒而行内前后文仍沿原段落样式`() {
        val inline = element("a", "link", EpubText("Before"), element("div", null, paragraph("Block")), EpubText("After"))
        val result = run(chapter("#frame { border:1px solid red; line-height:24px } #link { line-height:40px }",
            element("p", "frame", EpubText("Lead"), inline, EpubText("Tail"))))
        assertEquals("LeadBeforeBlockAfterTail", result.pages.joinToString("") { it.sourceText })
        assertEquals(1, result.usage.last().clonedContainers)
        assertTrue(result.pages.flatMap { it.borders }.all { it.clone })
        val nav = run(chapter("nav { border:1px solid red }", element("nav", null, *rows(5))))
        assertEquals(0, nav.usage.last().clonedContainers)
        val promoted = run(chapter("custom-box { display:block; border:1px solid red }",
            element("custom-box", null, *rows(5))))
        assertEquals(1, promoted.usage.last().clonedContainers)
    }

    @Test
    fun `none不参与hidden和透明有效边框仍参与实际占位`() {
        for (style in listOf("visibility:hidden", "border-color:transparent")) {
            val result = run(chapter("#frame { border:1px solid red; $style }", element("div", "frame", *rows(5))))
            assertEquals(listOf(4, 1), result.pages.map { it.lines.size })
            assertEquals(1, result.usage.last().clonedContainers)
            assertEquals(0xFFFFFFFF.toInt(), paint(result.pages.first()).getRGB(100, 0))
        }
        val none = run(chapter("#frame { display:none; border:1px solid red }", element("div", "frame", *rows(5)), paragraph("Tail")))
        assertEquals("Tail", none.pages.single().sourceText)
        assertEquals(0, none.usage.last().clonedContainers)
    }

    @Test
    fun `无边框显式clone复制padding且标准slice优先前缀important`() {
        val body = element("div", "frame", *rows(5))
        val clone = run(chapter("#frame { padding:1px; box-decoration-break:clone }", body))
        assertEquals(listOf(4, 1), clone.pages.map { it.lines.size })
        assertEquals(listOf(1f, 1f), clone.pages.map { it.lines.first().rect.top })
        assertEquals(ChapterFitPolicy.CloneStrict0, clone.usage.last().policy)
        val slice = run(chapter("#frame { padding:1px; box-decoration-break:slice; -webkit-box-decoration-break:clone!important }", body))
        assertEquals(listOf(5), slice.pages.map { it.lines.size })
        assertEquals(ChapterFitPolicy.NormalTolerance2, slice.usage.last().policy)
    }

    @Test
    fun `后文候选按真实图片结果决定政策并维持资源顺序`() {
        for (size in listOf(0, 10)) {
            val order = mutableListOf<String>()
            val body = element("div", "frame", element("img", null))
            val book = chapter("p { line-height:20.3px } #frame { box-decoration-break:clone } " +
                "img { display:block; width:${size}px; height:${size}px } #tail { font-family:tail }",
                *rows(5), body, paragraph("Tail", "tail"))
            val result = run(book, font = { if ("tail" in it) order += "font"; null },
                image = { order += "image"; ImageBitmap(10, 10) }, stable = { added -> if (added.isNotEmpty()) order += "page" })
            assertEquals("image", order.first())
            assertEquals(1, order.count { it == "image" })
            assertEquals(if (size == 0) ChapterFitPolicy.NormalTolerance2 else ChapterFitPolicy.CloneStrict0, result.usage.last().policy)
            assertEquals(if (size == 0) 5 else 4, result.pages.first().lines.size)
            assertEquals(if (size == 0) 0 else 1, result.usage.last().clonedContainers)
            if (size == 0) assertTrue(order.indexOf("font") < order.indexOf("page"))
            assertTrue(result.usage.last().peakQueuedEvents > 0)
            assertEquals(0, result.usage.last().queuedEvents)
            assertEquals(0L, result.usage.last().estimatedBytes)
        }
    }

    @Test
    fun `嵌套空盒有真实尺寸才上传输出且超页留白持续推进`() {
        val result = run(chapter("#frame { border:1px solid red } #empty { min-height:230px }",
            element("div", "frame", element("section", null, element("div", "empty"))), paragraph("Tail")))
        assertEquals(1, result.usage.last().clonedContainers)
        assertTrue(result.pages.size in 3..4)
        assertEquals("Tail", result.pages.joinToString("") { it.sourceText })
        val empty = run(chapter("#frame { box-decoration-break:clone }", element("div", "frame", element("p", null))))
        assertEquals(0, empty.usage.last().retainedContainers)
        assertEquals(ChapterFitPolicy.NormalTolerance2, empty.usage.last().policy)
    }

    @Test
    fun `空盒末片承担真实尾部且正常跨页留白保留clone内缩`() {
        val slice = run(chapter("#frame { border:1px solid red; box-decoration-break:slice } #blank { height:20px }",
            element("div", "frame", *rows(4), element("p", "blank"))))
        assertEquals(1, slice.pages.size)
        assertEquals(102f, slice.pages.single().borders.single().rect.height)
        val clone = run(chapter("#frame { border:2px solid red; padding:3px } #blank { height:230px }",
            element("div", "frame", element("p", "blank")), paragraph("Tail")))
        assertEquals(3, clone.pages.size)
        assertEquals(60f, clone.pages.last().lines.single().rect.top)
        assertTrue(clone.pages.all { it.borders.single().clone })
        assertEquals(listOf(0f, 0f, 0f), clone.pages.map { it.borders.single().rect.top })
    }

    @Test
    fun `超页续首分片后文字仍在可命中页内且原文连续`() {
        val result = run(chapter("#frame { padding-top:230px; border:1px solid red }",
            element("div", "frame", *rows(11)), paragraph("Tail")))
        assertEquals((0..10).joinToString("") { "L$it" } + "Tail", result.pages.joinToString("") { it.sourceText })
        assertTrue(result.pages.size < 20)
        assertTrue(result.pages.flatMap { it.lines }.all { it.rect.top >= 0f && it.rect.bottom <= 100f })
        assertEquals(listOf(31f, 51f, 71f), result.pages.first { it.lines.isNotEmpty() }.lines.map { it.rect.top })
    }

    @Test
    fun `准备块消费后在后续资源开始前释放队列估值`() {
        val usage = mutableListOf<PreparedFlowUsage>()
        val book = chapter("#frame { border:1px solid red } #tail { font-family:tail }",
            element("div", "frame", *rows(12)), paragraph("Tail", "tail"))
        paginateChapterWithCancellation(book, styleChapter(book), 200, 100, measurer,
            fontFamilyFor = {
                if ("tail" in it) {
                    assertTrue(usage.last().peakQueuedEvents > 0)
                    assertEquals(0, usage.last().queuedEvents)
                    assertEquals(0L, usage.last().estimatedBytes)
                }
                null
            }, checkCancellation = {}, onPreparedFlowUsage = { usage += it })
        assertTrue(usage.any { it.queuedEvents > 0 && it.estimatedBytes > 0L })
    }

    @Test
    fun `资源与诊断观察者异常均清队列且清理异常不覆盖首错`() {
        val book = chapter("#frame { border:1px solid red } img { display:block; width:10px; height:10px }",
            element("div", "frame", *rows(12), element("img", null)))
        for (diagnostic in listOf(false, true)) {
            val usage = mutableListOf<PreparedFlowUsage>()
            val original = IllegalStateException("首次异常")
            var failed = false
            val thrown = assertFailsWith<IllegalStateException> {
                paginateChapterWithCancellation(book, styleChapter(book), 200, 100, measurer,
                    checkCancellation = {}, onPreparedFlowUsage = {
                        usage += it
                        if (diagnostic && it.queuedEvents > 10) { failed = true; throw original }
                        if (failed && it.queuedEvents == 0) throw IllegalStateException("清理异常")
                    }, imageFor = { throw original })
            }
            assertSame(original, thrown)
            assertEquals(0, usage.last().queuedEvents)
            assertEquals(0L, usage.last().estimatedBytes)
        }
    }

    @Test
    fun `avoid搬移仍重放作者段距且后文来源连续`() {
        val result = run(chapter("#lead { height:70px } #frame { break-inside:avoid; margin-top:10px; border:1px solid red }",
            paragraph("Lead", "lead"), element("div", "frame", paragraph("One"), paragraph("Two")), paragraph("Tail")))
        assertEquals(listOf("Lead", "OneTwoTail"), result.pages.map { it.sourceText })
        assertEquals(11f, result.pages[1].lines.first().rect.top)
    }

    @Test
    fun `avoid搬移复用正式测量且稳定页始终是最终同实例前缀`() {
        var familyCalls = 0
        val result = run(chapter("#lead { height:70px } #frame { break-inside:avoid; border:1px solid red } #measured { font-family:once }",
            paragraph("Lead", "lead"), element("div", "frame", paragraph("One", "measured"), paragraph("Two")), paragraph("Tail")),
            font = { if ("once" in it) familyCalls++; null })
        assertEquals(listOf("Lead", "OneTwoTail"), result.pages.map { it.sourceText })
        assertEquals(1, familyCalls)
    }

    @Test
    fun `取消与稳定观察者异常均释放准备引用且保留原异常`() {
        val book = chapter("#frame { border:1px solid red }", element("div", "frame", *rows(20)))
        for (fromObserver in listOf(false, true)) {
            val usage = mutableListOf<PreparedFlowUsage>()
            var cancelled = false
            val error = IllegalStateException("原始中止")
            val thrown = assertFailsWith<IllegalStateException> {
                paginateChapterWithCancellation(book, styleChapter(book), 200, 100, measurer,
                    trimTextEdges = false, checkCancellation = { if (cancelled) throw error },
                    onStablePages = { _, _ -> if (fromObserver) throw error },
                    onPreparedFlowUsage = {
                        usage += it
                        if (!fromObserver && it.queuedEvents > 10) cancelled = true
                    })
            }
            assertSame(error, thrown)
            assertEquals(0, usage.last().queuedEvents)
            assertEquals(0L, usage.last().estimatedBytes)
            assertTrue(usage.last().peakEstimatedBytes > 0L)
        }
    }

    private data class Result(val pages: List<ReaderPage>, val usage: List<PreparedFlowUsage>)

    private fun run(book: EpubChapter, font: (List<String>) -> FontFamily? = { null },
        image: (String) -> ImageBitmap? = { null }, stable: (List<ReaderPage>) -> Unit = {}): Result {
        val usage = mutableListOf<PreparedFlowUsage>()
        val delivered = mutableListOf<ReaderPage>()
        var completed = 0
        val pages = paginateChapterWithCancellation(book, styleChapter(book), 200, 100, measurer,
            fontFamilyFor = font, trimTextEdges = false, checkCancellation = {},
            onStablePages = { added, complete ->
                delivered += added
                if (complete) completed++
                stable(added)
            }, onPreparedFlowUsage = { usage += it }, imageFor = image)
        assertEquals(pages.size, delivered.size)
        assertEquals(1, completed)
        pages.indices.forEach { assertSame(pages[it], delivered[it]) }
        val index = ChapterCfiIndex(book)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            assertEquals(page.sourceText.length, page.endOffset - page.firstOffset)
            offset = page.endOffset
            for (line in page.lines) {
                assertNotNull(index.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(index.resolve(assertNotNull(line.endCfi)))
            }
            for (sourceOffset in page.firstOffset until page.endOffset) {
                val bounds = page.boundsForRange(sourceOffset, sourceOffset + 1).singleOrNull() ?: continue
                val hit = assertNotNull(page.hitTest(bounds.center, index))
                assertEquals(sourceOffset, hit.offset)
                assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
            }
            for (picture in page.images) {
                assertEquals(picture.cfi, assertNotNull(page.hitTest(picture.contentRect.center, index)).cfi)
            }
        }
        return Result(pages, usage)
    }

    private fun chapter(css: String, vararg content: EpubNode): EpubChapter {
        val path = "EPUB/chapter.xhtml"
        val base = "html,body,p,div,section,nav { margin:0; padding:0 } body { font-size:16px; line-height:20px } "
        return EpubChapter(0, path, element("html", null, element("body", null, *content)), listOf(EpubStyleSheet(path, base + css)))
    }

    private fun rows(count: Int) = Array(count) { paragraph("L$it") }
    private fun paragraph(text: String, id: String? = null) = element("p", id, EpubText(text))
    private fun element(tag: String, id: String?, vararg children: EpubNode) = EpubElement(tag,
        buildMap { if (id != null) put("id", id); if (tag == "img") put("src", "image.png") }, children.toList())

    private fun paint(page: ReaderPage): BufferedImage = Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
        CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
            Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
            drawRect(Color.White)
            drawReaderPage(page)
        }
        surface.makeImageSnapshot().use { image ->
            checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
        }
    }
}
