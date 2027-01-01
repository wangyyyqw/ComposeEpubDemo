package dev.composeepub.demo.css

internal data class CssBackgroundArea(
    val origin: CssBackgroundOrigin = CssBackgroundOrigin.PaddingBox,
    val clip: CssBackgroundClip = CssBackgroundClip.BorderBox,
    val bleed: CssBleed? = null,
    val following: List<CssBackgroundLayer> = emptyList(),
    val borderRadiusClip: CssClipPath? = null,
    val attachment: CssBackgroundAttachment = CssBackgroundAttachment.Scroll,
)

internal data class CssTextProperties(
    val hangEnd: Boolean = false,
    val ellipsis: Boolean = false,
    val shadows: List<CssBoxShadow> = emptyList(),
    val fill: CssTextFill? = null,
    val firstLine: ComputedCss? = null,
    val bidiEmbed: Boolean = false,
)

internal enum class CssOverflowAxis { Visible, Clip, ScrollContainer }

internal enum class CssOverflow(val x: CssOverflowAxis, val y: CssOverflowAxis) {
    Visible(CssOverflowAxis.Visible, CssOverflowAxis.Visible),
    ClipX(CssOverflowAxis.Clip, CssOverflowAxis.Visible),
    ClipY(CssOverflowAxis.Visible, CssOverflowAxis.Clip),
    ClipBoth(CssOverflowAxis.Clip, CssOverflowAxis.Clip),
    ScrollContainer(CssOverflowAxis.ScrollContainer, CssOverflowAxis.ScrollContainer);

    val clipsX get() = x != CssOverflowAxis.Visible
    val clipsY get() = y != CssOverflowAxis.Visible
}

internal data class CssPositionProperties(
    val zIndex: Int = 0,
    val overflow: CssOverflow = CssOverflow.Visible,
    val offsets: CssPositionOffsets? = null,
)

internal data class CssColumnSpacing(
    val paddingLeft: Float, val paddingRight: Float, val marginLeft: Float, val marginRight: Float,
) {
    val total get() = paddingLeft + paddingRight + marginLeft + marginRight
}

internal data class CssBoxProperties(
    val preferIntrinsicRatio: Boolean = false,
    val objectFit: CssObjectFit? = null,
    val objectPosition: CssObjectPosition? = null,
    val alignSelf: CssAlignItems? = null,
    val preserveOpeningMargin: Boolean = false,
    val grid: CssGrid? = null,
    val columnSpacing: CssColumnSpacing? = null,
)

internal data class CssDecorationProperties(
    val box: CssBoxDecoration? = null,
    val thickness: Float? = null,
    val underlineOffset: CssLength? = null,
)

/** 各类属性独立计算，默认值共享。只有兼容旧版 CssStyle 构造和复制签名时才经背景定位对象传递。 */
internal data class CssStyleComponents(
    val background: CssBackgroundArea = defaultBackgroundArea,
    val text: CssTextProperties = defaultTextProperties,
    val position: CssPositionProperties = defaultPositionProperties,
    val box: CssBoxProperties = defaultBoxProperties,
    val decoration: CssDecorationProperties = defaultDecorationProperties,
)

internal val defaultBackgroundArea = CssBackgroundArea()
internal val defaultTextProperties = CssTextProperties()
internal val defaultPositionProperties = CssPositionProperties()
internal val defaultBoxProperties = CssBoxProperties()
internal val defaultDecorationProperties = CssDecorationProperties()
internal val defaultStyleComponents = CssStyleComponents()
