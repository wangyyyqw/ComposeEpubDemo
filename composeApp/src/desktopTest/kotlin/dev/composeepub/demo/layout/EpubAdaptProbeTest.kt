package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.font.createFontFamilyResolver
import androidx.compose.ui.unit.LayoutDirection
import dev.composeepub.demo.css.CssReaderStyle
import dev.composeepub.demo.css.prepareChapterStyles
import dev.composeepub.demo.epub.EpubBook
import java.io.File
import java.util.Locale
import kotlin.test.Test
import okio.Path.Companion.toPath

/** EPUB 适配流程的引擎探针：仅在 EPUB_ADAPT_PROBE_OUT 设置时运行，输出当前章的真实分页几何与绘制顺序。 */
class EpubAdaptProbeTest {
    @Test
    fun probe() {
        val out = System.getenv("EPUB_ADAPT_PROBE_OUT") ?: return
        val epub = System.getenv("EPUB_ADAPT_PROBE_EPUB") ?: return
        val chapterIndex = System.getenv("EPUB_ADAPT_PROBE_CHAPTER")?.toIntOrNull() ?: return
        val width = System.getenv("EPUB_ADAPT_PROBE_WIDTH")?.toIntOrNull() ?: 364
        val height = System.getenv("EPUB_ADAPT_PROBE_HEIGHT")?.toIntOrNull() ?: 683
        val fontSize = System.getenv("EPUB_ADAPT_PROBE_FONT_SIZE")?.toFloatOrNull()
        val reader = fontSize?.let {
            CssReaderStyle(
                fontSize = it,
                lineHeightMultiplier = System.getenv("EPUB_ADAPT_PROBE_LINE_HEIGHT")?.toFloatOrNull(),
                paragraphSpacing = System.getenv("EPUB_ADAPT_PROBE_PARAGRAPH_SPACING")?.toFloatOrNull(),
            )
        }
        val bounds = System.getenv("EPUB_ADAPT_PROBE_PAPER")?.split(",")?.map { value -> value.toFloat() }
            ?.takeIf { it.size == 4 }?.let { Rect(it[0], it[1], it[2], it[3]) }
            ?: Rect(0f, 0f, width.toFloat(), height.toFloat())
        val book = EpubBook.open(epub.toPath())
        try {
            val chapter = book.loadChapter(chapterIndex)
            val styled = prepareChapterStyles(chapter, readerStyle = reader, loadResource = book::readResource)
            val measurer = TextMeasurer(createFontFamilyResolver(), cssDensity, LayoutDirection.Ltr)
            val pages = paginateChapterWithImageMetadata(
                chapter, styled.root, width, height, measurer, trimTextEdges = true,
                checkCancellation = {}, layoutContract = ChapterLayoutContract.FrozenPublication, paperBounds = bounds,
                imageMetadataFor = { path -> book.probeImageResource(path) },
            )
            File(out).writeText(buildJson(chapter.path, chapterIndex, pages))
        } finally {
            book.close()
        }
    }

    private fun buildJson(path: String, spineIndex: Int, pages: List<ReaderPage>): String = buildString {
        append("{\"chapter\":").append(quote(path)).append(",\"spineIndex\":").append(spineIndex)
        append(",\"pageCount\":").append(pages.size).append(",\"pages\":[")
        pages.forEachIndexed { pageIndex, page ->
            if (pageIndex > 0) append(',')
            append("{\"flowExtent\":").append(num(page.flowExtent)).append(",\"lines\":[")
            page.lines.forEachIndexed { index, line ->
                if (index > 0) append(',')
                val text = line.textLayout.layoutInput.text.text.replace("\n", "|").trim().take(160)
                append("{\"text\":").append(quote(text)).append(",\"rect\":").append(rect(line.rect))
                append(",\"baseline\":").append(num(line.baseline)).append(",\"paintOrder\":").append(line.paintOrder).append('}')
            }
            append("],\"backgrounds\":[")
            page.backgrounds.forEachIndexed { index, background ->
                if (index > 0) append(',')
                append("{\"color\":").append(quote(background.color?.let { String.format(Locale.US, "#%08x", it.toArgb()) } ?: ""))
                append(",\"rect\":").append(rect(background.rect)).append(",\"paintOrder\":").append(background.paintOrder)
                append(",\"inline\":").append(background.inlineMetrics != null)
                append(",\"inlineOrder\":").append(background.inlineOrder ?: "null").append('}')
            }
            append("],\"borders\":[")
            page.borders.forEachIndexed { index, border ->
                if (index > 0) append(',')
                append("{\"rect\":").append(rect(border.rect))
                append(",\"top\":").append(num(border.sides.top.effectiveWidth))
                append(",\"right\":").append(num(border.sides.right.effectiveWidth))
                append(",\"bottom\":").append(num(border.sides.bottom.effectiveWidth))
                append(",\"left\":").append(num(border.sides.left.effectiveWidth))
                append(",\"rounded\":").append(border.roundedBox != null).append(",\"paintOrder\":").append(border.paintOrder)
                append(",\"inlineOrder\":").append(border.inlineOrder ?: "null").append('}')
            }
            append("],\"paintSteps\":[")
            ReaderPaintPlan(page).stepsFor(null).forEachIndexed { index, step ->
                if (index > 0) append(',')
                when (step) {
                    is ReaderPaintStep.Text -> append("{\"type\":\"text\",\"paintOrder\":").append(step.order)
                        .append(",\"text\":").append(quote(step.slice.layout.layoutInput.text.text.replace("\n", "|").trim().take(80))).append('}')
                    is ReaderPaintStep.Background -> append("{\"type\":\"background\",\"paintOrder\":").append(step.order)
                        .append(",\"inline\":").append(step.item.inlineMetrics != null)
                        .append(",\"inlineOrder\":").append(step.item.inlineOrder ?: "null").append('}')
                    is ReaderPaintStep.Border -> append("{\"type\":\"border\",\"paintOrder\":").append(step.order)
                        .append(",\"inlineOrder\":").append(step.item.inlineOrder ?: "null").append('}')
                    is ReaderPaintStep.Line -> append("{\"type\":\"line\",\"paintOrder\":").append(step.order).append('}')
                    is ReaderPaintStep.Image -> append("{\"type\":\"image\",\"paintOrder\":").append(step.order).append('}')
                    is ReaderPaintStep.Ruby -> append("{\"type\":\"ruby\",\"paintOrder\":").append(step.order).append('}')
                    is ReaderPaintStep.Group -> append("{\"type\":\"group\",\"paintOrder\":").append(step.order).append('}')
                    else -> append("{\"type\":\"other\",\"paintOrder\":").append(step.order).append('}')
                }
            }
            append("]}")
        }
        append("]}")
    }

    private fun num(value: Float): String = String.format(Locale.US, "%.2f", value)
    private fun rect(value: Rect): String = "[${num(value.left)},${num(value.top)},${num(value.right)},${num(value.bottom)}]"
    private fun quote(value: String): String = buildString {
        append('"')
        for (ch in value) when (ch) {
            '"' -> append("\\\"")
            '\\' -> append("\\\\")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> if (ch.code < 0x20) append(String.format(Locale.US, "\\u%04x", ch.code)) else append(ch)
        }
        append('"')
    }
}
