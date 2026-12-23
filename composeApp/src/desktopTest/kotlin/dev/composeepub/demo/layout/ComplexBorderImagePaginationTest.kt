package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Image
import org.jetbrains.skia.Surface

/** 真实 EPUB 包内 PNG 经章节资源缓存、复杂分页与正式绘制后验证像素和来源。 */
class ComplexBorderImagePaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val frameBytes = framePng()
    private val imageCss = "border-image:url(frame.png) 25% stretch;"
    private val borderCss = "border:8px solid red;$imageCss"

    @Test
    fun `表格单元格和上下caption绘制对应九宫格且不改变分页CFI`() {
        for (side in listOf("top", "bottom")) {
            val body = "<table><caption>说明</caption><tr><td>甲</td><td>乙</td></tr></table><p>尾文</p>"
            val css = "td{height:60px;$borderCss}caption{caption-side:$side;$borderCss}"
            val actual = pages(body, css)
            assertGeometryEquals(pages(body, css, borderImages = false).pages, actual.pages)
            val page = actual.pages.single()
            val borders = page.borders.filter { it.borderImage != null }
            assertEquals(3, borders.size)
            assertReuse(actual)
            val pixels = paint(page)
            for (border in borders) assertFramePixels(pixels, border)
            assertEquals(if (side == "top") "说明甲乙尾文" else "甲乙说明尾文", page.sourceText)
        }
    }

    @Test
    fun `重复表头绘制完整边图而rowspan续片保留首末身份并抑制回退`() {
        val body = "<table><thead><tr><th>表头</th><th>标题</th></tr></thead><tbody>" +
            "<tr><td rowspan='4' class='span'>合并</td><td>第一行</td></tr>" +
            (2..4).joinToString("") { "<tr><td>第${it}行</td></tr>" } + "</tbody></table>"
        val css = "th{height:24px;$borderCss}td{height:48px}.span{$borderCss}"
        val actual = pages(body, css, height = 140)
        assertGeometryEquals(pages(body, css, borderImages = false, height = 140).pages, actual.pages)
        assertEquals(2, actual.pages.size)
        assertReuse(actual)
        for ((index, page) in actual.pages.withIndex()) {
            val borders = page.borders.filter { it.borderImage != null }
            assertEquals(3, borders.size)
            val span = borders.maxBy { it.rect.height }
            assertEquals(index == 0, span.starts)
            assertEquals(index == actual.pages.lastIndex, span.ends)
            assertFalse(span.clone)
            val pixels = paint(page)
            for (header in borders - span) assertFramePixels(pixels, header)
            assertCornerColor(pixels, span, Color.White)
            assertEquals(2, page.textSlices.count { it.layout.layoutInput.text.text in listOf("表头", "标题") })
        }
        assertEquals("表头标题合并第一行第2行第3行第4行", actual.pages.joinToString("") { it.sourceText })
    }

    @Test
    fun `横向及纵向Flex子项使用边图和fill且复用同一位图`() {
        for (direction in listOf("row", "column")) {
            val body = "<div class='flex'><div>甲</div><div>乙</div></div><p>尾文</p>"
            val css = ".flex{display:flex;flex-direction:$direction}" +
                ".flex>div{width:90px;height:60px;$borderCss border-image:url(frame.png) 25% fill stretch;}"
            val actual = pages(body, css)
            assertGeometryEquals(pages(body, css, resource = null).pages, actual.pages)
            val page = actual.pages.single()
            val borders = page.borders.filter { it.borderImage != null }
            assertEquals(2, borders.size)
            assertReuse(actual)
            val pixels = paint(page)
            for (border in borders) assertFramePixels(pixels, border, center = Color.Magenta)
            assertEquals("甲乙尾文", page.sourceText)
        }
    }

    @Test
    fun `visibility隐藏caption及单元格不绘制且emptyCells只在separate时隐藏空格`() {
        val body = "<table><caption style='visibility:hidden'>说明</caption><tr>" +
            "<td style='visibility:hidden'>隐</td><td></td><td>显</td></tr></table>"
        for (collapse in listOf("separate", "collapse")) {
            val css = "table{border-collapse:$collapse;empty-cells:hide}" +
                "td{height:60px;$borderCss}caption{$borderCss}"
            val actual = pages(body, css)
            assertGeometryEquals(pages(body, css, borderImages = false).pages, actual.pages)
            val page = actual.pages.single()
            val borders = page.borders.filter { it.borderImage != null }
            assertEquals(if (collapse == "separate") 1 else 2, borders.size)
            assertReuse(actual)
            val pixels = paint(page)
            assertEquals(Color.White.toArgb(), pixels.getRGB(2, 2))
            assertEquals(Color.White.toArgb(), pixels.getRGB(2, borders.last().rect.top.toInt() + 2))
            for (border in borders) assertFramePixels(pixels, border)
            if (collapse == "separate") {
                assertEquals(160f, borders.single().rect.left)
                assertEquals(Color.White.toArgb(), pixels.getRGB(82, borders.single().rect.top.toInt() + 2))
            }
        }
    }

    @Test
    fun `缺失及损坏资源保留底色且不回退普通红框或产生正文图片占位`() {
        val body = "<div class='plain'>前</div><table><caption>说明</caption><tr><td>甲</td></tr></table>" +
            "<div class='flex'><div>乙</div><div>丙</div></div>"
        val css = ".plain,caption,td,.flex>div{$borderCss background-color:#00ffff;}" +
            "td,.flex>div{height:48px}.flex{display:flex}.flex>div{width:80px}"
        for (resource in listOf(null, byteArrayOf(1, 2, 3))) {
            val actual = pages(body, css, resource = resource)
            assertGeometryEquals(pages(body, css, borderImages = false).pages, actual.pages)
            val page = actual.pages.single()
            val borders = page.borders.filter { it.borderImage != null }
            assertEquals(5, borders.size)
            assertEquals(listOf(if (resource == null) "frame.png" else "OPS/frame.png"), actual.lookups)
            assertNull(actual.bitmap)
            val pixels = paint(page)
            for (border in borders) {
                assertNull(border.borderImage?.bitmap)
                assertCornerColor(pixels, border, Color.Cyan)
            }
            assertTrue(page.images.isEmpty())
            assertEquals("前说明甲乙丙", page.sourceText)
        }
    }

    @Test
    fun `普通块背景和边图与多个画廊帧的复杂边图共享章节位图`() {
        val body = "<div class='plain'>前</div><div class='duokan-image-gallery'>" +
            "<div class='duokan-image-gallery-cell'><table><caption>说明</caption>" +
            "<tr><td>帧甲</td></tr></table></div><div class='duokan-image-gallery-cell'>" +
            "<div class='flex'><div>帧乙</div><div>帧丙</div></div></div>" +
            "<div class='duokan-image-gallery-cell'><div class='columns'><p>帧丁</p><p>帧戊</p></div></div></div>"
        val css = ".plain,td,caption,.flex>div,.columns p{$borderCss}td,.flex>div{height:48px}" +
            ".plain{background-image:url(frame.png)}.flex{display:flex}.flex>div{width:80px}" +
            ".columns{column-count:2;column-gap:20px}"
        val actual = pages(body, css)
        assertGeometryEquals(pages(body, css, resource = null).pages, actual.pages)
        val page = actual.pages.single()
        val frames = page.galleries.single().frames
        assertEquals(3, frames.size)
        assertEquals(listOf("说明帧甲", "帧乙帧丙", "帧丁帧戊"), frames.map { frame -> frame.pages.single().sourceText })
        assertReuse(actual)
        assertSame(actual.bitmap, page.backgrounds.single { it.image != null }.image?.bitmap)
        for (frame in frames) {
            val framePage = frame.pages.single()
            assertEquals(2, framePage.borders.count { it.borderImage != null })
            val pixels = paint(framePage)
            for (border in framePage.borders.filter { it.borderImage != null }) assertFramePixels(pixels, border)
        }
        assertEquals(listOf(8f, 138f), frames.last().pages.single().lines.map { it.rect.left })
        assertEquals("前说明帧甲帧乙帧丙帧丁帧戊", page.sourceText)
    }

    @Test
    fun `真实多栏完整段落画边图而跨列跨页续片保留冻结slice且不能回退单栏`() {
        val rows = (0 until 12).map { "栏$it" }
        val body = "<div class='columns'><p>${rows.joinToString("<br/>")}</p></div>"
        for (mode in listOf("", "box-decoration-break:clone;", "box-decoration-break:slice;")) {
            val css = ".columns{column-count:2;column-gap:20px}.columns p{$borderCss$mode}"
            val completeBody = "<div class='columns'><p><span>完整甲</span></p><p>完整乙</p></div>"
            val complete = pages(completeBody, css, height = 96)
            val missing = pages(completeBody, css, resource = null, height = 96)
            val completeReference = borderlessColumns(completeBody, css, width = 208, height = 96)
            assertGeometryEquals(missing.pages, complete.pages)
            assertReuse(complete)
            assertEquals(1, complete.pages.size)
            assertMulticolFragments(complete.pages, completeReference, complete = true)
            assertMulticolMissing(missing)
            assertEquals("完整甲完整乙", complete.pages.single().sourceText)
            val actual = pages(body, css, height = 96)
            val reference = borderlessColumns(body, css, width = 208, height = 96)
            val naturalLines = reference.flatMap { it.lines }
            val firstColumn = naturalLines.runningFold(8f) { total, line -> total + line.rect.height }
                .drop(1).takeWhile { it <= 96f }.size
            val secondColumn = naturalLines.drop(firstColumn).runningFold(0f) { total, line -> total + line.rect.height }
                .drop(1).takeWhile { it <= 96f }.size
            val firstPage = firstColumn + secondColumn
            assertGeometryEquals(pages(body, css, resource = null, height = 96).pages, actual.pages)
            assertEquals(2, actual.pages.size)
            assertEquals(listOf(firstPage, naturalLines.size - firstPage), actual.pages.map { it.lines.size })
            assertReuse(actual)
            assertMulticolFragments(actual.pages, reference, complete = false)
            assertEquals(rows.joinToString("\n"), actual.pages.joinToString("") { it.sourceText })
            assertEquals(1, actual.pages.sumOf { page -> page.borders.count { it.starts } })
            assertEquals(1, actual.pages.sumOf { page -> page.borders.count { it.ends } })
        }
    }

    @Test
    fun 普通边框跟随两栏且保留实线像素() {
        val body = "<div class='columns'><p>甲</p><p>乙</p></div>"
        val css = ".columns{column-count:2;column-gap:20px}.columns p{border:8px solid red}"
        val page = pages(body, css).pages.single()
        assertEquals("甲乙", page.sourceText)
        assertEquals(listOf(8f, 138f), page.lines.map { it.rect.left })
        assertTrue(page.borders.all { it.borderImage == null })
        assertPlainRedBorderPixels(page)
    }

    @Test
    fun `带padding尺寸约束或复杂后代的边图仍回退原单栏`() {
        val body = "<div class='columns'><p>甲</p><p>乙</p></div>"
        val columns = ".columns{column-count:2;column-gap:20px}"
        val unsupported = listOf("${borderCss}padding:4px;", "${borderCss}width:80px;",
            "${borderCss}height:40px;", "${borderCss}background-color:#00ffff;", "${borderCss}min-width:80px;",
            "${borderCss}break-inside:avoid;", "${borderCss}display:inline-block;", "${borderCss}position:absolute;")
        for (style in unsupported) {
            val page = pages(body, "$columns.columns p{$style}").pages.single()
            assertEquals(1, page.lines.map { it.rect.left }.distinct().size, style)
            assertEquals("甲乙", page.sourceText)
        }
        val nested = "<div class='columns'><div class='frame'><div>甲</div><div>乙</div></div></div>"
        val empty = "<div class='columns'><div class='frame'> </div><p>甲</p></div>"
        val cell = "<div class='columns'><div class='frame'><span style='display:table-cell'>甲</span></div></div>"
        for ((content, source) in listOf(nested to "甲乙", empty to "甲", cell to "甲")) {
            val actual = pages(content, "$columns.frame{$borderCss}")
            assertEquals(source, actual.pages.single().sourceText)
            assertEquals(1, actual.pages.single().lines.map { it.rect.left }.distinct().size)
            assertEquals(1, actual.pages.single().borders.count { it.borderImage != null })
            assertReuse(actual)
        }
    }

    @Test
    fun `多栏容器自身的padding和边宽只由外盒消费一次且不重复画边图`() {
        val text = (0 until 4).joinToString("<br/>") { "栏$it" }
        val body = "<div class='columns'>$text</div><p>尾</p>"
        for (padding in listOf(0, 4)) {
            val css = ".columns{column-count:2;column-gap:20px;padding:${padding}px;$borderCss}"
            val actual = pages(body, css)
            val reference = borderlessColumns(body, css, width = 224 - padding * 2).single()
            assertGeometryEquals(pages(body, css, resource = null).pages, actual.pages)
            assertReuse(actual)
            val page = actual.pages.single()
            val lines = page.lines.dropLast(1)
            val referenceLines = reference.lines.dropLast(1)
            val inset = 8f + padding
            assertLineSourcesEquals(referenceLines, lines)
            assertEquals(listOf(8f + padding, 8f + padding, 130f, 130f), lines.map { it.rect.left })
            assertEquals(referenceLines.map { inset + it.rect.top }, lines.map { it.rect.top })
            assertTrue(lines.all { it.textLayout.layoutInput.constraints.maxWidth == 102 - padding })
            val border = page.borders.single { it.borderImage != null }
            assertEquals(0f, border.rect.left)
            assertEquals(0f, border.rect.top)
            assertEquals(240f, border.rect.width)
            assertEquals(inset + referenceLines.maxOf { it.rect.bottom } + inset, border.rect.height)
            assertEquals(border.rect.bottom, page.lines.last().rect.top)
            assertFramePixels(paint(page), border)
            assertEquals((0 until 4).joinToString("\n") { "栏$it" } + "尾", page.sourceText)
        }
    }

    @Test
    fun `多栏子段落的none及hidden侧边不扣宽且上下有效边宽只占一次`() {
        val body = "<div class='columns'><p>甲</p><p>乙</p></div><p>尾</p>"
        val css = ".columns{column-count:2;column-gap:20px}.columns p{$borderCss" +
            "border-left-style:none;border-right-style:hidden;}"
        val actual = pages(body, css)
        val referenceLines = borderlessColumns(body, css, width = 240).single().lines.dropLast(1)
        assertGeometryEquals(pages(body, css, resource = null).pages, actual.pages)
        assertReuse(actual)
        val page = actual.pages.single()
        assertLineSourcesEquals(referenceLines, page.lines.dropLast(1))
        assertEquals(listOf(0f, 130f), page.lines.dropLast(1).map { it.rect.left })
        assertEquals(listOf(8f, 8f), page.lines.dropLast(1).map { it.rect.top })
        assertTrue(page.lines.dropLast(1).all { it.textLayout.layoutInput.constraints.maxWidth == 110 })
        val expectedHeights = referenceLines.map { 8f + it.rect.height + 8f }
        assertEquals(expectedHeights.max(), page.lines.last().rect.top)
        val borders = page.borders.filter { it.borderImage != null }
        assertEquals(2, borders.size)
        val pixels = paint(page)
        for ((index, border) in borders.withIndex()) {
            assertEquals(0f, border.sides.horizontal)
            assertEquals(0f, border.rect.top)
            assertEquals(expectedHeights[index], border.rect.height)
            assertEquals(8f + referenceLines[index].rect.bottom, page.lines[index].rect.bottom)
            assertFramePixels(pixels, border)
        }
        assertEquals("甲乙尾", page.sourceText)
    }

    @Test
    fun `包裹表格的普通容器跨页默认及显式clone闭合而slice不绘制或回退`() {
        val body = "<div class='outer'><table>" +
            (0 until 6).joinToString("") { "<tr><td>行$it</td></tr>" } + "</table></div>"
        for (mode in listOf("", "box-decoration-break:clone;", "box-decoration-break:slice;")) {
            val css = ".outer{$borderCss$mode}table{width:100%}td{height:40px}"
            val actual = pages(body, css, height = 112)
            assertGeometryEquals(pages(body, css, borderImages = false, height = 112).pages, actual.pages)
            assertTrue(actual.pages.size > 1)
            assertReuse(actual)
            for (page in actual.pages) {
                val border = page.borders.single { it.borderImage != null }
                assertEquals(!mode.contains("slice"), border.clone)
                assertFalse(border.starts && border.ends)
                val pixels = paint(page)
                if (mode.contains("slice")) assertCornerColor(pixels, border, Color.White)
                else assertFramePixels(pixels, border)
            }
            assertEquals((0 until 6).joinToString("") { "行$it" }, actual.pages.joinToString("") { it.sourceText })
        }
    }

    private fun assertMulticolFragments(pages: List<ReaderPage>, reference: List<ReaderPage>, complete: Boolean) {
        val naturalLines = reference.flatMap { it.lines }
        assertLineSourcesEquals(naturalLines, pages.flatMap { it.lines })
        for (page in pages) {
            assertEquals(page.lines.first().firstOffset to page.lines.last().endOffset, page.firstOffset to page.endOffset)
            assertEquals(page.lines.first().firstCfi to page.lines.last().endCfi, page.firstCfi to page.endCfi)
            assertEquals(listOf(8f, 138f), page.lines.map { it.rect.left }.distinct().sorted())
            assertTrue(page.lines.all { it.textLayout.layoutInput.constraints.maxWidth == 94 })
            val borders = page.borders.filter { it.borderImage != null }
            assertEquals(2, borders.size)
            assertTrue(borders[0].rect.right < borders[1].rect.left)
            val pixels = paint(page)
            for (border in borders) {
                assertEquals(complete, border.starts && border.ends)
                assertFalse(border.clone)
                assertEquals(110f, border.rect.width)
                assertEquals(0f, border.rect.top)
                val contentTop = if (border.starts) 8f else 0f
                var bottom = contentTop
                val lines = page.lines.filter { it.rect.left == border.rect.left + 8f }
                assertTrue(lines.isNotEmpty())
                if (!complete) {
                    assertEquals(lines.first().firstOffset == naturalLines.first().firstOffset, border.starts)
                    assertEquals(lines.last().endOffset == naturalLines.last().endOffset, border.ends)
                }
                for (line in lines) {
                    val original = naturalLines.single { it.firstOffset == line.firstOffset }
                    assertEquals(bottom, line.rect.top)
                    bottom += original.rect.height
                    assertEquals(bottom, line.rect.bottom)
                }
                // 行坐标保留逐行 Float 累加；边框高度由独立自然行盒一次 Double 求和。
                val contentHeight = lines.sumOf { line ->
                    naturalLines.single { it.firstOffset == line.firstOffset }.rect.height.toDouble()
                }.toFloat()
                assertEquals(contentTop + contentHeight + (if (border.ends) 8f else 0f), border.rect.bottom)
                if (complete) assertFramePixels(pixels, border)
                else assertCornerColor(pixels, border, Color.White)
            }
        }
    }

    /** 同一 DOM、字体和列内容宽，仅走原有无边框多栏路径提供独立自然行盒。 */
    private fun borderlessColumns(body: String, css: String, width: Int, height: Int = 320): List<ReaderPage> {
        val result = pages(body, css + ".columns{width:${width}px;padding:0;border:0;border-image:none;}" +
            ".columns p{border:0;border-image:none;}", height = height).pages
        assertTrue(result.all { it.borders.isEmpty() })
        return result
    }

    private fun assertLineSourcesEquals(expected: List<ReaderLine>, actual: List<ReaderLine>) {
        assertEquals(expected.size, actual.size)
        for ((before, after) in expected.zip(actual)) {
            assertEquals(before.firstOffset to before.endOffset, after.firstOffset to after.endOffset)
            assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi)
            assertEquals(before.hardBreak, after.hardBreak)
            assertEquals(before.sourceRuns, after.sourceRuns)
            assertEquals(before.sourceMarkers, after.sourceMarkers)
        }
    }

    private fun assertPlainRedBorderPixels(page: ReaderPage) {
        assertEquals(2, page.borders.size)
        assertEquals(listOf(0f, 130f), page.borders.map { it.rect.left })
        val border = page.borders.first()
        val rect = border.rect
        assertEquals(0f, rect.left)
        assertEquals(0f, rect.top)
        assertEquals(110f, rect.right)
        assertEquals(8f, page.lines.first().rect.left)
        assertEquals(8f, page.lines.first().rect.top)
        val sides = listOf(border.sides.top, border.sides.right, border.sides.bottom, border.sides.left)
        assertEquals(List(4) { 8f }, sides.map { it.effectiveWidth })
        assertEquals(List(4) { Color.Red.toArgb() }, sides.map { it.color?.toInt() })
        val pixels = paint(page)
        // 对角拼缝受两侧 clipPath 抗锯齿影响；四条直边中心仍必须是作者原色。
        val centers = listOf(rect.center.x to rect.top + 4f, rect.right - 4f to rect.center.y,
            rect.center.x to rect.bottom - 4f, rect.left + 4f to rect.center.y)
        for ((x, y) in centers) assertEquals(Color.Red.toArgb(), pixels.getRGB(x.toInt(), y.toInt()))
        assertEquals(Color.White.toArgb(), pixels.getRGB(rect.center.x.toInt(), rect.center.y.toInt()))
    }

    private fun assertMulticolMissing(result: Pagination) {
        assertNull(result.bitmap)
        assertEquals(listOf("frame.png"), result.lookups)
        val page = result.pages.single()
        val borders = page.borders.filter { it.borderImage != null }
        assertEquals(2, borders.size)
        val pixels = paint(page)
        for (border in borders) {
            assertNull(border.borderImage?.bitmap)
            assertCornerColor(pixels, border, Color.White)
        }
    }

    private data class Pagination(
        val pages: List<ReaderPage>,
        val bitmap: ImageBitmap?,
        val lookups: List<String>,
    )

    private fun pages(
        body: String,
        css: String,
        resource: ByteArray? = frameBytes,
        height: Int = 320,
        borderImages: Boolean = true,
    ): Pagination {
        val baseCss = "html,body,p,div,table,caption,tr,td,th{margin:0;padding:0;}" +
            "body{font-size:18px;line-height:24px;color:transparent}" +
            "table{width:240px;border-spacing:0;table-layout:fixed}"
        val declarations = if (borderImages) css else css.replace(Regex("border-image:[^;]*;"), "")
        val entries = progressBookEntries(listOf(body), baseCss + declarations).toMutableMap()
        if (resource != null) entries["OPS/frame.png"] = resource
        val lookups = mutableListOf<String>()
        var bitmap: ImageBitmap? = null
        var result = emptyList<ReaderPage>()
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            result = paginateChapter(chapter, styleChapter(chapter), 240, height, measurer,
                trimTextEdges = false, imageFor = { path ->
                    lookups += path
                    book.readResource(path)?.let { bytes ->
                        runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()
                    }.also { bitmap = it }
                })
            assertCfis(chapter, result)
        }
        return Pagination(result, bitmap, lookups)
    }

    private fun assertCfis(chapter: EpubChapter, pages: List<ReaderPage>) {
        val cfi = ChapterCfiIndex(chapter)
        for (page in allPages(pages)) {
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
            assertEquals(page.sourceText.length, page.endOffset - page.firstOffset)
            for (line in page.lines + page.tableLines) {
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
            assertTrue(page.images.isEmpty())
        }
    }

    private fun assertGeometryEquals(expected: List<ReaderPage>, actual: List<ReaderPage>) {
        assertEquals(expected.size, actual.size)
        for ((before, after) in expected.zip(actual)) {
            assertEquals(before.sourceText, after.sourceText)
            assertEquals(before.firstOffset to before.endOffset, after.firstOffset to after.endOffset)
            assertEquals(before.firstCfi to before.endCfi, after.firstCfi to after.endCfi)
            assertEquals(lineGeometry(before), lineGeometry(after))
            assertEquals(before.textSlices.map { Triple(it.top, it.bottom, it.origin) },
                after.textSlices.map { Triple(it.top, it.bottom, it.origin) })
            assertEquals(before.galleries.map { it.rect }, after.galleries.map { it.rect })
            val oldFrames = before.galleries.flatMap { it.frames }
            val newFrames = after.galleries.flatMap { it.frames }
            assertEquals(oldFrames.size, newFrames.size)
            for ((old, new) in oldFrames.zip(newFrames)) {
                assertEquals(old.pageTops, new.pageTops)
                assertEquals(old.usedHeight, new.usedHeight)
                assertGeometryEquals(old.pages, new.pages)
            }
        }
    }

    private fun lineGeometry(page: ReaderPage): List<List<Any>> =
        (page.lines + page.tableLines).map { line ->
            listOf(line.rect, line.layoutOrigin, line.baseline, line.firstOffset, line.endOffset,
                line.firstCfi.orEmpty(), line.endCfi.orEmpty(), line.hardBreak, line.sourceRuns, line.sourceMarkers)
        }

    private fun allPages(pages: List<ReaderPage>): List<ReaderPage> =
        pages + pages.flatMap { page -> page.galleries.flatMap { gallery ->
            gallery.frames.flatMap { frame -> allPages(frame.pages) }
        } }

    private fun assertReuse(result: Pagination) {
        val bitmap = assertNotNull(result.bitmap)
        assertEquals(listOf("OPS/frame.png"), result.lookups)
        val borders = allPages(result.pages).flatMap { it.borders }.filter { it.borderImage != null }
        assertTrue(borders.isNotEmpty())
        for (border in borders) assertSame(bitmap, border.borderImage?.bitmap)
    }

    private fun assertFramePixels(pixels: BufferedImage, border: ReaderBorder, center: Color = Color.White) {
        val rect = border.rect
        assertEquals(Color.Red.toArgb(), pixels.getRGB((rect.left + 2f).toInt(), (rect.top + 2f).toInt()))
        assertEquals(Color.Green.toArgb(), pixels.getRGB((rect.right - 3f).toInt(), (rect.top + 2f).toInt()))
        assertEquals(Color.Blue.toArgb(), pixels.getRGB((rect.left + 2f).toInt(), (rect.bottom - 3f).toInt()))
        assertEquals(Color.Yellow.toArgb(), pixels.getRGB((rect.right - 3f).toInt(), (rect.bottom - 3f).toInt()))
        assertEquals(center.toArgb(), pixels.getRGB(rect.center.x.toInt(), rect.center.y.toInt()))
    }

    private fun assertCornerColor(pixels: BufferedImage, border: ReaderBorder, color: Color) {
        val rect = border.rect
        for (x in listOf(rect.left + 2f, rect.right - 3f)) {
            for (y in listOf(rect.top + 2f, rect.bottom - 3f)) {
                assertEquals(color.toArgb(), pixels.getRGB(x.toInt(), y.toInt()))
            }
        }
    }

    private fun framePng(): ByteArray {
        val image = BufferedImage(40, 40, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 40) for (x in 0 until 40) {
            val color = when {
                x in 10 until 30 && y in 10 until 30 -> Color.Magenta
                y < 20 && x < 20 -> Color.Red
                y < 20 -> Color.Green
                x < 20 -> Color.Blue
                else -> Color.Yellow
            }
            image.setRGB(x, y, color.toArgb())
        }
        return ByteArrayOutputStream().use { output ->
            assertTrue(ImageIO.write(image, "png", output))
            output.toByteArray()
        }
    }

    private fun paint(page: ReaderPage): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth, page.viewportHeight).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth.toFloat(), page.viewportHeight.toFloat())) {
                drawRect(Color.White)
                drawReaderPage(page)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                    ImageIO.read(ByteArrayInputStream(it.bytes))
                }
            }
        }
}
