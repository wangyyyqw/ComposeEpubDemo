package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asSkiaBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.withSave
import org.jetbrains.skia.FilterTileMode
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.SamplingMode
import kotlin.math.round

// 冻结图的直边和四角均符合这四个设备采样点。纹理只在像素中心取样，覆盖率乘到预乘颜色上。
private val imageCoverage by lazy {
    RuntimeEffect.makeForShader("""
        uniform shader texture;
        uniform float4 bounds;
        uniform float4 transform;
        uniform float4 source;
        half4 main(float2 p) {
            float2 xy = floor(p * transform.xy + transform.zw);
            float4 x = xy.x + float4(0.375, 0.875, 0.125, 0.625);
            float4 y = xy.y + float4(0.125, 0.375, 0.625, 0.875);
            float4 mask = step(bounds.x, x) * (1.0 - step(bounds.z, x))
                        * step(bounds.y, y) * (1.0 - step(bounds.w, y));
            return texture.eval((p - source.xy) * source.zw) * dot(mask, float4(0.25));
        }
    """.trimIndent())
}

internal actual fun DrawScope.drawSampledImage(bitmap: ImageBitmap, rect: Rect): Boolean {
    val canvas = drawContext.canvas.nativeCanvas
    val m = canvas.localToDeviceAsMatrix33.mat
    val sx = m[0]
    val sy = m[4]
    val bounds = rect.sampleBounds(m) ?: return false
    // 缩小时保留原有纹理过滤，尺寸判断与覆盖率共用同一个物理像素网格。
    if (bounds.width < bitmap.width || bounds.height < bitmap.height) return false
    RuntimeShaderBuilder(imageCoverage).use { builder ->
        builder.uniform("bounds", bounds.left, bounds.top, bounds.right, bounds.bottom)
        builder.uniform("transform", sx, sy, m[2], m[5])
        builder.uniform("source", rect.left, rect.top, bitmap.width / rect.width, bitmap.height / rect.height)
        val clamp = FilterTileMode.CLAMP
        bitmap.asSkiaBitmap().makeShader(clamp, clamp, SamplingMode.LINEAR, null).use { texture ->
            builder.child("texture", texture)
            builder.makeShader().use { shader ->
                Paint().use { paint ->
                    paint.isAntiAlias = false
                    paint.shader = shader
                    canvas.drawRect(org.jetbrains.skia.Rect.makeLTRB(rect.left - .5f / sx, rect.top - .5f / sy,
                        rect.right + .5f / sx, rect.bottom + .5f / sy), paint)
                }
            }
        }
    }
    return true
}

// 旋转、斜切和透视需要非矩形覆盖。整数对齐的边缘无需额外采样。
private fun Rect.sampleBounds(m: FloatArray): Rect? {
    if (m[1] != 0f || m[3] != 0f || m[6] != 0f || m[7] != 0f) return null
    fun edge(value: Float) = round(value * 256f) / 256f
    val bounds = Rect(
        edge(left * m[0] + m[2]), edge(top * m[4] + m[5]),
        edge(right * m[0] + m[2]), edge(bottom * m[4] + m[5]),
    )
    return bounds.takeUnless { it.left % 1f == 0f && it.top % 1f == 0f && it.right % 1f == 0f && it.bottom % 1f == 0f }
}

// 显式按像素中心双线性插值，避免 CPU 纹理过滤对插值权重的中间量化。
internal actual fun DrawScope.drawFilteredImage(bitmap: ImageBitmap, rect: Rect): Boolean {
    val m = drawContext.canvas.nativeCanvas.localToDeviceAsMatrix33.mat
    if (m[1] != 0f || m[3] != 0f || m[6] != 0f || m[7] != 0f || m[0] <= 0f || m[4] <= 0f) return false
    // 大幅缩小时继续使用带 mipmap 的原生过滤。
    if (rect.width * m[0] < bitmap.width / 2f || rect.height * m[4] < bitmap.height / 2f) return false
    RuntimeShaderBuilder(filteredImage).use { builder ->
        bitmap.asSkiaBitmap().makeShader(FilterTileMode.CLAMP, FilterTileMode.CLAMP, SamplingMode.DEFAULT, null).use { texture ->
            builder.child("texture", texture)
            builder.makeShader().use { shader ->
                Paint().use { paint ->
                    paint.shader = shader
                    // 先合并图像与纸面变换，再一次逆映射设备像素中心到纹素，避免重复取整。
                    drawContext.canvas.withSave {
                        val canvas = drawContext.canvas.nativeCanvas
                        canvas.translate(rect.left, rect.top)
                        canvas.scale(rect.width / bitmap.width, rect.height / bitmap.height)
                        canvas.drawRect(org.jetbrains.skia.Rect.makeWH(bitmap.width.toFloat(), bitmap.height.toFloat()), paint)
                    }
                }
            }
        }
    }
    return true
}

private val filteredImage by lazy {
    RuntimeEffect.makeForShader("""
        uniform shader texture;
        half4 main(float2 p) {
            float2 base = floor(p - 0.5) + 0.5;
            float2 f = fract(p + 0.5);
            float2 g = 1.0 - f;
            float4 a = texture.eval(base);
            float4 b = texture.eval(base + float2(1, 0));
            float4 c = texture.eval(base + float2(0, 1));
            float4 d = texture.eval(base + float2(1, 1));
            return half4(a * (g.x*g.y) + b * (f.x*g.y) + c * (g.x*f.y) + d * (f.x*f.y));
        }
    """.trimIndent())
}
