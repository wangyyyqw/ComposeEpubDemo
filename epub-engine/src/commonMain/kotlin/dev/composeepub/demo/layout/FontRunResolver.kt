package dev.composeepub.demo.layout

import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight

/** 字体准备阶段保留的逐 face 覆盖；family 延迟解析以保留正式供应及诊断。 */
class FontRunFace(val family: () -> FontFamily, val covers: (Int) -> Boolean)

/** 可选能力随原字体回调传递，旧回调和 RawViewport 继续使用原族列表。 */
interface FontRunResolver : (List<String>) -> FontFamily? {
    val supportsFontRuns: Boolean
    /** 宽度只改变原生字体实例；旧平台继续使用原族解析。 */
    fun resolve(names: List<String>, stretch: Float): FontFamily? = invoke(names)
    fun clusterEnds(text: String): List<Int>
    fun facesFor(family: FontFamily, weight: FontWeight, style: FontStyle): List<FontRunFace>
    /** 仅查询首选原生族的指标；保留 run 选 face，不沿绘制回退链查找。 */
    fun xHeightRatio(families: List<String>, weight: FontWeight, style: FontStyle): Float? = null
    /** 返回按字体 face 选择结果查询到的首选字体度量，不按 CSS 族名注册或回退。 */
    fun primaryFace(families: List<String>, weight: FontWeight, style: FontStyle): PunctuationFontFace? = null
}
