package dev.composeepub.demo.ui

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssAuthorStyles
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText
import dev.composeepub.demo.layout.ParagraphLayoutCache
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.position.ChapterTextCoordinates
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue

class ReaderCacheEvictionTest {
    @Test
    fun 重排淘汰旧样式后仍可命中新样式并按预算释放() {
        val cache = ReaderContentCache(maxPrepared = 1)
        val root = EpubElement("body", emptyMap(), listOf(EpubText("正文")))
        val chapter = EpubChapter(0, "a.xhtml", root, emptyList())
        val author = CssAuthorStyles(emptyList(), emptyList())
        val styled = prepareChapterStyles(chapter)
        val value = PreparedChapter(styled, ChapterTextCoordinates(chapter, styled.root))
        cache.putChapter(chapter)
        fun store(height: Int) = cache.putPrepared(chapter, author, 180, height, false, 16f, null, null, value)
        store(147)
        val bytes = cache.styledBytes
        store(146)
        assertTrue(bytes > 0)
        assertEquals(bytes, cache.styledBytes)
        assertSame(value, cache.prepared(chapter, author, 180, 146, false, 16f, null, null))
        assertSame(chapter, cache.chapter(0, chapter.path))
        assertTrue(cache.evictOne())
        assertEquals(0L, cache.styledBytes)
        assertSame(chapter, cache.chapter(0, chapter.path))
    }

    @Test
    fun 段落淘汰按实际移除的条目扣减字节() {
        val cache = ParagraphLayoutCache(maxEntries = 1)
        val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
        fun measure(text: AnnotatedString) = cache.measure(
            measurer, "", text, TextStyle(), true, Constraints(), LayoutDirection.Ltr, cssDensity, emptyList(),
        ) { measurer.measure(text) }
        measure(AnnotatedString("甲"))
        val bytes = cache.retainedBytes
        val second = measure(AnnotatedString("乙丙"))
        assertTrue(cache.retainedBytes > bytes)
        assertSame(second, measure(AnnotatedString("乙丙")))
        assertTrue(cache.evictOne())
        assertEquals(0L, cache.retainedBytes)
        assertEquals(2L, cache.evictionCount)
    }
}
