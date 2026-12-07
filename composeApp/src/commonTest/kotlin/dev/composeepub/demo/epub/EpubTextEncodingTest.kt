package dev.composeepub.demo.epub

import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.prepareChapterStyles
import kotlin.test.Test
import kotlin.test.assertEquals

class EpubTextEncodingTest {
    @Test
    fun `统一解码支持各类BOM和以中文开头的无BOM文本`() {
        val values = listOf("<?xml version='1.0'?><p>中文😀</p>", "正文 { color: #123456; font-weight: 700; }")
        for (text in values) {
            assertEquals(text, text.encodeToByteArray().decodeEpubText())
            assertEquals(text, (byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte()) + text.encodeToByteArray()).decodeEpubText())
            for (bigEndian in listOf(false, true)) {
                for (bom in listOf(false, true)) {
                    assertEquals(text, text.utf16(bigEndian, bom).decodeEpubText(), "$text / $bigEndian / $bom")
                }
            }
        }
        assertEquals("", byteArrayOf().decodeEpubText())
    }

    @Test
    fun `UTF16忽略不完整尾字节且保留原始代理码元`() {
        val text = "前😀后\uD800"
        for (bigEndian in listOf(false, true)) {
            val bytes = text.utf16(bigEndian, bom = true)
            assertEquals(text, (bytes + byteArrayOf(0x61)).decodeEpubText())
            assertEquals("", bytes.copyOf(3).decodeEpubText())
        }
        // 小于四字节时不以零字节推断编码，与 Flutter 的探测门槛一致。
        assertEquals("A\u0000", byteArrayOf(0x41, 0).decodeEpubText())
    }

    @Test
    fun `UTF8的BOM优先于零字节探测且非法UTF8仍容错解码`() {
        val text = "A\u0000B\u0000C\u0000D\u0000"
        val bom = byteArrayOf(0xef.toByte(), 0xbb.toByte(), 0xbf.toByte())
        assertEquals(text, (bom + text.encodeToByteArray()).decodeEpubText())
        assertEquals("前\uFFFD后", ("前".encodeToByteArray() + byteArrayOf(0xff.toByte()) + "后".encodeToByteArray()).decodeEpubText())
    }

    @Test
    fun `真实EPUB的容器包目录章节和两种样式入口共用解码规则`() {
        withEpubBook(encodedEntries()) { book ->
            assertEquals("编码书", book.title)
            assertEquals("编码目录", book.toc.single().title)
            val chapter = book.loadChapter(0)
            assertEquals("OPS/text/正文.xhtml", chapter.path)
            assertEquals(listOf(1, 0), chapter.resolveFragment("target"))
            val body = chapter.root.children.filterIsInstance<EpubElement>().single { it.tag == "body" }
            val paragraph = body.children.filterIsInstance<EpubElement>().single()
            assertEquals(listOf(EpubText("前😀后")), paragraph.children)
            assertEquals(listOf("OPS/css/author.css", chapter.path), chapter.styleSheets.map { it.path })
            val prepared = prepareChapterStyles(chapter, loadResource = book::readResource)
            val styledBody = prepared.root.children.filterIsInstance<StyledElement>().single { it.tag == "body" }
            val styled = styledBody.children.filterIsInstance<StyledElement>().single()
            assertEquals(0xFF123456u, styled.style.color)
            assertEquals(700, styled.style.fontWeight)
        }
    }

    private fun encodedEntries(): Map<String, ByteArray> = mapOf(
        "mimetype" to "application/epub+zip".encodeToByteArray(),
        "META-INF/container.xml" to "<container><rootfiles><rootfile full-path='OPS/book.opf'/></rootfiles></container>".utf16(false, false),
        "OPS/book.opf" to """
            <package version="3.0" xmlns:dc="http://purl.org/dc/elements/1.1/">
              <metadata><dc:title>编码书</dc:title></metadata>
              <manifest>
                <item id="chapter" href="text/正文.xhtml" media-type="application/xhtml+xml"/>
                <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
              </manifest>
              <spine><itemref idref="chapter"/></spine>
            </package>
        """.trimIndent().utf16(true, true),
        "OPS/nav.xhtml" to """
            <html xmlns:epub="http://www.idpf.org/2007/ops"><body><nav epub:type="toc"><ol>
              <li><a href="text/正文.xhtml#target">编码目录</a></li>
            </ol></nav></body></html>
        """.trimIndent().utf16(true, false),
        "OPS/text/正文.xhtml" to """
            <html xmlns="http://www.w3.org/1999/xhtml"><head>
              <link rel="stylesheet" href="../css/author.css"/>
              <style>@import '../css/imported.css';</style>
            </head><body><p id="target">前😀后</p></body></html>
        """.trimIndent().utf16(false, true),
        "OPS/css/author.css" to "正文 { color: red; } p { color: #123456; }".utf16(true, false),
        "OPS/css/imported.css" to "正文 { font-style: italic; } p { font-weight: 700; }".utf16(false, false),
    )

    private fun String.utf16(bigEndian: Boolean, bom: Boolean): ByteArray {
        val result = ByteArray(length * 2 + if (bom) 2 else 0)
        if (bom) {
            result[0] = (if (bigEndian) 0xfe else 0xff).toByte()
            result[1] = (if (bigEndian) 0xff else 0xfe).toByte()
        }
        for ((index, char) in withIndex()) {
            val offset = index * 2 + if (bom) 2 else 0
            result[offset] = (if (bigEndian) char.code shr 8 else char.code).toByte()
            result[offset + 1] = (if (bigEndian) char.code else char.code shr 8).toByte()
        }
        return result
    }
}
