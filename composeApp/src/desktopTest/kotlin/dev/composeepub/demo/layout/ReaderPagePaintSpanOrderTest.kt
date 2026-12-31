package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.CaptureFonts
import dev.composeepub.demo.capture.captureProjectedChapter
import dev.composeepub.demo.capture.paginateCaptureChapter
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.drawPaperPage
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.security.MessageDigest
import java.util.Locale
import javax.imageio.ImageIO
import okio.Path.Companion.toPath
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 从正式 ZIP 到原生字芯，覆盖晚启动字重、字号和恢复普通正文的绘制颜色。 */
class ReaderPagePaintSpanOrderTest {
    private val white = ReaderPaintPalette(Color.White, Color.Black)
    private val night = ReaderPaintPalette(Color.Black, Color(0xFFBABDB7))
    private val brown = Color(0xFF24211E)
    private val nightText = Color(0xFFE6E6E6)
    private val mixed = "<p id='mixed'>A<strong>Log</strong> · <span class='large'>North Pier</span> Tail</p>"

    @Test
    fun `相对字号与等值像素字号的粗体标题在三倍纸面上逐像素一致`() {
        fun title(size: String): IntArray {
            lateinit var pixels: IntArray
            val css = "body{font-size:18px}h1{font-size:$size;font-weight:700;text-align:center;margin:0}"
            withFixture("<h1>注释结构总测</h1>", css) { _, page ->
                val paint = prepareReaderPagePaint(page, white)
                val image = raster(page, paint) { drawPaperPage(page, 0f, Offset.Zero, paint) }
                pixels = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            }
            return pixels
        }
        val reference = title("24.3px")
        assertTrue(reference.any { it == Color.Black.toArgb() })
        assertTrue(reference.contentEquals(title("1.35em")))
    }

    @Test
    fun `CJK纯字距边界色彩映射保留作者色透明与布局`() {
        val body = "<p id='gap'>${"甲乙丙丁戊己庚辛壬癸".repeat(3)}" +
            "<span style='color:#225950'>作者色</span><span style='color:transparent'>透明字</span>" +
            "${"甲乙丙丁戊己庚辛壬癸".repeat(3)}</p>"
        withFixture(body, "p{text-align:justify;font-size:29px}") { _, page ->
            for (palette in listOf(white.copy(text = Color(0xFF333333)), night)) {
                val paint = prepareReaderPagePaint(page, palette)
                var sharedColor = false
                for (slice in page.textSlices) {
                    val result = paint.layoutFor(slice.layout)
                    assertGeometry(slice.layout, result)
                    val original = slice.layout.layoutInput.text
                    val painted = result.layoutInput.text
                    assertEquals(original.getStringAnnotations(ReaderPaintAnnotation, 0, original.length),
                        painted.getStringAnnotations(ReaderPaintAnnotation, 0, painted.length))
                    assertEquals(original.spanStyles, painted.spanStyles.take(original.spanStyles.size))
                    val gaps = original.spanStyles.filter { it.item.fontFeatureSettings == CjkGapFontFeatureSettings }
                    val added = painted.spanStyles.drop(original.spanStyles.size)
                    if (added.any { color -> gaps.any { color.start < it.end && it.end < color.end } }) {
                        sharedColor = true
                    }
                }
                assertTrue(sharedColor, "相邻字距应共用配色跨度")
                val image = raster(page, paint)
                assertToken(page, image, "作者色", Color(0xFF225950))
                assertBlank(page, image, "透明字", palette.background)
            }
        }
    }

    @Test
    fun `普通与上标链接在同一原文位置实绘下划线并保留命中`() {
        val body = "<p id='target'>正文<a href='#target'>HHHH</a></p>" +
            "<p>正文<sup><a href='#target'>TTTT</a></sup></p>"
        val tokens = listOf("HHHH", "TTTT")
        data class Sample(val bounds: List<Rect>, val hits: List<String>, val image: BufferedImage)
        fun sample(decoration: String): Sample {
            lateinit var result: Sample
            withFixture(body, "a{color:#8b3f27;text-decoration:$decoration}") { chapter, page ->
                val index = ChapterCfiIndex(chapter)
                val bounds = mutableListOf<Rect>()
                val hits = tokens.map { token ->
                    val local = page.sourceText.indexOf(token)
                    assertTrue(local >= 0, token)
                    val start = page.firstOffset + local
                    val glyphs = page.boundsForRange(start, start + token.length)
                    assertEquals(token.length, glyphs.size)
                    bounds += Rect(glyphs.first().left, glyphs.minOf { it.top }, glyphs.last().right, glyphs.maxOf { it.bottom })
                    val hit = assertNotNull(page.hitTest(glyphs[1].center, index))
                    assertEquals(start + 1, hit.offset)
                    assertNotNull(hit.cfi).also { assertEquals(hit.point, index.resolve(it)) }
                }
                val paint = prepareReaderPagePaint(page, white)
                result = Sample(bounds, hits, raster(page, paint) { drawPaperPage(page, 0f, Offset.Zero, paint) })
            }
            return result
        }
        val plain = sample("none")
        val lined = sample("underline")
        assertEquals(plain.hits, lined.hits)
        assertEquals(plain.bounds, lined.bounds)
        plain.bounds.forEachIndexed { i, rect ->
            assertUnderlinePixels(tokens[i], rect, plain.image, lined.image)
        }
    }

    private fun assertUnderlinePixels(token: String, rect: Rect, plain: BufferedImage, lined: BufferedImage) {
        val columns = ceil(rect.left * 3).toInt() until floor(rect.right * 3).toInt()
        val rows = floor(rect.top * 3).toInt() until ceil(rect.bottom * 3).toInt()
        // 从无装饰图的真实字芯下沿找线。两种字号和基线各自取样。
        val bottom = assertNotNull(rows.lastOrNull { y -> columns.any { x ->
            plain.getRGB(x, y) == 0xFF8B3F27.toInt()
        } }, token)
        val limit = minOf(plain.height - 1, bottom + ceil(rect.height).toInt())
        assertTrue((bottom - 1..limit).any { y -> columns.count { x ->
            plain.getRGB(x, y) == Color.White.toArgb() && lined.getRGB(x, y) != Color.White.toArgb()
        } >= columns.count() * .65 }, "${token} 的字芯下沿缺少连续下划线")
    }

    @Test
    fun `缩小编号按正文行高落下划线且独占续行的链接保留来源命中`() = withFonts { _, fonts ->
        val input = File(checkNotNull(System.getenv("COMPOSE_EPUB_FOOTNOTE_INPUT")))
        val book = EpubBook.open(input.absolutePath.toPath())
        try {
            withPages(book, fonts, IntSize(358, 812), CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f)) { chapter, pages ->
                val first = pages.single { "[03]" in it.sourceText }
                val paint = prepareReaderPagePaint(first, white)
                val slice = first.textSlices.single { "[03]" in it.layout.layoutInput.text.text }
                val line = first.lines.single { it.textLayout === slice.layout }
                val marker = assertNotNull(paint.underlines[slice.layout]).single()
                val rect = marker.rect.translate(slice.origin + Offset(0f, slice.paintShiftY))
                // 样书宋体下划线距基线为八分之一 em。正文行高 28.8 取整后有 0.2 的绘制补偿。
                assertEquals(line.baseline + .2f + 18f * .83f / 8f, rect.center.y, .001f)
                assertEquals(line.rect.right, rect.right, .001f)
                val image = raster(first, paint)
                assertEquals(marker.color.toArgb(), image.getRGB((rect.center.x * 3).toInt(), (rect.center.y * 3).toInt()))
                val next = pages.single { "〔22〕" in it.sourceText }
                val start = next.firstOffset + next.sourceText.indexOf("〔22〕")
                val wrapped = next.lines.single { it.firstOffset == start }
                val local = next.textSlices.single { it.layout.layoutInput.text.text == "〔22〕" }
                assertEquals(wrapped.rect.width, local.layout.getLineRight(0), .01f)
                assertEquals(wrapped.baseline, local.origin.y + local.layout.firstBaseline, .001f)
                val index = ChapterCfiIndex(chapter)
                val box = next.boundsForRange(start + 1, start + 2).single()
                val hit = assertNotNull(next.hitTest(box.center, index))
                assertEquals(start + 1, hit.offset)
                assertNotNull(index.resolve(assertNotNull(hit.cfi)))
            }
        } finally { book.close() }
    }

    @Test
    fun `白纸下划线的端点和字形交叠处与冻结脚注图同色`() = withFonts { _, fonts ->
        val input = File(checkNotNull(System.getenv("COMPOSE_EPUB_FOOTNOTE_INPUT")))
        val book = EpubBook.open(input.absolutePath.toPath())
        try {
            val style = CssReaderStyle(fontSize = 16f, lineHeightMultiplier = 1.6f)
            withPages(book, fonts, IntSize(320, 480), style) { _, pages ->
                val page = pages.first()
                val paint = prepareReaderPagePaint(page, white)
                val image = raster(page, paint) { drawPaperPage(page, 0f, Offset.Zero, paint) }
                // 冻结 default 首图含每侧 16px 页边距，三倍内容画布需去除 48 个设备像素。
                fun pixel(x: Int, y: Int) = image.getRGB(x - 48, y - 48)
                assertEquals(0xFFDBC3BB.toInt(), pixel(105, 605))
                for (x in 106..851) assertEquals(0xFFA26450.toInt(), pixel(x, 605), "列 $x")
                assertEquals(0xFFC29A8D.toInt(), pixel(852, 605))
                // [03] 底部与下划线相交，白纸和字形需先合成并按半精度取整。
                assertEquals(0xFFA0614E.toInt(), pixel(635, 1123))
                assertEquals(0xFFA36652.toInt(), pixel(636, 1123))
                assertEquals(0xFFA66B58.toInt(), pixel(637, 1123))
                assertEquals(0xFFC49E92.toInt(), pixel(692, 1125))
            }
        } finally { book.close() }
    }

    @Test
    fun `白纸脚注端点在最近边切换时保留相邻像素的色阶`() = withFonts { _, fonts ->
        val input = File(checkNotNull(System.getenv("COMPOSE_EPUB_FOOTNOTE_INPUT")))
        val book = EpubBook.open(input.absolutePath.toPath())
        fun paper(page: ReaderPage): BufferedImage {
            val paint = prepareReaderPagePaint(page, white)
            return raster(page, paint) { drawPaperPage(page, 0f, Offset.Zero, paint) }
        }
        // 坐标与颜色来自冻结图，三倍内容画布不含每侧 16px 页边距。
        fun BufferedImage.column(x: Int, rows: IntRange, argb: Long) {
            for (y in rows) assertEquals(argb.toInt(), getRGB(x - 48, y - 48), "($x, $y)")
        }
        try {
            val landscape = CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.6f)
            withPages(book, fonts, IntSize(600, 360), landscape) { _, pages ->
                val second = paper(pages[1])
                second.column(821, 529..530, 0xFFE5D5CF)
                second.column(821, 531..531, 0xFFE6D5CF)
                second.column(810, 658..659, 0xFFF0E7E4)
                second.column(724, 1039..1041, 0xFFA1634F)
                val fifth = paper(pages[4])
                fifth.column(1354, 385..386, 0xFFA0624E)
                fifth.column(985, 512..514, 0xFFEEE2DE)
            }
            val snapshot = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f)
            withPages(book, fonts, IntSize(358, 812), snapshot) { _, pages ->
                paper(pages.first()).column(105, 760..760, 0xFFDCC5BD)
            }
        } finally { book.close() }
    }

    @Test
    fun `脚注链接按纸面透明度合成且透明预览不丢字`() {
        val body = "<p><a href='#note'>〔01〕脚注</a></p>"
        withFixture(body, "a{color:#8b3f27;text-decoration:underline}") { _, page ->
            val slice = page.textSlices.single()
            for (palette in listOf(white, ReaderPaintPalette(Color.Transparent, Color.Black))) {
                val paint = prepareReaderPagePaint(page, palette)
                val reference: DrawScope.() -> Unit = {
                    val origin = slice.origin + Offset(0f, slice.paintShiftY)
                    val glyphs = paint.layoutFor(slice.layout)
                    drawText(glyphs, topLeft = origin)
                    // 本用例的 32px 宋体，线中心距基线 4px，厚度 1.6px。
                    val y = slice.layout.firstBaseline + 4f
                    val rect = Rect(0f, y - .8f, slice.layout.getLineRight(0), y + .8f)
                    drawReaderDecoration(rect.translate(origin), Color(0xFF8B3F27), BlendMode.SrcOver)
                }
                val actual = raster(page, paint) { drawPaperPage(page, 0f, Offset.Zero, paint) }
                val w = actual.width
                val h = actual.height
                val expected = if (palette == white) whiteReference(page, reference)
                    else raster(page, paint, reference).getRGB(0, 0, w, h, null, 0, w)
                val result = actual.getRGB(0, 0, w, h, null, 0, w)
                assertTrue(expected.contentEquals(result), "纸色 ${palette.background}")
                assertTrue(colorCount(page, actual, "脚注", Color(0xFF8B3F27)) > 0)
            }
        }
    }

    // 独立按处理器的二进制指数和偶数舍入计算白纸合成，不调用正式图层或着色器。
    private fun whiteReference(page: ReaderPage, draw: DrawScope.() -> Unit): IntArray {
        val w = page.viewportWidth * 3
        val h = page.viewportHeight * 3
        val info = ImageInfo(w, h, ColorType.RGBA_F16, ColorAlphaType.PREMUL)
        val bytes = Surface.makeRaster(info).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(w.toFloat(), h.toFloat())) {
                scale(3f, pivot = Offset.Zero, block = draw)
            }
            Bitmap().use { bitmap ->
                check(bitmap.allocPixels(info))
                surface.makeImageSnapshot().use { check(it.readPixels(bitmap)) }
                checkNotNull(bitmap.readPixels())
            }
        }
        val pixels = ByteBuffer.wrap(bytes).order(ByteOrder.nativeOrder()).asShortBuffer()
        return IntArray(w * h) { i ->
            val alpha = pixels.halfAt(4 * i + 3)
            if (alpha == 0f) return@IntArray -1
            var argb = 255
            for (channel in 0..2) {
                val ink = pixels.halfAt(4 * i + channel)
                val xr = kotlin.math.round(half(ink + half(1f - alpha)) * 510f)
                val value = kotlin.math.round(xr * (1f / 510f) * 65535f).toInt()
                argb = (argb shl 8) or ((value + 128) / 257)
            }
            argb
        }
    }

    // 预乘颜色只用到非负、有限的半精度值。
    private fun ShortBuffer.halfAt(i: Int): Float {
        val bits = get(i).toInt()
        val exponent = bits ushr 10
        val fraction = bits and 1023
        return if (exponent == 0) Math.scalb(fraction.toFloat(), -24)
            else Math.scalb((1024 + fraction).toFloat(), exponent - 25)
    }

    private fun half(v: Float): Float {
        val unit = Math.scalb(1.0, maxOf(-14, Math.getExponent(v)) - 10)
        return (Math.rint(v / unit) * unit).toFloat()
    }

    @Test
    fun 长文字标记按字宽落在侧边框外或首行预留区内() {
        val css = "ul{margin:0;padding-left:132px}li{font-size:18px;list-style-type:'XXXVIII.';" +
            "border-left:4px solid red;padding-left:16px}.inside{list-style-position:inside}"
        withFixture("<ul><li>甲</li><li class='inside'>乙</li></ul>", css) { _, page ->
            assertEquals("甲乙", page.sourceText)
            for ((i, line) in page.lines.withIndex()) {
                val marker = assertNotNull(line.listMarker)
                val image = raster(page) { drawReaderListMarker(line, marker, white, false) }
                val right = (image.width - 1 downTo 0).first { x ->
                    (0 until image.height).any { y -> image.getRGB(x, y) != Color.White.toArgb() }
                } / 3f
                val edge = if (i == 0) 132f else line.rect.left
                assertTrue(edge - right in 5f..11f, "第 ${i + 1} 项标记右沿 $right，边界 $edge")
            }
        }
    }

    @Test
    fun `实心列表标记使用回退字体的实际基线和行带裁剪`() {
        val css = "ul{margin:0;padding-left:40px}li{font-family:serif;font-size:18px;line-height:1.6;list-style-type:disc}"
        withFixture("<p>A</p><ul><li>甲</li></ul>", css) { _, page ->
            val line = page.lines.single { it.listMarker != null }
            val marker = assertNotNull(line.listMarker)
            val expected = raster(page) {
                // 同款 Flutter 字体探针测得项目符号行高 29，字母基线 22.248016。
                val baseline = line.rect.top + (line.rect.height - 29f) / 2 + 22.248016f
                clipRect(top = line.rect.top, bottom = line.rect.bottom) {
                    drawOval(Color.Black, Offset(line.rect.left - 20f, baseline - 18f * .43f - 3.6f), Size(7.2f, 7.2f))
                }
            }
            val actual = raster(page) { drawReaderListMarker(line, marker, white, false) }
            fun pixels(image: BufferedImage) = image.getRGB(0, 0, image.width, image.height, null, 0, image.width)
            assertTrue(pixels(expected).contentEquals(pixels(actual)))
        }
    }

    @Test
    fun `单元格底色只铺一次且保留格内行内背景`() {
        withFixture("<table><tr><td>甲<span>乙</span></td></tr></table>",
            "td{background:#e8eef3}span{background:#fff088}") { _, page ->
            assertEquals(Color(0xFFE8EEF3), page.backgrounds.single { it.tableCell }.color)
            val text = page.tableLines.single().textLayout.layoutInput.text
            val backgrounds = text.spanStyles.filter { it.item.background != Color.Unspecified }
            assertEquals(listOf("乙"), backgrounds.map { text.text.substring(it.start, it.end) })
            assertEquals(Color(0xFFFFF088), backgrounds.single().item.background)
        }
    }

    @Test
    fun `小数行高表格按单元格基线落笔并独立绘制四边`() {
        val css = "table{border-spacing:0;margin-left:12.2px}td{font-size:16px;line-height:1.7;padding:6.4px;border:1px solid #666}"
        withFixture("<table><tr><td>后山窑口</td></tr></table>", css) { _, page ->
            val line = page.tableLines.single()
            val rect = page.borders.single().rect
            val paint = prepareReaderPagePaint(page, white)
            val expected = raster(page, paint) {
                val gray = Color(0xFF666666)
                val dy = Offset(0f, .5f)
                val dx = Offset(.5f, 0f)
                // 原生四边仍独立绘制，表格切片末端另外裁去边缘覆盖。
                assertEquals(rect.bottom, page.borders.single().clipBottom)
                clipRect(bottom = rect.bottom) {
                    drawLine(gray, rect.topLeft + dy, rect.topRight + dy, 1f)
                    drawLine(gray, rect.bottomLeft - dy, rect.bottomRight - dy, 1f)
                    drawLine(gray, rect.topLeft + dx, rect.bottomLeft + dx, 1f)
                    drawLine(gray, rect.topRight - dx, rect.bottomRight - dx, 1f)
                }
                val layout = paint.layoutFor(line.textLayout)
                val y = line.rect.top + (line.baseline - line.rect.top).roundToInt() -
                    (layout.firstBaseline - layout.getCursorRect(0).top).roundToInt()
                drawText(layout, topLeft = Offset(line.layoutOrigin.x, y))
            }
            val actual = raster(page, paint)
            val w = expected.width
            val h = expected.height
            assertTrue(expected.getRGB(0, 0, w, h, null, 0, w).contentEquals(actual.getRGB(0, 0, w, h, null, 0, w)))
        }
    }

    @Test
    fun `浮动表格的分片裁剪随嵌套原点平移`() {
        val body = "<div style='float:left;width:200px;margin-top:14px'>" +
            "<table><tr><td>后山窑口</td></tr></table></div>"
        withFixture(body, "table{border-spacing:0}td{padding:6.4px;border:1px solid #666}") { _, page ->
            val border = page.borders.single { it.tableCell }
            assertEquals(border.rect.bottom, border.clipBottom)
            assertTrue(border.rect.top >= 14f)
        }
    }

    @Test
    fun `自带变换的表格保留冻结引擎跳过分片裁剪的行为`() {
        withFixture("<table><tr><td>后山窑口</td></tr></table>",
            "table{transform:translateY(2px)}td{border:1px solid #666}") { _, page ->
            assertEquals(null, page.borders.single().clipBottom)
        }
    }

    @Test
    fun `小数行高及多个字号以逐行字母基线绘制且不移动逻辑行框`() {
        val body = "<p>潮汐日志</p><p style='font-size:22px'>浮动内容</p>" + mixed
        withFixture(body, "p{font-size:18px;line-height:1.6}") { _, page ->
            assertEquals(3, page.lines.size)
            val paint = prepareReaderPagePaint(page, white)
            val expected = raster(page, paint) {
                for (line in page.lines) {
                    val layout = paint.layoutFor(line.textLayout)
                    assertEquals(1, layout.lineCount)
                    assertEquals(line.baseline, line.layoutOrigin.y + layout.firstBaseline, .001f)
                    // 独立按各行未裁边前的上沿落笔，直接绘制最终单行，不使用产品绘制带。
                    val top = line.rect.top - line.textTopTrim
                    val alphabetic = layout.firstBaseline - layout.getCursorRect(0).top
                    val y = top + (line.baseline - top).roundToInt() - alphabetic.roundToInt()
                    drawText(layout, topLeft = Offset(line.layoutOrigin.x, y))
                }
            }
            val actual = raster(page, paint)
            val w = expected.width
            val h = expected.height
            assertTrue(expected.getRGB(0, 0, w, h, null, 0, w).contentEquals(actual.getRGB(0, 0, w, h, null, 0, w)))
        }
    }

    @Test
    fun `正式混排逐token使用主题色且白暗白往返不改变来源几何命中`() = withFixture(mixed) { chapter, page ->
        val originals = page.textSlices.associate { it.layout to it.layout.layoutInput.text }
        val geometry = page.lines.map { it.rect to it.baseline }
        val index = ChapterCfiIndex(chapter)
        val offsets = listOf("Log", "North Pier", "Tail").map { page.firstOffset + page.sourceText.indexOf(it) }
        val hits = offsets.map { assertNotNull(page.hitTest(page.boundsForRange(it, it + 1).single().center, index)) }
        val raw = raster(page)
        for (token in listOf("Log", "North Pier", "Tail")) assertTrue(colorCount(page, raw, token, brown) > 0, token)

        val dayPaint = prepareReaderPagePaint(page, white)
        val day = raster(page, dayPaint)
        for (token in listOf("Log", "North Pier", "Tail")) assertToken(page, day, token, Color.Black)
        val nightPaint = prepareReaderPagePaint(page, night)
        val dark = raster(page, nightPaint)
        for (token in listOf("Log", "North Pier", "Tail")) assertToken(page, dark, token, nightText)
        assertTrue(day.getRGB(0, 0, day.width, day.height, null, 0, day.width).contentEquals(
            raster(page, prepareReaderPagePaint(page, white)).getRGB(0, 0, day.width, day.height, null, 0, day.width)))

        for ((layout, source) in originals) {
            val painted = dayPaint.layoutFor(layout)
            assertGeometry(layout, painted)
            assertGeometry(layout, nightPaint.layoutFor(layout))
            assertEquals(source, layout.layoutInput.text)
            assertEquals(source.spanStyles, painted.layoutInput.text.spanStyles.take(source.spanStyles.size))
            assertEquals(source.getStringAnnotations(ReaderPaintAnnotation, 0, source.length),
                painted.layoutInput.text.getStringAnnotations(ReaderPaintAnnotation, 0, source.length))
        }
        assertEquals(geometry, page.lines.map { it.rect to it.baseline })
        assertEquals(hits, offsets.map { page.hitTest(page.boundsForRange(it, it + 1).single().center, index) })
        hits.forEach { assertEquals(it.point, index.resolve(assertNotNull(it.cfi))) }
        assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
        assertNotNull(index.resolve(assertNotNull(page.endCfi)))
    }

    @Test
    fun `重叠first-letter显式红色不被宽默认来源覆盖`() =
        withFixture(mixed, "p::first-letter{color:red}") { _, page ->
            val text = page.textSlices.first().layout.layoutInput.text
            val sources = text.getStringAnnotations(ReaderPaintAnnotation, 0, text.length)
            assertTrue(sources.any { it.start == 0 && it.end == text.length && !ReaderPaintStyle.decode(it.item).explicit })
            assertTrue(sources.any { it.start == 0 && it.end == 1 && ReaderPaintStyle.decode(it.item).color == 0xFFFF0000u })
            for (palette in listOf(white, night)) {
                val image = raster(page, prepareReaderPagePaint(page, palette))
                assertToken(page, image, "A", Color.Red)
                for (token in listOf("Log", "North Pier", "Tail")) {
                    assertToken(page, image, token, if (palette === white) Color.Black else nightText)
                }
            }
        }

    @Test
    fun `作者透明和隐藏正文在主题覆盖后不出现字芯`() = withFixture(
        "<p><span style='color:red'>Red</span> <span style='color:transparent'>Ghost</span> " +
            "<span style='visibility:hidden'>Hidden</span> Tail</p>",
    ) { _, page ->
        val image = raster(page, prepareReaderPagePaint(page, night))
        assertToken(page, image, "Red", Color.Red)
        assertToken(page, image, "Tail", nightText)
        assertBlank(page, image, "Ghost", Color.Black)
        assertBlank(page, image, "Hidden", Color.Black)
    }

    @Test
    fun `运行期原生透明覆盖不被仍不透明的paint来源复活`() = withFixture(mixed) { _, page ->
        val original = page.textSlices.single().layout
        val source = original.layoutInput.text
        val start = source.text.indexOf("Tail")
        assertTrue(start > 0)
        assertEquals(0xFF24211Eu, ReaderPaintStyle.decode(source
            .getStringAnnotations(ReaderPaintAnnotation, start, start + 1).last().item).color)
        // 对应间距处理后的原生透明 span；只替换颜色，不靠零字号掩盖错误的复活。
        val runtimeText = AnnotatedString.Builder(source).apply {
            addStyle(SpanStyle(color = Color.Transparent), start, source.length)
        }.toAnnotatedString()
        val runtime = remeasure(original, runtimeText)
        assertGeometry(original, runtime)
        val runtimePage = ReaderPage(
            page.spineIndex, page.chapterPath, page.viewportWidth, page.viewportHeight,
            page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi,
            page.lines.map { it.copy(textLayout = runtime) }, page.images, page.backgrounds,
            page.textSlices.map { it.copy(layout = runtime) }, paintGroups = page.paintGroups,
        )
        for (palette in listOf(white, night, white.copy(inkMode = true))) {
            val paint = prepareReaderPagePaint(runtimePage, palette)
            val image = raster(runtimePage, paint)
            assertBlank(runtimePage, image, "Tail", palette.background)
            assertToken(runtimePage, image, "Log", if (palette === night) nightText else Color.Black)
            assertGeometry(runtime, paint.layoutFor(runtime))
        }
        assertEquals(source, original.layoutInput.text)
    }

    @Test
    fun `作者整页底色保留显式同底字而局部暗卡仍按实际底色兜底`() {
        withFixture("<p style='color:black'>Black<strong>Bold</strong></p>" +
            "<p style='color:white'>White<strong>Bold</strong></p><p style='color:red'>Red<strong>Bold</strong></p>",
            "body{background:black}") { _, page ->
            assertEquals(Color.Black, page.authorPageBackground)
            val paint = prepareReaderPagePaint(page, white)
            page.textSlices.forEach { assertSame(it.layout, paint.layoutFor(it.layout)) }
            val image = raster(page, paint)
            assertEquals(Color.Black.toArgb(), image.getRGB(image.width - 1, image.height - 1))
            assertBlank(page, image, "Black", Color.Black)
            assertToken(page, image, "WhiteBold", Color.White)
            assertToken(page, image, "RedBold", Color.Red)
        }
        withFixture("<p style='background:black;color:black'>Black<strong>Bold</strong></p>" +
            "<p style='background:#111;color:white'>White<strong>Bold</strong></p>") { _, page ->
            assertEquals(null, page.authorPageBackground)
            val image = raster(page, prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color(0xFFCCCCCC))))
            assertToken(page, image, "BlackBold", nightText)
            assertToken(page, image, "WhiteBold", Color.White)
            val rect = page.boundsForRange(page.firstOffset, page.firstOffset + 1).first()
            assertEquals(Color.Black.toArgb(), image.getRGB(image.width - 1, (rect.center.y * 3).toInt()))
        }
    }

    @Test
    fun `墨水模式按作者浅底暗卡选黑白且不改作者整页彩色背景`() {
        val ink = white.copy(inkMode = true)
        withFixture("<p style='color:red'>Light<strong>Bold</strong></p>" +
            "<p style='background:#111;color:red'>Dark<strong>Bold</strong></p>") { _, page ->
            val image = raster(page, prepareReaderPagePaint(page, ink))
            assertToken(page, image, "LightBold", Color.Black)
            assertToken(page, image, "DarkBold", Color.White)
            assertEquals(0, colorCount(page, image, "LightBold", Color.Red))
            assertEquals(0, colorCount(page, image, "DarkBold", Color.Red))
        }
        withFixture("<p style='color:red'>Author<strong>Bold</strong></p>", "body{background:#336699}") { _, page ->
            val image = raster(page, prepareReaderPagePaint(page, ink))
            assertEquals(Color(0xFF336699), page.authorPageBackground)
            assertEquals(Color(0xFF336699).toArgb(), image.getRGB(image.width - 1, image.height - 1))
            assertToken(page, image, "AuthorBold", Color.White)
            assertEquals(0, colorCount(page, image, "AuthorBold", Color.Red))
        }
    }

    @Test
    fun `混排软换行的RTL尾空格在行框左端且正文命中与来源一致`() = withFonts { _, fonts ->
        val input = File(checkNotNull(System.getenv("COMPOSE_EPUB_MIXED_FONTS_INPUT")))
        val book = EpubBook.open(input.absolutePath.toPath())
        try {
            withPages(book, fonts, IntSize(358, 812), CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f)) { chapter, pages ->
                val page = pages.single { "مرحبا" in it.sourceText }
                val start = page.firstOffset + page.sourceText.indexOf("مرحبا")
                val line = page.lines.single { it.firstOffset == start }
                val end = line.endOffset
                assertEquals(' ', page.sourceText[end - page.firstOffset - 1])
                val space = page.boundsForRange(end - 1, end).single()
                assertEquals(line.rect.left, space.left, .001f)
                assertTrue(space.width > 0f)
                val index = ChapterCfiIndex(chapter)
                val offset = page.firstOffset + page.sourceText.indexOf("Log 09")
                val box = page.boundsForRange(offset, offset + 1).single()
                val hit = assertNotNull(page.hitTest(box.center, index))
                assertEquals(offset, hit.offset)
                assertNotNull(index.resolve(assertNotNull(hit.cfi)))
                assertToken(page, raster(page, prepareReaderPagePaint(page, white)), "Log 09", Color.Black)
            }
        } finally { book.close() }
    }

    @Test
    fun `白纸连写字形上下边缘同时匹配冻结覆盖率`() {
        val pixels = mixedPaper { "مرحبا" in it.sourceText }
        // 三倍纸面截取连写笔画的上下两侧，覆盖两次合成的灰阶取整。
        // 第29项不再为RTL软换行尾空格平移字形原点，按修正后连写位置刷新覆盖摘要。
        assertEquals("a70b9c3e3b416baf6c58dc8649a05203bc0ac7b2d6fd0679b92d46033c8ad86f",
            argbDigest(pixels.getRGB(184, 2322, 76, 20, null, 0, 76)))
    }

    @Test
    fun `白纸混排的彩色前缀与行内图交界匹配冻结像素`() {
        val pixels = mixedPaper { it.images.any { image -> image.isInline } }
        // 冻结三倍纸面，以 ARGB 顺序覆盖生成的导读、相邻正文和图片左右边缘。
        assertEquals("01d40c3c2e2a79a85b134574280f8ce3f7877f28d4a25715871fb7466d81eda7",
            argbDigest(pixels.getRGB(60, 2271, 430, 89, null, 0, 430)))
    }

    private fun argbDigest(block: IntArray): String {
        val bytes = ByteBuffer.allocate(block.size * 4)
        for (pixel in block) bytes.putInt(pixel)
        return MessageDigest.getInstance("SHA-256").digest(bytes.array()).joinToString("") { "%02x".format(it.toInt() and 255) }
    }

    private fun mixedPaper(select: (ReaderPage) -> Boolean): BufferedImage {
        lateinit var pixels: BufferedImage
        withFonts { _, fonts ->
            val input = File(checkNotNull(System.getenv("COMPOSE_EPUB_MIXED_FONTS_INPUT")))
            val book = EpubBook.open(input.absolutePath.toPath())
            try {
                val style = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f)
                withPages(book, fonts, IntSize(358, 812), style) { _, pages ->
                    val page = pages.single(select)
                    val paint = prepareReaderPagePaint(page, white)
                    pixels = raster(page, paint) { drawPaperPage(page, 0f, Offset(16f, 16f), paint) }
                }
            } finally { book.close() }
        }
        return pixels
    }

    @Test
    fun `冻结原书snapshot的粗体Log大字号NorthPier及扩展汉字逐token字芯使用黑色`() = withFonts { _, fonts ->
        val input = File(checkNotNull(System.getenv("COMPOSE_EPUB_MIXED_FONTS_INPUT")) { "需指定冻结 mixed-fonts.epub" })
        assertEquals("ff5730f33e08a4a811dec7e033bc0d89903941f1609859743a508b37bc985da2", sha256(input))
        val book = EpubBook.open(input.absolutePath.toPath())
        try {
            withPages(book, fonts, IntSize(358, 812), CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f)) { _, pages ->
                val page = pages.first()
                val paint = prepareReaderPagePaint(page, white)
                val image = raster(page, paint)
                for (token in listOf("Log 01", "North Pier", "𠮷")) assertToken(page, image, token, Color.Black)
                // 冻结原图扣除纸边后，续行开头两个数字的灰度摘要。两套本地化字形等宽但高度不同。
                val digits = MessageDigest.getInstance("SHA-256")
                for (y in 612 until 672) for (x in 0 until 63) digits.update(image.getRGB(x, y).toByte())
                assertEquals("4bf8733ec4b471e8478f14f9c7bf99f8d3a0fb501fdfdd58f6346099b584ca16",
                    digits.digest().joinToString("") { "%02x".format(it.toInt() and 255) })
                page.textSlices.forEach { assertGeometry(it.layout, paint.layoutFor(it.layout)) }
            }
        } finally { book.close() }
    }

    private fun withFixture(body: String, css: String = "", block: (EpubChapter, ReaderPage) -> Unit) = withFonts { directory, fonts ->
        val styles = "@font-face{font-family:PaintBook;src:url(regular.otf);font-weight:400}" +
            "@font-face{font-family:PaintBook;src:url(bold.otf);font-weight:700}" +
            "html,body,p{margin:0;padding:0}body{font-family:PaintBook,serif;font-size:32px;line-height:1.6}" +
            "strong{font-weight:700}.large{font-size:1.25em}$css"
        val entries = progressBookEntries(listOf(body), styles).toMutableMap()
        entries["OPS/regular.otf"] = File(directory, "SourceHanSerifSC-Regular.otf").readBytes()
        entries["OPS/bold.otf"] = File(directory, "SourceHanSerifSC-Bold.otf").readBytes()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='regular' href='regular.otf' media-type='font/otf'/>" +
                "<item id='bold' href='bold.otf' media-type='font/otf'/></manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
            withPages(book, fonts, IntSize(640, 256), null) { chapter, pages -> block(chapter, pages.single()) }
            assertTrue(fonts.requests.keys.any { names -> names.any { it.equals("PaintBook", ignoreCase = true) } })
        }
    }

    private fun withPages(book: EpubBook, fonts: CaptureFonts, size: IntSize, reader: CssReaderStyle?,
        block: (EpubChapter, List<ReaderPage>) -> Unit) {
        val chapter = book.loadChapter(0)
        val styled = captureProjectedChapter(prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
            readerStyle = reader, loadResource = book::readResource))
        fonts.withChapter(styled, book::readFont) { resolve ->
            block(chapter, book.paginateCaptureChapter(chapter, styled, size,
                TextMeasurer(fonts.resolver, cssDensity, LayoutDirection.Ltr), resolve))
        }
    }

    private fun withFonts(block: (File, CaptureFonts) -> Unit) {
        assertTrue(System.getProperty("os.name").contains("Mac"))
        val directory = File(checkNotNull(System.getenv("COMPOSE_EPUB_CAPTURE_FONTS")))
        val fonts = CaptureFonts(directory)
        val locale = Locale.getDefault()
        try {
            assertEquals(mapOf(
                "SourceHanSerifSC-Regular.otf" to "76b935340fec14c95acd4ceada6e9cb21573984ca47f8410be979b6d7792da52",
                "SourceHanSerifSC-Bold.otf" to "ddaaf2d67c9ad135f0d1ecf346bea8416b54b1c8c342cb7de5576a25c367a32f",
                "SourceHanSansSC-Regular.otf" to "f1d8611151880c6c336aabeac4640ef434fa13cbfbf1ffe82d0a71b2a5637256",
                "SourceHanSansSC-Bold.otf" to "df2b90f5bcc6d01dfc964cec5f6d535d6b6aebd26ed7fd79a9c1b3f2112fcb6b",
            ), fonts.records.associate { it["file"] as String to it["sha256"] as String })
            Locale.setDefault(Locale.SIMPLIFIED_CHINESE)
            block(directory, fonts)
        } finally {
            fonts.close()
            Locale.setDefault(locale)
        }
    }

    private fun assertToken(page: ReaderPage, image: BufferedImage, token: String, expected: Color) {
        assertTrue(colorCount(page, image, token, expected) > 0, "$token 缺少 $expected 字芯")
        assertEquals(0, colorCount(page, image, token, brown), "$token 恢复了默认棕色")
    }

    private fun colorCount(page: ReaderPage, image: BufferedImage, token: String, color: Color): Int {
        val start = page.sourceText.indexOf(token)
        assertTrue(start >= 0, "页面缺少 $token")
        val bounds = page.boundsForRange(page.firstOffset + start, page.firstOffset + start + token.length)
        assertTrue(bounds.isNotEmpty(), "$token 缺少正式来源几何")
        return bounds.sumOf { rect ->
            (floor(rect.top * 3).toInt().coerceAtLeast(0) until ceil(rect.bottom * 3).toInt().coerceAtMost(image.height)).sumOf { y ->
                (floor(rect.left * 3).toInt().coerceAtLeast(0) until ceil(rect.right * 3).toInt().coerceAtMost(image.width))
                    .count { x -> image.getRGB(x, y) == color.toArgb() }
            }
        }
    }

    private fun assertBlank(page: ReaderPage, image: BufferedImage, token: String, background: Color) {
        val start = page.sourceText.indexOf(token)
        assertTrue(start >= 0)
        val bounds = page.boundsForRange(page.firstOffset + start, page.firstOffset + start + token.length)
        assertTrue(bounds.isNotEmpty())
        for (rect in bounds) {
            for (y in ceil(rect.top * 3).toInt() until floor(rect.bottom * 3).toInt()) {
                for (x in ceil(rect.left * 3).toInt() until floor(rect.right * 3).toInt()) {
                    assertEquals(background.toArgb(), image.getRGB(x, y), "$token ($x,$y) 不应有字芯")
                }
            }
        }
    }

    private fun raster(page: ReaderPage, paint: ReaderPagePaint? = null,
        draw: DrawScope.() -> Unit = { drawReaderPage(page, paint) }): BufferedImage =
        Surface.makeRasterN32Premul(page.viewportWidth * 3, page.viewportHeight * 3).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(page.viewportWidth * 3f, page.viewportHeight * 3f)) {
                drawRect(paint?.palette?.background ?: Color.White)
                scale(3f, pivot = Offset.Zero, block = draw)
            }
            surface.makeImageSnapshot().use { image ->
                checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(ByteArrayInputStream(it.bytes)) }
            }
        }

    private fun remeasure(original: TextLayoutResult, text: AnnotatedString): TextLayoutResult {
        val input = original.layoutInput
        return TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection, cacheSize = 0).measure(
            text = text, style = input.style, overflow = input.overflow, softWrap = input.softWrap,
            maxLines = input.maxLines, placeholders = input.placeholders, constraints = input.constraints,
            layoutDirection = input.layoutDirection, density = input.density,
            fontFamilyResolver = input.fontFamilyResolver, skipCache = true,
        )
    }

    private fun assertGeometry(original: TextLayoutResult, painted: TextLayoutResult) {
        val a = original.layoutInput
        val b = painted.layoutInput
        assertEquals(a.text.text, b.text.text)
        assertEquals(a.style, b.style)
        assertEquals(a.constraints, b.constraints)
        assertEquals(a.placeholders, b.placeholders)
        assertEquals(a.softWrap, b.softWrap)
        assertEquals(a.maxLines, b.maxLines)
        assertEquals(a.overflow, b.overflow)
        assertEquals(a.density, b.density)
        assertEquals(a.layoutDirection, b.layoutDirection)
        assertSame(a.fontFamilyResolver, b.fontFamilyResolver)
        assertEquals(original.size, painted.size)
        assertEquals(original.placeholderRects, painted.placeholderRects)
        assertEquals(original.lineCount, painted.lineCount)
        for (line in 0 until original.lineCount) {
            assertEquals(original.getLineStart(line), painted.getLineStart(line))
            assertEquals(original.getLineEnd(line), painted.getLineEnd(line))
            assertEquals(original.getLineEnd(line, true), painted.getLineEnd(line, true))
            assertEquals(original.getLineBaseline(line), painted.getLineBaseline(line))
        }
        for (offset in a.text.indices) assertEquals(original.getBoundingBox(offset), painted.getBoundingBox(offset), "offset=$offset")
    }

    private fun sha256(input: File): String = MessageDigest.getInstance("SHA-256").digest(input.readBytes())
        .joinToString("") { "%02x".format(it) }
}
