package dev.composeepub.demo.layout

import org.jetbrains.skia.BlendMode
import org.jetbrains.skia.Canvas
import org.jetbrains.skia.Color4f
import org.jetbrains.skia.Paint
import org.jetbrains.skia.PaintFilterCanvas
import org.jetbrains.skia.RuntimeEffect

// 在同一张 F16 图层中记录覆盖率，不拆分原段落的连写字形。只有源色不贡献亮度时，
// 白纸上的结果才完全由透光率决定。作者颜色、阴影及复杂画笔回到原始彩色合成。
internal class GlyphCoverageCanvas(canvas: Canvas) : PaintFilterCanvas(canvas, false) {
    var supported = true
        private set

    override fun onFilter(paint: Paint): Boolean {
        if (!supported || paint.alphaf == 0f) return false
        if (paint.color != org.jetbrains.skia.Color.BLACK || paint.blendMode != BlendMode.SRC_OVER ||
            paint.shader.use { it != null } || paint.colorFilter.use { it != null } ||
            paint.imageFilter.use { it != null } || paint.maskFilter.use { it != null }) {
            supported = false
            return false
        }
        paint.color4f = channels
        paint.blendMode = BlendMode.DIFFERENCE
        return true
    }
}

// RGB 同比缩小到暗色字形的平滑区间，乘二的整数次幂不损失半精度有效位。
private const val scale = 0.125f
private val channels = Color4f(0.75f * scale, 0.5f * scale, 0.9375f * scale, 1f)

internal fun Canvas.clearGlyphCoverage() {
    Paint().use {
        it.color4f = Color4f(0f, scale, scale, 0.5f)
        it.blendMode = BlendMode.SRC
        drawPaint(it)
    }
}

// 设两次字形覆盖率为 x、y。差值混合后，去掉 RGB 缩放有
// 2(A-G) = x+y，R = 3/4 (x+y-2xy)，1/2-B = min(15x,1)y/16。
// 先从蓝通道直接读第二次覆盖。第一笔很浅时用和与积求根，交换两根不影响透光率。
// 和小于 1/4 时红通道额外校验半精度舍入。求积时红通道取低幅值区间，
// 其余情况用蓝通道。小覆盖率在初始 alpha 0.5 上累加时，步长为 1/2048。
internal val glyphCoverage by lazy {
    RuntimeEffect.makeForShader("""
        uniform shader ink;
        $halfPrecision
        $xrChannel
        float transmittance(float mask) {
            return fp16(1.0 - fp16(mask / 255.0));
        }
        float firstMask(float3 c, float total) {
            float second = nearest((0.5-c.b)*16.0*255.0);
            float first = total-second;
            float x = first/255.0;
            float y = second/255.0;
            float green = fp16(0.5-(fp16(0.5+0.5*x)-0.5)*y);
            float red = fp16(fp16(0.75*x)*(1.0-2.0*y)+0.75*y);
            if (x >= 1.0/15.0 && green == c.g && (total >= 64.0 || red == c.r)) return first;
            float product = c.r < 0.75*0.25 && total < 128.0 ?
                (total-255.0*c.r/0.75)*127.5 : (0.5-c.b)*256.0*255.0/0.9375;
            return nearest(0.5*(total-sqrt(max(0.0,total*total-4.0*product))));
        }
        half4 main(float2 p) {
            float4 s = ink.eval(p);
            if (s.a == 0.5) return half4(1.0);
            if (s.a == 1.0) return half4(0.0,0.0,0.0,1.0);
            float3 c = s.rgb / $scale;
            float total = nearest(510.0*(s.a-c.g));
            if (c.b == 0.5) return half4(float3(1.0-total/255.0),1.0);
            float first = firstMask(c,total);
            float t = fp16(transmittance(first)*transmittance(total-first));
            // 多重交叠不满足双字形关系时，直接取图层保存的累计透光率。
            float actual = 2.0*(1.0-s.a);
            if (abs(t-actual) > 1.0/255.0) t = actual;
            return half4(float3(channel8(nearest(t*510.0))),1.0);
        }
    """.trimIndent())
}
