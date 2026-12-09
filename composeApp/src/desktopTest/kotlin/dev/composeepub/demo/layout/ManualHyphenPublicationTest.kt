package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import dev.composeepub.demo.ui.paintDisplayBoxPage
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import javax.imageio.ImageIO
import kotlinx.coroutines.CancellationException
import org.jetbrains.skia.EncodedImageFormat
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** 真实 ZIP、章节字体租约和正式 Skia 绘制；断点来自固定 Flutter 9da4dc2 的公开布局。 */
class ManualHyphenPublicationTest {
    private val source = "ab" + '\u00AD' + "cdefgh"
    private val reset = "@font-face{font-family:FrozenManual;src:url(font.otf)}" +
        "html,body,div,p,table,caption,td{margin:0;padding:0}" +
        "body{font:16px FrozenManual;line-height:24px;color:#000000}" +
        "p{width:48px}table{border-spacing:0}"
    private val font by lazy {
        val directory = checkNotNull(System.getenv("EPUB_READER_FONTS_DIR")) { "需要固定离线字体目录" }
        File(directory, "MoyuSerif-Regular.otf").readBytes().also { bytes ->
            val digest = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            assertEquals("31769352272eb94d5544821db34c933850eb37f534fe708c1912ff2335bf5ec8", digest)
        }
    }
    private val picture = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it)
    }.toByteArray()

    @Test
    fun `默认及manual真实断点追加根字形宽而none仍可原生换行且来源不变`() {
        val none = fixture("<p>$source</p>", "p{hyphens:none}")
        val glyph = fixture("<p>\u2010</p>").pages.single().lines.single()
        val advance = glyph.rect.width
        assertTrue(advance > 0f)
        assertTrue(none.pages.first().lines.size > 1)
        val breakReference = fixture("<p>${source.replace('\u00AD', '\u200B')}</p>", "p{hyphens:none}")
        val natural = breakReference.pages.first().lines.first()
        assertEquals(3, natural.endOffset)
        for (declaration in listOf("", "hyphens:manual")) {
            val actual = fixture("<p>$source</p>", "p{$declaration}")
            val first = actual.pages.first().lines.first()
            assertEquals(3, first.endOffset)
            assertEquals(natural.rect.width + advance, first.rect.width, .001f)
            assertEquals(source, actual.source)
            assertEquals(breakReference.pages.flatMap { it.lines }.map { it.firstCfi to it.endCfi },
                actual.pages.flatMap { it.lines }.map { it.firstCfi to it.endCfi })
            assertSource(actual)
            // 尾字形不是新来源；SHY 仍只有原始一个 UTF-16 码元，选区不多出尾盒。
            val selected = actual.pages.first().boundsForRange(0, 3)
            assertTrue(selected.maxOf { it.right } <= natural.rect.right + .001f)
            assertNull(actual.pages.first().hitTest(Offset(first.rect.right - advance / 2, first.rect.center.y),
                ChapterCfiIndex(actual.chapter)))
        }
    }

    @Test
    fun `真实画布用根字号字族颜色补尾而不继承末span并与原SHY重绘像素相同`() {
        val body = "<p>a<span style='font:24px monospace;color:red'>b\u00AD</span>cdefgh</p>"
        val css = "p{color:#2040c0;width:48px}"
        val none = fixture(body, css + "p{hyphens:none}")
        val actual = fixture(body, css + "p{hyphens:manual}")
        val reference = fixture("<p>\u2010</p>", "p{color:#2040c0}")
        val first = actual.pages.single().lines.first()
        assertEquals(3, first.endOffset)
        val natural = none.pages.single().lines.first()
        assertEquals(natural.rect.width + reference.pages.single().lines.single().rect.width, first.rect.width, .001f)
        val expected = referenceTail(none.pages.single(), reference.pages.single(),
            Offset(natural.rect.right, first.rect.top))
        assertPixels(expected, paintDisplayBoxPage(actual.pages.single()))
        assertSource(actual)
    }

    @Test
    fun `日夜及墨色主题真实重绘根尾且页面来源几何保持`() {
        val none = fixture("<p>$source</p>", "p{hyphens:none}").pages.single()
        val actual = fixture("<p>$source</p>", "p{hyphens:manual}")
        val page = actual.pages.single()
        val glyph = fixture("<p>\u2010</p>").pages.single()
        val origin = Offset(none.lines.first().rect.right, page.lines.first().rect.top)
        val geometry = page.lines.map { it.rect to it.baseline }
        for (palette in listOf(ReaderPaintPalette(Color.White, Color.Black),
            ReaderPaintPalette(Color.Black, Color.White), ReaderPaintPalette(Color.Black, Color.White, true))) {
            assertPixels(referenceTail(none, glyph, origin, palette), referenceTail(page, palette = palette))
            assertEquals(geometry, page.lines.map { it.rect to it.baseline })
        }
        assertSource(actual)
    }

    @Test
    fun `宽段nowrap与pre硬行的相反条件不额外绘尾`() {
        for ((mode, css, text) in listOf(Triple("wide", "width:200px", source),
            Triple("nowrap", "white-space:nowrap", source), Triple("pre", "white-space:pre", "$source\nAA"))) {
            val none = fixture("<p>$text</p>", "p{hyphens:none;$css}")
            val manual = fixture("<p>$text</p>", "p{hyphens:manual;$css}")
            assertEquals(none.pages.flatMap { it.lines }.map { it.rect }, manual.pages.flatMap { it.lines }.map { it.rect }, mode)
            assertPixels(paintDisplayBoxPage(none.pages.single()), paintDisplayBoxPage(manual.pages.single()))
            assertEquals(text, manual.source)
            assertSource(manual)
        }
    }

    @Test
    fun `行内图片与原子盒关闭父段手动计划且独立盒内仍消费`() {
        for (atom in listOf("<img id='image' src='dot.png'/>", "<span class='atom'>A</span>")) {
            val body = "<p>$source$atom</p>"
            val css = "img{width:2px;height:2px}.atom{display:inline-block}"
            val none = fixture(body, css + "p{hyphens:none}")
            val actual = fixture(body, css + "p{hyphens:manual}")
            assertEquals(none.pages.flatMap { it.lines }.map { it.rect }, actual.pages.flatMap { it.lines }.map { it.rect })
            assertPixels(paintDisplayBoxPage(none.pages.single()), paintDisplayBoxPage(actual.pages.single()))
            assertEquals(none.source, actual.source)
            assertEquals(none.pages.flatMap { it.images }.map { it.cfi }, actual.pages.flatMap { it.images }.map { it.cfi })
            assertSource(actual)
        }
        val boxed = fixture("<p><span class='atom'>$source</span></p>",
            ".atom{display:inline-block;width:48px;hyphens:manual}")
        val first = boxed.pages.single().tableLines.first()
        assertEquals(3, first.endOffset)
        val raster = paintDisplayBoxPage(boxed.pages.single())
        val natural = fixture("<p>${source.replace('\u00AD', '\u200B')}</p>", "p{hyphens:none}").pages.single().lines.first()
        assertTrue(ink(raster, Rect(first.rect.left + natural.rect.width, first.rect.top, first.rect.right, first.rect.bottom)) > 0)
        assertSource(boxed)
    }

    @Test
    fun `横表及flex只测尾宽但caption和行内盒仍绘尾且格根hyphens进入内在宽`() {
        val none = fixture("<p>${source.replace('\u00AD', '\u200B')}</p>", "p{hyphens:none}").pages.single().lines.first()
        val glyphWidth = fixture("<p>\u2010</p>").pages.single().lines.single().rect.width
        val body = "<table><caption>$source</caption><tr><td>$source</td></tr></table>"
        val table = fixture(body, "table{width:48px;table-layout:fixed}caption,td{hyphens:manual;text-align:left}")
        val lines = table.pages.single().tableLines
        val caption = lines.first()
        val cell = lines.first { it.firstOffset == source.length }
        assertEquals(none.rect.width + glyphWidth, caption.rect.width, .001f)
        assertEquals(caption.rect.width, cell.rect.width, .001f)
        val pixels = paintDisplayBoxPage(table.pages.single())
        assertTrue(ink(pixels, Rect(caption.rect.left + none.rect.width, caption.rect.top, caption.rect.right, caption.rect.bottom)) > 0)
        assertEquals(0, ink(pixels, Rect(cell.rect.left + none.rect.width, cell.rect.top, cell.rect.right, cell.rect.bottom)))
        assertSource(table)
        val flex = fixture("<div class='flex'><div>$source</div></div>",
            ".flex{display:flex;width:48px}.flex>div{width:48px;hyphens:manual}")
        val flexFirst = flex.pages.single().tableLines.first()
        assertEquals(none.rect.width + glyphWidth, flexFirst.rect.width, .001f)
        assertEquals(0, ink(paintDisplayBoxPage(flex.pages.single()),
            Rect(flexFirst.rect.left + none.rect.width, flexFirst.rect.top, flexFirst.rect.right, flexFirst.rect.bottom)))
        val autoTable = fixture("<table><tr><td><div style='hyphens:none'>ab\u00ADcd</div></td></tr></table>",
            "table{width:20px}td{hyphens:manual;background:#dddddd}")
        val completeWord = fixture("<p>ab\u00ADcd</p>", "p{hyphens:none;width:200px}").pages.single().lines.single().rect.width
        assertTrue(autoTable.pages.single().backgrounds.single().rect.width < completeWord - .1f)
        assertSource(autoTable)
    }

    @Test
    fun `显式两端对齐扣尾advance但尾像素仍停自然末端`() {
        val text = "a b\u00ADcdefgh"
        val plain = fixture("<p>$text</p>", "p{hyphens:none;width:48px;text-align:left;text-spacing-trim:trim-adjacent}")
        val justified = fixture("<p>$text</p>", "p{hyphens:manual;width:48px;text-align:justify;text-justify:inter-character;color:#2040c0}")
        val line = justified.pages.single().lines.first()
        assertEquals(4, line.endOffset)
        assertEquals(48f, line.rect.width, .01f)
        val naturalRight = plain.pages.single().lines.first().rect.right
        val reference = fixture("<p>\u2010</p>", "p{color:#2040c0}").pages.single()
        val bodyWidth = 48f - reference.lines.single().rect.width
        val stretchedBody = fixture("<p>$text</p>",
            "p{hyphens:none;width:${bodyWidth}px;text-align:justify;text-justify:inter-character;color:#2040c0}").pages.single()
        assertEquals(4, stretchedBody.lines.first().endOffset)
        val expected = referenceTail(stretchedBody, reference, Offset(naturalRight, line.rect.top))
        val actual = paintDisplayBoxPage(justified.pages.single())
        // 独立正文先拉至扣尾后的宽，再在自然末端补尾；保留冻结两者可能重叠的像素。
        val h = ceil(line.rect.height).toInt()
        assertPixels(expected.getSubimage(0, 0, 48, h), actual.getSubimage(0, 0, 48, h))
        val moved = referenceTail(stretchedBody, reference, Offset(bodyWidth, line.rect.top))
        assertFalse((0 until h).all { y -> (0 until 48).all { x -> actual.getRGB(x, y) == moved.getRGB(x, y) } },
            "尾不能随正文拉伸移到最终右缘")
        assertSource(justified)
    }

    @Test
    fun `竖排列长追加根U2010而真实画布旋转ASCII短横且upright保留原SHY格`() {
        val advance = fixture("<p>\u2010</p>").pages.single().lines.single().rect.width
        for (orientation in listOf("mixed", "upright")) {
            val css = "p{width:48px;height:48px;writing-mode:vertical-rl;text-orientation:$orientation}"
            val none = fixture("<p>${source.take(3)}</p>", css + "p{hyphens:none;white-space:nowrap}")
            val manual = fixture("<p>$source</p>", css + "p{hyphens:manual}")
            val first = manual.pages.first().lines.first()
            assertEquals(3, first.endOffset)
            assertEquals(none.pages.first().lines.first().rect.height + advance, first.rect.height, .001f)
            val tail = first.verticalGlyphs.last()
            assertEquals("-", tail.layout.layoutInput.text.text)
            assertEquals(90f, tail.rotationDegrees)
            assertEquals(tail.layoutStart, tail.layoutEnd)
            assertEquals(advance, tail.rect.height, .001f)
            if (orientation == "upright") assertEquals(48f, tail.rect.top - first.rect.top, .01f)
            assertTrue(ink(paintDisplayBoxPage(manual.pages.first()), tail.rect) > 0)
            assertSource(manual)
        }
    }

    @Test
    fun `横竖ruby原文跨页与取消后重新分页不制造尾字符来源`() {
        val body = "<p>" + "<ruby>ab\u00AD<rt>note</rt></ruby>cdefgh ".repeat(12).trimEnd() + "</p>"
        val expected = ("$source ").repeat(12).trimEnd()
        val result = fixture(body, "p{hyphens:manual}", height = 80)
        assertTrue(result.pages.size > 1)
        assertEquals(expected, result.source)
        assertSource(result)
        val vertical = fixture("<p><ruby>ab\u00AD<rt>note</rt></ruby>cdefgh</p>",
            "p{hyphens:manual;writing-mode:vertical-rl;height:40px}")
        assertEquals(source, vertical.source)
        assertTrue(vertical.pages.first().lines.first().verticalRubies.isNotEmpty())
        assertSource(vertical)
        var checks = 0
        assertFailsWith<CancellationException> {
            fixture(body, "p{hyphens:manual}", cancel = { if (++checks == 120) throw CancellationException("取消手动断词") })
        }
        assertEquals(120, checks)
        assertEquals(expected, fixture(body, "p{hyphens:manual}").source)
    }

    private data class Fixture(val chapter: EpubChapter, val styled: StyledElement, val pages: List<ReaderPage>) {
        val source get() = pages.joinToString("") { it.sourceText }
    }

    private fun fixture(body: String, css: String = "", height: Int = 400, cancel: () -> Unit = {}): Fixture {
        var fixture: Fixture? = null
        val entries = (progressBookEntries(listOf(body), reset + css) +
            mapOf("OPS/font.otf" to font, "OPS/dot.png" to picture)).toMutableMap()
        entries["OPS/book.opf"] = entries.getValue("OPS/book.opf").decodeToString().replace("</manifest>",
            "<item id='font' href='font.otf' media-type='font/otf'/>" +
                "<item id='image' href='dot.png' media-type='image/png'/></manifest>").encodeToByteArray()
        withEpubBook(entries) { book ->
            assertTrue(assertNotNull(book.readFont("OPS/font.otf")).bytes.contentEquals(font))
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseLineHeight = null, loadResource = book::readResource)
            val platform = desktopReaderFontPlatform()
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                fixture = Fixture(chapter, styled.root, paginateChapterWithImageMetadata(chapter, styled.root, 240, height,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                    trimTextEdges = false, checkCancellation = cancel, imageMetadataFor = { book.probeImageResource(it) },
                    layoutContract = ChapterLayoutContract.FrozenPublication))
                assertTrue(lease.resolutions.any { resolution -> resolution.loaded.any { it.equals("FrozenManual", true) } },
                    "正式章节 lease 必须实际加载固定书内字体")
            } finally { lease.close(); fonts.close() }
        }
        return assertNotNull(fixture)
    }

    private fun assertSource(f: Fixture) {
        assertEquals(f.source, ChapterTextCoordinates(f.chapter, f.styled).text)
        val cfi = ChapterCfiIndex(f.chapter)
        assertEquals(0, f.pages.first().firstOffset)
        assertEquals(f.source.length, f.pages.last().endOffset)
        for (page in f.pages) for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
            assertEquals(run.domStart, cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domStart)))?.offset)
            assertEquals(run.domEnd, cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domEnd)))?.offset)
            val bounds = page.boundsForRange(run.firstOffset, run.endOffset).firstOrNull()
            if (bounds != null) {
                val hit = assertNotNull(page.hitTest(bounds.center, cfi))
                assertTrue(hit.offset in run.firstOffset..run.endOffset)
                assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
            }
        }
    }

    private fun referenceTail(
        page: ReaderPage?, glyphPage: ReaderPage? = null, at: Offset = Offset.Zero, palette: ReaderPaintPalette? = null,
    ): BufferedImage =
        Surface.makeRasterN32Premul(240, 400).use { surface ->
            CanvasDrawScope().draw(cssDensity, LayoutDirection.Ltr, surface.canvas.asComposeCanvas(), Size(240f, 400f)) {
                drawRect(palette?.background ?: Color.White)
                if (page != null) drawReaderPage(page, palette?.let { prepareReaderPagePaint(page, it) })
                glyphPage?.let { ref ->
                    val glyph = ref.lines.single()
                    val layout = palette?.let { prepareReaderPagePaint(ref, it).layoutFor(glyph.textLayout) } ?: glyph.textLayout
                    drawText(layout, topLeft = at - glyph.layoutOrigin)
                }
            }
            surface.makeImageSnapshot().use { image -> checkNotNull(image.encodeToData(EncodedImageFormat.PNG)).use {
                ImageIO.read(ByteArrayInputStream(it.bytes))
            } }
        }

    private fun ink(image: BufferedImage, rect: Rect): Int {
        var count = 0
        for (y in ceil(rect.top).toInt().coerceAtLeast(0) until floor(rect.bottom).toInt().coerceAtMost(image.height)) {
            for (x in ceil(rect.left).toInt().coerceAtLeast(0) until floor(rect.right).toInt().coerceAtMost(image.width)) {
                if (image.getRGB(x, y) != 0xffffffff.toInt()) count++
            }
        }
        return count
    }

    private fun assertPixels(expected: BufferedImage, actual: BufferedImage) {
        assertEquals(expected.width, actual.width)
        assertEquals(expected.height, actual.height)
        val a = expected.getRGB(0, 0, expected.width, expected.height, null, 0, expected.width)
        val b = actual.getRGB(0, 0, actual.width, actual.height, null, 0, actual.width)
        assertTrue(a.contentEquals(b), "真实画布与独立原显示串加根尾字形参考不符，差异像素=${a.indices.count { a[it] != b[it] }}")
    }
}
