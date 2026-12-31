package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.DocumentPoint
import dev.composeepub.demo.position.progressBookEntries
import kotlinx.coroutines.CancellationException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MissingImagePaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
    private val baseCss = "html,body,p,div,figure {margin:0;padding:0} " +
        "body {font-family:monospace;font-size:16px;line-height:24px;text-align:left}"

    @Test
    fun `仅收起归档中缺失且没有高度和比例的空替代文本装饰图`() {
        val html = "<div><img alt='' src='missing.png' style='width:100%'/></div><p>正文</p>"
        withChapter(html) { book, chapter ->
            val page = paginate(book, chapter).single()
            assertTrue(page.images.isEmpty())
            assertEquals(0f, page.lines.single().rect.top, .5f)
            assertSource(chapter, listOf(page), "正文")
        }
        for (css in listOf("img{height:36px}", "img{aspect-ratio:3/1}")) {
            withChapter(html, css) { book, chapter ->
                assertTrue(paginate(book, chapter).single().images.single().rect.height > 0f)
            }
        }
        withChapter(html, bytes = byteArrayOf(0, 1, 2)) { book, chapter ->
            assertTrue(paginate(book, chapter).flatMap { it.images }.single().rect.height > 0f)
        }
    }

    @Test
    fun `缺失空资源和损坏资源的纯图父块保留图片占高与叶CFI而不生成文本行`() {
        for (tag in listOf("p", "div", "figure")) for (bytes in listOf(null, byteArrayOf(), byteArrayOf(0, 1, 2))) {
            withChapter("<p>前😀</p><$tag class='image'><img src='missing.png'/></$tag><p>后</p>",
                ".image {margin-top:12px;margin-bottom:18px}", bytes) { book, chapter ->
                val pages = paginate(book, chapter)
                val page = pages.single()
                val image = page.images.single()
                assertNull(image.bitmap)
                assertEquals(300f, image.rect.width, .5f)
                assertEquals(144f, image.rect.height, .5f)
                assertEquals(2, page.lines.size)
                assertEquals(page.lines.first().rect.bottom + 12f, image.rect.top, .5f)
                assertEquals(image.rect.bottom + 18f, page.lines.last().rect.top, .5f)
                assertEquals(3, image.anchorOffset)
                assertSource(chapter, pages, "前😀后")
            }
        }
    }

    @Test
    fun `缺图单双边声明百分比和CSS优先级使用正式图片尺寸分支`() {
        val cases = listOf(
            "width='60'" to Size(60f, 45f),
            "height='40'" to Size(300f, 40f),
            "width='90' height='35'" to Size(90f, 35f),
            "width='50%'" to Size(150f, 112.5f),
            "height='50%'" to Size(300f, 120f),
            "width='80' style='width:120px'" to Size(120f, 90f),
            "style='max-width:50px'" to Size(50f, 144f),
            "width='600' height='400'" to Size(300f, 240f),
        )
        for ((attributes, size) in cases) {
            withChapter("<p>前</p><p><img src='missing.png' $attributes/></p><p>后</p>") { book, chapter ->
                val pages = paginate(book, chapter)
                val image = pages.flatMap { it.images }.single()
                assertEquals(size.width, image.contentRect.width, .5f, attributes)
                assertEquals(size.height, image.contentRect.height, .5f, attributes)
                assertEquals(300f, image.rect.width, .5f, attributes)
                assertSource(chapter, pages, "前后")
            }
        }
    }

    @Test
    fun `嵌套纯图容器的百分比取真实父内容宽且不叠加段落缩进`() {
        for ((parentWidth, size) in listOf(200 to Size(100f, 75f), 120 to Size(60f, 45f))) {
            val body = "<p>前</p><div class='frame'><p><a><span><img src='missing.png' width='50%'/></span></a></p></div><p>后</p>"
            withChapter(body, ".frame {width:${parentWidth}px;padding:10px;margin-left:7px} p {text-indent:32px}") { book, chapter ->
                val pages = paginate(book, chapter)
                val image = pages.flatMap { it.images }.single()
                assertEquals(17f, image.rect.left, .5f)
                assertEquals(size.width, image.contentRect.width, .5f)
                assertEquals(size.height, image.contentRect.height, .5f)
                assertEquals(300f, image.rect.width, .5f)
                assertSource(chapter, pages, "前后")
            }
        }
    }

    @Test
    fun `纯图提升后保留父段居中右齐RTL起始及图片边框原点`() {
        for ((alignment, expectedLeft) in listOf("text-align:center" to 120f, "text-align:right" to 240f,
            "text-align:start;direction:rtl" to 240f)) {
            withChapter("<p>前</p><p class='image'><img src='missing.png' width='60'/></p><p>后</p>",
                ".image {$alignment}") { book, chapter ->
                val pages = paginate(book, chapter)
                assertEquals(expectedLeft, pages.flatMap { it.images }.single().rect.left, .5f)
                assertSource(chapter, pages, "前后")
            }
        }
        withChapter("<p>前</p><p class='image'><img src='missing.png' width='60' style='border:2px solid black;background:blue'/></p><p>后</p>",
            ".image {text-align:center}") { book, chapter ->
            val page = paginate(book, chapter).single()
            val image = page.images.single()
            assertEquals(120f, image.rect.left, .5f)
            assertEquals(118f, page.backgrounds.single().rect.left, .5f)
            assertEquals(64f, page.backgrounds.single().rect.width, .5f)
            assertEquals(page.backgrounds.single().rect, page.borders.single().rect)
            assertSource(chapter, listOf(page), "前后")
        }
    }

    @Test
    fun `纯图祖先的正负外边距在图片前后分别折叠一次`() {
        for ((innerTop, innerBottom, before, after) in listOf(
            listOf(12, 16, 24, 30), listOf(-6, -4, 18, 26),
        )) {
            withChapter("<p>前</p><div class='outer'><p class='inner'> \n<img src='missing.png' width='60'/> </p></div><p>后</p>",
                ".outer {margin-top:24px;margin-bottom:30px} .inner {margin-top:${innerTop}px;margin-bottom:${innerBottom}px}") { book, chapter ->
                val page = paginate(book, chapter).single()
                val image = page.images.single()
                assertEquals(page.lines.first().rect.bottom + before, image.rect.top, .5f)
                assertEquals(image.rect.bottom + after, page.lines.last().rect.top, .5f)
                assertSource(chapter, listOf(page), "前后")
            }
        }
    }

    @Test
    fun `前后正文混排图仍保留行内对象字符与真实来源`() {
        withChapter("<p>前😀<img src='missing.png' width='24' height='16'/><span>后</span></p>") { book, chapter ->
            val pages = paginate(book, chapter)
            val image = pages.flatMap { it.images }.single()
            assertEquals(Size(24f, 16f), image.rect.size)
            assertEquals(3, image.anchorOffset)
            assertTrue(pages.flatMap { it.lines }.any { it.sourceMarkers.any { marker -> marker.kind == ReaderSourceMarkerKind.Image } })
            assertSource(chapter, pages, "前😀\uFFFC后")
        }
    }

    @Test
    fun `硬换行和不可折叠空白不会被误认为纯图并吞掉原文`() {
        for (body in listOf("<p>甲<img src='missing.png' width='24' height='16'/><br/>乙</p>",
            "<p>甲&#160;<img src='missing.png' width='24' height='16'/>乙</p>")) {
            withChapter(body) { book, chapter ->
                val pages = paginate(book, chapter)
                val expected = if ("<br/>" in body) "甲\uFFFC\n乙" else "甲\u00a0\uFFFC乙"
                assertSource(chapter, pages, expected)
            }
        }
    }

    @Test
    fun `纯图跨页与改宽取消后几何和原文CFI均可恢复`() {
        val body = "<p>头</p>" + (0..5).joinToString("") { "<p>段$it😀</p><p><img src='missing.png' width='50%'/></p>" } + "<p>尾</p>"
        withChapter(body) { book, chapter ->
            val styled = styleChapter(chapter)
            var checks = 0
            assertFailsWith<CancellationException> {
                paginateChapterWithImageMetadata(chapter, styled, 300, 240, measurer,
                    checkCancellation = { if (++checks == 200) throw CancellationException("取消纯图构流") },
                    imageMetadataFor = book::probeImageResource)
            }
            for (width in listOf(300, 220)) {
                val expected = paginate(book, chapter, width)
                val actual = paginate(book, chapter, width)
                assertTrue(actual.size > 1)
                assertEquals(expected.map { it.lines.map { line -> line.rect } }, actual.map { it.lines.map { line -> line.rect } })
                assertEquals(expected.map { it.images }, actual.map { it.images })
                assertEquals(expected.map { it.firstCfi to it.endCfi }, actual.map { it.firstCfi to it.endCfi })
                assertSource(chapter, actual, "头" + (0..5).joinToString("") { "段$it😀" } + "尾")
            }
        }
    }

    @Test
    fun `破损资源正式结构保留两页全部152原文和图片插入点`() {
        val first = "这一页是完整的。它用来确认：即使书里存在损坏的资源，正常的章节仍然应当可以打开与阅读。"
        val second = "下面这张图片在 manifest 中有记录，但压缩包里没有对应的文件。阅读器应当跳过它，或显示占位图，而不是让整章失败。"
        val last = "目录里还有一项指向不存在的第三章。点击它时应当停留在原处，或给出提示，不应崩溃。"
        val body = "<h1>第一章 尚存的一页</h1><p>$first</p><p>$second</p><p><img src='missing.png'/></p><p>$last</p>"
        val css = "body {margin:1.2em;line-height:1.7} h1 {text-align:center;font-size:1.4em} p {text-indent:2em;margin:.5em 0}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f))
            val pages = paginateChapterWithImageMetadata(chapter, styled, 358, 812, measurer,
                checkCancellation = {}, imageMetadataFor = book::probeImageResource)
            val image = pages.flatMap { it.images }.single()
            assertEquals(2, pages.size)
            assertEquals(487.2f, image.rect.height, .5f)
            assertEquals(16f * 1.2f, image.rect.left, .5f)
            assertEquals(112, image.anchorOffset)
            assertTrue(pages.flatMap { it.lines }.all { it.sourceRuns.isNotEmpty() })
            assertSource(chapter, pages, "第一章 尚存的一页$first$second$last".also { assertEquals(152, it.length) })
        }
    }

    private fun withChapter(body: String, css: String = "", bytes: ByteArray? = null, test: (EpubBook, EpubChapter) -> Unit) {
        val entries = progressBookEntries(listOf(body), baseCss + css).toMutableMap()
        if (bytes != null) entries["OPS/missing.png"] = bytes
        withEpubBook(entries) { book -> test(book, book.loadChapter(0)) }
    }

    private fun paginate(book: EpubBook, chapter: EpubChapter, width: Int = 300) =
        paginateChapterWithImageMetadata(chapter, styleChapter(chapter), width, 240, measurer,
            trimTextEdges = false, checkCancellation = {}, imageMetadataFor = book::probeImageResource)

    private fun assertSource(chapter: EpubChapter, pages: List<ReaderPage>, text: String) {
        assertEquals(text, pages.joinToString("") { it.sourceText })
        val cfi = ChapterCfiIndex(chapter)
        var offset = 0
        for (page in pages) {
            assertEquals(offset, page.firstOffset)
            for (line in page.lines) {
                assertEquals(offset, line.firstOffset)
                offset = line.endOffset
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
            for (image in page.images) assertEquals(DocumentPoint(assertNotNull(image.domPath), null),
                cfi.resolve(assertNotNull(image.cfi)))
            assertEquals(offset, page.endOffset)
        }
        assertEquals(text.length, offset)
    }
}
