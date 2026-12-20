package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubStyleSheet
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CssFirstLetterSelectorTest {
    @Test
    fun `首字伪元素兼容单双冒号并保留类型优先级`() {
        for (source in listOf("p::first-letter", "p:first-letter", "P::FIRST-LETTER")) {
            val selector = assertNotNull(parseCssSelectors(source)).single()
            assertEquals(StyledElementSource.FirstLetter, selector.source, source)
            assertEquals(CssSpecificity(types = 2), selector.specificity, source)
            assertTrue(selector.matches(CssElementContext(EpubElement("p", emptyMap(), emptyList()))), source)
            assertFalse(selector.matches(CssElementContext(EpubElement("span", emptyMap(), emptyList()))), source)
        }
        val universal = assertNotNull(parseCssSelectors("::first-letter")).single()
        assertEquals(CssSpecificity(types = 1), universal.specificity)
        assertTrue(universal.matches(CssElementContext(EpubElement("p", emptyMap(), emptyList()))))
    }

    @Test
    fun `首字规则保留起源元素组合器且不能继续选后代`() {
        val section = CssElementContext(EpubElement("section", emptyMap(), emptyList()))
        val paragraph = CssElementContext(EpubElement("p", mapOf("id" to "first", "class" to "lead"), emptyList()), section)
        val selector = assertNotNull(parseCssSelectors("section > p#first.lead::first-letter")).single()
        assertEquals(CssSpecificity(ids = 1, classes = 1, types = 3), selector.specificity)
        assertTrue(selector.isRuleCandidate(paragraph))
        assertTrue(selector.matches(paragraph))
        assertFalse(selector.matches(CssElementContext(paragraph.element)))
        for (source in listOf("p::first-letter span", "p::first-letter:hover", "p::first-letter::after", "p::first-letter()")) {
            assertNull(parseCssSelectors(source), source)
        }
    }

    @Test
    fun `首字来源与正文及生成内容独立保留`() {
        val rules = CssStyleSheets { null }.readAuthor(listOf(EpubStyleSheet("OPS/book.css", """
            p { color: black }
            p::before { content: '前' }
            p::first-letter, p:first-letter { color: red }
            p::after { content: '后' }
        """.trimIndent()))).rules
        assertEquals(
            listOf(StyledElementSource.Document, StyledElementSource.Before, StyledElementSource.FirstLetter,
                StyledElementSource.FirstLetter, StyledElementSource.After),
            rules.map { it.selector.source },
        )
        assertNull(parseCssSelectors(":not(p::first-letter)"))
        val empty = assertNotNull(parseCssSelectors(":is(p::first-letter)")).single()
        assertEquals(StyledElementSource.Document, empty.source)
        assertEquals(CssSpecificity(), empty.specificity)
        assertFalse(empty.matches(CssElementContext(EpubElement("p", emptyMap(), emptyList()))))
        assertEquals(StyledElementSource.Document, assertNotNull(parseCssSelectors(":is(p, span::first-letter)")).single().source)
    }
}
