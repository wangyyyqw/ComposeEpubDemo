package dev.composeepub.demo.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.ParagraphStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.withStyle
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextAlign
import dev.composeepub.demo.css.CssTextDecorationLine
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.epub.EpubFootnoteDisplayContent
import dev.composeepub.demo.layout.FontRunResolver
import dev.composeepub.demo.layout.composeFamily
import dev.composeepub.demo.layout.toSpanStyle
import dev.composeepub.demo.layout.usedFontSize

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
internal fun projectReaderFootnoteText(
    content: EpubFootnoteDisplayContent,
    fontFamilyFor: (List<String>) -> FontFamily?,
    checkCancellation: () -> Unit,
): AnnotatedString = buildAnnotatedString {
    val resolver = fontFamilyFor as? FontRunResolver
    content.paragraphs.forEachIndexed { index, paragraph ->
        checkCancellation()
        withStyle(paragraph.style.toFootnoteParagraphStyle()) {
            for (run in paragraph.runs) {
                checkCancellation()
                val css = run.style
                val family = if (resolver == null) fontFamilyFor(css.fontFamilies)
                    else resolver.resolve(css.fontFamilies, css.fontStretch)
                val ratio = if (css.fontSizeAdjust == null) null else resolver?.xHeightRatio(
                    css.fontFamilies, FontWeight(css.fontWeight), if (css.italic) FontStyle.Italic else FontStyle.Normal,
                )
                // 冻结脚注 textStyleFor 使用完整原生回退链，不套正文的逐簇覆盖投影。
                val span = css.toSpanStyle(css.backgroundColor, family ?: css.footnoteFontFamily(), css.usedFontSize(ratio))
                    .copy(color = css.footnoteColor(), textDecoration = css.textDecorationLines.toFootnoteDecoration())
                checkCancellation()
                withStyle(span) { append(run.text) }
            }
            if (index < content.paragraphs.lastIndex) append('\n')
        }
    }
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
