package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.CssTextDecorationStyle
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFootnoteDisplayContent
import dev.composeepub.demo.epub.EpubFootnoteRun
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.FontSubsetResolver
import dev.composeepub.demo.layout.composeFamily
import dev.composeepub.demo.layout.toSpanStyle
import dev.composeepub.demo.layout.usedFontSize

const val ReaderFootnoteOverlineTag = "reader-footnote-solid-overline"

/** 字体租约只观察实际显示的 run；隐藏定义根和正文无关变体不参与选 face。 */
internal fun readerFootnoteFontRoot(
    content: EpubFootnoteDisplayContent, checkCancellation: () -> Unit,
): StyledElement? {
    val runs = buildList {
        for (paragraph in content.paragraphs) for (run in paragraph.runs) {
            checkCancellation()
            if (run.text.isNotEmpty()) add(run)
        }
    }
    val first = runs.firstOrNull() ?: return null
    return StyledElement("div", emptyMap(), first.style.copy(display = CssDisplay.Block), runs.map { run ->
        checkCancellation()
        StyledElement("span", emptyMap(), run.style.copy(display = CssDisplay.Inline), emptyList())
    })
}

/** 在会话 worker 内完成族解析；Dialog 只消费不可变 spans，不调用租约或覆盖回调。 */
fun projectReaderFootnoteText(
    content: EpubFootnoteDisplayContent,
    fontFamilyFor: (List<String>) -> FontFamily?,
    checkCancellation: () -> Unit,
): AnnotatedString = buildAnnotatedString {
    val resolver = fontFamilyFor as? FontRunResolver
    content.paragraphs.forEachIndexed { index, paragraph ->
        checkCancellation()
        val spans = paragraph.runs.map { run ->
            checkCancellation()
            run.style.toFootnoteSpanStyle(fontFamilyFor, resolver)
        }
        // 仅准入同一非空H且H大于全部实际字号；低H/等H保留旧消费，避免原生外缘回退。
        val lineHeight = paragraph.runs.asSequence()
            .onEach { checkCancellation() }
            .filter { it.text.isNotEmpty() }
            .map { it.style.lineHeight }
            .distinct().singleOrNull()
            ?.takeIf { height -> paragraph.runs.indices.all { i ->
                paragraph.runs[i].text.isEmpty() || height > spans[i].fontSize.value
            } }
        val paragraphStyle = paragraph.style.toFootnoteParagraphStyle().let { base ->
            if (lineHeight == null) base else base.copy(lineHeight = lineHeight.sp,
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
        }
        withStyle(paragraphStyle) {
            paragraph.runs.forEachIndexed { runIndex, run ->
                checkCancellation()
                appendProjectedFootnoteRun(run, spans[runIndex], resolver, checkCancellation)
            }
            if (index < content.paragraphs.lastIndex) append('\n')
        }
    }
}

/** 会话内弹窗专用投影，保留行内注图的作者尺寸与原位置，并标记段落边界。 */
internal fun projectReaderFootnoteDisplay(
    lines: List<ReaderFootnoteProjectedLine>,
    fontFamilyFor: (List<String>) -> FontFamily?,
    checkCancellation: () -> Unit,
): AnnotatedString = buildAnnotatedString {
    val resolver = fontFamilyFor as? FontRunResolver
    val rendered = lines.filter { line ->
        line.items.any { it is ReaderFootnoteProjectedImage || (it is ReaderFootnoteProjectedText && it.text.isNotEmpty()) }
    }
    rendered.forEachIndexed { index, line ->
        checkCancellation()
        val runs = line.items.filterIsInstance<ReaderFootnoteProjectedText>()
            .filter { it.text.isNotEmpty() }.map { EpubFootnoteRun(it.text, it.style) }
        val spans = runs.map { run ->
            checkCancellation()
            run.style.toFootnoteSpanStyle(fontFamilyFor, resolver)
        }
        val lineHeight = runs.asSequence()
            .onEach { checkCancellation() }
            .filter { it.text.isNotEmpty() }
            .map { it.style.lineHeight }
            .distinct().singleOrNull()
            ?.takeIf { height -> runs.indices.all { i -> runs[i].text.isEmpty() || height > spans[i].fontSize.value } }
        val paragraphStyle = line.style.toFootnoteParagraphStyle().let { base ->
            if (lineHeight == null) base else base.copy(lineHeight = lineHeight.sp,
                lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.None))
        }
        val paragraphStart = length
        withStyle(paragraphStyle) {
            var runIndex = 0
            for (item in line.items) {
                checkCancellation()
                when (item) {
                    is ReaderFootnoteProjectedText -> {
                        if (item.text.isNotEmpty()) {
                            appendProjectedFootnoteRun(runs[runIndex], spans[runIndex], resolver, checkCancellation)
                            runIndex++
                        }
                    }
                    is ReaderFootnoteProjectedImage -> {
                        val start = length
                        val id = "reader-footnote-inline-$start"
                        append('\uFFFC')
                        val image = item.image
                        addStringAnnotation(ReaderFootnoteInlineImageTag,
                            "${image.width},${image.height},${image.alignment.name},${image.path}", start, length)
                        addStringAnnotation(ComposeInlineContentTag, id, start, length)
                    }
                }
            }
            addStringAnnotation(ReaderFootnoteParagraphTag, index.toString(), paragraphStart, length)
            if (index < rendered.lastIndex) append('\n')
        }
    }
}

private fun AnnotatedString.Builder.appendProjectedFootnoteRun(
    run: EpubFootnoteRun,
    span: SpanStyle,
    resolver: FontRunResolver?,
    checkCancellation: () -> Unit,
) {
    val start = length
    val projected = (resolver as? FontSubsetResolver)?.project(run.text, run.style, checkCancellation)
    withStyle(span) { if (projected == null) append(run.text) else append(projected) }
    if (run.text.isNotEmpty() && run.style.textDecorationLines == setOf(CssTextDecorationLine.Overline) &&
        run.style.textDecorationStyle == CssTextDecorationStyle.Solid) {
        addStringAnnotation(ReaderFootnoteOverlineTag,
            (run.style.textDecorationColor ?: run.style.color)?.toString().orEmpty(), start, length)
    }
}

private fun CssStyle.toFootnoteSpanStyle(
    fontFamilyFor: (List<String>) -> FontFamily?, resolver: FontRunResolver?,
): SpanStyle {
    val family = if (resolver == null) fontFamilyFor(fontFamilies) else resolver.resolve(fontFamilies, fontStretch)
    val ratio = if (fontSizeAdjust == null) null else resolver?.xHeightRatio(
        fontFamilies, FontWeight(fontWeight), if (italic) FontStyle.Italic else FontStyle.Normal,
    )
    // 冻结脚注 textStyleFor 使用完整原生回退链；同次used字号也用于行高准入，不重复解析。
    return toSpanStyle(backgroundColor, family ?: footnoteFontFamily(), usedFontSize(ratio))
        .copy(color = footnoteColor(), textDecoration = textDecorationLines.toFootnoteDecoration())
}

private fun CssStyle.toFootnoteParagraphStyle() = ParagraphStyle(
    textAlign = when (textAlign) {
        CssTextAlign.Start -> TextAlign.Start
        CssTextAlign.End -> TextAlign.End
        CssTextAlign.Left -> TextAlign.Left
        CssTextAlign.Right -> TextAlign.Right
        CssTextAlign.Center -> TextAlign.Center
        CssTextAlign.Justify -> TextAlign.Justify
    },
    textDirection = if (direction == CssDirection.Rtl) TextDirection.Rtl else TextDirection.Ltr,
)

private fun CssStyle.footnoteColor(): Color =
    if (hasExplicitTextColor) color?.let { Color(it.toInt()) } ?: Color.Unspecified else Color.Unspecified

private fun CssStyle.footnoteFontFamily(): FontFamily {
    for (raw in fontFamilies) {
        when (raw.trim().trim('"', '\'').lowercase()) {
            "serif" -> return FontFamily.Serif
            "sans-serif", "system-ui" -> return FontFamily.SansSerif
            "monospace" -> return FontFamily.Monospace
            "cursive" -> return FontFamily.Cursive
        }
    }
    return fontFamilies.composeFamily()
}

private fun Set<CssTextDecorationLine>.toFootnoteDecoration(): TextDecoration? = buildList {
    if (CssTextDecorationLine.Underline in this@toFootnoteDecoration) add(TextDecoration.Underline)
    if (CssTextDecorationLine.LineThrough in this@toFootnoteDecoration) add(TextDecoration.LineThrough)
}.takeIf { it.isNotEmpty() }?.let { TextDecoration.combine(it) }
