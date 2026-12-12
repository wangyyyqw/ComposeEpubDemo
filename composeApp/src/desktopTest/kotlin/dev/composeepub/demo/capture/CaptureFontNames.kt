package dev.composeepub.demo.capture

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.CssFontFace
import dev.composeepub.demo.css.CssFontFaceStyle
import dev.composeepub.demo.css.CssFontSource
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.ui.BookFonts
import dev.composeepub.demo.ui.FontSourceKey
import dev.composeepub.demo.ui.FrozenFontRequest
import okio.ByteString.Companion.encodeUtf8

/** 冻结注册器的三个名称分别标识章节声明集合、单条声明和原生请求字节。 */
internal class CaptureFontNames private constructor(val family: String, val faces: List<Face>) {
    internal class Face(
        val key: FontSourceKey, val digest: String, val decoded: Boolean, val alias: String, val data: String,
    )

    companion object {
        fun collect(opf: String?, chapter: StyledChapter, lease: BookFonts.ChapterLease): Map<String, CaptureFontNames> {
            if (opf == null || chapter.fontFaces.isEmpty()) return emptyMap()
            val scope = "bk-${dartStringHash(opf)}"
            val decoded = lease.sourceBytes.keys
            return buildMap {
                for ((name, declarations) in chapter.fontFaces.groupBy { it.family.lowercase() }) {
                    val faces = declarations.mapNotNull { css ->
                        val (key, digest) = css.selectedSource(lease) ?: return@mapNotNull null
                        val registration = css.registration(chapter) ?: return@mapNotNull null
                        Face(key, digest, key in decoded, "bi_face_" + hash(scope, registration, digest),
                            "bi_data_" + hash(scope, digest))
                    }
                    // 未观测的来源或重叠变体不足以唯一还原整族，保留原名。
                    if (faces.size != declarations.size || faces.distinctBy { it.key.weight to it.key.style }.size != faces.size) continue
                    val group = hash(name, *faces.map { it.alias }.toTypedArray())
                    put(name, CaptureFontNames("bi_${group}_$name", faces))
                }
            }
        }

        private fun CssFontFace.selectedSource(lease: BookFonts.ChapterLease): Pair<FontSourceKey, String>? {
            if (weight.first != weight.last || weight.first !in 100..900 || weight.first % 100 != 0) return null
            val variant = if (style == CssFontFaceStyle.Normal) FontStyle.Normal else FontStyle.Italic
            for (source in sources) when (source) {
                is CssFontSource.Local -> if (FrozenFontRequest.localAlias(source.name) != null) return null
                is CssFontSource.Resource -> if (!source.isUnsupportedFormat) {
                    val key = FontSourceKey(source.path, FontWeight(weight.first), variant, false)
                    lease.bookSourceDigest(key)?.let { return key to it }
                }
            }
            return null
        }

        private fun CssFontFace.registration(chapter: StyledChapter): String? {
            val raw = declaredSources ?: return null
            val entries = raw.map { source ->
                when (source) {
                    is CssFontSource.Local -> listOf(true, source.name, source.format?.lowercase())
                    is CssFontSource.Resource -> {
                        val ref = chapter.resourcePaths?.resolve(basePath, source.path) ?: source.path
                        listOf(false, ref, source.format?.lowercase())
                    }
                }
            }
            return compact(listOf(family.lowercase(), weight.first, style.name.lowercase(), "0-1114111") + entries)
        }

        // 冻结 Dart VM 的 String.hashCode 按 UTF-16 码元混合，保留非零的低 30 位。
        private fun dartStringHash(value: String): Int {
            var hash = 0
            for (unit in value) {
                hash += unit.code
                hash += hash shl 10
                hash = hash xor (hash ushr 6)
            }
            hash += hash shl 3
            hash = hash xor (hash ushr 11)
            hash += hash shl 15
            return (hash and 0x3fffffff).coerceAtLeast(1)
        }

        private fun hash(vararg fields: String) = compact(fields.toList()).encodeUtf8().sha256().hex()

        private fun compact(value: Any?): String = when (value) {
            is List<*> -> value.joinToString(",", "[", "]") { compact(it) }
            is String -> buildString { quote(value) }
            else -> value.toString()
        }
    }
}
