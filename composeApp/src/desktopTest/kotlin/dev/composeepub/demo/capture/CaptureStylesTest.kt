package dev.composeepub.demo.capture

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.drawReaderPage
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

class CaptureStylesTest {
    @Test
    fun 横排词距取自正式字形框且索引按行内UTF16计数() {
        val text = "𠀀AVATAR To."
        render("<p>$text</p>", "p{font-size:16px;text-align:left}", text) { data, pages ->
            val captured = data.records("pages").single().records("lines").single()
            val words = (captured["typographyDiagnostics"] as Map<*, *>).records("wordCenters")
            val line = pages.single().lines.single()
            assertEquals(listOf(listOf(2, 8), listOf(9, 11)), words.map { it["layoutRange"] })
            assertEquals(line.textLayout.getBoundingBox(line.layoutStart + 2).center.x, words.first()["firstX"])
            assertEquals(line.textLayout.getBoundingBox(line.layoutStart + 7).center.x, words.first()["lastX"])
        }
    }

    @Test
    fun `无单位行高按子字号计算且固定像素与正常行高不参与乘法`() {
        render("<p>A<span>B</span><em>C</em><strong>D</strong></p>",
            "p{line-height:1.6} span{font-size:20px} em{line-height:27.125px} strong{line-height:normal}", "ABCD") { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            val heights = line.records("runs").map { (it["style"] as Map<*, *>)["lineHeight"] }
            assertEquals(listOf<Number?>(28.8, 32.0, 27.125f, null), heights)
            assertTrue(encodeJson(data).contains("\"lineHeight\": 28.8,"))
        }
    }

    @Test
    fun `阅读字号覆盖保留相对字号乘积与上下边距投影的双精度结果`() {
        render("<h1>标题</h1>", "h1{font-size:1.35em;margin:0.6em 0 1em}", "标题",
            CssReaderStyle(fontSize = 22f, lineHeightMultiplier = 1.6f)) { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            val size = 22.0 * 1.35
            for (item in listOf(line) + line.records("runs")) {
                val style = item["style"] as Map<*, *>
                assertEquals(size, style["fontSize"])
                assertEquals(size, style["usedFontSize"])
                assertEquals(size * 1.6, style["lineHeight"])
                assertEquals(size, (style["margin"] as List<*>)[3])
            }
        }
    }

    @Test
    fun 整章竖排长段按版心高度断列并保留真实注音区间() {
        val pair = "<ruby>山<rt>a</rt></ruby><ruby>川<rt>b</rt></ruby>"
        val tail = "海".repeat(30)
        render("<p>$pair$tail</p>", "body{writing-mode:vertical-rl;margin:0 8px} p{font-size:18px}",
            "山川$tail") { data, pages ->
            val lines = pages.single().lines
            assertEquals(2, lines.first().verticalRubies.size)
            assertTrue(lines.zipWithNext().all { (a, b) -> a.rect.left >= b.rect.right && a.rect.top == b.rect.top })
            val records = data.records("pages").single().records("lines")
            val runs = records.first().records("runs")
            assertEquals(listOf(0, 1), runs.first()["displayRange"])
            assertEquals(listOf(0f, 0f, 0f, 0f), (runs.first()["style"] as Map<*, *>)["margin"])
        }
    }

    @Test
    fun `局部竖排重分列保留原生区间且普通列按实际注音划界`() {
        val pair = "<ruby>山<rt>a</rt></ruby><ruby>川<rt>b</rt></ruby>"
        for (tail in listOf("", "海".repeat(30))) {
            render("<p>$pair$tail</p>", "body{margin:0 8px} p{writing-mode:vertical-rl;font-size:18px}", "山川$tail") { data, pages ->
                val line = pages.first().lines.first()
                val records = data.records("pages").flatMap { it.records("lines") }
                assertEquals(if (tail.isEmpty()) 2 else 0, line.verticalRubies.size)
                if (tail.isNotEmpty()) {
                    assertTrue(records.all { it.records("runs").isEmpty() && it.records("layoutRuns").isNotEmpty() })
                }
                val runs = records.first().records(if (tail.isEmpty()) "runs" else "layoutRuns")
                assertEquals(listOf(0, if (tail.isEmpty()) 1 else 2), runs.first()["displayRange"])
                assertEquals(listOf(0f, 0f, 0f, 0f), (runs.first()["style"] as Map<*, *>)["margin"])
            }
        }
    }

    @Test
    fun `容器按内容框替换祖先投影且嵌套行内文字保留自己的盒`() {
        render("<div><p>A<span>B</span>C</p></div>",
            "body{margin:0 10px} div{margin-left:5px;width:calc(100% - 30px);padding:2px;border:1px solid}" +
                "p{margin:3px 4px 6px 7px} span{margin:1px}", "ABC") { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            val margin = listOf(25.0, 3.0, 36.0, 6.0)
            assertEquals(margin, (line["style"] as Map<*, *>)["margin"])
            assertEquals(listOf(margin, listOf(1f, 1f, 1f, 1f), margin),
                line.records("runs").map { (it["style"] as Map<*, *>)["margin"] })
        }
    }

    @Test
    fun `生成文字与显式同色行内节点按来源区分且换行符不占显示区间`() {
        render("<p><span>A</span><span>B</span><br/>C</p>",
            "body{margin:0 8px} span{color:black} p::before{content:'序';color:red;margin:2px}", "AB\nC") { data, _ ->
            val lines = data.records("pages").single().records("lines")
            val runs = lines.first().records("runs")
            assertEquals(listOf(listOf(0, 1), listOf(1, 2), listOf(2, 3)), runs.map { it["displayRange"] })
            assertEquals(listOf(2f, 2f, 2f, 2f), (runs.first()["style"] as Map<*, *>)["margin"])
            assertEquals(listOf(8.0, 0.0, 8.0, 0.0), (lines.last()["style"] as Map<*, *>)["margin"])
        }
    }

    @Test
    fun `无声明链接和脚注继承段落区间且生成文字跟随显示坐标`() {
        render("<p>甲<a href='#n'>乙</a><i></i><span id='n'>丙</span>丁</p>",
            "p{margin:4px} i{display:inline-block;width:10px;height:10px} p::after{content:'尾';color:red}", "甲乙丙丁") { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            assertEquals("甲乙丙丁尾", line["displayText"])
            // 合成宋体只覆盖首字，后续未声明样式的链接和脚注共用回退字体。
            val runs = line.records("runs")
            assertEquals(listOf(listOf(0, 1), listOf(1, 4), listOf(4, 5)), runs.map { it["displayRange"] })
            assertEquals(listOf("builtin_song", "builtin_hei", "builtin_hei"), runs.map { (it["style"] as Map<*, *>)["fontFamily"] })
            assertEquals(4, line.records("generated").single()["at"])
            assertEquals(listOf(4f, 4f, 4f, 4f), (runs[1]["style"] as Map<*, *>)["margin"])
        }
    }

    @Test
    fun 长盒独占宿主行时采集分离行页锚点并保留阅读定位() {
        val css = ".wide{display:inline-block;width:320px}"
        val box = "<span class='wide'>甲乙</span>"
        render("<p>$box</p>", css, "甲乙") { data, pages ->
            val page = pages.single()
            val record = data.records("pages").single()
            val line = record.records("lines").single()
            assertEquals("", line["displayText"])
            for (key in listOf("startCfi", "endCfi")) {
                assertNull(line[key])
                assertNull(record[key])
            }
            val anchor = assertNotNull(page.inlineBoxes.single().contentCfi)
            assertEquals(anchor, record.records("objects").single()["cfi"])
            assertEquals(anchor, page.firstCfi)
            assertEquals(page.tableLines.single().endCfi, page.endCfi)
        }
        render("<p>${box}正文$box</p>", css, "甲乙正文甲乙") { data, pages ->
            val record = data.records("pages").single()
            val text = pages.single().lines[1]
            assertEquals(listOf("", "正文", ""), record.records("lines").map { it["displayText"] })
            assertEquals(text.firstCfi, record["startCfi"])
            assertEquals(text.endCfi, record["endCfi"])
        }
    }

    @Test
    fun 行尾长盒不替代宿主文字的结束锚点() {
        render("<p>前<span>甲乙</span></p>", "span{display:inline-block;width:280px}", "前甲乙") { data, pages ->
            val page = pages.single()
            val record = data.records("pages").single()
            val line = record.records("lines").single()
            assertEquals("前", line["displayText"])
            assertEquals(page.firstCfi?.replaceAfterLast(":", "1)"), line["endCfi"])
            assertEquals(line["endCfi"], record["endCfi"])
            assertEquals(page.tableLines.single().endCfi, page.lines.single().endCfi)
        }
    }

    @Test
    fun `空行内盒保留元素命中且采集不伪造文字锚点`() {
        render("<p>前<span id='mark'></span>后</p>",
            "body{margin:0 8px} #mark{display:inline-block;width:19px;height:19px;margin:0 4px;color:red}", "前后") { data, pages ->
            val page = pages.single()
            val runs = data.records("pages").single().records("lines").single().records("runs")
            assertTrue(runs.isNotEmpty() && runs.all {
                (it["style"] as Map<*, *>)["margin"] == listOf(8.0, 0.0, 8.0, 0.0)
            })
            val box = page.inlineBoxes.single()
            assertNotNull(box.cfi)
            val record = data.records("pages").single().records("objects").single()
            assertEquals("inlineBox", record["kind"])
            assertTrue(record.containsKey("cfi"))
            assertNull(record["cfi"])
            assertEquals(listOf(box.rect.left, box.rect.top, box.rect.width, box.rect.height), record["rect"])
            val style = record["style"] as Map<*, *>
            assertEquals(0xffff0000L, style["colorArgb"])
            assertEquals(listOf(4f, 0f, 4f, 0f), style["margin"])
        }
    }

    @Test
    fun `正式样式和真实lease补齐有效字号字重字族并合并绘制颜色覆盖`() {
        render("<p><strong>A<span style='font-size:1.25em'>B</span>C</strong>D</p>",
            "p {font-size:18.4px;line-height:29.44px;margin:3px 5px 7px 11px;padding:2px}", "ABCD") { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            val style = line["style"] as Map<*, *>
            assertEquals(18.4f, style["fontSize"])
            assertEquals(18.4f, style["usedFontSize"])
            assertEquals(listOf(11f, 3f, 5f, 7f), style["margin"])
            assertEquals(listOf(2f, 2f, 2f, 2f), style["padding"])
            assertEquals("builtin_song", style["fontFamily"])
            assertEquals(listOf("builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"), style["fontFallback"])
            val runs = line.records("runs")
            assertEquals(listOf(listOf(0, 1), listOf(1, 2), listOf(2, 3), listOf(3, 4)), runs.map { it["displayRange"] })
            assertEquals(listOf(700, 700, 700, 400), runs.map { (it["style"] as Map<*, *>)["fontWeight"] })
            assertEquals(listOf(18.4f, 23f, 18.4f, 18.4f), runs.map { (it["style"] as Map<*, *>)["usedFontSize"] })
            assertEquals(listOf("serif"), style["fontFamilies"])
            // 合成宋体只覆盖 A，后续字符进入下一族，不能用父节点的 serif 覆盖回退记录。
            val requests = listOf("builtin_song", "builtin_hei", "builtin_hei", "builtin_hei")
            assertEquals(requests.map { listOf(it) }, runs.map { (it["style"] as Map<*, *>)["fontFamilies"] })
            assertEquals(requests, runs.map { (it["style"] as Map<*, *>)["fontFamily"] })
            assertTrue(runs.all { it["baselineShift"] == 0f })
            assertTrue(runs.all { (it["style"] as Map<*, *>)["colorArgb"] == 0xff000000L })
        }
    }

    @Test
    fun `两端对齐跨度保留于layoutSpans而计算样式仍来自正式节点`() {
        render("<p>甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲</p>",
            "p {font-size:18px;line-height:28.8px;text-align:justify;word-spacing:2px}", "甲".repeat(20)) { data, _ ->
            val lines = data.records("pages").flatMap { it.records("lines") }
            assertTrue(lines.size > 1)
            for (line in lines) {
                val style = line["style"] as Map<*, *>
                assertEquals("justify", style["textAlign"])
                assertEquals(2f, style["wordSpacing"])
                assertEquals(0f, style["letterSpacing"])
                assertTrue(line.records("layoutSpans").isNotEmpty())
                assertEquals(1, line.records("runs").size)
            }
        }
    }

    @Test
    fun `采集入口使用正式FrozenPublication投影未声明正文两端对齐而显式left保留`() {
        val body = "<p>甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲甲</p>"
        render(body, "p {font-size:18px;line-height:28.8px}", "甲".repeat(20)) { data, _ ->
            val styles = data.records("pages").flatMap { it.records("lines") }.map { it["style"] as Map<*, *> }
            assertTrue(styles.isNotEmpty())
            assertTrue(styles.all { it["textAlign"] == "justify" })
        }
        render(body, "p {font-size:18px;line-height:28.8px;text-align:left}", "甲".repeat(20)) { data, _ ->
            val styles = data.records("pages").flatMap { it.records("lines") }.map { it["style"] as Map<*, *> }
            assertTrue(styles.isNotEmpty())
            assertTrue(styles.all { it["textAlign"] == "left" })
        }
    }

    @Test
    fun `实际绘制颜色覆盖原主题字色且原始TLR和几何保持`() {
        render("<p>HHHH</p>", "p {font-size:48px;line-height:64px}", "HHHH") { data, pages ->
            val page = pages.single()
            val original = page.lines.single().textLayout
            val raw = Surface.makeRasterN32Premul(320, 180).use { surface ->
                CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(320f, 180f)) {
                    drawRect(Color.White)
                    drawReaderPage(page)
                }
                surface.makeImageSnapshot().use { image ->
                    checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { ImageIO.read(it.bytes.inputStream()) }
                }
            }
            assertTrue((0 until raw.height).any { y -> (0 until raw.width).any { x -> raw.getRGB(x, y) == 0xff24211e.toInt() } })
            val output = File.createTempFile("capture-palette-", ".png")
            try {
                paintPng(page, output, Size(352f, 212f))
                val painted = ImageIO.read(output)
                assertEquals(0xffffffff.toInt(), painted.getRGB(0, 0))
                var black = 0
                for (y in 0 until painted.height) for (x in 0 until painted.width) {
                    if (painted.getRGB(x, y) == 0xff000000.toInt()) black++
                    assertFalse(painted.getRGB(x, y) == 0xff24211e.toInt())
                }
                assertTrue(black > 0)
                assertTrue(page.lines.single().textLayout === original)
                val line = data.records("pages").single().records("lines").single()
                assertEquals(0xff000000L, (line["style"] as Map<*, *>)["colorArgb"])
            } finally { output.delete() }
        }
    }

    @Test
    fun `作者整纸底色下显式白字与透明字不被采集palette伪装`() {
        render("<p>A<span style='color:transparent'>B</span></p>",
            "body {background:#123456;color:white} p {font-size:32px}", "AB") { data, pages ->
            assertNotNull(pages.single().authorPageBackground)
            val runs = data.records("pages").single().records("lines").single().records("runs")
            assertEquals(listOf(0xffffffffL, 0L), runs.map { (it["style"] as Map<*, *>)["colorArgb"] })
        }
    }

    @Test
    fun `脚注整行链接和混色行保留段落继承色且占位符不染链接色`() {
        render("<p><a href='#n'>甲</a><br/>乙<a href='#n'>丙<span></span>丁</a></p>",
            "body{color:#2b4857} a{color:#8b3f27} span{display:inline-block;width:16px;height:16px}", "甲\n乙丙丁") { data, _ ->
            val lines = data.records("pages").single().records("lines")
            val base = 0xff2b4857L
            val link = 0xff8b3f27L
            assertEquals(listOf(base, base), lines.map { it.colorArgb() })
            assertEquals(listOf(link), lines.first().records("runs").map { it.colorArgb() })
            val last = lines.last()
            assertEquals("乙丙\uFFFC丁", last["layoutText"])
            assertEquals(listOf(base, link, base, link), last.records("layoutRuns").map { it.colorArgb() })
            assertEquals("乙丙丁", last["displayText"])
            assertEquals(listOf(listOf(0, 1), listOf(1, 3)), last.records("runs").map { it["displayRange"] })
            assertEquals(listOf(base, link), last.records("runs").map { it.colorArgb() })
        }
    }

    @Test
    fun `上标图片占位符使用宿主字号且保留旁边上标和原测量字号`() {
        render("<p>前<sup>注<a href='#n'><img src='missing.png'/></a></sup>后</p>",
            "p{font-size:20px} sup{font-size:70%} img{width:12px;height:12px}", "前注\uFFFC后") { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            fun sizes(key: String) = line.records(key).map { (it["style"] as Map<*, *>)["usedFontSize"] }
            assertEquals(listOf(20f, 14f, 14f, 20f), sizes("layoutRuns"))
            // 占位符与后面的同字体正文共用区间，前面的上标文字独立。
            assertEquals(listOf(listOf(0, 1), listOf(1, 2), listOf(2, 4)), line.records("runs").map { it["displayRange"] })
            assertEquals(listOf(20f, 14f, 20f), sizes("runs"))
        }
    }

    @Test
    fun `阿拉伯文行内方向继承最近的CSS声明且保留原生dir提示`() {
        render("<p>س<bdi dir='ltr'>AB</bdi><span><bdi dir='rtl'>CD</bdi></span><bdi class='latin' dir='rtl'>EF</bdi></p>",
            "p{direction:rtl} span,.latin{direction:ltr}", "سABCDEF") { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            fun directions(key: String) = line.records(key).flatMap { run ->
                val range = run["displayRange"] as List<*>
                List((range[1] as Int) - (range[0] as Int)) { (run["style"] as Map<*, *>)["direction"] }
            }
            assertEquals(true, line["rtl"])
            assertEquals(listOf("rtl", "rtl", "rtl", "ltr", "ltr", "ltr", "ltr"), directions("runs"))
            assertEquals(listOf("rtl", "ltr", "ltr", "rtl", "rtl", "ltr", "ltr"), directions("layoutRuns"))
        }
    }

    @Test
    fun `竖排区间按字形绘制色区分主题色与同值作者色`() {
        render("<p>甲<span>乙</span>丙</p>", "body{writing-mode:vertical-rl} span{color:#24211e}", "甲乙丙") { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            val colors = listOf(0xff000000L, 0xff24211eL, 0xff000000L)
            assertEquals(0xff000000L, line.colorArgb())
            assertEquals(colors, line.records("glyphs").map { it.colorArgb() })
            assertEquals(colors, line.records("runs").map { it.colorArgb() })
        }
    }

    @Test
    fun `竖排glyph和注音采集同一正式palette绘制后的颜色`() {
        render("<p>甲乙</p>", "body {writing-mode:vertical-rl} p {font-size:18px;line-height:28px}", "甲乙") { data, _ ->
            val glyphs = data.records("pages").flatMap { it.records("lines") }.flatMap { it.records("glyphs") }
            assertTrue(glyphs.isNotEmpty())
            assertTrue(glyphs.all { (it["style"] as Map<*, *>)["colorArgb"] == 0xff000000L })
            assertTrue(glyphs.all { (it["style"] as Map<*, *>)["fontSize"] == null })
        }
        render("<p><ruby>甲<rt>A</rt></ruby>乙</p>", "p {font-size:18px;line-height:28px}", "甲乙") { data, _ ->
            val ruby = data.records("pages").flatMap { it.records("objects") }.single { it["kind"] == "ruby" }
            assertEquals(0xff000000L, (ruby["style"] as Map<*, *>)["colorArgb"])
        }
    }

    @Test
    fun `缺少生产字段和包含块尺寸时如实导出不支持且保留原始baseline倍率`() {
        render("<p>A<sup>B</sup>C</p>",
            "p {margin-left:10%;padding-left:calc(2% + 1px);text-decoration:underline}", "ABC") { data, _ ->
            val line = data.records("pages").single().records("lines").single()
            val style = line["style"] as Map<*, *>
            assertEquals("auto", style["textJustify"])
            assertNull((style["margin"] as List<*>)[0])
            assertNull((style["padding"] as List<*>)[0])
            assertEquals("underline", style["textDecoration"])
            assertTrue(line.records("runs").any { it["baselineShift"] == null })
            assertTrue(line.records("layoutSpans").any { (it["style"] as Map<*, *>)["baselineShiftMultiplier"] != null })
            val limitations = data["unsupportedStyleFields"] as List<*>
            assertTrue(limitations.any { it.toString().contains("baselineShift") })
            assertTrue(limitations.none { it.toString().contains("textJustify") })
            assertTrue(limitations.any { it.toString().contains("包含块") })
        }
    }

    @Test
    fun `采集从正式计算值投影全部textJustify模式`() {
        for ((mode, expected) in listOf("auto" to "auto", "normal" to "auto", "none" to "auto",
            "inter-word" to "interWord", "inter-character" to "interCharacter", "distribute" to "distribute", "justify-all" to "justifyAll")) {
            render("<p>山川海河暮云归鸟</p>", "p{text-align:justify;text-justify:$mode}", "山川海河暮云归鸟") { data, _ ->
                val styles = data.records("pages").flatMap { it.records("lines") }.map { it["style"] as Map<*, *> }
                assertTrue(styles.isNotEmpty())
                assertTrue(styles.all { it["textJustify"] == expected })
                assertTrue((data["unsupportedStyleFields"] as List<*>).none { it.toString().contains("textJustify") })
            }
        }
    }

    private fun render(
        body: String, css: String, expected: String, reader: CssReaderStyle? = null,
        test: (CaptureJson, List<ReaderPage>) -> Unit,
    ) {
        withEpubBook(progressBookEntries(listOf(body), "html,body,p {margin:0;padding:0} body {font-family:serif}" + css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 18f, baseLineHeight = null,
                readerStyle = reader, loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val supply = ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("probe-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes }
            val platform = desktopReaderFontPlatform(supply)
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val projected = captureProjectedChapter(styled)
                val pages = book.paginateCaptureChapter(chapter, projected, IntSize(320, 180),
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve)
                val styles = CaptureStyles(projected, lease::resolutionFor, contentWidth = 320)
                val captured = captureChapter(chapter, pages, styles) { _, _ -> }
                assertEquals(expected, captured["sourceText"])
                assertEquals(expected.length, captured["utf16Length"])
                val cfi = ChapterCfiIndex(chapter)
                for (page in pages) {
                    assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
                    assertNotNull(cfi.resolve(assertNotNull(page.endCfi)))
                }
                test(captured, pages)
            } finally { lease.close(); fonts.close() }
        }
    }
}

private fun Map<*, *>.records(key: String): List<Map<*, *>> = (this[key] as List<*>).map { it as Map<*, *> }

private fun Map<*, *>.colorArgb() = (this["style"] as Map<*, *>)["colorArgb"] as Long?
