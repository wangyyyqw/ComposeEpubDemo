package dev.composeepub.demo.epub

private const val TRUETYPE = "font/ttf"
private const val OPENTYPE = "font/otf"
private const val COLLECTION = "font/collection"
private const val WOFF = "font/woff"
private const val WOFF2 = "font/woff2"

internal fun manifestFontMediaType(declaredType: String, path: String): String? = when (declaredType) {
    TRUETYPE, "application/font-ttf", "application/x-font-ttf", "application/x-font-truetype", "application/x-truetype-font" -> TRUETYPE
    OPENTYPE, "application/font-otf", "application/x-font-otf", "application/x-font-opentype", "application/vnd.ms-opentype" -> OPENTYPE
    COLLECTION, "application/x-font-ttc" -> COLLECTION
    WOFF, "application/font-woff", "application/x-font-woff" -> WOFF
    WOFF2, "application/font-woff2", "application/x-font-woff2" -> WOFF2
    "application/font-sfnt", "font/sfnt" -> fontTypeFromExtension(path) ?: "application/font-sfnt"
    "", "application/octet-stream" -> fontTypeFromExtension(path)
    else -> null
}

private fun fontTypeFromExtension(path: String): String? = when (path.substringAfterLast('.').lowercase()) {
    "ttf" -> TRUETYPE
    "otf" -> OPENTYPE
    "ttc", "otc" -> COLLECTION
    "woff" -> WOFF
    "woff2" -> WOFF2
    else -> null
}

// 预检文件头和可访问的表边界，字形与压缩表由平台字体解析器校验。
internal fun ByteArray.detectEpubFontMediaType(): String? {
    if (size < 12) return null
    return when (uint32(0)) {
        0x00010000L, 0x74727565L -> TRUETYPE.takeIf { hasSfntDirectory(0) }
        0x4f54544fL -> OPENTYPE.takeIf { hasSfntDirectory(0) }
        0x74746366L -> COLLECTION.takeIf { hasCollectionDirectory() }
        0x774f4646L -> WOFF.takeIf { hasWoffDirectory() }
        0x774f4632L -> WOFF2.takeIf { hasWoffHeader(48) && uint32(20) in 1L until (size - 48).toLong() }
        else -> null
    }
}

private fun ByteArray.hasSfntDirectory(start: Int): Boolean {
    val tables = uint16(start + 4)
    val directoryEnd = start + 12 + 16 * tables
    if (tables == 0 || directoryEnd > size) return false
    for (record in start + 12 until directoryEnd step 16) {
        val offset = uint32(record + 8)
        val length = uint32(record + 12)
        if (offset + length > size || (start == 0 && length != 0L && offset < directoryEnd)) return false
    }
    return true
}

private fun ByteArray.hasCollectionDirectory(): Boolean {
    val version = uint32(4)
    if (version != 0x00010000L && version != 0x00020000L) return false
    val count = uint32(8)
    if (count !in 1..((size - 12) / 4).toLong()) return false
    val directoryEnd = 12 + count.toInt() * 4
    for (record in 12 until directoryEnd step 4) {
        if (uint32(record) !in directoryEnd.toLong()..(size - 12).toLong()) return false
    }
    return hasSfntDirectory(uint32(12).toInt())
}

private fun ByteArray.hasWoffHeader(headerSize: Int): Boolean =
    size > headerSize && uint32(8) == size.toLong() && uint16(12) > 0 && uint16(14) == 0

private fun ByteArray.hasWoffDirectory(): Boolean {
    if (!hasWoffHeader(44)) return false
    val directoryEnd = 44 + 20 * uint16(12)
    if (directoryEnd > size) return false
    for (record in 44 until directoryEnd step 20) {
        val offset = uint32(record + 4)
        val length = uint32(record + 8)
        if (offset < directoryEnd || offset + length > size || length > uint32(record + 12)) return false
    }
    return true
}

private fun ByteArray.uint16(index: Int): Int =
    ((this[index].toInt() and 0xff) shl 8) or (this[index + 1].toInt() and 0xff)

private fun ByteArray.uint32(index: Int): Long =
    (uint16(index).toLong() shl 16) or uint16(index + 2).toLong()
