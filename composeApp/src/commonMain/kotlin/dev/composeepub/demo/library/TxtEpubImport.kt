package dev.composeepub.demo.library

import dev.composeepub.demo.epub.MAX_EPUB_FILE_BYTES
import kotlin.random.Random
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okio.Buffer
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM
import okio.ByteString.Companion.toByteString

internal const val MAX_TXT_IMPORT_BYTES = 32L * 1024 * 1024
private const val MAX_TXT_LINES = 250_000
// 与引擎内部的 MAX_EPUB_METADATA_BYTES 保持一致，OPF、导航文档分别计量。
private const val MAX_TXT_METADATA_BYTES = 2L * 1024 * 1024
private const val TXT_FIXED_ZIP_ENTRIES = 5 // mimetype、容器、目录、样式、OPF

internal data class ConvertedTxtEpub(val path: Path, val sourceDigest: String)

internal data class TxtChapterPreview(val titles: List<String>, val sourceDigest: String) {
    val chapterCount: Int get() = titles.size
}

internal data class TxtChapter(
    val title: String,
    val paragraphs: List<String>,
    val heading: String? = null,
)

internal class TxtImportException(message: String) : IOException(message)

private data class ParsedTxt(val digest: String, val chapters: List<TxtChapter>)

internal object TxtTextDecoder {
    fun decode(bytes: ByteArray): String {
        if (bytes.isEmpty()) throw TxtImportException("TXT 文件为空。")
        val decoded = when {
            bytes.startsWith(0xff, 0xfe, 0x00, 0x00) || bytes.startsWith(0x00, 0x00, 0xfe, 0xff) ->
                throw TxtImportException("TXT 解码失败：不支持 UTF-32，请另存为 UTF-8 或 UTF-16。")
            bytes.startsWith(0xef, 0xbb, 0xbf) -> decodeUtf8(bytes, 3)
            bytes.startsWith(0xff, 0xfe) -> decodeUtf16(bytes, 2, littleEndian = true)
            bytes.startsWith(0xfe, 0xff) -> decodeUtf16(bytes, 2, littleEndian = false)
            else -> decodeUtf8(bytes, 0)
        }.removePrefix("\uFEFF")
        if ('\u0000' in decoded) throw TxtImportException("TXT 解码失败：内容含无法可靠解释的空字符。")
        if (decoded.isBlank()) throw TxtImportException("TXT 文件没有正文。")
        return decoded
    }

    private fun decodeUtf8(bytes: ByteArray, start: Int): String = try {
        bytes.decodeToString(start, bytes.size, throwOnInvalidSequence = true)
    } catch (_: Exception) {
        throw TxtImportException("TXT 解码失败：仅支持有效的 UTF-8 或带 BOM 的 UTF-16LE/BE；未导入乱码内容。")
    }

    private fun decodeUtf16(bytes: ByteArray, start: Int, littleEndian: Boolean): String {
        if ((bytes.size - start) % 2 != 0) throw TxtImportException("TXT 解码失败：UTF-16 字节数不完整。")
        val chars = CharArray((bytes.size - start) / 2)
        var output = 0
        var offset = start
        while (offset < bytes.size) {
            val first = bytes[offset].toInt() and 0xff
            val second = bytes[offset + 1].toInt() and 0xff
            val unit = if (littleEndian) first or (second shl 8) else (first shl 8) or second
            chars[output++] = unit.toChar()
            offset += 2
        }
        var index = 0
        while (index < chars.size) {
            val char = chars[index]
            when {
                char.isHighSurrogate() -> {
                    if (index + 1 >= chars.size || !chars[index + 1].isLowSurrogate()) {
                        throw TxtImportException("TXT 解码失败：UTF-16 代理字符不完整。")
                    }
                    index += 2
                }
                char.isLowSurrogate() -> throw TxtImportException("TXT 解码失败：UTF-16 代理字符不完整。")
                else -> index++
            }
        }
        return chars.concatToString()
    }

    private fun ByteArray.startsWith(vararg bytes: Int): Boolean =
        size >= bytes.size && bytes.indices.all { (this[it].toInt() and 0xff) == bytes[it] }
}

internal fun splitTxtChapters(text: String): List<TxtChapter> {
    var lineBreaks = 0
    for (index in text.indices) {
        if (text[index] == '\n' || text[index] == '\r' && text.getOrNull(index + 1) != '\n') {
            lineBreaks++
            if (lineBreaks >= MAX_TXT_LINES) throw TxtImportException("TXT 行数超过 ${MAX_TXT_LINES} 行。")
        }
    }
    val lines = text.replace("\r\n", "\n").replace('\r', '\n')
        .split('\n')
        .map { line -> line.filterNot(::isInvalidXmlCharacter).dropWhile(::isLeadingIndent) }
        .filterNot { line -> line.isEmpty() || line.all { it.isWhitespace() || it == '\u3000' } }
    if (lines.isEmpty()) throw TxtImportException("TXT 文件没有正文。")

    val headings = lines.mapIndexedNotNull { index, line ->
        line.takeIf(::isReliableChapterHeading)?.let { index to it }
    }
    if (headings.size < 2) return splitByLength(lines, 10_000)

    val chapters = mutableListOf<TxtChapter>()
    val firstHeading = headings.first().first
    if (firstHeading > 0) chapters += splitChapter("前言", lines.subList(0, firstHeading), 50_000)
    headings.forEachIndexed { index, (start, heading) ->
        val end = headings.getOrNull(index + 1)?.first ?: lines.size
        val parts = splitParagraphs(lines.subList(start + 1, end), 50_000)
        parts.forEachIndexed { partIndex, paragraphs ->
            chapters += TxtChapter(
                title = if (partIndex == 0) heading else "$heading（续）",
                paragraphs = paragraphs,
                heading = heading.takeIf { partIndex == 0 },
            )
        }
    }
    return chapters
}

private val chineseChapterHeading = Regex("""^第[ \t　]*[0-9０-９零〇一二三四五六七八九十百千万两兩廿卅]+[ \t　]*[章节節回话話集卷部册冊期幕篇辑輯季].*$""")
private val englishChapterHeading = Regex("""^(?:chapter|section|episode)[ \t]+(?:[0-9０-９]+|[ivxlcdm]+)(?:[ \t:：.、—-].*)?$""", RegexOption.IGNORE_CASE)
private val namedChapterHeading = Regex("""^(?:序章|楔子|前言|前序|引子|尾声|後记|后记|番外(?:篇)?)(?:[ 　：:、].*)?$""")

private fun isReliableChapterHeading(line: String): Boolean = line.length <= 120 &&
    (chineseChapterHeading.matches(line) || englishChapterHeading.matches(line) || namedChapterHeading.matches(line))

private fun splitByLength(lines: List<String>, maximum: Int): List<TxtChapter> =
    splitParagraphs(lines, maximum).mapIndexed { index, paragraphs -> TxtChapter("第${index + 1}节", paragraphs) }

private fun splitChapter(title: String, paragraphs: List<String>, maximum: Int): List<TxtChapter> =
    splitParagraphs(paragraphs, maximum).mapIndexed { index, part ->
        TxtChapter(if (index == 0) title else "$title（续）", part, title.takeIf { index == 0 })
    }

private fun splitParagraphs(paragraphs: List<String>, maximum: Int): List<List<String>> {
    if (paragraphs.isEmpty()) return listOf(emptyList())
    val result = mutableListOf<List<String>>()
    var current = mutableListOf<String>()
    var length = 0
    fun finish() {
        if (current.isNotEmpty()) result += current
        current = mutableListOf()
        length = 0
    }
    for (paragraph in paragraphs) {
        var start = 0
        while (start < paragraph.length) {
            if (length >= maximum) finish()
            val end = safeChunkEnd(paragraph, start, maximum - length)
            val part = paragraph.substring(start, end)
            current += part
            length += part.length
            start = end
            if (start < paragraph.length || length == maximum) finish()
        }
    }
    finish()
    return result
}

private fun safeChunkEnd(text: String, start: Int, capacity: Int): Int {
    var end = minOf(start + capacity, text.length)
    if (end < text.length && end > start && text[end - 1].isHighSurrogate()) end--
    if (end == start) end = minOf(start + 2, text.length)
    return end
}

private fun isLeadingIndent(char: Char): Boolean = char == ' ' || char == '\t' || char == '\u3000'

private fun isInvalidXmlCharacter(char: Char): Boolean =
    char.code in 0x00..0x08 || char.code in 0x0b..0x0c || char.code in 0x0e..0x1f || char == '\uFFFE' || char == '\uFFFF'

internal fun txtBookTitle(displayName: String): String = displayName.substringAfterLast('/').substringAfterLast('\\')
    .substringBeforeLast('.').ifBlank { "未命名书籍" }

// 固定到秒，避免预览与实际转换因小数秒位数不同而跨越 OPF 字节上限。
@OptIn(ExperimentalTime::class)
private fun txtModified(): String = Instant.fromEpochSeconds(Clock.System.now().epochSeconds).toString()

internal suspend fun convertTxtFile(source: Path, title: String, expectedSourceDigest: String? = null): ConvertedTxtEpub {
    var temporary: Path? = null
    try {
        val parsed = parseTxtFile(source)
        if (expectedSourceDigest != null && parsed.digest != expectedSourceDigest) {
            throw TxtImportException("预览后 TXT 内容已变化，尚未加入书架。请重新选择并预览。")
        }
        return withContext(Dispatchers.IO) {
            val files = FileSystem.SYSTEM
            currentCoroutineContext().ensureActive()
            val epub = createTxtEpubBytes(title, parsed.digest, parsed.chapters, txtModified())
            if (epub.size.toLong() > MAX_EPUB_FILE_BYTES) throw TxtImportException("生成的 EPUB 超过 512 MiB。")
            val target = FileSystem.SYSTEM_TEMPORARY_DIRECTORY / "txt-import-${Random.nextLong().toULong().toString(16)}.epub"
            temporary = target
            files.write(target, mustCreate = true) { write(epub) }
            ConvertedTxtEpub(target, parsed.digest)
        }
    } catch (error: Throwable) {
        withContext(NonCancellable + Dispatchers.IO) { temporary?.let { FileSystem.SYSTEM.delete(it, mustExist = false) } }
        throw error
    }
}

internal suspend fun previewTxtFile(source: Path, title: String): TxtChapterPreview = withContext(Dispatchers.IO) {
    val parsed = parseTxtFile(source)
    txtMetadata(title, parsed.digest, parsed.chapters, txtModified())
    TxtChapterPreview(parsed.chapters.map(TxtChapter::title), parsed.digest)
}

private suspend fun parseTxtFile(source: Path): ParsedTxt = withContext(Dispatchers.IO) {
    val files = FileSystem.SYSTEM
    val metadata = files.metadataOrNull(source)?.takeIf { it.isRegularFile }
        ?: throw TxtImportException("找不到可读取的 TXT 文件。")
    val size = metadata.size ?: throw TxtImportException("无法确定 TXT 文件大小。")
    if (size <= 0L) throw TxtImportException("TXT 文件为空。")
    if (size > MAX_TXT_IMPORT_BYTES) throw TxtImportException("TXT 文件超过 ${MAX_TXT_IMPORT_BYTES / (1024 * 1024)} MiB。")
    val bytes = files.read(source) { readByteArray(size) }
    currentCoroutineContext().ensureActive()
    val digest = bytes.toByteString().sha256().hex()
    val chapters = splitTxtChapters(TxtTextDecoder.decode(bytes))
    currentCoroutineContext().ensureActive()
    ParsedTxt(digest, chapters)
}

internal fun createTxtEpubBytes(title: String, sourceDigest: String, chapters: List<TxtChapter>, modified: String): ByteArray {
    val metadata = txtMetadata(title, sourceDigest, chapters, modified)
    val entries = mutableListOf<Pair<String, ByteArray>>()
    entries += "mimetype" to "application/epub+zip".encodeToByteArray()
    entries += "META-INF/container.xml" to """<?xml version="1.0" encoding="UTF-8"?><container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""".encodeToByteArray()
    entries += "OEBPS/nav.xhtml" to metadata.nav
    entries += "OEBPS/styles.css" to "p { text-indent: 2em; text-align: justify; } h1 { text-align: center; }".encodeToByteArray()
    chapters.forEachIndexed { index, chapter ->
        entries += "OEBPS/${metadata.files[index]}" to chapterDocument(chapter).encodeToByteArray()
    }
    entries += "OEBPS/content.opf" to metadata.opf
    return writeStoredZip(entries)
}

private data class TxtMetadata(val files: List<String>, val opf: ByteArray, val nav: ByteArray)

private fun txtMetadata(title: String, sourceDigest: String, chapters: List<TxtChapter>, modified: String): TxtMetadata {
    require(chapters.isNotEmpty())
    require(sourceDigest.matches(Regex("[0-9a-f]{64}")))
    if (chapters.size > 0xffff - TXT_FIXED_ZIP_ENTRIES) {
        throw TxtImportException("TXT 分章后 ZIP 条目超过 65535 个，请拆分文件后重试。")
    }
    val files = chapters.indices.map { "chapter${(it + 1).toString().padStart(5, '0')}.xhtml" }
    val opf = metadataBytes("书籍清单（OPF）") { append ->
        append("""<?xml version="1.0" encoding="UTF-8"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="source-id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="source-id">urn:sha256:$sourceDigest</dc:identifier><dc:title>${escapeXml(title)}</dc:title><dc:language>zh-CN</dc:language><meta property="dcterms:modified">$modified</meta></metadata><manifest>""")
        append("<item id=\"nav\" href=\"nav.xhtml\" media-type=\"application/xhtml+xml\" properties=\"nav\"/><item id=\"style\" href=\"styles.css\" media-type=\"text/css\"/>")
        files.forEachIndexed { index, file ->
            append("""<item id="chapter-${index + 1}" href="$file" media-type="application/xhtml+xml"/>""")
        }
        append("</manifest><spine>")
        files.indices.forEach { append("""<itemref idref="chapter-${it + 1}"/>""") }
        append("</spine></package>")
    }
    val nav = metadataBytes("目录（nav.xhtml）") { append ->
        append("""<?xml version="1.0" encoding="UTF-8"?><html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc" id="toc"><h1>目录</h1><ol>""")
        chapters.forEachIndexed { index, chapter ->
            append("""<li><a href="${files[index]}">${escapeXml(chapter.title)}</a></li>""")
        }
        append("</ol></nav></body></html>")
    }
    return TxtMetadata(files, opf, nav)
}

// 预览与打包共用序列化结果。按转义后的 UTF-8 字节逐项检查，超限时不再生成后续章节。
private fun metadataBytes(name: String, build: ((String) -> Unit) -> Unit): ByteArray {
    val bytes = Buffer()
    build { fragment ->
        bytes.writeUtf8(fragment)
        if (bytes.size > MAX_TXT_METADATA_BYTES) {
            throw TxtImportException("TXT 分章后$name 超过 2 MiB，请拆分文件后重试。")
        }
    }
    return bytes.readByteArray()
}

private fun chapterDocument(chapter: TxtChapter): String = buildString {
    append("<?xml version=\"1.0\" encoding=\"UTF-8\"?><html xmlns=\"http://www.w3.org/1999/xhtml\" xml:lang=\"zh-CN\"><head><title>")
        .append(escapeXml(chapter.title)).append("</title><link rel=\"stylesheet\" type=\"text/css\" href=\"styles.css\"/></head><body>")
    chapter.heading?.let { append("<h1>").append(escapeXml(it)).append("</h1>") }
    chapter.paragraphs.forEach { append("<p>").append(escapeXml(it)).append("</p>") }
    append("</body></html>")
}

private fun escapeXml(text: String): String = text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")

private fun writeStoredZip(entries: List<Pair<String, ByteArray>>): ByteArray {
    val archive = Buffer()
    val directory = Buffer()
    entries.forEach { (path, bytes) ->
        val name = path.encodeToByteArray()
        val crc = crc32(bytes)
        val offset = archive.size.toInt()
        archive.writeIntLe(0x04034b50).writeShortLe(20).writeShortLe(0x0800).writeShortLe(0)
            .writeShortLe(0).writeShortLe(0x0021).writeIntLe(crc).writeIntLe(bytes.size)
            .writeIntLe(bytes.size).writeShortLe(name.size).writeShortLe(0).write(name).write(bytes)
        directory.writeIntLe(0x02014b50).writeShortLe(20).writeShortLe(20).writeShortLe(0x0800)
            .writeShortLe(0).writeShortLe(0).writeShortLe(0x0021).writeIntLe(crc).writeIntLe(bytes.size)
            .writeIntLe(bytes.size).writeShortLe(name.size).writeShortLe(0).writeShortLe(0)
            .writeShortLe(0).writeShortLe(0).writeIntLe(0).writeIntLe(offset).write(name)
    }
    val directoryOffset = archive.size.toInt()
    val directorySize = directory.size.toInt()
    archive.writeAll(directory)
    archive.writeIntLe(0x06054b50).writeShortLe(0).writeShortLe(0).writeShortLe(entries.size)
        .writeShortLe(entries.size).writeIntLe(directorySize).writeIntLe(directoryOffset).writeShortLe(0)
    return archive.readByteArray()
}

private val crcTable = IntArray(256) { index ->
    var value = index
    repeat(8) { value = if ((value and 1) != 0) (value ushr 1) xor 0xedb88320.toInt() else value ushr 1 }
    value
}

private fun crc32(bytes: ByteArray): Int {
    var crc = -1
    bytes.forEach { crc = (crc ushr 8) xor crcTable[(crc xor (it.toInt() and 0xff)) and 0xff] }
    return crc.inv()
}
