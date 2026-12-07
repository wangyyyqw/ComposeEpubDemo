package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.paintDisplayBoxPage
import java.io.ByteArrayOutputStream
import java.awt.image.BufferedImage
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 预期取自固定 Flutter 的双宿主正式入口；字体复用现有合成字节，不依赖系统字宽。 */
class VerticalGlyphProductTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val bytes = syntheticTrueTypeFont()
    private val family = FontFamily(Font("B22合成常规", bytes), Font("B22合成粗体", bytes, FontWeight.Bold))
    private val baseCss = "html,body,p{margin:0;padding:0}p{font-family:B22Synthetic;font-size:20px;line-height:40px;writing-mode:vertical-rl}rt{font-size:10px}"

    @Test
    fun `正式mixed以段落方向旋转拉丁且不把真实advance补成方格`() = fixture("mixed", "upright") { _, _, pages ->
        assertDirections(pages, listOf(90f, 90f, 0f, 90f, 90f))
        val glyphs = pages.single().lines.single().verticalGlyphs
        assertTrue(glyphs.filter { text(it) == "A" }.all { it.rect.height < 20f })
    }

    @Test
    fun `正式upright以段落方向保持全部字形正立`() = fixture("upright", "sideways") { _, _, pages ->
        assertDirections(pages, List(5) { 0f })
        assertEquals(100f, pages.single().lines.single().rect.height, .5f)
    }

    @Test
    fun `正式sideways以段落方向旋转汉字及行内拉丁`() = fixture("sideways", "upright") { _, _, pages ->
        assertDirections(pages, List(5) { 90f })
    }

    @Test
    fun `方向投影保留行内字号字重颜色并重算ruby与公开选区命中`() {
        val body = "<p><ruby>A<span style='text-orientation:upright;font-size:30px;font-weight:bold;color:red'>A甲A</span>A<rt>AA</rt></ruby></p>"
        withFixture(body) { chapter, _, pages ->
            val line = pages.single().lines.single()
            assertDirections(pages, listOf(90f, 90f, 0f, 90f, 90f))
            for (glyph in line.verticalGlyphs.subList(1, 4)) {
                assertEquals(30.sp, glyph.layout.layoutInput.style.fontSize)
                assertEquals(FontWeight.Bold, glyph.layout.layoutInput.style.fontWeight)
                assertEquals(Color.Red, glyph.layout.layoutInput.style.color)
            }
            val ruby = line.verticalRubies.single()
            assertEquals(line.rect.center.y, (ruby.glyphs.first().rect.top + ruby.glyphs.last().rect.bottom) / 2f, .5f)
            assertConsumers(chapter, pages)
            val image = paintDisplayBoxPage(pages.single())
            assertTrue(line.verticalGlyphs.any { glyph ->
                val box = glyph.rect
                (box.top.toInt() until box.bottom.toInt()).any { y ->
                    (box.left.toInt() until box.right.toInt()).any { x -> image.getRGB(x, y) != 0xffffffff.toInt() }
                }
            })
        }
    }

    @Test
    fun `跨列跨页和取消重跑保留稳定页对象及源UTF16`() {
        val raw = "A<span style='text-orientation:upright'>A𠮷A</span>A".repeat(32)
        withFixture("<p>$raw</p>", "p{height:60px}", 120, 100) { chapter, styled, expected ->
            assertTrue(expected.size > 1)
            var checks = 0
            assertFailsWith<CancellationException> {
                paginate(chapter, styled, { if (++checks == 200) throw CancellationException("取消竖排") })
            }
            val delivered = mutableListOf<ReaderPage>()
            val snapshots = mutableListOf<Pair<List<ReaderPage>, List<Any>>>()
            val actual = paginate(chapter, styled, {}, { added, _ ->
                delivered.addAll(added)
                snapshots += delivered.toList() to delivered.map(::value)
            })
            assertEquals(expected.map(::value), actual.map(::value))
            assertEquals(actual.size, delivered.size)
            for ((prefix, before) in snapshots) {
                assertEquals(before, prefix.map(::value))
                prefix.indices.forEach { assertSame(actual[it], prefix[it]) }
            }
            assertTrue(actual.flatMap { it.lines }.flatMap { it.verticalGlyphs }.filter { text(it) == "A" }.all { it.rotationDegrees == 90f })
            assertEquals("AA𠮷AA".repeat(32), actual.joinToString("") { it.sourceText })
            assertConsumers(chapter, actual)
        }
    }

    @Test
    fun `未发生方向覆盖时保留合并数字代理对及真实PNG资源`() {
        withFixture("<p><ruby>12𠮷A<rt>AA</rt></ruby><img src='dot.png' style='width:8px;height:9px'/>甲</p>",
            "p{text-combine-upright:all}") { chapter, _, pages ->
            val glyphs = pages.single().lines.single().verticalGlyphs
            assertEquals(listOf("12", "𠮷", "A", "甲"), glyphs.map(::text))
            assertTrue(glyphs.first().combined)
            assertEquals(2, glyphs[1].layoutEnd - glyphs[1].layoutStart)
            assertEquals(9f, pages.single().images.single().rect.height)
            assertConsumers(chapter, pages)
        }
    }

    @Test
    fun `原始视口契约继续消费作者行内方向`() = fixture("mixed", "upright") { chapter, styled, _ ->
        val pages = paginateChapter(chapter, styled, 240, 200, measurer, fontFamilyFor = { family }, trimTextEdges = false)
        assertEquals(listOf(90f, 0f, 0f, 0f, 90f), pages.single().lines.single().verticalGlyphs.map { it.rotationDegrees })
    }

    private fun fixture(root: String, inline: String, block: (EpubChapter, StyledElement, List<ReaderPage>) -> Unit) =
        withFixture("<p>A<span style='text-orientation:$inline'>A甲A</span>A</p>", "p{text-orientation:$root}", block = block)

    private fun withFixture(
        body: String, css: String = "", width: Int = 240, height: Int = 200,
        block: (EpubChapter, StyledElement, List<ReaderPage>) -> Unit,
    ) {
        val image = ByteArrayOutputStream().also { output ->
            ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", output)
        }.toByteArray()
        withEpubBook(progressBookEntries(listOf(body), baseCss + css) + ("OPS/dot.png" to image)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            block(chapter, styled, paginateChapterWithImageMetadata(chapter, styled, width, height, measurer,
                fontFamilyFor = { family }, trimTextEdges = false, checkCancellation = {},
                layoutContract = ChapterLayoutContract.FrozenPublication,
                imageFor = { org.jetbrains.skia.Image.makeFromEncoded(checkNotNull(book.readResource(it))).toComposeImageBitmap() }))
        }
    }

    private fun paginate(
        chapter: EpubChapter, styled: StyledElement,
        cancel: () -> Unit, stable: ((List<ReaderPage>, Boolean) -> Unit)? = null,
    ) = paginateChapterWithImageMetadata(chapter, styled, 120, 100, measurer, fontFamilyFor = { family },
        trimTextEdges = false, checkCancellation = cancel, onStablePages = stable, layoutContract = ChapterLayoutContract.FrozenPublication)

    private fun assertDirections(pages: List<ReaderPage>, expected: List<Float>) {
        val line = pages.single().lines.single()
        assertEquals(expected, line.verticalGlyphs.map { it.rotationDegrees })
        var y = line.rect.top
        for ((glyph, rotation) in line.verticalGlyphs.zip(expected)) {
            assertEquals(y, glyph.rect.top, .5f)
            val natural = glyph.layout.getLineRight(0) - glyph.layout.getLineLeft(0)
            val advance = if (rotation == 0f) glyph.layout.layoutInput.style.fontSize.value else natural
            assertEquals(advance, glyph.rect.height, .5f)
            y += advance
        }
        assertEquals(y, line.rect.bottom, .5f)
    }

    private fun assertConsumers(chapter: EpubChapter, pages: List<ReaderPage>) {
        val cfi = ChapterCfiIndex(chapter)
        assertEquals(ChapterTextCoordinates(chapter, styleChapter(chapter)).text, pages.joinToString("") { it.sourceText })
        for (page in pages) for (line in page.lines) for (glyph in line.verticalGlyphs) {
            if (glyph.combined || glyph.rect.bottom > page.viewportHeight || glyph.rect.right > page.viewportWidth) continue
            val run = line.sourceRuns.first { glyph.layoutStart in it.layoutStart until it.layoutEnd }
            val offset = run.firstOffset + glyph.layoutStart - run.layoutStart
            val bounds = page.boundsForRange(offset, offset + glyph.layoutEnd - glyph.layoutStart).single()
            assertEquals(glyph.rect, bounds)
            val hit = assertNotNull(page.hitTest(bounds.center, cfi))
            assertEquals(offset, hit.offset)
            assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
        }
    }

    private fun text(glyph: ReaderVerticalGlyph) = glyph.layout.layoutInput.text.text
    private fun value(page: ReaderPage): Any = listOf(page.firstCfi, page.endCfi, page.sourceText,
        page.lines.map { line -> listOf(line.rect, line.sourceRuns, line.verticalGlyphs.map { listOf(it.rect, it.origin, text(it)) }) })
}
