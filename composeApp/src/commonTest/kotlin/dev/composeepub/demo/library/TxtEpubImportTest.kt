package dev.composeepub.demo.library

import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubTocSource
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import okio.FileSystem

class TxtEpubImportTest {
    @Test
    fun decodesUtf8AndBothBomUtf16OrdersStrictly() {
        val text = "中文 😀\n正文"
        assertEquals(text, TxtTextDecoder.decode(byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + text.encodeToByteArray()))
        assertEquals(text, TxtTextDecoder.decode(utf16WithBom(text, littleEndian = true)))
        assertEquals(text, TxtTextDecoder.decode(utf16WithBom(text, littleEndian = false)))
        assertFailsWith<TxtImportException> { TxtTextDecoder.decode(byteArrayOf(0xc3.toByte(), 0x28)) }
        assertFailsWith<TxtImportException> { TxtTextDecoder.decode(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x41)) }
        assertFailsWith<TxtImportException> { TxtTextDecoder.decode(byteArrayOf(0xff.toByte(), 0xfe.toByte(), 0x00.toByte(), 0xd8.toByte())) }
    }

    @Test
    fun removesWhitespaceOnlyLinesAndIndentThenSplitsClearChapterHeadings() {
        val chapters = splitTxtChapters("  前言正文\n \t　\n　第一章 起点\n\t章节正文  保留行内空格\n\n第二章 继续\n正文")
        assertEquals(listOf("前言", "第一章 起点", "第二章 继续"), chapters.map { it.title })
        assertEquals(listOf("前言正文"), chapters[0].paragraphs)
        assertEquals(listOf("章节正文  保留行内空格"), chapters[1].paragraphs)
        assertEquals("第一章 起点", chapters[1].heading)
        assertEquals(listOf("正文"), chapters[2].paragraphs)
    }

    @Test
    fun fallsBackToApproximateUtf16ChunksWithoutSplittingSurrogatePairs() {
        val text = "a".repeat(9_999) + "😀" + "b".repeat(20)
        val chapters = splitTxtChapters(text)
        assertTrue(chapters.size >= 2)
        assertEquals(text, chapters.flatMap { it.paragraphs }.joinToString(""))
        assertTrue(chapters.all { it.paragraphs.all { paragraph -> paragraph.length <= 10_000 } })
        assertTrue(chapters.first().paragraphs.single().length == 9_999)
        val pairAtBoundary = splitTxtChapters("a".repeat(9_999) + "😀")
        assertEquals(listOf(9_999, 2), pairAtBoundary.map { it.paragraphs.single().length })
    }

    @Test
    fun longDetectedChapterGetsAContinuationSection() {
        val chapters = splitTxtChapters("第一章\n${"字".repeat(50_001)}\n第二章\n正文终段")
        assertEquals(listOf("第一章", "第一章（续）", "第二章"), chapters.map { it.title })
        assertEquals(50_000, chapters.first().paragraphs.single().length)
        assertEquals(1, chapters[1].paragraphs.single().length)
    }

    @Test
    fun rejectsExcessiveLineCountsBeforeSplittingTheDocument() {
        assertFailsWith<TxtImportException> { splitTxtChapters("\n".repeat(250_000)) }
    }

    @Test
    fun generatedEpubOpensAndKeepsEachSourceHeadingOnceInTheBody() {
        val chapters = splitTxtChapters("第一章 起点\n正文 & <标记>\n第二章 终点\n末段")
        withTxtBook("书名 & 书", chapters) { book ->
            assertEquals("书名 & 书", book.title)
            assertEquals(listOf("第一章 起点", "第二章 终点"), book.chapters.map { it.title })
            val body = book.loadChapter(0).root.children.filterIsInstance<dev.composeepub.demo.epub.EpubElement>()
                .single { it.tag == "body" }
            val text = body.collectText()
            assertEquals(1, text.windowed("第一章 起点".length).count { it == "第一章 起点" })
            assertTrue(text.contains("正文 & <标记>"))
        }
    }

    @Test
    fun 书名转义后清单恰好达到上限仍能回读再多一个字节拒绝() {
        val chapters = splitTxtChapters("第一章\n开篇\n第二章\n末段")
        val name = "中文 & <书>"
        val limit = 2 * 1024 * 1024
        val size = withTxtBook(name, chapters) { it.readResource("OEBPS/content.opf")!!.size }
        val title = name + "a".repeat(limit - size)
        withTxtBook(title, chapters) { book ->
            assertEquals(limit, book.readResource("OEBPS/content.opf")!!.size)
            assertTrue(book.title == title)
            assertEquals(EpubTocSource.Nav, book.tocSource)
            assertEquals(listOf("第一章", "第二章"), book.toc.map { it.title })
            assertTrue(book.loadChapter(0).root.collectText().contains("开篇"))
            assertTrue(book.loadChapter(1).root.collectText().contains("末段"))
        }
        val error = assertFailsWith<TxtImportException> {
            createTxtEpubBytes(title + "a", "a".repeat(64), chapters, "2026-12-05T00:00:00Z")
        }
        assertTrue(error.message.orEmpty().contains("OPF"))
    }

    @Test
    fun 目录按转义后的字节数独立限额() {
        val chapters = List(4_000) { TxtChapter("第${it + 1}章" + "&".repeat(110), emptyList()) }
        val error = assertFailsWith<TxtImportException> {
            createTxtEpubBytes("书", "a".repeat(64), chapters, "2026-12-05T00:00:00Z")
        }
        assertTrue(error.message.orEmpty().contains("nav.xhtml"))
    }

    @Test
    fun 章节加五个固定条目超过十六位时拒绝写入() {
        val chapter = TxtChapter("章", emptyList())
        val error = assertFailsWith<TxtImportException> {
            createTxtEpubBytes("书", "a".repeat(64), List(65_531) { chapter }, "2026-12-05T00:00:00Z")
        }
        assertTrue(error.message.orEmpty().contains("ZIP"))
    }

    private fun <T> withTxtBook(title: String, chapters: List<TxtChapter>, check: (EpubBook) -> T): T {
        val bytes = createTxtEpubBytes(title, "a".repeat(64), chapters, "2026-12-05T00:00:00Z")
        val path = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "txt-generated-${Random.nextLong().toULong().toString(16)}.epub"
        FileSystem.SYSTEM.write(path, mustCreate = true) { write(bytes) }
        try {
            val book = EpubBook.open(path)
            try {
                return check(book)
            } finally {
                book.close()
            }
        } finally {
            FileSystem.SYSTEM.delete(path, mustExist = false)
        }
    }

    private fun utf16WithBom(text: String, littleEndian: Boolean): ByteArray {
        val result = ByteArray(2 + text.length * 2)
        result[0] = if (littleEndian) 0xff.toByte() else 0xfe.toByte()
        result[1] = if (littleEndian) 0xfe.toByte() else 0xff.toByte()
        text.forEachIndexed { index, char ->
            val unit = char.code
            result[2 + index * 2] = (if (littleEndian) unit else unit shr 8).toByte()
            result[3 + index * 2] = (if (littleEndian) unit shr 8 else unit).toByte()
        }
        return result
    }
}

private fun dev.composeepub.demo.epub.EpubElement.collectText(): String = buildString {
    fun visit(node: dev.composeepub.demo.epub.EpubElement) {
        node.children.forEach { child ->
            when (child) {
                is dev.composeepub.demo.epub.EpubElement -> visit(child)
                is dev.composeepub.demo.epub.EpubText -> append(child.text)
            }
        }
    }
    visit(this@collectText)
}
