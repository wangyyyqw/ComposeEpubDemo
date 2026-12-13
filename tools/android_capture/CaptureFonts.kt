package dev.composeepub.demo.capture

import android.content.Context
import android.os.Build
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import dev.composeepub.demo.css.StyledChapter
import dev.composeepub.demo.epub.EpubFont
import dev.composeepub.demo.layout.composeFamily
import dev.composeepub.demo.ui.ApplicationFontAsset
import dev.composeepub.demo.ui.ApplicationFontSupply
import dev.composeepub.demo.ui.BookFonts
import dev.composeepub.demo.ui.FrozenFontRequest
import dev.composeepub.demo.ui.androidReaderFontPlatform
import java.io.File

internal data class CaptureFace(val family: String, val weight: FontWeight, val file: File)

internal class CaptureFonts(directory: File, context: Context, resolver: FontFamily.Resolver) {
    val requests = linkedMapOf<List<String>, CaptureJson>()
    private val faces = listOf("builtin_song" to "SourceHanSerifSC", "builtin_hei" to "SourceHanSansSC")
        .flatMap { (family, stem) ->
            listOf(FontWeight.Normal to "Regular", FontWeight.Bold to "Bold").map { (weight, face) ->
                CaptureFace(family, weight, File(directory, "$stem-$face.otf"))
            }
        }
    // M0 注入四份原输入；不使用正式包的 MoyuSerif 两字体配置。
    private val supply = ApplicationFontSupply(faces.map {
        ApplicationFontAsset(it.file.name, it.family, it.weight.weight, FontStyle.Normal, it.file.length(), it.file.sha256())
    }) { path -> faces.firstOrNull { it.file.name == path }?.file?.readBytes() }
    private val production = androidReaderFontPlatform(context, useBundledFonts = true).let { platform ->
        BookFonts(supply, platform.buildChain) { platform.load(it, resolver) }
    }
    private val native = if (Build.VERSION.SDK_INT >= 29) NativeCaptureFonts(faces) else null
    val defaultFallback = effectiveChain(listOf("serif"))
    val sansFallback = effectiveChain(listOf("sans-serif"))
    val records = faces.map { face ->
        mapOf("family" to face.family, "weight" to face.weight.weight, "file" to face.file.name, "sha256" to face.file.sha256())
    }

    fun <T> withChapter(chapter: StyledChapter, readFont: (String) -> EpubFont?, block: ((List<String>) -> FontFamily) -> T): T {
        val lease = production.chapterLease(chapter, readFont)
        return try { block { names -> resolve(lease, names) } } finally { lease.close() }
    }

    private fun resolve(lease: BookFonts.ChapterLease, names: List<String>): FontFamily {
        val family = lease.resolve(names)
        val request = lease.resolutions.first { it.declared.map(String::lowercase) == names.map(String::lowercase) }
        requests[names.toList()] = mapOf(
            "declared" to names, "requested" to request.requested, "loadedFamilies" to request.loaded,
            "unresolved" to request.unresolved, "unattempted" to request.unattempted,
            "mode" to "production-application-supply", "supply" to "m0-four-sourcehan-files",
            "glyphVerdict" to "unsupported",
        )
        return family ?: names.composeFamily()
    }

    fun close() = production.close()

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
        FrozenFontRequest(names).sequence.filter { name -> faces.any { it.family == name } } + "platform"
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
