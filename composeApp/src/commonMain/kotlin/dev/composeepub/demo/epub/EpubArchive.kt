package dev.composeepub.demo.epub

import okio.FileMetadata
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.openZip

internal const val MAX_EPUB_METADATA_BYTES = 2L * 1024 * 1024
internal const val MAX_EPUB_CHAPTER_BYTES = 8L * 1024 * 1024
internal const val MAX_EPUB_RESOURCE_BYTES = 32L * 1024 * 1024
internal const val MAX_EPUB_FILE_BYTES = 512L * 1024 * 1024

internal fun openEpubArchive(file: Path): FileSystem {
    val system = FileSystem.SYSTEM
    val metadata = try {
        system.metadataOrNull(file)
    } catch (error: IOException) {
        throw IOException("无法访问 EPUB 文件「${file.name}」", error)
    }
    val size = metadata?.takeIf { it.isRegularFile }?.size
        ?: throw IOException("找不到可读取的 EPUB 文件「${file.name}」")
    if (size > MAX_EPUB_FILE_BYTES) throw IOException("EPUB 文件超过 512 MiB：${file.name}")
    return try {
        system.openZip(file)
    } catch (error: IOException) {
        throw IOException("无法打开 EPUB 压缩包「${file.name}」", error)
    }
}

internal fun FileSystem.readEpubEntry(path: String, limit: Long): ByteArray? {
    val (entry, metadata) = try {
        findEpubEntry(path)
    } catch (error: IOException) {
        throw IOException("无法读取 EPUB 条目信息「$path」", error)
    } ?: return null

    val size = metadata.size ?: throw IOException("无法确定 EPUB 条目大小「$path」")
    if (size !in 0..limit) throw IOException("EPUB 条目超过 ${limit / 1024} KiB：$path")
    return try {
        read(entry) {
            val bytes = readByteArray(size)
            bytes.takeIf { exhausted() }
        }
    } catch (error: IOException) {
        throw IOException("无法读取 EPUB 条目「$path」", error)
    } ?: throw IOException("EPUB 条目大小与 ZIP 目录不一致「$path」")
}

internal fun FileSystem.findEpubEntry(path: String): Pair<Path, FileMetadata>? {
    val exactPath = "/$path".toPath()
    val exact = metadataOrNull(exactPath)
    if (exact != null) return exact.takeIf { it.isRegularFile }?.let { exactPath to it }

    // 精确路径缺失时，沿匹配的目录查找唯一的完整路径。
    var candidates = listOf("/".toPath())
    for (segment in exactPath.segments) {
        candidates = candidates.flatMap { parent ->
            listOrNull(parent).orEmpty().filter { it.name.equals(segment, ignoreCase = true) }
        }
        if (candidates.isEmpty()) return null
    }
    val entry = candidates.singleOrNull() ?: return null
    return metadataOrNull(entry)?.takeIf { it.isRegularFile }?.let { entry to it }
}

internal fun FileSystem.readOptionalEpubEntry(path: String, limit: Long): ByteArray? = try {
    readEpubEntry(path, limit)
} catch (_: IOException) {
    null
}

internal fun ByteArray.decodeEpubText(): String {
    val first = getOrNull(0)?.toInt()?.and(0xff)
    val second = getOrNull(1)?.toInt()?.and(0xff)
    return when {
        first == 0xfe && second == 0xff -> decodeUtf16(2, bigEndian = true)
        first == 0xff && second == 0xfe -> decodeUtf16(2, bigEndian = false)
        first == 0 && second != null && second in 1..127 -> decodeUtf16(0, bigEndian = true)
        second == 0 && first != null && first in 1..127 -> decodeUtf16(0, bigEndian = false)
        else -> decodeToString().removePrefix("\uFEFF")
    }
}

private fun ByteArray.decodeUtf16(start: Int, bigEndian: Boolean): String {
    val bytes = this
    return buildString(bytes.size / 2) {
        for (index in start until bytes.lastIndex step 2) {
            val first = bytes[index].toInt() and 0xff
            val second = bytes[index + 1].toInt() and 0xff
            val codeUnit = if (bigEndian) (first shl 8) or second else (second shl 8) or first
            append(codeUnit.toChar())
        }
        if ((bytes.size - start) % 2 != 0) append('\uFFFD')
    }
}
