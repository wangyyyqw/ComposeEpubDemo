package dev.composeepub.demo.css

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class CssSelectorScopeTest {
    @Test
    fun `局部标记只看目标compound且保留伪类原specificity`() {
        for (source in listOf("p", "*", ".wrapper p", "#parent > p", ":where(.wrapper) p")) {
            assertEquals(false, assertNotNull(parseCssSelectors(source)).single().locallyScoped, source)
        }
        for (source in listOf("p.local", "p#one", "p[data-local]", "p:first-child", "p:where(p)", "p:is(p)", "p:not(div)")) {
            assertEquals(true, assertNotNull(parseCssSelectors(source)).single().locallyScoped, source)
        }
        assertEquals(CssSpecificity(types = 1), assertNotNull(parseCssSelectors("p:where(p)")).single().specificity)
        assertEquals(CssSpecificity(types = 2), assertNotNull(parseCssSelectors("p:is(p)")).single().specificity)
    }
}
