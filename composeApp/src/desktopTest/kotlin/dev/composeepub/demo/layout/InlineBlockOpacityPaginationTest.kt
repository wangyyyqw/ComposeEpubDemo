package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.capture.encodeJson
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.ChapterPayloadMeter
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.CancellationException
import javax.imageio.ImageIO
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface

/** 真实 EPUB、正式分页与画布的整组合成；预期来自已知实色及一次 source-over。 */
class InlineBlockOpacityPaginationTest {
    @Test
    fun `非空盒背景边框文字图片整体半透明且背景重叠只合成一次`() {
        render("<p><span class='atom' style='opacity:.5'>甲<img src='shared.png'/>乙</span></p>") {
            val page = pages.single()
            val atom = page.inlineBoxes.single().rect
            val image = page.images.single()
            val pixels = observe("nonempty", page)
            near(pixels, atom.center.x, atom.top + 1, 0xffff7f7f.toInt())
            near(pixels, atom.left + 5, atom.top + 5, 0xffffff7f.toInt())
            // 不透明蓝图先覆盖黄色背景再整体半透明，不能得到逐个乘 alpha 的混色。
            near(pixels, image.contentRect.center.x, image.contentRect.center.y, 0xff7f7fff.toInt())
            assertLeafGeometry(page)
        }
    }

    @Test
    fun `空原子盒自身透明度覆盖真实背景与边框并保持零来源`() {
        render("<p><span class='atom' style='height:20px;opacity:.5'></span></p>") {
            val page = pages.single()
            val atom = page.inlineBoxes.single().rect
            val pixels = observe("empty", page)
            near(pixels, atom.center.x, atom.top + 1, 0xffff7f7f.toInt())
            near(pixels, atom.center.x, atom.center.y, 0xffffff7f.toInt())
            assertEquals("", page.sourceText)
            assertEquals(0 to 0, page.firstOffset to page.endOffset)
            assertNotNull(page.hitTest(atom.center, ChapterCfiIndex(chapter)))
        }
    }

    @Test
    fun `零透明度空盒不画像素但保留作者尺寸和元素CFI命中`() {
        val body = "<p><span class='atom' style='height:20px;opacity:%s'></span></p>"
        render(body.format("0")) {
            val hidden = pages.single()
            val hiddenCfi = ChapterCfiIndex(chapter)
            val pixels = observe("empty-zero", hidden)
            assertTrue((0 until pixels.height).all { y -> (0 until pixels.width).all { x -> pixels.getRGB(x, y) == -1 } })
            render(body.format("1")) {
                val normal = pages.single()
                assertEquals(geometry(pages), geometry(listOf(hidden)))
                assertEquals(normal.hitTest(normal.inlineBoxes.single().rect.center, ChapterCfiIndex(chapter)),
                    hidden.hitTest(hidden.inlineBoxes.single().rect.center, hiddenCfi))
                assertNotNull(hidden.hitTest(hidden.inlineBoxes.single().rect.center, hiddenCfi)?.cfi)
            }
        }
    }

    @Test
    fun `父块与子原子盒透明度相乘而未声明的内部文字图片不重复乘父值`() {
        render("<div style='opacity:.5'><p><span class='atom' style='opacity:.4'>甲<img src='shared.png'/>乙</span></p></div>") {
            val page = pages.single()
            val atom = page.inlineBoxes.single().rect
            val pixels = observe("parent", page)
            near(pixels, atom.center.x, atom.top + 1, 0xffffcccc.toInt())
            near(pixels, page.images.single().contentRect.center.x, page.images.single().contentRect.center.y, 0xffccccff.toInt())
            assertLeafGeometry(page)
        }
    }

    @Test
    fun `嵌套原子盒各自合成一次并把内部蓝图与背景先合成`() {
        render("<p><span class='atom' style='opacity:.5;width:100px'>甲" +
            "<span class='atom' style='opacity:.5;width:35px;background:blue;border-color:blue'>" +
            "乙<img src='shared.png'/></span>丙</span></p>") {
            val page = pages.single()
            val outer = page.inlineBoxes.first().rect
            val inner = page.inlineBoxes.last().rect
            val pixels = observe("nested", page)
            near(pixels, outer.left + 5, outer.top + 5, 0xffffff7f.toInt())
            // 内蓝层50%叠在黄底，再把外层50%叠在白纸上。
            near(pixels, inner.center.x, inner.top + 1, 0xffbfbfbf.toInt())
            near(pixels, page.images.single().contentRect.center.x, page.images.single().contentRect.center.y, 0xffbfbfbf.toInt())
            assertLeafGeometry(page)
        }
    }

    @Test
    fun `零透明度只取消绘制且原文分页CFI命中和选区几何与不透明版相同`() {
        val body = "<p><span class='atom' style='opacity:%s'>甲😀<img src='shared.png'/>乙</span></p>"
        render(body.format("0")) {
            val hiddenPages = pages
            val hiddenChapter = chapter
            val page = pages.single()
            val pixels = observe("zero", page)
            render(body.format("1")) {
                val normal = pages.single()
                assertEquals(geometry(pages), geometry(hiddenPages))
                assertEquals(normal.boundsForRange(0, normal.endOffset), page.boundsForRange(0, page.endOffset))
                for (bounds in normal.boundsForRange(0, normal.endOffset)) {
                    val visibleHit = normal.hitTest(bounds.center, ChapterCfiIndex(chapter))
                    val hiddenHit = page.hitTest(bounds.center, ChapterCfiIndex(hiddenChapter))
                    assertEquals(visibleHit, hiddenHit)
                }
            }
            assertTrue((0 until pixels.height).all { y -> (0 until pixels.width).all { x -> pixels.getRGB(x, y) == -1 } })
        }
    }

    @Test
    fun `矮盒内容裁剪在透明度组内且滚动平移复制保留父子链和命中范围`() {
        render("<p>前</p><p><span class='atom' style='opacity:.5;width:25px;height:12px;overflow:hidden'>甲乙丙<img src='shared.png'/>丁</span></p>") {
            val page = pages.single()
            val atom = page.inlineBoxes.single().rect
            val pixels = observe("clip", page)
            near(pixels, atom.center.x, atom.top + 1, 0xffff7f7f.toInt())
            val clipGroup = page.paintGroups.single { it.contentClip != null }
            val clip = assertNotNull(clipGroup.contentClip)
            val alphaGroup = page.paintGroups.single { it.opacity == .5f }
            assertEquals(alphaGroup.id, clipGroup.parentId)
            assertTrue(page.boundsForRange(page.inlineBoxes.single().anchorOffset, page.endOffset).all { it.bottom <= clip.bottom })
            val image = page.images.single()
            assertTrue(image.contentRect.top > clip.bottom)
            assertTrue(page.hitTest(image.contentRect.center, ChapterCfiIndex(chapter))?.point?.sourcePath != image.domPath)
            val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages).segments.single().content
            val copied = observe("clip-scroll", scroll)
            assertEquals(page.paintGroups.map { it.id to it.parentId to it.opacity }, scroll.paintGroups.map { it.id to it.parentId to it.opacity })
            assertEquals(page.paintGroups.map { it.contentClip }, scroll.paintGroups.map { it.contentClip })
            assertEquals(pixels.width, copied.width)
        }
    }

    @Test
    fun `主题绘制将完整字形及图片先画到组内再一次合成且画布平移仍一致`() {
        val body = "<p><span class='atom' style='opacity:%s'>甲<img src='shared.png'/>乙</span></p>"
        render(body.format(".5")) {
            val half = pages.single()
            render(body.format("1")) {
                val opaque = pages.single()
                for ((label, palette) in listOf("day" to ReaderPaintPalette(Color.White, Color.Black),
                    "night" to ReaderPaintPalette(Color.Black, Color.White))) {
                    val actual = observe("theme-$label-half", half, palette)
                    val full = observe("theme-$label-opaque", opaque, palette)
                    val shifted = observe("theme-$label-shifted", half, palette, Offset(11f, 9f))
                    if (label == "day") assertTrue((0 until full.height).any { y ->
                        (0 until full.width).any { x -> full.getRGB(x, y) == 0xff000000.toInt() }
                    }, "合成字体的黑色正文须确实出现在不透明参照图中")
                    val background = if (label == "day") 255 else 0
                    for (y in 0 until full.height) for (x in 0 until full.width) {
                        assertEquals(actual.getRGB(x, y), shifted.getRGB(x + 11, y + 9), "平移后像素($x,$y)")
                        for (shift in listOf(0, 8, 16)) {
                            val expected = (((full.getRGB(x, y) ushr shift) and 255) + background) / 2.0
                            val channel = (actual.getRGB(x, y) ushr shift) and 255
                            assertTrue(abs(channel - expected) <= 2, "$label ($x,$y) 通道$shift：$channel／$expected")
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `跨页稳定发布取消释放和共享缓存预算计入透明度元数据`() {
        val body = (0 until 8).joinToString("") { "<p><span class='atom' style='opacity:%s'>甲<img src='shared.png'/>乙</span></p>" }
        render(body.replace("%s", "0.5"), height = 55) {
            val half = pages
            val halfEstimate = ChapterPayloadMeter(chapter).apply { append(half) }.estimate(emptyMap())
            half.forEachIndexed { index, page -> observe("stable-$index", page) }
            assertEquals(8, half.sumOf { page -> page.paintGroups.count { it.opacity == .5f } })
            val stable = mutableListOf<ReaderPage>()
            val usage = mutableListOf<PreparedFlowUsage>()
            val again = paginate({}, { batch, _ -> stable += batch }, { usage += it })
            assertEquals(geometry(half), geometry(again))
            again.indices.forEach { assertSame(again[it], stable[it]) }
            assertEquals(0L, usage.last().estimatedBytes)
            val cancelled = mutableListOf<PreparedFlowUsage>()
            var checks = 0
            assertFailsWith<CancellationException> { paginate({ if (++checks == 100) throw CancellationException("取消") }, null, { cancelled += it }) }
            assertEquals(0L, cancelled.last().estimatedBytes)
            render(body.replace("%s", "1.0"), height = 55) {
                val opaqueEstimate = ChapterPayloadMeter(chapter).apply { append(pages) }.estimate(emptyMap())
                assertEquals(geometry(pages), geometry(half))
                assertEquals(8 * 96L, halfEstimate.bytes - opaqueEstimate.bytes)
                assertEquals(1, halfEstimate.bitmapBytes.size)
                assertEquals(12L * 8 * 4, halfEstimate.bitmapBytes.values.single())
            }
        }
    }

    private class Fixture(val chapter: EpubChapter, val pages: List<ReaderPage>,
        val paginate: (() -> Unit, ((List<ReaderPage>, Boolean) -> Unit)?, ((PreparedFlowUsage) -> Unit)?) -> List<ReaderPage>)

    private fun render(body: String, height: Int = 180, test: Fixture.() -> Unit) {
        val css = "html,body,p,div{margin:0;padding:0}body{font-size:16px;line-height:24px}" +
            ".atom{display:inline-block;width:70px;padding:4px;border:2px solid red;background:yellow;color:black}" +
            "img{width:12px;height:8px}"
        val entries = progressBookEntries(listOf(body), css)
        System.getenv("B17_EVIDENCE")?.let { root ->
            val identity = (body + css).encodeToByteArray().toByteString().sha256().hex()
            val folder = File(root, "fixtures/$identity")
            entries.forEach { (name, bytes) -> File(folder, name).apply { parentFile.mkdirs(); writeBytes(bytes) } }
            File(folder, "input.json").writeText(encodeJson(mapOf("body" to body, "css" to css, "height" to height,
                "fontSha256" to syntheticTrueTypeFont().toByteString().sha256().hex())) + "\n")
        }
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 16f, lineHeightMultiplier = 1.5f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val platform = desktopReaderFontPlatform(ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("inline-opacity-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes })
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val measurer = TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr)
                val bitmap = ImageBitmap(12, 8)
                CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, androidx.compose.ui.graphics.Canvas(bitmap), Size(12f, 8f)) { drawRect(Color.Blue) }
                val paginate = { cancel: () -> Unit, stable: ((List<ReaderPage>, Boolean) -> Unit)?, usage: ((PreparedFlowUsage) -> Unit)? ->
                    paginateChapterWithCancellation(chapter, styled.root, 220, height, measurer, fontFamilyFor = lease.resolve,
                        trimTextEdges = true, checkCancellation = cancel, onStablePages = stable, onPreparedFlowUsage = usage, imageFor = { bitmap })
                }
                val pages = paginate({}, null, null)
                assertEquals(ChapterTextCoordinates(chapter, styled.root).text, pages.joinToString("") { it.sourceText })
                test(Fixture(chapter, pages, paginate))
            } finally { lease.close(); fonts.close() }
        }
    }

    private fun Fixture.assertLeafGeometry(page: ReaderPage) {
        val cfi = ChapterCfiIndex(chapter)
        val index = ChapterPageIndex(chapter, pages)
        for (line in page.tableLines) for (run in line.sourceRuns) {
            for (at in run.layoutStart until run.layoutEnd) {
                val text = line.textLayout.layoutInput.text.text
                if (text[at].isLowSurrogate() || text[at].isWhitespace()) continue
                val offset = run.firstOffset + at - run.layoutStart
                val bounds = page.boundsForRange(offset, offset + 1).single()
                val hit = assertNotNull(page.hitTest(bounds.center, cfi))
                assertEquals(offset, hit.offset)
                assertEquals(cfi.pointAt(run.domPath, run.domStart + at - run.layoutStart), hit.cfi)
                assertEquals(pages.indexOf(page), index.exactPageForCfi(assertNotNull(hit.cfi)))
            }
        }
    }

    private fun near(image: BufferedImage, x: Float, y: Float, expected: Int) {
        val actual = image.getRGB(x.toInt(), y.toInt())
        for (shift in listOf(0, 8, 16)) assertTrue(abs(((actual ushr shift) and 255) - ((expected ushr shift) and 255)) <= 2,
            "像素($x,$y) 实际=${actual.toUInt().toString(16)}，预期=${expected.toUInt().toString(16)}")
    }

    private fun observe(label: String, page: ReaderPage,
        palette: ReaderPaintPalette = ReaderPaintPalette(Color.White, Color.Black), shift: Offset = Offset.Zero): BufferedImage {
        val width = page.viewportWidth + shift.x.toInt()
        val height = page.viewportHeight + shift.y.toInt()
        val png = Surface.makeRasterN32Premul(width, height).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(),
                Size(width.toFloat(), height.toFloat())) {
                drawRect(palette.background)
                withTransform({ translate(shift.x, shift.y) }) {
                    drawReaderPage(page, prepareReaderPagePaint(page, palette))
                }
            }
            surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use { it.bytes } }
        }
        System.getenv("B17_EVIDENCE")?.let { root ->
            File(root).mkdirs()
            File(root, "$label.png").writeBytes(png)
            File(root, "$label.json").writeText(encodeJson(mapOf("geometry" to geometry(listOf(page)),
                "groups" to page.paintGroups.map { group -> mapOf("id" to group.id, "parent" to group.parentId,
                    "opacity" to group.opacity, "order" to group.order, "borderBox" to group.borderBox.toString(), "contentClip" to group.contentClip?.toString()) })) + "\n")
        }
        return checkNotNull(ImageIO.read(png.inputStream()))
    }

    private fun geometry(pages: List<ReaderPage>): List<Any?> = pages.map { page -> listOf(
        page.sourceText, page.firstOffset, page.endOffset, page.firstCfi, page.endCfi,
        (page.lines + page.tableLines).map { line -> listOf(line.rect.toString(), line.baseline, line.firstOffset, line.endOffset,
            line.firstCfi, line.endCfi, line.textLayout.layoutInput.text.text, line.sourceRuns.map { it.toString() }) },
        page.images.map { listOf(it.rect.toString(), it.contentRect.toString(), it.cfi, it.anchorOffset, it.domPath) },
        page.inlineBoxes.map { listOf(it.rect.toString(), it.cfi, it.anchorOffset, it.domPath) }) }
}
