package dev.composeepub.demo.library

import dev.composeepub.demo.epub.EpubChapter
import dev.composeepub.demo.epub.EpubElement
import dev.composeepub.demo.epub.EpubText
import kotlin.test.Test
import kotlin.test.assertEquals

class TxtChapterPreviewTest {
    @Test
    fun `EPUB预览只提取正文且排除导航脚本样式和隐藏节点`() {
        val chapter = EpubChapter(
            spineIndex = 0,
            path = "OPS/chapter.xhtml",
            root = EpubElement("html", emptyMap(), listOf(
                EpubElement("head", emptyMap(), listOf(EpubElement("title", emptyMap(), listOf(EpubText("标题"))))),
                EpubElement("body", emptyMap(), listOf(
                    EpubElement("nav", emptyMap(), listOf(EpubElement("p", emptyMap(), listOf(EpubText("目录第1章"))))),
                    EpubElement("p", emptyMap(), listOf(EpubText("第一章 远行"))),
                    EpubElement("script", emptyMap(), listOf(EpubText("第99章脚本"))),
                    EpubElement("template", emptyMap(), listOf(EpubText("第96章模板"))),
                    EpubElement("p", mapOf("hidden" to ""), listOf(EpubText("第98章隐藏"))),
                    EpubElement("p", mapOf("aria-hidden" to "true"), listOf(EpubText("第97章隐藏"))),
                    EpubElement("p", mapOf("style" to "display: none !important"), listOf(EpubText("第95章隐藏"))),
                    EpubElement("span", mapOf("role" to "doc-toc"), listOf(EpubText("第94章目录"))),
                    EpubElement("p", emptyMap(), listOf(EpubText("正文内容"))),
                )),
            )),
            styleSheets = emptyList(),
        )

        assertEquals("第一章 远行\n正文内容\n", extractEpubPreviewText(chapter))
    }
}
