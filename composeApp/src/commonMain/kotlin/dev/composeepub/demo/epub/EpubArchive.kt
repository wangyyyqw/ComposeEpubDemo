package dev.composeepub.demo.epub

import okio.FileHandle
import okio.FileMetadata
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.Path.Companion.toPath
import okio.SYSTEM
import okio.buffer
import okio.openZip
import okio.use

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

/** 仅读取 ZIP 目录名称；失败时沿用现有目录扫描，不改变 Okio 的归档打开能力。 */
internal fun readEpubArchiveEntryNames(file: Path): List<String> = try {
    FileSystem.SYSTEM.openReadOnly(file).use { handle ->
        readZipCentralDirectoryNames(handle)
    }
} catch (_: IOException) {
    emptyList()
}

private const val ZIP_EOCD_SIGNATURE = 0x06054b50L
private const val ZIP64_LOCATOR_SIGNATURE = 0x07064b50L
private const val ZIP64_EOCD_SIGNATURE = 0x06064b50L
private const val ZIP_CENTRAL_SIGNATURE = 0x02014b50L
private const val ZIP_EOCD_FIXED_BYTES = 22
private const val ZIP_MAX_COMMENT_BYTES = 0xffff

private fun readZipCentralDirectoryNames(handle: FileHandle): List<String> {
    val fileSize = handle.size()
    if (fileSize < ZIP_EOCD_FIXED_BYTES) return emptyList()

    // 最多探测 22 + 65535 字节的尾部；用注释长度排除注释中的同名签名。
    val tailSize = minOf(fileSize, (ZIP_EOCD_FIXED_BYTES + ZIP_MAX_COMMENT_BYTES).toLong())
    val tailOffset = fileSize - tailSize
    val tail = handle.source(tailOffset).buffer().use { source ->
        source.readByteArray(tailSize)
    }
    val eocdIndex = tail.indexOfZipEocd()
    if (eocdIndex < 0) return emptyList()
    val eocdOffset = tailOffset + eocdIndex
    val diskNumber = tail.readZipU16(eocdIndex + 4)
    val centralDisk = tail.readZipU16(eocdIndex + 6)
    val entriesOnDisk = tail.readZipU16(eocdIndex + 8)
    val entries16 = tail.readZipU16(eocdIndex + 10)
    val centralSize32 = tail.readZipU32(eocdIndex + 12)
    val centralOffset32 = tail.readZipU32(eocdIndex + 16)
    if (diskNumber != 0 || centralDisk != 0 || entriesOnDisk != entries16) return emptyList()

    // ZIP64 定位器也可出现在普通 EOCD 字段尚未溢出的合法归档中。
    val (entryCount, centralSize, centralOffset) = readZip64Directory(handle, eocdOffset)
        ?: Triple(entries16.toLong(), centralSize32, centralOffset32)
    if (entryCount == 0L) return emptyList()
    if (entryCount > Int.MAX_VALUE || entryCount > centralSize / 46L) return emptyList()
    if (centralOffset < 0L || centralSize < 0L || centralOffset > eocdOffset || centralSize > eocdOffset - centralOffset) {
        return emptyList()
    }
    return readZipEntryNames(handle, entryCount.toInt(), centralOffset, centralSize)
}

private fun readZipEntryNames(handle: FileHandle, entryCount: Int, offset: Long, size: Long): List<String> {
    val names = ArrayList<String>(entryCount)
    var remaining = size
    handle.source(offset).buffer().use { source ->
        repeat(entryCount) {
            if (remaining < 46L || source.readIntLe().toLong() != ZIP_CENTRAL_SIGNATURE) {
                throw IOException("EPUB ZIP 中央目录签名无效")
            }
            source.skip(24L) // 版本、标志、压缩方式、时间、CRC 与压缩前后大小。
            val nameLength = source.readShortLe().toInt() and 0xffff
            val extraLength = source.readShortLe().toInt() and 0xffff
            val commentLength = source.readShortLe().toInt() and 0xffff
            source.skip(12L) // 分卷、属性与局部头偏移；不读取局部头或压缩正文。
            val entrySize = 46L + nameLength + extraLength + commentLength
            if (entrySize > remaining) throw IOException("EPUB ZIP 中央目录条目截断")
            val rawName = source.readUtf8(nameLength.toLong())
            source.skip((extraLength + commentLength).toLong())
            remaining -= entrySize
            // 与 Okio ZIP 文件系统使用相同路径规则，且不把目录当作 OPF。
            if (!rawName.endsWith('/')) {
                val name = "/".toPath().resolve(rawName).toString().removePrefix("/")
                if (name.isNotEmpty()) names.add(name)
            }
        }
    }
    return names
}

private fun readZip64Directory(handle: FileHandle, eocdOffset: Long): Triple<Long, Long, Long>? {
    val locatorOffset = eocdOffset - 20L
    if (locatorOffset < 0L) return null
    val locator = readZipBytes(handle, locatorOffset, 20L)
    if (locator.readZipU32(0) != ZIP64_LOCATOR_SIGNATURE) return null
    if (locator.readZipU32(4) != 0L || locator.readZipU32(16) != 1L) throw IOException("不支持跨卷 EPUB ZIP64")
    val recordOffset = locator.readZipU64(8)
    val record = readZipBytes(handle, recordOffset, 56L)
    if (record.readZipU32(0) != ZIP64_EOCD_SIGNATURE || record.readZipU64(4) < 44L) {
        throw IOException("EPUB ZIP64 目录记录无效")
    }
    if (record.readZipU32(16) != 0L || record.readZipU32(20) != 0L || record.readZipU64(24) != record.readZipU64(32)) {
        throw IOException("不支持跨卷 EPUB ZIP")
    }
    return Triple(record.readZipU64(32), record.readZipU64(40), record.readZipU64(48))
}

private fun readZipBytes(handle: FileHandle, offset: Long, size: Long): ByteArray {
    if (offset < 0L || size < 0L) throw IOException("EPUB ZIP 偏移无效")
    return handle.source(offset).buffer().use { it.readByteArray(size) }
}

private fun ByteArray.indexOfZipEocd(): Int {
    for (index in size - ZIP_EOCD_FIXED_BYTES downTo 0) {
        if (readZipU32(index) == ZIP_EOCD_SIGNATURE) {
            val commentLength = readZipU16(index + 20)
            if (index + ZIP_EOCD_FIXED_BYTES + commentLength == size) return index
        }
    }
    return -1
}

private fun ByteArray.readZipU16(index: Int): Int {
    if (index < 0 || index + 2 > size) throw IOException("EPUB ZIP 目录记录截断")
    return (this[index].toInt() and 0xff) or ((this[index + 1].toInt() and 0xff) shl 8)
}

private fun ByteArray.readZipU32(index: Int): Long {
    if (index < 0 || index + 4 > size) throw IOException("EPUB ZIP 目录记录截断")
    return (this[index].toLong() and 0xff) or
        ((this[index + 1].toLong() and 0xff) shl 8) or
        ((this[index + 2].toLong() and 0xff) shl 16) or
        ((this[index + 3].toLong() and 0xff) shl 24)
}

private fun ByteArray.readZipU64(index: Int): Long {
    if (index < 0 || index + 8 > size) throw IOException("EPUB ZIP64 目录记录截断")
    var value = 0L
    for (offset in 0 until 8) {
        val byte = this[index + offset].toLong() and 0xff
        if (offset == 7 && byte > 0x7f) throw IOException("EPUB ZIP64 偏移超出支持范围")
        value = value or (byte shl (offset * 8))
    }
    return value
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

/** 脚注候选读取按实际 ZIP 键读取，并区分完整载荷失败与大小／准入拒绝。 */
internal sealed interface EpubExactEntryRead {
    data object Unreadable : EpubExactEntryRead
    data object Rejected : EpubExactEntryRead
    data class Bytes(val value: ByteArray) : EpubExactEntryRead
}

internal fun FileSystem.readExactEpubEntry(path: String, limit: Long): EpubExactEntryRead {
    val exactPath = "/$path".toPath()
    val metadata = try {
        metadataOrNull(exactPath)
    } catch (_: IOException) {
        return EpubExactEntryRead.Rejected
    } ?: return EpubExactEntryRead.Unreadable
    if (!metadata.isRegularFile) return EpubExactEntryRead.Unreadable
    val size = metadata.size ?: return EpubExactEntryRead.Rejected
    if (size !in 0..limit) return EpubExactEntryRead.Rejected
    return try {
        source(exactPath).buffer().use { source ->
            val bytes = source.readByteArray(size)
            if (!source.exhausted()) EpubExactEntryRead.Unreadable else EpubExactEntryRead.Bytes(bytes)
        }
    } catch (_: IOException) {
        EpubExactEntryRead.Unreadable
    }
}

internal fun FileSystem.findEpubEntry(path: String): Pair<Path, FileMetadata>? = findEpubEntry(path, recoverFileName = true)

internal fun FileSystem.findEpubEntry(path: String, recoverFileName: Boolean): Pair<Path, FileMetadata>? {
    val exactPath = "/$path".toPath()
    val exact = metadataOrNull(exactPath)
    if (exact != null) return exact.takeIf { it.isRegularFile }?.let { exactPath to it }

    // 精确路径缺失时，沿匹配的目录查找唯一的完整路径。
    var candidates = listOf("/".toPath())
    for (segment in exactPath.segments) {
        candidates = candidates.flatMap { parent ->
            listOrNull(parent).orEmpty().filter { it.name.equals(segment, ignoreCase = true) }
        }
        if (candidates.isEmpty()) break
    }
    if (candidates.size > 1) return null
    candidates.singleOrNull()?.let { entry ->
        metadataOrNull(entry)?.takeIf { it.isRegularFile }?.let { return entry to it }
    }
    if (!recoverFileName) return null

    // 路径和大小写均未命中时恢复错误目录引用；同名多资源保持未解析。
    val matches = listRecursively("/".toPath()).filter { it.name == exactPath.name }
        .mapNotNull { entry -> metadataOrNull(entry)?.takeIf { it.isRegularFile }?.let { entry to it } }
        .take(2).toList()
    return matches.singleOrNull()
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
        first == 0xef && second == 0xbb && getOrNull(2)?.toInt()?.and(0xff) == 0xbf -> decodeToString(startIndex = 3)
        looksLikeUtf16(bigEndian = false) -> decodeUtf16(0, bigEndian = false)
        looksLikeUtf16(bigEndian = true) -> decodeUtf16(0, bigEndian = true)
        else -> decodeToString()
    }
}

// 与冻结引擎共用的探测规则一致，允许无 BOM 的文本以非 ASCII 选择器开头。
private fun ByteArray.looksLikeUtf16(bigEndian: Boolean): Boolean {
    val count = minOf(size, 64)
    if (count < 4) return false
    val start = if (bigEndian) 0 else 1
    var zeros = 0
    for (index in start until count step 2) if (this[index] == 0.toByte()) zeros++
    return zeros >= count / 4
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
        // 冻结引擎忽略不完整的末尾单字节，原有 UTF-16 码元和代理对保持不变。
    }
}
