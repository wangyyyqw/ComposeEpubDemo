package dev.composeepub.demo.ui

import com.fleeksoft.ksoup.nodes.Element
import com.fleeksoft.ksoup.parser.Parser
import dev.composeepub.demo.epub.isExplicitlyClosedTree
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okio.FileSystem
import okio.IOException
import okio.Path
import okio.SYSTEM

/** 读取失败时仍可阅读；错误须由宿主呈现，原文件仅在用户显式保存后替换。 */
internal data class ReaderPreferencesSnapshot(
    val preferences: ReaderPreferences = ReaderPreferences(),
    val error: String? = null,
)

/** 单个应用实例共享此存储；成功原子替换后才发布新的缓存快照。 */
internal class ReaderPreferencesStore(
    private val directory: Path,
    private val files: FileSystem = FileSystem.SYSTEM,
) {
    private val mutex = Mutex()
    private var cached: ReaderPreferencesSnapshot? = null
    private val path = directory / "reader-preferences.xml"

    suspend fun load(): ReaderPreferencesSnapshot = withContext(Dispatchers.IO) {
        mutex.withLock { cached ?: read().also { cached = it } }
    }

    /** 保存完整用户选择；调用方只有在成功返回后才能向会话发布新设置。 */
    suspend fun save(preferences: ReaderPreferences): ReaderPreferences = withContext(Dispatchers.IO) {
        mutex.withLock {
            currentCoroutineContext().ensureActive()
            files.createDirectories(directory)
            val temporary = directory / "reader-preferences.xml.tmp"
            try {
                files.write(temporary) { writeUtf8(preferences.toXml()) }
                currentCoroutineContext().ensureActive()
                files.atomicMove(temporary, path)
                cached = ReaderPreferencesSnapshot(preferences)
                preferences
            } finally {
                files.delete(temporary, mustExist = false)
            }
        }
    }

    private fun read(): ReaderPreferencesSnapshot = try {
        if (files.exists(path)) ReaderPreferencesSnapshot(parsePreferences(files.read(path) { readUtf8() }))
        else ReaderPreferencesSnapshot()
    } catch (error: IOException) {
        ReaderPreferencesSnapshot(error = "无法读取阅读设置，已使用默认值。${error.message.orEmpty()}")
    } catch (error: IllegalArgumentException) {
        ReaderPreferencesSnapshot(error = "阅读设置含有无效数值，已使用默认值。${error.message.orEmpty()}")
    }
}

private fun parsePreferences(xml: String): ReaderPreferences {
    val document = Parser.xmlParser().setTrackPosition(true).parseInput(xml, "")
    val root = document.children().singleOrNull()
    if (root == null || root.normalName() != "reader-preferences" || !root.isExplicitlyClosedTree(xml)) {
        throw IOException("阅读设置文件损坏；原文件已保留。")
    }
    if (root.attr("version") != "1") throw IOException("阅读设置版本不受支持；原文件已保留。")
    val attributes = setOf("version", "font-size", "line-height", "left", "top", "right", "bottom")
    if (root.attributes().asList().map { it.key }.toSet() - "paragraph-spacing" != attributes ||
        root.children().isNotEmpty() || document.text().isNotBlank()) {
        throw IOException("阅读设置结构不完整；原文件已保留。")
    }
    return ReaderPreferences(
        fontSizePx = root.number("font-size"),
        lineHeightMultiplier = root.number("line-height"),
        margins = ReaderContentMargins(root.number("left"), root.number("top"), root.number("right"), root.number("bottom")),
        paragraphSpacingPx = if (root.hasAttr("paragraph-spacing")) root.number("paragraph-spacing")
            else ReaderPreferences.DefaultParagraphSpacing,
    )
}

private fun Element.number(name: String): Float = attr(name).toFloatOrNull()
    ?: throw IOException("阅读设置「$name」不是数值；原文件已保留。")

private fun ReaderPreferences.toXml(): String = """<reader-preferences version="1" font-size="$fontSizePx" line-height="$lineHeightMultiplier" paragraph-spacing="$paragraphSpacingPx" left="${margins.left}" top="${margins.top}" right="${margins.right}" bottom="${margins.bottom}"/>
"""
