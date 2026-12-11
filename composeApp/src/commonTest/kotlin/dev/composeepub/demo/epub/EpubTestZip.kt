package dev.composeepub.demo.epub

import kotlin.random.Random
import okio.Buffer
import okio.FileSystem
import okio.GzipSink
import okio.SYSTEM

internal fun withEpubBook(
    entries: Map<String, ByteArray>,
    corruptDeflate: String? = null,
    test: (EpubBook) -> Unit,
) {
    val system = FileSystem.SYSTEM
    val file = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "compose-epub-${Random.nextLong()}.epub"
    val zip = createZip(entries, corruptDeflate)
    system.write(file, mustCreate = true) { writeAll(zip) }
    try {
        val book = EpubBook.open(file)
        try {
            test(book)
        } finally {
            book.close()
        }
    } finally {
        system.delete(file)
    }
}

internal fun withEpubArchiveFile(
    entries: Map<String, ByteArray>,
    test: (okio.Path) -> Unit,
) {
    val system = FileSystem.SYSTEM
    val file = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "compose-epub-${Random.nextLong()}.epub"
    system.write(file, mustCreate = true) { writeAll(createZip(entries, corruptDeflate = null)) }
    try {
        test(file)
    } finally {
        system.delete(file)
    }
}

private fun createZip(entries: Map<String, ByteArray>, corruptDeflate: String?): Buffer {
    val zip = Buffer()
    val directory = Buffer()
    for ((path, bytes) in entries) {
        val name = path.encodeToByteArray()
        val payload = zipPayload(bytes, stored = path == "mimetype")
        // 模拟 ZIP 目录和局部头正常、解压时才发现内容损坏的条目。
        if (path == corruptDeflate) payload.data[0] = 0b111
        val offset = zip.size.toInt()
        zip.writeIntLe(0x04034b50).writeRecord(payload, bytes.size, name.size).write(name).write(payload.data)
        directory.writeIntLe(0x02014b50).writeShortLe(20).writeRecord(payload, bytes.size, name.size)
            .writeShortLe(0).writeShortLe(0).writeShortLe(0).writeIntLe(0).writeIntLe(offset).write(name)
    }
    val offset = zip.size.toInt()
    val size = directory.size.toInt()
    zip.writeAll(directory)
    return zip.writeIntLe(0x06054b50).writeShortLe(0).writeShortLe(0)
        .writeShortLe(entries.size).writeShortLe(entries.size).writeIntLe(size).writeIntLe(offset).writeShortLe(0)
}

private class ZipPayload(val data: ByteArray, val crc: Int, val method: Int)

private fun zipPayload(bytes: ByteArray, stored: Boolean): ZipPayload {
    val gzip = Buffer()
    val sink = GzipSink(gzip)
    sink.write(Buffer().write(bytes), bytes.size.toLong())
    sink.close()
    // Gzip 的头尾包裹原始 DEFLATE 流，尾部同时提供 ZIP 所需的 CRC-32。
    gzip.skip(10)
    val compressed = gzip.readByteArray(gzip.size - 8)
    val crc = gzip.readIntLe()
    return if (stored) ZipPayload(bytes, crc, 0) else ZipPayload(compressed, crc, 8)
}

private fun Buffer.writeRecord(payload: ZipPayload, uncompressedSize: Int, nameSize: Int): Buffer =
    writeShortLe(20).writeShortLe(0x0800).writeShortLe(payload.method)
        .writeShortLe(0).writeShortLe(0x0021).writeIntLe(payload.crc)
        .writeIntLe(payload.data.size).writeIntLe(uncompressedSize).writeShortLe(nameSize).writeShortLe(0)
