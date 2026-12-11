package dev.composeepub.demo.css

import dev.composeepub.demo.epub.EpubResourcePaths
import dev.composeepub.demo.epub.resolveEpubPath

/** 正式包按声明来源恢复实际条目；缺图保留原 URL，手造章节维持原有绝对地址合同。 */
internal fun cssImageUrl(raw: String, basePath: String?, resourcePaths: EpubResourcePaths?): String {
    val lower = raw.lowercase()
    if (lower.startsWith("data:") || lower.startsWith("http://") || lower.startsWith("https://")) return raw
    if (resourcePaths != null) return resourcePaths.resolve(basePath.orEmpty(), raw) ?: raw
    val base = basePath ?: return raw
    val resolved = resolveEpubPath(base, raw) ?: return raw
    // 旧资源入口还会解析 URL；重编码字面量，避免 %、#、? 改变文件名。
    return "/" + resolved.replace("%", "%25").replace("#", "%23").replace("?", "%3F")
}
