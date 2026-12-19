package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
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
    fun `空正文整纸图层覆盖阅读边距并在滚动时保留视口`() {
        for (body in listOf("", "<p>&#160;</p>")) {
            val page = page("body{background:url(blue.png) center / cover no-repeat}", body)
            assertNotNull(page.authorPageBackgroundImage)
            pixels(page) { color ->
                for (x in listOf(0, 60, 139)) for (y in listOf(0, 90, 159)) assertEquals(Color.Blue, color(x, y))
            }
            val scroll = ScrollChapterLayout.fromPages(0, listOf(page)).segments.single()
            assertEquals(120f, scroll.extent)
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

    private fun page(css: String, body: String = "", expected: Set<String>? = null): ReaderPage {
        val entries = progressBookEntries(listOf(body), "html,body,p,div{margin:0;padding:0} $css")
        lateinit var result: ReaderPage
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, loadResource = book::readResource)
            val usages = displayBoxImageUsages(chapter.path, styled.root, EmptyCoroutineContext, chapter.resourcePaths)
            if (expected != null) assertEquals(expected, assertNotNull(usages).map { it.reference.key.substringAfterLast('/') }.toSet())
            val pages = paginateChapterWithImageMetadata(chapter, styled.root, 100, 120, measurer,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication) { path ->
                when (path.substringAfterLast('/')) {
                    "red.png" -> red
                    "blue.png" -> blue
                    else -> null
                }
            }
            assertEquals(readerPageBitmaps(pages), estimateChapterPayload(chapter, pages, emptyMap()).bitmapBytes.keys)
            result = pages.single()
        }
        return result
    }

    private fun tile(color: Color): ImageBitmap = Surface.makeRasterN32Premul(8, 8).use { surface ->
        surface.canvas.clear(color.toArgb())
        surface.makeImageSnapshot().toComposeImageBitmap()
    }

    private fun pixels(page: ReaderPage, verify: ((Int, Int) -> Color) -> Unit) {
        Surface.makeRasterN32Premul(140, 160).use { surface ->
            val paint = prepareReaderPagePaint(page, ReaderPaintPalette(Color.White, Color.Black))
            CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(140f, 160f)) {
                drawPaperPage(page, 0f, Offset(20f, 20f), paint)
            }
            Bitmap().use { pixels ->
                check(pixels.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(pixels)) }
                verify { x, y -> Color(pixels.getColor(x, y)) }
            }
        }
    }
}
