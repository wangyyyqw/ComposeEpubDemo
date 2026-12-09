package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.decodeDisplayBoxOriginal
import dev.composeepub.demo.ui.displayBoxPng
import dev.composeepub.demo.ui.paintDisplayBoxPage
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** 原 publication-03 的102来自已封普通Flutter；其他矩形期望由真实装饰度量推导。 */
class CloneScrollDecorationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val css = "html,body,p,div,figure{margin:0;padding:0}" +
        "body{font-size:16px;line-height:20px;text-align:start;text-spacing-trim:trim-adjacent}"

    @Test
    fun `原完整publication03续片按普通Flutter实际102像素封尾`() {
        val body = "<div class='frame'><p>${"横排正文".repeat(80)}</p></div>" +
            "<p style='display:none;writing-mode:vertical-rl'>隐藏</p>"
        render(body, ".frame{border:1px solid red;box-decoration-break:clone}", IntSize(100, 120)) {
            assertEquals(11, pages.size)
            assertEquals(List(10) { 102f } + 82f, pages.map { it.flowExtent })
            assertEquals(List(10) { 102f } + 82f, scroll.segments.map { it.extent })
            assertEquals(1102f, scroll.extent)
            assertEquals(101f, raw.first().flowExtent)
            assertEquals(120f, ScrollChapterLayout.fromPages(0, raw).segments.first().extent)
            assertPagedUnchanged(this)
            val compact = scroll.segments.first().content
            assertEquals(102f, compact.borders.single().rect.bottom)
            assertEquals(0xffff0000.toInt(), pixels("publication-03-scroll", compact).getRGB(50, 101))
            assertEquals(0xffff0000.toInt(), pixels("publication-03-paged", pages.first()).getRGB(50, 119))
            assertScrollSource(this)
        }
    }

    @Test
    fun `嵌套clone分别封真实尾边并在画布保留内外背景位置`() {
        render("<div class='outer'><div class='inner'>${rows(9)}</div></div>",
            ".outer{border:2px solid red;padding:1px;background:yellow}" +
                ".inner{border:3px solid blue;padding:2px;background:white}") {
            assertEquals(listOf(4, 4, 1), pages.map { it.lines.size })
            assertEquals(listOf(96f, 96f, 36f), scroll.segments.map { it.extent })
            val first = scroll.segments.first().content
            assertEquals(listOf(96f, 93f), first.borders.map { it.rect.bottom })
            assertEquals(first.borders.map { it.rect }, first.backgrounds.map { it.rect })
            val image = pixels("nested-scroll", first)
            assertEquals(0xffff0000.toInt(), image.getRGB(100, 95))
            assertEquals(0xff0000ff.toInt(), image.getRGB(100, 92))
            assertEquals(0xffffff00.toInt(), image.getRGB(100, 93))
            assertEquals(-1, image.getRGB(100, 89))
            assertPagedUnchanged(this)
            assertScrollSource(this)
        }
    }

    @Test
    fun `无边框paddingClone由实际内缩消费尾部且背景不填满视口`() {
        render("<div class='frame'>${rows(9)}</div>",
            ".frame{padding:3px;box-decoration-break:clone;background:yellow}") {
            assertTrue(pages.all { it.borders.isEmpty() })
            assertEquals(listOf(86f, 86f, 26f), pages.map { it.flowExtent })
            assertEquals(listOf(86f, 86f, 26f), scroll.segments.map { it.extent })
            assertEquals(86f, scroll.segments.first().content.backgrounds.single().rect.bottom)
            assertEquals(0xffffff00.toInt(), pixels("padding-scroll", scroll.segments.first().content).getRGB(100, 85))
            assertPagedUnchanged(this)
        }
    }

    @Test
    fun `真实结束片不重复尾内缩且slice续片不复制装饰`() {
        for ((mode, expected) in listOf("clone" to listOf(82f, 22f), "slice" to listOf(101f, 21f))) {
            val count = if (mode == "clone") 5 else 6
            render("<div class='frame'>${rows(count)}</div>",
                ".frame{border:1px solid red;box-decoration-break:$mode}") {
                assertEquals(expected, pages.map { it.flowExtent })
                assertEquals(expected, scroll.segments.map { it.extent })
                assertTrue(pages.last().borders.single().ends)
                assertEquals(expected.last(), scroll.segments.last().content.borders.single().rect.bottom)
                assertPagedUnchanged(this)
            }
        }
    }

    @Test
    fun `尚未消费的后段正外边距不进入前页clone封尾`() {
        render("<div class='frame'>${rows(4)}<p style='margin-top:30px'>末</p></div>",
            ".frame{border:1px solid red;box-decoration-break:clone}") {
            assertEquals(listOf(82f, 22f), pages.map { it.flowExtent })
            assertEquals(listOf(82f, 22f), scroll.segments.map { it.extent })
            assertEquals(111f, raw.first().flowExtent, "RawViewport保留既有待消费段距合同")
            assertPagedUnchanged(this)
            assertScrollSource(this)
        }
    }

    @Test
    fun `超页续首分片不再挂接repeatDecoration关闭的尾装饰`() {
        render("<div class='frame'>${rows(11)}</div><p>尾</p>",
            ".frame{padding-top:230px;border:1px solid red;box-decoration-break:clone}") {
            assertTrue(pages.size < 20)
            assertEquals(listOf(100f, 100f), pages.take(2).map { it.flowExtent })
            assertEquals(listOf(100f, 100f), scroll.segments.take(2).map { it.extent })
            assertTrue(pages.take(2).all { it.lines.isEmpty() })
            assertEquals(listOf(31f, 51f, 71f), pages.first { it.lines.isNotEmpty() }.lines.map { it.rect.top })
            assertPagedUnchanged(this)
        }
    }

    @Test
    fun `装饰本身超页时作者留白仍分片而不重复增加clone尾`() {
        render("<div class='frame'><p style='height:230px'></p></div><p>尾</p>",
            ".frame{padding:60px;box-decoration-break:clone;background:yellow}") {
            assertEquals("尾", pages.joinToString("") { it.sourceText })
            assertTrue(pages.size < 10)
            assertTrue(scroll.segments.dropLast(1).all { it.extent == 100f })
            assertPagedUnchanged(this)
        }
    }

    @Test
    fun `底对齐背景图按自然片矩形重定位且分页图像保持原位置`() {
        render("<div class='frame'>${rows(5)}</div>", ".frame{border:1px solid red;box-decoration-break:clone;" +
            "background:yellow url(tile.png) no-repeat left bottom;background-size:10px 8px}") {
            val paged = pages.first()
            val compact = scroll.segments.first().content
            assertNotNull(compact.backgrounds.single().image)
            assertEquals(82f, compact.backgrounds.single().rect.bottom)
            val fullPixels = pixels("background-paged", paged)
            val scrollPixels = pixels("background-scroll", compact)
            assertEquals(0xff386641.toInt(), fullPixels.getRGB(3, 98))
            assertEquals(0xffffff00.toInt(), fullPixels.getRGB(3, 80))
            assertEquals(0xff386641.toInt(), scrollPixels.getRGB(3, 80))
            assertPagedUnchanged(this)
        }
    }

    @Test
    fun `效果组的参考盒与边框背景使用同一自然片而不改变分页合成`() {
        render("<div class='frame'>${rows(5)}</div>",
            ".frame{border:1px solid red;box-decoration-break:clone;background:yellow;opacity:.5}") {
            val paged = pages.first()
            val compact = scroll.segments.first().content
            assertEquals(100f, paged.paintGroups.single().borderBox.bottom)
            assertEquals(82f, compact.paintGroups.single().borderBox.bottom)
            assertEquals(compact.borders.single().rect, compact.paintGroups.single().borderBox)
            assertEquals(compact.backgrounds.single().rect, compact.paintGroups.single().borderBox)
            assertEquals(paintDisplayBoxPage(paged).getRGB(100, 99), pixels("effect-scroll", compact).getRGB(100, 81))
            assertPagedUnchanged(this)
        }
    }

    @Test
    fun `无尾装饰clone保留文字裁边恢复后的真实四十像素基线接缝`() {
        render("<div class='frame'><p>${"ordinary text across the chapter ".repeat(20)}</p></div>",
            "body{line-height:40px}.frame{box-decoration-break:clone}", trim = true) {
            assertTrue(pages.size > 2)
            assertTrue(pages.drop(1).any { it.lines.first().textTopTrim > 0f })
            assertTrue(pages.dropLast(1).any { it.tailTextTrim > 0f })
            assertTrue(pages.all { it.borders.isEmpty() })
            for ((before, after) in scroll.segments.zipWithNext()) {
                val end = scroll.offsetOfPage(before.pageIndex) + before.content.lines.last().baseline
                val start = scroll.offsetOfPage(after.pageIndex) + after.content.lines.first().baseline
                assertEquals(40f, start - end, .05f)
            }
            assertPagedUnchanged(this)
        }
    }

    @Test
    fun `实际特殊轴的既有publication片矩形与真实五像素空尾保持`() {
        val body = "<div class='frame'><p>${"横排正文".repeat(80)}</p></div>" +
            "<div style='writing-mode:vertical-rl;height:5px'></div>"
        render(body, ".frame{border:1px solid red;box-decoration-break:clone}", IntSize(100, 120)) {
            assertEquals(10, pages.size)
            assertEquals(5f, pages.last().flowExtent)
            assertEquals(5f, scroll.segments.last().extent)
            assertEquals(pages.map { page -> page.borders.map { it.rect } },
                scroll.segments.map { segment -> segment.content.borders.map { it.rect } })
            assertEquals(pages.map { it.firstCfi to it.endCfi }, scroll.segments.map { it.content.firstCfi to it.content.endCfi })
            assertEquals("横排正文".repeat(80), scroll.segments.joinToString("") { it.content.sourceText })
        }
    }

    private class Fixture(val chapter: EpubChapter, val pages: List<ReaderPage>, val raw: List<ReaderPage>) {
        val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
    }

    private fun render(body: String, extraCss: String, size: IntSize = IntSize(200, 100), trim: Boolean = false,
        test: Fixture.() -> Unit) {
        val entries = progressBookEntries(listOf(body), css + extraCss) + ("OPS/tile.png" to displayBoxPng(10, 8))
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter)
            fun paginate(contract: ChapterLayoutContract): List<ReaderPage> {
                val delivered = mutableListOf<ReaderPage>()
                val snapshots = mutableListOf<Pair<ReaderPage, Any>>()
                val pages = paginateChapterWithImageMetadata(chapter, styled, size.width, size.height, measurer,
                    fontFamilyFor = { FontFamily.Serif }, trimTextEdges = trim, checkCancellation = {},
                    onStablePages = { added, _ ->
                        delivered += added
                        snapshots += added.map { it to state(it) }
                    }, imageMetadataFor = { book.probeImageResource(it) }, layoutContract = contract,
                    imageFor = { book.readResource(it)?.let(::decodeDisplayBoxOriginal) })
                pages.indices.forEach { assertSame(pages[it], delivered[it]) }
                snapshots.forEach { (page, snapshot) -> assertEquals(snapshot, state(page)) }
                return pages
            }
            test(Fixture(chapter, paginate(ChapterLayoutContract.FrozenPublication), paginate(ChapterLayoutContract.RawViewport)))
        }
    }

    private fun assertPagedUnchanged(fixture: Fixture) {
        assertEquals(fixture.raw.map(::state), fixture.pages.map(::state))
        for ((raw, formal) in fixture.raw.zip(fixture.pages)) {
            val first = paintDisplayBoxPage(raw)
            val second = paintDisplayBoxPage(formal)
            assertTrue(first.getRGB(0, 0, first.width, first.height, null, 0, first.width).contentEquals(
                second.getRGB(0, 0, second.width, second.height, null, 0, second.width)))
        }
    }

    private fun assertScrollSource(fixture: Fixture) {
        val cfi = ChapterCfiIndex(fixture.chapter)
        val index = ChapterScrollIndex(fixture.chapter, fixture.scroll)
        for ((page, segment) in fixture.pages.zip(fixture.scroll.segments)) {
            val content = segment.content
            assertEquals(state(page).take(7), state(content).take(7))
            assertEquals(page.lines.map { it.rect }, content.lines.map { it.rect })
            assertEquals(page.images, content.images)
            val firstCfi = assertNotNull(page.firstCfi)
            assertEquals(segment.pageIndex, assertNotNull(index.positionForCfi(firstCfi)).pageIndex)
            val bounds = page.boundsForRange(page.firstOffset, page.endOffset)
            assertEquals(bounds, content.boundsForRange(content.firstOffset, content.endOffset))
            for (rect in bounds) assertEquals(page.hitTest(rect.center, cfi), content.hitTest(rect.center, cfi))
        }
    }

    private fun state(page: ReaderPage): List<Any?> = listOf(page.spineIndex, page.chapterPath,
        page.firstOffset, page.endOffset, page.sourceText, page.firstCfi, page.endCfi,
        page.viewportWidth, page.viewportHeight, page.lines.map { listOf(it.rect, it.sourceRuns, it.firstCfi, it.endCfi) },
        page.images, page.borders.map { listOf(it.rect, it.starts, it.ends, it.clone) },
        page.backgrounds.map { background -> listOf(background.rect, background.color, background.image?.let {
            listOf(it.bitmap.width, it.bitmap.height, it.repeat, it.size, it.position)
        }) }, page.paintGroups.map { it.borderBox })

    private fun pixels(label: String, page: ReaderPage) = paintDisplayBoxPage(page).also { image ->
        System.getenv("CLONE_SCROLL_EVIDENCE")?.let { root ->
            File(root).mkdirs()
            ImageIO.write(image, "png", File(root, "$label.png"))
        }
    }

    private fun rows(count: Int) = (0 until count).joinToString("") { "<p>行$it</p>" }
}
