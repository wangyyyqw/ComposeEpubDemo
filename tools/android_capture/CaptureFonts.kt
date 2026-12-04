package dev.composeepub.demo.capture

import android.content.Context
import android.os.Build
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.layout.composeFamily
import java.io.File
import java.util.Locale

internal data class CaptureFace(val family: String, val weight: FontWeight, val file: File)

internal class CaptureFonts(directory: File) {
    val requests = linkedMapOf<List<String>, CaptureJson>()
    private val faces = listOf("builtin_song" to "SourceHanSerifSC", "builtin_hei" to "SourceHanSansSC")
        .flatMap { (family, stem) ->
            listOf(FontWeight.Normal to "Regular", FontWeight.Bold to "Bold").map { (weight, face) ->
                CaptureFace(family, weight, File(directory, "$stem-$face.otf"))
            }
        }
    private val legacy = faces.groupBy(CaptureFace::family).mapValues { (_, faces) ->
        FontFamily(*faces.map { Font(it.file, it.weight) }.toTypedArray())
    }
    private val native = if (Build.VERSION.SDK_INT >= 29) NativeCaptureFonts(faces) else null
    val preloadFamilies = if (native == null) legacy.values.toList() else emptyList()
    val defaultFallback = effectiveChain(listOf("serif"))
    val sansFallback = effectiveChain(listOf("sans-serif"))
    val records = faces.map { face ->
        mapOf("family" to face.family, "weight" to face.weight.weight, "file" to face.file.name, "sha256" to face.file.sha256())
    }

    fun resolve(names: List<String>): FontFamily {
        if (native == null) return legacyResolve(names)
        val request = FrozenFontRequest(names)
        val loaded = request.sequence.filter(legacy::containsKey)
        requests[names.toList()] = mapOf(
            "declared" to names, "primary" to loaded.first(), "fallback" to (loaded.drop(1) + "platform"),
            "requestedPrimary" to request.primary, "requestedFallback" to request.fallback,
            "unresolved" to request.sequence.filterNot(legacy::containsKey),
            "mode" to "android-custom-fallback", "systemFallback" to "sans-serif",
        )
        return native.family(loaded)
    }

    fun diagnostics(context: Context, resolver: FontFamily.Resolver): CaptureJson {
        val adapter = native?.diagnostics(resolver) ?: mapOf(
            "mode" to "legacy-primary-platform", "orderedFallback" to false,
            "reason" to "CustomFallbackBuilder 需要 API 29；API 24–28 保留原有解析路径",
            "glyphProbe" to mapOf("status" to "unsupported", "minimumSdk" to 31),
        )
        return adapter + mapOf("requestPolicyProbe" to verifyFrozenFontRequests(),
            "productionBookFontsProbe" to productionBookFontsProbe(context, faces),
            "genericTailCompanionProbe" to genericTailCompanionProbe(context, faces))
    }

    private fun effectiveChain(names: List<String>): List<String> = if (native == null) {
        listOf(if (names.first() == "sans-serif") "builtin_hei" else "builtin_song", "platform")
    } else {
        FrozenFontRequest(names).sequence.filter(legacy::containsKey) + "platform"
    }

    private fun legacyResolve(names: List<String>): FontFamily {
        val registered = when (names.firstOrNull()?.lowercase(Locale.ROOT)) {
            null, "serif", "builtin_song", "source han serif sc", "sourcehanserifsc" -> "builtin_song"
            "sans-serif", "system-ui", "builtin_hei", "source han sans sc", "sourcehansanssc" -> "builtin_hei"
            else -> null
        }
        val resolved = registered?.let(legacy::getValue) ?: names.composeFamily()
        requests[names.toList()] = mapOf(
            "declared" to names, "primary" to (registered ?: resolved.toString()), "fallback" to listOf("platform"),
            "mode" to "legacy-primary-platform", "orderedFallback" to false,
        )
        return resolved
    }
}

// 对齐冻结 9da4dc2 的 FontFamilyAliases 和 _fallbackChain；追加链不再次做 alias 映射。
internal class FrozenFontRequest(names: List<String>) {
    val primary = names.firstOrNull()?.let(::mappedFamily)
    val fallback = names.drop(1).map(::mappedFamily).toMutableList().apply {
        (if (primary == "builtin_hei") sansChain else defaultChain).forEach { family ->
            if (family != primary && family !in this) add(family)
        }
    }.toList()
    val sequence = listOfNotNull(primary) + fallback

    companion object {
        private val defaultChain = listOf("builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC")
        private val sansChain = listOf(
            "PingFang SC", "Heiti SC", "Noto Sans CJK SC", "Source Han Sans SC", "Microsoft YaHei", "builtin_hei",
        )
        private val aliases = buildMap {
            listOf(
                "宋体", "simsun", "songti", "st", "song", "serif", "思源宋体", "sourcehanserif", "sourcehanserifsc",
                "sourcehanserifcn", "sourcehanseriftc", "notoserifcjksc", "notoserifcjk", "dk-songti", "仿宋",
                "fangsong", "dk-fangsong", "stfangsong", "华文仿宋",
            ).forEach { put(it, "builtin_song") }
            listOf("楷体", "kaiti", "kt", "stkaiti", "kai").forEach { put(it, "builtin_kai") }
            listOf(
                "黑体", "simhei", "heiti", "sans-serif", "微软雅黑", "microsoftyahei", "yahei", "苹方", "pingfang",
                "pingfangsc", "思源黑体", "sourcehansans", "sourcehansanssc", "sourcehansanscn", "sourcehansanstc",
                "notosanscjksc", "notosanscjk",
            ).forEach { put(it, "builtin_hei") }
        }
        private val whitespace = Regex("\\s+|[\u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000\ufeff]+")

        private fun mappedFamily(name: String): String {
            val raw = name.trim { it.isWhitespace() || it == '\ufeff' }
            val lower = raw.lowercase(Locale.ROOT)
            return aliases[raw] ?: aliases[lower] ?: aliases[lower.replace(whitespace, "")] ?: name
        }
    }
}

private fun verifyFrozenFontRequests(): CaptureJson {
    val cases = listOf(
        listOf("serif") to listOf("builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"),
        listOf(" Source Han Serif SC ") to listOf("builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"),
        listOf("sans-serif") to listOf("builtin_hei", "PingFang SC", "Heiti SC", "Noto Sans CJK SC", "Source Han Sans SC", "Microsoft YaHei"),
        listOf("Noto Sans CJK SC") to listOf("builtin_hei", "PingFang SC", "Heiti SC", "Noto Sans CJK SC", "Source Han Sans SC", "Microsoft YaHei"),
        listOf("serif", "SongTi") to listOf("builtin_song", "builtin_song", "builtin_hei", "Noto Serif CJK SC", "Noto Sans CJK SC"),
        listOf("宋体黑", "sans-serif") to listOf("宋体黑", "builtin_hei", "builtin_song", "Noto Serif CJK SC", "Noto Sans CJK SC"),
    )
    cases.forEach { (declared, expected) ->
        check(FrozenFontRequest(declared).sequence == expected) { "冻结字体请求规则发生变化：$declared" }
    }
    return mapOf("status" to "passed", "caseCount" to cases.size, "baseline" to "9da4dc26870cc849df83b3e770aa829e7a96ba65")
}
