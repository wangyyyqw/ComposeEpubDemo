package dev.composeepub.demo.layout

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.syntheticTrueTypeFont
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.ChapterScrollIndex
import dev.composeepub.demo.position.ChapterTextCoordinates
import dev.composeepub.demo.position.boundsForRange
import dev.composeepub.demo.position.hitTest
import dev.composeepub.demo.position.progressBookEntries
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.desktopReaderFontPlatform
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import okio.ByteString.Companion.toByteString

class AtomicInlineBoxPaginationTest {
    @Test
    fun 不换行空格保留原文但不撑高定高脚注图标() {
        render("<p>甲<span class='atom'>&#160;</span>乙</p>") { _, pages, source ->
            val page = pages.single()
            val rect = page.backgrounds.single { it.color == Color.Red }.rect
            assertEquals(19f, rect.width, .01f)
            assertEquals(19f, rect.height, .01f)
            assertEquals("甲\u00a0乙", source)
            assertEquals(source, page.sourceText)
        }
    }

    @Test
    fun `真实空盒宽19及缩放后双侧外边距参与TLR和绘制命中`() {
        for (margin in listOf(0f, 4.5f)) {
            render("<p>甲 <span class='atom'></span> 乙</p>", margin = margin) { chapter, pages, source ->
                val page = pages.single()
                val box = page.inlineBoxes.single()
                val line = page.lines.single()
                val placeholder = line.textLayout.placeholderRects.single()!!
                assertEquals(19f + margin * 18f / 16f * 2f, placeholder.width, .01f)
                assertEquals(19f, box.rect.width, .01f)
                assertEquals(19f, box.rect.height, .01f)
                assertEquals(placeholder.left + line.layoutOrigin.x + margin * 18f / 16f, box.rect.left, .01f)
                assertEquals(box.rect, page.backgrounds.single { it.color == Color.Red }.rect)
                assertEquals("甲  乙", source)
                assertEquals(source, page.sourceText)
                assertTrue('\uFFFC' !in source)
                val hit = assertNotNull(page.hitTest(box.rect.center, ChapterCfiIndex(chapter)))
                assertEquals(box.domPath, hit.point.sourcePath)
                assertEquals(2, hit.offset)
                assertEquals(box.rect, hit.rect)
                assertNotNull(ChapterCfiIndex(chapter).resolve(assertNotNull(hit.cfi)))
                val last = line.sourceRuns.last()
                val glyph = line.textLayout.getBoundingBox(last.layoutEnd - 1).translate(line.layoutOrigin).center
                assertEquals(source.length - 1, assertNotNull(page.hitTest(glyph, ChapterCfiIndex(chapter))).offset)
                assertTrue(page.boundsForRange(source.length - 1, source.length).single().left >= box.rect.right)
            }
        }
    }

    @Test
    fun `段首空盒和盒后空白保持独立来源且空盒本身可命中`() {
        render("<p><span class='atom'></span> 甲😀</p>") { chapter, pages, source ->
            val page = pages.single()
            val box = page.inlineBoxes.single()
            assertEquals(" 甲😀", source)
            assertEquals(source, page.sourceText)
            assertEquals(0, box.anchorOffset)
            assertEquals(5.0625f, box.rect.left, .01f)
            assertNotNull(page.hitTest(box.rect.center, ChapterCfiIndex(chapter)))
            assertEquals(0 to source.length, page.firstOffset to page.endOffset)
            assertTrue(page.lines.single().sourceRuns.all { it.firstOffset >= 0 && it.endOffset <= source.length })
        }
    }

    @Test
    fun `空盒实际宽度决定换行并在跨页后仅绘制和命中一次`() {
        val body = "<p>甲甲甲<span class='atom'></span>乙乙乙乙乙乙乙乙乙乙</p>"
        render(body, width = 72, height = 30) { chapter, pages, source ->
            assertTrue(pages.size > 1)
            assertEquals("甲甲甲乙乙乙乙乙乙乙乙乙乙", source)
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertEquals(1, pages.sumOf { it.inlineBoxes.size })
            val page = pages.single { it.inlineBoxes.isNotEmpty() }
            val box = page.inlineBoxes.single()
            assertTrue(page !== pages.first())
            assertEquals(3, box.anchorOffset)
            assertEquals(5.0625f, box.rect.left, .01f)
            assertNotNull(page.hitTest(box.rect.center, ChapterCfiIndex(chapter)))
            assertEquals(1, pages.sumOf { p -> p.backgrounds.count { it.color == Color.Red } })
            val cfi = ChapterCfiIndex(chapter)
            for (line in pages.flatMap { it.lines }) {
                assertNotNull(cfi.resolve(assertNotNull(line.firstCfi)))
                assertNotNull(cfi.resolve(assertNotNull(line.endCfi)))
            }
            for ((left, right) in pages.zipWithNext()) assertEquals(left.endOffset, right.firstOffset)
        }
    }

    @Test
    fun `纯空盒保留高度背景边框和零来源CFI且发布复制不丢几何`() {
        render("<p><span class='atom' style='border:2px solid blue;padding:3px'></span></p>") { chapter, pages, source ->
            val page = pages.single()
            val box = page.inlineBoxes.single()
            assertEquals("", source)
            assertEquals("", page.sourceText)
            assertEquals(0 to 0, page.firstOffset to page.endOffset)
            assertEquals(29.75f, box.rect.width, .01f)
            assertEquals(29.75f, box.rect.height, .01f)
            assertEquals(box.rect, page.borders.single().rect)
            assertEquals(page.inlineBoxes, page.withImages(emptyList()).inlineBoxes)
            val cfi = ChapterCfiIndex(chapter)
            assertNotNull(cfi.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(page.hitTest(box.rect.center, cfi))
            val index = ChapterPageIndex(chapter, pages)
            assertEquals(0, index.exactPageForCfi(assertNotNull(box.cfi)))
            assertEquals(box.cfi, index.cfiForPage(0))
            val scroll = ScrollChapterLayout.fromPages(chapter.spineIndex, pages)
            assertEquals(page.inlineBoxes, scroll.segments.single().content.inlineBoxes)
            assertNotNull(ChapterScrollIndex(chapter, scroll).positionForCfi(box.cfi, allowNearest = false))
        }
    }

    @Test
    fun `空盒生成内容图片在窄浮动重测保留来源且普通流ruby不回归`() {
        val float = "<span style='float:left;width:45px;height:56px'></span>"
        val body = "<p class='prefixed'>$float" +
            "甲😀甲甲甲甲 <span class='atom'></span> 乙乙乙乙" +
            "<img src='missing.png' style='width:12px;height:9px'/><ruby>丙<rt>bing</rt></ruby>丁丁丁丁</p>"
        render(body, width = 118, height = 80) { chapter, pages, source ->
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertEquals(1, source.count { it == '\uFFFC' })
            assertEquals(1, pages.sumOf { it.inlineBoxes.size })
            assertEquals(1, pages.sumOf { it.images.size })
            val cfi = ChapterCfiIndex(chapter)
            for (page in pages) for (line in page.lines) for (run in line.sourceRuns) {
                assertEquals(source.substring(run.firstOffset, run.endOffset),
                    line.textLayout.layoutInput.text.text.substring(run.layoutStart, run.layoutEnd))
                assertNotNull(cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domStart))))
                assertNotNull(cfi.resolve(assertNotNull(cfi.pointAt(run.domPath, run.domEnd))))
            }
        }
        render(body.replace(float, ""), width = 118, height = 80) { _, pages, source ->
            assertEquals(source, pages.joinToString("") { it.sourceText })
            assertEquals(1, pages.sumOf { it.inlineBoxes.size })
            assertEquals(1, pages.sumOf { it.images.size })
            assertEquals(1, pages.sumOf { it.rubies.size })
        }
    }

    private fun render(body: String, margin: Float = 4.5f, width: Int = 220, height: Int = 100,
        test: (EpubChapter, List<ReaderPage>, String) -> Unit) {
        val css = "html,body,p {margin:0;padding:0} body {font-size:16px;line-height:27.2px} " +
            ".atom {display:inline-block;width:19px;height:19px;margin:0 ${margin}px;vertical-align:middle;background:red}" +
            ".prefixed:before {content:'G'}"
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = prepareChapterStyles(chapter, baseFontSize = 16f, baseLineHeight = null,
                readerStyle = CssReaderStyle(fontSize = 18f, lineHeightMultiplier = 1.6f), loadResource = book::readResource)
            val bytes = syntheticTrueTypeFont()
            val platform = desktopReaderFontPlatform(ApplicationFontSupply(listOf(400, 700).map { weight ->
                ApplicationFontAsset("atomic-$weight.ttf", "builtin_song", weight, FontStyle.Normal,
                    bytes.size.toLong(), bytes.toByteString().sha256().hex())
            }) { bytes })
            val resolver = platform.createResolver()
            val fonts = platform.bookFonts(lazyOf(resolver))
            val lease = fonts.chapterLease(styled, book::readFont)
            try {
                val pages = paginateChapter(chapter, styled.root, width, height,
                    TextMeasurer(resolver, cssDensity, LayoutDirection.Ltr), fontFamilyFor = lease.resolve, trimTextEdges = true)
                test(chapter, pages, ChapterTextCoordinates(chapter, styled.root).text)
            } finally { lease.close(); fonts.close() }
        }
    }
}
