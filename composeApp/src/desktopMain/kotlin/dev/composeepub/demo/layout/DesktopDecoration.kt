package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import kotlin.math.abs
import kotlin.math.round

// 对齐 Flutter 6a19cca 的矩形距离场。只修正装饰线的覆盖率，字形仍由原生段落绘制。
private val decorationEffect by lazy {
    RuntimeEffect.makeForShader("""
        uniform float4 bounds;
        uniform float2 scale;
        uniform float4 ink;
        half4 main(float2 point) {
            float2 device = point * scale;
            float2 edge = max(bounds.xy - device, device - bounds.zw);
            float distance = min(max(edge.x, edge.y), 0.0) + length(max(edge, float2(0)));
            float coverage = 1.0 - smoothstep(-0.5, 0.5, distance);
            float brightness = dot(ink.rgb, float3(0.2126, 0.7152, 0.0722));
            float alpha = ink.a * mix(1.0 - sqrt(1.0 - coverage), sqrt(coverage), brightness);
            return half4(ink.rgb * alpha, alpha);
        }
    """.trimIndent())
}

internal actual fun DrawScope.drawReaderDecoration(rect: Rect, color: Color, blend: BlendMode) {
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
