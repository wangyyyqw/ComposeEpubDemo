package dev.composeepub.demo.capture

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import dev.composeepub.demo.epub.EpubLayoutExtension
import dev.composeepub.demo.epub.EpubLayoutType
import dev.composeepub.demo.epub.withEpubArchiveFile
import dev.composeepub.demo.epub.withEpubBook
import dev.composeepub.demo.layout.cssDensity
import dev.composeepub.demo.layout.paginateChapter
import dev.composeepub.demo.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals

class CaptureMetadataTest {
    @Test
    fun `导入按清单统计缺失和修复资源且不把坏图片当缺失`() {
        val entries = progressBookEntries(listOf("<p>正文</p>")).toMutableMap()
        val opf = entries.getValue("OPS/book.opf").decodeToString()
        entries["OPS/book.opf"] = opf.replace("</manifest>", """
            <item id="font" href="missing.ttf" media-type="font/ttf"/>
            <item id="pic" href="bad.png" media-type="image/png"/>
            <item id="cover" href="cover.png" media-type="image/png"/>
            </manifest>""").encodeToByteArray()
        entries["OPS/bad.png"] = byteArrayOf(1)
        entries["OPS/COVER.PNG"] = byteArrayOf(2)
        withEpubArchiveFile(entries) { path ->
            val book = EpubBook.open(path)
            try {
                val report = book.captureBookReport(path.toFile(), listOf(0))
                assertEquals(setOf("opfPath", "language", "spineCount", "tocSource", "toc", "warnings"), report.keys)
                assertEquals(listOf("E_RESOURCE_MISSING: 1 个图片/字体资源缺失", "E_RESOURCE_REPAIRED: 已自动修复 1 处引用"),
                    report["warnings"])
            } finally { book.close() }
        }
    }

    @Test
    fun `内嵌图片解码失败时清单对象和警告共用摘要`() {
        val url = "data:image/png;base64,AA=="
        val ref = "data:sha256:e2c4bf98685a8d0674e42fe055e6768d7da848691d4fa7c9dbd5b0703d9dfaf4"
        val entries = progressBookEntries(listOf("<p>前<img src='$url'/>后</p>"), "img{width:12px;height:12px}")
        withEpubBook(entries) { book ->
            val chapter = book.loadChapter(0)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapter(chapter, prepareChapterStyles(chapter).root, 320, 200, measurer) { null }
            val data = captureChapter(chapter, pages) { _, _ -> }
            val page = (data["pages"] as List<*>).single() as Map<*, *>
            assertEquals(listOf(mapOf("ref" to ref, "decoded" to false)), page["images"])
            assertEquals(ref, ((page["objects"] as List<*>).single() as Map<*, *>)["ref"])
            assertEquals(listOf("W_CAPTURE_IMAGE_UNAVAILABLE: $ref"), page["warnings"])
        }
    }

    @Test
    fun `章节固定版降级和页面背景图片清单独立采集`() {
        val entries = progressBookEntries(listOf("<p>前<span></span>后<span></span></p>"),
            "span{display:inline-block;width:12px;height:12px;background-image:url(icon.png)}")
        withEpubBook(entries + ("OPS/icon.png" to byteArrayOf(1))) { book ->
            val chapter = book.loadChapter(0).copy(layoutExtension = EpubLayoutExtension(EpubLayoutType.FixedPage))
            val styled = prepareChapterStyles(chapter)
            val warnings = chapter.captureLayoutWarnings(styled, 320)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapter(chapter, styled.root, 320, 200, measurer) { ImageBitmap(12, 12) }
            val data = captureChapter(chapter, pages, CaptureStyles(styled), warnings) { _, _ -> }
            assertEquals(listOf("E_DUOKAN_FIXED_LAYOUT_UNSUPPORTED: fixed-page 章节不是单图无正文页（图片 0，正文 true），已回退"),
                data["warnings"])
            val page = (data["pages"] as List<*>).single() as Map<*, *>
            assertEquals(listOf(mapOf("ref" to "OPS/icon.png", "decoded" to true)), page["images"])
            assertEquals(emptyList<String>(), page["warnings"])
        }
    }
}
