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
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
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
class GenericAutoHyphenPublicationTest {
    private val source = "hyphenation"
    private val reset = "@font-face{font-family:FrozenGeneric;src:url(font.otf)}" +
        "html,body,div,p,table,caption,td{margin:0;padding:0}" +
        "body{font:16px FrozenGeneric;line-height:24px;color:#000000}" +
        "p{width:48px;hyphens:auto}.authored{color:#000000}table{border-spacing:0}"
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
    fun `同值作者span强制generic按完整词表断词且普通横行真实重绘原串`() {
        val actual = fixture("<p><span class='authored'>$source</span></p>")
        val lines = actual.pages.single().lines
        assertEquals(listOf(0 to 2, 2 to 6, 6 to 11), lines.map { it.firstOffset to it.endOffset })
        assertEquals(listOf(true, true, false), lines.map { it.hyphenTail != null })
        assertEquals(listOf("hy", "phen", "ation"), lines.map { it.textLayout.layoutInput.text.text })
        for ((line, width) in lines.zip(listOf(35.007996f, 56.032013f, 40.207993f))) {
            assertEquals(width, line.rect.width, .002f)
            assertEquals(0, line.layoutStart)
            assertEquals(line.textLayout.layoutInput.text.length, line.layoutEnd)
            assertEquals(24f, line.rect.height, .001f)
        }
        val none = fixture("<p><span class='authored'>$source</span></p>", "p{hyphens:none}")
        assertTrue(none.pages.single().lines.all { it.hyphenTail == null })
        assertTrue(none.pages.single().lines.map { it.endOffset } != lines.map { it.endOffset })
        assertEquals(source, actual.source)
        assertSource(actual)
    }

    @Test
    fun `Skia画布保原显示span和主题注解并在根自然位置补尾`() {
        val actual = fixture("<p><span style='color:#c02040'>$source</span></p>", "p{color:#2040c0}")
        val body = fixture("<p><span style='color:#c02040'>hy</span></p>", "p{hyphens:none}").pages.single()
        val glyph = fixture("<p>\u2010</p>", "p{hyphens:none;color:#2040c0}").pages.single()
        val first = actual.pages.single().lines.first()
        assertEquals(2, first.endOffset)
        val at = Offset(body.lines.single().rect.right, first.rect.top)
        for (palette in listOf(ReaderPaintPalette(Color.White, Color.Black), ReaderPaintPalette(Color.Black, Color.White))) {
            val expected = referenceTail(body, glyph, at, palette)
            val painted = referenceTail(actual.pages.single(), palette = palette)
            assertPixels(expected.getSubimage(0, 0, 80, 24), painted.getSubimage(0, 0, 80, 24))
        }
        assertSource(actual)
    }

    @Test
    fun `auto与anywhere及breakall交叉只逐字软断而breakword超宽保连字符`() {
        for (policy in listOf("overflow-wrap:anywhere", "word-break:break-all", "line-break:anywhere")) {
            val result = fixture("<p><span class='authored'>$source</span></p>", "p{$policy}")
            assertTrue(result.pages.single().lines.all { it.hyphenTail == null }, policy)
            assertTrue(result.pages.single().lines.all { '\u200B' !in it.textLayout.layoutInput.text.text })
            assertEquals(source, result.pages.single().lines.joinToString("") { it.textLayout.layoutInput.text.text })
            assertSource(result)
        }
        val emergency = fixture("<p><span class='authored'>x $source</span></p>", "p{overflow-wrap:break-word}")
        val lines = emergency.pages.single().lines
        assertEquals(2, lines.first().endOffset)
        assertEquals("x ", lines.first().textLayout.layoutInput.text.text)
        assertTrue(lines.drop(1).any { it.hyphenTail != null })
        assertEquals("x $source", emergency.source)
        assertSource(emergency)
    }

    @Test
    fun `breakword词前真实硬行标记在原串重绘后仍阻止justify拉伸`() {
        val result = fixture("<p><span class='authored'>xy $source</span></p>",
            "p{overflow-wrap:break-word;text-align:justify;text-justify:inter-character}")
        val line = result.pages.single().lines.first()
        val natural = fixture("<p>xy </p>", "p{hyphens:none;white-space:pre-wrap}").pages.single()
        assertEquals("xy ", line.textLayout.layoutInput.text.text)
        assertTrue(line.hardBreak, "计划插入的词前LF仍决定text-align-last，原显示片段无该LF")
        assertEquals(natural.lines.single().rect.width, line.rect.width, .001f)
        assertPixels(paintDisplayBoxPage(natural).getSubimage(0, 0, 80, 24),
            paintDisplayBoxPage(result.pages.single()).getSubimage(0, 0, 80, 24))
        assertSource(result)
    }

    @Test
    fun `合成LF不吞末字着重而真实LF仍跳过换行码元`() {
        val emphasis = "text-emphasis:filled circle #ff0000"
        val forced = fixture("<p><span class='authored'>界hyphenation</span></p>",
            "p{overflow-wrap:break-word;$emphasis}", height = 48)
        val authored = fixture("<p><span class='authored'>界\nhyphenation</span></p>",
            "p{white-space:pre-wrap;$emphasis}", height = 48)
        val forcedLine = forced.pages.first().lines.first()
        val authoredLine = authored.pages.first().lines.first()
        assertTrue(forcedLine.hardBreak)
        assertEquals("界", forcedLine.textLayout.layoutInput.text.text,
            "合成换行只用于计划，恢复后的最终 TLR 不含 LF")
        assertTrue(authoredLine.hardBreak)
        assertEquals("界\n", authoredLine.textLayout.layoutInput.text.text,
            "作者输入的真实 LF 仍留在最终 TLR 中")
        assertEquals(1, forcedLine.emphasisRuns.single().end)
        assertTrue(authoredLine.emphasisRuns.single().end >= 1)
        assertTrue(firstGlyphEmphasisInk(forced.pages.first(), forcedLine) > 0,
            "合成 LF 不在最终 TLR 中，末字仍须画着重号")
        assertTrue(firstGlyphEmphasisInk(authored.pages.first(), authoredLine) > 0,
            "真实 LF 不得吞掉换行前正文的着重号")
        assertSource(forced)
        assertSource(authored)
    }

    @Test
    fun `混合SHY及ruby多span跨页的最终行和原文CFI选区同一坐标`() {
        val mixed = "ab" + '\u00AD' + "cdefgh"
        val body = "<p><span class='authored'>$source </span><ruby><span style='color:red'>$mixed</span><rt>note</rt></ruby></p>"
        val result = fixture(body, height = 48)
        val lines = result.pages.flatMap { it.lines }
        assertEquals("$source $mixed", result.source)
        assertEquals(listOf(0 to 2, 2 to 6, 6 to 12, 12 to 18, 18 to 21), lines.map { it.firstOffset to it.endOffset })
        assertEquals(result.source, lines.joinToString("") { it.textLayout.layoutInput.text.text })
        assertTrue(lines.all { '\u200B' !in it.textLayout.layoutInput.text.text })
        for (line in lines) for (run in line.sourceRuns) {
            assertTrue(run.layoutStart in 0..line.layoutEnd)
            assertTrue(run.layoutEnd in run.layoutStart..line.layoutEnd)
        }
        val ruby = result.pages.flatMap { it.rubies }.single()
        assertEquals("note", ruby.layout.layoutInput.text.text)
        assertSource(result)
        assertEquals(result.source, ChapterTextCoordinates(result.chapter, result.styled).text)
    }

    @Test
    fun `竖排零来源软点不占格而根尾列长及旋转短横真实绘制`() {
        val result = fixture("<p><span class='authored'>$source</span></p>",
            "p{writing-mode:vertical-rl;height:48px;text-orientation:upright}")
        val lines = result.pages.flatMap { it.lines }
        assertEquals(2, lines.first().endOffset)
        assertEquals(48f, lines.first().rect.height, .001f)
        assertEquals("-", lines.first().verticalGlyphs.last().layout.layoutInput.text.text)
        assertEquals(90f, lines.first().verticalGlyphs.last().rotationDegrees)
        assertEquals(16f, lines.first().verticalGlyphs.last().rect.height, .001f)
        assertEquals(source, lines.flatMap { it.verticalGlyphs }.filter { it.layoutStart != it.layoutEnd }
            .joinToString("") { it.layout.layoutInput.text.text })
        assertTrue(ink(paintDisplayBoxPage(result.pages.single()), lines.first().verticalGlyphs.last().rect) > 0)
        assertSource(result)
    }

    @Test
    fun `混合SHY等长首列窗口的公共选区与命中保留重复跳跃边界`() {
        val text = "ab" + '\u00AD' + "c\nhyphenation"
        val result = fixture("<p><span class='authored'>$text</span></p>",
            "p{writing-mode:vertical-rl;height:96px;white-space:pre-wrap;text-orientation:upright}")
        val page = result.pages.first()
        val first = page.lines.first()
        assertEquals(0 to 5, first.firstOffset to first.endOffset)
        assertTrue(first.sourceRuns.any { it.textMap != null }, "公共分页的来源 run 必须保留混合软点边界映射")
        val glyph = first.verticalGlyphs.single { it.layout.layoutInput.text.text == "c" }
        // 冻结混合计划的首列边界为 [0,1,2,2,4,5]；等长不能误判成恒等。
        assertEquals(listOf(glyph.rect), page.boundsForRange(2, 3))
        assertEquals(listOf(glyph.rect), page.boundsForRange(3, 4))
        val hit = assertNotNull(page.hitTest(glyph.rect.center, ChapterCfiIndex(result.chapter)))
        assertEquals(2, hit.offset)
        assertEquals(2, hit.point.offset)
        assertEquals(text, result.source)
        assertSource(result)
    }

    @Test
    fun `公共竖排partial run保留SHY后等长非恒等窗口`() {
        val text = "ab\u00ADc 123456789012345678"
        val result = fixture("<p><span class='authored'>$text</span></p>",
            "p{writing-mode:vertical-rl;height:48px;text-orientation:upright}")
        val page = result.pages.first()
        val first = page.lines.first()
        assertEquals(text, result.source)
        val run = assertNotNull(first.sourceRuns.firstOrNull {
            it.domStart == 0 && it.firstOffset == 0 && it.endOffset < text.length
        }, "首列必须只消费同一原文节点的一部分")
        val window = assertNotNull(run.textMap, "partial-run 公共来源须保留窗口映射")
        assertEquals(run.layoutEnd - run.layoutStart, window.outputLength)
        assertEquals(0, window.sourceAt(0))
        assertEquals(2, window.sourceAt(2))
        assertEquals(2, window.sourceAt(3), "SHY 替换点应保留重复边界")
        assertEquals(4, window.sourceAt(4), "后续字母边界应跨过原 SHY")
        assertSource(result)
    }

    @Test
    fun `混合auto与SHY跨DOM边界逐run保留原文offset和CFI`() {
        // 段尾 SHY 的 sourceText 丢失已由独立探针证实，作为未闭合风险记录；
        // 这里仅保留跨 DOM run 且冻结正文仍可回环的公共正例。
        val cases = listOf(Triple("hyphen\u00ADation", "hyphen&#173;", "ation"))
        for ((source, left, right) in cases) {
            val body = "<p><span class='authored'>$left</span><span style='color:red'>$right</span></p>"
            val result = fixture(body, height = 48)
            val lines = result.pages.flatMap { it.lines }
            assertEquals(source, result.source)
            assertSource(result)
            assertEquals(source, ChapterTextCoordinates(result.chapter, result.styled).text)
            val index = ChapterCfiIndex(result.chapter)
            val pageRuns = result.pages.flatMap { page ->
                page.lines.flatMap { line -> line.sourceRuns.map { page to it } }
            }
            for ((_, run) in pageRuns) {
                assertNotNull(index.pointAt(run.domPath, run.domStart))
                assertNotNull(index.pointAt(run.domPath, run.domEnd))
            }
            val secondPath = pageRuns.map { it.second.domPath }.distinct().last()
            val (secondPage, secondRun) = pageRuns.first { (page, run) ->
                run.domPath == secondPath && run.domStart == 0 && run.domEnd > 0 &&
                    page.boundsForRange(run.firstOffset, run.firstOffset + 1).isNotEmpty()
            }
            val firstCharacter = secondPage.boundsForRange(secondRun.firstOffset, secondRun.firstOffset + 1).single()
            val hit = assertNotNull(secondPage.hitTest(firstCharacter.center, index))
            assertEquals(secondPath, hit.point.sourcePath)
            assertEquals(0, hit.point.offset, "第二 DOM 文本节点首字必须回到本节点 UTF-16 offset 0")
            assertEquals(secondRun.firstOffset, hit.offset)
            assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
        }
    }

    @Test
    fun `原子盒及图片整段identity且取消后重试不污染词表或来源`() {
        for (atom in listOf("<img src='dot.png'/>", "<span class='atom'>A</span>")) {
            val body = "<p><span class='authored'>$source</span>$atom</p>"
            val css = "img{width:2px;height:2px}.atom{display:inline-block}"
            val automatic = fixture(body, css)
            val manual = fixture(body, css + "p{hyphens:manual}")
            assertEquals(manual.pages.single().lines.map { it.rect }, automatic.pages.single().lines.map { it.rect })
            assertTrue(automatic.pages.single().lines.all { it.hyphenTail == null })
            assertPixels(paintDisplayBoxPage(manual.pages.single()), paintDisplayBoxPage(automatic.pages.single()))
            assertSource(automatic)
        }
        var checks = 0
        val body = "<p><span class='authored'>${("$source ").repeat(20).trimEnd()}</span></p>"
        assertFailsWith<CancellationException> {
            fixture(body, cancel = { if (++checks == 120) throw CancellationException("取消真实generic布局") })
        }
        assertEquals(120, checks)
        assertEquals(("$source ").repeat(20).trimEnd(), fixture(body).source)
    }

    @Test
    fun `显式justify扣尾但尾自然offset不随正文分摊移动且nowrap保原串`() {
        val result = fixture("<p><span class='authored'>$source</span></p>",
            "p{text-align:justify;text-justify:inter-character}")
        val line = result.pages.single().lines.first()
        assertEquals(2, line.endOffset)
        assertEquals(48f, line.rect.width, .01f)
        val natural = fixture("<p>hy</p>", "p{hyphens:none}").pages.single()
        assertEquals(natural.lines.single().rect.width, assertNotNull(line.hyphenTail).offsetX, .001f)
        val glyph = fixture("<p>\u2010</p>", "p{hyphens:none}").pages.single()
        val body = fixture("<p>hy</p>", "p{hyphens:none;width:32px;text-align:justify;text-align-last:justify;text-justify:inter-character}").pages.single()
        val expected = referenceTail(body, glyph, Offset(natural.lines.single().rect.right, line.rect.top))
        val pixels = paintDisplayBoxPage(result.pages.single())
        assertPixels(expected.getSubimage(0, 0, 64, 24), pixels.getSubimage(0, 0, 64, 24))
        val wide = fixture("<p><span class='authored'>$source</span></p>", "p{white-space:nowrap}")
        assertEquals(source, wide.pages.single().lines.single().textLayout.layoutInput.text.text)
        assertNull(wide.pages.single().lines.single().hyphenTail)
        assertSource(result)
        assertSource(wide)
    }

    @Test
    fun `公共min-content消费自动音节点且anywhere更细而manual保完整词`() {
        fun minimum(css: String) = fixture("<p><span class='authored'>$source</span></p>",
            "p{$css}", intrinsic = true)
        val automatic = minimum("")
        val manual = minimum("hyphens:manual")
        val anywhere = minimum("overflow-wrap:anywhere")
        // 冻结真实最小 advance 分别为 56.032013、99.248、10.608；既有分配路径向上取整。
        assertEquals(57f, assertNotNull(automatic.intrinsic).minimum, .001f)
        assertEquals(100f, assertNotNull(manual.intrinsic).minimum, .001f)
        assertEquals(11f, assertNotNull(anywhere.intrinsic).minimum, .001f)
        for (result in listOf(automatic, manual, anywhere)) assertSource(result)
    }

    private data class Fixture(val chapter: EpubChapter, val styled: StyledElement, val pages: List<ReaderPage>,
        val intrinsic: IntrinsicWidths? = null) {
        val source get() = pages.joinToString("") { it.sourceText }
    }

    private fun fixture(body: String, css: String = "", height: Int = 400, cancel: () -> Unit = {}, intrinsic: Boolean = false): Fixture {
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
                val widths = if (!intrinsic) null else {
                    fun find(element: StyledElement): StyledElement? = if (element.tag == "p") element
                        else element.children.filterIsInstance<StyledElement>().firstNotNullOfOrNull(::find)
                    val p = assertNotNull(find(styled.root))
                    val layout = ParagraphLayout(TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr),
                        ChapterCfiIndex(chapter), lease.resolve)
                    val content = InlineContent(0)
                    content.addText(source, layout.span(p.style, null), p.style.whiteSpace, p.sourcePath)
                    layout.intrinsicWidths(assertNotNull(content.finish()), p.style)
                }
                fixture = Fixture(chapter, styled.root, paginateChapterWithImageMetadata(chapter, styled.root, 240, height,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve,
                    trimTextEdges = false, checkCancellation = cancel, imageMetadataFor = { book.probeImageResource(it) },
                    layoutContract = ChapterLayoutContract.FrozenPublication), widths)
                assertTrue(lease.resolutions.any { resolution -> resolution.loaded.any { it.equals("FrozenGeneric", true) } },
                    "正式章节 lease 必须实际加载固定书内字体")
            } finally { lease.close(); fonts.close() }
        }
        return assertNotNull(fixture)
    }

    private fun assertSource(f: Fixture) {
        assertEquals(f.source, ChapterTextCoordinates(f.chapter, f.styled).text)
        val cfi = ChapterCfiIndex(f.chapter)
        val index = ChapterPageIndex(f.chapter, f.pages)
        val scroll = ChapterScrollIndex(f.chapter, ScrollChapterLayout.fromPages(0, f.pages))
        assertEquals(0, f.pages.first().firstOffset)
        assertEquals(f.source.length, f.pages.last().endOffset)
        for (page in f.pages) for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
            assertEquals(run.domStart, cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domStart)))?.offset)
            assertEquals(run.domEnd, cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domEnd)))?.offset)
            val point = assertNotNull(cfi.pointAt(run.domPath, run.domStart))
            assertNotNull(scroll.positionForCfi(point))
            val firstPage = f.pages.indexOfFirst { candidate -> (candidate.lines + candidate.tableLines).any { line ->
                line.sourceRuns.any { it.domPath == run.domPath && run.domStart in it.domStart until it.domEnd }
            } }
            assertEquals(firstPage, index.pageForCfi(point))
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

    private fun firstGlyphEmphasisInk(page: ReaderPage, line: ReaderLine): Int {
        val image = paintDisplayBoxPage(page)
        val glyph = line.textLayout.getBoundingBox(line.layoutStart)
        val centerX = line.layoutOrigin.x + (glyph.left + glyph.right) / 2f
        val area = Rect(centerX - 8f, line.baseline - 20f, centerX + 8f, line.baseline)
        var count = 0
        for (y in floor(area.top).toInt().coerceAtLeast(0) until ceil(area.bottom).toInt().coerceAtMost(image.height)) {
            for (x in floor(area.left).toInt().coerceAtLeast(0) until ceil(area.right).toInt().coerceAtMost(image.width)) {
                val color = image.getRGB(x, y)
                val red = color ushr 16 and 0xff
                val green = color ushr 8 and 0xff
                val blue = color and 0xff
                if (red > 180 && red > green * 1.5 && red > blue * 1.5) count++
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
