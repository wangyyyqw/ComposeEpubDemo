import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import dev.composeepub.engine.EpubBorderStyle
import dev.composeepub.engine.EpubLinkResult
import dev.composeepub.engine.EpubMarkerKind
import dev.composeepub.engine.EpubPageData
import dev.composeepub.engine.EpubPagePaint
import dev.composeepub.engine.EpubPalette
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubWritingMode
import dev.composeepub.engine.desktopEpubEngine
import dev.composeepub.engine.read
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class PageDataTest {
    @Test
    fun 行框与原文映射跟随正文和滚动切片() = withFixture(
        firstBody = "<p>山😀<b>海</b><br/>灯塔</p>",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val page = book.layout(320, 360)
                    val data = page.data
                    assertEquals(page.sourceText.length, data.endOffset - data.firstOffset)
                    assertEquals(book.chapterIndex, data.chapterIndex)
                    val first = data.lines.first()
                    assertEquals(EpubWritingMode.HorizontalTb, first.writingMode)
                    assertTrue(first.baseline in first.rect.top..first.rect.bottom)
                    assertTrue(first.text.startsWith("山😀海"))
                    val run = first.sourceRuns.first()
                    assertEquals(3, run.endOffset)
                    assertEquals(3, run.sourceOffset(run.layoutEnd))
                    assertNull(run.sourceOffset(run.layoutStart - 1))
                    val hit = assertNotNull(page.hitTest(page.boundsForRange(0, 1).first().center))
                    assertEquals(run.sourcePath, hit.sourcePath)
                    assertTrue(data.lines.flatMap { it.sourceMarkers }.any { it.kind == EpubMarkerKind.HardBreak })
                    book.scrolling.enabled = true
                    val slice = book.scrolling.slices.first()
                    assertEquals(slice.sourceText, slice.data.sourceText)
                    val local = slice.boundsForRange(0, 1).first().center
                    assertTrue(slice.data.lines.first().rect.contains(local))
                    assertEquals(hit.cfi, slice.hitTest(local)?.cfi)
                }
            }
        }
    }

    @Test
    fun 连续滚动切片用当前视口绘制固定背景() = withFixture(
        firstBody = "<div style=\"height:800px;background:linear-gradient(to bottom,red,blue) fixed\">正文</div>",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                book.layout(320, 360)
                book.scrolling.enabled = true
                val slice = book.scrolling.slices.first { it.chapterIndex == 0 }
                val paint = slice.data.preparePaint(EpubPalette(Color.White, Color.Black))
                fun frame(offset: Float) = raster {
                    translate(0f, -offset) {
                        paint.drawInViewport(this, Rect(0f, offset, slice.data.width.toFloat(), offset + 360f))
                    }
                }.toPixelMap()
                val atTop = frame(0f)
                val afterScroll = frame(80f)
                assertEquals(atTop[12, 120], afterScroll[12, 120])
            }
        }
    }

    @Test
    fun 变换后的链接高亮和点击在分页与滚动中共用可见坐标() = withFixture(
        firstBody = """<div style="transform:translateX(120px);width:80px;clip-path:inset(0)">
            <p style="margin:0"><a href="b.xhtml#end">山海</a></p></div>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val page = book.layout(320, 360)
                    val first = page.boundsForRange(0, 1).single()
                    val next = page.boundsForRange(1, 2).single()
                    assertTrue(first.left >= 120f && next.right <= 200f)
                    val start = assertNotNull(page.cfiAt(first.center))
                    val range = assertNotNull(book.sourceRange(start, assertNotNull(page.cfiAt(next.center))))
                    assertEquals(listOf(first), page.boundsForRange(range))
                    val raw = first.center - Offset(120f, 0f)
                    assertNull(page.hitTest(raw))
                    assertEquals(EpubLinkResult.Unhandled, page.openLinkAt(raw))
                    val paint = page.data.preparePaint(EpubPalette(Color.White, Color.Black))
                    val pixels = raster { paint.draw(this, Offset.Zero, listOf(first), Color.Green) }.toPixelMap()
                    assertEquals(Color.Green, pixels[first.center.x.toInt(), first.center.y.toInt()])
                    assertEquals(Color.White, pixels[raw.x.toInt(), raw.y.toInt()])
                    book.scrolling.enabled = true
                    val slice = book.scrolling.slices.first { it.chapterIndex == 0 }
                    val point = slice.boundsForRange(range).single().center
                    assertEquals(first.center.x, point.x)
                    assertEquals(start, slice.cfiAt(point))
                    assertNull(slice.hitTest(point - Offset(120f, 0f)))
                    assertEquals(EpubLinkResult.Navigated, slice.openLinkAt(point))
                    assertEquals(1, book.chapterIndex)
                }
            }
        }
    }

    @Test
    fun 多看音频占位图与视频海报保留原节点命中并使用各自的样式() = withFixture(
        cover = ByteArrayOutputStream().use { bytes ->
            ImageIO.write(BufferedImage(12, 10, BufferedImage.TYPE_INT_RGB), "png", bytes)
            bytes.toByteArray()
        },
        firstBody = """<style>audio.speaker{width:24px;height:20px}video{width:120px;height:80px}
            img{width:1px}video.fill{object-fit:fill}</style>
            <p>前<audio class="speaker duokan-audio" placeholder=" cover.png " activestate="active.png">
            <source src="song.mp3"/>隐藏的音频回退</audio>后</p>
            <p><video class="duokan-video" poster="cover.png" src="movie.mp4">隐藏的视频回退</video></p>
            <p><video class="fill" poster="cover.png"/></p>
            <p><audio class="duokan-audio-extra" placeholder="cover.png">普通音频</audio>
            <video poster=" ">空海报</video></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(360, 480)
                val images = page.data.images
                assertEquals(3, images.size)
                assertEquals(Size(24f, 20f), images.first().contentRect.size)
                assertEquals(Size(120f, 80f), images.last().contentRect.size)
                for (image in images) {
                    assertEquals("cover.png", image.resourcePath)
                    assertNotNull(image.bitmap)
                    assertEquals(assertNotNull(image.cfi), page.cfiAt(image.contentRect.center))
                }
                val pixels = raster { page.draw(this) }.toPixelMap()
                val poster = images[1].contentRect
                val fill = images.last().contentRect
                assertEquals(Size(120f, 80f), poster.size)
                val target = assertNotNull(images[1].bitmapDestination())
                assertEquals(Size(96f, 80f), target.size)
                assertEquals(poster.center, target.center)
                assertEquals(fill, images.last().bitmapDestination())
                assertEquals(0f, pixels[poster.left.toInt() + 4, poster.center.y.toInt()].alpha)
                assertEquals(Color.Black, pixels[poster.center.x.toInt(), poster.center.y.toInt()])
                assertEquals(Color.Black, pixels[fill.left.toInt() + 4, fill.center.y.toInt()])
                assertEquals(3, images.map { it.sourcePath }.distinct().size)
                assertTrue("普通音频" in page.sourceText && "空海报" in page.sourceText)
                assertTrue("隐藏" !in page.sourceText)
            }
        }
    }

    @Test
    fun 表格图片和装饰几何来自实际页面() = withFixture(
        cover = ByteArrayOutputStream().use { bytes ->
            ImageIO.write(BufferedImage(12, 10, BufferedImage.TYPE_INT_RGB), "png", bytes)
            bytes.toByteArray()
        },
        firstBody = """<p style="border:2px solid #123456;background:#abcdee">图文
            <img src="cover.png" width="12" height="10"/></p>
            <table><tr><td>山</td><td>海</td></tr></table>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val page = book.layout(360, 480)
                    val data = page.data
                    val image = data.images.single()
                    assertEquals("cover.png", image.resourcePath)
                    assertNotNull(image.bitmap)
                    assertEquals(assertNotNull(image.cfi), page.cfiAt(image.contentRect.center))
                    assertTrue(data.backgrounds.any { it.color == Color(0xffabcdee) })
                    val border = data.borders.first { it.top.style == EpubBorderStyle.Solid }
                    assertEquals(2f, border.top.width)
                    assertEquals(Color(0xff123456), border.top.color)
                    assertEquals(2, data.tableCells.size)
                    assertEquals(listOf("山", "海"), data.tableLines.map { it.text })
                    for (line in data.tableLines) {
                        assertTrue(data.tableCells.any { it.rect.contains(line.rect.center) })
                    }
                }
            }
        }
    }

    @Test
    fun 宿主按需绘制渐变边框和轮廓且不带入其他层() = withFixture(
        firstBody = """<div style="width:80px;height:60px;margin:16px;border:4px solid red;
            outline:4px solid blue;outline-offset:-12px;background:linear-gradient(hwb(120 0% 0%),color(srgb 0 1 0))">正文</div>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val data = book.layout(320, 360).data
                    val background = data.backgrounds.single { it.hasGradient }
                    val border = data.borders.single { it.top.color == Color.Red }
                    val rect = background.rect
                    val x = rect.left.toInt()
                    val y = rect.center.y.toInt()
                    val middle = rect.center.x.toInt()
                    val fill = raster { background.draw(this) }.toPixelMap()
                    assertEquals(Color.Green, fill[middle, y])
                    assertEquals(Color.Green, fill[x + 10, y])
                    val edge = raster { border.draw(this) }.toPixelMap()
                    assertEquals(Color.Red, edge[x + 2, y])
                    assertEquals(0f, edge[middle, y].alpha)
                    val outline = raster { background.drawOutline(this) }.toPixelMap()
                    assertEquals(Color.Blue, outline[x + 10, y])
                    assertEquals(0f, outline[x + 2, y].alpha)
                    assertEquals(0f, outline[middle, y].alpha)
                }
            }
        }
    }

    @Test
    fun 宿主替换装饰时保留父级变换裁剪透明度和默认顺序() = withFixture(
        firstBody = """<div style="width:100px;opacity:.5;transform:translate(40px,10px);clip-path:inset(0 20px 0 0)">
            <div style="width:92px;height:52px;background:red;border:4px solid blue;
                outline:4px solid black;outline-offset:-12px"></div></div>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val data = book.layout(320, 360).data
                    val rect = data.backgrounds.single { it.color == Color.Red }.rect
                    val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                    val calls = mutableListOf<String>()
                    val custom = replaceRedAndHideOutline(paint, calls)
                    val inset = Offset(8f, 12f)
                    val pixels = raster { custom.draw(this, inset) }.toPixelMap()
                    assertEquals(listOf("底", "框", "轮廓"), calls)
                    val x = (rect.left + inset.x + 40).toInt()
                    val y = (rect.center.y + inset.y + 10).toInt()
                    assertEquals(Color.White, pixels[x - 20, y])
                    assertEquals(Color.White, pixels[x + 90, y])
                    assertEquals(1f, pixels[x + 2, y].blue)
                    assertEquals(.5f, pixels[x + 2, y].green, .01f)
                    assertEquals(1f, pixels[x + 10, y].green)
                    assertEquals(.5f, pixels[x + 10, y].red, .01f)
                    val original = raster { paint.draw(this, inset) }.toPixelMap()
                    assertEquals(1f, original[x + 40, y].red)
                    assertEquals(.5f, original[x + 10, y].green, .01f)
                    assertEquals(3, calls.size)
                }
            }
        }
    }

    private fun replaceRedAndHideOutline(paint: EpubPagePaint, calls: MutableList<String>) =
        paint.withDecorations(
            background = { box ->
                val replace = box.color == Color.Red
                if (replace) {
                    calls.add("底")
                    drawRect(Color.Green, box.rect.topLeft, box.rect.size)
                }
                replace
            },
            border = {
                calls.add("框")
                false
            },
            outline = {
                calls.add("轮廓")
                true
            },
        )

    @Test
    fun 同一宿主旋转后按宽度区间和视口比例重算正文行框() = withFixture(
        firstBody = """<style>
            p { width:90px; background:red; margin:0 }
            @media (30em &lt; width &lt;= 40em) and (aspect-ratio > 1) { p { width:300px } }
            @media (min-width:100) { p { width:20px } }
            </style><p>山海之间山海之间山海之间</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                suspend fun lines(width: Int, height: Int, expected: Float): List<String> {
                    val data = book.layout(width, height, fontSize = 20f).data
                    assertEquals(expected, data.backgrounds.single { it.color == Color.Red }.rect.width)
                    return data.lines.map { it.text }
                }
                val portrait = lines(360, 640, 90f)
                val landscape = lines(640, 360, 300f)
                assertEquals(3, portrait.size)
                assertEquals(1, landscape.size)
                assertEquals(portrait.joinToString(""), landscape.joinToString(""))
                assertEquals(portrait, lines(360, 640, 90f))
            }
        }
    }

    @Test
    fun 上标图片的行框与点击在重排后使用相同基线() = withFixture(
        cover = ByteArrayOutputStream().use { bytes ->
            ImageIO.write(BufferedImage(18, 18, BufferedImage.TYPE_INT_RGB), "png", bytes)
            bytes.toByteArray()
        },
        firstBody = """<style>
            p { font-size:18px; line-height:1.6; margin:0 }
            sup {font-size:.83em} img {width:18px;height:18px;vertical-align:middle}
            </style><p>甲<sup><a href="b.xhtml#end"><img src="cover.png"/></a></sup>乙</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                for (width in listOf(320, 480)) {
                    val page = book.layout(width, 360)
                    val icon = page.data.images.single()
                    val line = page.data.lines.single()
                    assertEquals(9f + 18f * .83f / 4f + 7f, line.baseline - icon.contentRect.top, .001f)
                    assertEquals(assertNotNull(icon.cfi), page.cfiAt(icon.contentRect.center))
                    if (width == 480) {
                        assertEquals(EpubLinkResult.Navigated, page.openLinkAt(icon.contentRect.center))
                        assertEquals(1, book.chapterIndex)
                    }
                }
            }
        }
    }

    @Test
    fun 行内背景跨子样式按字体框逐行绘制且可独立接管() = withFixture(
        firstBody = """<style>
            p { margin:0; font:24px/60px monospace }
            span { background:lime }
            em { background:blue; font-size:16px; font-style:normal }
            </style><p><span>O<b>OO</b>O</span></p>
            <p><span style="padding:3px 0">OOOO<br/>OO</span></p>
            <p><span>O<em>O</em>O</span></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val data = book.layout(336, 384).data
                val green = data.backgrounds.filter { it.color == Color.Green }.map { it.rect }
                val blue = data.backgrounds.single { it.color == Color.Blue }.rect
                assertEquals(4, green.size)
                assertTrue(green.first().height < data.lines.first().rect.height)
                assertEquals(data.lines.first().rect.width, green.first().width, .01f)
                assertEquals(green.first().height + 6f, green[1].height, .001f)
                assertEquals(green[1].height, green[2].height, .001f)
                assertTrue(green[1].width > green[2].width)
                assertEquals(blue, green.last().intersect(blue))
                assertTrue(blue.height < green.last().height)
                val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                val full = raster { paint.draw(this) }.toPixelMap()
                val layers = raster {
                    drawRect(Color.White)
                    for (background in data.backgrounds) background.draw(this)
                    for (index in data.textSlices.indices) paint.drawTextSlice(this, index)
                }.toPixelMap()
                assertEquals(Color.White, full[1, 1])
                assertEquals(Color.Green, full[1, green.first().top.toInt()])
                for (y in 0 until 260) for (x in 0 until 80) assertEquals(full[x, y], layers[x, y])
            }
        }
    }

    @Test
    fun 跨行背景按原序接管时只覆盖前行重叠的字形() {
        for (padding in listOf(0, 3, 45)) {
            withFixture(firstBody = """<style>p{margin:0;font:24px/60px monospace}
                span{background:lime;padding:${padding}px 0}</style><p><span>OOOO<br/>OO</span></p>""",
            ) { file, cache ->
                runBlocking {
                    desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                        checkInlineOrder(book.layout(336, 384).data, overlaps = padding == 45)
                    }
                }
            }
        }
    }

    private fun checkInlineOrder(data: EpubPageData, overlaps: Boolean) {
        assertEquals(2, data.backgrounds.size)
        assertEquals(2, data.textSlices.size)
        val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
        val full = raster { paint.draw(this) }.toPixelMap()
        val custom = paint.withDecorations(background = { box -> box.draw(this); true })
        val replaced = raster { custom.draw(this) }.toPixelMap()
        val ordered = raster {
            drawRect(Color.White)
            for (i in 0..1) {
                data.backgrounds[i].draw(this)
                paint.drawTextSlice(this, i)
            }
        }.toPixelMap()
        val ink = raster {
            drawRect(Color.White)
            for (i in 0..1) paint.drawTextSlice(this, i)
        }.toPixelMap()
        var covered = false
        var secondLineVisible = false
        for (y in 0 until 120) for (x in 0 until 80) {
            assertEquals(ordered[x, y], full[x, y])
            assertEquals(ordered[x, y], replaced[x, y])
            if (y < 60 && ink[x, y] == Color.Black && full[x, y] == Color.Green) covered = true
            if (y >= 60 && full[x, y] == Color.Black) secondLineVisible = true
        }
        assertEquals(overlaps, covered)
        assertTrue(secondLineVisible)
    }

    @Test
    fun 横排混合字号按各字体分配行距并保留段落基线() = withFixture(
        firstBody = """<style>
            p { margin:0; background:white; font:36px/64.5px monospace }
            span { font-size:20px }
            </style><p><span>x</span>x</p><p>x<span>x</span></p><p><span>x</span></p>
            <p><span style="font-size:80px">x</span>x</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val lines = book.layout(360, 520).data.lines
                assertEquals(4, lines.size)
                val input = lines.first().textLayout.layoutInput
                val measurer = TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection)
                // 字体随宿主平台变化，用同一字体的自然上下沿独立计算浏览器行框。
                fun above(size: Int): Float {
                    val style = input.style.copy(fontSize = size.sp, lineHeight = TextUnit.Unspecified)
                    val layout = measurer.measure("x", style)
                    val rect = layout.getCursorRect(0)
                    val a = (layout.firstBaseline - rect.top).roundToInt()
                    val d = (rect.bottom - layout.firstBaseline).roundToInt()
                    return floor((64.5f + a - d) / 2f)
                }
                val base = above(36)
                var top = 0f
                for ((index, line) in lines.withIndex()) {
                    val child = above(if (index == 3) 80 else 20)
                    val height = maxOf(base, child) + 64.5f - minOf(base, child)
                    assertEquals(top + maxOf(base, child), line.baseline, .001f)
                    assertEquals(height, line.rect.height, .001f)
                    top += height
                }
            }
        }
    }

    @Test
    fun 计算行高按字号继承到绘制行框并保留有效宽度() = withFixture(
        firstBody = """<style>
            body { font-size:20px; line-height:calc(1 + .5) }
            p { width:70px; width:calc(2px * 3px); margin:0; background:red; }
            p.large { font-size:30px; width:calc(calc(1e2px + 20px) / 2); }
            </style><p>山</p><p class="large">海</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(360, 640)
                val boxes = page.data.backgrounds.filter { it.color == Color.Red }.map { it.rect.size }
                assertEquals(listOf(Size(70f, 30f), Size(60f, 45f)), boxes)
                assertEquals(listOf("山", "海"), page.data.lines.map { it.text })
            }
        }
    }

    @Test
    fun 比例块的绘制边界与子图自动尺寸使用同一套排版结果() = withFixture(
        cover = ByteArrayOutputStream().use { bytes ->
            ImageIO.write(BufferedImage(12, 10, BufferedImage.TYPE_INT_RGB), "png", bytes)
            bytes.toByteArray()
        },
        firstBody = """<div style="width:200px;aspect-ratio:2;background:red">
            <img src="cover.png" width="150" height="110"
                 style="display:block;width:96px;height:auto;aspect-ratio:auto 2"/></div><p>正文</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 380)
                val image = page.data.images.single()
                val box = page.data.backgrounds.single { it.color == Color.Red }.rect
                assertEquals(Size(200f, 100f), box.size)
                assertEquals(Size(96f, 80f), image.contentRect.size)
                assertEquals(assertNotNull(image.cfi), page.cfiAt(image.contentRect.center))
                val pixels = raster { page.draw(this) }.toPixelMap()
                assertEquals(Color.Black, pixels[image.contentRect.center.x.toInt(), image.contentRect.center.y.toInt()])
                assertEquals(Color.Red, pixels[box.right.toInt() - 2, box.bottom.toInt() - 2])
                assertTrue(pixels[box.right.toInt() - 2, box.bottom.toInt() + 2] != Color.Red)
            }
        }
    }

    @Test
    fun 竖排字形保留测量范围和列方向() = withFixture(
        firstBody = """<div style="writing-mode:vertical-rl">山川异域</div>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val line = book.layout(320, 360).data.lines.first()
                    assertEquals(EpubWritingMode.VerticalRl, line.writingMode)
                    val glyphs = line.verticalGlyphs
                    assertEquals(4, glyphs.size)
                    assertEquals(line.layoutStart, glyphs.first().layoutStart)
                    assertEquals(line.layoutEnd, glyphs.last().layoutEnd)
                    assertTrue(glyphs.all { it.rect.width > 0f && it.rect.height > 0f })
                }
            }
        }
    }

    @Test
    fun 纸面配色与高亮不影响原文和透明预览() = withFixture(firstBody = "<p>山海之间</p>") { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    val page = book.layout(320, 360)
                    val rects = page.boundsForRange(0, 1)
                    val cfi = page.firstCfi
                    val paint = page.data.preparePaint(EpubPalette(Color.Black, Color.White))
                    val slice = page.data.textSlices.first()
                    assertEquals(slice.layout.size, paint.layoutFor(slice.layout).size)
                    val inset = Offset(8f, 12f)
                    val plain = raster { paint.draw(this, inset) }.toPixelMap()
                    val marked = raster { paint.draw(this, inset, rects) }.toPixelMap()
                    assertEquals(Color.Black, plain[0, 0])
                    val center = rects.first().center + inset
                    val x = center.x.toInt()
                    val y = center.y.toInt()
                    assertTrue(plain[x, y] != marked[x, y])
                    assertEquals(0f, raster { page.draw(this) }.toPixelMap()[335, 383].alpha)
                    assertEquals(rects, page.boundsForRange(0, 1))
                    assertEquals(cfi, page.firstCfi)
                }
            }
        }
    }

    @Test
    fun 宿主自绘渐变字在滚动和墨水屏中保持原文范围() = withFixture(
        firstBody = """<p style="margin:0;font:32px/40px monospace"><span style="duokan-text-fill:
            linear-gradient(to right,red 0% 50%,blue 50% 100%)">MMMM</span>后文</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360)
                val marks = page.data.boundsForRange(0, 4)
                assertTrue(marks.isNotEmpty())
                val current = page.data.preparePaint(EpubPalette(Color.White, Color.Black))
                val ink = page.data.preparePaint(EpubPalette(Color.White, Color.Black, inkMode = true))
                val image = raster { current.draw(this) }.toPixelMap()
                val mono = raster { ink.draw(this) }.toPixelMap()
                val colors = mutableSetOf<Color>()
                for (y in 0 until 80) for (x in 0 until 160) {
                    colors.add(image[x, y])
                    assertEquals(mono[x, y].red, mono[x, y].blue)
                }
                assertTrue(Color.Red in colors && Color.Blue in colors)
                assertNotNull(page.hitTest(marks.first().center))
                book.scrolling.enabled = true
                val slice = book.scrolling.slices.first()
                assertEquals(marks, slice.data.boundsForRange(0, 4))
                val scrolled = raster { slice.draw(this) }.toPixelMap()
                for (color in listOf(Color.Red, Color.Blue)) {
                    assertTrue((0 until 80).any { y -> (0 until 160).any { x -> scrolled[x, y] == color } })
                }
            }
        }
    }

    @Test
    fun 宿主预览跨页行内渐变时保持色带与原文范围() = withFixture(
        firstBody = """<p style="margin:0;font:24px/32px monospace"><span style="duokan-text-fill:
            linear-gradient(to right,red 0% 50%,blue 50% 100%)">${List(8) { "MM<b>MM</b>MMMM" }.joinToString("<br/>")}</span></p>""",
    ) { file, cache ->
        fun checkPage(data: EpubPageData, expected: Color, excluded: Color) {
            val paint = data.preparePaint(EpubPalette(Color.Black, Color.White))
            val image = raster { paint.draw(this) }.toPixelMap()
            val textOnly = raster {
                for (index in data.textSlices.indices) paint.drawTextSlice(this, index)
            }.toPixelMap()
            assertTrue((0 until 128).any { y -> (0 until 240).any { x -> textOnly[x, y] == expected } })
            assertTrue((0 until 128).none { y -> (0 until 240).any { x -> textOnly[x, y] == excluded } })
            assertTrue((128 until textOnly.height).all { y -> (0 until 240).all { x -> textOnly[x, y].alpha == 0f } })
            assertEquals(32, data.sourceText.count { it == 'M' })
            assertTrue(data.boundsForRange(data.firstOffset, data.endOffset).isNotEmpty())
            assertTrue((0 until 128).any { y -> (0 until 240).any { x -> image[x, y] == expected } })
            assertTrue((0 until 128).none { y -> (0 until 240).any { x -> image[x, y] == excluded } })
        }
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val first = book.layout(240, 128).data
                checkPage(first, Color.Red, Color.Blue)
                val original = book.currentCfi
                val committed = book.turnPageWithPreview(true) { next ->
                    assertEquals(first.endOffset, next.firstOffset)
                    checkPage(next, Color.Blue, Color.Red)
                    false
                }
                assertTrue(!committed)
                assertEquals(original, book.currentCfi)
                checkPage(first, Color.Red, Color.Blue)
            }
        }
    }

    @Test
    fun 宿主单独绘制平铺渐变与整页共用色标位置() = withFixture(
        firstBody = """<div style="width:240px;height:120px;background-size:24px 12px;
            background-image:repeating-linear-gradient(to right,red 3px 9px,blue 9px 15px)"></div>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(320, 360).data
                val background = page.backgrounds.single { it.hasGradient }
                val paint = page.preparePaint(EpubPalette(Color.White, Color.Black))
                val layer = raster { background.draw(this) }.toPixelMap()
                val paper = raster { paint.draw(this) }.toPixelMap()
                for (y in listOf(0, 11, 12, 119)) for (x in 0 until 240) {
                    val expected = if (x % 12 in 3..8) Color.Red else Color.Blue
                    assertEquals(expected, layer[x, y], "装饰 $x,$y")
                    assertEquals(expected, paper[x, y], "整纸 $x,$y")
                }
            }
        }
    }

    @Test
    fun 预览页按宿主纸色合成半透明字形且取消时保持原进度() = withFixture(
        firstBody = "<p>前言</p>",
        secondBody = """<p style="margin:0;font:32px/40px monospace;background:rgba(0,0,255,.6);
            background-clip:text;color:rgba(255,0,0,.5)">MMMM</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                book.layout(320, 360)
                val original = book.currentCfi
                val committed = book.turnPageWithPreview(true) { data ->
                    val marks = data.boundsForRange(0, 4)
                    assertTrue(marks.isNotEmpty())
                    for ((paper, expected) in listOf(Color.White to Color(0xFFB3337F), Color.Black to Color(0xFF80004C))) {
                        val paint = data.preparePaint(EpubPalette(paper, Color.Red))
                        val pixels = raster { paint.draw(this) }.toPixelMap()
                        assertTrue((0 until 48).any { y -> (0 until 120).any { x -> pixels[x, y] == expected } }, paper.toString())
                        assertEquals(paper, pixels[200, 20])
                        assertEquals(marks, data.boundsForRange(0, 4))
                    }
                    false
                }
                assertTrue(!committed)
                assertEquals(original, book.currentCfi)
            }
        }
    }

    @Test
    fun 宿主分片绘制时保留多看波浪线与子元素删除线() = withFixture(
        firstBody = """<p style="margin:0;font:32px/64px monospace;text-decoration:duokan-wavyline 2px;
            duokan-text-decoration-color:red">OO<span style="text-decoration:line-through blue 3px">OO</span>OO</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val data = book.layout(240, 128).data
                val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                val full = raster { paint.draw(this) }.toPixelMap()
                val slices = raster {
                    for (index in data.textSlices.indices) paint.drawTextSlice(this, index)
                }.toPixelMap()
                val middle = data.boundsForRange(data.firstOffset + 2, data.firstOffset + 4)
                val xs = (middle.minOf { it.left }.toInt() + 1) until middle.maxOf { it.right }.toInt()
                for (color in listOf(Color.Red, Color.Blue)) {
                    assertTrue((0 until 64).any { y -> xs.any { x -> slices[x, y] == color } })
                    for (y in 0 until 64) for (x in 0 until 240) {
                        assertEquals(full[x, y] == color, slices[x, y] == color)
                    }
                }
            }
        }
    }

    @Test
    fun 同类序号和嵌套选择器按浏览器级联绘制() = withFixture(
        firstBody = """<style>body,section,div,aside{margin:0;padding:0}
            section>div,aside{width:120px;height:24px;background:#888}
            section>div:nth-of-type(odd){background:#c30}
            section>div:nth-last-of-type(2){background:#603}
            section>div.mark:has(>span>em):not(:has(b)){background:#390}
            section>div:has(>span:has(em)),#a{background:#f00}
            section>div:is(:unknown),#intro{background:#036}
            section>div:not(:where(::before))#b{background:#639}
            section>div:has(:is(:has(i),strong)){background:#093}
            section>div:nth-child(2 of :is(.mark,:unknown)){background:#369}
            #c:has(> :nth-child(1 of :has(em))),#d{background:#ff0}
            </style><section><div id="a"></div><aside id="intro"></aside><div id="b"></div>
            <div id="c" class="mark"><span><em></em></span></div><div id="d"><strong></strong></div>
            <div id="e" class="mark"></div><div id="f"><span><i></i></span></div><div id="g"></div></section>""",
    ) { file, cache ->
        val colors = listOf(0xCC3300, 0x003366, 0x663399, 0x339900, 0x009933, 0x336699, 0x660033, 0xCC3300)
            .map { Color(it or 0xFF000000.toInt()) }
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(120, 192)
                val pixels = raster { page.draw(this) }.toPixelMap()
                for (y in 0 until 192) for (x in 0 until 120) {
                    assertEquals(colors[y / 24], pixels[x, y])
                }
            }
        }
    }

    @Test
    fun 宿主日夜重排使用元素配色绘制背景边框和多看渐变字() = withFixture(
        firstBody = """<style>
            body,p{margin:0;padding:0}body{color-scheme:light dark;--ink:light-dark(red,blue)}
            div{width:120px;height:24px;background:light-dark(#36c,#fc0);border:2px solid var(--ink)}
            p{font:32px/40px monospace;duokan-text-fill:linear-gradient(to right,var(--ink),var(--ink))}
            </style><div></div><div style="color-scheme:only light"></div><p>MMMM</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                for (dark in listOf(false, true, false)) {
                    val page = book.layoutForColorScheme(IntSize(320, 360), dark)
                    val ink = if (dark) Color.Blue else Color.Red
                    val light = Color(0xFF3366CC)
                    val pixels = raster { page.draw(this) }.toPixelMap()
                    assertEquals(if (dark) Color(0xFFFFCC00) else light, pixels[10, 10])
                    assertEquals(ink, pixels[10, 1])
                    assertEquals(light, pixels[10, 38])
                    assertEquals(Color.Red, pixels[10, 29])
                    assertTrue((56 until 96).any { y -> (0 until 100).any { x -> pixels[x, y] == ink } })
                    assertNotNull(page.hitTest(page.boundsForRange(0, 1).first().center))
                }
            }
        }
    }

    @Test
    fun 引用环中的变量不能用环内回退覆盖环外的宽度和配色() = withFixture(
        firstBody = """<style>
            body{--a:green;--tone:#abc}
            div{height:24px;--a:var(--b,red);--b:var(--a,blue);--fill:var(--a,#369);
                --x:var(--y,80px);--y:var(--x,80px);width:var(--x,155px);
                background:var(--fill);border:2px solid var(--a,var(--tone))}
            </style><div></div><p>正文</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val data = book.layout(320, 360).data
                val background = data.backgrounds.single { it.color == Color(0xFF336699) }
                assertEquals(159f, background.rect.width)
                assertEquals(Color(0xFFAABBCC), data.borders.single().top.color)
            }
        }
    }

    @Test
    fun 章节元数据控制默认配色且同样式跨章互不污染() = withFixture(
        firstBody = """<meta name="COLOR-SCHEME" content="dark"/><style>
            div{width:80px;height:20px;background:light-dark(red,blue)}
            </style><div></div><div style="color-scheme:light"></div><p>灯塔</p>""",
        secondBody = """<meta name="color-scheme" content="light dark"/><style>
            div{width:80px;height:20px;background:light-dark(red,blue)}
            </style><div></div><div style="color-scheme:light"></div><p>港湾</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val size = IntSize(320, 360)
                fun colors(data: EpubPageData) = data.backgrounds.map { it.color }
                val fixed = listOf(Color.Blue, Color.Red)
                val light = listOf(Color.Red, Color.Red)
                assertEquals(fixed, colors(book.layout(320, 360).data))
                assertEquals(light, colors(book.goToChapter(1).data))
                val saved = assertNotNull(book.currentCfi)
                assertEquals(fixed, colors(book.layoutForColorScheme(size, dark = true).data))
                assertEquals(saved, book.currentCfi)
                assertEquals(light, colors(book.layout(320, 360).data))
                assertEquals(fixed, colors(book.goToChapter(0).data))
            }
        }
    }

    private fun raster(paint: DrawScope.() -> Unit): ImageBitmap {
        val bitmap = ImageBitmap(336, 384)
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), Size(336f, 384f), paint)
        return bitmap
    }
}
