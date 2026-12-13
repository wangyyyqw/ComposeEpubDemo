package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.withSave
import org.jetbrains.skia.IRect
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

private const val lineAlphaSource = """
        float lineAlpha(float distance, float4 ink) {
            float coverage = 1.0 - smoothstep(-0.5, 0.5, distance);
            float brightness = dot(ink.rgb, float3(0.2126, 0.7152, 0.0722));
            return ink.a * mix(1.0 - sqrt(1.0 - coverage), sqrt(coverage), brightness);
        }
"""

// 对齐 Flutter 6a19cca 的矩形距离场。只修正装饰线的覆盖率，字形仍由原生段落绘制。
private val decorationEffect by lazy {
    RuntimeEffect.makeForShader("""
        $lineAlphaSource
        uniform float4 bounds;
        uniform float2 scale;
        uniform float4 ink;
        half4 main(float2 point) {
            float2 device = point * scale;
            float2 edge = max(bounds.xy - device, device - bounds.zw);
            float distance = min(max(edge.x, edge.y), 0.0) + length(max(edge, float2(0)));
            float alpha = lineAlpha(distance, ink);
            return half4(ink.rgb * alpha, alpha);
        }
    """.trimIndent())
}

internal actual fun DrawScope.drawReaderDecoration(rect: Rect, color: Color, blend: BlendMode) {
    if (this is WhiteLinkScope && blend == BlendMode.SrcOver) return drawLinkUnderline(rect, color)
    drawIntoCanvas { canvas ->
        val native = canvas.nativeCanvas
        val m = native.localToDeviceAsMatrix33.mat
        val sx = abs(m[0])
        val sy = abs(m[4])
        if (m[1] != 0f || m[3] != 0f || m[6] != 0f || m[7] != 0f || sx == 0f || sy == 0f) {
            drawRect(color, rect.topLeft, rect.size, blendMode = blend)
            return@drawIntoCanvas
        }
        RuntimeShaderBuilder(decorationEffect).use { builder ->
            val width = maxOf(rect.width, 1f / sx)
            val height = maxOf(rect.height, 1f / sy)
            val alpha = color.alpha * (rect.width / width) * (rect.height / height)
            val dx = if (m[0] < 0f) -m[2] else m[2]
            val dy = if (m[4] < 0f) -m[5] else m[5]
            builder.uniform("bounds",
                edge(rect.center.x - width / 2f, sx, dx), edge(rect.center.y - height / 2f, sy, dy),
                edge(rect.center.x + width / 2f, sx, dx), edge(rect.center.y + height / 2f, sy, dy))
            builder.uniform("scale", sx, sy)
            builder.uniform("ink", color.red, color.green, color.blue, alpha)
            builder.makeShader().use { shader ->
                Paint().use { paint ->
                    paint.isAntiAlias = false
                    paint.shader = shader
                    paint.blendMode = if (blend == BlendMode.SrcAtop) org.jetbrains.skia.BlendMode.SRC_ATOP
                        else org.jetbrains.skia.BlendMode.SRC_OVER
                    native.drawRect(org.jetbrains.skia.Rect.makeLTRB(rect.left - 1f / sx, rect.top - 1f / sy,
                        rect.right + 1f / sx, rect.bottom + 1f / sy), paint)
                }
            }
        }
    }
}

// 冻结 Metal 透明矩形的四档边缘均与 1/256 物理像素网格吻合。仅量化绘制边界。
private fun edge(value: Float, scale: Float, offset: Float): Float =
    round((value * scale + offset) * 256f) / 256f - offset

// 每侧扩一个设备像素后对齐 1/256 网格。边界在扩展矩形内部，需按新旧跨度之比插值。
private fun WhiteLinkScope.drawLinkUnderline(rect: Rect, color: Color) {
    val m = drawContext.canvas.nativeCanvas.localToDeviceAsMatrix33.mat
    val width = maxOf(rect.width, 1f / m[0])
    val height = maxOf(rect.height, 1f / m[4])
    val alpha = color.alpha * (rect.width / width) * (rect.height / height)
    fun grid(value: Float) = floor(value * 256f + .5f) / 256f
    val left = grid((rect.center.x - width / 2f) * m[0] + m[2])
    val right = grid((rect.center.x + width / 2f) * m[0] + m[2])
    val top = grid((rect.center.y - height / 2f) * m[4] + m[5])
    val bottom = grid((rect.center.y + height / 2f) * m[4] + m[5])
    val box = IRect.makeLTRB(floor(left).toInt(), floor(top).toInt(), ceil(right).toInt(), ceil(bottom).toInt())
        .intersect(IRect.makeWH(layer.width, layer.height)) ?: return
    val deviceWidth = width * m[0]
    val deviceHeight = height * m[4]
    RuntimeShaderBuilder(underlineEffect).use { builder ->
        builder.uniform("bounds", left, top, right, bottom)
        builder.uniform("inset", (right - left - deviceWidth) / (deviceWidth + 2f),
            (bottom - top - deviceHeight) / (deviceHeight + 2f))
        builder.uniform("scale", m[0], m[4])
        builder.uniform("ink", color.red, color.green, color.blue, alpha)
        builder.underlineEnds(rect.center.x, width, m[0], left, right)
        builder.uniform("origin", box.left.toFloat(), box.top.toFloat())
        drawUnderlineStrip(builder, box)
    }
}

// 按扩展矩形的两个顶点插值。横向导数用同一对设备像素的中心重建，保留单精度舍入。
// 最近边为上边或下边时使用纵向步长，横向坐标直接在片元中心插值。
private fun RuntimeShaderBuilder.underlineEnds(center: Float, width: Float, scale: Float, left: Float, right: Float) {
    val radius = width / 2f
    val expanded = radius + 1f / scale
    val start = left - 1f
    val end = right + 1f
    val inverse = 1f / (end - start)
    fun position(x: Float): Float =
        Math.fma(center + expanded, x - start, (center - expanded) * (end - x)) * inverse

    fun endpoint(name: String, column: Int) {
        val pairCenter = (column and -2) + 1f
        val middle = position(pairCenter)
        val offset = (column + .5f - pairCenter) * (2f * expanded * inverse)
        val sample = middle + offset
        val adjacent = middle - offset
        uniform(name, abs(sample - center) - radius, abs(sample - adjacent),
            abs(position(column + .5f) - center) - radius)
    }
    endpoint("leftEnd", floor(left).toInt())
    endpoint("rightEnd", ceil(right).toInt() - 1)
}

// 只读取线段覆盖的小条带。字形先与白纸合成，再叠加装饰线，最后由纸面统一量化。
private fun WhiteLinkScope.drawUnderlineStrip(builder: RuntimeShaderBuilder, box: IRect) {
    val canvas = drawContext.canvas
    checkNotNull(layer.makeImageSnapshot(box)).use { image ->
        image.makeShader(null).use { glyphs ->
            builder.child("glyphs", glyphs)
            builder.makeShader().use { shader ->
                Paint().use { paint ->
                    paint.isAntiAlias = false
                    paint.shader = shader
                    canvas.withSave {
                        canvas.nativeCanvas.resetMatrix()
                        canvas.nativeCanvas.drawRect(box.toRect(), paint)
                    }
                }
            }
        }
    }
}

private val underlineEffect by lazy {
    RuntimeEffect.makeForShader("""
        $lineAlphaSource
        $halfPrecision
        uniform shader glyphs;
        uniform float4 bounds;
        uniform float2 inset;
        uniform float2 scale;
        uniform float2 origin;
        uniform float3 leftEnd;
        uniform float3 rightEnd;
        uniform float4 ink;
        float compose(float glyph, float paper, float src, float inverse) {
            return fp16(src) + fp16(glyph + paper) * inverse;
        }
        half4 main(float2 p) {
            float2 pixel = 1.0 / (scale * (1.0 + inset));
            float2 edge = (max(bounds.xy - p, p - bounds.zw) + inset) * pixel;
            float stepSize = abs(edge.x) < abs(edge.y) ? pixel.x : pixel.y;
            // 外角同时跨过两条边，保留二维距离。直边只在端点列重建横向坐标。
            bool atLeft = p.x < floor(bounds.x) + 1.0;
            bool atRight = p.x > ceil(bounds.z) - 1.0;
            if ((atLeft || atRight) && min(edge.x, edge.y) <= 0.0) {
                float3 endpoint = atLeft ? leftEnd : rightEnd;
                bool vertical = abs(endpoint.x) < abs(edge.y);
                edge.x = vertical ? endpoint.x : endpoint.z;
                stepSize = vertical ? endpoint.y : pixel.y;
            }
            float distance = min(max(edge.x, edge.y), 0.0) + length(max(edge, float2(0)));
            distance /= stepSize;
            float alpha = lineAlpha(distance, ink);
            float3 src = ink.rgb * alpha;
            float4 glyph = glyphs.eval(p - origin);
            if (glyph.a == 0.0 || alpha == 0.0) return half4(src, alpha);
            float paper = fp16(1.0 - glyph.a);
            float inverse = fp16(1.0 - fp16(alpha));
            return half4(compose(glyph.r, paper, src.r, inverse),
                         compose(glyph.g, paper, src.g, inverse),
                         compose(glyph.b, paper, src.b, inverse), 1.0);
        }
    """.trimIndent())
}

// 恒色着色器走高精度栅格合成，保留每次裁剪、覆盖及透明图层写回时的八位舍入。
private val solidRectEffect by lazy {
    RuntimeEffect.makeForShader("""
        layout(color) uniform float4 ink;
        half4 main(float2 p) { return half4(ink.rgb * ink.a, ink.a); }
    """.trimIndent())
}

internal actual fun DrawScope.drawReaderSolidRect(rect: Rect, color: Color, blend: BlendMode, strokeWidth: Float): Boolean =
    drawSolid(color, blend, strokeWidth) { paint ->
        drawContext.canvas.nativeCanvas.drawRect(
            org.jetbrains.skia.Rect.makeLTRB(rect.left, rect.top, rect.right, rect.bottom), paint)
    }

internal actual fun DrawScope.drawReaderSolidLine(start: Offset, end: Offset, color: Color, width: Float): Boolean =
    drawSolid(color, BlendMode.SrcOver, width) { paint ->
        drawContext.canvas.nativeCanvas.drawLine(start.x, start.y, end.x, end.y, paint)
    }

private inline fun drawSolid(color: Color, blend: BlendMode, strokeWidth: Float, draw: (Paint) -> Unit): Boolean {
    RuntimeShaderBuilder(solidRectEffect).use { builder ->
        builder.uniform("ink", color.red, color.green, color.blue, color.alpha)
        builder.makeShader().use { shader ->
            val paint = androidx.compose.ui.graphics.Paint().apply {
                isAntiAlias = true
                blendMode = blend
                if (strokeWidth > 0f) {
                    style = androidx.compose.ui.graphics.PaintingStyle.Stroke
                    this.strokeWidth = strokeWidth
                    strokeJoin = androidx.compose.ui.graphics.StrokeJoin.Miter
                }
            }
            paint.asFrameworkPaint().use { nativePaint ->
                nativePaint.shader = shader
                draw(nativePaint)
            }
        }
    }
    return true
}
