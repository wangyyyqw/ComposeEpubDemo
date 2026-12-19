package dev.composeepub.demo.position

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.styleChapter
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.ReaderPage
import dev.composeepub.demo.layout.paginateChapter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PagePositionTest {
    @Test
    fun `字形和图片框可往返到原文位置`() {
        val path = "chapter.xhtml"
        val paragraph = EpubElement("p", emptyMap(), listOf(
            EpubText("A😀"),
            EpubElement("img", mapOf("src" to "image.png", "width" to "28", "height" to "16"), emptyList()),
            EpubText("B"),
        ))
        val bidi = EpubElement("p", mapOf("dir" to "rtl"), listOf(EpubText("אב")))
        val chapter = EpubChapter(0, path, EpubElement("html", emptyMap(), listOf(
            EpubElement("head", emptyMap(), emptyList()),
            EpubElement("body", emptyMap(), listOf(paragraph, bidi)),
        )), listOf(EpubStyleSheet(path, "p:first-child::before { content: '标题 '; }")))
        val index = ChapterCfiIndex(chapter)
        val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
        val page = paginateChapter(chapter, styleChapter(chapter), 320, 480, measurer).single()

        assertEquals("A😀\uFFFCBאב", page.sourceText)
        val emoji = page.boundsForRange(1, 3).single()
        assertEquals(listOf(emoji), page.boundsForRange(2, 3))
        val textHit = assertNotNull(page.hitTest(emoji.center, index))
        assertEquals(1, textHit.offset)
        assertEquals(DocumentPoint(listOf(1, 0, 0), 1), textHit.point)
        assertEquals(textHit.point, index.resolve(assertNotNull(textHit.cfi)))

        val image = page.images.single()
        val imageHit = assertNotNull(page.hitTest(image.rect.center, index))
        assertEquals(3, imageHit.offset)
        assertEquals(DocumentPoint(listOf(1, 0, 1), null), imageHit.point)
        assertEquals(imageHit.point, index.resolve(assertNotNull(imageHit.cfi)))
        assertEquals(listOf(image.rect), page.boundsForRange(3, 4))

        val first = page.lines.first()
        val generated = first.textLayout.getBoundingBox(first.layoutStart).translate(first.layoutOrigin)
        assertNull(page.hitTest(generated.center, index))
        val (right, left) = page.boundsForRange(5, 7)
        assertTrue(right.center.x > left.center.x)
        assertEquals(6, assertNotNull(page.hitTest(left.center, index)).offset)
    }

    private fun positioned(css: String, body: String, check: (ReaderPage, ChapterCfiIndex) -> Unit) {
        withEpubBook(progressBookEntries(listOf(body), "body,p{margin:0} $css")) { book ->
            val chapter = book.loadChapter(0)
            val measurer = TextMeasurer(createFontFamilyResolver(), Density(1f), LayoutDirection.Ltr)
            val page = paginateChapter(chapter, styleChapter(chapter), 320, 360, measurer).single()
            check(page, ChapterCfiIndex(chapter))
        }
    }

    @Test
    fun 组合字符与展开制表符按同一原文区间返回完整字形() = positioned(
        "p{font:16px monospace;white-space:pre;tab-size:4}",
        "<p>a\tb\ne\u0301😀山</p>",
    ) { page, index ->
        val path = page.lines.first().sourceRuns.first().domPath
        val tab = page.boundsForRange(1, 2)
        assertEquals(3, tab.size)
        assertEquals(tab, page.boundsForDocumentRange(DocumentRange(DocumentPoint(path, 1), DocumentPoint(path, 2))))
        for (rect in tab) assertEquals(1, assertNotNull(page.hitTest(rect.center, index)).offset)
        for (offset in listOf(4, 6)) {
            val rect = page.boundsForRange(offset, offset + 2).single()
            val inner = DocumentRange(DocumentPoint(path, offset + 1), DocumentPoint(path, offset + 2))
            assertEquals(listOf(rect), page.boundsForDocumentRange(inner))
            assertEquals(listOf(rect), page.boundsForRange(offset + 1, offset + 2))
            assertEquals(offset, assertNotNull(page.hitTest(rect.center, index)).offset)
        }
    }

    @Test
    fun 嵌套平移缩放后文字命中与两种原文范围一致() = positioned(
        "div{transform:translate(100px,40px)}p{transform:scale(1.5);transform-origin:left top}",
        "<div><p>山海</p></div>",
    ) { page, index ->
        val line = page.lines.single()
        val raw = line.textLayout.getBoundingBox(line.layoutStart).translate(line.layoutOrigin).intersect(line.rect)
        val expected = Rect(raw.topLeft * 1.5f + Offset(100f, 40f), raw.size * 1.5f)
        assertEquals(expected, page.boundsForRange(0, 1).single())
        val hit = assertNotNull(page.hitTest(expected.center, index))
        assertEquals(0, hit.offset)
        assertEquals(expected, hit.rect)
        assertEquals(hit.point, index.resolve(assertNotNull(hit.cfi)))
        val range = DocumentRange(hit.point, DocumentPoint(hit.point.sourcePath, 1))
        assertEquals(listOf(expected), page.boundsForDocumentRange(range))
        assertNull(page.hitTest(raw.center, index))
    }

    @Test
    fun 旋转图片按实际区域命中且排除包围框空角() = positioned(
        "p{transform:translate(120px,50px) rotate(45deg);transform-origin:left top}",
        "<p><img src='a.png' width='60' height='20'/>图</p>",
    ) { page, index ->
        val image = page.images.single()
        val point = image.contentRect.center
        val center = Offset(120f + (point.x - point.y) * .70710677f, 50f + (point.x + point.y) * .70710677f)
        val hit = assertNotNull(page.hitTest(center, index))
        assertEquals(image.cfi, hit.cfi)
        assertEquals(hit.rect, page.boundsForRange(0, 1).single())
        assertEquals(56.57f, hit.rect.width, .02f)
        assertNull(page.hitTest(hit.rect.topRight + Offset(-2f, 2f), index))
        assertNull(page.hitTest(point, index))
    }

    @Test
    fun 圆形裁剪与祖先平移同时作用于图片命中() = positioned(
        "div{transform:translate(90px,20px)}p{width:100px;height:100px;clip-path:circle(30px at 50px 50px)}",
        "<div><p><img src='a.png' width='100' height='100'/></p></div>",
    ) { page, index ->
        val hit = assertNotNull(page.hitTest(Offset(140f, 70f), index))
        assertEquals(Rect(110f, 40f, 170f, 100f), hit.rect)
        assertNull(page.hitTest(Offset(112f, 42f), index))
        val end = DocumentPoint(hit.point.sourcePath.dropLast(1) + 1, null)
        assertEquals(listOf(hit.rect), page.boundsForDocumentRange(DocumentRange(hit.point, end)))
    }

    @Test
    fun 多边形与圆角的透明区域不截获点击() {
        for (clip in listOf("polygon(0 0,100% 0,50% 100%)", "inset(0 round 40px)")) {
            positioned(
                "p{width:100px;height:100px;clip-path:$clip}",
                "<p><img src='a.png' width='100' height='100'/></p>",
            ) { page, index ->
                assertNotNull(page.hitTest(Offset(50f, 50f), index), clip)
                assertNull(page.hitTest(Offset(3f, 96f), index), clip)
                assertNull(page.hitTest(Offset(97f, 96f), index), clip)
            }
        }
    }

    @Test
    fun 平移后的多边形计入闭合边并区分两种填充规则() {
        val points = "0 0,100% 0,100% 100%,0 100%"
        for (polygon in listOf(points, "$points,$points", "evenodd,$points,$points")) {
            positioned(
                "p{width:240px;height:40px;transform:translateX(90px);clip-path:polygon($polygon)}",
                "<p><img src='a.png' width='18' height='18'/></p>",
            ) { page, index ->
                val image = page.images.single()
                val point = image.contentRect.center
                val moved = point + Offset(90f, 0f)
                assertNull(page.hitTest(point, index))
                val hit = page.hitTest(moved, index)
                if (polygon.startsWith("evenodd")) assertNull(hit, polygon)
                else assertEquals(image.cfi, assertNotNull(hit, polygon).cfi)
            }
        }
    }

    @Test
    fun 不可逆变换保留原文且没有可见命中或高亮() = positioned(
        "p{transform:scale(0)}", "<p>山海</p>",
    ) { page, index ->
        assertEquals("山海", page.sourceText)
        assertTrue(page.boundsForRange(0, 2).isEmpty())
        assertNull(page.hitTest(page.lines.single().rect.center, index))
    }
}
