package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.position.ChapterCfiIndex
import dev.composeepub.demo.position.ChapterPageIndex
import dev.composeepub.demo.position.hitTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

class InitialLetterPaginationTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun `两行首字下沉与正文绕排并保持原文连续`() {
        val text = "首字下沉测试正文会围绕首字排成多行并继续到后续段落内容。"
        val chapter = chapter(text, "p { initial-letter: 2 }")
        val page = pages(chapter).single()
        assertEquals(text, page.sourceText)
        assertEquals(0, page.firstOffset)
        assertEquals(text.length, page.endOffset)
        val cap = page.lines.first()
        assertEquals("首", cap.textLayout.layoutInput.text.text)
        assertTrue(cap.rect.height >= 39f)
        val firstBody = page.lines.drop(1).first()
        assertTrue(firstBody.layoutOrigin.x >= cap.rect.width + 3.5f)
        assertTrue(firstBody.rect.height > 0f)
        assertTrue(page.textSlices.any { it.layout.layoutInput.text.text == "首" })
        assertEquals(text.count { it == '首' }, page.sourceText.count { it == '首' })
        val index = ChapterCfiIndex(chapter)
        assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
        assertNotNull(index.resolve(assertNotNull(page.endCfi)))
        val hit = ChapterPageIndex(chapter, listOf(page)).hitTest(
            0, cap.rect.center + Offset(1f, 1f),
        )
        assertEquals(0, hit?.offset)
    }

    @Test
    fun `首字下沉跨页时首字与前两行留在同页且只出现一次`() {
        val text = "首字下沉的正文需要足够长以跨过多个页面从而验证首字和首两行不会被拆开。".repeat(3)
        val pages = pages(chapter(text, "p { initial-letter: 2 }"), height = 80)
        assertTrue(pages.size >= 2)
        assertEquals(text, pages.joinToString("", transform = ReaderPage::sourceText))
        assertEquals(text.count { it == '首' }, pages.sumOf { page -> page.sourceText.count { it == '首' } })
        assertTrue(pages.first().lines.first().textLayout.layoutInput.text.text == "首")
        assertTrue(pages.drop(1).none { page ->
            page.lines.any { it.textLayout.layoutInput.text.text == "首" && it.rect.height > 30f }
        })
        val index = ChapterCfiIndex(chapter(text, "p { initial-letter: 2 }"))
        for (page in pages) {
            assertNotNull(index.resolve(assertNotNull(page.firstCfi)))
            assertNotNull(index.resolve(assertNotNull(page.endCfi)))
        }
    }

    @Test
    fun `normal 与前导空白不下沉且不消耗首字`() {
        val normal = pages(chapter("首字不下沉", "p { initial-letter: normal }")).single()
        assertTrue(normal.lines.first().textLayout.layoutInput.text.text != "首" || normal.lines.first().rect.height < 30f)
        assertEquals("首字不下沉", normal.sourceText)

        val spaced = pages(chapter(" 首字前有空白", "p { white-space: pre; initial-letter: 2 }")).single()
        assertEquals(" 首字前有空白", spaced.sourceText)
        assertTrue(spaced.lines.first().rect.height < 30f)
    }

    @Test
    fun `代理对首字作为一个字符下沉`() {
        val text = "\uD840\uDC00字开头"
        val page = pages(chapter(text, "p { initial-letter: 2 }")).single()
        assertEquals(text, page.sourceText)
        assertEquals(2, page.lines.first().layoutEnd)
        assertEquals(text.length, page.endOffset)
        assertEquals(1, page.sourceText.count { it == '\uD840' })
        assertNotNull(ChapterPageIndex(chapter(text, "p { initial-letter: 2 }"), listOf(page)).hitTest(
            0, page.lines.first().rect.center + Offset(1f, 1f),
        ))
    }

    @Test
    fun `首字忽略显式行内字号并与无run控制保持一致`() {
        val control = pages(chapter("首字下沉", "p { initial-letter: 2 }")).single().lines.first()
        val chapter = chapter(
            listOf(
                EpubElement("span", mapOf("style" to "font-size: 32px"), listOf(EpubText("首"))),
                EpubText("字下沉"),
            ),
            "p { initial-letter: 2 }",
        )
        val page = pages(chapter).single()
        assertEquals("首字下沉", page.sourceText)
        val cap = page.lines.first()
        assertEquals("首", cap.textLayout.layoutInput.text.text)
        val style = cap.textLayout.layoutInput.text.spanStyles.first().item
        val controlStyle = control.textLayout.layoutInput.text.spanStyles.first().item
        assertEquals(controlStyle.fontSize, style.fontSize)
        assertEquals(controlStyle.fontWeight, style.fontWeight)
        assertEquals(control.rect.height, cap.rect.height)
        val run = cap.sourceRuns.single()
        assertEquals(0, run.firstOffset)
        assertEquals(1, run.endOffset)
        val cfi = ChapterCfiIndex(chapter)
        val first = assertNotNull(cfi.resolve(assertNotNull(cap.firstCfi)))
        val end = assertNotNull(cfi.resolve(assertNotNull(cap.endCfi)))
        assertEquals(run.domPath, first.sourcePath)
        assertEquals(0, first.offset)
        assertEquals(run.domPath, end.sourcePath)
        assertEquals(1, end.offset)
        assertEquals(cap.firstCfi, cfi.pointAt(first.sourcePath, first.offset))
        assertEquals(cap.endCfi, cfi.pointAt(end.sourcePath, end.offset))
    }

    @Test
    fun `同一块内首段可下沉第二段不重复下沉`() {
        val chapter = blockChapter("首段起始", "第二段文字", "p { initial-letter: 2 }")
        val page = pages(chapter).single()
        assertEquals("首段起始第二段文字", page.sourceText)
        assertEquals(1, page.lines.count { it.textLayout.layoutInput.text.text == "首" && it.rect.height > 30f })
        assertTrue(page.lines.any { it.textLayout.layoutInput.text.text != "首" && it.rect.height < 30f })
    }

    private fun pages(chapter: EpubChapter, height: Int = 300): List<ReaderPage> = paginateChapter(
        chapter, styleChapter(chapter), 320, height, measurer, trimTextEdges = false,
    )

    private fun chapter(text: String, css: String): EpubChapter {
        return chapter(listOf(EpubText(text)), css)
    }

    private fun chapter(content: List<dev.composeepub.demo.epub.EpubNode>, css: String): EpubChapter {
        val path = "OPS/initial-letter.xhtml"
        val body = EpubElement("body", emptyMap(), listOf(
            EpubElement("p", emptyMap(), content),
        ))
        val base = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } " +
            "p { margin: 0 }"
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, base + css)),
        )
    }

    private fun blockChapter(first: String, second: String, css: String): EpubChapter {
        val path = "OPS/initial-letter.xhtml"
        val body = EpubElement("body", emptyMap(), listOf(
            EpubElement("p", emptyMap(), listOf(
                EpubText(first),
                EpubElement("span", mapOf("style" to "display: block"), listOf(EpubText(second))),
            )),
        ))
        val base = "html, body { margin: 0; padding: 0 } body { font-size: 16px; line-height: 20px } p { margin: 0 }"
        return EpubChapter(
            0, path, EpubElement("html", emptyMap(), listOf(body)),
            listOf(EpubStyleSheet(path, base + css)),
        )
    }
}
