package dev.composeepub.demo.layout

import dev.composeepub.demo.css.CssBorders
import dev.composeepub.demo.css.CssBorderStyle
import dev.composeepub.demo.css.CssBorderCollapse
import dev.composeepub.demo.css.CssClear
import dev.composeepub.demo.css.CssDirection
import dev.composeepub.demo.css.CssDisplay
import dev.composeepub.demo.css.CssFloat
import dev.composeepub.demo.css.CssInsets
import dev.composeepub.demo.css.CssLength
import dev.composeepub.demo.css.CssMixBlendMode
import dev.composeepub.demo.css.CssPosition
import dev.composeepub.demo.css.CssStyle
import dev.composeepub.demo.css.CssTextEmphasisStyle
import dev.composeepub.demo.css.CssVisibility
import dev.composeepub.demo.css.CssWhiteSpace
import dev.composeepub.demo.css.CssWritingMode
import dev.composeepub.demo.css.StyledElement
import dev.composeepub.demo.css.StyledElementSource
import dev.composeepub.demo.css.StyledText
import dev.composeepub.demo.css.clipOverflow
import dev.composeepub.demo.css.firstLine
import dev.composeepub.demo.css.zIndex

internal data class ChapterResumePoint(
    val pageIndex: Int,
    val path: List<Int>,
    val sourceOffset: Int,
)

internal data class ChapterResumeRequest(val pageIndex: Int, val path: List<Int>, val sourceOffset: Int)

internal data class ChapterResumeBlock(val element: StyledElement, val sourceOffset: Int)

internal class ChapterResumeRejected : Exception()

private val nonPlainResumeTags = setOf("img", "image", "svg", "canvas", "video", "audio", "iframe", "object", "embed")

/** 仅普通横排纯文本块允许跳过前缀；装饰、边距、浮动与分页状态变化仍走完整重排。 */
internal fun resumePointsFor(root: StyledElement, pages: List<ReaderPage>): List<ChapterResumePoint> {
    if (!isResumeSafe(root)) return emptyList()
    val body = resumeBody(root) ?: return emptyList()
    val bodyPath = body.sourcePath ?: return emptyList()
    val blocks = body.children.filterIsInstance<StyledElement>().mapNotNull { child ->
        child.sourcePath?.takeIf { it.size == bodyPath.size + 1 && it.dropLast(1) == bodyPath }?.let { it to child }
    }.toMap()
    if (blocks.isEmpty()) return emptyList()
    val offsets = mutableMapOf<List<Int>, Int>()
    var offset = 0
    for (child in body.children) {
        if (child !is StyledElement) continue
        val path = child.sourcePath ?: return emptyList()
        offsets[path] = offset
        offset += plainSourceLength(child)
    }
    return pages.mapIndexedNotNull { pageIndex, page ->
        val run = page.lines.firstOrNull()?.sourceRuns?.firstOrNull() ?: return@mapIndexedNotNull null
        if (run.domStart != 0 || run.domPath.size != bodyPath.size + 2) return@mapIndexedNotNull null
        val blockPath = run.domPath.dropLast(1)
        val block = blocks[blockPath] ?: return@mapIndexedNotNull null
        if (plainSourceLength(block) == 0 || offsets[blockPath] != page.firstOffset) return@mapIndexedNotNull null
        ChapterResumePoint(pageIndex, blockPath, page.firstOffset)
    }.takeIf { points -> points.any { it.pageIndex > 0 } }.orEmpty()
}

/** 按实际 DOM 顺序重算恢复块的原文偏移，不能只信任磁盘里的字节。 */
internal fun resumeBlock(root: StyledElement, request: ChapterResumeRequest): ChapterResumeBlock? {
    if (!isResumeSafe(root)) return null
    val body = resumeBody(root) ?: return null
    if (request.path.isEmpty() || request.sourceOffset < 0) return null
    var offset = 0
    for (child in body.children) {
        if (child !is StyledElement) continue
        if (child.sourcePath == request.path) {
            val length = plainSourceLength(child)
            return if (length > 0 && offset == request.sourceOffset) ChapterResumeBlock(child, offset) else null
        }
        offset += plainSourceLength(child)
    }
    return null
}

private fun resumeBody(root: StyledElement): StyledElement? =
    root.children.filterIsInstance<StyledElement>().singleOrNull {
        it.tag == "body" && it.source == StyledElementSource.Document && it.style.display != CssDisplay.None
    }

private fun isResumeSafe(root: StyledElement): Boolean {
    if (root.tag != "html" || root.firstLetterStyle != null || !root.style.isPlainResumeContainer()) return false
    val body = resumeBody(root) ?: return false
    for (child in root.children) when (child) {
        is StyledText -> if (child.text.isNotBlank()) return false
        is StyledElement -> if (child !== body && child.displayVisible()) return false
    }
    if (body.firstLetterStyle != null || !body.style.isPlainResumeContainer()) return false
    val bodyPath = body.sourcePath ?: return false
    var hasBlock = false
    for (child in body.children) when (child) {
        is StyledText -> if (child.text.isNotBlank()) return false
        is StyledElement -> {
            val childPath = child.sourcePath ?: return false
            if (childPath.size != bodyPath.size + 1 || childPath.dropLast(1) != bodyPath) return false
            if (child.source != StyledElementSource.Document || child.tag in nonPlainResumeTags || child.isImage()) return false
            if (child.firstLetterStyle != null || !child.style.isPlainResumeBlock()) return false
            val texts = child.children
            if (texts.any { it !is StyledText || it.sourcePath == null }) return false
            hasBlock = true
        }
    }
    return hasBlock
}

private fun StyledElement.displayVisible() = source == StyledElementSource.Document && style.display != CssDisplay.None

private fun CssStyle.isPlainResumeContainer(): Boolean =
    isPlainResumeBase() && display == CssDisplay.Block && direction == CssDirection.Ltr &&
        visibility == CssVisibility.Visible && firstLine == null

private fun CssStyle.isPlainResumeBlock(): Boolean =
    isPlainResumeBase() && display == CssDisplay.Block && direction == CssDirection.Ltr &&
        visibility == CssVisibility.Visible && firstLine == null

private fun CssStyle.isPlainResumeBase(): Boolean =
    opacity == 1f && mixBlendMode == CssMixBlendMode.Normal &&
        transforms.isEmpty() && filters.isEmpty() && backdropFilters.isEmpty() &&
        clipPath == null && !clipOverflow && zIndex == 0 &&
        backgroundLayers.isEmpty() && backgroundColor == null && border.isZero() && borderImage == null &&
        margin.isZero() && padding.isZero() && width == null && height == null &&
        minWidth == null && maxWidth == null && minHeight == null && maxHeight == null &&
        aspectRatio == null && !breakBefore && !breakAfter && !breakInsideAvoid && !breakAfterAvoid &&
        writingMode == CssWritingMode.HorizontalTb && position == CssPosition.Static &&
        float == CssFloat.None && clear == CssClear.None &&
        columnCount == null && columnWidth == null && borderCollapse == CssBorderCollapse.Separate &&
        listStyleImage == null && initialLetterLines == null && textDecorationLines.isEmpty() &&
        textEmphasisStyle == CssTextEmphasisStyle.None && whiteSpace == CssWhiteSpace.Normal

/** 普通空白折叠后的 UTF-16 原文长度；与正式构流消费的 sourceText 偏移一致。 */
private fun plainSourceLength(block: StyledElement): Int {
    var length = 0
    var pendingSpace = false
    for (node in block.children) {
        val text = (node as? StyledText)?.text ?: return Int.MAX_VALUE
        for (ch in text) {
            if (ch == ' ' || ch == '\t' || ch == '\n' || ch == '\r' || ch == '\u000C') {
                if (length > 0) pendingSpace = true
            } else {
                if (pendingSpace) {
                    length++
                    pendingSpace = false
                }
                length++
            }
        }
    }
    return length
}

private fun CssInsets.isZero(): Boolean = listOf(top, right, bottom, left).all { it.isZero() }
private fun CssLength.isZero(): Boolean = value == 0f && calculation == null
private fun CssBorders.isZero(): Boolean = top.isZero() && right.isZero() && bottom.isZero() && left.isZero()
private fun dev.composeepub.demo.css.CssBorderSide.isZero(): Boolean =
    effectiveWidth == 0f && (style == CssBorderStyle.None || style == CssBorderStyle.Hidden)
