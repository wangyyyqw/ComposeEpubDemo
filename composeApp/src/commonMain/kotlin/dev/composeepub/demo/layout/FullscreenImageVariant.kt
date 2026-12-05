package dev.composeepub.demo.layout

import androidx.compose.ui.unit.IntSize
import dev.composeepub.demo.epub.EpubChapter
import kotlin.math.abs

/**
 * 最终来源键的全屏变体请求，供资源准备收集候选、分页按原始尺寸选择。
 * 不持有字节或位图，不改变整页资格、CFI、contain 或跨页对齐。
 *
 * 冻结依据：Spectacular@9da4dc26870cc849df83b3e770aa829e7a96ba65，
 * packages/reader_core/lib/epub/chapter/full_page_layout.dart:213–232。
 */
internal data class FullscreenImageVariant(
    val originalPath: String,
    val slimPath: String,
    val targetAspectRatio: Double,
) {
    /**
     * 回调读取原始资源尺寸，不能把下采样后的位图尺寸冒充原始尺寸。
     * 先探测 slim；缺候选不读取原图，两者等距保留原图。
     * 原图无尺寸而 slim 有尺寸时选 slim；固定页原条目存在性仍由分页入口先行核验。
     */
    fun select(intrinsicSizeOf: (String) -> IntSize?): String {
        val slimSize = intrinsicSizeOf(slimPath) ?: return originalPath
        val originalSize = intrinsicSizeOf(originalPath) ?: return slimPath
        val originalAspect = originalSize.width.toDouble() / maxOf(1.0, originalSize.height.toDouble())
        val slimAspect = slimSize.width.toDouble() / maxOf(1.0, slimSize.height.toDouble())
        return if (abs(slimAspect - targetAspectRatio) < abs(originalAspect - targetAspectRatio)) {
            slimPath
        } else {
            originalPath
        }
    }
}

/**
 * 复用既有决策生成候选，不重新决定固定页、显式 OPF、自动单图或 vertical-comic 回退。
 * originalPath 对应冻结 imageUrl 的返回值：解析成功的资源键，或解析失败时的原 src。
 * 此处不再次归一化来源；资源准备只能按来源类别读取归档／已有元数据，不能为候选另发网络请求。
 */
internal fun fullscreenImageVariant(
    chapter: EpubChapter,
    decision: FullPageImageDecision,
    originalPath: String,
    viewport: IntSize,
): FullscreenImageVariant? {
    val properties = chapter.spineProperties
    if (!properties.fullScreen || properties.fitWindow ||
        decision.mode == FullPageImageDecisionMode.AutomaticReflow
    ) return null

    val original = originalPath
    val dot = original.lastIndexOf('.')
    if (dot <= original.lastIndexOf('/') || original.substring(0, dot).endsWith("~slim")) return null
    val slim = original.substring(0, dot) + "~slim" + original.substring(dot)
    val targetAspect = if (decision.mode == FullPageImageDecisionMode.FixedLayout) {
        chapter.layoutExtension.aspectRatio
    } else {
        null
    }
    return FullscreenImageVariant(
        originalPath = original,
        slimPath = slim,
        targetAspectRatio = targetAspect ?: (viewport.width.toDouble() / maxOf(1.0, viewport.height.toDouble())),
    )
}
