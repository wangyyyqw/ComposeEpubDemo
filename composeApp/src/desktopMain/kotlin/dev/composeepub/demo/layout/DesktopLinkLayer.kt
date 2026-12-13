package dev.composeepub.demo.layout

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asComposeCanvas
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.withSave
import org.jetbrains.skia.ColorAlphaType
import org.jetbrains.skia.ColorType
import org.jetbrains.skia.Image
import org.jetbrains.skia.ImageInfo
import org.jetbrains.skia.Paint
import org.jetbrains.skia.RuntimeEffect
import org.jetbrains.skia.RuntimeShaderBuilder
import org.jetbrains.skia.Surface
import kotlin.math.ceil
import kotlin.math.floor

internal class WhiteLinkScope(scope: DrawScope, val layer: Surface) : DrawScope by scope

// 连写字形在白纸上逐个叠加，避免先合并透明度再反算亮度。链接和图片仍保留透明底。
internal actual fun DrawScope.drawWhiteLinkLayer(
    paper: Rect, plainText: String?, content: DrawScope.() -> Unit,
): Boolean {
    val opaque = plainText != null
    if (plainText != null && plainText.none { Character.getDirectionality(it) == Character.DIRECTIONALITY_RIGHT_TO_LEFT_ARABIC }) {
        return false
    }
    val canvas = drawContext.canvas
    val m = canvas.nativeCanvas.localToDeviceAsMatrix33.mat
    if (m[1] != 0f || m[3] != 0f || m[6] != 0f || m[7] != 0f || m[0] <= 0f || m[4] <= 0f) return false
    val left = floor(m[2] + paper.left * m[0])
    val top = floor(m[5] + paper.top * m[4])
    val width = ceil(paper.right * m[0] + (m[2] - left)).toInt()
    val height = ceil(paper.bottom * m[4] + (m[5] - top)).toInt()
    if (width <= 0 || height <= 0) return false
    val info = ImageInfo(width, height, ColorType.RGBA_F16, ColorAlphaType.PREMUL)
    Surface.makeRaster(info).use { layer ->
        layer.canvas.translate(m[2] - left, m[5] - top)
        layer.canvas.scale(m[0], m[4])
        val masks = plainText != null && plainText.codePoints().noneMatch {
            Character.getType(it) == Character.OTHER_SYMBOL.toInt() || it == 0xfe0f
        } && layer.drawGlyphCoverage(this, content)
        if (!masks) {
            if (opaque) layer.canvas.clear(org.jetbrains.skia.Color.WHITE)
            drawInk(layer, layer.canvas, content)
        }
        layer.makeImageSnapshot().use { ink ->
            canvas.withSave {
                canvas.nativeCanvas.resetMatrix()
                canvas.nativeCanvas.translate(left, top)
                ink.drawOnWhite(canvas.nativeCanvas, opaque, masks)
            }
        }
    }
    return true
}

private fun Surface.drawGlyphCoverage(scope: DrawScope, content: DrawScope.() -> Unit): Boolean {
    canvas.clearGlyphCoverage()
    return GlyphCoverageCanvas(canvas).use { filter ->
        scope.drawInk(this, filter, content)
        filter.supported
    }
}

private fun DrawScope.drawInk(layer: Surface, canvas: org.jetbrains.skia.Canvas, content: DrawScope.() -> Unit) {
    CanvasDrawScope().draw(this, layoutDirection, canvas.asComposeCanvas(), size) {
        WhiteLinkScope(this, layer).content()
    }
}

private fun Image.drawOnWhite(canvas: org.jetbrains.skia.Canvas, opaque: Boolean, masks: Boolean) {
    RuntimeShaderBuilder(if (masks) glyphCoverage else whitePaper).use { builder ->
        makeShader(null).use { source ->
            builder.child("ink", source)
            if (!masks) builder.uniform("opaqueInk", if (opaque) 1f else 0f)
            builder.makeShader().use { shader ->
                Paint().use { paint ->
                    paint.shader = shader
                    canvas.drawPaint(paint)
                }
            }
        }
    }
}

// CPU 栅格的着色器会提升到单精度；在半精度运算边界显式按最近偶数舍入。
internal const val halfPrecision = """
        float nearest(float x) {
            float f = floor(x);
            return x-f == 0.5 ? f+mod(f,2.0) : floor(x+0.5);
        }
        float fp16(float x) {
            float unit = exp2(floor(log2(max(x,0.00006103515625))) - 10.0);
            return nearest(x/unit)*unit;
        }
"""

// 冻结白纸图的有效通道为 XR，黑白之间有 510 个间隔。按半精度合成后再转到 16 位和 8 位。
internal const val xrChannel = """
        float channel8(float xr) {
            float channel = nearest((xr * (1.0 / 510.0)) * 65535.0);
            return floor(channel/257.0+0.5) / 255.0;
        }
"""

private val whitePaper by lazy {
    RuntimeEffect.makeForShader("""
        uniform shader ink;
        uniform float opaqueInk;
        $halfPrecision
        $xrChannel
        float resolve(float src, float dst) {
            return channel8(nearest(fp16(src + dst) * 510.0));
        }
        half4 main(float2 p) {
            float4 s = ink.eval(p);
            if (s.r == s.g && s.g == s.b) {
                // 连写笔画交叠后在半精度下量化 XR 通道，再转换成八位灰阶。
                float gray = opaqueInk > 0.0 ? channel8(nearest(fp16(s.r * 510.0))) : s.r + (1.0-s.a);
                return half4(float3(gray), 1.0);
            }
            // 四点采样的图片边缘先还原不透明纹素，再对四个采样点求平均。
            if (s.a == 0.25 || s.a == 0.5 || s.a == 0.75) {
                float3 texel = floor(s.rgb * (255.0 / s.a) + 0.5);
                float3 xr = floor(510.0 + (texel - 255.0) * (2.0 * s.a) + 0.5);
                return half4(channel8(xr.r), channel8(xr.g), channel8(xr.b), 1.0);
            }
            float d = fp16(1.0-s.a);
            return half4(resolve(s.r,d), resolve(s.g,d), resolve(s.b,d), 1.0);
        }
    """.trimIndent())
}
