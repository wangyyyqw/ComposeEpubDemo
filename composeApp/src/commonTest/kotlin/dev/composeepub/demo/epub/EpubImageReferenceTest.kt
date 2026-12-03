package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EpubImageReferenceTest {
    @Test
    fun `图片远程来源仅移除片段并保留原查询及转义`() {
        val key = "HTTPS://example.org/A%2fb.png?width=720&token=a%2Bb"
        assertEquals(EpubImageReference.Remote(key), resolveEpubImageReference("OPS/a.xhtml", "$key#crop"))
        assertEquals(EpubImageReference.Remote("http://example.org/a?x=1"), resolveEpubImageReference("OPS/a", "http://example.org/a?x=1"))
        assertNull(resolveEpubPath("OPS/a.xhtml", key))
    }

    @Test
    fun `图片包内来源沿用既有严格路径解析`() {
        assertEquals(
            EpubImageReference.Archive("OPS/Images/封面+1.png"),
            resolveEpubImageReference("OPS/Text/a.xhtml", "../Images/%E5%B0%81%E9%9D%A2+1.png?x=1#crop"),
        )
        for (href in listOf("", "//example.org/a", "data:image/png,x", "file:/a", "ftp://example.org/a", "../../../a", "../%ff.png")) {
            assertNull(resolveEpubImageReference("OPS/Text/a.xhtml", href), href)
        }
    }

    @Test
    fun `缺少HTTP主机或包含路径歧义时拒绝图片来源`() {
        for (href in listOf("http:foo", "https:///a", "https://?a", "https://example.org/a b", "https://example.org\\a")) {
            assertNull(resolveEpubImageReference("OPS/a.xhtml", href), href)
        }
    }
}
