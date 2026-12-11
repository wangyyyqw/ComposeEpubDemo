package dev.composeepub.demo.epub

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class EpubResourcePathsTest {
    @Test
    fun `根章节优先根目录唯一同名资源且空基准拒绝歧义`() {
        val paths = EpubResourcePaths(listOf("pic.png", "Other/pic.png"))
        assertEquals("pic.png", paths.resolve("chapter.xhtml", "wrong/pic.png"))
        assertNull(paths.resolve("", "wrong/pic.png"))
        assertEquals("pic.png", paths.resolve("chapter.xhtml", "PIC.PNG"))
    }

    @Test
    fun `同目录精确大小写及编码反斜杠按冻结顺序恢复`() {
        val paths = EpubResourcePaths(listOf("OPS/text/teal.png", "OPS/images/原 图.png", "Other/teal.png"))
        assertEquals("OPS/text/teal.png", paths.resolve("OPS/text/chapter.xhtml", "wrong/teal.png"))
        assertEquals("OPS/images/原 图.png", paths.resolve("OPS/text/chapter.xhtml", "../images/%E5%8E%9F%20%E5%9B%BE.png"))
        assertNull(paths.resolve("OPS/text/chapter.xhtml", "wrong/TEAL.png"))
    }

    @Test
    fun `按目录解析沿用URL清理和归档候选顺序`() {
        val paths = EpubResourcePaths(listOf("OPS/images/card art.png", "Elsewhere/card art.png"))
        assertEquals("OPS/images/card art.png", paths.resolveFromDirectory("OPS/text/?mode=1#part", "../images/card%20art.png"))
        assertNull(paths.resolveFromDirectory("", "card art.png"))
    }

    @Test
    fun `完整路径候选优先于更早相对键别名`() {
        val paths = EpubResourcePaths(
            listOf("OPS/actual/pic.png", "images/pic.png"),
            mapOf("OPS/text/images/pic.png" to "OPS/actual/pic.png"),
        )
        assertEquals("images/pic.png", paths.resolve("OPS/text/chapter.xhtml", "images/pic.png"))
    }

    @Test
    fun `三参图片解析缺失保留原始来源且空来源拒绝`() {
        val paths = EpubResourcePaths(listOf("OPS/images/teal.png"))
        assertEquals(
            EpubImageReference.Archive("OPS/images/teal.png"),
            resolveEpubImageReference("OPS/text/chapter.xhtml", "../images/teal.png", paths),
        )
        val raw = "  /wrong/missing%20card.png?rev=1#part  "
        assertEquals(EpubImageReference.Archive(raw), resolveEpubImageReference("OPS/text/chapter.xhtml", raw, paths))
        assertNull(resolveEpubImageReference("OPS/text/chapter.xhtml", "   ", paths))
    }
}
