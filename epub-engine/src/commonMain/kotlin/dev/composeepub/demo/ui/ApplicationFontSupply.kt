package dev.composeepub.demo.ui

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import kotlinx.coroutines.CancellationException

internal data class ApplicationFontAsset(
    val path: String, val family: String, val weight: Int, val style: FontStyle,
    val byteCount: Long, val sha256: String,
) {
    init {
        require(path.isNotBlank() && '/' !in path && '\\' !in path && path !in setOf(".", ".."))
        require(byteCount > 0 && sha256.matches(Regex("[0-9a-f]{64}")))
        require(family.isNotBlank() && (if (family == "-") weight == 0 else weight in 1..1000))
    }

    fun verify(bytes: ByteArray): FontResourceData? {
        if (bytes.size.toLong() != byteCount) return null
        return FontResourceData(bytes).takeIf { it.sha256 == sha256 }
    }

    fun face() = CssFontFace(family, listOf(CssFontSource.Resource(path)), weight..weight,
        if (style == FontStyle.Normal) CssFontFaceStyle.Normal else CssFontFaceStyle.Italic)
}

/** 供应清单固定到内容身份；实际字体仍按章节请求读取，并进入同一 lease。 */
internal class ApplicationFontSupply private constructor(
    private val assets: Map<String, ApplicationFontAsset>?,
    val faces: List<CssFontFace>,
    private val readResource: (String) -> ByteArray?,
) {
    constructor(assets: List<ApplicationFontAsset>, readResource: (String) -> ByteArray?) : this(
        assets.associateBy(ApplicationFontAsset::path),
        assets.filter { it.family != "-" }.map(ApplicationFontAsset::face),
        readResource,
    ) {
        require(checkNotNull(this.assets).size == assets.size) { "应用字体来源路径重复" }
    }

    // 仅由打包字体平台显式启用。宿主回调和书内来源必须重新检查真实字节。
    var assetsPool: AssetFontPool? = null

    // Android 在解析章节时读取当前配置，避免沿用上次开书时的辅助功能字重。
    var fontWeightAdjustment: (() -> Int)? = null

    fun regularSongAsset(): FontSourceKey? {
        if (fontWeightAdjustment?.invoke() != 0) return null
        val song = assets?.values?.filter { it.family.equals("builtin_song", ignoreCase = true) } ?: return null
        if (song.size != 2 || song.any { it.style != FontStyle.Normal } || song.none { it.weight == 700 }) return null
        val regular = song.singleOrNull { it.weight == 400 } ?: return null
        return FontSourceKey(regular.path, FontWeight.Normal, FontStyle.Normal, false, FontSourceDomain.Application)
    }

    // 宿主按声明名称匹配，避免自定义字族被内置别名抢先改写。
    val hostFamilies = if (assets == null) faces.mapTo(hashSetOf()) { it.family.lowercase() } else emptySet()

    companion object {
        fun host(faces: List<CssFontFace>, read: (String) -> ByteArray?) = ApplicationFontSupply(null, faces, read)
    }

    fun readFont(path: String): FontResourceData? {
        return try {
            if (assets == null) return readResource(path)?.let { FontResourceData(it) }?.takeIf { it.mediaType != null }
            val asset = assets[path] ?: return null
            readResource(path)?.let(asset::verify)?.takeIf { it.mediaType != null }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }
}

/** 与构建共用打包的六列清单：文件、族、字重、样式、字节数、SHA-256。 */
internal fun applicationFontSupply(manifest: String, readResource: (String) -> ByteArray?): ApplicationFontSupply {
    val assets = manifest.lineSequence().filter { it.isNotBlank() && !it.startsWith('#') }.map { line ->
        val fields = line.split('\t')
        require(fields.size == 6) { "应用字体清单必须为六列" }
        val style = when (fields[3]) {
            "normal" -> FontStyle.Normal
            "italic" -> FontStyle.Italic
            else -> error("应用字体清单样式不支持")
        }
        ApplicationFontAsset(fields[0], fields[1], fields[2].toInt(), style, fields[4].toLong(), fields[5])
    }.toList()
    val license = assets.single { it.family == "-" && it.path == "LICENSE.txt" }
    check(readResource(license.path)?.let(license::verify) != null) { "应用字体许可缺失或身份不符" }
    return ApplicationFontSupply(assets, readResource)
}

/** loaded 是已取得的文件或固定 sans 引用，不表示完整尾链或实际 glyph；未解析系统族不记入。 */
internal data class BookFontResolution(
    val declared: List<String>, val requested: List<String>, val loaded: List<String>,
    val unresolved: List<String>, val unattempted: List<String>,
    val locals: List<BookFontLocalResolution> = emptyList(), val chainLimitation: String? = null,
    val variants: List<BookFontVariantResolution> = emptyList(),
)

/** 主族及追加链可能随 local face 的字重样式变化；汇总字段不能代替逐变体执行记录。 */
internal data class BookFontVariantResolution(
    val weight: Int, val style: FontStyle, val requested: List<String>, val loaded: List<String>,
    val unresolved: List<String>, val systems: List<BookSystemFontResolution>,
)

internal data class BookSystemFontResolution(val requested: String, val resolved: String?)

/** 书内声明身份与真实应用字节来源分开；命中 local 不等于实际绘制 glyph。 */
internal data class BookFontLocalResolution(
    val family: String, val alias: String, val weight: IntRange, val style: CssFontFaceStyle,
    val sources: List<FontSourceKey>, val defaultCovered: Boolean,
)
