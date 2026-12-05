package dev.composeepub.demo.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/** 草稿只在确认时提交；保存失败沿用设置面板的已发布值和显式错误。 */
@Composable
internal fun ReaderAppearancePanel(appearance: ReaderAppearance, onChange: (ReaderAppearance) -> Unit, enabled: Boolean) {
    val systemDark = isSystemInDarkTheme()
    val current = appearance.resolve(systemDark)
    var editing by remember { mutableStateOf<ReaderColorTheme?>(null) }
    var textOnly by remember { mutableStateOf(false) }
    Text("阅读配色", style = MaterialTheme.typography.titleSmall)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((mode, label) in listOf(ReaderColorMode.System to "跟随系统", ReaderColorMode.Light to "日间", ReaderColorMode.Dark to "夜间")) {
            FilterChip(appearance.mode == mode, { onChange(appearance.copy(mode = mode)) }, { Text(label) }, enabled = enabled)
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (theme in if (current.isDark) ReaderColorThemes.night else ReaderColorThemes.day) {
            FilterChip(current.id == theme.id, { onChange(appearance.select(theme.id, systemDark)) }, { Text(theme.name) }, enabled = enabled)
        }
    }
    Row {
        TextButton({ textOnly = true; editing = current.asEditable() }, enabled = enabled) { Text("正文颜色") }
        TextButton({ textOnly = false; editing = current.copy(id = newReaderThemeId(), name = "自定义") }, enabled = enabled) { Text("新增主题") }
    }
    ReaderCustomThemeRows(appearance, enabled, { onChange(appearance.select(it.id, systemDark)) },
        { textOnly = false; editing = it }, { onChange(appearance.deleteCustom(it.id, systemDark)) })
    TextButton({ onChange(appearance.select("white", systemDark).copy(mode = ReaderColorMode.Light)) }, enabled = enabled) { Text("恢复默认配色") }
    editing?.let { theme -> ReaderThemeDialog(theme, textOnly, { editing = null }) {
        onChange(appearance.saveCustom(it, systemDark)); editing = null
    } }
}

@Composable
private fun ReaderCustomThemeRows(appearance: ReaderAppearance, enabled: Boolean,
    onSelect: (ReaderColorTheme) -> Unit, onEdit: (ReaderColorTheme) -> Unit, onDelete: (ReaderColorTheme) -> Unit) {
    val current = appearance.resolve(isSystemInDarkTheme())
    for (theme in appearance.customThemes.filter { it.isDark == current.isDark }) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            FilterChip(current.id == theme.id, { onSelect(theme) }, { Text(theme.name) }, enabled = enabled)
            Row {
                TextButton({ onEdit(theme) }, enabled = enabled) { Text("编辑") }
                TextButton({ onDelete(theme) }, enabled = enabled) { Text("删除") }
            }
        }
    }
}

@Composable
private fun ReaderThemeDialog(theme: ReaderColorTheme, textOnly: Boolean, onDismiss: () -> Unit, onSave: (ReaderColorTheme) -> Unit) {
    var name by remember(theme) { mutableStateOf(theme.name) }
    var background by remember(theme) { mutableStateOf(theme.background.rgb()) }
    var text by remember(theme) { mutableStateOf(theme.text.rgb()) }
    val backgroundColor = parseReaderRgb(background)
    val textColor = parseReaderRgb(text)
    val valid = name.isNotBlank() && name.none { it.code < 32 } && backgroundColor != null && textColor != null
    AlertDialog(onDismissRequest = onDismiss, title = { Text(if (textOnly) "正文颜色" else "自定义主题") }, text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(name, { name = it }, label = { Text("名称") }, singleLine = true)
            if (!textOnly) OutlinedTextField(background, { background = it }, label = { Text("纸色（6 位 RGB）") }, singleLine = true)
            OutlinedTextField(text, { text = it }, label = { Text("字色（6 位 RGB）") }, singleLine = true)
            if (backgroundColor != null && textColor != null) {
                Box(Modifier.fillMaxWidth().background(Color(backgroundColor.toInt())).padding(16.dp)) {
                    Text("阅读配色预览", color = Color(textColor.toInt()))
                }
            }
            if (!valid) Text("请填写名称和 6 位十六进制颜色。", color = MaterialTheme.colorScheme.error)
        }
    }, confirmButton = { TextButton({ onSave(theme.copy(name = name.trim(), background = backgroundColor!!, text = textColor!!)) }, enabled = valid) { Text("保存") } },
        dismissButton = { TextButton(onDismiss) { Text("取消") } })
}

internal fun parseReaderRgb(value: String): UInt? = value.removePrefix("#").takeIf { it.matches(Regex("[0-9a-fA-F]{6}")) }
    ?.toUInt(16)?.or(0xFF000000u)

private fun UInt.rgb(): String = (this and 0xFFFFFFu).toString(16).padStart(6, '0')
private fun ReaderColorTheme.asEditable(): ReaderColorTheme = if (id.startsWith("custom:")) this else copy(id = newReaderThemeId(), name = "自定义")

/** 只包裹阅读区域，书架保留宿主原有色系；不触及分页或位置状态。 */
@Composable
internal fun ReaderAppearanceTheme(appearance: ReaderAppearance, content: @Composable () -> Unit) {
    val theme = appearance.resolve(isSystemInDarkTheme())
    MaterialTheme(colorScheme = remember(theme) { theme.materialColors() }, content = content)
}

internal fun ReaderColorTheme.materialColors(): ColorScheme {
    val paper = Color(background.toInt())
    val ink = Color(text.toInt())
    return if (isDark) darkColorScheme(
        primary = Color(0xFF8DB8FF), onPrimary = Color(0xFF002F6C),
        background = paper, onBackground = ink, surface = paper, onSurface = ink,
        surfaceVariant = Color(0xFF333830), onSurfaceVariant = Color(0xFFCFD2C8),
        secondaryContainer = Color(0xFF354B3D), onSecondaryContainer = Color(0xFFD3E8D8),
        outline = Color(0xFF969B91), outlineVariant = Color(0xFF464C43),
    ) else lightColorScheme(
        primary = Color(0xFF1260E8), onPrimary = Color.White,
        background = paper, onBackground = ink, surface = paper, onSurface = ink,
        surfaceVariant = Color(0xFFE3E7DC), onSurfaceVariant = Color(0xFF585A50),
        secondaryContainer = Color(0xFFD7E9DB), onSecondaryContainer = Color(0xFF22382B),
        outline = Color(0xFF777D72), outlineVariant = Color(0xFFCDD2C7),
    )
}
