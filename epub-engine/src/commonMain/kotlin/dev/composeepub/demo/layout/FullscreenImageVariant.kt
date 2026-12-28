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
            val delta = if (preferSlim) 1 - retainedFraction(ratio, targetAspectRatio) else abs(ratio - targetAspectRatio)
            // 同等匹配优先原扩展名。独立封面只在窄版之间比较，普通整页图还要和原图比较。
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

internal fun retainedFraction(image: Double, page: Double) = minOf(image / page, page / image)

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
    if (properties.fitWindow || !decision.automaticVariant &&
        (!properties.fullScreen || decision.mode == FullPageImageDecisionMode.AutomaticReflow)
    ) return null
    val dot = originalPath.lastIndexOf('.')
    if (dot <= originalPath.lastIndexOf('/') || originalPath.substring(0, dot).endsWith("~slim", true)) return null
    val siblings = chapter.resourcePaths?.slimSiblings(originalPath).orEmpty()
    if (decision.automaticVariant && siblings.isEmpty()) return null
    val target = when {
        decision.cover -> viewport.pageAspect(paper)
        decision.mode == FullPageImageDecisionMode.FixedLayout -> chapter.layoutExtension.aspectRatio
        else -> null
    }
    return FullscreenImageVariant(
        originalPath,
        siblings.firstOrNull() ?: originalPath.substring(0, dot) + "~slim" + originalPath.substring(dot),
        target ?: viewport.pageAspect(null),
        siblings.drop(1),
        decision.cover,
    )
}
