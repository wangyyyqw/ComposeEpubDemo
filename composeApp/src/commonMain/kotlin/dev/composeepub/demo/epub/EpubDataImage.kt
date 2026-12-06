package dev.composeepub.demo.epub

import androidx.compose.ui.unit.IntSize

/** 延续 UriData 的图像 MIME、base64 与百分号字节语义；分配载荷前执行调用方的上限。 */
internal fun decodeEpubDataImage(reference: String, maxBytes: Int): ByteArray? {
    return parseEpubDataImage(reference, maxBytes)?.decode()
}

/** 只由完整语法及单图大小验证器构造，允许先预留再解码而不重复扫描URI。 */
internal class ValidatedEpubDataImage private constructor(
    private val reference: String,
    private val payload: EpubDataImagePayload,
    val size: Int,
) {
    fun decode(): ByteArray = if (payload.base64) decodeBase64Data(reference, payload.start, size)
    else decodePercentData(reference, payload.start, size)

    /** 仅分配min(size, 256KiB)头部scratch；前置完整校验仍扫描URI，不消除CPU开销。 */
    fun readIntrinsicSize(checkCancellation: () -> Unit = {}): IntSize? {
        checkCancellation()
        val headerSize = minOf(size, EPUB_IMAGE_HEADER_BYTES)
        val header = if (payload.base64) decodeBase64Data(reference, payload.start, headerSize)
        else decodePercentData(reference, payload.start, headerSize)
        return readEpubImageSize(header, checkCancellation)
    }

    companion object {
        fun parse(reference: String, maxBytes: Int): ValidatedEpubDataImage? {
            require(maxBytes >= 0)
            val payload = epubDataImagePayload(reference) ?: return null
            val size = (if (payload.base64) base64DataSize(reference, payload.start, maxBytes)
            else percentDataSize(reference, payload.start, maxBytes)) ?: return null
            return ValidatedEpubDataImage(reference, payload, size)
        }
    }
}

internal fun parseEpubDataImage(reference: String, maxBytes: Int): ValidatedEpubDataImage? =
    ValidatedEpubDataImage.parse(reference, maxBytes)

private data class EpubDataImagePayload(val start: Int, val base64: Boolean)

private fun epubDataImagePayload(reference: String): EpubDataImagePayload? {
    if (!reference.startsWith("data:")) return null
    val comma = reference.indexOf(',', 5).takeIf { it >= 0 } ?: return null
    val typeEnd = reference.indexOf(';', 5).takeIf { it in 5 until comma } ?: comma
    if (!isImageMime(reference, typeEnd)) return null
    return dataEncoding(reference, typeEnd, comma)?.let { EpubDataImagePayload(comma + 1, it) }
}

private fun isImageMime(reference: String, end: Int): Boolean {
    if ((5 until end).count { reference[it] == '/' } != 1) return false
    val mime = DataImageMime()
    return visitEncodedAscii(reference, 5, end, mime::accept) && mime.complete
}

/** 流式验证头部 UTF-8 并匹配小写 MIME 前缀，不按不受限的头部长度分配数组。 */
private class DataImageMime {
    private var remaining = 0
    private var minimum = 0
    private var codePoint = 0
    private var matched = 0
    val complete: Boolean get() = remaining == 0 && matched == 6

    fun accept(byte: Int): Boolean {
        if (remaining > 0) {
            if (byte !in 0x80..0xbf) return false
            codePoint = (codePoint shl 6) or (byte and 63)
            return --remaining > 0 || acceptCodePoint()
        }
        when (byte) {
            in 0..127 -> { codePoint = byte; minimum = 0; return acceptCodePoint() }
            in 0xc2..0xdf -> { remaining = 1; minimum = 0x80 }
            in 0xe0..0xef -> { remaining = 2; minimum = 0x800 }
            in 0xf0..0xf4 -> { remaining = 3; minimum = 0x10000 }
            else -> return false
        }
        codePoint = byte and (0x7f ushr (remaining + 1))
        return true
    }

    private fun acceptCodePoint(): Boolean {
        if (codePoint < minimum || codePoint in 0xd800..0xdfff || codePoint > 0x10ffff) return false
        if (matched == 6) return true
        if (codePoint > 0xffff || codePoint.toChar().lowercaseChar() != "image/"[matched]) return false
        matched++
        return true
    }
}

/** 普通参数只要求存在等号；无等号的末参数必须恰为小写 base64。 */
private fun dataEncoding(reference: String, start: Int, end: Int): Boolean? {
    var separator = start
    while (separator < end) {
        val next = reference.indexOf(';', separator + 1).takeIf { it in 0 until end } ?: end
        val equals = reference.indexOf('=', separator + 1)
        if (equals !in separator + 1 until next) {
            return if (next == end && reference.regionMatches(separator + 1, "base64", 0, 6) && next == separator + 7) true else null
        }
        separator = next
    }
    return false
}

private fun decodeBase64Data(reference: String, start: Int, size: Int): ByteArray {
    val result = ByteArray(size)
    if (size == 0) return result
    var bits = 0
    var count = 0
    var index = 0
    visitEncodedAscii(reference, start, reference.length) { byte ->
        val digit = base64Digit(byte)
        if (digit >= 0) {
            bits = (bits shl 6) or digit
            count += 6
            if (count >= 8) {
                count -= 8
                result[index++] = (bits ushr count).toByte()
                bits = bits and ((1 shl count) - 1)
                if (index == size) return@visitEncodedAscii false
            }
        }
        true
    }
    return result
}

private fun base64DataSize(reference: String, start: Int, maxBytes: Int): Int? {
    var digits = 0
    var padding = 0
    var last = 0
    val valid = visitEncodedAscii(reference, start, reference.length) { byte ->
        val digit = base64Digit(byte)
        if (byte == '='.code) ++padding <= 2
        else if (digit < 0 || padding != 0) false
        else {
            digits++
            last = digit
            digits.toLong() * 6 / 8 <= maxBytes
        }
    }
    if (!valid || digits % 4 == 1) return null
    if (padding > 0 && (digits.toLong() + padding) % 4 != 0L) return null
    if (digits % 4 == 2 && (last and 15) != 0 || digits % 4 == 3 && (last and 3) != 0) return null
    return (digits.toLong() * 6 / 8).toInt()
}

private fun base64Digit(byte: Int): Int = when (byte) {
    in 'A'.code..'Z'.code -> byte - 'A'.code
    in 'a'.code..'z'.code -> byte - 'a'.code + 26
    in '0'.code..'9'.code -> byte - '0'.code + 52
    '+'.code, '-'.code -> 62
    '/'.code, '_'.code -> 63
    else -> -1
}

private fun percentDataSize(reference: String, start: Int, maxBytes: Int): Int? {
    var size = 0
    if (!visitDataBytes(reference, start) { if (size == maxBytes) false else { size++; true } }) return null
    return size
}

private fun decodePercentData(reference: String, start: Int, size: Int): ByteArray {
    val result = ByteArray(size)
    if (size == 0) return result
    var index = 0
    visitDataBytes(reference, start) {
        result[index++] = it.toByte()
        index < size
    }
    return result
}

private inline fun visitEncodedAscii(reference: String, start: Int, end: Int, consume: (Int) -> Boolean): Boolean {
    var index = start
    while (index < end) {
        val char = reference[index++].code
        val byte = if (char == '%'.code) {
            val decoded = percentByte(reference, index, end)
            index += 2
            decoded
        } else char
        if (char > 127 || byte < 0 || !consume(byte)) return false
    }
    return true
}

/** UriData 会保留坏百分号本身，并将非 ASCII 字面字符按 UTF-8 转为字节。 */
private inline fun visitDataBytes(reference: String, start: Int, consume: (Int) -> Boolean): Boolean {
    var index = start
    while (index < reference.length) {
        var char = reference[index++].code
        val escaped = if (char == '%'.code) percentByte(reference, index, reference.length) else -1
        if (escaped >= 0) {
            index += 2
            if (!consume(escaped)) return false
        } else if (char < 128) {
            if (!consume(char)) return false
        } else {
            if (char in 0xd800..0xdbff && index < reference.length && reference[index].code in 0xdc00..0xdfff) {
                char = 0x10000 + ((char - 0xd800) shl 10) + reference[index++].code - 0xdc00
            }
            if (!visitUtf8Bytes(char, consume)) return false
        }
    }
    return true
}

private inline fun visitUtf8Bytes(char: Int, consume: (Int) -> Boolean): Boolean {
    if (char > 0xffff && !consume(0xf0 or (char ushr 18))) return false
    if (char > 0x7ff && !consume(if (char > 0xffff) 0x80 or ((char ushr 12) and 63) else 0xe0 or (char ushr 12))) return false
    if (!consume(if (char > 0x7ff) 0x80 or ((char ushr 6) and 63) else 0xc0 or (char ushr 6))) return false
    return consume(0x80 or (char and 63))
}

private fun percentByte(reference: String, start: Int, end: Int): Int {
    if (start + 1 >= end) return -1
    val high = hexDigit(reference[start])
    val low = hexDigit(reference[start + 1])
    if (high < 0 || low < 0) return -1
    return high * 16 + low
}

private fun hexDigit(char: Char): Int = when (char) {
    in '0'..'9' -> char - '0'
    in 'a'..'f' -> char - 'a' + 10
    in 'A'..'F' -> char - 'A' + 10
    else -> -1
}
