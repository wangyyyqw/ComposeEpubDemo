package dev.composeepub.demo.epub

import androidx.compose.ui.unit.IntSize

/** 准备期事实；空存在性表示目录查询失败，空可读性表示未读取头，均不等同于缺条目。 */
internal data class EpubImageMetadata(
    val sourceKey: String,
    val entryExists: Boolean?,
    val headerReadable: Boolean?,
    val intrinsicSize: IntSize?,
    /** ZIP 目录中的实际未压缩大小；null 表示未知，不等同于缺失或空条目。 */
    val uncompressedBytes: Long? = null,
) {
    /** 冻结候选直接读 ZIP 键，只移除归档允许的前导斜线和反斜线，不重新解析章目录。 */
    fun matchesArchiveKey(key: String): Boolean = sourceKey == key.replace('\\', '/').trimStart('/')
}

internal const val EPUB_IMAGE_HEADER_BYTES = 256 * 1024

/**
 * 保留冻结 PNG/JPEG/GIF/BMP/WebP 头语义，独立 SVG 仅解析根元素尺寸。
 * ZIP 入口和此扫描均至多消费 256KiB；JPEG 每轮检查调用期取消且至少前进一个字节。
 */
internal fun readEpubImageSize(bytes: ByteArray, checkCancellation: () -> Unit = {}): IntSize? {
    checkCancellation()
    val end = minOf(bytes.size, EPUB_IMAGE_HEADER_BYTES)
    if (end < 8) return null
    fun byte(index: Int) = bytes[index].toInt() and 255
    fun uint16(index: Int, little: Boolean = false): Int =
        if (little) byte(index) or (byte(index + 1) shl 8) else (byte(index) shl 8) or byte(index + 1)
    fun uint32(index: Int, little: Boolean = false): Long = if (little) {
        uint16(index, true).toLong() or (uint16(index + 2, true).toLong() shl 16)
    } else {
        (uint16(index).toLong() shl 16) or uint16(index + 2).toLong()
    }
    fun size(width: Long, height: Long): IntSize? =
        if (width in 1..Int.MAX_VALUE.toLong() && height in 1..Int.MAX_VALUE.toLong()) IntSize(width.toInt(), height.toInt()) else null
    if (byte(0) == 0x89 && byte(1) == 0x50 && byte(2) == 0x4e) {
        return if (end >= 24) size(uint32(16), uint32(20)) else null
    }
    if (byte(0) == 0xff && byte(1) == 0xd8) return readJpegSize(bytes, end, checkCancellation)
    val offsets = when {
        byte(0) == 0x47 && byte(1) == 0x49 && byte(2) == 0x46 -> 6 to 8
        byte(0) == 0x42 && byte(1) == 0x4d -> 18 to 22
        else -> null
    }
    if (offsets != null) return if (end >= offsets.second + 2) size(uint16(offsets.first, true).toLong(), uint16(offsets.second, true).toLong()) else null
    if (end < 30 || bytes.decodeToString(0, 4) != "RIFF" || bytes.decodeToString(8, 12) != "WEBP") return readSvgHeader(bytes)?.size
    return when (bytes.decodeToString(12, 16)) {
        "VP8X" -> size((uint32(24, true) and 0xffffff) + 1, (uint16(27, true).toLong() or (byte(29).toLong() shl 16)) + 1)
        "VP8 " -> if (byte(23) == 0x9d && byte(24) == 1 && byte(25) == 0x2a) size((uint16(26, true) and 0x3fff).toLong(), (uint16(28, true) and 0x3fff).toLong()) else null
        "VP8L" -> if (byte(20) == 0x2f) uint32(21, true).let { size((it and 0x3fff) + 1, ((it shr 14) and 0x3fff) + 1) } else null
        else -> null
    }
}

private fun readJpegSize(bytes: ByteArray, end: Int, checkCancellation: () -> Unit): IntSize? {
    fun byte(index: Int) = bytes[index].toInt() and 255
    fun uint16(index: Int) = (byte(index) shl 8) or byte(index + 1)
    var offset = 2
    while (offset + 9 < end) {
        checkCancellation()
        if (byte(offset) != 0xff) { offset++; continue }
        val marker = byte(offset + 1)
        if (marker == 0xd8 || marker in 0xd0..0xd9) { offset += 2; continue }
        if (marker in 0xc0..0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc) {
            val width = uint16(offset + 7)
            val height = uint16(offset + 5)
            return if (width > 0 && height > 0) IntSize(width, height) else null
        }
        offset += 2 + uint16(offset + 2)
    }
    checkCancellation()
    return null
}
