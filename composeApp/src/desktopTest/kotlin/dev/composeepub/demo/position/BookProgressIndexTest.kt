package dev.composeepub.demo.position

import dev.composeepub.demo.epub.withEpubBook
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BookProgressIndexTest {
    @Test
    fun `字节权重与章内比例相乘且精确边界定位下一可读章`() {
        val index = BookProgressIndex.fromUncompressedSizes(listOf(100, 0, 300))
        assertFalse(index.estimated)
        assertEquals(listOf(0L, 100L, 100L), index.chapterStarts)
        assertEquals(0.125, index.percentOf(0, 0.5))
        assertEquals(0.25, index.percentOf(1, 1.0))
        assertEquals(BookProgressLocation(0, 0.0), index.locate(Double.NaN))
        assertEquals(BookProgressLocation(2, 0.0), index.locate(0.25))
        assertEquals(BookProgressLocation(2, 0.5), index.locate(0.625))
        assertEquals(BookProgressLocation(2, 1.0), index.locate(1.5))
        assertEquals(0.0, index.percentOf(-1, 1.0))
        assertEquals(1.0, index.percentOf(3, 0.0))
    }

    @Test
    fun `未知大小整本等权而排除章的未知值不影响真实字节权重`() {
        for (unknown in listOf(null, -1L)) {
            val fallback = BookProgressIndex.fromUncompressedSizes(listOf(100, unknown, 300), setOf(2))
            assertTrue(fallback.estimated)
            assertEquals(listOf(1L, 1L, 0L), fallback.chapterWeights)
            assertEquals(0.75, fallback.percentOf(1, 0.5))
            val omitted = BookProgressIndex.fromUncompressedSizes(listOf(100, unknown, 300), setOf(1))
            assertFalse(omitted.estimated)
            assertEquals(listOf(100L, 0L, 300L), omitted.chapterWeights)
        }
        assertEquals(listOf(1L, 1L), BookProgressIndex.fromUncompressedSizes(listOf(0, 0)).chapterWeights)
        assertNull(BookProgressIndex.fromUncompressedSizes(listOf(100), setOf(0)).locate(0.5))
        assertNull(BookProgressIndex.fromUncompressedSizes(emptyList()).locate(0.5))
    }

    @Test
    fun `正式打开只读 ZIP 元数据且排除 nav 和 linear no 保留原 spine CFI`() {
        val entries = progressBookEntries(listOf("<p>甲</p>", "<p>乙乙乙</p>")) .toMutableMap()
        val opf = entries.getValue("OPS/book.opf").decodeToString().replace(
            "<spine>", "<spine><itemref idref=\"nav\"/><itemref idref=\"missing\"/>",
        ).replace("<itemref idref=\"chapter1\"/>", "<itemref idref=\"chapter1\" linear=\"no\"/>")
        entries["OPS/book.opf"] = opf.encodeToByteArray()
        withEpubBook(entries, corruptDeflate = "OPS/chapter0.xhtml") { book ->
            assertEquals(4, book.chapters.size)
            assertEquals(listOf(0L, 0L, entries.getValue("OPS/chapter0.xhtml").size.toLong(), 0L), book.progressIndex.chapterWeights)
            assertEquals(setOf(0, 1, 3), book.progressIndex.excluded)
            assertFalse(book.progressIndex.estimated)
            assertEquals(2, book.chapterIndexForCfi("epubcfi(/6/6[chapter0]!/4/2/1:0)"))
            assertEquals(BookProgressLocation(2, 1.0), book.progressIndex.locate(1.0))
        }
    }

    @Test
    fun `正式 ZIP 全部 spine 文件缺失时不恢复为等权可读章`() {
        val entries = progressBookEntries(listOf("<p>甲</p>", "<p>乙</p>")).toMutableMap()
        entries.remove("OPS/chapter0.xhtml")
        entries.remove("OPS/chapter1.xhtml")
        withEpubBook(entries) { book ->
            assertEquals(listOf("OPS/chapter0.xhtml", "OPS/chapter1.xhtml"), book.chapters.map { it.path })
            assertEquals(setOf(0, 1), book.progressIndex.excluded)
            assertEquals(listOf(0L, 0L), book.progressIndex.chapterWeights)
            assertEquals(0L, book.progressIndex.totalWeight)
            assertTrue(book.progressIndex.estimated)
            for (percent in listOf(0.0, 0.5, 1.0)) assertNull(book.progressIndex.locate(percent))
        }
    }

    @Test
    fun `正式 ZIP 零字节可读章参与等权降级而缺失章继续排除`() {
        val entries = progressBookEntries(listOf("<p>甲</p>", "<p>乙</p>")).toMutableMap()
        entries["OPS/chapter0.xhtml"] = byteArrayOf()
        entries.remove("OPS/chapter1.xhtml")
        withEpubBook(entries) { book ->
            assertEquals(2, book.chapters.size)
            assertEquals(setOf(1), book.progressIndex.excluded)
            assertEquals(listOf(1L, 0L), book.progressIndex.chapterWeights)
            assertEquals(1L, book.progressIndex.totalWeight)
            assertTrue(book.progressIndex.estimated)
            assertEquals(BookProgressLocation(0, 0.5), book.progressIndex.locate(0.5))
            assertEquals(BookProgressLocation(0, 1.0), book.progressIndex.locate(1.0))
        }
    }
}

/** 正式 ZIP/OPF/XHTML 输入；不绕过 EpubBook 或作者样式解析。 */
internal fun progressBookEntries(bodies: List<String>, css: String = ""): Map<String, ByteArray> = buildMap {
    put("mimetype", "application/epub+zip".encodeToByteArray())
    put("META-INF/container.xml", "<container><rootfiles><rootfile full-path=\"OPS/book.opf\"/></rootfiles></container>".encodeToByteArray())
    val manifest = bodies.indices.joinToString("") { "<item id=\"chapter$it\" href=\"chapter$it.xhtml\" media-type=\"application/xhtml+xml\"/>" }
    val spine = bodies.indices.joinToString("") { "<itemref idref=\"chapter$it\"/>" }
    put("OPS/book.opf", ("<package><metadata><title>进度测试</title></metadata><manifest>$manifest" +
        "<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/>" +
        "<item id=\"missing\" href=\"absent.xhtml\" media-type=\"application/xhtml+xml\"/>" +
        "</manifest><spine>$spine</spine></package>").encodeToByteArray())
    put("OPS/nav.xhtml", "<html><head/><body><nav epub:type=\"toc\"><ol><li><a href=\"chapter0.xhtml\">正文</a></li></ol></nav></body></html>".encodeToByteArray())
    bodies.forEachIndexed { index, body ->
        put("OPS/chapter$index.xhtml", "<html><head><style>$css</style></head><body>$body</body></html>".encodeToByteArray())
    }
}
