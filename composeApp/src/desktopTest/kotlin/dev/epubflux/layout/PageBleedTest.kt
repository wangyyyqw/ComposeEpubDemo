package dev.epubflux.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.epubflux.css.CssReaderStyle
import dev.epubflux.css.CssViewport
import dev.epubflux.css.CssWritingMode
import dev.epubflux.css.prepareStyledChapter
import dev.epubflux.epub.withEpubArchiveFile
import dev.epubflux.epub.withEpubBook
import dev.epubflux.epub.EpubImageMetadata
import dev.epubflux.position.ChapterCfiIndex
import dev.epubflux.position.hitTest
import dev.epubflux.position.progressBookEntries
import dev.epubflux.ui.displayBoxCacheDirectory
import dev.epubflux.ui.displayBoxPng
import dev.epubflux.ui.drawPaperPage
import dev.epubflux.ui.removeDisplayBoxCache
import dev.epubflux.engine.EpubReadingRequest
import dev.epubflux.engine.desktopEpubFlux
import dev.epubflux.engine.read
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.Surface

class PageBleedTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val paper = Rect(-12f, -32f, 228f, 368f)
    private val tile = Surface.makeRasterN32Premul(480, 240).use {
        it.canvas.clear(Color.Green.toArgb())
        it.makeImageSnapshot().toComposeImageBitmap()
    }
    private val banner = "<div><img src='banner.png'/></div>"
    private val css = "div{text-align:center;duokan-bleed:lefttopright}img{width:100%}"
    private lateinit var index: ChapterCfiIndex

    @Test
    fun 装饰宽空格保留行盒并与负外边距标题重叠() {
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f)
        val css = """p{line-height:130%}
            .mark{font-size:1.3em;padding:2px;margin:0 auto -2.3em 4em;width:3em;
                border-radius:20px;background:red;text-align:center}
            .title{font-size:1.3em;margin:-1.2em auto 0 2em;padding:3px 2px 1px;width:3em;background:white}"""
        val body = "<p><br/></p><p class='mark'>　</p><p class='title'>AB</p>"
        val page = pages(body, css, reader = reader).single()
        val mark = page.backgrounds.first().rect
        assertEquals(32f, mark.top, .1f)
        assertEquals(37.8f, mark.height, .1f)
        assertEquals(mark.bottom - 59.8f, page.backgrounds.last().rect.top, .1f)
        pixels(page) { color ->
            assertEquals(Color.Red, color(160, 82))
            assertEquals(Color.White, color(193, 65))
        }
    }

    @Test
    fun 短文本外框按阅读字号计算宽度和内距且不影响作者盒() {
        val reader = CssReaderStyle(fontSize = 20f)
        val css = ".entry{width:8em;padding-left:.7em;border:3px solid}"
        val short = "<p><a href='#a'><b>A</b></a></p>"
        fun frame(text: String, extra: String = "") =
            pages("<div class='entry'>$text</div>", "$css .entry{$extra}", reader = reader).single()
        val page = frame(short)
        assertEquals(180f, page.borders.single().rect.width, .01f)
        assertEquals(17f, page.lines.single().rect.left, .01f)
        assertEquals(145.2f, frame(short, "margin:0 auto").borders.single().rect.width, .01f)
        assertEquals(145.2f, frame(short, "font-size:1em").borders.single().rect.width, .01f)
        assertEquals(145.2f, frame(short + short).borders.single().rect.width, .01f)
        assertEquals(145.2f, frame("<p>${"A".repeat(41)}</p>").borders.single().rect.width, .01f)
    }

    @Test
    fun 宽空格占位段落不挤下边框且保留显式换行和正文空格() {
        val reader = CssReaderStyle(fontSize = 20f, paragraphSpacing = 10f)
        val css = "div{width:80px;height:280px;border:1px solid;margin:8% auto 0}p{line-height:150%}"
        fun top(prefix: String) = pages("$prefix<div><br/></div>", css, reader = reader).first().borders.single().rect.top
        val spacer = "\u2003".repeat(8)
        assertEquals(top(""), top("<p>$spacer</p>"), .01f)
        assertTrue(top("<p><br/></p>") > top(""))
        assertTrue(top("<p style='white-space:pre'>$spacer</p>") > top(""))
        val text = "前\u2003后"
        assertEquals(text, pages("<p>$text</p>", css, reader = reader).single().sourceText)
    }

    @Test
    fun 宽窄表格列的相对字号与行高均沿用作者基准() {
        val css = "table{margin:0 auto}td{font-size:.5em;width:1em;line-height:100%;padding:0}"
        val body = "<table cellspacing='10'><tr><td>甲乙<br/><br/>丙</td></tr></table>"
        for (size in listOf(16f, 20f, 24f)) {
            val reader = CssReaderStyle(fontSize = size)
            val page = pages(body, css, reader = reader).single()
            assertEquals(4, page.tableLines.size)
            for (line in page.tableLines) assertEquals(8f, line.rect.height, .01f)
            val wider = pages(body, "$css td{width:5em}", reader = reader).single()
            assertEquals(8f, wider.tableLines.first().rect.height, .01f)
        }
    }

    @Test
    fun 强制分页后标题只延伸背景且保留空行和正文坐标() {
        val css = "div,h1,p{font-size:16px;line-height:24px}h1{margin:-40px auto 12px;width:32px;padding:32px 0 8px}"
        val title = "<h1>标题</h1><p>后文</p>"
        val spacer = "<div><br/></div>"
        val body = "<p style='page-break-after:always'>前文</p>$spacer$title"
        val black = "$css h1{background:black}"
        val control = pages(body, css)
        val result = pages(body, black)
        assertEquals(2, result.size)
        assertEquals(control.map { it.flowExtent }, result.map { it.flowExtent })
        val page = result.last()
        assertEquals(control.last().lines.map { it.rect }, page.lines.map { it.rect })
        assertEquals(24f, page.lines.first().rect.height, .01f)
        assertTrue(page.backgrounds.single().bleed.top)
        pixels(page) { color ->
            assertEquals(Color.Black, color(120, 0))
            assertEquals(Color.White, color(90, 0))
        }
        val before = "<p>前文</p><div style='break-before:page'><br/></div>"
        assertTrue(pages(before + title, black).last().backgrounds.single().bleed.top)
        assertFalse(pages(spacer + title, black).first().backgrounds.single().bleed.top)
        assertFalse(pages(body.replace("<br/>", "文字"), black).last().backgrounds.single().bleed.top)
        assertFalse(pages(body, "$black h1{margin-top:-30px}").last().backgrounds.single().bleed.top)
        assertFalse(pages(body, "$black h1{padding-top:0}").last().backgrounds.single().bleed.top)
    }

    @Test
    fun 章首透明出血图带出纯色底且引文仍在版心() {
        val body = """<section><div style="background-color:#D0CAE9">
            <p class="bleed-pic"><img src="banner.png" alt=""
                style="max-width:720px;max-height:254px;width:769px;height:271.457px"/></p>
            <p class="quotation">“这是引文。”</p></div></section>"""
        val styles = """.bleed-pic{margin:1em 0;qrbleed:left top right}
            .quotation{font-family:"汉仪楷体","PingFang SC",sans-serif;text-indent:2em;text-align:justify}"""
        val size = IntSize(720, 254)
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f, paragraphSpacing = 10f)
        val page = pages(body, styles, reader = reader, deferredSize = size).single()
        val rect = page.images.single().contentRect
        assertEquals(paper.topLeft, rect.topLeft)
        assertEquals(paper.width, rect.width, .01f)
        assertEquals(254f / 720f, rect.height / rect.width, .001f)
        val line = page.lines.single()
        assertEquals(40f, line.rect.left, .01f)
        assertEquals(rect.bottom + 20f, line.rect.top, .1f)
        assertFalse(page.fullPageArtwork)
        pixels(page) { color ->
            assertEquals(Color(0xFFD0CAE9), color(0, 0))
            assertEquals(Color(0xFFD0CAE9), color(239, 40))
            assertEquals(Color.White, color(20, 200))
        }
        val normal = pages(body, "$styles .bleed-pic{duokan-bleed:none}", reader = reader, deferredSize = size).single()
        assertFalse(normal.hasBleed)
        assertEquals(216f, normal.images.single().contentRect.width, .01f)
        pixels(normal) { color -> assertEquals(Color.White, color(0, 0)) }
    }

    @Test
    fun 页中插图与带边框的面板不扩展底色() {
        val body = """<div><p class="banner"><img src="banner.png"/></p><p>引文</p></div>"""
        val styles = ".banner{qrbleed:left top right}img{width:100%}div{background:red}"
        val later = pages("<p>序</p>$body", styles).single()
        assertFalse(later.backgrounds.single().bleed.any)
        assertTrue(later.images.single().contentRect.top >= later.lines.first().rect.bottom)
        val framed = pages(body, "$styles div{border-top:1px solid blue}").single()
        assertFalse(framed.backgrounds.single().bleed.any)
    }

    @Test
    fun 献词按版心居中且保留首行缩进和段落外边距() {
        val css = """
            html,body{height:100%}
            body{display:flex;flex-direction:column;justify-content:center;align-items:center}
            h1{margin:.67em 0;font-size:2em}h1:before{content:attr(title);display:none}
            p{font-size:1em;text-indent:2em;text-align:justify}
            .content{text-align:center;margin:.5em 0}
        """
        val text = "<p class='content'>谨献给守灯人，</p><p class='content'>远方的星光</p>"
        val html = "<h1 title='献词'></h1>$text"
        val sheet = Rect(-10f, -83.2f, 374f, 770.13f)
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 2f, paragraphSpacing = 32f)
        for (font in listOf(16f, 20f, 24f)) {
            val page = pages(html, css, sheet, reader.copy(fontSize = font)).single()
            assertFalse(page.fullPageArtwork)
            assertEquals(Rect(0f, 0f, 216f, 344f), page.contentBounds)
            val lines = page.tableLines
            assertEquals(2, lines.size)
            for (line in lines) assertEquals(page.contentBounds.center.x + font, line.rect.center.x, .6f)
            assertEquals(font, lines.last().rect.top - lines.first().rect.bottom, .1f)
            // 空标题保留书内 2em 字号，两个 .67em 外距使整组中心下移 21.44px。
            val center = (lines.first().rect.top + lines.last().rect.bottom) / 2
            assertEquals(page.contentBounds.center.y + .67f * 2 * 16f, center, .1f)
            val hidden = pages(html, css + "h1{display:none}", sheet, reader.copy(fontSize = font)).single().tableLines
            assertEquals(page.contentBounds.center.y, (hidden.first().rect.top + hidden.last().rect.bottom) / 2, .1f)
            assertEquals("谨献给守灯人，远方的星光", page.sourceText)
        }
        assertFalse(pages(html, css.replace("height:100%", "height:auto"), sheet, reader).first().fullPageArtwork)
        assertFalse(pages(html + "<p>后续正文</p>", css, sheet, reader).first().fullPageArtwork)
        assertFalse(pages(html + banner, css, sheet, reader).first().fullPageArtwork)
        assertFalse(pages(html.replace("谨献给守灯人，", "甲".repeat(160)), css, sheet, reader).first().fullPageArtwork)
    }

    @Test
    fun 制作信息按正文宽度自然分页并保留固定字号() {
        val css = """
            body{text-align:center;padding:1em .5em}
            section{width:92%;margin:0 auto;padding:2em 1.5em;box-sizing:border-box;text-align:left}
            div{width:65%;margin:0 auto 1.5em}img{display:block;width:100%}
            h1{font-size:28px;line-height:1.3;text-align:center;margin-bottom:8px}
            p{font-size:13px;line-height:1.6;overflow:hidden;margin:0 0 1em;padding:10px 0}
            .subtitle{font-size:10px;line-height:normal;text-align:center;margin:0 0 28px;padding:0}
            b{float:left;letter-spacing:.08em}span{float:right}
            .note{font-size:11px;text-align:center;line-height:1.8;margin:28px 0 0;padding:0}
        """
        val name = "沿海灯塔观察手记（全五册）"
        val fields = listOf("书　名" to name, "作　者" to "沈清和", "出版社" to "海风出版社",
            "制　作" to "潮声书房", "卷　数" to "五卷", "版　本" to "初版")
        val rows = fields.joinToString("") { (key, value) -> "<p><b>$key</b><span>$value</span></p>" }
        val html = "<section>$banner<h1>制作信息</h1><p class='subtitle'>COPYRIGHT</p>" +
            "$rows<p class='note'>附灯塔分布图</p></section>"
        val sheet = Rect(-10f, -83.2f, 374f, 770.13f)
        val size = IntSize(428, 616)
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.9f, paragraphSpacing = 16f)
        for (font in listOf(16f, 20f, 24f)) {
            val result = pages(html, css, sheet, reader.copy(fontSize = font), size)
            assertTrue(result.size > 1)
            assertTrue(result.none { it.fullPageArtwork })
            val image = result.first().images.single().contentRect
            assertEquals(16f + font * 2, image.top, .1f)
            assertEquals(((216f - 16f) * .92f - font * 3) * .65f, image.width, .1f)
            assertEquals(616f / 428f, image.height / image.width, .001f)
            val lines = result.flatMap { it.lines + it.tableLines }
            val heading = lines.first { it.textLayout.layoutInput.text.text == "制作信息" }
            assertEquals(28f, heading.textLayout.layoutInput.style.fontSize.value)
            assertTrue(lines.any { it.textLayout.layoutInput.style.fontSize.value == 13f })
            assertTrue(result.joinToString("") { it.sourceText }.endsWith("附灯塔分布图"))
        }
        assertFalse(pages(html + "<p>正文</p>", css, sheet, reader, size).first().fullPageArtwork)
        assertFalse(pages(html, "$css span{float:none}", sheet, reader, size).first().fullPageArtwork)
        val album = html.replace("附灯塔分布图", "<img src='map.png'/>")
        assertFalse(pages(album, css, sheet, reader, size).first().fullPageArtwork)
        val long = html.replace("附灯塔分布图", "文".repeat(601))
        assertFalse(pages(long, css, sheet, reader, size).first().fullPageArtwork)
    }

    @Test
    fun 独立图集保留章首标题上距且局部行高优先于阅读倍率() {
        val styles = """
            body{line-height:130%}
            h2{font-size:.95em;margin:1em 0;text-align:center}
            p{font-size:.85em;line-height:1.2;margin-bottom:.5em;text-align:center}
            .duokan-image-single{margin:0 .5em;text-align:center}
            img{width:20%}
            hr{height:1px;border:none;border-top:1px dashed #2b0606}
            audio{width:24px}
        """
        val images = "<img src='art.jpg'/> ".repeat(4)
        val grid = "<div class='duokan-image-single img0'>$images</div>".repeat(2)
        val audio = "<audio class='duokan-audio' placeholder='play.png'><source src='track.mp3'/></audio>"
        val html = "<h2>画册</h2><p>海报</p>$grid<hr/><p>主题曲</p><table><tr><th>$audio</th></tr></table>"
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.8f)
        val page = pages(html, styles, reader = reader).single()
        assertFalse(page.fullPageArtwork)
        val title = page.lines.first().rect
        assertEquals(19f, title.top, .01f)
        assertEquals(19f * 1.8f, title.height + page.lines.first().textTopTrim, .01f)
        val posters = page.images.filter { it.resourcePath?.endsWith("art.jpg") == true }
        assertEquals(8, posters.size)
        val first = posters.first().contentRect
        assertEquals(39.2f, first.width, .01f)
        assertEquals(2f, first.width / first.height, .01f)
        assertEquals(24f, page.images.single { it.resourcePath?.endsWith("play.png") == true }.contentRect.width, .01f)
        val mixed = pages(html + "<p style='text-align:left'>正文</p>", styles, reader = reader).first()
        assertEquals(19f, mixed.lines.first().rect.top, .01f)
        val custom = pages(html, styles + "h2{margin-top:7px;line-height:25px}", reader = reader).single()
        assertEquals(7f, custom.lines.first().rect.top, .01f)
        assertEquals(25f, custom.lines.first().let { it.rect.height + it.textTopTrim }, .01f)
    }

    @Test
    fun 分隔线默认上下间距各半个字且作者可以覆盖() {
        val html = "<p>甲</p><hr/><p>乙</p>"
        val styles = "hr{font-size:18px;height:1px;border:none;border-top:1px dashed red}"
        val page = pages(html, styles).single()
        val line = page.borders.single().rect
        assertEquals(9f, line.top - page.lines.first().rect.bottom, .01f)
        assertEquals(9f, page.lines.last().rect.top - line.bottom, .01f)
        val custom = pages(html, styles + "hr{margin:0 0 3px}").single()
        assertEquals(custom.lines.first().rect.bottom, custom.borders.single().rect.top, .01f)
        assertEquals(3f, custom.lines.last().rect.top - custom.borders.single().rect.bottom, .01f)
    }

    @Test
    fun 横向弹性简介按版心居中且封面随内容宽度等比缩放() {
        val styles = """
            *{box-sizing:border-box}
            body{min-height:100vh;display:flex;align-items:center;justify-content:center;padding:5px}
            section{width:95%;background:white;padding:20px;overflow:hidden;border-radius:16px}
            img{display:block;width:40%;height:auto;border:2px solid gray;margin:6px auto 12px}
            h1{font-size:24px}p{font-size:14px;line-height:1.3}footer{font-size:12px}
        """
        val html = "<section><div></div><div>$banner<h1>山中</h1><p>简介</p><footer>制作</footer></div></section>"
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 2f, paragraphSpacing = 10f)
        for (sheet in listOf(paper, Rect(-10f, -83.2f, 374f, 770.13f))) {
            val page = pages(html, styles, sheet, reader, IntSize(1297, 1920)).single()
            assertFalse(page.fullPageArtwork)
            val card = page.backgrounds.single { it.color == Color.White }.rect
            assertEquals(page.contentBounds.center.x, card.center.x, .05f)
            assertEquals(page.contentBounds.center.y, card.center.y, .05f)
            assertEquals((216f - 10f) * .95f, card.width, .05f)
            val cover = page.images.single().contentRect
            assertEquals((card.width - 40f) * .4f - 4f, cover.width, .05f)
            assertEquals(1920f / 1297, cover.height / cover.width, .001f)
            val lines = page.lines + page.tableLines
            fun line(text: String) = lines.single { it.textLayout.layoutInput.text.text == text }
            assertEquals(24f, line("山中").textLayout.layoutInput.style.fontSize.value)
            assertEquals(48f, line("山中").rect.height, .01f)
            assertEquals(18.2f, line("简介").rect.height, .01f)
            assertTrue(line("制作").rect.bottom < card.bottom)
        }
        for (other in listOf(html + "<p>正文</p>", html.replace("简介", "文".repeat(601)), html.replace(banner, banner.repeat(2)))) {
            assertFalse(pages(other, styles, reader = reader).first().fullPageArtwork)
        }
        assertFalse(pages(html, styles.replace("100vh", "50vh"), reader = reader).first().fullPageArtwork)
    }

    @Test
    fun 路径图标按非零视框对齐伸展和裁切且不影响题注位置() {
        val red = Color.Red
        val blue = Color.Blue
        val white = Color.White
        val cases = mapOf(
            "xMinYMid meet" to listOf(red, blue, white, white),
            "xMaxYMid meet" to listOf(white, white, red, blue),
            "none" to listOf(red, blue, red, blue),
            "xMidYMin slice" to List(4) { red },
            "xMidYMax slice" to List(4) { blue },
        )
        for ((fit, expected) in cases) {
            val body = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="10 5 20 20" preserveAspectRatio="$fit">
                <path d="M10 5H30V15H10Z" fill="red"/><path d="M10 15H30V25H10Z" fill="blue"/>
                </svg><p>题注</p>"""
            val page = pages(body, "svg{display:block;width:80px;height:40px}").single()
            val rect = page.images.single().contentRect
            assertEquals(Size(80f, 40f), rect.size)
            assertEquals(rect.bottom, page.lines.single().rect.top, .01f)
            val x = (rect.left - paper.left).toInt()
            val y = (rect.top - paper.top).toInt()
            pixels(page) { color ->
                assertEquals(expected, listOf(color(x + 10, y + 10), color(x + 10, y + 30),
                    color(x + 70, y + 10), color(x + 70, y + 30)), fit)
                assertEquals(white, color(x + 82, y + 20), fit)
            }
        }
    }

    @Test
    fun 路径图标继承镂空与透明度且局部描边随路径变换() {
        val html = """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 120 60"
                fill-rule="evenodd" fill-opacity="50%" style="fill:blue">
            <path fill="green" style="fill:red" d="M0 0H60V60H0Z M20 20H40V40H20Z"/>
            <path fill="none" d="M10 30H40" stroke="currentColor" stroke-width="10"
                stroke-linecap="round" transform="translate(60 0)"/>
            </svg><p>釉色</p>"""
        val page = pages(html, "svg{display:block;width:120px;height:60px;color:blue}").single()
        val rect = page.images.single().contentRect.translate(-paper.topLeft)
        val x = rect.left.toInt()
        val y = rect.top.toInt()
        pixels(page) { color ->
            val pink = color(x + 10, y + 10)
            assertEquals(1f, pink.red, .01f)
            assertEquals(.5f, pink.green, .01f)
            assertEquals(.5f, pink.blue, .01f)
            assertEquals(Color.White, color(x + 30, y + 30))
            assertEquals(Color.Blue, color(x + 67, y + 30))
            assertEquals(Color.Blue, color(x + 85, y + 30))
            assertEquals(Color.White, color(x + 85, y + 38))
        }
    }

    @Test
    fun 来源行内的路径图标按视框绘制并保留间距() {
        val html = """<div><svg viewBox="0 0 24 24" xmlns="http://www.w3.org/2000/svg">
            <path d="M18,2H6A2,2 0 0,0 4,4V20H20V4Z M18,12H6V8H18V12Z" fill="#7d7d7d"/>
            </svg><span>来源</span></div>"""
        val style = "div{display:flex;align-items:center;justify-content:center;gap:8px;margin-top:20px}" +
            "svg{width:12px;height:12px}span{font-size:12px}"
        val page = pages(html, style).single()
        val icon = page.images.single().contentRect
        assertEquals(Size(12f, 12f), icon.size)
        val label = page.tableLines.single { it.textLayout.layoutInput.text.text == "来源" }.rect
        assertEquals(8f, label.left - icon.right, .5f)
        assertEquals(label.center.y, icon.center.y, .5f)
        val rect = icon.translate(-paper.topLeft)
        pixels(page) { color ->
            val x = rect.center.x.toInt()
            val y = rect.top.toInt()
            assertEquals(Color(0xFF7D7D7D), color(x, y + 2))
            assertEquals(Color.White, color(x, y + 5))
        }
    }

    @Test
    fun 简介遮罩与卡片共用版心且保留作者行高和封面比例() {
        val styles = """
            body{background:url(page.png) fixed center/cover;position:relative;overflow:hidden;
                 min-height:100vh;display:flex;flex-direction:column;align-items:center;justify-content:center}
            body::before{content:'';position:absolute;top:0;left:0;width:100%;height:100%;background:#808080;z-index:1}
            section{position:relative;z-index:2;padding:6px;margin:10px auto;width:80%;background:#fff}
            img{width:50%}h1{line-height:1.1;font-size:1.2em}p{font-size:.8em}
        """
        val html = "<section>$banner<h1>书名</h1><p>作者</p></section>"
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.8f, paragraphSpacing = 10f)
        val page = pages(html, styles, reader = reader).single()
        assertFalse(page.fullPageArtwork)
        assertEquals(page.contentBounds, page.backgrounds.first().rect)
        val card = page.backgrounds.last().rect
        assertEquals(page.contentBounds.center.x, card.center.x, .01f)
        assertEquals(page.contentBounds.center.y, card.center.y, .01f)
        val image = page.images.single().contentRect
        assertEquals(86.4f, image.width, .01f)
        assertEquals(43.2f, image.height, .01f)
        val title = page.tableLines.single { it.textLayout.layoutInput.text.text == "书名" }
        assertEquals(26.4f, title.rect.height, .01f)
        assertEquals(16f * 1.8f, page.tableLines.last().rect.height, .01f)
        val fractional = paper.copy(right = 228.3f, bottom = 368.3f)
        val mask = pages(html, styles, fractional, reader).single().backgrounds.first().rect
        assertEquals(page.contentBounds, mask)
        val mixed = pages(html + "<p>正文</p>", styles, reader = reader).first()
        assertFalse(mixed.fullPageArtwork)
        assertEquals(216f, mixed.backgrounds.first().rect.width, .01f)
        val long = html.replace("作者", "文".repeat(601))
        assertFalse(pages(long, styles, reader = reader).first().fullPageArtwork)
    }

    @Test
    fun 固定背景制作说明使用版心宽度保留左右不同的外边距() {
        val css = """
            body{margin:0 1%;background:url(lake.jpg) no-repeat bottom center fixed;background-size:cover}
            div{margin:.5em 3em 0 1em;padding:1em 0;background:rgba(247,250,249,.9);
                border:1px solid black;border-radius:28px;box-shadow:0 0 2px navy;line-height:130%}
            h2{margin:1em 0 .5em;font-size:85%;text-align:center}
            p{font-size:65%;line-height:130%;margin:.5em 0;text-align:center}
        """
        val html = "<div><h2><u>制作说明</u></h2><p><b>云海</b></p>" +
            "<p>绘图<br/><span>星河</span></p><p>版本<br/>一</p></div>"
        val sheet = Rect(-10f, -83.2f, 374f, 770.13f)
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 2f, paragraphSpacing = 28f)
        val page = pages(html, css, sheet, reader).single()
        assertFalse(page.fullPageArtwork)
        assertTrue(page.hasFixedBackground)
        val card = page.borders.single().rect
        assertEquals(10f, card.top, .02f)
        assertEquals(22.16f, card.left, .02f)
        assertEquals(216f - 62.16f, card.right, .02f)
        assertEquals(card.center.x, page.lines.first().rect.center.x, .5f)
        assertEquals(26f, page.lines.first().rect.height, .02f)
        assertEquals(16.9f, page.lines.last().rect.height, .02f)
        assertFalse(pages(html, css.replace("fixed", "scroll"), sheet, reader).first().fullPageArtwork)
        // 增删文字或图片不改变页面背景的传播，也不改变作者指定的卡片宽度。
        for (content in listOf(html + "<p>正文</p>", html.replace("星河", "文".repeat(601)), html.replace("星河", banner))) {
            val first = pages(content, css, sheet, reader).first()
            assertEquals(216f, first.contentBounds.width)
            assertEquals(card.width, first.borders.first().rect.width, .02f)
        }
    }

    @Test
    fun 背景定位不影响缺图和空标题行的占位() {
        for (image in listOf(false, true)) {
            val page = introduction(image = image).single()
            val reference = introduction("body{background-attachment:scroll}", image = image).single()
            assertFalse(page.fullPageArtwork)
            assertEquals(reference.lines.map { it.rect }, page.lines.map { it.rect })
            assertEquals("在漫长的冬夜里，灯塔依然照亮归航的每一艘船。", page.sourceText.trim())
            val lines = page.lines.filter { it.endOffset > it.firstOffset }
            assertEquals(26f, lines.last().rect.top - lines.first().rect.top, .1f)
            assertNotNull(page.hitTest(lines.first().rect.center, index))
            if (image) {
                val rect = page.images.single().contentRect
                assertEquals(364f * .98f, rect.width, .1f)
                assertEquals(rect.width / 2, rect.height, .1f)
            } else assertTrue(page.images.isEmpty())
        }
    }

    @Test
    fun 正文宽度与背景定位和覆盖方式无关() {
        assertFalse(introduction("body{background-attachment:scroll}").first().fullPageArtwork)
        assertFalse(introduction("body{background-size:contain}").first().fullPageArtwork)
        for (extra in listOf("<p>后续正文</p>", "<p class='quote'>下一段</p>")) {
            val page = introduction(after = extra).single()
            assertEquals(364f, page.contentBounds.width, .01f)
            assertTrue(page.sourceText.endsWith(if ("quote" in extra) "下一段" else "后续正文"))
        }
    }

    private fun introduction(extra: String = "", after: String = "", image: Boolean = false): List<ReaderPage> {
        val html = """<div><img src="missing.png" alt=""/></div><h2><br/><b></b></h2>
            <p><br/></p><p><br/></p><p><br/></p>
            <p class="quote"><b>在漫长的冬夜里，灯塔依然照亮归航的每一艘船。</b></p>$after"""
        val css = """
            html,body,div{padding:0;margin:0}
            body{margin:0 1%;background:white url(absent.jpg) no-repeat top center fixed;background-size:cover}
            div{text-align:center;line-height:130%}img{width:100%}
            h2{font-size:.9em;line-height:130%;margin:0 0 3em 3em}h2 b{font-size:1.2em;padding:5px}
            p{line-height:130%;text-indent:2em;margin:1em 1%}
            .quote{text-align:center;margin:1em;font-weight:900;color:#b22222}$extra
        """
        lateinit var result: List<ReaderPage>
        withEpubBook(progressBookEntries(listOf(html), css)) { book ->
            val chapter = book.loadChapter(0)
            index = ChapterCfiIndex(chapter)
            val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.8f, paragraphSpacing = 30f)
            val styled = prepareStyledChapter(chapter, 16f, null, reader, book::readResource, null, {},
                CssViewport(IntSize(364, 715)))
            result = paginateChapterWithImageMetadata(chapter, styled.root, 364, 715, measurer,
                checkCancellation = {}, paperBounds = Rect(-10f, -83.2f, 374f, 770.13f),
                layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { path -> if (image && path.endsWith("missing.png")) tile else null })
        }
        return result
    }

    @Test
    fun 卷首按版心排版且分隔线尊重作者覆盖() {
        val css = "body{background:url(page.png) no-repeat fixed center bottom;background-size:cover}" +
            "h1{background:url(frame.png) no-repeat center;background-size:contain;text-align:center;" +
            "font-size:1.1em;line-height:130%;margin:1em 0;padding:1em 2em}" +
            "hr{border-style:dotted;border-top:0.5px;margin:5% 20%}span{font-size:0.6em}"
        val html = "<h1>第一卷<hr/><span>远山深处灯火依然明亮</span></h1>"
        val reader = CssReaderStyle(fontSize = 20f)
        val page = pages(html, css, reader = reader).single()
        assertFalse(page.fullPageArtwork)
        val frame = page.backgrounds.single().rect
        assertEquals(0f, frame.left, .01f)
        assertEquals(22f, frame.top, .01f)
        assertEquals(216f, frame.width, .01f)
        assertEquals(1f, page.borders.single().rect.height)
        assertEquals(3, page.lines.size)
        assertEquals("远山深处灯火依然明亮", page.sourceText.takeLast(10))
        assertNotNull(page.hitTest(page.lines.last().rect.center, index))
        val custom = pages(html, css + "hr{border-bottom:4px solid red}", reader = reader).single()
        assertEquals(4f, custom.borders.single().rect.height)
        val mixed = pages(html + "<p>正文</p>", css, reader = reader).first()
        assertEquals(216f, mixed.backgrounds.first().rect.width, .01f)
        val ordinary = pages(html + "<p>正文</p>", css + "body{background-attachment:scroll}", reader = reader).first()
        assertFalse(ordinary.fullPageArtwork)
        assertEquals(216f, ordinary.backgrounds.first().rect.width, .01f)
    }

    @Test
    fun 负外边距段落的行内标签在正文外保留底色和圆角边框() {
        val body = "<div><p><b>沙拉语</b></p><p>正文</p></div>"
        val css = "div{margin:30px 10px;padding:10px;background:red}" +
            "p:first-child{margin:-15px 0 10px -28px}" +
            "b{color:white;background:black;padding:5px 18px;border:2px solid blue;border-radius:7px}"
        val page = pages(body, css).single()
        val label = page.borders.single()
        assertEquals(-8f, label.rect.left, .01f)
        assertEquals("沙拉语正文", page.sourceText)
        val y = (label.rect.center.y - paper.top).toInt()
        pixels(page) { color ->
            assertEquals(Color.White, color(3, y))
            assertEquals(Color.Blue, color(4, y))
            assertEquals(Color.Black, color(8, y))
            assertEquals(Color.White, color(4, (label.rect.top - paper.top).toInt()))
        }
    }

    @Test
    fun 上下三边框拼接时保留外侧圆角且接缝没有横线() {
        val body = "<div class='top'>上</div><div class='bottom'>下</div>"
        val css = "div{border:2px solid black;padding:12px}" +
            ".top{border-bottom:none;border-radius:15px 15px 0 0}" +
            ".bottom{border-top:none;border-radius:0 0 15px 15px}"
        val page = pages(body, css).single()
        val (upper, lower) = page.borders.map { it.rect.translate(-paper.topLeft) }
        assertEquals(upper.bottom, lower.top)
        val left = upper.left.toInt()
        val right = upper.right.toInt() - 1
        val top = upper.top.toInt()
        val bottom = lower.bottom.toInt() - 1
        val seam = lower.top.toInt()
        pixels(page) { color ->
            for (x in listOf(left, right)) {
                assertEquals(Color.White, color(x, top))
                assertEquals(Color.White, color(x, bottom))
                assertEquals(Color.Black, color(x, seam))
            }
            assertEquals(Color.Black, color(120, top))
            assertEquals(Color.Black, color(120, bottom))
            assertTrue(color(left + 4, top + 4).red < .5f)
            assertTrue(color(right - 4, bottom - 4).red < .5f)
            for (y in seam - 2..seam + 1) assertEquals(Color.White, color(120, y))
        }
    }

    @Test
    fun 固定背景下的百分比外边距按正文内的包含块宽度计算() {
        val body = "<p>第一行<br/>第二行<br/>第三行</p>"
        val background = "body{margin:0 1%;background:url(banner.png) top center/cover no-repeat fixed}"
        val quote = "p{margin:80% 0;text-align:center;font-size:75%;line-height:130%}"
        val page = pages(body, background + quote, reader = CssReaderStyle(fontSize = 20f)).single()
        assertNotNull(page.authorPageBackgroundImage)
        assertEquals(3, page.lines.size)
        assertEquals(216f, page.contentBounds.width)
        assertEquals(216f * .98f * .8f, page.lines.first().rect.top, .1f)
        for (line in page.lines) {
            assertEquals(paper.center.x, line.rect.center.x, .1f)
            assertEquals(19.5f, line.rect.height, .1f)
        }
        assertEquals(216f * .8f, pages(body, quote).single().lines.first().rect.top, .1f)
    }

    @Test
    fun 固定底图仅在传播到画布时使用整纸且嵌套百分比仍取父盒宽度() {
        val css = "{background:url(banner.png) center/cover fixed}"
        val spacing = "section{width:60%}div{margin:25% 0;text-align:left}"
        val html = "<section><div>风</div><div>雪</div></section>"
        for (root in listOf("html", "body")) {
            val page = pages(html, root + css + spacing).single()
            val line = page.lines.first()
            assertEquals(216f, page.contentBounds.width)
            assertEquals(0f, line.rect.left, .1f)
            assertEquals(216f * .6f * .25f, line.rect.top, .1f)
            assertNotNull(page.hitTest(line.rect.center, index))
        }
        for (local in listOf("section", "html{background:white}body")) {
            assertFalse(pages(html, local + css + spacing).single().fullPageArtwork)
        }
    }

    @Test
    fun 标题负上边距可进入安全区但不拉伸背景() {
        for (margin in listOf(28, 40)) {
            val page = pages("<h1>简介</h1>", "h1{margin:-${margin}px auto 0;padding-top:45px;" +
                "width:60px;background:black;color:white;text-align:center}").single()
            pixels(page) { color ->
                assertEquals(Color.Black, color(120, 6))
                assertEquals(if (margin == 28) Color.White else Color.Black, color(120, 0))
                assertEquals(Color.White, color(80, 6))
            }
        }
    }

    @Test
    fun 纸面固定标题可绘入页眉而普通定位内容仍受正文裁剪() {
        val body = "<c><h1>ABC</h1></c><div></div><p>正文</p>"
        val style = """
            body{background:white}
            c{position:fixed;top:2px;left:20px;right:20px;display:inline-block;padding:2px}
            h1{margin:0;position:relative;font-size:18px;line-height:22px;color:red;text-align:center}
            div{position:absolute;top:-25px;left:0;width:25px;height:20px;background:blue}
        """
        val page = pages(body, style).single()
        pixels(page) { color ->
            assertTrue((4 until 30).any { y -> (75 until 165).any { x ->
                val pixel = color(x, y)
                pixel.red > .8f && pixel.green < .5f
            } })
            assertEquals(Color.White, color(19, 14))
        }
    }

    @Test
    fun 自绘会话只改纸面也会重排图片并更新负坐标命中() {
        val entries = progressBookEntries(listOf("$banner<p>A</p>"), css) +
            ("OPS/banner.png" to displayBoxPng(480, 240))
        withEpubArchiveFile(entries) { file ->
            val cache = displayBoxCacheDirectory()
            try {
                runBlocking {
                    desktopEpubFlux(cache).read(EpubReadingRequest(file)) { reader ->
                        val plain = reader.layout(216, 344)
                        assertEquals(216f, plain.data.images.single().contentRect.width)
                        val page = reader.layoutPaper(216, 344, paper)
                        val image = page.data.images.single()
                        assertEquals(Rect(-12f, -32f, 228f, 88f), image.contentRect)
                        assertEquals(assertNotNull(image.cfi), page.cfiAt(Offset(-10f, -20f)))
                    }
                }
            } finally {
                removeDisplayBoxCache(cache)
            }
        }
    }

    @Test
    fun 三边出血跨过正文内距并按纸宽等比占位() {
        val style = "body{margin:3% auto 0;padding:3%}img{width:100%}"
        val body = "$banner<p>TEXT</p>"
        val page = pages(body, "$style $css").single()
        assertEquals(Rect(-12f, -32f, 228f, 88f), page.images.single().contentRect)
        assertEquals(6.48f, page.lines.first().rect.left, .01f)
        assertEquals(94.48f, page.lines.first().rect.top, .01f)
        val normal = pages(body, style).single().images.single().contentRect
        assertEquals(6.48f, normal.left, .01f)
        assertEquals(203.04f, normal.width, .01f)
    }

    @Test
    fun 章首通栏图后的标题按图高限制百分比上移且不改变普通图() {
        val body = banner + "<h2>第1章<br/>章节标题</h2>"
        val style = "$css h2{margin:-29% 0 2em -10%;font-size:.8em;line-height:100%}"
        val reader = CssReaderStyle(fontSize = 20f)
        val page = pages(body, style, reader = reader, deferredSize = IntSize(1080, 750)).single()
        val image = page.images.single().contentRect
        assertEquals(image.bottom - image.height * .29f, page.lines.first().rect.top, .01f)
        val tall = pages(body, style, reader = reader, deferredSize = IntSize(240, 260)).single()
        assertEquals(tall.images.single().contentRect.bottom - 216f * .29f, tall.lines.first().rect.top, .01f)
        val normal = pages(body, "$style div{duokan-bleed:none}", reader = reader).single()
        assertEquals(normal.images.single().contentRect.bottom - 216f * .29f, normal.lines.first().rect.top, .01f)
    }

    @Test
    fun 负外边距章标题仅在文字越过纸边时收回版心() {
        val body = "<h2>第<b>1</b>章<br/><b> 章节标题</b></h2>"
        val css = "h2{margin:0 0 2em -5%;font-size:.8em;line-height:100%;text-indent:0;text-align:left}h2 b{font-size:1.3em}"
        val reader = CssReaderStyle(fontSize = 20f)
        val narrow = pages(body, css, paper.copy(left = -6f), reader).single()
        assertEquals(2, narrow.lines.size)
        narrow.lines.forEach { assertEquals(0f, it.rect.left, .01f) }
        val wide = pages(body, css, reader = reader).single()
        wide.lines.forEach { assertEquals(-10.8f, it.rect.left, .01f) }
        val right = pages(body, "$css h2{margin:0 -10% 0 0;text-align:right}", reader = reader).single()
        right.lines.forEach { assertEquals(216f, it.rect.right, .01f) }
    }

    @Test
    fun 负外边距正文仅在字行越过纸边时收回且保留缩进与背景() {
        val body = "<blockquote><p class='body'>${"阅读文字".repeat(10)}</p></blockquote>"
        val css = "blockquote{margin:0 20px}.body{margin:0 -2em;text-indent:2em;line-height:1.8em;background:red}"
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f, justifyUnspecifiedProse = false)
        val page = pages(body, css, reader = reader).single()
        assertEquals(40f, page.lines.first().rect.left, .01f)
        assertEquals(0f, page.lines[1].rect.left, .01f)
        assertTrue(page.lines.all { it.rect.right <= 216.1f })
        assertEquals(32f, page.lines[1].baseline - page.lines[0].baseline, .5f)
        pixels(page) { color -> assertEquals(Color.Red, color(6, 48)) }
        val short = pages("<p class='body'>A</p>", css, reader = reader).single()
        assertEquals(0f, short.lines.single().rect.left, .01f)
    }

    @Test
    fun 纯图段顶部使用作者字号且保留等比宽度和署名行高() {
        val css = "div{margin:1em auto;text-align:center}img{width:50%;height:auto}p{text-align:center;font-size:.75em;line-height:1.8em}"
        for (size in listOf(20f, 24f)) {
            val reader = CssReaderStyle(fontSize = size, lineHeightMultiplier = 1.6f)
            val page = pages("$banner<p>A</p>", css, reader = reader).single()
            assertEquals(Rect(54f, 16f, 162f, 70f), page.images.single().contentRect)
            val credit = page.lines.single()
            assertEquals(size * .75f * 1.8f, credit.rect.height + credit.textBottomTrim, .1f)
        }
    }

    @Test
    fun 图片负外边距允许链接图延伸至纸面但不触发多看出血() {
        val body = "<div><a href='#target'><img src='banner.png'/></a></div><p id='target'>A</p>"
        val page = pages(body, "body{background:#fff}div{text-align:center;margin:5% -5%}").single()
        val image = page.images.single()
        assertEquals(-10.8f, image.contentRect.left, .01f)
        assertEquals(237.6f, image.contentRect.width, .01f)
        assertEquals(118.8f, image.contentRect.height, .01f)
        for (x in listOf(-8f, 224f)) {
            assertEquals(image.cfi, assertNotNull(page.hitTest(Offset(x, 48f), index)).cfi)
        }
        assertFalse(page.hasBleed)
        pixels(page) { color ->
            assertEquals(Color.Green, color(3, 80))
            assertEquals(Color.Green, color(236, 80))
            assertEquals(Color.White, color(0, 80))
        }
    }

    @Test
    fun 图片负外边距到达纸边且尊重祖先的溢出裁剪() {
        for (overflow in listOf("visible", "hidden")) {
            val page = pages("<section>$banner</section>",
                "section{overflow:$overflow}div{margin:0 -10%}").single()
            pixels(page) { color ->
                val expected = if (overflow == "visible") Color.Green else Color.White
                assertEquals(expected, color(0, 80))
                assertEquals(expected, color(239, 80))
                assertEquals(Color.Green, color(120, 80))
            }
        }
    }

    @Test
    fun 图片负外边距只放开越界侧且普通图片仍按包含块缩放() {
        for (margin in listOf("0 0 0 -8px", "0 -8px 0 0", "0")) {
            val page = pages(banner, "div{margin:$margin}").single()
            val left = margin.endsWith("-8px")
            val right = margin.startsWith("0 -8px")
            assertEquals(if (left || right) 224f else 216f, page.images.single().contentRect.width, .01f)
            pixels(page) { color ->
                assertEquals(if (left) Color.Green else Color.White, color(7, 80))
                assertEquals(if (right) Color.Green else Color.White, color(232, 80))
            }
        }
    }

    @Test
    fun 负外边距祖先允许内部底色与点线越过版心但仍裁剪溢出内容() {
        val body = "<section><div><div class='inner'>A</div></div></section>"
        val style = "section{margin:-24px -8px 0;padding:2px}" +
            ".inner{height:48px;background:red;border:3px dotted blue;border-radius:6px}"
        val page = pages(body, style).single()
        val frame = page.borders.single()
        assertTrue(frame.marginEdges.top && frame.marginEdges.left && frame.marginEdges.right)
        assertEquals(frame.rect, page.backgrounds.single().rect)
        pixels(page) { color ->
            assertEquals(Color.Red, color(120, 24))
            assertTrue((40..180).any { x -> (10..14).any { y -> color(x, y).blue > .8f && color(x, y).red < .2f } })
            assertEquals(Color.Red, color(10, 28))
        }
        val overflow = "$style section{margin-left:-4px} .inner{margin-left:-12px}"
        pixels(pages(body, overflow).single()) { color -> assertEquals(Color.Red, color(6, 24)) }
        pixels(pages(body, "$overflow section{overflow:hidden}").single()) { color ->
            assertEquals(Color.White, color(6, 24))
            assertEquals(Color.Red, color(120, 24))
        }
    }

    @Test
    fun 负外边距文字保留版心外字形() {
        val page = pages("<p>MMMM</p>", "p{margin-left:-10px;text-indent:0;font-size:20px}").single()
        pixels(page) { color ->
            assertTrue((4..11).any { x -> (32..70).any { y -> color(x, y) != Color.White } })
        }
    }

    @Test
    fun 整宽头图跨过正文外边距但局部缩进仍限制出血() {
        val style = "$css body{margin:0 1%}"
        val page = pages("$banner<p>TEXT</p>", style).single()
        assertEquals(Rect(-12f, -32f, 228f, 88f), page.images.single().contentRect)
        assertEquals(88f, page.lines.first().rect.top, .1f)
        assertTrue(page.lines.first().rect.left >= 2f)
        pixels(page) { color ->
            assertEquals(Color.Green, color(0, 0))
            assertEquals(Color.Green, color(239, 0))
        }
        val inset = pages("$banner<p>TEXT</p>", "$style div{margin:0 4px}").single()
        assertEquals(6.16f, inset.images.single().contentRect.left, .01f)
    }

    @Test
    fun 章首满宽单图三边贴纸且正文保留内外边距() {
        val style = "$css body{margin:0 1%;padding:3% 2%}div{margin:-.5em 1em 1.8em auto}"
        val page = pages("$banner<p>TEXT</p>", style).single()
        val image = page.images.single()
        assertEquals(Rect(-12f, -32f, 228f, 88f), image.contentRect)
        assertEquals(image.cfi, assertNotNull(page.hitTest(Offset(226f, -25f), index)).cfi)
        assertEquals(6.48f, page.lines.first().rect.left, .01f)
        assertTrue(page.lines.first().rect.top > image.contentRect.bottom)
        pixels(page) { color ->
            assertEquals(Color.Green, color(0, 0))
            assertEquals(Color.Green, color(239, 0))
        }
        val middle = pages("<p>A</p>$banner", style).single()
        assertEquals(6.48f, middle.images.single().contentRect.left, .01f)
        val narrow = pages(banner, "$style img{width:80%}").single()
        assertTrue(narrow.images.single().contentRect.left > 6.48f)
    }

    @Test
    fun 章首头图抵消祖先外边距且文字和命中共用实际位置() {
        for (margin in listOf("-30%", "40px", "0")) {
            val page = pages("$banner<p>TEXT</p>", "$css div{margin:$margin -30% 0}img{margin-top:6px}").single()
            val image = page.images.single()
            assertEquals(Rect(-12f, -26f, 228f, 94f), image.contentRect)
            assertEquals(94f, page.lines.first().rect.top, .1f)
            assertEquals(image.cfi, assertNotNull(page.hitTest(Offset(226f, -25f), index)).cfi)
            assertTrue(page.hasBleed)
            assertFalse(page.fullPageArtwork)
            pixels(page) { color ->
                assertEquals(Color.White, color(0, 4))
                assertEquals(Color.Green, color(1, 7))
                assertEquals(Color.Green, color(238, 124))
                assertEquals(Color.White, color(238, 127))
            }
        }
    }

    @Test
    fun 出血限宽按整纸居中并且分隔图不回到章首() {
        val first = pages("$banner<p>A</p>", "$css img{max-width:80%}").single()
        assertEquals(Rect(12f, -32f, 204f, 64f), first.images.single().contentRect)
        val page = pages("<p>A</p>$banner<p>B</p>", css).single()
        assertTrue(page.images.single().contentRect.top >= page.lines.first().rect.bottom - .01f)
        val second = pages("<p>A</p>$banner<p>B</p>", "$css div{page-break-before:always}").last()
        assertEquals(0f, second.images.single().contentRect.top)
    }

    @Test
    fun 纯背景头图的高度包含顶部纸面留白() {
        val page = pages("<div></div><p>A</p>",
            "div{duokan-bleed:lefttopright;height:100px;background:url(banner.png) center/cover}").single()
        assertEquals(68f, page.lines.first().rect.top, .1f)
        pixels(page) { color ->
            assertEquals(Color.Green, color(2, 0))
            assertEquals(Color.Green, color(238, 99))
            assertEquals(Color.White, color(238, 100))
        }
    }

    @Test
    fun 右侧单向出血且定位祖先隔断投影() {
        val right = pages("$banner<p>A</p>", "$css div{-duokan-bleed:right;duokan-bleed:right}").single()
        assertEquals(Rect(0f, 0f, 228f, 114f), right.images.single().contentRect)
        val nested = pages("<section>$banner</section><p>A</p>",
            "section{duokan-bleed:all}div{position:relative;width:100px}img{width:100%}").single()
        assertEquals(100f, nested.images.single().contentRect.width)
        val disabled = pages("$banner<p>A</p>", "$css img{duokan-bleed:none}").single()
        assertEquals(Rect(0f, 0f, 216f, 108f), disabled.images.single().contentRect)
    }

    @Test
    fun 下出血图片紧接后文且不被移到纸面底部() {
        val page = pages("$banner<p>后文</p>", "img{width:80px;duokan-bleed:bottom}").single()
        val image = page.images.single()
        assertEquals(Rect(0f, 0f, 80f, 40f), image.contentRect)
        assertEquals(image.contentRect.bottom, page.lines.single().rect.top, .01f)
        assertEquals(image.cfi, assertNotNull(page.hitTest(Offset(40f, 10f), index)).cfi)
        pixels(page) { color ->
            assertEquals(Color.Green, color(20, 36))
            assertEquals(Color.White, color(20, 390))
        }
    }

    @Test
    fun 页中上下出血背景与边框不覆盖前后内容() {
        val body = "<section></section><div></div><section></section>"
        val style = "section{height:40px;background:blue}div{height:40px;background:red;border:2px solid green;"
        for (value in listOf("top", "bottom", "lefttopright")) {
            val page = pages(body, style + "duokan-bleed:$value}").single()
            pixels(page) { color ->
                assertEquals(Color.White, color(50, 4), value)
                assertEquals(Color.Blue, color(50, 50), value)
                assertEquals(Color(0xff008000), color(50, 72), value)
                assertEquals(Color.Red, color(50, 84), value)
                assertEquals(Color(0xff008000), color(50, 115), value)
                assertEquals(Color.White, color(50, 390), value)
                if (value == "lefttopright") assertEquals(Color.Red, color(4, 84))
            }
        }
    }

    @Test
    fun 小图只向实际贴近的边出血且双侧需要同时贴近() {
        fun image(rule: String, align: String) = pages("$banner<p>A</p>",
            "div{text-align:$align;duokan-bleed:$rule}img{width:80px}").single().images.single().contentRect
        assertEquals(Rect(0f, 0f, 80f, 40f), image("leftright", "left"))
        assertEquals(Rect(136f, 0f, 216f, 40f), image("leftright", "right"))
        assertEquals(Rect(68f, 0f, 148f, 40f), image("right", "center"))
        assertEquals(Rect(-12f, 0f, 68f, 40f), image("left", "left"))
        assertEquals(Rect(148f, 0f, 228f, 40f), image("right", "right"))
        assertEquals(Rect(0f, -32f, 80f, 8f), image("lefttopright", "left"))
    }

    @Test
    fun `多看双写法仅扩展各自一侧背景且不改变纯文字行框`() {
        val body = "<p class='left'>左侧正文</p><p class='right'>右侧正文</p><p>普通正文</p>"
        val declarations = ".left{duokan-bleed:left}.right{-duokan-bleed:right}"
        val plain = pages(body, declarations).single()
        val colored = pages(body, "$declarations .left{background:blue}.right{background:green}").single()
        assertFalse(plain.hasBleed)
        assertTrue(colored.hasBleed)
        assertEquals(plain.lines.map { it.rect }, colored.lines.map { it.rect })
        assertEquals(plain.sourceText, colored.sourceText)
        val (left, right, control) = colored.lines.map { (it.rect.center.y - paper.top).toInt() }
        pixels(plain) { color ->
            assertEquals(Color.White, color(6, left))
            assertEquals(Color.White, color(232, right))
        }
        pixels(colored) { color ->
            assertEquals(Color.Blue, color(6, left))
            assertEquals(Color.White, color(232, left))
            assertEquals(Color.White, color(6, right))
            assertEquals(Color(0xff008000), color(232, right))
            assertEquals(Color.White, color(6, control))
            assertEquals(Color.White, color(232, control))
        }
    }

    @Test
    fun 窄背景不能跨过正文空白且有顶部间距的头图保留高度() {
        val narrow = pages("<div></div><p>A</p>", "div{width:80px;height:40px;background:red;duokan-bleed:leftright}").single()
        assertFalse(narrow.hasBleed)
        pixels(narrow) { color ->
            assertEquals(Color.Red, color(20, 45))
            assertEquals(Color.White, color(110, 45))
            assertEquals(Color.White, color(4, 45))
        }
        val banner = pages("<div></div><p>A</p>",
            "div{margin-top:16px;height:100px;duokan-bleed:top;background:url(banner.png) center/cover}").single()
        assertEquals(116f, banner.lines.single().rect.top, .1f)
        pixels(banner) { color ->
            assertEquals(Color.White, color(50, 34))
            assertEquals(Color.Green, color(50, 56))
        }
    }

    @Test
    fun 放大阅读字号后单字宽卷名仍按百分比边距右浮动() {
        val css = "h1{float:right;width:1em;margin-right:32%;font-size:1.2em;line-height:1.2em}"
        val page = pages("<h1>第一卷<br/><br/>潮</h1>", css, reader = CssReaderStyle(fontSize = 20f)).single()
        val glyphs = page.lines.filter { it.rect.width > 0f }
        assertEquals(4, glyphs.size)
        glyphs.forEach {
            assertEquals(216f * .68f, it.rect.right, .1f)
            assertEquals(24f, it.rect.width, .1f)
        }
    }

    @Test
    fun 浮动章标与含清除块的双行章号并排且文字留在色块内() {
        val body = """<p class="badge">剑来</p><div class="number"><p>第一章</p><p>Jian Lai</p>
            <div style="clear:both"></div></div><div style="clear:both"></div><p>惊蛰</p>"""
        val css = """
            body{margin:0 1%}
            .badge{float:left;background:red;color:white;width:3em;height:.8em;font-size:.4em;
                line-height:130%;padding:3px 5px;margin-right:3px;text-align:right;duokan-bleed:left}
            .number{float:left;width:40%;border-left:1px solid black}
            .number p{font-size:.6em;line-height:100%;margin-left:3px}
        """
        val page = pages(body, css, reader = CssReaderStyle(fontSize = 20f)).single()
        val badge = page.backgrounds.single().rect
        val divider = page.borders.single().rect
        val (name, number, english, title) = page.lines
        assertEquals(badge.right + 3f, divider.left, .1f)
        assertEquals(number.rect.left, english.rect.left, .1f)
        assertTrue(number.rect.left > divider.left)
        assertTrue(name.rect.top >= badge.top && name.rect.bottom <= badge.bottom + .01f)
        assertTrue(title.rect.top >= divider.bottom)
        pixels(page) { color -> assertEquals(Color.Red, color(1, 36)) }
    }

    @Test
    fun 单字宽浮动段落随字号缩放并按作者行距从右向左分列() {
        val css = "div p{float:right;width:1em;font-size:.975em;line-height:1.1em;margin:2em .3em 0 0}"
        val body = "<div><p>天地万物</p><p>光阴过客</p><p>古往今来</p></div>"
        val page = pages(body, css, reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 1.6f)).single()
        assertEquals("天地万物光阴过客古往今来", page.sourceText)
        val columns = page.lines.groupBy { it.rect.left }.values.toList()
        assertEquals(3, columns.size)
        assertTrue(columns.zipWithNext().all { (a, b) -> a.first().rect.left > b.first().rect.left })
        for (column in columns) {
            assertEquals(4, column.size)
            assertEquals(19.5f * 1.1f, column[1].rect.top - column[0].rect.top, .1f)
        }
    }

    @Test
    fun 竖排标题按内容盒居中并保留内边距() {
        val css = """
            html,body{height:100%}
            h1{display:flex;justify-content:center;align-items:center;writing-mode:vertical-rl;
                height:100vh;width:100%;margin:0 auto;padding:20px 0;text-align:center;font-size:2em;line-height:1.8}
        """
        val result = pages("<h1>上册</h1>", css)
        assertEquals(1, result.size)
        val page = result.single()
        assertEquals("上册", page.sourceText)
        val line = page.lines.single()
        assertEquals(CssWritingMode.VerticalRl, line.writingMode)
        assertEquals(108f, line.rect.center.x, .1f)
        assertEquals(192f, line.rect.center.y, .1f)
        assertEquals(2, line.verticalGlyphs.size)
        assertTrue(line.verticalGlyphs.first().rect.top < line.verticalGlyphs.last().rect.top)
        assertEquals(listOf("上册", "第一章"), pages("<h1>上册</h1><p>第一章</p>", css).map { it.sourceText })
    }

    @Test
    fun 单行弹性盒保留内容区居中且底部内边距不独占续页() {
        for (tag in listOf("body", "h1")) {
            val text = if (tag == "body") "<div>版权信息</div>" else "<h1>版权信息</h1>"
            val css = "$tag{display:flex;align-items:center;justify-content:center;height:100vh;" +
                "padding:20px 0;font-size:20px;background:url(banner.png) center/cover no-repeat}"
            val fitted = pages(text, "$css $tag{box-sizing:border-box}").single()
            assertEquals(172f, fitted.tableLines.single().rect.center.y, .1f)
            val content = pages(text, css)
            assertEquals(1, content.size)
            assertEquals("版权信息", content.single().sourceText)
            val line = content.first().tableLines.single()
            assertEquals(192f, line.rect.center.y, .1f)
            assertNotNull(content.first().hitTest(line.rect.center, index))
            assertEquals(2, pages(text, "$css $tag{height:150vh}").size)
        }
    }

    @Test
    fun 普通单行弹性块收尾后下一段正文正常换页() {
        val css = "section{display:flex;height:100vh;padding:20px;align-items:center}"
        val pages = pages("<section><div>卷一</div></section><p>正文</p>", css)
        assertEquals(listOf("卷一", "正文"), pages.map { it.sourceText })
        assertEquals(192f, pages.first().tableLines.single().rect.center.y, .1f)
        assertEquals(0f, pages.last().lines.single().rect.top, .1f)
    }

    @Test
    fun 弹性组件使用自然行高且祖先和局部声明优先于阅读倍率() {
        val html = "<section><div><div>甲</div><div>乙</div><p>丙</p></div></section><p>丁</p>"
        val css = "section{display:flex}section>div{display:flex;flex-direction:column}" +
            "div>div{font-size:24px}div>div+div{font-size:16px}div>p{font-size:12px;line-height:1.5}"
        val reader = CssReaderStyle(fontSize = 20f, lineHeightMultiplier = 2f)
        fun heights(extra: String) = pages(html, css + extra, reader = reader).single().let { page ->
            (page.tableLines + page.lines).map { it.rect.height + it.textBottomTrim }
        }
        val natural = heights("section{line-height:normal}")
        assertEquals(natural, heights(""))
        assertEquals(18f, natural[2], .1f)
        assertEquals(40f, natural[3], .1f)
        assertEquals(listOf(48f, 32f, 18f, 40f), heights("body{line-height:2}"))
    }

    @Test
    fun 纵向弹性信息页的顶部内边距计入整页最小高度() {
        val css = "body{display:flex;flex-direction:column;align-items:center;min-height:100vh;" +
            "box-sizing:border-box;padding-top:25%;background:url(banner.png) center/cover no-repeat}"
        val rows = listOf("书名", "作者", "译者", "制作", "说明")
        fun render(lines: List<String>) = pages(
            lines.joinToString("", "<div>", "</div>") { "<div>$it</div>" }, "$css div { line-height: 24px }",
        )
        val page = render(rows).single()
        assertEquals("书名作者译者制作说明", page.sourceText)
        assertEquals(54f, page.tableLines.first().rect.top, .1f)

        val long = render(rows + rows + rows)
        assertEquals(2, long.size)
        assertTrue(long.all { it.sourceText.isNotBlank() })
        assertEquals(page.sourceText.repeat(3), long.joinToString("") { it.sourceText })
    }

    @Test
    fun 独立整页背景覆盖纸面但普通容器保留版心裁剪() {
        val content = "<div><h1>TEXT</h1></div>"
        val cover = "div{display:flex;align-items:center;justify-content:center;height:100vh;color:white;" +
            "background:url(banner.png) center/cover no-repeat}"
        val page = pages(content, cover).single()
        assertEquals(allEdges, page.backgrounds.single().bleed)
        assertEquals(page.contentBounds, page.backgrounds.single().rect)
        assertTrue(page.isStandaloneBackground)
        assertFalse(page.fullPageArtwork)
        val line = page.tableLines.single()
        assertNotNull(page.hitTest(line.rect.center, index))
        assertEquals(page.contentBounds.center.x, line.rect.center.x, .5f)
        assertEquals(page.contentBounds.center.y, line.rect.center.y, .5f)
        pixels(page) { color ->
            assertTrue((170..240).any { y -> (60..180).any { x -> color(x, y) == Color.White } })
            for (x in listOf(1, 238)) for (y in listOf(1, 398)) assertEquals(Color.Green, color(x, y))
        }
        assertTrue(pages(content, "$cover div{margin:0 auto}").single().isStandaloneBackground)
        assertFalse(pages("$content<p>后文</p>", cover).first().hasBleed)
        assertFalse(pages("<section>$content</section>", cover).first().hasBleed)
        for (extra in listOf("width:80%", "height:120px", "border-radius:12px", "height:200vh",
            "background-size:contain", "transform:translateX(1px)", "margin:1px", "clip-path:inset(5%)")) {
            val cards = pages(content, "$cover div{$extra}")
            assertTrue(cards.none { it.hasBleed }, extra)
        }
    }

    @Test
    fun 出血容器的子标题不继承且普通图保持正文裁剪() {
        val page = pages("<div><h1>X</h1></div><p>A</p>",
            "div{background:blue;duokan-bleed:lefttopright}h1{width:50px;background:red}").single()
        pixels(page) { color ->
            assertEquals(Color.Blue, color(1, 1))
            assertEquals(Color.Blue, color(238, 33))
            assertEquals(Color.Red, color(52, 34))
        }
        val plain = pages("$banner<p>A</p>", "img{width:100%}").single()
        assertFalse(plain.hasBleed)
        pixels(plain) { assertEquals(Color.White, it(1, 36)) }
    }

    @Test
    fun 连续滚动按整纸宽度出血且切片首行不被裁去() {
        val bounds = Rect(-12f, 0f, 228f, 344f)
        val pages = pages("$banner<p>TEXT</p>", css, bounds)
        val segment = ScrollChapterLayout.fromPages(0, pages).segments.single()
        assertEquals(Rect(-12f, 0f, 228f, 120f), segment.content.images.single().contentRect)
        assertEquals(120f, segment.content.lines.first().rect.top, .1f)
        assertNotNull(segment.content.hitTest(Offset(-10f, 1f), index))
    }

    @Test
    fun 全向出血占满四角且单侧背景不会侵入另一侧() {
        val content = "<div>TEXT</div>"
        val style = "div{margin:10px;height:50px;background:green;"
        val green = Color(0xff008000)
        pixels(pages(content, style + "duokan-bleed:all}").single()) { color ->
            for (x in listOf(1, 238)) for (y in listOf(1, 398)) assertEquals(green, color(x, y))
        }
        pixels(pages(content, style + "duokan-bleed:right}").single()) { color ->
            assertEquals(green, color(238, 45))
            assertEquals(Color.White, color(238, 36))
            assertEquals(Color.White, color(1, 45))
        }
    }

    @Test
    fun 视口长度保留分隔符并跳过标识符和资源内部的数字() {
        val viewport = CssViewport(IntSize(200, 400))
        val rules = (0 until 1024).joinToString("") { ".c$it {background-color:#abcdef}" }
        assertEquals(rules, viewport.resolve(rules))
        val raw = "10vw,+.5SVH/-25dVmin; a10vh .x-2vw #v3vw 1vw2 2vw_ 1.2.3vh"
        assertEquals("20.0px,2.0px/-50.0px; a10vh .x-2vw #v3vw 1vw2 2vw_ 1.2.3vh", viewport.resolve(raw))
        val skipped = "/* 4vw */25vw '5vh'10vh url(8vmin)50lvmax"
        assertEquals("/* 4vw */50.0px '5vh'40.0px url(8vmin)200.0px", viewport.resolve(skipped))
    }

    @Test
    fun 视口单位仅换算长度并保留图片路径及字符串() {
        val viewport = CssViewport(IntSize(216, 344))
        val data = "url(data:image/png;base64," + "A".repeat(32_768) + ") /* 10vw */"
        assertEquals("$data 344.0px", viewport.resolve("$data 100vh"))
        val raw = "url('a/10vh.png') 50vw 25vh / 100vmin 100vmax '10vw'"
        assertEquals("url('a/10vh.png') 108.0px 86.0px / 216.0px 344.0px '10vw'", viewport.resolve(raw))
        val page = pages("<div style='height:100vh;background:url(banner.png) center/cover'></div>", "").single()
        assertFalse(page.fullPageArtwork)
        pixels(page) { assertEquals(Color.White, it(238, 398)) }
    }

    private fun pages(
        body: String, styles: String, bounds: Rect = paper,
        reader: CssReaderStyle? = null, deferredSize: IntSize? = null,
    ): List<ReaderPage> {
        val css = "html,body,div,h1,p,section,img{margin:0;padding:0} $styles"
        lateinit var result: List<ReaderPage>
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            index = ChapterCfiIndex(chapter)
            val styled = prepareStyledChapter(chapter, 16f, null, reader, book::readResource, null, {},
                CssViewport(IntSize(216, 344)))
            result = paginateChapterWithImageMetadata(chapter, styled.root, 216, 344, measurer,
                checkCancellation = {}, paperBounds = bounds, layoutContract = ChapterLayoutContract.FrozenPublication,
                imageMetadataFor = { path -> deferredSize?.let { EpubImageMetadata(path, true, true, it) } },
            ) { if (deferredSize == null) tile else null }
        }
        return result
    }

    private fun pixels(page: ReaderPage, verify: ((Int, Int) -> Color) -> Unit) {
        Surface.makeRasterN32Premul(240, 400).use { surface ->
            val palette = ReaderPaintPalette(Color.White, Color.Black)
            val paint = prepareReaderPagePaint(page, palette, Rect(4f, 10f, 236f, 390f))
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 400f)) {
                drawPaperPage(page, 0f, -paper.topLeft, paint)
            }
            Bitmap().use { pixels ->
                check(pixels.allocPixels(surface.imageInfo))
                surface.makeImageSnapshot().use { check(it.readPixels(pixels)) }
                verify { x, y -> Color(pixels.getColor(x, y)) }
            }
        }
    }
}
