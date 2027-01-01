package dev.composeepub.demo.epub

import dev.composeepub.engine.EpubIssue
import dev.composeepub.engine.EpubReadability
import okio.FileMetadata
import okio.FileSystem
import okio.ForwardingFileSystem
import okio.IOException
import okio.Path

/** 只隔离坏条目，不改变书脊槽位和原始 CFI。 */
internal class CheckedArchive(delegate: FileSystem) : ForwardingFileSystem(delegate) {
    val checksums = mutableMapOf<String, Int>()
    private val issues = linkedMapOf<Pair<String, String>, EpubIssue>()
    fun snapshot() = issues.values.toList()
    fun damaged(path: String) = issues.keys.any { it.second == path && it.first.startsWith("E_ZIP_") }

    fun record(code: String, path: String, message: String, level: EpubReadability = EpubReadability.L2) {
        issues[code to path] = EpubIssue(code, path, message, level)
    }

    override fun metadataOrNull(path: Path): FileMetadata? = try {
        super.metadataOrNull(path)
    } catch (_: IOException) {
        record("E_ZIP_LOCAL_HEADER", path.toString().trimStart('/'), "局部头损坏，已跳过此条目")
        null
    }
}

private val crcTable = IntArray(256) { byte ->
    var value = byte
    repeat(8) { value = (value ushr 1) xor (if (value and 1 == 0) 0 else 0xedb88320.toInt()) }
    value
}

/** 直接填入最终数组，避免先把整章堆积到 Okio Buffer 再复制。 */
internal fun FileSystem.readCheckedEntry(entry: Path, size: Long, checkCancellation: () -> Unit): ByteArray {
    val archive = this as? CheckedArchive
    val path = entry.toString().trimStart('/')
    val expected = archive?.checksums?.get(path)
    var crc = -1
    val bytes = ByteArray(size.toInt())
    try {
        read(entry) {
            var offset = 0
            while (offset < bytes.size) {
                checkCancellation()
                val count = read(bytes, offset, minOf(8192, bytes.size - offset))
                if (count <= 0) throw IOException("条目截断")
                if (expected != null) for (i in offset until offset + count) {
                    crc = (crc ushr 8) xor crcTable[(crc xor bytes[i].toInt()) and 255]
                }
                offset += count
            }
            if (!exhausted()) throw IOException("条目大小与 ZIP 目录不一致")
        }
    } catch (error: IOException) {
        archive?.record("E_ZIP_ENTRY", path, "条目解压失败或大小异常")
        throw IOException("无法读取 EPUB 条目「$path」", error)
    }
    if (expected != null && crc.inv() != expected) {
        archive.record("E_ZIP_CRC", path, "校验失败，已隔离损坏条目")
        throw IOException("EPUB 条目 CRC 校验失败「$path」")
    }
    return bytes
}
