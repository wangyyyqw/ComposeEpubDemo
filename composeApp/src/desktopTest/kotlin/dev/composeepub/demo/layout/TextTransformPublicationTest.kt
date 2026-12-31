package dev.composeepub.demo.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.paintDisplayBoxPage
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** 预期来自固定 Flutter 公开函数和正式根段落消费者；真实 ZIP 不改原文或来源码元。 */
class TextTransformPublicationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val reset = "html,body,p,div,table,caption,td{margin:0;padding:0}" +
        "body{font:16px monospace;line-height:24px}table{border-spacing:0}"
    private val picture = ByteArrayOutputStream().also {
        ImageIO.write(BufferedImage(2, 2, BufferedImage.TYPE_INT_RGB), "png", it)
    }.toByteArray()

    @Test
    fun `四种显示变换保留德语土语希腊语补充平面及新Unicode的冻结合同`() {
        val source = "Straße İΣΟΣ𐐨😀 ﬃ ȿაꭰ𐓘𞤢"
        val expected = listOf(
            "none" to source,
            "uppercase" to "STRAßE İΣΟΣ𐐀😀 ﬃ ȿაꭰ𐓘𞤢",
            "lowercase" to "straße iσοσ𐐨😀 ﬃ ȿაꭰ𐓘𞤢",
            "capitalize" to source,
        )
        for ((mode, display) in expected) {
            val f = fixture("<p id='target'>$source</p>", "p{text-transform:$mode}", width = 800)
            assertEquals(display, visible(f.pages.flatMap { it.lines }), mode)
            assertEquals(source, f.source)
            assertSource(f)
            // 搜索与比例使用原文独立串，不能被显示大小写替换。
            assertTrue(ChapterTextCoordinates(f.chapter, f.styled).text.contains("Straße İΣΟΣ𐐨"))
            val reference = fixture("<p id='target'>$display</p>", width = 800)
            val raster = paintDisplayBoxPage(f.pages.single())
            val expectedRaster = paintDisplayBoxPage(reference.pages.single())
            assertTrue(raster.getRGB(0, 0, raster.width, raster.height, null, 0, raster.width).contentEquals(
                expectedRaster.getRGB(0, 0, expectedRaster.width, expectedRaster.height, null, 0, expectedRaster.width)))
        }
    }

    @Test
    fun `根段整体转换且子span仅计算样式不逐run覆盖`() {
        val body = "<p>a<span style='text-transform:lowercase;color:red;font-size:19px'>bC</span>dEf</p>"
        val transformed = fixture(body, "p{text-transform:uppercase}")
        assertEquals("ABCDEF", visible(transformed.pages.flatMap { it.lines }))
        assertEquals("abCdEf", transformed.source)
        assertTrue(transformed.pages.single().lines.single().textLayout.layoutInput.text.spanStyles.isNotEmpty())
        assertSource(transformed)
        val inlineOnly = fixture(body.replace("lowercase", "uppercase"))
        assertEquals("abCdEf", visible(inlineOnly.pages.flatMap { it.lines }))
        assertSource(inlineOnly)
    }

    @Test
    fun `capitalize跨span保持词首且图片标点数字消耗词首硬换行重新开始`() {
        val body = "<p>a<span>bc</span>DEF next-word 9lives !lower <img src='dot.png'/>after<br/>reader</p>"
        val f = fixture(body, "p{text-transform:capitalize;white-space:pre-wrap}img{width:8px;height:8px}", 800)
        assertEquals("AbcDEF Next-word 9lives !lower \uFFFCafter\nReader", visible(f.pages.flatMap { it.lines }))
        val original = fixture(body, "p{white-space:pre-wrap}img{width:8px;height:8px}", 800)
        assertEquals(original.source, f.source)
        assertEquals(original.pages.single().images.map { it.cfi }, f.pages.single().images.map { it.cfi })
        assertSource(f)
    }

    @Test
    fun `表格与caption根变换进入真实列宽和显示而非子块变换`() {
        val body = "<table><caption>Ti<span style='text-transform:uppercase'>Tle</span></caption>" +
            "<tr><td><div style='text-transform:lowercase'>www</div></td></tr></table>"
        val css = "table{font-family:serif}caption{text-transform:lowercase}td{text-transform:uppercase;background:#ddd}"
        val f = fixture(body, css)
        assertEquals("titleWWW", visible(f.pages.flatMap { it.tableLines }))
        assertEquals("TiTlewww", f.source)
        val reference = fixture(body.replace("Ti", "ti").replace("Tle", "tle").replace("www", "WWW"),
            "table{font-family:serif}td{background:#ddd}")
        assertEquals(reference.pages.single().tableLines.last().rect.width,
            f.pages.single().tableLines.last().rect.width, .01f)
        // 格内子块的测列宽也必须消费格根变换，不能保留小写的窄列。
        assertEquals(reference.pages.single().backgrounds.map { it.rect.width },
            f.pages.single().backgrounds.map { it.rect.width })
        assertSource(f)
    }

    @Test
    fun `行内原子盒独立根变换且外段对象偏移不变`() {
        val body = "<p>a<span class='atom'>Cd</span>b</p>"
        val f = fixture(body, "p{text-transform:uppercase}.atom{display:inline-block;text-transform:lowercase}")
        assertEquals("A\uFFFCB", visible(f.pages.flatMap { it.lines }))
        assertEquals("cd", visible(f.pages.flatMap { it.tableLines }))
        assertEquals("aCdb", f.source)
        assertSource(f)
    }

    @Test
    fun `横竖ruby只转换基文而保留原注音及其来源范围`() {
        for (vertical in listOf(false, true)) {
            val f = fixture("<p><ruby>ab<rt>note</rt></ruby>c</p>",
                "p{text-transform:uppercase;${if (vertical) "writing-mode:vertical-rl" else ""}}")
            val lines = f.pages.flatMap { it.lines }
            assertEquals("ABC", visible(lines))
            val ruby = if (vertical) lines.flatMap { it.verticalRubies }.single().glyphs.joinToString("") {
                it.layout.layoutInput.text.text
            } else f.pages.single().rubies.single().layout.layoutInput.text.text
            assertEquals("note", ruby)
            assertEquals("abc", f.source)
            assertSource(f)
        }
    }

    @Test
    fun `浮动慢路径和首字下沉的续片不把中词重新变成词首`() {
        val source = "abcdefghijklmnopqrstuvwxyz".repeat(8)
        val f = fixture("<p><img class='float' src='dot.png'/>$source</p>",
            "p{text-transform:capitalize}.float{float:left;width:50px;height:50px}", width = 160, height = 90)
        assertTrue(f.pages.size > 1)
        assertEquals("A" + source.drop(1), visible(f.pages.flatMap { it.lines }))
        assertEquals("\uFFFC$source", f.source)
        assertSource(f)
        val cap = fixture("<p>abcdefghijk</p>", "p{text-transform:uppercase;initial-letter:2}", width = 180)
        assertEquals("ABCDEFGHIJK", visible(cap.pages.flatMap { it.lines }))
        assertEquals("abcdefghijk", cap.source)
        assertSource(cap)
    }

    @Test
    fun 正文浮图各占一个原文位置且跨页命中与章节坐标一致() {
        val image = "<img src='dot.png'/>"
        val first = "甲😀乙".repeat(18)
        val f = fixture("<p>$image$first</p><p class='right'>$image<span>末</span></p><p>$image</p>",
            "img{float:left;width:24px;height:24px}.right img{float:right}", width = 124, height = 80)
        assertTrue(f.pages.size > 1)
        assertEquals("\uFFFC$first\uFFFC末", f.source)
        assertSource(f)
        val index = ChapterCfiIndex(f.chapter)
        val coordinates = ChapterTextCoordinates(f.chapter, f.styled)
        val images = f.pages.flatMap { it.images }
        assertEquals(listOf(0, first.length + 1, first.length + 3), images.map { it.anchorOffset })
        for ((previous, next) in f.pages.zipWithNext()) assertEquals(previous.endOffset, next.firstOffset)
        for (picture in images.take(2)) {
            val page = f.pages.single { picture in it.images }
            val at = picture.anchorOffset
            assertEquals(picture.cfi, coordinates.cfiForRatio(at.toDouble() / f.source.length))
            assertEquals(at, page.hitTest(picture.rect.center, index)?.offset)
            assertEquals(listOf(picture.rect), page.boundsForRange(at, at + 1))
        }
    }

    @Test
    fun 浮图两侧折叠空格与连续浮图各自只占一次原文位置() {
        val img = "<img src='dot.png'/>"
        val f = fixture("<p>A  $img B</p><p>$img C</p><p>D $img</p><p>$img</p><p>$img $img E</p>",
            "img{float:left;width:16px;height:16px}")
        assertEquals(listOf("A  B", " C", "D ", "  E"), f.pages.single().lines.map { visible(listOf(it)) })
        assertEquals("A \uFFFC B\uFFFC CD \uFFFC\uFFFC \uFFFC E", f.source)
        val images = f.pages.flatMap { it.images }
        assertEquals(listOf(2, 5, 10, 11, 11, 13), images.map { it.anchorOffset })
        assertEquals(8f, images[4].rect.left - images[3].rect.right)
        assertEquals(0f, images[5].rect.left - images[4].rect.right)
        assertSource(f)
    }

    @Test
    fun 段中浮图不拆行且命中原文位置保持在图前文字之后() {
        val img = "<img src='dot.png'/>"
        for (side in listOf("left", "right")) {
            val f = fixture("<p>甲😀$img<span>乙</span></p><p>丙丁</p>",
                "img{float:$side;width:40px;height:48px}")
            val page = f.pages.single()
            val image = page.images.single()
            assertEquals(3, image.anchorOffset)
            assertEquals("甲😀\uFFFC乙丙丁", f.source)
            assertEquals("甲😀乙", visible(page.lines.take(1)))
            assertEquals(0f, image.rect.top)
            assertEquals(if (side == "left") 40f else 0f, page.lines.first().rect.left)
            assertEquals(3, page.hitTest(image.rect.center, ChapterCfiIndex(f.chapter))?.offset)
            assertEquals(listOf(image.rect), page.boundsForRange(3, 4))
            assertSource(f)
        }
    }

    @Test
    fun 段内先安放浮图再按正文指定侧清除() {
        val img = "<img src='dot.png'/>"
        val f = fixture("<p class='both'>${img}甲</p><p class='right'>${img}乙</p><p class='both'>丙</p>",
            "img{float:left;margin:2px 4px 6px 0;width:70px;height:48px}.both{clear:both}.right{clear:right}")
        val page = f.pages.single()
        assertEquals(listOf(0f, 74f, 0f), page.lines.map { it.rect.left })
        assertEquals(listOf(56f, 80f, 136f), page.lines.map { it.rect.top })
        assertEquals(listOf(2f, 82f), page.images.map { it.rect.top })
        assertSource(f)
    }

    @Test
    fun 等宽代码首尾留白参与断行且底色不含外边距() {
        val body = "<p>AA<code>../</code>BB</p>"
        val plain = fixture(body).pages.single().lines.single().rect.width
        val code = fixture("<p><code>../</code></p>").pages.single().lines.single().rect.width
        val css = "code{padding:0 7px;margin:0 3px;background:#ccc}"
        val f = fixture(body, css)
        val page = f.pages.single()
        assertEquals(plain + 20f, page.lines.single().rect.width, .05f)
        assertEquals(code + 14f, page.backgrounds.single().rect.width, .05f)
        assertSource(f)
        val narrow = fixture(body, css, width = plain.toInt() + 1)
        assertTrue(narrow.pages.single().lines.size > 1)
        assertEquals("AA../BB", visible(narrow.pages.single().lines))
        assertSource(narrow)
        val standalone = fixture("<p><code>../</code></p>", css)
        assertEquals("../", visible(standalone.pages.single().lines))
        assertSource(standalone)
    }

    @Test
    fun 嵌套行内留白跨行只在各自首尾计入一次() {
        val text = "x".repeat(35)
        val plain = fixture("<p>$text</p>", width = 800).pages.single().lines.single().rect.width
        val f = fixture("<p><span><span>$text</span></span></p>", "span{padding:0 9px 0 3px}", width = 105)
        val lines = f.pages.single().lines
        assertTrue(lines.size > 2)
        assertEquals(text, visible(lines))
        assertEquals(plain + 24f, lines.sumOf { it.rect.width.toDouble() }.toFloat(), .1f)
        assertSource(f)
    }

    private data class Fixture(val chapter: EpubChapter, val styled: StyledElement, val pages: List<ReaderPage>) {
        val source get() = pages.joinToString("") { it.sourceText }
    }

    private fun fixture(body: String, css: String = "", width: Int = 400, height: Int = 400): Fixture {
        var result: Fixture? = null
        withEpubBook(progressBookEntries(listOf(body), reset + css) + ("OPS/dot.png" to picture)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseLineHeight = null)
            result = Fixture(chapter, styled, paginateChapterWithImageMetadata(chapter, styled, width, height, measurer,
                trimTextEdges = false, checkCancellation = {}, imageMetadataFor = { book.probeImageResource(it) },
                layoutContract = ChapterLayoutContract.FrozenPublication))
        }
        return assertNotNull(result)
    }

    private fun visible(lines: List<ReaderLine>): String = lines.joinToString("") {
        it.textLayout.layoutInput.text.text.substring(it.layoutStart, it.layoutEnd)
    }

    private fun assertSource(f: Fixture) {
        val cfi = ChapterCfiIndex(f.chapter)
        assertEquals(f.source, ChapterTextCoordinates(f.chapter, f.styled).text)
        assertEquals(0, f.pages.first().firstOffset)
        assertEquals(f.source.length, f.pages.last().endOffset)
        for (page in f.pages) for (line in page.lines + page.tableLines) for (run in line.sourceRuns) {
            assertEquals(run.domStart, assertNotNull(cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domStart)))).offset)
            assertEquals(run.domEnd, assertNotNull(cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domEnd)))).offset)
            val bounds = page.boundsForRange(run.firstOffset, run.endOffset)
            if (bounds.isNotEmpty()) {
                val hit = assertNotNull(page.hitTest(bounds.first().center, cfi))
                assertEquals(hit.point, cfi.resolve(assertNotNull(hit.cfi)))
                assertTrue(hit.offset in run.firstOffset..run.endOffset)
            }
        }
    }
}
