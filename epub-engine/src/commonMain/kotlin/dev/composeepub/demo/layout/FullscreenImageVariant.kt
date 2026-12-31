package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.EpubChapter
import kotlin.math.abs

/** 资源准备与分页共用同一组归档键，只比较原始图片头，不使用下采样位图。 */
internal data class FullscreenImageVariant(
    val originalPath: String,
    val slimPath: String,
    val targetAspectRatio: Double,
    val alternatives: List<String> = emptyList(),
    val preferSlim: Boolean = false,
) {
    val candidates get() = listOf(slimPath) + alternatives

    fun select(intrinsicSizeOf: (String) -> IntSize?): String {
        var best = originalPath
        var distance = Double.POSITIVE_INFINITY
        for (path in candidates) {
            val size = intrinsicSizeOf(path) ?: continue
            val ratio = size.width.toDouble() / size.height
            // 封面优先选择等比覆盖后保留画面最多的窄版，同分时保留原扩展名优先级。
            val delta = if (preferSlim) 1.0 - retainedFraction(ratio, targetAspectRatio)
                else abs(ratio - targetAspectRatio)
            if (delta < distance) {
                best = path
                distance = delta
            }
        }
        if (preferSlim || best == originalPath) return best
        val original = intrinsicSizeOf(originalPath) ?: return best
        return if (distance < abs(original.width.toDouble() / original.height - targetAspectRatio)) best else originalPath
    }
}

private fun retainedFraction(imageAspect: Double, pageAspect: Double): Double =
    minOf(imageAspect / pageAspect, pageAspect / imageAspect)

/** 普通多看全屏封面按最终选中的窄版或原图计算，至少保留 92% 才居中覆盖整纸。 */
internal fun IntSize.canCoverPaper(pageAspect: Double): Boolean =
    retainedFraction(width.toDouble() / height, pageAspect) >= 0.92

internal fun IntSize.pageAspect(paper: Rect?) = if (paper != null && !paper.isEmpty) {
    paper.width.toDouble() / paper.height
} else width.toDouble() / height.coerceAtLeast(1)

internal fun fullscreenImageVariant(
    chapter: EpubChapter,
    decision: FullPageImageDecision,
    originalPath: String,
    viewport: IntSize,
    paper: Rect? = null,
): FullscreenImageVariant? {
    val properties = chapter.spineProperties
    if (properties.fitWindow) return null
    val cover = decision.mode == FullPageImageDecisionMode.FullscreenCover ||
        decision.mode.standalone && decision.image.matchesDeclaredCover(chapter)
    if (!decision.mode.standalone && !properties.fullScreen) return null
    val dot = originalPath.lastIndexOf('.')
    if (dot <= originalPath.lastIndexOf('/') || originalPath.substring(0, dot).endsWith("~slim", true)) return null
    val siblings = chapter.resourcePaths?.slimSiblings(originalPath).orEmpty()
    if (decision.mode.standalone && siblings.isEmpty()) return null
    val target = when {
        decision.mode == FullPageImageDecisionMode.FixedLayout -> chapter.layoutExtension.aspectRatio
        else -> null
    }
    return FullscreenImageVariant(
        originalPath,
        siblings.firstOrNull() ?: originalPath.substring(0, dot) + "~slim" + originalPath.substring(dot),
        target ?: viewport.pageAspect(paper),
        siblings.drop(1),
        preferSlim = cover,
    )
}
