import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.engine.EpubLinkResult
import dev.composeepub.engine.EpubPageHint
import dev.composeepub.engine.EpubPosition
import dev.composeepub.engine.EpubReadingRequest
import dev.composeepub.engine.EpubTextStyle
import dev.composeepub.engine.desktopEpubEngine
import dev.composeepub.engine.read
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

class ReadingApiTest {
    @Test
    fun 新旧会话通过原文位置双向恢复() = withFixture { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                val engine = desktopEpubEngine(cache)
                val saved = engine.withBook(file, contentRevision = "v1") { old ->
                    old.layout(360, 480)
                    assertTrue(old.turnPage(true))
                    assertNotNull(old.currentPosition)
                }
                val hint: EpubPageHint = assertNotNull(saved.pageHint)
                assertEquals("v1", hint.contentRevision)
                assertEquals(1, hint.pageIndex)
                var notified: String? = null
                val end = engine.read(EpubReadingRequest(file, saved.cfi), { notified = it }) { session ->
                    assertEquals("山海行记", session.title)
                    assertEquals(2, session.chapterCount)
                    session.layout(360, 480)
                    assertEquals(saved.cfi, session.currentCfi)
                    assertFailsWith<IllegalArgumentException> { session.layout(300, 400, fontSize = Float.NaN) }
                    session.layout(300, 400, fontSize = 18f)
                    assertEquals(saved.cfi, session.currentCfi)
                    assertTrue("港湾" in session.goToChapter(1).sourceText)
                    assertEquals(1, session.chapterIndex)
                    assertEquals(session.currentCfi, notified)
                    assertNotNull(notified)
                }
                engine.withBook(file, EpubPosition(end)) { old ->
                    old.layout(360, 480)
                    assertEquals(end, old.readingCfi)
                }
                engine.read(EpubReadingRequest(file, end)) { session ->
                    session.layout(360, 480)
                    assertEquals(end, session.currentCfi)
                    session.goToCfi(saved.cfi)
                    assertEquals(saved.cfi, session.currentCfi)
                    assertTrue(session.turnPage(false))
                }
            }
        }
    }

    @Test
    fun 自绘命中脚注并拒绝旧页事件() = withFixture(
        firstBody = """<p><a role="doc-noteref" href="#n">图注</a></p>
            <aside role="doc-footnote" id="n">灯塔说明</aside>""",
    ) { file, cache ->
        runBlocking {
            withTimeout(30_000) {
                desktopEpubEngine(cache).read(EpubReadingRequest(file)) { session ->
                    val page = session.layout(300, 420)
                    val point = firstGlyph(page.width, page.height, page::draw, page::cfiAt)
                    assertEquals(EpubLinkResult.Footnote, page.openLinkAt(point))
                    assertTrue("灯塔说明" in assertNotNull(session.footnote.value).text)
                    session.dismissFootnote()
                    assertNull(session.footnote.value)
                    session.scrolling.enabled = true
                    val slice = session.scrolling.slices.first { it.chapterIndex == 0 }
                    val local = firstGlyph(page.width, ceil(slice.extent).toInt(), slice::draw, slice::cfiAt)
                    assertEquals(EpubLinkResult.Footnote, slice.openLinkAt(local))
                    assertTrue("灯塔说明" in assertNotNull(session.footnote.value).text)
                    session.goToChapter(1)
                    assertNull(session.footnote.value)
                    assertNull(slice.cfiAt(local))
                    assertNull(page.cfiAt(point))
                    assertEquals(EpubLinkResult.Unavailable, page.openLinkAt(point))
                }
            }
        }
    }

    @Test
    fun 直接脚注和正文使用同一套媒体条件() = withFixture(
        firstBody = """<style>p{margin:0}
            @media (prefers-color-scheme:light){a.gen:hover::after{content:'日间 ' attr(reader_footer_note)}}
            @media (prefers-color-scheme:dark){a.gen:hover::after{content:'夜间 ' attr(reader_footer_note)} a.back{text-transform:uppercase}}
            </style><p><a class="gen" reader_footer_note="灯塔">星</a></p>
            <p id="line"><a class="back" reader_footer_note="说明">MiXeD</a></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val page = book.layout(240, 240)
                val first = page.boundsForRange(0, 1).first().center
                assertEquals(EpubLinkResult.Footnote, page.openLinkAt(first))
                assertEquals("日间 灯塔", book.footnote.value?.text)
                val night = book.layoutForColorScheme(IntSize(240, 240), dark = true)
                assertNull(book.footnote.value)
                assertEquals(EpubLinkResult.Unavailable, page.openLinkAt(first))
                assertEquals(EpubLinkResult.Footnote, night.openLinkAt(night.boundsForRange(0, 1).first().center))
                assertEquals("夜间 灯塔", book.footnote.value?.text)
                val start = night.sourceText.indexOf("MiXeD")
                assertEquals(EpubLinkResult.Footnote, night.openLinkAt(night.boundsForRange(start, start + 1).first().center))
                assertEquals("MIXED", book.footnote.value?.text)
                assertEquals("MiXeD", book.footnote.value?.label)
                val day = book.layoutForColorScheme(IntSize(240, 240), dark = false)
                assertEquals(EpubLinkResult.Footnote, day.openLinkAt(day.boundsForRange(start, start + 1).first().center))
                assertEquals("说明", book.footnote.value?.text)
            }
        }
    }

    @Test
    fun 生成脚注按整段转换文字且弹窗不继承背景和行高() = withFixture(
        firstBody = """<style>
            a:hover::after { content:'Note ' attr(reader_footer_note); color:red; background:lime; line-height:80px }
            @media(prefers-color-scheme:dark){ a:hover::after { text-transform:uppercase } }
            </style><p><a reader_footer_note="MiXeD">星</a></p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                for (dark in listOf(false, true, false)) {
                    val page = book.layoutForColorScheme(IntSize(240, 240), dark)
                    assertEquals(EpubLinkResult.Footnote, page.openLinkAt(page.boundsForRange(0, 1).first().center))
                    val popup = assertNotNull(book.footnote.value)
                    assertEquals("星", popup.label)
                    assertEquals(if (dark) "NOTE MIXED" else "Note MiXeD", popup.text)
                    val style = popup.styledText.spanStyles.single().item
                    assertEquals(Color.Red, style.color)
                    assertEquals(Color.Unspecified, style.background)
                    assertTrue(popup.styledText.paragraphStyles.none { it.item.lineHeight == 80.sp })
                }
            }
        }
    }

    @Test
    fun 宿主切换媒体偏好后重排且翻页预览与原文位置一致() = withFixture(
        firstBody = """<style>
            body,p,div{margin:0;padding:0}
            #bar{width:120px;height:24px;background:#f00}
            @media(prefers-color-scheme:light){#bar{background:#36c}}
            @media(prefers-color-scheme:dark){#bar{background:#fc0}#next{break-before:page}}
            </style><div id="bar"></div><p>山海</p><p id="next">灯塔</p>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                val size = IntSize(240, 240)
                val paper = Rect(-8f, -10f, 248f, 250f)
                val style = EpubTextStyle(fontSize = 18f)
                val light = book.layoutPaper(240, 240, paper, style, 2f)
                val cfi = assertNotNull(book.currentCfi)
                assertEquals(listOf("山海", "灯塔"), light.data.lines.map { it.text })
                assertEquals(Color(0xFF3366CC), light.data.backgrounds.single().color)
                val dark = book.layoutForColorScheme(size, true, style, 2f, paper)
                assertEquals(cfi, book.currentCfi)
                assertEquals("山海", dark.data.lines.single().text)
                assertEquals(Color(0xFFFFCC00), dark.data.backgrounds.single().color)
                assertFalse(book.turnPageWithPreview(true) { target ->
                    assertEquals("灯塔", target.lines.single().text)
                    false
                })
                assertEquals(cfi, book.currentCfi)
                assertFailsWith<IllegalArgumentException> {
                    book.layoutForColorScheme(size, false, paper = Rect(0f, 0f, 200f, 240f))
                }
                assertTrue(book.turnPage(true))
                val second = assertNotNull(book.currentCfi)
                val restored = book.layoutPaper(240, 240, paper, style, 2f)
                assertEquals(second, book.currentCfi)
                assertEquals(light.data.lines.map { it.text }, restored.data.lines.map { it.text })
            }
        }
    }

    @Test
    fun 滚动模式切换配色时多看脚注与正文使用相同媒体条件() = withFixture(
        firstBody = """<p><a class="duokan-footnote" href="b.xhtml#n" alt="备用">注</a></p>""",
        secondBody = """<style>@media(prefers-color-scheme:dark){#n{text-transform:uppercase}}</style>
            <p>港湾</p><aside id="n" class="duokan-footnote-content">Light</aside>""",
    ) { file, cache ->
        runBlocking {
            desktopEpubEngine(cache).read(EpubReadingRequest(file)) { book ->
                book.scrolling.enabled = true
                for (dark in listOf(false, true, false)) {
                    book.layoutForColorScheme(IntSize(240, 240), dark)
                    assertNull(book.footnote.value)
                    val slice = book.scrolling.slices.first { it.chapterIndex == 0 }
                    val point = slice.boundsForRange(0, 1).first().center
                    assertEquals(EpubLinkResult.Footnote, slice.openLinkAt(point))
                    assertEquals(if (dark) "LIGHT" else "Light", book.footnote.value?.text)
                }
            }
        }
    }

    private fun firstGlyph(
        width: Int, height: Int, paint: (DrawScope) -> Unit, cfiAt: (Offset) -> String?,
    ): Offset {
        val bitmap = ImageBitmap(width, height)
        val size = Size(width.toFloat(), height.toFloat())
        CanvasDrawScope().draw(Density(1f), LayoutDirection.Ltr, Canvas(bitmap), size) { paint(this) }
        val pixels = bitmap.toPixelMap()
        for (y in 0 until height) for (x in 0 until width) {
            if (pixels[x, y].alpha == 0f) continue
            val point = Offset(x + 0.5f, y + 0.5f)
            if (cfiAt(point) != null) return point
        }
        error("未找到可定位的正文像素")
    }
}
