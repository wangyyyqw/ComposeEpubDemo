package dev.composeepub.demo.epub

/** 与冻结 OPF 解析器一致：未知扩展名或带 query／fragment 的后缀保持为空。 */
internal fun inferEpubManifestMediaType(href: String): String {
    val dot = href.lastIndexOf('.')
    if (dot < 0 || dot + 1 == href.length) return ""
    return when (href.substring(dot + 1).lowercase()) {
        "xhtml", "html", "htm" -> "application/xhtml+xml"
        "css" -> "text/css"
        "ncx" -> "application/x-dtbncx+xml"
        "opf" -> "application/oebps-package+xml"
        "js" -> "text/javascript"
        "otf" -> "application/vnd.ms-opentype"
        "ttf" -> "application/font-sfnt"
        "woff" -> "application/font-woff"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "svg" -> "image/svg+xml"
        "webp" -> "image/webp"
        else -> ""
    }
}
