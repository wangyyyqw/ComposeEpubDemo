package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.FontStyle
import okio.ByteString.Companion.toByteString

/** 只供来源路由测试的合法 sfnt 目录，不作为可绘制 glyph 资产。 */
internal fun applicationSfnt(id: Int) = ByteArray(29).also {
    it[1] = 1
    it[5] = 1
    it[23] = 28
    it[27] = 1
    it[28] = id.toByte()
}

internal fun applicationAsset(
    bytes: ByteArray, path: String = "shared.ttf", family: String = "builtin_song", weight: Int = 400,
) = ApplicationFontAsset(path, family, weight, FontStyle.Normal, bytes.size.toLong(), bytes.toByteString().sha256().hex())
