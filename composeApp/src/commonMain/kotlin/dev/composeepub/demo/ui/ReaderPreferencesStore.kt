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
    val requiredAttributes = setOf("version", "font-size", "line-height", "left", "top", "right", "bottom")
    val optionalAttributes = setOf("paragraph-spacing", "full-screen-next", "keep-screen-on", "volume-key-paging", "device-status", "no-animation-page-turn", "page-turn-mode", "reading-layout-mode", "ink-mode")
    val attributes = root.attributes().asList().map { it.key }.toSet()
    val unsupportedAttributes = attributes - requiredAttributes - optionalAttributes
    val children = root.children()
    if (!attributes.containsAll(requiredAttributes) || unsupportedAttributes.isNotEmpty() ||
        children.any { it.normalName() !in setOf("appearance", "corners", "tap-zones") } || children.size > 3 ||
        children.count { it.normalName() == "appearance" } > 1 || children.count { it.normalName() == "corners" } > 1 ||
        children.count { it.normalName() == "tap-zones" } > 1 ||
        document.text().isNotBlank()) {
        throw IOException("阅读设置结构不完整；原文件已保留。")
    }
    val noAnimationPageTurn = root.boolean("no-animation-page-turn")
    val pageTurnMode = if (root.hasAttr("page-turn-mode")) {
        PageTurnMode.fromId(root.attr("page-turn-mode"))
            ?: throw IOException("阅读翻页模式无效；原文件已保留。")
    } else if (noAnimationPageTurn) {
        PageTurnMode.None
    } else {
        PageTurnMode.SlideHorizontal
    }
    val readingLayoutMode = if (root.hasAttr("reading-layout-mode")) {
        ReadingLayoutMode.fromId(root.attr("reading-layout-mode"))
            ?: throw IOException("阅读布局模式无效；原文件已保留。")
    } else {
        ReadingLayoutMode.Paged
    }
    return ReaderPreferences(
        fontSizePx = root.number("font-size"),
        lineHeightMultiplier = root.number("line-height"),
        margins = ReaderContentMargins(root.number("left"), root.number("top"), root.number("right"), root.number("bottom")),
        paragraphSpacingPx = if (root.hasAttr("paragraph-spacing")) root.number("paragraph-spacing")
            else ReaderPreferences.DefaultParagraphSpacing,
        appearance = children.firstOrNull { it.normalName() == "appearance" }?.let(::parseAppearance) ?: ReaderAppearance(),
        fullScreenTapNext = root.boolean("full-screen-next"),
        tapZones = children.firstOrNull { it.normalName() == "tap-zones" }?.let(::parseTapZones),
        keepScreenOn = root.boolean("keep-screen-on"),
        volumeKeyPaging = root.boolean("volume-key-paging"),
        cornerInfo = children.firstOrNull { it.normalName() == "corners" }?.let(::parseCornerInfo) ?: ReaderCornerInfo(),
        // 旧文件未选择设备状态时保持原显示，不覆盖其四角及边距配置。
        showDeviceStatus = root.boolean("device-status"),
        pageTurnMode = pageTurnMode,
        readingLayoutMode = readingLayoutMode,
        inkMode = root.boolean("ink-mode"),
    )
}

private fun parseTapZones(element: Element): ReaderTapZones {
    if (element.attributes().asList().isNotEmpty() || element.text().isNotBlank() || element.children().size != 9) {
        throw IOException("点击区域结构无效；原文件已保留。")
    }
    val actions = MutableList<ReaderTapAction?>(9) { null }
    for (zone in element.children()) {
        if (zone.normalName() != "zone" || zone.children().isNotEmpty() || zone.text().isNotBlank() ||
            zone.attributes().asList().map { it.key }.toSet() != setOf("index", "action")) {
            throw IOException("点击区域结构无效；原文件已保留。")
        }
        val index = zone.attr("index").toIntOrNull()?.takeIf { it in actions.indices }
            ?: throw IOException("点击区域索引无效；原文件已保留。")
        val action = ReaderTapAction.entries.firstOrNull { it.xmlValue == zone.attr("action") }
            ?: throw IOException("点击区域动作无效；原文件已保留。")
        if (actions[index] != null) throw IOException("点击区域索引重复；原文件已保留。")
        actions[index] = action
    }
    if (actions.any { it == null }) throw IOException("点击区域不完整；原文件已保留。")
    return ReaderTapZones(actions.map { checkNotNull(it) })
}

private fun parseCornerInfo(element: Element): ReaderCornerInfo {
    val expected = ReaderCornerSlot.entries.map { it.xmlAttribute }.toSet()
    val attributes = element.attributes().asList().map { it.key }.toSet()
    if (attributes.any { it !in expected } || element.children().isNotEmpty() || element.text().isNotBlank()) {
        throw IOException("四角信息结构无效；原文件已保留。")
    }
    var info = ReaderCornerInfo()
    for (slot in ReaderCornerSlot.entries) {
        if (!element.hasAttr(slot.xmlAttribute)) continue
        val value = ReaderCornerContent.entries.firstOrNull { it.xmlValue == element.attr(slot.xmlAttribute) }
            ?: throw IOException("阅读设置「${slot.xmlAttribute}」无效；原文件已保留。")
        info = info.withContent(slot, value)
    }
    return info
}

private fun Element.number(name: String): Float = attr(name).toFloatOrNull()
    ?: throw IOException("阅读设置「$name」不是数值；原文件已保留。")

private fun Element.boolean(name: String): Boolean {
    if (!hasAttr(name)) return false
    return when (attr(name)) {
        "true" -> true
        "false" -> false
        else -> throw IOException("阅读设置「$name」不是布尔值；原文件已保留。")
    }
}

private fun parseAppearance(element: Element): ReaderAppearance {
    element.requireAttributes(setOf("mode", "theme", "day", "night"))
    if (element.text().isNotBlank()) throw IOException("主题内容无效；原文件已保留。")
    val mode = ReaderColorMode.entries.firstOrNull { it.name.lowercase() == element.attr("mode") }
        ?: throw IOException("阅读颜色模式无效；原文件已保留。")
    val themes = element.children().map { theme ->
        if (theme.normalName() != "theme" || theme.children().isNotEmpty()) throw IOException("自定义主题结构无效。")
        theme.requireAttributes(setOf("id", "name", "background", "text"))
        ReaderColorTheme(theme.attr("id"), theme.attr("name"), theme.color("background"), theme.color("text"))
    }
    return ReaderAppearance(mode, element.attr("theme"), element.attr("day"), element.attr("night"), themes)
}

private fun Element.requireAttributes(expected: Set<String>) {
    if (attributes().asList().map { it.key }.toSet() != expected) throw IOException("主题属性不完整；原文件已保留。")
}

private fun Element.color(name: String): UInt {
    val value = attr(name)
    if (!value.matches(Regex("#[0-9a-fA-F]{8}"))) throw IOException("主题颜色无效；原文件已保留。")
    return value.drop(1).toUInt(16)
}

private fun ReaderPreferences.toXml(): String = buildString {
    append("""<reader-preferences version="1" font-size="$fontSizePx" line-height="$lineHeightMultiplier" paragraph-spacing="$paragraphSpacingPx" left="${margins.left}" top="${margins.top}" right="${margins.right}" bottom="${margins.bottom}" full-screen-next="$fullScreenTapNext" keep-screen-on="$keepScreenOn" volume-key-paging="$volumeKeyPaging" device-status="$showDeviceStatus" no-animation-page-turn="$noAnimationPageTurn" page-turn-mode="${pageTurnMode.id}" reading-layout-mode="${readingLayoutMode.id}" ink-mode="$inkMode">""")
    append("<corners")
    for (slot in ReaderCornerSlot.entries) {
        append(" ${slot.xmlAttribute}=\"${cornerInfo.contentAt(slot).xmlValue}\"")
    }
    append("/>")
    tapZones?.let { zones ->
        append("<tap-zones>")
        for (index in zones.actions.indices) {
            append("<zone index=\"$index\" action=\"${zones.actionAt(index).xmlValue}\"/>")
        }
        append("</tap-zones>")
    }
    append("""<appearance mode="${appearance.mode.name.lowercase()}" theme="${appearance.themeId.xml()}" day="${appearance.dayThemeId.xml()}" night="${appearance.nightThemeId.xml()}">""")
    for (theme in appearance.customThemes) {
        append("""<theme id="${theme.id.xml()}" name="${theme.name.xml()}" background="${theme.background.hex()}" text="${theme.text.hex()}"/>""")
    }
    append("</appearance></reader-preferences>\n")
}

private fun String.xml(): String = replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;")
private fun UInt.hex(): String = "#${toString(16).padStart(8, '0')}"
