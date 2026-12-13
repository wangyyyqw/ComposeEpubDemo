package dev.composeepub.engine

import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.ui.ApplicationFontSupply

/**
 * 宿主提供的一个静态字体变体。按需在排版线程调用 [readBytes]，不可用时返回空值。
 * 同一引擎内应提供稳定内容，允许多会话并发读取。返回后请勿修改字节。
 */
class EpubFont(
    val family: String,
    val weight: Int = 400,
    val italic: Boolean = false,
    internal val readBytes: () -> ByteArray?,
) {
    init {
        require(family.isNotBlank() && family == family.trim()) { "字体名称不能为空或带首尾空白" }
        require(weight in 1..1000) { "字体字重必须在 1 到 1000 之间" }
    }
}

internal fun List<EpubFont>.asFontSupply(): ApplicationFontSupply {
    val fonts = toList()
    require(fonts.distinctBy { Triple(it.family.lowercase(), it.weight, it.italic) }.size == fonts.size) {
        "同一字族的字重和样式不能重复"
    }
    val faces = fonts.mapIndexed { index, font ->
        CssFontFace(font.family, listOf(CssFontSource.Resource(index.toString())), font.weight..font.weight,
            if (font.italic) CssFontFaceStyle.Italic else CssFontFaceStyle.Normal)
    }
    return ApplicationFontSupply.host(faces) { key -> fonts[key.toInt()].readBytes() }
}
