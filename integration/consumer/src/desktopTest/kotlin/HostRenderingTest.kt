import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import dev.composeepub.engine.*
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class HostRenderingTest {
    private fun frame(density: Float = 2f, draw: DrawScope.() -> Unit) = ImageBitmap((176 * density).toInt(), (160 * density).toInt()).also { bitmap ->
        CanvasDrawScope().draw(Density(density), LayoutDirection.Ltr, Canvas(bitmap), Size(176 * density, 160 * density), draw)
    }.toPixelMap()

    private fun EpubPageData.visibleRange(book: EpubReadingSession) =
        assertNotNull(book.sourceRange(assertNotNull(firstCfi), assertNotNull(endCfi), chapterIndex))

    private val inset = Offset(16f, 20f)

    private fun assertHalfFrame(
        paint: EpubPagePaint, marks: List<Rect>, next: EpubPagePaint, incoming: List<Rect>,
    ) {
        val point = marks.first().center * 2f + inset
        val destination = incoming.first().center * 2f + inset + Offset(176f, 0f)
        val pixels = frame {
            paint.draw(this, inset, marks, Color.Red)
            clipRect(left = 176f) { translate(176f) { next.draw(this, inset, incoming, Color.Blue) } }
        }
        assertEquals(Color.White, pixels[0, 0])
        assertEquals(Color.Black, pixels[200, 0])
        assertEquals(Color.Red, pixels[point.x.toInt(), point.y.toInt()])
        assertEquals(Color.Blue, pixels[destination.x.toInt(), destination.y.toInt()])
    }

    @Test
    fun 宿主按文字带单独绘制多看阴影并保留纸色与相邻段落() = withFixture(
        firstBody = """<style>p{font:28px/48px monospace;margin:0}</style>
            <p style="duokan-text-shadow:48px 0 red,96px 0 blue">O</p><p>下一段</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(160, 130)
                val first = page.firstCfi
                val data = page.data
                assertEquals(2, data.textSlices.size)
                val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                val pixels = frame {
                    translate(inset.x, inset.y) {
                        scale(density, pivot = Offset.Zero) { paint.drawTextSlice(this, 0) }
                    }
                }
                val colors = mutableSetOf<Color>()
                for (y in 0 until pixels.height) for (x in 0 until pixels.width) {
                    val color = pixels[x, y]
                    if (color.alpha == 0f) continue
                    colors += color
                    assertTrue(x >= inset.x && y >= inset.y && y < inset.y + data.textSlices.first().bottom * 2f)
                }
                assertTrue(Color.Red in colors && Color.Blue in colors && Color.Black in colors)
                assertFalse(Color.White in colors)
                assertFailsWith<IllegalArgumentException> { frame { paint.drawTextSlice(this, -1) } }
                assertFailsWith<IllegalArgumentException> { frame { paint.drawTextSlice(this, data.textSlices.size) } }
                assertEquals(first, book.currentCfi)
                assertEquals("下一段", data.lines.last().text)
            }
        }
    }

    @Test
    fun 后台分页时连续绘制多色正文能翻到书末并保留原文位置() {
        val body = (1..96).joinToString("") { n ->
            val color = (n * 15731).toString(16).padStart(6, '0')
            "<p id='p$n' style='color:#$color;margin:2px 0'>第 $n 段 <b>青山</b>之外，云海与星辰。</p>"
        }
        withFixture(firstBody = body) { file, cache ->
            runBlocking {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    book.layout(176, 160)
                    val positions = mutableSetOf<String>()
                    do {
                        val data = assertNotNull(book.currentPage).data
                        val position = assertNotNull(book.currentCfi)
                        assertTrue(positions.add(position), "翻页后仍在同一原文位置")
                        val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                        frame { paint.draw(this) }
                        assertEquals(position, book.currentCfi)
                    } while (book.turnPage(true))
                    assertTrue(positions.size > 2)
                    assertTrue(assertNotNull(book.currentPage).data.lines.any { "港湾" in it.text })
                }
            }
        }
    }

    @Test
    fun 白纸行内图可接管和回退且不影响原页或命中() = withFixture(
        cover = pngBytes(), firstBody = """<p style="margin:0">前<img src="cover.png" width="24" height="16"/>后</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val view = book.layout(160, 140)
                val box = view.data.images.single().contentRect
                val point = box.center * 2f + inset
                val cfi = assertNotNull(view.cfiAt(box.center))
                val paint = view.data.preparePaint(EpubPalette(Color.White, Color.Black))
                val calls = mutableListOf<EpubPageImage>()
                val custom = paint.withImageRenderer { image, bounds ->
                    calls += image
                    assertTrue(image.inline)
                    assertEquals(box, bounds)
                    assertEquals("cover.png", image.resourcePath)
                    drawRect(Color.Red)
                    true
                }
                val fallback = custom.withImageRenderer { _, _ -> false }
                repeat(2) {
                    val pixels = frame { custom.draw(this, inset) }
                    assertEquals(Color.Red, pixels[point.x.toInt(), point.y.toInt()])
                    assertEquals(Color.White, pixels[point.x.toInt(), (box.bottom * 2 + inset.y + 6).toInt()])
                }
                for (original in listOf(paint, fallback)) {
                    val pixels = frame { original.draw(this, inset) }
                    assertEquals(Color.Black, pixels[point.x.toInt(), point.y.toInt()])
                }
                assertEquals(2, calls.size)
                assertSame(calls.first(), calls.last())
                assertEquals(cfi, view.cfiAt(box.center))
            }
        }
    }

    @Test
    fun 缺图回调按变换和透明度合成且与装饰回调可叠加() = withFixture(
        firstBody = """<div style="transform:translateX(30px);opacity:.5;background:lime;width:80px;height:50px">
            <img src="missing.png" style="display:block;width:40px;height:32px"/></div><p>后文</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val data = book.layout(160, 140).data
                val image = data.images.single()
                val base = data.preparePaint(EpubPalette(Color.White, Color.Black))
                val calls = mutableListOf<String>()
                val custom = base.withImageRenderer { item, bounds ->
                    assertNull(item.bitmap)
                    assertEquals(image.contentRect, bounds)
                    calls.add("图")
                    drawRect(Color.Blue)
                    true
                }.withDecorations(background = { box ->
                    calls.add("底")
                    drawRect(Color.Red, box.rect.topLeft, box.rect.size)
                    true
                })
                val pixels = frame { custom.draw(this, inset) }
                assertEquals(listOf("底", "图"), calls)
                val point = (image.contentRect.center + Offset(30f, 0f)) * 2f + inset
                val color = pixels[point.x.toInt(), point.y.toInt()]
                assertEquals(1f, color.blue, .01f)
                assertEquals(.5f, color.red, .01f)
                val outside = pixels[point.x.toInt() + 60, point.y.toInt()]
                assertEquals(1f, outside.red, .01f)
                assertEquals(.5f, outside.blue, .01f)
            }
        }
    }

    @Test
    fun 滚动切片中的投影与图片本体都使用宿主绘制() = withFixture(
        cover = pngBytes(),
        firstBody = """<div style="filter:drop-shadow(48px 0px 0px red)">
            <img src="cover.png" style="display:block;width:32px;height:24px"/></div><p>后文</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                book.scrolling.enabled = true
                book.layout(160, 140)
                val data = book.scrolling.slices.first().data
                val box = data.images.single().contentRect
                val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                val custom = paint.withImageRenderer { _, bounds ->
                    drawRect(Color.Blue, bounds.topLeft, Size(bounds.width / 2f, bounds.height))
                    true
                }
                val pixels = frame { custom.draw(this, inset) }
                val left = (box.left * 2 + inset.x).toInt()
                val y = (box.center.y * 2 + inset.y).toInt()
                assertEquals(Color.Blue, pixels[left + 16, y])
                assertEquals(Color.White, pixels[left + 48, y])
                assertEquals(Color.Red, pixels[left + 112, y])
                assertEquals(Color.White, pixels[left + 144, y])
            }
        }
    }

    @Test
    fun 翻页回弹期间整页图按纸面提供目标矩形() = withFixture(
        cover = pngBytes(), firstBody = "<p>书首</p>",
        secondBody = """<img src="cover.png" style="width:100%;height:100%"/>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val paper = Rect(-8f, -10f, 168f, 150f)
                book.layoutPaper(160, 140, paper, devicePixelRatio = 2f)
                val before = book.currentCfi
                var calls = 0
                assertFalse(book.turnPageWithPreview(true) { target ->
                    val base = target.preparePaint(EpubPalette(Color.White, Color.Black))
                    val custom = base.withImageRenderer { image, bounds ->
                        calls++
                        assertTrue(image.fullPage)
                        assertEquals(paper, bounds)
                        assertEquals(Rect(-8f, 26f, 168f, 114f), image.bitmapDestination(bounds))
                        drawRect(Color.Blue, bounds.topLeft, bounds.size)
                        true
                    }
                    val pixels = frame { custom.draw(this, inset) }
                    assertEquals(Color.Blue, pixels[0, 0])
                    assertEquals(Color.Blue, pixels[351, 319])
                    false
                })
                assertEquals(1, calls)
                assertEquals(before, book.currentCfi)
            }
        }
    }

    @Test
    fun 多看图集图片回调只收到当前帧() = withFixture(
        cover = pngBytes(), resources = mapOf("next.png" to pngBytes()),
        firstBody = """<div class="duokan-image-gallery">
            <div class="duokan-image-gallery-cell"><p>甲<img src="cover.png" width="24" height="12"/></p></div>
            <div class="duokan-image-gallery-cell"><p>乙<img src="next.png" width="24" height="12"/></p></div>
            </div><p>后文</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val data = book.layout(160, 140).data
                val paths = mutableListOf<String>()
                for (page in listOf(data, data.withGalleryFrame(0, 1), data)) {
                    val base = page.preparePaint(EpubPalette(Color.Black, Color.White))
                    val custom = base.withDecorations().withImageRenderer { image, _ ->
                        paths += assertNotNull(image.resourcePath)
                        drawRect(Color.Green)
                        true
                    }
                    val pixels = frame { custom.draw(this, inset) }
                    assertTrue((0 until 320).any { y -> (0 until 352).any { x -> pixels[x, y] == Color.Green } })
                }
                assertEquals(listOf("cover.png", "next.png", "cover.png"), paths)
            }
        }
    }

    @Test
    fun 多看出血以实际图片边界绘制且在相同位置命中原文() = withFixture(
        cover = pngBytes(),
        firstBody = """<style>body,div,p{margin:0}img{width:64px}p{font:16px/24px serif}</style>
            <div style="duokan-bleed:leftright"><img src="cover.png"/></div>
            <div style="-duokan-bleed:right;text-align:right"><img src="cover.png"/></div>
            <div style="duokan-bleed:bottom"><img src="cover.png"/></div><p>后文</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val bounds = listOf(Rect(0f, 0f, 64f, 32f), Rect(104f, 32f, 168f, 64f), Rect(0f, 64f, 64f, 96f))
                for (d in listOf(1f, 1.5f, 2f, 3f)) {
                    val page = book.layoutPaper(160, 140, Rect(-8f, -10f, 168f, 150f), devicePixelRatio = d)
                    val data = page.data
                    assertEquals(bounds, data.images.map { it.contentRect })
                    assertEquals(96f, data.lines.single().rect.top, .01f)
                    val calls = mutableListOf<Rect>()
                    val custom = data.preparePaint(EpubPalette(Color.White, Color.Black)).withImageRenderer { _, target ->
                        calls += target
                        drawRect(Color.Green, target.topLeft, target.size)
                        true
                    }
                    val pixels = frame(d) { custom.draw(this, Offset(8f, 10f) * d) }
                    assertEquals(bounds, calls)
                    assertEquals(Color.White, pixels[(4 * d).toInt(), (24 * d).toInt()])
                    assertEquals(Color.Green, pixels[(172 * d).toInt(), (58 * d).toInt()])
                    assertEquals(Color.White, pixels[(24 * d).toInt(), (154 * d).toInt()])
                    assertEquals(assertNotNull(data.images[1].cfi), page.cfiAt(Offset(164f, 48f)))
                    assertEquals(assertNotNull(data.images[2].cfi), page.cfiAt(bounds[2].center))
                }
            }
        }
    }

    @Test
    fun 宿主在双倍密度画布分帧合成相邻页并控制高亮和回弹() = withFixture(firstBody = "<p>山海</p>") { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val saved = mutableListOf<String>()
                desktopEpubEngine(cache).read(EpubReadingRequest(file), { saved.add(it) }) { book ->
                    val page = book.layoutPaper(160, 140, Rect(-8f, -10f, 168f, 150f), devicePixelRatio = 2f)
                    val paint = page.data.preparePaint(EpubPalette(Color.White, Color.Black))
                    val original = page.data.visibleRange(book)
                    val marks = page.data.boundsForRange(original)
                    assertEquals(page.boundsForRange(0, 2), marks)
                    val point = marks.first().center * 2f + inset
                    for (color in listOf(Color.Red, Color.Blue)) {
                        val pixels = frame { paint.draw(this, inset, marks, color) }
                        assertEquals(color, pixels[point.x.toInt(), point.y.toInt()])
                        assertEquals(Color.White, pixels[0, 0])
                    }
                    val before = saved.toList()
                    assertFalse(book.turnPageWithPreview(false) { error("书首没有前页") })
                    assertFalse(book.turnPageWithPreview(true) { target ->
                        assertTrue("港湾" in target.sourceText)
                        val next = target.preparePaint(EpubPalette(Color.Black, Color.White))
                        assertTrue(target.boundsForRange(original).isEmpty())
                        val incoming = target.boundsForRange(target.visibleRange(book))
                        assertEquals(target.boundsForRange(target.firstOffset, target.endOffset), incoming)
                        assertHalfFrame(paint, marks, next, incoming)
                        false
                    })
                    assertEquals(before, saved)
                    assertEquals(0, book.chapterIndex)
                    assertTrue(book.turnPageWithPreview(true) { assertEquals(before, saved); true })
                    assertEquals(before.size + 1, saved.size)
                    assertEquals(1, book.chapterIndex)
                    assertFalse(book.turnPageWithPreview(true) { error("书尾没有后页") })
                }
            }
        }
    }

    @Test
    fun 从章首回翻长章只预览真实末页且回弹后可以再次提交() {
        val body = (1..40).joinToString("") { "<p style='break-after:page'>正文第${it}页</p>" }
        withFixture(firstBody = body) { file, cache ->
            runBlocking {
                val saved = mutableListOf<String>()
                val request = EpubReadingRequest(file, "epubcfi(/6/4[b]!/4/2/1:0)")
                desktopEpubEngine(cache).read(request, { saved.add(it) }) { book ->
                    book.layout(220, 180)
                    val before = saved.toList()
                    var last: String? = null
                    assertFalse(book.turnPageWithPreview(false) { target ->
                        assertEquals(1, book.chapterIndex)
                        assertEquals(0, target.chapterIndex)
                        assertTrue("正文第40页" in target.sourceText)
                        assertTrue(target.boundsForRange(target.visibleRange(book)).isNotEmpty())
                        last = assertNotNull(target.firstCfi)
                        false
                    })
                    assertEquals(before, saved)
                    assertEquals(1, book.chapterIndex)
                    assertTrue(book.turnPageWithPreview(false) { target ->
                        assertEquals(last, target.firstCfi)
                        assertEquals(before, saved)
                        true
                    })
                    assertEquals(39, book.pageIndex)
                    assertEquals(last, book.currentCfi)
                    assertEquals(before.size + 1, saved.size)
                    assertTrue(book.turnPage(true))
                    assertEquals(1, book.chapterIndex)
                }
            }
        }
    }

    @Test
    fun 同章预览取消重排和异常均不提交旧页() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    book.layout(180, 180)
                    val cfi = assertNotNull(book.currentCfi)
                    val started = CompletableDeferred<Unit>()
                    val job = launch {
                        book.turnPageWithPreview(true) {
                            started.complete(Unit)
                            awaitCancellation()
                        }
                    }
                    started.await()
                    job.cancelAndJoin()
                    assertFailsWith<IllegalStateException> { book.turnPageWithPreview(true) { error("宿主中断") } }
                    assertEquals(cfi, book.currentCfi)
                    assertFailsWith<CancellationException> {
                        book.turnPageWithPreview(true) {
                            book.layout(200, 190)
                            true
                        }
                    }
                    assertEquals(cfi, book.currentCfi)
                    assertTrue(book.turnPageWithPreview(true) { target ->
                        assertEquals(0, target.chapterIndex)
                        assertTrue(target.firstOffset > 0)
                        assertTrue(target.boundsForRange(0, 1).isEmpty())
                        assertTrue(target.boundsForRange(target.firstOffset, target.firstOffset + 1).isNotEmpty())
                        true
                    })
                    assertEquals(1, book.pageIndex)
                }
            }
        }
    }

    @Test
    fun 使用独立产物检查书籍配置缓存并验证原书位置() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                assertEquals(0, inspectEpub(file).checkedChapters)
                assertEquals(2, inspectEpub(file, checkChapters = true).checkedChapters)
                val engine = desktopEpubEngine(cache).withPaginationCache(EpubPaginationCacheOptions(cache / "pages"))
                val location = engine.readWithLocation(EpubResumeRequest(file, contentRevision = "v1")) { book ->
                    book.layout(320, 360)
                    assertTrue(book.turnPage(true))
                    assertNotNull(book.currentLocation)
                }
                val input = EpubRevisionRecord(EpubRevisionKind.Bookmark, location)
                val result = relocateEpubPositions(file, file, listOf(input)).single()
                assertEquals(EpubRevisionStatus.Verified, result.status)
                engine.readWithLocation(EpubResumeRequest(file, result.location, "v1")) { book ->
                    book.layout(320, 360)
                    assertEquals(location.cfi, book.currentCfi)
                }
            }
        }
    }

    @Test
    fun 换画布密度时自绘基线与整页装饰对齐且原文选区不动() = withFixture(
        firstBody = """<style>p{margin:0;background:white;font:36px/72px monospace;
            text-decoration:underline red 1px;text-underline-offset:1px}span{background:lime}</style>
            <p><span>OO<br/>OO</span></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val data = book.layout(120, 180).data
                val selection = data.boundsForRange(data.firstOffset, data.firstOffset + 2)
                val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                val slice = data.textSlices.first()
                val background = data.backgrounds.first { it.color == Color.Green }
                val input = slice.layout.layoutInput
                val measurer = TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection)
                val natural = measurer.measure("x", input.style.copy(lineHeight = TextUnit.Unspecified))
                val cursor = natural.getCursorRect(0)
                assertEquals(slice.paintShiftY, slice.paintShiftYAt(1f))
                assertFailsWith<IllegalArgumentException> { slice.paintShiftYAt(0f) }
                assertFailsWith<IllegalArgumentException> { slice.paintShiftYAt(Float.NaN) }
                for (d in listOf(1f, 1.5f, 2f, 3f, 1f)) {
                    val above = ((natural.firstBaseline - cursor.top) * d).roundToInt()
                    val below = ((cursor.bottom - natural.firstBaseline) * d).roundToInt()
                    val y = floor((72 * d - above - below) / 2).toInt() + above
                    val origin = slice.origin.y + slice.paintShiftYAt(d)
                    assertEquals(y, ((origin + slice.layout.firstBaseline.roundToInt()) * d).roundToInt())
                    val pixels = frame(d) { paint.draw(this) }
                    val rect = background.paintRectAt(d)
                    assertEquals(y - above, (rect.top * d).roundToInt())
                    assertEquals(y + below, (rect.bottom * d).roundToInt())
                    assertEquals(Color.Green, pixels[0, y - above])
                    assertEquals(Color.White, pixels[0, y - above - 1])
                    assertEquals(Color.Red, pixels[0, y + d.roundToInt()])
                    assertEquals(Color.Red, pixels[0, y + (72 * d).toInt() + d.roundToInt()])
                }
                assertEquals(selection, data.boundsForRange(data.firstOffset, data.firstOffset + 2))
                assertEquals(data.firstCfi, book.currentCfi)
            }
        }
    }

    @Test
    fun 三种密度下单独绘制的双线与整页共用偏移和设备线宽() = withFixture(
        firstBody = """<style>p{font:36px/64px monospace;margin:0;text-underline-offset:4px}
            span{text-decoration:underline double red;duokan-text-decoration-width:.5px}</style>
            <p><span>OO</span></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(160, 100)
                val paint = page.data.preparePaint(EpubPalette(Color.White, Color.Black))
                val slice = page.data.textSlices.single()
                val baseline = slice.origin.y + slice.paintShiftY + kotlin.math.round(slice.layout.firstBaseline)
                for (s in 1..3) {
                    val first = kotlin.math.round((baseline + 4) * s).toInt()
                    val expected = if (s == 3) listOf(first, first + 1, first + 3, first + 4) else listOf(first, first + 2)
                    for (textOnly in listOf(false, true)) {
                        val bitmap = ImageBitmap(160 * s, 100 * s)
                        CanvasDrawScope().draw(Density(s.toFloat()), LayoutDirection.Ltr, Canvas(bitmap),
                            Size(bitmap.width.toFloat(), bitmap.height.toFloat())) {
                            if (textOnly) scale(density, pivot = Offset.Zero) { paint.drawTextSlice(this, 0) }
                            else paint.draw(this)
                        }
                        val pixels = bitmap.toPixelMap()
                        assertEquals(expected, (0 until bitmap.height).filter { pixels[4 * s, it] == Color.Red })
                    }
                }
            }
        }
    }

    @Test
    fun 多看和标准波浪线在切换密度后仍按完整周期裁剪并保留颜色() = withFixture(
        firstBody = """<style>p{font:24px/56px monospace;margin:0}</style>
            <p style="text-decoration:duokan-wavyline red 2px">OOOOO</p>
            <p style="text-decoration:underline wavy blue 2px">OOOOO</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val data = book.layout(140, 140).data
                val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                val right = data.textSlices.first().layout.getLineRight(0)
                for (s in listOf(1, 2, 3, 1)) {
                    val bitmap = ImageBitmap(140 * s, 140 * s)
                    CanvasDrawScope().draw(Density(s.toFloat()), LayoutDirection.Ltr, Canvas(bitmap),
                        Size(bitmap.width.toFloat(), bitmap.height.toFloat())) { paint.draw(this) }
                    val pixels = bitmap.toPixelMap()
                    val period = 3 + 8 * s
                    val end = kotlin.math.ceil(right * s).toInt()
                    var red = 0
                    for (y in 0 until 56 * s) for (x in 0 until bitmap.width) {
                        if (pixels[x, y] != Color.Red) continue
                        red++
                        assertTrue(x < end)
                        assertEquals(Color.Blue, pixels[x, y + 56 * s])
                        if (x + period < end - 1) assertEquals(Color.Red, pixels[x + period, y])
                    }
                    assertTrue(red > 20 * s * s)
                }
            }
        }
    }

    @Test
    fun 重排混合字号时按设备密度合成行框并保持装饰和原文定位() = withFixture(
        firstBody = """<style>p{margin:0;background:white;font:36px/64px monospace;
            text-decoration:underline red 1px;text-underline-offset:2px}span{font-size:20px}</style>
            <p>O<span>O</span>O<br/>O<span>O</span>O</p><p>O<span style="font:36px/42px monospace">O</span>O</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val start = book.layout(176, 160)
                val cfi = assertNotNull(start.firstCfi)
                val input = start.data.lines.first().textLayout.layoutInput
                val measurer = TextMeasurer(input.fontFamilyResolver, input.density, input.layoutDirection)
                fun above(scale: Float, d: Float): Float {
                    val style = input.style.copy(fontSize = input.style.fontSize * scale, lineHeight = TextUnit.Unspecified)
                    val natural = measurer.measure("x", style)
                    val cursor = natural.getCursorRect(0)
                    val a = ((natural.firstBaseline - cursor.top) * d).roundToInt()
                    val b = ((cursor.bottom - natural.firstBaseline) * d).roundToInt()
                    return floor((64 * d + a - b) / 2f) / d
                }
                for (d in listOf(1f, 1.5f, 2f, 3f, 1f)) {
                    val page = book.layout(176, 160, devicePixelRatio = d)
                    val data = page.data
                    val base = above(1f, d)
                    val height = 64f + base - above(20f / 36f, d)
                    val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                    val pixels = frame(d) { paint.draw(this) }
                    assertEquals(2, data.lines.size)
                    for ((index, line) in data.lines.withIndex()) {
                        val y = index * height + base
                        assertEquals(y, line.baseline, .001f)
                        assertEquals(height, line.rect.height, .001f)
                        assertEquals(Color.Red, pixels[1, ((y + 2) * d).roundToInt()])
                    }
                    assertEquals(cfi, page.cfiAt(data.boundsForRange(0, 1).single().center))
                    assertTrue(book.turnPage(true))
                    assertEquals(base, assertNotNull(book.currentPage).data.lines.single().baseline, .001f)
                    assertEquals(cfi, book.goToCfi(cfi).firstCfi)
                }
            }
        }
    }

    @Test
    fun 宿主单独绘制径向渐变字时色带与同尺寸背景对齐() {
        assertGradientLayers("repeating-radial-gradient(ellipse 2em 40% at 25% 60%,red 10px,blue 40px)") { blue ->
            // 竖直半径为 16px，距中心 8px 对应水平半径 56px 的一半。
            assertEquals(.6f, blue, .07f)
        }
    }

    @Test
    fun 宿主绘制圆锥渐变字与多看填色保持偏心和旋转() {
        assertGradientLayers("conic-gradient(from 45deg at 25% 60%,red 0,blue 360deg)") { blue ->
            assertEquals(.375f, blue, .02f)
        }
        assertGradientLayers("repeating-conic-gradient(from 45deg at 25% 60%,red 0,blue 90deg)") { blue ->
            // 正下方 180 度位于第二段色带中点，取样点有半像素偏移。
            assertEquals(.5f, blue, .05f)
        }
    }

    @Test
    fun 宿主分层绘制时标准渐变字和多看填色沿用背景的插值空间与提示() {
        assertGradientLayers("linear-gradient(to right in srgb-linear,red,blue)") { blue ->
            assertEquals(.54f, blue, .02f)
        }
        assertGradientLayers("linear-gradient(90deg,red,25%,blue)") { blue ->
            assertEquals(.5f, blue, .02f)
        }
        assertGradientLayers("linear-gradient(90deg in oklab,red,blue)", Color(0xFF8D54A2)) { blue ->
            assertEquals(.428f, blue, .02f)
        }
    }

    @Test
    fun 宿主按元素文字色绘制标准渐变字和多看填色() {
        assertGradientLayers("linear-gradient(90deg,currentColor,blue)", Color(0xFF80007F), "red") {
            assertEquals(.25f, it, .02f)
        }
        assertGradientLayers("conic-gradient(currentColor)", Color.Red, "red") { assertEquals(0f, it) }
        assertGradientLayers("linear-gradient(90deg,currentColor,blue)", Color(0xFF9A51A0), "color(display-p3 1 0 0)") {
            assertEquals(.4f, it, .02f)
        }
    }

    private fun assertGradientLayers(
        gradient: String, center: Color? = null, ink: String? = null, checkBlue: (Float) -> Unit,
    ) {
        val foreground = if (ink == null) "color" else "-webkit-text-fill-color"
        val body = """<style>body{color:${ink ?: "black"}}p,div{margin:0;width:176px;height:40px;font:28px/40px Menlo,monospace}</style>
            <div style="background:$gradient"></div>
            <p style="background:$gradient;background-clip:text;$foreground:transparent">MMMMMMMM</p>
            <p style="-duokan-text-fill:$gradient">MMMMMMMM</p>"""
        withFixture(firstBody = body) { file, cache ->
            runBlocking {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                    for (d in listOf(1f, 1.5f, 2f, 3f)) {
                        val data = book.layout(176, 160, devicePixelRatio = d).data
                        val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                        val page = frame(d) { paint.draw(this) }
                        val glyphs = frame(d) {
                            drawRect(Color.White)
                            scale(density, pivot = Offset.Zero) {
                                for (i in data.textSlices.indices) paint.drawTextSlice(this, i)
                            }
                        }
                        checkBlue(page[(44 * d).toInt(), (32 * d).toInt()].blue)
                        if (center != null) {
                            val sample = page[(87 * d).toInt(), (20 * d).toInt()]
                            assertEquals(center.red, sample.red, .012f)
                            assertEquals(center.green, sample.green, .012f)
                            assertEquals(center.blue, sample.blue, .012f)
                        }
                        assertGradientPixels(page, glyphs, d)
                    }
                }
            }
        }
    }

    private fun assertGradientPixels(
        page: androidx.compose.ui.graphics.PixelMap, glyphs: androidx.compose.ui.graphics.PixelMap, d: Float,
    ) {
        val h = (40 * d).toInt()
        for (row in 1..2) {
            var checked = 0
            for (y in 0 until h) for (x in 0 until (176 * d).toInt()) {
                val pixel = glyphs[x, row * h + y]
                assertEquals(page[x, row * h + y], pixel)
                val background = page[x, y]
                // 长弧可以经过纯绿。用和白纸反差最大的通道排除空白与字形边缘。
                val darkest = minOf(background.red, background.green, background.blue)
                if (darkest == 1f || minOf(pixel.red, pixel.green, pixel.blue) != darkest) continue
                assertEquals(background.red, pixel.red, 2f / 255f, "密度 $d 第 $row 行 ($x,$y)")
                assertEquals(background.green, pixel.green, 2f / 255f, "密度 $d 第 $row 行 ($x,$y)")
                assertEquals(background.blue, pixel.blue, 2f / 255f, "密度 $d 第 $row 行 ($x,$y)")
                checked++
            }
            assertTrue(checked > 100)
        }
    }

    @Test
    fun 宿主绘制现代色彩的边框和渐变并单独绘制多看填色() = withFixture(
        firstBody = """<style>body,p,div{margin:0}p{font:36px/48px monospace;duokan-text-fill:oklch(60% 25% .5turn)}
            div{height:32px;border:4px solid lab(60 20% -20%);background:linear-gradient(to right,
            color(display-p3 .7 .4 .2) 0% 50%,oklab(62% .08 -.06) 50% 100%)}</style>
            <div></div><p>MMMM</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                for (d in listOf(1f, 1.5f, 2f, 3f)) {
                    val page = book.layout(176, 160, devicePixelRatio = d)
                    val data = page.data
                    assertEquals(40f, data.lines.single().rect.top, .01f)
                    val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                    val paper = frame(d) { paint.draw(this) }
                    assertEquals(Color(0xFFAC81BD), paper[(2 * d).toInt(), (16 * d).toInt()])
                    assertEquals(Color(0xFFBF6123), paper[(24 * d).toInt(), (16 * d).toInt()])
                    assertEquals(Color(0xFFA371A9), paper[(120 * d).toInt(), (16 * d).toInt()])
                    val text = frame(d) {
                        drawRect(Color.White)
                        scale(density, pivot = Offset.Zero) { paint.drawTextSlice(this, 0) }
                    }
                    var ink = 0
                    for (y in (40 * d).toInt() until (88 * d).toInt()) for (x in 0 until (100 * d).toInt()) {
                        if (text[x, y] == Color(0xFF239382)) {
                            assertEquals(text[x, y], paper[x, y])
                            ink++
                        }
                    }
                    assertTrue(ink > 20)
                    assertEquals(page.firstCfi, page.cfiAt(data.boundsForRange(0, 1).single().center))
                }
            }
        }
    }

    @Test
    fun 宿主分层绘制与多看填色共用色相弧且保留当前文字色() {
        assertGradientLayers("linear-gradient(to right in hsl longer hue,currentColor,blue)", Color(0xFF04FF00), "red") {
            assertEquals(0f, it)
        }
        assertGradientLayers("linear-gradient(in oklch decreasing hue 90deg,red,blue)", Color(0xFFBB00C1)) {
            assertEquals(.48f, it, .02f)
        }
    }

    @Test
    fun 浮动文字的行内渐变保留正文绕排和原文位置() {
        for (side in listOf("left", "right")) {
            val body = """<style>body,div,p{margin:0;font:18px/20px monospace}div{float:$side;width:70px}
                span{color:red;background-image:url(cover.png);background-image:linear-gradient(90deg in oklab,currentColor,blue)}</style>
                <div><span>ABC</span></div><p>Read text Read text Read text Read text Read text</p>"""
            withFixture(cover = pngBytes(), firstBody = body) { file, cache ->
                runBlocking {
                    desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                        val page = book.layout(176, 160)
                        val data = page.data
                        val (label, first, next) = data.lines
                        assertEquals(label.baseline, first.baseline, .01f)
                        if (side == "left") assertTrue(first.rect.left >= 70f) else assertTrue(first.rect.right <= 106f)
                        assertEquals(0f, next.rect.left, .01f)
                        assertEquals(first.firstCfi, page.cfiAt(data.boundsForRange(3, 4).single().center))
                        val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                        val pixels = frame(1f) { paint.draw(this) }
                        val ink = (0 until 20).flatMap { y ->
                            (label.rect.left.toInt() until label.rect.right.toInt()).map { x -> pixels[x, y] }
                        }
                        assertTrue(ink.any { it.red > .8f && it.blue < .4f })
                        assertTrue(ink.any { it.blue > .8f && it.red < .4f })
                    }
                }
            }
        }
    }

    @Test
    fun 宿主分层绘制盒阴影时区分前后层与内外沿() = withFixture(
        firstBody = """<style>body{margin:0}section{padding:10px 24px}
            div{background:white;width:128px;height:20px;color:blue;
            box-shadow:4px 0 red,inset 4px 0 lime,10px 0,inset 10px 0 black}</style>
            <section><div></div></section>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                for (d in listOf(1f, 1.5f, 2f, 3f)) {
                    val data = book.layout(176, 160, devicePixelRatio = d).data
                    val layer = data.backgrounds.single()
                    val paint = data.preparePaint(EpubPalette(Color.White, Color.Black))
                    val page = frame(d) { paint.draw(this) }
                    val direct = frame(d) {
                        drawRect(Color.White)
                        scale(d, pivot = Offset.Zero) { layer.draw(this) }
                    }
                    val y = (20 * d).toInt()
                    for (x in 0 until page.width) assertEquals(page[x, y], direct[x, y], "密度 $d 横坐标 $x")
                    fun at(x: Int) = page[(x * d).toInt(), y]
                    assertEquals(Color.Green, at(26))
                    assertEquals(Color.Black, at(30))
                    assertEquals(Color.White, at(50))
                    assertEquals(Color.Red, at(154))
                    assertEquals(Color.Blue, at(158))
                    assertEquals(Color.White, at(164))
                }
            }
        }
    }
}
