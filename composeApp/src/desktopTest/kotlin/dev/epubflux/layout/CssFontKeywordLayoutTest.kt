package dev.epubflux.layout

import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.epubflux.css.CssReaderStyle
import dev.epubflux.css.styleChapter
import dev.epubflux.epub.EpubChapter
import dev.epubflux.epub.withEpubBook
import dev.epubflux.position.ChapterCfiIndex
import dev.epubflux.position.DocumentPoint
import dev.epubflux.position.progressBookEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** 验证绝对字号关键字进入正式 EPUB 文本布局时的真实字号与来源 CFI。 */
class CssFontKeywordLayoutTest {
    private val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)

    @Test
    fun absoluteKeywordsUseTheRootBasisInReaderLayoutAndKeepSourceCfi() {
        val keywords = listOf(
            "xx-small" to 9f,
            "x-small" to 10f,
            "small" to 13f,
            "large" to 18f,
        )
        val sourceText = "甲乙丙丁"
        val body = "<div class='parent'><p>" + keywords.mapIndexed { index, (keyword, _) ->
            "<span class='$keyword'>${sourceText[index]}</span>"
        }.joinToString("") + "</p></div>"
        val css = "html,body,div,p{margin:0;padding:0}body{font-size:16px;line-height:24px}" +
            ".parent{font-size:30px}" + keywords.joinToString("") { (keyword, _) ->
                ".$keyword{font-size:$keyword}"
            }

        render(body, css) { chapter, pages ->
            assertEquals(sourceText, pages.joinToString("") { it.sourceText })
            val line = pages.flatMap { it.lines }.single()
            val layout = line.textLayout
            assertEquals(sourceText, layout.layoutInput.text.text)
            keywords.forEachIndexed { index, (_, size) ->
                val span = assertNotNull(layout.layoutInput.text.spanStyles.singleOrNull {
                    it.start == index && it.end == index + 1
                }, "字号关键字索引 $index")
                assertEquals(true, span.item.fontSize.isEm)
                assertEquals(size * 18f / 16f, span.item.fontSize.value * layout.layoutInput.style.fontSize.value, .0001f)
            }

            val run = line.sourceRuns.first { it.layoutStart == 0 }
            val sourceCfi = assertNotNull(ChapterCfiIndex(chapter).pointAt(run.domPath, run.domStart))
            assertEquals(sourceCfi, line.firstCfi)
            assertEquals(DocumentPoint(run.domPath, run.domStart),
                ChapterCfiIndex(chapter).resolve(assertNotNull(line.firstCfi)))
        }
    }

    private fun render(body: String, css: String, check: (EpubChapter, List<ReaderPage>) -> Unit) {
        withEpubBook(progressBookEntries(listOf(body), css)) { book ->
            val chapter = book.loadChapter(0)
            val styled = styleChapter(
                chapter,
                CssReaderStyle(fontSize = 18f, lineHeightMultiplier = null),
                baseFontSize = 16f,
                baseLineHeight = null,
            )
            val pages = paginateChapterWithImageMetadata(
                chapter, styled, 320, 180, measurer, trimTextEdges = false,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication,
            )
            check(chapter, pages)
        }
    }
}
